package com.hikmetkutuk.ratelimiter.core;

import java.time.Duration;
import java.time.Instant;

/**
 * Result of a {@code tryAcquire} call; maps one-to-one to the rate limit HTTP headers.
 *
 * @param allowed whether the request passed
 * @param limit {@code x-ratelimit-limit}
 * @param remaining {@code x-ratelimit-remaining}, left after this request
 * @param resetAt the moment the quota is fully restored, written as {@code x-ratelimit-reset}
 *     (epoch seconds)
 * @param retryAfter for a rejected request, the earliest time the same request can pass ({@code
 *     Retry-After}); zero for an allowed request
 */
public record Decision(
    boolean allowed, long limit, long remaining, Instant resetAt, Duration retryAfter) {

  /** {@code resetAt} in epoch seconds, rounded up. */
  public long resetEpochSeconds() {
    return Math.ceilDiv(resetAt.toEpochMilli(), 1000);
  }

  /** {@code retryAfter} in seconds, rounded up. */
  public long retryAfterSeconds() {
    return Math.ceilDiv(retryAfter.toMillis(), 1000);
  }
}
