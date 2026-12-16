package com.hikmetkutuk.ratelimiter.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.LongSummaryStatistics;
import java.util.SplittableRandom;
import java.util.stream.IntStream;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;

/** Bounds and spread of the backoff formulas, with fixed seeds. */
class BackoffCalculatorTest {

  private static final long SEED = 42;
  private static final int SAMPLE_COUNT = 10_000;
  private static final RetryPolicy FULL = RetryPolicy.defaults();
  private static final RetryPolicy ADDITIVE = FULL.withJitter(Jitter.ADDITIVE);
  private static final long MAX_MILLIS = FULL.maxDelay().toMillis();

  @Test
  void exponentialDoublesFromTheBaseUpToTheCap() {
    var calculator = calculator(FULL);

    assertThat(IntStream.range(0, 8).mapToLong(calculator::exponentialMillis).toArray())
        .containsExactly(500L, 1_000L, 2_000L, 4_000L, 8_000L, 16_000L, MAX_MILLIS, MAX_MILLIS);
  }

  @Test
  void hugeRetryIndexesStayAtTheCapWithoutOverflow() {
    var calculator = calculator(FULL);

    assertThat(calculator.exponentialMillis(62)).isEqualTo(MAX_MILLIS);
    assertThat(calculator.exponentialMillis(Integer.MAX_VALUE)).isEqualTo(MAX_MILLIS);
    assertThat(calculator.backoff(Integer.MAX_VALUE).toMillis()).isBetween(0L, MAX_MILLIS);
  }

  @Test
  void rejectsANegativeRetryIndex() {
    var calculator = calculator(FULL);

    assertThatThrownBy(() -> calculator.backoff(-1)).isInstanceOf(IllegalArgumentException.class);
  }

  /** Full jitter: anywhere in {@code [0, base × 2^n]}, spread over the whole range. */
  @Test
  void fullJitterSpreadsOverZeroToTheExponential() {
    var calculator = calculator(FULL);
    long ceiling = calculator.exponentialMillis(2);

    LongSummaryStatistics stats = samples(calculator, 2);

    assertThat(stats.getMin()).isBetween(0L, ceiling / 10);
    assertThat(stats.getMax()).isBetween(ceiling * 9 / 10, ceiling);
    assertThat(stats.getAverage()).isCloseTo((double) ceiling / 2, withinFivePercentOf(ceiling));
  }

  /** Additive jitter (the blog's formula): the exponential plus {@code [0, 1000 ms]}. */
  @Test
  void additiveJitterAddsUpToOneSecond() {
    var calculator = calculator(ADDITIVE);
    long exponential = calculator.exponentialMillis(1);

    LongSummaryStatistics stats = samples(calculator, 1);

    long bound = BackoffCalculator.ADDITIVE_JITTER_BOUND_MILLIS;
    assertThat(stats.getMin()).isBetween(exponential, exponential + bound / 10);
    assertThat(stats.getMax()).isBetween(exponential + bound * 9 / 10, exponential + bound);
  }

  @Test
  void additiveJitterIsCappedAtMaxDelay() {
    var calculator = calculator(ADDITIVE);

    LongSummaryStatistics stats = samples(calculator, 10);

    assertThat(stats.getMin()).isEqualTo(MAX_MILLIS);
    assertThat(stats.getMax()).isEqualTo(MAX_MILLIS);
  }

  @Test
  void retryAfterWaitAddsUpToTheBaseDelay() {
    var calculator = calculator(FULL);
    Duration retryAfter = Duration.ofSeconds(2);

    LongSummaryStatistics stats =
        IntStream.range(0, SAMPLE_COUNT)
            .mapToLong(_ -> calculator.afterRetryAfter(retryAfter).toMillis())
            .summaryStatistics();

    long base = FULL.baseDelay().toMillis();
    assertThat(stats.getMin()).isBetween(2_000L, 2_000L + base / 10);
    assertThat(stats.getMax()).isBetween(2_000L + base * 9 / 10, 2_000L + base);
  }

  @Test
  void sameSeedGivesTheSameDelays() {
    var first = calculator(FULL);
    var second = calculator(FULL);

    assertThat(IntStream.range(0, 5).mapToObj(first::backoff))
        .containsExactlyElementsOf(IntStream.range(0, 5).mapToObj(second::backoff).toList());
  }

  private static BackoffCalculator calculator(RetryPolicy policy) {
    return new BackoffCalculator(policy, new SplittableRandom(SEED));
  }

  private static LongSummaryStatistics samples(BackoffCalculator calculator, int retry) {
    return IntStream.range(0, SAMPLE_COUNT)
        .mapToLong(_ -> calculator.backoff(retry).toMillis())
        .summaryStatistics();
  }

  /** Five percent of {@code range}, as an absolute tolerance. */
  private static Offset<Double> withinFivePercentOf(long range) {
    return Offset.offset((double) range * 0.05);
  }
}
