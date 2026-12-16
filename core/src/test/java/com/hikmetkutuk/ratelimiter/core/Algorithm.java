package com.hikmetkutuk.ratelimiter.core;

import java.time.Clock;
import java.time.Duration;

/**
 * The five algorithms configured for the same nominal rate: {@code limit} requests per {@code
 * window}. Buckets get {@code limit} capacity and refill/leak {@code limit / window}.
 */
enum Algorithm {
  FIXED_WINDOW {
    @Override
    RateLimiter create(Clock clock, long limit, Duration window) {
      return new FixedWindowRateLimiter(clock, limit, window);
    }
  },
  SLIDING_WINDOW_LOG {
    @Override
    RateLimiter create(Clock clock, long limit, Duration window) {
      return new SlidingWindowLogRateLimiter(clock, limit, window);
    }
  },
  SLIDING_WINDOW_COUNTER {
    @Override
    RateLimiter create(Clock clock, long limit, Duration window) {
      return new SlidingWindowCounterRateLimiter(clock, limit, window);
    }
  },
  TOKEN_BUCKET {
    @Override
    RateLimiter create(Clock clock, long limit, Duration window) {
      return new TokenBucketRateLimiter(clock, limit, ratePerSecond(limit, window));
    }
  },
  LEAKY_BUCKET {
    @Override
    RateLimiter create(Clock clock, long limit, Duration window) {
      return new LeakyBucketRateLimiter(clock, limit, ratePerSecond(limit, window));
    }
  };

  abstract RateLimiter create(Clock clock, long limit, Duration window);

  private static double ratePerSecond(long limit, Duration window) {
    return limit * 1000.0 / window.toMillis();
  }

  /** Sends {@code count} single-permit requests and returns how many were allowed. */
  static int fire(RateLimiter limiter, String key, int count) {
    int allowed = 0;
    for (int i = 0; i < count; i++) {
      if (limiter.tryAcquire(key).allowed()) {
        allowed++;
      }
    }
    return allowed;
  }
}
