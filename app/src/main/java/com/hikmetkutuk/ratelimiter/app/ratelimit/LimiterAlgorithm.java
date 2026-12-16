package com.hikmetkutuk.ratelimiter.app.ratelimit;

import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.Quota;
import com.hikmetkutuk.ratelimiter.core.FixedWindowRateLimiter;
import com.hikmetkutuk.ratelimiter.core.LeakyBucketRateLimiter;
import com.hikmetkutuk.ratelimiter.core.RateLimiter;
import com.hikmetkutuk.ratelimiter.core.SlidingWindowCounterRateLimiter;
import com.hikmetkutuk.ratelimiter.core.SlidingWindowLogRateLimiter;
import com.hikmetkutuk.ratelimiter.core.TokenBucketRateLimiter;
import java.time.Clock;
import java.util.Arrays;
import java.util.Optional;

/**
 * The five algorithms by their configuration and URL name ({@code sliding-window-counter}). Spring
 * binds {@code sliding-window-counter} to {@link #SLIDING_WINDOW_COUNTER}; an unknown name fails
 * the binding at startup.
 */
public enum LimiterAlgorithm {
  FIXED_WINDOW("fixed-window", false),
  SLIDING_WINDOW_LOG("sliding-window-log", false),
  SLIDING_WINDOW_COUNTER("sliding-window-counter", true),
  TOKEN_BUCKET("token-bucket", true),
  LEAKY_BUCKET("leaky-bucket", false);

  private final String slug;
  private final boolean redisSupported;

  LimiterAlgorithm(String slug, boolean redisSupported) {
    this.slug = slug;
    this.redisSupported = redisSupported;
  }

  public String getSlug() {
    return slug;
  }

  /** Whether a Redis + Lua implementation exists for this algorithm. */
  public boolean isRedisSupported() {
    return redisSupported;
  }

  public static Optional<LimiterAlgorithm> fromSlug(String slug) {
    return Arrays.stream(values()).filter(a -> a.slug.equals(slug)).findFirst();
  }

  /** Creates the in-memory limiter for {@code quota}. */
  public RateLimiter inMemory(Clock clock, Quota quota) {
    return switch (this) {
      case FIXED_WINDOW -> new FixedWindowRateLimiter(clock, quota.limit(), quota.requireWindow());
      case SLIDING_WINDOW_LOG ->
          new SlidingWindowLogRateLimiter(clock, quota.limit(), quota.requireWindow());
      case SLIDING_WINDOW_COUNTER ->
          new SlidingWindowCounterRateLimiter(clock, quota.limit(), quota.requireWindow());
      case TOKEN_BUCKET ->
          new TokenBucketRateLimiter(clock, quota.limit(), quota.refillPerSecond());
      case LEAKY_BUCKET ->
          new LeakyBucketRateLimiter(clock, quota.limit(), quota.refillPerSecond());
    };
  }
}
