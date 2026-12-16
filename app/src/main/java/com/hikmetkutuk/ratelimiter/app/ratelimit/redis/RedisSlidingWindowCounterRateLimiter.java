package com.hikmetkutuk.ratelimiter.app.ratelimit.redis;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * Sliding window counter in Redis ({@code scripts/sliding_window_counter.lua}); decides exactly
 * like the in-memory {@code SlidingWindowCounterRateLimiter}. Hash fields: {@code start, prev,
 * cur}.
 */
public final class RedisSlidingWindowCounterRateLimiter extends RedisRateLimiter {

  private static final RedisScript<List<Long>> SCRIPT = loadScript("sliding_window_counter.lua");

  public RedisSlidingWindowCounterRateLimiter(
      StringRedisTemplate redis, String keyPrefix, long limit, Duration window) {
    this(redis, keyPrefix, limit, window, null);
  }

  RedisSlidingWindowCounterRateLimiter(
      StringRedisTemplate redis,
      String keyPrefix,
      long limit,
      Duration window,
      @Nullable LongSupplier testClock) {
    super(
        redis,
        SCRIPT,
        keyPrefix,
        limit,
        List.of(Long.toString(limit), Long.toString(positiveMillis(window))),
        testClock);
  }

  private static long positiveMillis(Duration window) {
    long millis = Objects.requireNonNull(window, "window").toMillis();
    if (millis < 1) {
      throw new IllegalArgumentException("window must be at least 1 ms");
    }
    return millis;
  }
}
