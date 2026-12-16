package com.hikmetkutuk.ratelimiter.app.ratelimit;

import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;

/** Wires the policy and the filter; tests replace the {@link Clock} with a manual one. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RateLimitProperties.class)
@EnableScheduling
public class RateLimitConfiguration {

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }

  @Bean
  RateLimitPolicy rateLimitPolicy(RateLimitProperties properties, Clock clock) {
    return RateLimitPolicyFactory.create(properties, clock);
  }

  @Bean
  RateLimitFilter rateLimitFilter(RateLimitPolicy policy) {
    return new RateLimitFilter(policy);
  }

  /** Removes keys whose limiter state is back to its initial value; see ADR-0001. */
  @Bean
  SchedulingConfigurer idleKeyEviction(RateLimitPolicy policy, RateLimitProperties properties) {
    return registrar ->
        registrar.addFixedDelayTask(policy::evictIdle, properties.evictionInterval());
  }
}
