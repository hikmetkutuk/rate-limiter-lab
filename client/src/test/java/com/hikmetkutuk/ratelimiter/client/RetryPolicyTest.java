package com.hikmetkutuk.ratelimiter.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class RetryPolicyTest {

  private static final Duration BASE = Duration.ofMillis(500);
  private static final Duration MAX = Duration.ofSeconds(30);

  @Test
  void defaultsMatchTheGuide() {
    assertThat(RetryPolicy.defaults()).isEqualTo(new RetryPolicy(4, BASE, MAX, Jitter.FULL));
  }

  @Test
  void rejectsFewerThanOneAttempt() {
    assertThatThrownBy(() -> new RetryPolicy(0, BASE, MAX, Jitter.FULL))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("maxAttempts");
  }

  @Test
  void rejectsANonPositiveBaseDelay() {
    assertThatThrownBy(() -> new RetryPolicy(1, Duration.ZERO, MAX, Jitter.FULL))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("baseDelay");
  }

  @Test
  void rejectsAMaxDelayShorterThanTheBase() {
    Duration shorter = BASE.minusMillis(1);

    assertThatThrownBy(() -> new RetryPolicy(1, BASE, shorter, Jitter.FULL))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("maxDelay");
  }
}
