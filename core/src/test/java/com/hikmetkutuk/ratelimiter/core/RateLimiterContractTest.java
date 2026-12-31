package com.hikmetkutuk.ratelimiter.core;

import static com.hikmetkutuk.ratelimiter.core.Algorithm.fire;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Behaviour every algorithm shares, checked against all five. */
class RateLimiterContractTest {

  private static final String KEY = "client-1";
  private static final Duration MINUTE = Duration.ofMinutes(1);
  private static final Instant EPOCH = Instant.EPOCH;

  /**
   * The article's comparison table: limit 10/min, 15 requests at 59.9 s and 15 more at 60.0 s.
   * Fixed window lets 2 × limit through around the boundary, the others hold the limit.
   */
  @ParameterizedTest
  @EnumSource(Algorithm.class)
  void boundaryBurst(Algorithm algorithm) {
    ManualClock clock = new ManualClock(EPOCH.plusMillis(59_900));
    RateLimiter limiter = algorithm.create(clock, 10, MINUTE);

    int before = fire(limiter, KEY, 15);
    clock.advance(Duration.ofMillis(100));
    int after = fire(limiter, KEY, 15);

    int expected = algorithm == Algorithm.FIXED_WINDOW ? 20 : 10;
    assertThat(before + after).isEqualTo(expected);
  }

  @ParameterizedTest
  @EnumSource(Algorithm.class)
  void keysAreIndependent(Algorithm algorithm) {
    RateLimiter limiter = algorithm.create(new ManualClock(EPOCH), 3, MINUTE);

    assertThat(fire(limiter, KEY, 5)).isEqualTo(3);
    assertThat(fire(limiter, "client-2", 5)).isEqualTo(3);
  }

  @ParameterizedTest
  @EnumSource(Algorithm.class)
  void allowedDecisionHasNoRetryAfter(Algorithm algorithm) {
    RateLimiter limiter = algorithm.create(new ManualClock(EPOCH), 3, MINUTE);

    Decision decision = limiter.tryAcquire(KEY);

    assertThat(decision.allowed()).isTrue();
    assertThat(decision.limit()).isEqualTo(3);
    assertThat(decision.remaining()).isEqualTo(2);
    assertThat(decision.retryAfter()).isZero();
  }

  @ParameterizedTest
  @EnumSource(Algorithm.class)
  void rejectedRequestPassesAfterRetryAfter(Algorithm algorithm) {
    ManualClock clock = new ManualClock(EPOCH.plusSeconds(7));
    RateLimiter limiter = algorithm.create(clock, 3, MINUTE);
    fire(limiter, KEY, 3);

    Decision rejected = limiter.tryAcquire(KEY);
    assertThat(rejected.allowed()).isFalse();
    assertThat(rejected.remaining()).isZero();
    assertThat(rejected.retryAfter()).isPositive();

    clock.advance(rejected.retryAfter().minusMillis(1));
    assertThat(limiter.tryAcquire(KEY).allowed()).isFalse();
    clock.advance(Duration.ofMillis(1));
    assertThat(limiter.tryAcquire(KEY).allowed()).isTrue();
  }

  /** Eviction only removes reset keys, and a removed key comes back with the same behaviour. */
  @ParameterizedTest
  @EnumSource(Algorithm.class)
  void evictionKeepsBehaviour(Algorithm algorithm) {
    ManualClock clock = new ManualClock(EPOCH);
    RateLimiter limiter = algorithm.create(clock, 3, MINUTE);
    fire(limiter, KEY, 3);

    assertThat(limiter.evictIdle()).isZero();
    clock.advance(MINUTE.multipliedBy(2));
    assertThat(limiter.evictIdle()).isEqualTo(1);
    assertThat(((KeyedRateLimiter<?>) limiter).size()).isZero();
    assertThat(fire(limiter, KEY, 4)).isEqualTo(3);
  }

  @ParameterizedTest
  @EnumSource(Algorithm.class)
  void rejectsPermitsThatCanNeverBeGranted(Algorithm algorithm) {
    RateLimiter limiter = algorithm.create(new ManualClock(EPOCH), 3, MINUTE);

    assertThatIllegalArgumentException().isThrownBy(() -> limiter.tryAcquire(KEY, 0));
    assertThatIllegalArgumentException().isThrownBy(() -> limiter.tryAcquire(KEY, 4));
    assertThat(limiter.tryAcquire(KEY, 3).allowed()).isTrue();
  }

