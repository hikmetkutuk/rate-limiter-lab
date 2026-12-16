package com.hikmetkutuk.ratelimiter.app.ratelimit;

import com.hikmetkutuk.ratelimiter.core.Decision;
import org.jspecify.annotations.Nullable;

/**
 * Result of running a request through the layers.
 *
 * @param status what to do with the request
 * @param decision decision whose values go into the {@code x-ratelimit-*} headers: the rejecting
 *     layer's, otherwise the one with the lowest {@code remaining}; {@code null} when no layer
 *     applied
 */
public record RateLimitOutcome(Status status, @Nullable Decision decision) {

  /** What the filter does with the request. */
  public enum Status {
    ALLOWED,
    RATE_LIMITED,
    INVALID_API_KEY,
    /** The limiter store failed and {@code ratelimit.redis-failure} is {@code fail-closed}. */
    STORE_UNAVAILABLE
  }

  static RateLimitOutcome allowed(@Nullable Decision tightest) {
    return new RateLimitOutcome(Status.ALLOWED, tightest);
  }

  static RateLimitOutcome rateLimited(Decision rejection) {
    return new RateLimitOutcome(Status.RATE_LIMITED, rejection);
  }

  static RateLimitOutcome invalidApiKey(@Nullable Decision tightest) {
    return new RateLimitOutcome(Status.INVALID_API_KEY, tightest);
  }

  static RateLimitOutcome storeUnavailable() {
    return new RateLimitOutcome(Status.STORE_UNAVAILABLE, null);
  }
}
