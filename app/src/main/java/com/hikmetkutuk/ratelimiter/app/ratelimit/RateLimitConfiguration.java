package com.hikmetkutuk.ratelimiter.app.ratelimit;

import com.hikmetkutuk.ratelimiter.app.ratelimit.redis.RedisLayerLimiters;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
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
  RateLimitMetrics rateLimitMetrics(MeterRegistry registry) {
    return new RateLimitMetrics(registry);
  }

  /** The Redis template is looked up only in Redis mode; memory mode never connects. */
  @Bean
  RateLimitPolicy rateLimitPolicy(
      RateLimitProperties properties,
      Clock clock,
      RateLimitMetrics metrics,
      ObjectProvider<StringRedisTemplate> redis) {
    LayerLimiters layerLimiters =
        switch (properties.store()) {
          case MEMORY -> LayerLimiters.inMemory(clock);
          case REDIS -> new RedisLayerLimiters(redis.getObject());
        };
    return RateLimitPolicyFactory.create(properties, layerLimiters, clock, metrics);
  }

  @Bean
  RateLimitFilter rateLimitFilter(RateLimitPolicy policy) {
    return new RateLimitFilter(policy);
  }

  /** Removes keys whose limiter state is back to its initial value; see ADR-0001. */
  @Bean
  SchedulingConfigurer idleKeyEviction(
      RateLimitPolicy policy, RateLimitMetrics metrics, RateLimitProperties properties) {
    return registrar ->
        registrar.addFixedDelayTask(
            () -> metrics.recordEviction(policy.evictIdle()), properties.evictionInterval());
  }
}
