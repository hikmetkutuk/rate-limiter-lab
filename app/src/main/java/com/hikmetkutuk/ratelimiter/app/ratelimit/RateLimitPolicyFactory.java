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
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Builds a {@link RateLimitPolicy} from the configuration and rejects combinations that Bean
 * Validation cannot see. Every problem is an {@link IllegalStateException} naming the layer, which
 * stops the application at startup.
 */
public final class RateLimitPolicyFactory {

  /** {@code layer} tag of the {@code /demo/{algorithm}} counters. */
  static final String PLAYGROUND_LAYER = "playground";

  private RateLimitPolicyFactory() {}

  /**
   * @param layerLimiters creates the layer limiters; must match {@code properties.store()}
   * @param clock clock of the in-memory playground limiters
   */
  public static RateLimitPolicy create(
      RateLimitProperties properties,
      LayerLimiters layerLimiters,
      Clock clock,
      RateLimitMetrics metrics) {
    if (properties.store() == Store.REDIS) {
      requireRedisSupport(properties.layers());
    }
    List<RateLimitPolicy.Layer> layers =
        properties.layers().stream()
            .map(layer -> buildLayer(layer, properties, layerLimiters, metrics))
            .toList();
    Map<LimiterAlgorithm, RateLimitPolicy.PlaygroundLimiter> playgroundLimiters =
        new EnumMap<>(LimiterAlgorithm.class);
    for (LimiterAlgorithm algorithm : LimiterAlgorithm.values()) {
      playgroundLimiters.put(
          algorithm,
          new RateLimitPolicy.PlaygroundLimiter(
              algorithm.inMemory(clock, properties.playground()),
              metrics.decisions(PLAYGROUND_LAYER, algorithm)));
    }
    return new RateLimitPolicy(
        layers,
        properties.apiKeys(),
        playgroundLimiters,
        new RateLimitPolicy.StoreFailure(properties.redisFailure(), metrics.redisErrorCounter()));
  }

  private static void requireRedisSupport(List<RateLimitProperties.Layer> layers) {
    for (RateLimitProperties.Layer layer : layers) {
      if (!layer.algorithm().isRedisSupported()) {
        throw layerError(
            layer,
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
    List<PathPattern> paths =
        layer.paths().stream().map(PathPatternParser.defaultInstance::parse).toList();
    String configured = layer.method();
    String method = configured == null ? null : configured.toUpperCase(Locale.ROOT);
    try {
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
      throw layerError(layer, e);
    }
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

  private static IllegalStateException layerError(RateLimitProperties.Layer layer, String message) {
    return new IllegalStateException(layerPrefix(layer) + message);
  }

  private static IllegalStateException layerError(
      RateLimitProperties.Layer layer, RuntimeException cause) {
    return new IllegalStateException(layerPrefix(layer) + cause.getMessage(), cause);
  }

  private static String layerPrefix(RateLimitProperties.Layer layer) {
    return "rate limit layer '" + layer.name() + "': ";
  }
}
