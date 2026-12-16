package com.hikmetkutuk.ratelimiter.core;

/**
 * Common contract for every rate limiter: the in-memory algorithms in this module and the Redis
 * implementations in {@code app} behave the same way behind this interface.
 *
 * <p>{@code permits} is always 1 in the first release; it is reserved for resource (token) based
 * limits.
 */
public interface RateLimiter {

  /**
   * Requests {@code permits} permits for {@code key}.
   *
   * @throws IllegalArgumentException if {@code permits < 1} or greater than the limit (the request
   *     could never be satisfied)
   */
  Decision tryAcquire(String key, int permits);

  /** Requests a single permit for {@code key}. */
  default Decision tryAcquire(String key) {
    return tryAcquire(key, 1);
  }

  /**
   * Removes keys whose state has returned to the initial state. A removed key starts again from
   * that same state, so eviction never changes a decision.
   *
   * @return the number of removed keys
   */
  int evictIdle();
}
