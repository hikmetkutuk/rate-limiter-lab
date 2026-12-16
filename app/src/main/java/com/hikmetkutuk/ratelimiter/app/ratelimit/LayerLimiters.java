package com.hikmetkutuk.ratelimiter.app.ratelimit;

import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.Quota;
import com.hikmetkutuk.ratelimiter.core.RateLimiter;
import java.time.Clock;

/**
 * Creates the limiters of the configured layers; {@code ratelimit.store} decides which
 * implementation is used. The {@code /demo/{algorithm}} playground is always in memory.
 */
@FunctionalInterface
public interface LayerLimiters {

  /**
   * @param layer layer name, part of the Redis key
   * @throws IllegalStateException if the store has no implementation of {@code algorithm}
   */
  RateLimiter create(String layer, LimiterAlgorithm algorithm, Quota quota);

  /** State lives in this process; every instance counts on its own. */
  static LayerLimiters inMemory(Clock clock) {
    return (_, algorithm, quota) -> algorithm.inMemory(clock, quota);
  }
}
