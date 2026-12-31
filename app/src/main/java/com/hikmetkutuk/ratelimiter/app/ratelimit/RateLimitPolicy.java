package com.hikmetkutuk.ratelimiter.app.ratelimit;

import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitMetrics.DecisionCounters;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.ApiKey;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.KeyType;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.RedisFailure;
import com.hikmetkutuk.ratelimiter.core.Decision;
import com.hikmetkutuk.ratelimiter.core.RateLimiter;
import io.micrometer.core.instrument.Counter;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Runs a request through the configured layers in order.
 *
 * <ul>
 *   <li>The first rejection stops the chain; permits already taken by earlier layers are not
 *       returned (give-back is not atomic with the check, see the guide).
 *   <li>The API key is resolved only when the first identity based layer is reached, so an unknown
 *       key is reported after the IP layer has counted the request.
 *   <li>{@code GET /demo/{algorithm}} bypasses the layers and uses its own in-memory limiter.
 *   <li>{@code HEAD} counts as {@code GET}: Spring MVC serves it with the same handler, so a
 *       separate quota (or none) would be a way around the limit.
 *   <li>Every decision is counted per layer and algorithm; an unknown API key is not a decision.
 *   <li>When the store (Redis) fails, the request passes without {@code x-ratelimit-*} headers
 *       (fail-open) or gets a 503 (fail-closed); either way the failure is counted, and logged at
 *       most once a minute.
 * </ul>
 */
public final class RateLimitPolicy {

  static final String ANONYMOUS_PLAN = "anonymous";
  private static final Logger LOG = LoggerFactory.getLogger(RateLimitPolicy.class);
  private static final PathPattern PLAYGROUND_PATH =
      PathPatternParser.defaultInstance.parse("/demo/{algorithm}");
  private static final String GET = "GET";
  private static final String HEAD = "HEAD";

  private final List<Layer> layers;
  private final Map<String, ApiKey> apiKeys;
  private final Map<LimiterAlgorithm, PlaygroundLimiter> playgroundLimiters;
  private final StoreFailure storeFailure;

  RateLimitPolicy(
      List<Layer> layers,
      Map<String, ApiKey> apiKeys,
      Map<LimiterAlgorithm, PlaygroundLimiter> playgroundLimiters,
      StoreFailure storeFailure) {
    this.layers = List.copyOf(layers);
    this.apiKeys = Map.copyOf(apiKeys);
    this.playgroundLimiters = Map.copyOf(playgroundLimiters);
    this.storeFailure = storeFailure;
  }

  public RateLimitOutcome evaluate(RateLimitRequest request) {
    PathContainer path = PathContainer.parsePath(request.path());
    PathPattern.PathMatchInfo demo = PLAYGROUND_PATH.matchAndExtract(path);
    if (demo != null && GET.equals(countedMethod(request.method()))) {
      return evaluatePlayground(demo.getUriVariables().get("algorithm"), request.clientIp());
    }
    try {
      return evaluateLayers(request, path);
    } catch (RateLimitStoreException e) {
      return storeFailure.handle(e);
    }
  }

  /** Removes idle keys from every limiter; returns the number of removed keys. */
  public int evictIdle() {
    int removed = 0;
    for (Layer layer : layers) {
      removed += layer.evictIdle();
    }
    for (PlaygroundLimiter playground : playgroundLimiters.values()) {
      removed += playground.limiter().evictIdle();
    }
    return removed;
  }

  private RateLimitOutcome evaluatePlayground(String slug, String clientIp) {
    return LimiterAlgorithm.fromSlug(slug)
        .map(playgroundLimiters::get)
        .map(playground -> playground.tryAcquire(clientIp))
        .map(d -> d.allowed() ? RateLimitOutcome.allowed(d) : RateLimitOutcome.rateLimited(d))
        // Unknown algorithm: nothing to count, the controller answers 404.
        .orElseGet(() -> RateLimitOutcome.allowed(null));
  }

  private RateLimitOutcome evaluateLayers(RateLimitRequest request, PathContainer path) {
    Decision tightest = null;
    Identity identity = null;
    for (Layer layer : layers) {
      PathPattern matched = layer.match(request.method(), path);
      if (matched == null) {
        continue;
      }
      if (layer.keyType() != KeyType.IP && identity == null) {
        identity = resolveIdentity(request);
        if (identity == null) {
          return RateLimitOutcome.invalidApiKey(tightest);
        }
      }
      Decision decision = layer.acquire(request, identity, matched);
      if (!decision.allowed()) {
        return RateLimitOutcome.rateLimited(decision);
      }
      if (tightest == null || decision.remaining() < tightest.remaining()) {
        tightest = decision;
      }
    }
    return RateLimitOutcome.allowed(tightest);
  }

  /** The method a request is limited as: {@code GET} for {@code HEAD}, otherwise its own. */
  private static String countedMethod(String requestMethod) {
    return HEAD.equals(requestMethod) ? GET : requestMethod;
  }

