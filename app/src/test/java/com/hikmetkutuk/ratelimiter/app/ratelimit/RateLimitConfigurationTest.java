package com.hikmetkutuk.ratelimiter.app.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.hikmetkutuk.ratelimiter.core.ManualClock;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

/** A broken {@code ratelimit} block must stop the application at startup. */
class RateLimitConfigurationTest {

  private static final String SLIDING_WINDOW_COUNTER =
      "ratelimit.layers[0].algorithm=sliding-window-counter";

  private final ApplicationContextRunner withoutPlayground =
      new ApplicationContextRunner()
          .withUserConfiguration(RateLimitConfiguration.class)
          .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
          .withPropertyValues(
              "ratelimit.layers[0].name=ip",
              "ratelimit.layers[0].key=ip",
              "ratelimit.layers[0].paths[0]=/api/**",
              "ratelimit.layers[0].quota.limit=300",
              "ratelimit.layers[0].quota.window=1m");
  private final ApplicationContextRunner runner =
      withoutPlayground.withPropertyValues(
          "ratelimit.playground.limit=5", "ratelimit.playground.window=10s");

  @Test
  void validConfigurationStarts() {
    runner
        .withPropertyValues(SLIDING_WINDOW_COUNTER)
        .run(context -> assertThat(context).hasNotFailed().hasSingleBean(RateLimitPolicy.class));
  }

  @Test
  void idleKeyEvictionIsScheduledAtTheConfiguredInterval() {
    runner
        .withPropertyValues(SLIDING_WINDOW_COUNTER, "ratelimit.eviction-interval=30s")
        .run(context ->
            assertThat(context.getBean(ScheduledTaskHolder.class).getScheduledTasks())
                .extracting(ScheduledTask::getTask)
                .singleElement()
                .isInstanceOfSatisfying(
                    FixedDelayTask.class,
                    task -> assertThat(task.getIntervalDuration()).hasSeconds(30)));
  }

  @Test
  void scheduledEvictionFeedsTheEvictedKeysCounter() {
    ManualClock clock = new ManualClock(Instant.parse("2026-12-16T10:00:00Z"));
    runner
        .withPropertyValues(SLIDING_WINDOW_COUNTER)
        .withBean(ManualClock.class, () -> clock, definition -> definition.setPrimary(true))
        .run(context -> {
          context
              .getBean(RateLimitPolicy.class)
              .evaluate(new RateLimitRequest("GET", "/api/payments", "10.0.0.1", null));
          clock.advance(Duration.ofMinutes(2));

          // The scheduler may already have run the task; either way the key is counted once.
          context.getBean(ScheduledTaskHolder.class).getScheduledTasks().stream()
              .map(ScheduledTask::getTask)
              .forEach(task -> task.getRunnable().run());

          assertThat(
                  context
                      .getBean(MeterRegistry.class)
                      .get(RateLimitMetrics.EVICTED_KEYS)
                      .counter()
                      .count())
              .isEqualTo(1);
        });
  }

  @Test
  void unknownAlgorithmFailsAtStartup() {
    runner
        .withPropertyValues("ratelimit.layers[0].algorithm=round-robin")
        .run(context ->
            assertThat(context).getFailure().rootCause().hasMessageContaining("round-robin"));
  }

  @Test
  void missingRequiredFieldFailsValidation() {
    runner
        .withPropertyValues(
            "ratelimit.layers[0].algorithm=token-bucket", "ratelimit.layers[0].key=")
        .run(context ->
            assertThat(context)
                .getFailure()
                .hasRootCauseInstanceOf(BindValidationException.class)
                .rootCause()
                .hasMessageContaining("key"));
  }

  @Test
  void missingPlaygroundFailsValidation() {
    withoutPlayground
        .withPropertyValues(SLIDING_WINDOW_COUNTER)
        .run(context ->
            assertThat(context)
                .getFailure()
                .hasRootCauseInstanceOf(BindValidationException.class)
                .rootCause()
                .hasMessageContaining("playground.limit"));
  }
}
