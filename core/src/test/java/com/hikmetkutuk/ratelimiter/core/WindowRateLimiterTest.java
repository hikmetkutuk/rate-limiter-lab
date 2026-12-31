package com.hikmetkutuk.ratelimiter.core;

import static com.hikmetkutuk.ratelimiter.core.Algorithm.fire;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** Fixed window and sliding window log, plus the header mapping of {@link Decision}. */
class WindowRateLimiterTest {

  private static final String KEY = "client-1";
  private static final Duration TEN_SECONDS = Duration.ofSeconds(10);
  private static final Instant EPOCH = Instant.EPOCH;

  /** {@code x-ratelimit-reset} and {@code Retry-After} are whole seconds, rounded up. */
  @Test
  void decisionMapsToHeaders() {
    ManualClock clock = new ManualClock(EPOCH.plusMillis(1_500));
    var limiter = new FixedWindowRateLimiter(clock, 2, TEN_SECONDS);
    fire(limiter, KEY, 2);

    Decision decision = limiter.tryAcquire(KEY);

    assertThat(decision.limit()).isEqualTo(2);
    assertThat(decision.remaining()).isZero();
    assertThat(decision.resetEpochSeconds()).isEqualTo(10);
    assertThat(decision.retryAfter()).isEqualTo(Duration.ofMillis(8_500));
    assertThat(decision.retryAfterSeconds()).isEqualTo(9);
  }

  @Test
  void fixedWindowRestartsOnTheBoundary() {
    ManualClock clock = new ManualClock(EPOCH.plusMillis(1_500));
    var limiter = new FixedWindowRateLimiter(clock, 2, TEN_SECONDS);
    fire(limiter, KEY, 2);

    clock.set(EPOCH.plusMillis(9_999));
    assertThat(limiter.tryAcquire(KEY).allowed()).isFalse();
    clock.set(EPOCH.plusSeconds(10));
    assertThat(fire(limiter, KEY, 3)).isEqualTo(2);
  }

  /** The request fits once enough of the oldest entries have left the window. */
  @Test
  void slidingWindowLogWaitsForTheOldestEntries() {
    ManualClock clock = new ManualClock(EPOCH);
    var limiter = new SlidingWindowLogRateLimiter(clock, 3, TEN_SECONDS);
    for (int second = 0; second < 3; second++) {
      clock.set(EPOCH.plusSeconds(second));
      limiter.tryAcquire(KEY);
    }
    clock.set(EPOCH.plusSeconds(5));

    Decision single = limiter.tryAcquire(KEY);
    assertThat(single.retryAfter()).isEqualTo(Duration.ofSeconds(5));
    assertThat(single.resetAt()).isEqualTo(EPOCH.plusSeconds(12));

    Decision pair = limiter.tryAcquire(KEY, 2);
    assertThat(pair.retryAfter()).isEqualTo(Duration.ofSeconds(6));
  }

  /** An entry added after the clock stepped back must not hide the later ones from eviction. */
  @Test
  void slidingWindowLogKeepsLaterEntriesWhenTheClockStepsBack() {
    ManualClock clock = new ManualClock(EPOCH.plusSeconds(60));
    var limiter = new SlidingWindowLogRateLimiter(clock, 3, TEN_SECONDS);
    fire(limiter, KEY, 2);
    clock.set(EPOCH.plusSeconds(30));
    fire(limiter, KEY, 1);
    clock.set(EPOCH.plusSeconds(60));

    assertThat(limiter.evictIdle()).isZero();
    assertThat(limiter.tryAcquire(KEY).allowed()).isFalse();
  }
}
