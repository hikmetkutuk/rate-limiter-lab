package com.hikmetkutuk.ratelimiter.core;

import static com.hikmetkutuk.ratelimiter.core.Algorithm.fire;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class SlidingWindowCounterRateLimiterTest {

  private static final String KEY = "client-1";
  private static final Duration MINUTE = Duration.ofMinutes(1);
  private static final Instant EPOCH = Instant.EPOCH;

  /** The article's example: 42 × 0.75 + 18 = 49.5 ≤ 50 passes, the 19th request (50.5) fails. */
  @Test
  void articleExample() {
    ManualClock clock = new ManualClock(EPOCH.plusSeconds(30));
    var limiter = new SlidingWindowCounterRateLimiter(clock, 50, MINUTE);
    fire(limiter, KEY, 42);
    clock.set(EPOCH.plusSeconds(75)); // 25% into the second window

    assertThat(fire(limiter, KEY, 17)).isEqualTo(17);

    Decision eighteenth = limiter.tryAcquire(KEY);
    assertThat(eighteenth.allowed()).isTrue();
    assertThat(eighteenth.remaining()).isZero();

    Decision nineteenth = limiter.tryAcquire(KEY);
    assertThat(nineteenth.allowed()).isFalse();
    assertThat(nineteenth.retryAfter()).isEqualTo(Duration.ofMillis(715));
    assertThat(nineteenth.resetAt()).isEqualTo(EPOCH.plusSeconds(180));

    clock.advance(Duration.ofMillis(715));
    assertThat(limiter.tryAcquire(KEY).allowed()).isTrue();
  }

  @Test
  void previousWindowIsForgottenAfterAGap() {
    ManualClock clock = new ManualClock(EPOCH);
    var limiter = new SlidingWindowCounterRateLimiter(clock, 10, MINUTE);
    fire(limiter, KEY, 10);

    clock.set(EPOCH.plusSeconds(120)); // two windows later: nothing carries over
    assertThat(fire(limiter, KEY, 11)).isEqualTo(10);
  }

  @Test
  void keyIsKeptWhileThePreviousWindowStillCounts() {
    ManualClock clock = new ManualClock(EPOCH);
    var limiter = new SlidingWindowCounterRateLimiter(clock, 3, MINUTE);
    fire(limiter, KEY, 3);

    clock.advance(MINUTE);
    assertThat(limiter.evictIdle()).isZero();
    clock.advance(MINUTE);
    assertThat(limiter.evictIdle()).isEqualTo(1);
  }
}
