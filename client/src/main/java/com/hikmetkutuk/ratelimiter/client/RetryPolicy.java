package com.hikmetkutuk.ratelimiter.client;

import java.time.Duration;
import java.util.Objects;

/**
 * Retry settings of {@link RetryingHttpClient}.
 *
 * @param maxAttempts total attempts including the first one, at least 1
 * @param baseDelay backoff of the first retry, positive
 * @param maxDelay upper bound of a backoff, and the longest {@code Retry-After} the client obeys;
 *     not shorter than {@code baseDelay}. It bounds one wait, not the total time of a call
 * @param jitter how backoffs are randomised
 */
public record RetryPolicy(int maxAttempts, Duration baseDelay, Duration maxDelay, Jitter jitter) {

  public static final int DEFAULT_MAX_ATTEMPTS = 4;
  public static final Duration DEFAULT_BASE_DELAY = Duration.ofMillis(500);
  public static final Duration DEFAULT_MAX_DELAY = Duration.ofSeconds(30);

  public RetryPolicy {
    Objects.requireNonNull(baseDelay, "baseDelay");
    Objects.requireNonNull(maxDelay, "maxDelay");
    Objects.requireNonNull(jitter, "jitter");
    if (maxAttempts < 1) {
      throw new IllegalArgumentException("maxAttempts must be at least 1: " + maxAttempts);
    }
    if (baseDelay.isNegative() || baseDelay.isZero()) {
      throw new IllegalArgumentException("baseDelay must be positive: " + baseDelay);
    }
    if (maxDelay.compareTo(baseDelay) < 0) {
      throw new IllegalArgumentException(
          "maxDelay " + maxDelay + " must not be shorter than baseDelay " + baseDelay);
    }
  }

  /** 4 attempts, 500 ms base delay, 30 s max delay, full jitter. */
  public static RetryPolicy defaults() {
    return new RetryPolicy(
        DEFAULT_MAX_ATTEMPTS, DEFAULT_BASE_DELAY, DEFAULT_MAX_DELAY, Jitter.FULL);
  }

  /** The same policy with another jitter mode. */
  public RetryPolicy withJitter(Jitter newJitter) {
    return new RetryPolicy(maxAttempts, baseDelay, maxDelay, newJitter);
  }
}
