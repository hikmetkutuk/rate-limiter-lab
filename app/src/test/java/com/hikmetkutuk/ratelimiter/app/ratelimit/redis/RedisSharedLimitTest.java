package com.hikmetkutuk.ratelimiter.app.ratelimit.redis;

import static org.assertj.core.api.Assertions.assertThat;

import com.hikmetkutuk.ratelimiter.core.RateLimiter;
import com.hikmetkutuk.ratelimiter.core.TokenBucketRateLimiter;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

/**
 * Several application instances, each with its own Redis connection, share one limit. Plain {@code
 * GET} + {@code SET} would let more through; {@code docs/guide/03-distributed.md} has a command
 * that shows the race. It is not tested, because its result changes on every run.
 */
class RedisSharedLimitTest {

  private static final String PREFIX = "rl:shared:" + System.nanoTime() + ":";
  private static final String KEY = "client-1";
  private static final double ONE_PER_MINUTE = 1.0 / 60;
  private static final int ROUND_ROBIN_REQUESTS = 30;

  private final List<LettuceConnectionFactory> connections = new ArrayList<>();

  @AfterEach
  void disconnect() {
    connections.forEach(LettuceConnectionFactory::destroy);
  }

  /** 16 instances × 100 requests against a limit of 100: exactly 100 pass. */
  @Test
  void concurrentInstancesNeverExceedTheLimit() {
    int instances = 16;
    List<RateLimiter> limiters = new ArrayList<>();
    for (int i = 0; i < instances; i++) {
      limiters.add(instance("atomic", 100));
    }
    AtomicInteger allowed = new AtomicInteger();

    try (ExecutorService pool = Executors.newFixedThreadPool(instances)) {
      for (RateLimiter limiter : limiters) {
        pool.submit(() -> {
          for (int i = 0; i < 100; i++) {
            if (limiter.tryAcquire(KEY).allowed()) {
              allowed.incrementAndGet();
            }
          }
        });
      }
    }

    assertThat(allowed).hasValue(100);
  }

  /** "N servers × limit": two in-memory instances let 20 through, two Redis instances 10. */
  @Test
  void twoInstancesShareTheLimitOnlyInRedis() {
    List<RateLimiter> inMemory =
        List.of(
            new TokenBucketRateLimiter(Clock.systemUTC(), 10, ONE_PER_MINUTE),
            new TokenBucketRateLimiter(Clock.systemUTC(), 10, ONE_PER_MINUTE));
    List<RateLimiter> shared = List.of(instance("two", 10), instance("two", 10));

    assertThat(roundRobin(inMemory)).isEqualTo(20);
    assertThat(roundRobin(shared)).isEqualTo(10);
  }

  private RateLimiter instance(String test, long capacity) {
    LettuceConnectionFactory connection = RedisTestContainer.newConnection();
    connections.add(connection);
    return new RedisTokenBucketRateLimiter(
        RedisTestContainer.template(connection), PREFIX + test + ":", capacity, ONE_PER_MINUTE);
  }

  private static int roundRobin(List<RateLimiter> instances) {
    int allowed = 0;
    for (int i = 0; i < ROUND_ROBIN_REQUESTS; i++) {
      if (instances.get(i % instances.size()).tryAcquire(KEY).allowed()) {
        allowed++;
      }
    }
    return allowed;
  }
}
