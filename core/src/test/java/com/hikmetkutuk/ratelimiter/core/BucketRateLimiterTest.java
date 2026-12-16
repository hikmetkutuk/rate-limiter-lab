package com.hikmetkutuk.ratelimiter.core;

import static com.hikmetkutuk.ratelimiter.core.Algorithm.fire;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.within;

import java.time.Duration;
import java.time.Instant;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Token bucket and leaky bucket (counter model), including their equivalence. */
class BucketRateLimiterTest {

  private static final String KEY = "client-1";
  private static final Instant EPOCH = Instant.EPOCH;

  @Test
  void tokenBucketAllowsBurstThenRefills() {
    ManualClock clock = new ManualClock(EPOCH);
    var limiter = new TokenBucketRateLimiter(clock, 5, 1.0);

    assertThat(fire(limiter, KEY, 7)).isEqualTo(5);

    Decision rejected = limiter.tryAcquire(KEY);
    assertThat(rejected.retryAfter()).isEqualTo(Duration.ofSeconds(1));
    assertThat(rejected.resetAt()).isEqualTo(EPOCH.plusSeconds(5));

    clock.advance(Duration.ofSeconds(2));
    assertThat(fire(limiter, KEY, 5)).isEqualTo(2);
  }

  @Test
  void tokenBucketWaitsForAllRequestedPermits() {
    ManualClock clock = new ManualClock(EPOCH);
    var limiter = new TokenBucketRateLimiter(clock, 5, 1.0);
    fire(limiter, KEY, 5);

    assertThat(limiter.tryAcquire(KEY, 3).retryAfter()).isEqualTo(Duration.ofSeconds(3));
  }

  @Test
  void leakyBucketLeaksAtFixedRate() {
    ManualClock clock = new ManualClock(EPOCH);
    var limiter = new LeakyBucketRateLimiter(clock, 5, 2.0);

    assertThat(fire(limiter, KEY, 7)).isEqualTo(5);
    assertThat(limiter.tryAcquire(KEY).retryAfter()).isEqualTo(Duration.ofMillis(500));

    clock.advance(Duration.ofSeconds(1));
    assertThat(fire(limiter, KEY, 5)).isEqualTo(2);
  }

  /** In the counter model a leaky bucket makes the same decisions as a token bucket. */
  @Test
  void leakyBucketMirrorsTokenBucket() {
    ManualClock clock = new ManualClock(EPOCH);
    var token = new TokenBucketRateLimiter(clock, 5, 2.0);
    var leaky = new LeakyBucketRateLimiter(clock, 5, 2.0);
    Random random = new Random(42);

    for (int i = 0; i < 10_000; i++) {
      clock.advance(Duration.ofMillis(random.nextInt(600)));
      int permits = 1 + random.nextInt(3);
      Decision fromToken = token.tryAcquire(KEY, permits);
      Decision fromLeaky = leaky.tryAcquire(KEY, permits);
      String request = "request " + i;
      assertThat(fromLeaky.allowed()).as(request).isEqualTo(fromToken.allowed());
      assertThat(fromLeaky.remaining()).as(request).isEqualTo(fromToken.remaining());
      // Both sides round a double up to whole milliseconds, so they may differ by 1 ms.
      assertThat(fromLeaky.retryAfter().toMillis())
          .as(request)
          .isCloseTo(fromToken.retryAfter().toMillis(), within(1L));
      assertThat(fromLeaky.resetAt().toEpochMilli())
          .as(request)
          .isCloseTo(fromToken.resetAt().toEpochMilli(), within(1L));
    }
  }

  @Test
  void rejectsNonPositiveRates() {
    ManualClock clock = new ManualClock(EPOCH);

    assertThatIllegalArgumentException().isThrownBy(() -> new TokenBucketRateLimiter(clock, 5, 0));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new LeakyBucketRateLimiter(clock, 5, Double.NaN));
  }
}
