package com.hikmetkutuk.ratelimiter.app;

import com.hikmetkutuk.ratelimiter.core.ManualClock;
import java.time.Instant;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Replaces the system clock so limiter state can be reset by moving time forward. */
@TestConfiguration(proxyBeanMethods = false)
public class TestClockConfiguration {

  @Bean
  @Primary
  public ManualClock manualClock() {
    return new ManualClock(Instant.parse("2026-12-16T10:00:00Z"));
  }
}
