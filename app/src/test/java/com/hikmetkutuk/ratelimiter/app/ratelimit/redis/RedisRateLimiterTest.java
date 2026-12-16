package com.hikmetkutuk.ratelimiter.app.ratelimit.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.awaitility.Awaitility.await;

import com.hikmetkutuk.ratelimiter.core.Decision;
import com.hikmetkutuk.ratelimiter.core.ManualClock;
import com.hikmetkutuk.ratelimiter.core.RateLimiter;
import com.hikmetkutuk.ratelimiter.core.SlidingWindowCounterRateLimiter;
import com.hikmetkutuk.ratelimiter.core.TokenBucketRateLimiter;
import java.time.Duration;
import java.time.Instant;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/** The Lua scripts against a real Redis, compared with the in-memory limiters of {@code core}. */
class RedisRateLimiterTest {

  private static final String PREFIX = "rl:test:";
  private static final String KEY = "client-1";
  private static final Instant EPOCH = Instant.EPOCH;
  private static final Duration MINUTE = Duration.ofMinutes(1);
  private static final int STEPS = 5_000;

  private static LettuceConnectionFactory connection;
  private static StringRedisTemplate redis;

  @BeforeAll
  static void connect() {
    connection = RedisTestContainer.newConnection();
    redis = RedisTestContainer.template(connection);
  }

  @AfterAll
  static void disconnect() {
    connection.destroy();
  }

  @BeforeEach
  void emptyRedis() {
    RedisTestContainer.flushAll(redis);
  }

  /** 1.66… tokens per second has no exact decimal form: the stored tokens must not lose bits. */
  @Test
  void tokenBucketDecidesExactlyLikeTheCore() {
    ManualClock clock = new ManualClock(EPOCH);
    double refillPerSecond = 10.0 / 6;
    var core = new TokenBucketRateLimiter(clock, 10, refillPerSecond);
    var lua = new RedisTokenBucketRateLimiter(redis, PREFIX, 10, refillPerSecond, clock::millis);

    assertSameDecisions(core, lua, clock, 1_500, 4);
  }

  @Test
  void slidingWindowCounterDecidesExactlyLikeTheCore() {
    ManualClock clock = new ManualClock(EPOCH);
    Duration window = Duration.ofSeconds(1);
    var core = new SlidingWindowCounterRateLimiter(clock, 10, window);
    var lua = new RedisSlidingWindowCounterRateLimiter(redis, PREFIX, 10, window, clock::millis);

    assertSameDecisions(core, lua, clock, 300, 3);
  }

  /** The article's example in Redis: 42 × 0.75 + 18 = 49.5 passes, the 19th waits 715 ms. */
  @Test
  void slidingWindowCounterArticleExample() {
    ManualClock clock = new ManualClock(EPOCH.plusSeconds(30));
    var lua = new RedisSlidingWindowCounterRateLimiter(redis, PREFIX, 50, MINUTE, clock::millis);
    assertThat(fire(lua, 42)).isEqualTo(42);
    clock.set(EPOCH.plusSeconds(75));

    assertThat(fire(lua, 18)).isEqualTo(18);
    Decision nineteenth = lua.tryAcquire(KEY);

    assertThat(nineteenth.allowed()).isFalse();
    assertThat(nineteenth.retryAfter()).isEqualTo(Duration.ofMillis(715));
    assertThat(nineteenth.resetAt()).isEqualTo(EPOCH.plusSeconds(180));
  }

  /** TTL = time until the bucket is full again; then Redis drops the key by itself. */
  @Test
  void emptyBucketExpiresOnceItIsFullAgain() {
    var lua = new RedisTokenBucketRateLimiter(redis, PREFIX, 2, 20.0);
    fire(lua, 2);

    assertThat(redis.getExpire(PREFIX + KEY, TimeUnit.MILLISECONDS)).isBetween(1L, 100L);
    await()
        .atMost(Duration.ofSeconds(2))
        .pollInterval(Duration.ofMillis(20))
        .until(() -> !Boolean.TRUE.equals(redis.hasKey(PREFIX + KEY)));
  }

  /** TTL = start + 2W − now: after that both counts have faded out. */
  @Test
  void counterKeyLivesUntilBothWindowsHavePassed() {
    ManualClock clock = new ManualClock(EPOCH.plusSeconds(30));
    var lua = new RedisSlidingWindowCounterRateLimiter(redis, PREFIX, 10, MINUTE, clock::millis);
    lua.tryAcquire(KEY);

    assertThat(redis.getExpire(PREFIX + KEY, TimeUnit.MILLISECONDS)).isBetween(89_000L, 90_000L);
  }

  /** Without a test clock the script reads Redis TIME, not the application's clock. */
  @Test
  void usesRedisTimeWhenNoClockIsGiven() {
    var lua = new RedisTokenBucketRateLimiter(redis, PREFIX, 5, 1.0);
    long before = System.currentTimeMillis();

    Decision decision = lua.tryAcquire(KEY);

    // One token spent at one token per second: full again one second after "now".
    assertThat(decision.resetAt().toEpochMilli() - before).isBetween(0L, 2_000L);
  }

  @Test
  void permitsOutsideTheLimitAreRejectedBeforeRedisIsCalled() {
    var lua = new RedisTokenBucketRateLimiter(redis, PREFIX, 5, 1.0);

    assertThatIllegalArgumentException().isThrownBy(() -> lua.tryAcquire(KEY, 0));
    assertThatIllegalArgumentException().isThrownBy(() -> lua.tryAcquire(KEY, 6));
    assertThat(redis.hasKey(PREFIX + KEY)).isFalse();
  }

  @Test
  void evictIdleLeavesCleanupToRedis() {
    var lua = new RedisTokenBucketRateLimiter(redis, PREFIX, 5, 1.0);
    lua.tryAcquire(KEY);

    assertThat(lua.evictIdle()).isZero();
  }

  private static void assertSameDecisions(
      RateLimiter core, RateLimiter lua, ManualClock clock, int maxStepMillis, int maxPermits) {
    Random random = new Random(42);
    for (int step = 0; step < STEPS; step++) {
      clock.advance(Duration.ofMillis(random.nextInt(maxStepMillis)));
      int permits = 1 + random.nextInt(maxPermits);
      Decision expected = core.tryAcquire(KEY, permits);

      assertThat(lua.tryAcquire(KEY, permits)).as("step %d", step).isEqualTo(expected);
    }
  }

  private static int fire(RateLimiter limiter, int count) {
    int allowed = 0;
    for (int i = 0; i < count; i++) {
      if (limiter.tryAcquire(KEY).allowed()) {
        allowed++;
      }
    }
    return allowed;
  }
}
