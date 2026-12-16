package com.hikmetkutuk.ratelimiter.app.ratelimit.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** The layers from {@code application.yaml} with {@code ratelimit.store=redis}. */
@SpringBootTest(properties = "ratelimit.store=redis")
@AutoConfigureMockMvc
class RedisStoreTest {

  private static final String PAYMENTS = "/api/payments";
  private static final String CLIENT_IP = "203.0.113.9";
  private static final String API_KEY_HEADER = "X-API-Key"; // NOSONAR header name, not a secret
  private static final String FREE_KEY = "demo-free-key"; // NOSONAR public demo key, not a secret

  @Autowired private MockMvc mvc;
  @Autowired private StringRedisTemplate redis;

  @DynamicPropertySource
  static void redisProperties(DynamicPropertyRegistry registry) {
    RedisTestContainer.register(registry);
  }

  @BeforeEach
  void emptyRedis() {
    RedisTestContainer.flushAll(redis);
  }

  @Test
  void anonymousClientGets429OnTheEleventhRequest() throws Exception {
    for (int i = 0; i < 10; i++) {
      mvc.perform(fromClient()).andExpect(status().isOk());
    }

    mvc.perform(fromClient())
        .andExpect(status().isTooManyRequests())
        .andExpect(header().string("x-ratelimit-limit", "10"))
        .andExpect(header().string("Retry-After", "6"));
  }

  @Test
  void keysNameLayerAlgorithmAndClientButNeverTheRawApiKey() throws Exception {
    mvc.perform(fromClient().header(API_KEY_HEADER, FREE_KEY)).andExpect(status().isOk());

    assertThat(redis.keys("rl:*"))
        .containsExactlyInAnyOrder(
            "rl:ip:sliding-window-counter:" + CLIENT_IP, "rl:plan:token-bucket:client:acme")
        .noneMatch(key -> key.contains(FREE_KEY));
    assertThat(redis.getExpire("rl:plan:token-bucket:client:acme")).isPositive();
  }

  private static MockHttpServletRequestBuilder fromClient() {
    return get(PAYMENTS)
        .with(request -> {
          request.setRemoteAddr(CLIENT_IP);
          return request;
        });
  }
}
