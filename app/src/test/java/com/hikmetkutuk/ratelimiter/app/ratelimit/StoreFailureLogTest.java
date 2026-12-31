package com.hikmetkutuk.ratelimiter.app.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.RedisFailure;
import com.hikmetkutuk.ratelimiter.core.ManualClock;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** During an outage every request fails: all are counted, only one per minute is logged. */
@ExtendWith(OutputCaptureExtension.class)
class StoreFailureLogTest {

  private static final String WARNING = "Rate limit store failed";
  private static final RateLimitStoreException FAILURE =
      new RateLimitStoreException("layer 'ip': Redis did not answer");

  private final ManualClock clock = new ManualClock(Instant.parse("2026-12-16T10:00:00Z"));
  private final Counter errors = new SimpleMeterRegistry().counter("errors");
  private final RateLimitPolicy.StoreFailure storeFailure =
      new RateLimitPolicy.StoreFailure(RedisFailure.FAIL_OPEN, errors, clock);

  @Test
  void repeatedFailuresLogOneWarningPerMinute(CapturedOutput output) {
    fail(3);
    assertThat(output).containsOnlyOnce(WARNING).contains("layer 'ip'");

    clock.advance(Duration.ofMinutes(1));
    fail(1);

    assertThat(output.getOut().split(WARNING, -1)).hasSize(3);
    assertThat(output).contains("2 more since the last warning");
    assertThat(errors.count()).isEqualTo(4);
  }

  @Test
  void clockSteppingBackDoesNotSilenceTheWarning(CapturedOutput output) {
    fail(1);
    clock.advance(Duration.ofHours(-1));
    fail(1);

    assertThat(output.getOut().split(WARNING, -1)).hasSize(3);
  }

  private void fail(int times) {
    for (int i = 0; i < times; i++) {
      storeFailure.handle(FAILURE);
    }
  }
}
