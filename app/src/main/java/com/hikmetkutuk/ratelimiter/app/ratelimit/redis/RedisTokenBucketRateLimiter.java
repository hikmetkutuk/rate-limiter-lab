package com.hikmetkutuk.ratelimiter.app.ratelimit.redis;

import java.util.List;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * Token bucket in Redis ({@code scripts/token_bucket.lua}); decides exactly like the in-memory
 * {@code TokenBucketRateLimiter}. Hash fields: {@code tokens, ts}.
 */
public final class RedisTokenBucketRateLimiter extends RedisRateLimiter {

  private static final RedisScript<List<Long>> SCRIPT = loadScript("token_bucket.lua");

  public RedisTokenBucketRateLimiter(
      StringRedisTemplate redis, String keyPrefix, long capacity, double refillPerSecond) {
    this(redis, keyPrefix, capacity, refillPerSecond, null);
  }

  RedisTokenBucketRateLimiter(
      StringRedisTemplate redis,
      String keyPrefix,
      long capacity,
      double refillPerSecond,
      @Nullable LongSupplier testClock) {
    super(
        redis,
        SCRIPT,
        keyPrefix,
        capacity,
        List.of(Long.toString(capacity), positiveRate(refillPerSecond)),
        testClock);
  }

  private static String positiveRate(double perSecond) {
    if (!Double.isFinite(perSecond) || perSecond <= 0) {
      throw new IllegalArgumentException("refillPerSecond must be a positive finite number");
    }
    // Shortest text that parses back to the same double, so Lua computes with the same rate.
    return Double.toString(perSecond);
  }
}
