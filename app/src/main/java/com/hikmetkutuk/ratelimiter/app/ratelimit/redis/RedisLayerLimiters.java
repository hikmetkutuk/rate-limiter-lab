package com.hikmetkutuk.ratelimiter.app.ratelimit.redis;

import com.hikmetkutuk.ratelimiter.app.ratelimit.LayerLimiters;
import com.hikmetkutuk.ratelimiter.app.ratelimit.LimiterAlgorithm;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.Quota;
import com.hikmetkutuk.ratelimiter.core.RateLimiter;
import java.util.Objects;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Layer limiters for {@code ratelimit.store=redis}. Keys are {@code rl:<layer>:<algorithm>:<id>},
 * where the id is an IP, {@code client:<id>} or {@code ip:<address>}; the raw API key never reaches
 * Redis.
 */
public final class RedisLayerLimiters implements LayerLimiters {

  private static final String KEY_ROOT = "rl:";
  private static final String SEPARATOR = ":";

  private final StringRedisTemplate redis;

  public RedisLayerLimiters(StringRedisTemplate redis) {
    this.redis = Objects.requireNonNull(redis, "redis");
  }

  @Override
  public RateLimiter create(String layer, LimiterAlgorithm algorithm, Quota quota) {
    String prefix = KEY_ROOT + layer + SEPARATOR + algorithm.getSlug() + SEPARATOR;
    return switch (algorithm) {
      case TOKEN_BUCKET ->
          new RedisTokenBucketRateLimiter(redis, prefix, quota.limit(), quota.refillPerSecond());
      case SLIDING_WINDOW_COUNTER ->
          new RedisSlidingWindowCounterRateLimiter(
              redis, prefix, quota.limit(), quota.requireWindow());
      case FIXED_WINDOW, SLIDING_WINDOW_LOG, LEAKY_BUCKET ->
          throw new IllegalStateException(algorithm.getSlug() + " has no Redis implementation");
    };
  }
}
