package com.hikmetkutuk.ratelimiter.app.ratelimit;

import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.ApiKey;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.KeyType;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.Quota;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.Store;
import com.hikmetkutuk.ratelimiter.core.RateLimiter;
import java.time.Clock;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpMethod;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Builds a {@link RateLimitPolicy} from the configuration and rejects combinations that Bean
 * Validation cannot see: an unknown HTTP method, a repeated layer name, a missing plan. Every
 * problem is an {@link IllegalStateException} naming the layer, which stops the application at
 * startup.
 */
public final class RateLimitPolicyFactory {

  /** {@code layer} tag of the {@code /demo/{algorithm}} counters; no layer can take this name. */
  static final String PLAYGROUND_LAYER = "playground";

  private RateLimitPolicyFactory() {}

  /**
   * @param layerLimiters creates the layer limiters; must match {@code properties.store()}
   * @param clock clock of the in-memory playground limiters and of the store failure warnings
   */
  public static RateLimitPolicy create(
      RateLimitProperties properties,
      LayerLimiters layerLimiters,
      Clock clock,
      RateLimitMetrics metrics) {
    requireUniqueNames(properties.layers());
    if (properties.store() == Store.REDIS) {
      requireRedisSupport(properties.layers());
    }
    List<RateLimitPolicy.Layer> layers =
        properties.layers().stream()
            .map(layer -> buildLayer(layer, properties, layerLimiters, metrics))
            .toList();
    return new RateLimitPolicy(
        layers,
        properties.apiKeys(),
        playgroundLimiters(properties.playground(), clock, metrics),
        new RateLimitPolicy.StoreFailure(
            properties.redisFailure(), metrics.redisErrorCounter(), clock));
  }

  private static Map<LimiterAlgorithm, RateLimitPolicy.PlaygroundLimiter> playgroundLimiters(
      Quota quota, Clock clock, RateLimitMetrics metrics) {
    Map<LimiterAlgorithm, RateLimitPolicy.PlaygroundLimiter> limiters =
        new EnumMap<>(LimiterAlgorithm.class);
    try {
      for (LimiterAlgorithm algorithm : LimiterAlgorithm.values()) {
        limiters.put(
            algorithm,
            new RateLimitPolicy.PlaygroundLimiter(
                algorithm.inMemory(clock, quota), metrics.decisions(PLAYGROUND_LAYER, algorithm)));
      }
    } catch (IllegalStateException | IllegalArgumentException e) {
      throw layerError(PLAYGROUND_LAYER, e);
    }
    return limiters;
  }

  /** The name is part of the Redis key and a metric tag: equal names would share both. */
  private static void requireUniqueNames(List<RateLimitProperties.Layer> layers) {
    Set<String> used = new HashSet<>();
    used.add(PLAYGROUND_LAYER);
    for (RateLimitProperties.Layer layer : layers) {
      if (!used.add(layer.name())) {
        throw layerError(layer.name(), "the name is already in use");
      }
    }
  }

  private static void requireRedisSupport(List<RateLimitProperties.Layer> layers) {
    for (RateLimitProperties.Layer layer : layers) {
      if (!layer.algorithm().isRedisSupported()) {
        throw layerError(
            layer.name(),
            layer.algorithm().getSlug()
                + " has no Redis implementation; use sliding-window-counter or token-bucket");
      }
    }
  }

  private static RateLimitPolicy.Layer buildLayer(
      RateLimitProperties.Layer layer,
      RateLimitProperties properties,
      LayerLimiters layerLimiters,
      RateLimitMetrics metrics) {
    RateLimitMetrics.DecisionCounters counters = metrics.decisions(layer.name(), layer.algorithm());
    try {
      List<PathPattern> paths =
          layer.paths().stream().map(PathPatternParser.defaultInstance::parse).toList();
      String method = knownMethod(layer.method());
      if (layer.key() == KeyType.PLAN) {
        return new RateLimitPolicy.Layer(
            layer.name(),
            layer.key(),
            method,
            paths,
            null,
            planLimiters(layer, properties, layerLimiters),
            counters);
      }
      Quota quota = layer.quota();
      if (quota == null || !layer.plans().isEmpty()) {
        throw new IllegalStateException("needs a quota and no plans");
      }
      RateLimiter limiter = layerLimiters.create(layer.name(), layer.algorithm(), quota);
      return new RateLimitPolicy.Layer(
          layer.name(), layer.key(), method, paths, limiter, Map.of(), counters);
    } catch (IllegalStateException | IllegalArgumentException e) {
      throw layerError(layer.name(), e);
    }
  }

  /** Upper-cases {@code configured}; {@code null} stays {@code null} and matches every method. */
  private static @Nullable String knownMethod(@Nullable String configured) {
    if (configured == null) {
      return null;
    }
    HttpMethod method = HttpMethod.valueOf(configured.toUpperCase(Locale.ROOT));
    List<HttpMethod> known = List.of(HttpMethod.values());
    if (!known.contains(method)) {
      throw new IllegalStateException(
          "unknown HTTP method '" + configured + "', expected one of " + known);
    }
    return method.name();
  }

  private static Map<String, RateLimiter> planLimiters(
      RateLimitProperties.Layer layer,
      RateLimitProperties properties,
      LayerLimiters layerLimiters) {
    if (layer.quota() != null) {
      throw new IllegalStateException("a plan layer takes plans, not a quota");
    }
    Set<String> required = new HashSet<>();
    required.add(RateLimitPolicy.ANONYMOUS_PLAN);
    properties.apiKeys().values().stream().map(ApiKey::plan).forEach(required::add);
    Set<String> missing = new TreeSet<>(required);
    missing.removeAll(layer.plans().keySet());
    if (!missing.isEmpty()) {
      throw new IllegalStateException("missing plans " + missing);
    }
    Map<String, RateLimiter> limiters = new HashMap<>();
    for (Map.Entry<String, Quota> plan : layer.plans().entrySet()) {
      limiters.put(
          plan.getKey(), layerLimiters.create(layer.name(), layer.algorithm(), plan.getValue()));
    }
    return limiters;
  }

  private static IllegalStateException layerError(String layerName, String message) {
    return new IllegalStateException(layerPrefix(layerName) + message);
  }

  private static IllegalStateException layerError(String layerName, RuntimeException cause) {
    return new IllegalStateException(layerPrefix(layerName) + cause.getMessage(), cause);
  }

  private static String layerPrefix(String layerName) {
    return "rate limit layer '" + layerName + "': ";
  }
}
