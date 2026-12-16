package com.hikmetkutuk.ratelimiter.app.ratelimit.redis;

import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitStoreException;
import com.hikmetkutuk.ratelimiter.core.Decision;
import com.hikmetkutuk.ratelimiter.core.RateLimiter;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * Runs one Lua script per request against a single hash key. The script reads, computes and writes
 * in one step, so concurrent requests from any number of instances cannot interleave (unlike {@code
 * GET} followed by {@code SET}).
 *
 * <p>Script contract: {@code KEYS[1]} is the key, {@code ARGV} is the algorithm parameters followed
 * by {@code permits} and {@code now_ms}; the reply is {@code {allowed, remaining, reset_at_ms,
 * retry_after_ms}}. {@code now_ms} is empty in the application, so the script takes the time from
 * Redis {@code TIME} and instance clocks never matter; tests fill it in to share a clock with the
 * in-memory limiter.
 */
public abstract sealed class RedisRateLimiter implements RateLimiter
    permits RedisTokenBucketRateLimiter, RedisSlidingWindowCounterRateLimiter {

  private static final String TIME_FROM_REDIS = "";
  private static final int REPLY_SIZE = 4;

  private final StringRedisTemplate redis;
  private final RedisScript<List<Long>> script;
  private final String keyPrefix;
  private final long limit;
  private final List<String> parameters;
  private final @Nullable LongSupplier testClock;

  /**
   * @param keyPrefix prepended to every key, such as {@code rl:plan:token-bucket:}
   * @param parameters algorithm parameters, in script order
   * @param testClock epoch millis sent as {@code now_ms}; {@code null} uses Redis {@code TIME}
   */
  RedisRateLimiter(
      StringRedisTemplate redis,
      RedisScript<List<Long>> script,
      String keyPrefix,
      long limit,
      List<String> parameters,
      @Nullable LongSupplier testClock) {
    if (limit < 1) {
      throw new IllegalArgumentException("limit must be >= 1");
    }
    this.redis = Objects.requireNonNull(redis, "redis");
    this.script = script;
    this.keyPrefix = Objects.requireNonNull(keyPrefix, "keyPrefix");
    this.limit = limit;
    this.parameters = List.copyOf(parameters);
    this.testClock = testClock;
  }

  @Override
  public final Decision tryAcquire(String key, int permits) {
    Objects.requireNonNull(key, "key");
    if (permits < 1 || permits > limit) {
      throw new IllegalArgumentException("permits must be in [1, " + limit + "]");
    }
    List<String> args = new ArrayList<>(parameters);
    args.add(Integer.toString(permits));
    args.add(now());
    List<Long> reply;
    try {
      reply = redis.execute(script, List.of(keyPrefix + key), args.toArray());
    } catch (DataAccessException e) {
      throw new RateLimitStoreException("Redis did not answer: " + e.getMessage(), e);
    }
    if (reply.size() != REPLY_SIZE) {
      throw new RateLimitStoreException("Unexpected reply from the rate limit script: " + reply);
    }
    return new Decision(
        reply.get(0) == 1L,
        limit,
        reply.get(1),
        Instant.ofEpochMilli(reply.get(2)),
        Duration.ofMillis(reply.get(3)));
  }

  /** Redis removes idle keys itself: every call sets the key's TTL to its time to idle. */
  @Override
  public final int evictIdle() {
    return 0;
  }

  private String now() {
    LongSupplier clock = testClock;
    return clock == null ? TIME_FROM_REDIS : Long.toString(clock.getAsLong());
  }

  /** Loads {@code scripts/<file>}; Spring sends it with EVALSHA and falls back to EVAL once. */
  @SuppressWarnings({"unchecked", "rawtypes"}) // RedisScript.of takes a raw List.class
  static RedisScript<List<Long>> loadScript(String file) {
    return (RedisScript) RedisScript.of(new ClassPathResource("scripts/" + file), List.class);
  }
}
