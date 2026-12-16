package com.hikmetkutuk.ratelimiter.app.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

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