  @ParameterizedTest
  @EnumSource(Algorithm.class)
  void rejectsInvalidConfiguration(Algorithm algorithm) {
    Clock clock = new ManualClock(EPOCH);

    assertThatIllegalArgumentException().isThrownBy(() -> algorithm.create(clock, 0, MINUTE));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> algorithm.create(clock, 3, Duration.ZERO));
  }

  @ParameterizedTest
  @EnumSource(Algorithm.class)
  void concurrentRequestsNeverExceedLimit(Algorithm algorithm) {
    RateLimiter limiter = algorithm.create(Clock.fixed(EPOCH, ZoneOffset.UTC), 100, MINUTE);
    AtomicInteger allowed = new AtomicInteger();

    try (ExecutorService pool = Executors.newFixedThreadPool(16)) {
      for (int i = 0; i < 16; i++) {
        pool.execute(() -> allowed.addAndGet(fire(limiter, KEY, 1_000)));
      }
    }

    assertThat(allowed).hasValue(100);
  }

  /** {@code Clock.systemUTC()} can step back (NTP): spent quota must not come back with it. */
  @ParameterizedTest
  @EnumSource(Algorithm.class)
  void clockSteppingBackGrantsNoExtraQuota(Algorithm algorithm) {
    ManualClock clock = new ManualClock(EPOCH.plusSeconds(150));
    RateLimiter limiter = algorithm.create(clock, 3, MINUTE);
    fire(limiter, KEY, 3);

    clock.advance(MINUTE.negated());
    Decision rejected = limiter.tryAcquire(KEY);

    assertThat(rejected.allowed()).isFalse();
    assertThat(rejected.remaining()).isZero();
    assertThat(limiter.evictIdle()).isZero();

    clock.advance(rejected.retryAfter().minusMillis(1));
    assertThat(limiter.tryAcquire(KEY).allowed()).isFalse();
    clock.advance(Duration.ofMillis(1));
    assertThat(limiter.tryAcquire(KEY).allowed()).isTrue();
  }

  /** The time between the two clock positions has already been counted once. */
  @ParameterizedTest
  @EnumSource(Algorithm.class)
  void clockReturningAfterAStepBackGrantsNoExtraQuota(Algorithm algorithm) {
    ManualClock clock = new ManualClock(EPOCH.plusSeconds(150));
    RateLimiter limiter = algorithm.create(clock, 3, MINUTE);
    fire(limiter, KEY, 3);
    Instant resetAt = limiter.tryAcquire(KEY).resetAt();

    clock.advance(MINUTE.negated());
    assertThat(limiter.tryAcquire(KEY).resetAt()).isEqualTo(resetAt);
    clock.advance(MINUTE);

    assertThat(fire(limiter, KEY, 3)).isZero();
  }

  /**
   * Time moves on every read while many threads share one key. A request that read the time before
   * a window boundary must not be applied after one that read it later.
   */
  @ParameterizedTest
  @EnumSource(Algorithm.class)
  void concurrentRequestsHoldTheLimitAcrossWindowBoundaries(Algorithm algorithm) {
    int threads = 16;
    int requestsPerThread = 20_000;
    long windowMillis = 20;
    long limit = 5;
    RateLimiter limiter =
        algorithm.create(new TickingClock(), limit, Duration.ofMillis(windowMillis));
    AtomicInteger allowed = new AtomicInteger();

    try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
      for (int i = 0; i < threads; i++) {
        pool.execute(() -> allowed.addAndGet(fire(limiter, KEY, requestsPerThread)));
      }
    }

    long windows = threads * requestsPerThread / windowMillis;
    // One extra limit: buckets start full and refill during the first window.
    assertThat(allowed.get()).isPositive().isLessThanOrEqualTo((int) (limit * (windows + 1)));
  }

  /** Every read is one millisecond later than the previous one, on any thread. */
  private static final class TickingClock extends Clock {

    private final AtomicLong now = new AtomicLong();

    @Override
    public long millis() {
      return now.getAndIncrement();
    }

    @Override
    public Instant instant() {
      return Instant.ofEpochMilli(millis());
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }
  }
}
