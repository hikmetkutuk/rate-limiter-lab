package com.hikmetkutuk.ratelimiter.client;

import java.time.Duration;
import java.util.Objects;
import java.util.random.RandomGenerator;

/**
 * Retry delays: exponential backoff with {@link Jitter}, and the jittered wait after a {@code
 * Retry-After}. Every formula of the client lives here; given the same random generator state the
 * results are deterministic.
 */
public final class BackoffCalculator {

  /** Upper bound of the random part of {@link Jitter#ADDITIVE}, as in the blog post. */
  static final long ADDITIVE_JITTER_BOUND_MILLIS = 1_000;

  private final RetryPolicy policy;
  private final RandomGenerator random;

  public BackoffCalculator(RetryPolicy policy, RandomGenerator random) {
    this.policy = Objects.requireNonNull(policy, "policy");
    this.random = Objects.requireNonNull(random, "random");
  }

  /**
   * Delay before retry {@code retry} (zero-based: 0 is the wait after the first failed attempt).
   */
  public Duration backoff(int retry) {
    long ceiling = exponentialMillis(retry);
    long millis =
        switch (policy.jitter()) {
          case FULL -> random.nextLong(ceiling + 1);
          case ADDITIVE ->
              Math.min(
                  ceiling + random.nextLong(ADDITIVE_JITTER_BOUND_MILLIS + 1),
                  policy.maxDelay().toMillis());
        };
    return Duration.ofMillis(millis);
  }

  /**
   * Wait after a {@code Retry-After}: the server's value plus {@code random(0, baseDelay)}, so the
   * clients rejected in the same window do not all return in the same millisecond.
   */
  public Duration afterRetryAfter(Duration retryAfter) {
    return retryAfter.plusMillis(random.nextLong(policy.baseDelay().toMillis() + 1));
  }

  /** {@code min(maxDelay, baseDelay × 2^retry)} in milliseconds: the backoff without jitter. */
  long exponentialMillis(int retry) {
    if (retry < 0) {
      throw new IllegalArgumentException("retry must not be negative: " + retry);
    }
    long base = policy.baseDelay().toMillis();
    long max = policy.maxDelay().toMillis();
    // Shifting stops at the cap, so large retry indexes cannot overflow.
    if (retry >= Long.SIZE - 1 || base > max >> retry) {
      return max;
    }
    return Math.min(max, base << retry);
  }
}
