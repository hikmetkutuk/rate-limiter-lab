package com.hikmetkutuk.ratelimiter.app.ratelimit;

import com.hikmetkutuk.ratelimiter.core.Decision;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Micrometer meters of the rate limiter. Tags are limited to layer, algorithm and outcome: client
 * ids, IPs and API keys never become tags, so cardinality stays fixed and no key leaks into the
 * metrics backend.
 */
public final class RateLimitMetrics {

  /** Decisions, tagged {@code layer}, {@code algorithm} and {@code outcome}. */
  public static final String REQUESTS = "ratelimit.requests";

  /** Limiter keys removed by the idle key cleanup. */
  public static final String EVICTED_KEYS = "ratelimit.evicted.keys";

  /** Decisions that failed because Redis did not answer; the (throttled) log names the layer. */
  public static final String REDIS_ERRORS = "ratelimit.redis.errors";

  static final String LAYER_TAG = "layer";
  static final String ALGORITHM_TAG = "algorithm";
  static final String OUTCOME_TAG = "outcome";
  static final String ALLOWED = "allowed";
  static final String REJECTED = "rejected";

  private final MeterRegistry registry;
  private final Counter evictedKeys;
  private final Counter redisErrors;

  public RateLimitMetrics(MeterRegistry registry) {
    this.registry = registry;
    this.evictedKeys =
        Counter.builder(EVICTED_KEYS)
            .description("Limiter keys removed because their state was back to initial")
            .register(registry);
    this.redisErrors =
        Counter.builder(REDIS_ERRORS)
            .description("Rate limit decisions that failed because Redis did not answer")
            .register(registry);
  }

  /**
   * Registers the allowed/rejected pair of a layer up front, so both series exist at zero before
   * the first request.
   */
  DecisionCounters decisions(String layer, LimiterAlgorithm algorithm) {
    return new DecisionCounters(
        decisionCounter(layer, algorithm, ALLOWED), decisionCounter(layer, algorithm, REJECTED));
  }

  Counter redisErrorCounter() {
    return redisErrors;
  }

  void recordEviction(int removedKeys) {
    evictedKeys.increment(removedKeys);
  }

  private Counter decisionCounter(String layer, LimiterAlgorithm algorithm, String outcome) {
    return Counter.builder(REQUESTS)
        .description("Rate limit decisions")
        .tag(LAYER_TAG, layer)
        .tag(ALGORITHM_TAG, algorithm.getSlug())
        .tag(OUTCOME_TAG, outcome)
        .register(registry);
  }

  /** Counters of one layer (or one playground algorithm). */
  record DecisionCounters(Counter allowed, Counter rejected) {

    /** Counts {@code decision} and returns it unchanged. */
    Decision count(Decision decision) {
      (decision.allowed() ? allowed : rejected).increment();
      return decision;
    }
  }
}