  /** Returns {@code null} for an unknown API key. */
  private @Nullable Identity resolveIdentity(RateLimitRequest request) {
    String rawKey = request.apiKey();
    if (rawKey == null) {
      return new Identity("ip:" + request.clientIp(), ANONYMOUS_PLAN);
    }
    ApiKey key = apiKeys.get(rawKey);
    return key == null ? null : new Identity("client:" + key.client(), key.plan());
  }

  /**
   * What to do when the store fails. Every failure is counted, but only one warning per interval is
   * logged: during an outage each request fails, and the log would grow with the traffic.
   */
  static final class StoreFailure {

    private static final long WARNING_INTERVAL_MILLIS = Duration.ofMinutes(1).toMillis();

    private final RedisFailure mode;
    private final Counter errors;
    private final Clock clock;
    private final AtomicLong nextWarningAt = new AtomicLong(Long.MIN_VALUE);
    private final AtomicLong unlogged = new AtomicLong();

    /**
     * @param mode {@code ratelimit.redis-failure}
     * @param errors counts every failed decision
     * @param clock spaces out the warnings
     */
    StoreFailure(RedisFailure mode, Counter errors, Clock clock) {
      this.mode = mode;
      this.errors = errors;
      this.clock = clock;
    }

    RateLimitOutcome handle(RateLimitStoreException e) {
      errors.increment();
      if (isWarningDue()) {
        LOG.warn(
            "Rate limit store failed, {}: {} ({} more since the last warning)",
            mode,
            e.getMessage(),
            unlogged.getAndSet(0));
      } else {
        unlogged.incrementAndGet();
      }
      return mode == RedisFailure.FAIL_OPEN
          ? RateLimitOutcome.allowed(null)
          : RateLimitOutcome.storeUnavailable();
    }

    /** True for one caller per interval; also when the clock has stepped back past the last one. */
    private boolean isWarningDue() {
      long now = clock.millis();
      long due = nextWarningAt.get();
      return (now >= due || now < due - WARNING_INTERVAL_MILLIS)
          && nextWarningAt.compareAndSet(due, now + WARNING_INTERVAL_MILLIS);
    }
  }

  /** Who is calling, without the raw API key: {@code client:<id>} or {@code ip:<address>}. */
  record Identity(String key, String plan) {}

  /** The limiter of one {@code /demo/{algorithm}} and its counters. */
  record PlaygroundLimiter(RateLimiter limiter, DecisionCounters counters) {

    Decision tryAcquire(String clientIp) {
      return counters.count(limiter.tryAcquire(clientIp));
    }
  }

  /**
   * A configured layer with its limiters.
   *
   * @param method HTTP method to match, {@code null} for any
   * @param limiter limiter of {@code ip} and {@code identity} layers
   * @param planLimiters limiters of the {@code plan} layer, by plan
   * @param counters allowed/rejected counters shared by all limiters of the layer
   */
  record Layer(
      String name,
      KeyType keyType,
      @Nullable String method,
      List<PathPattern> paths,
      @Nullable RateLimiter limiter,
      Map<String, RateLimiter> planLimiters,
      DecisionCounters counters) {

    Layer {
      paths = List.copyOf(paths);
      planLimiters = Map.copyOf(planLimiters);
    }

    @Nullable PathPattern match(String requestMethod, PathContainer path) {
      if (method != null
          && !method.equals(requestMethod)
          && !method.equals(countedMethod(requestMethod))) {
        return null;
      }
      return paths.stream().filter(p -> p.matches(path)).findFirst().orElse(null);
    }

    /**
     * {@code identity} is resolved for every layer except {@code ip}.
     *
     * @throws RateLimitStoreException naming this layer, if the store failed
     */
    Decision acquire(RateLimitRequest request, @Nullable Identity identity, PathPattern matched) {
      try {
        return counters.count(tryAcquire(request, identity, matched));
      } catch (RateLimitStoreException e) {
        throw new RateLimitStoreException("layer '" + name + "': " + e.getMessage(), e);
      }
    }

    private Decision tryAcquire(
        RateLimitRequest request, @Nullable Identity identity, PathPattern matched) {
      return switch (keyType) {
        case IP -> singleLimiter().tryAcquire(request.clientIp());
        case PLAN -> {
          Identity caller = Objects.requireNonNull(identity, "identity");
          yield Objects.requireNonNull(planLimiters.get(caller.plan()), caller.plan())
              .tryAcquire(caller.key());
        }
        case IDENTITY ->
            singleLimiter()
                .tryAcquire(
                    Objects.requireNonNull(identity, "identity").key()
                        + " "
                        + countedMethod(request.method())
                        + " "
                        + matched.getPatternString());
      };
    }

    private RateLimiter singleLimiter() {
      return Objects.requireNonNull(limiter, "limiter of layer " + name);
    }

    int evictIdle() {
      RateLimiter single = limiter;
      int removed = single == null ? 0 : single.evictIdle();
      for (RateLimiter planLimiter : planLimiters.values()) {
        removed += planLimiter.evictIdle();
      }
      return removed;
    }
  }
}
