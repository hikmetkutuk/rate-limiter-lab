package com.hikmetkutuk.ratelimiter.app.ratelimit.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Redis is unreachable (nothing listens on port 1): the request passes without rate limit headers
 * (fail-open) or gets a 503 (fail-closed), and the failure is counted.
 */
class RedisFailureTest {

  private static final String PAYMENTS = "/api/payments";
  private static final String UNREACHABLE = "spring.data.redis.port=1";
  private static final String REDIS_STORE = "ratelimit.store=redis";

  @Nested
  @SpringBootTest(properties = {REDIS_STORE, UNREACHABLE, "ratelimit.redis-failure=fail-open"})
  @AutoConfigureMockMvc
  class FailOpen {

    @Autowired private MockMvc mvc;
    @Autowired private MeterRegistry registry;

    @Test
    void requestPassesWithoutRateLimitHeaders() throws Exception {
      double before = redisErrors(registry);

      mvc.perform(get(PAYMENTS))
          .andExpect(status().isOk())
          .andExpect(header().doesNotExist("x-ratelimit-limit"));

      assertThat(redisErrors(registry)).isEqualTo(before + 1);
    }
  }

  @Nested
  @SpringBootTest(properties = {REDIS_STORE, UNREACHABLE, "ratelimit.redis-failure=fail-closed"})
  @AutoConfigureMockMvc
  class FailClosed {

    @Autowired private MockMvc mvc;

    @Test
    void requestGets503() throws Exception {
      mvc.perform(get(PAYMENTS))
          .andExpect(status().isServiceUnavailable())
          .andExpect(header().doesNotExist("x-ratelimit-limit"))
          .andExpect(jsonPath("$.error.code").value("rate_limiter_unavailable"));
    }
  }

  private static double redisErrors(MeterRegistry registry) {
    return registry.get(RateLimitMetrics.REDIS_ERRORS).counter().count();
  }
}
