package com.hikmetkutuk.ratelimiter.app.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.hikmetkutuk.ratelimiter.app.TestClockConfiguration;
import com.hikmetkutuk.ratelimiter.core.ManualClock;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Layers from {@code application.yaml}, exercised through the servlet filter. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestClockConfiguration.class)
class RateLimitFilterTest {

  private static final String CLIENT_IP = "203.0.113.7";
  private static final String PAYMENTS = "/api/payments";
  private static final String PAYMENT_BODY = "{\"amount\":1000,\"currency\":\"EUR\"}";
  private static final String TOKEN_BUCKET_DEMO = "/demo/token-bucket";
  private static final String UNKNOWN_KEY = "not-a-key";

  @Autowired private MockMvc mvc;
  @Autowired private ManualClock clock;

  @BeforeEach
  void startFromFreshQuotas() {
    // Every window has passed and every bucket is full again.
    clock.advance(Duration.ofHours(1));
  }

  @Test
  void anonymousClientGets429OnTheEleventhRequest() throws Exception {
    for (int i = 0; i < 10; i++) {
      mvc.perform(fromClient(get(PAYMENTS))).andExpect(status().isOk());
    }
    long fullAgain = clock.instant().plusSeconds(60).getEpochSecond();

    mvc.perform(fromClient(get(PAYMENTS)))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().string(RateLimitFilter.LIMIT_HEADER, "10"))
        .andExpect(header().string(RateLimitFilter.REMAINING_HEADER, "0"))
        .andExpect(header().string(RateLimitFilter.RESET_HEADER, Long.toString(fullAgain)))
        .andExpect(header().string("Retry-After", "6"))
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(
            content()
                .json(
                    """
                    {
                      "error": {
                        "code": "rate_limit_exceeded",
                        "message": "Rate limit exceeded. Retry after 6 seconds."
                      }
                    }
                    """,
                    JsonCompareMode.STRICT));
  }

  @Test
  void headersShowTheLayerWithTheLowestRemaining() throws Exception {
    mvc.perform(fromClient(get(PAYMENTS)).header(RateLimitFilter.API_KEY_HEADER, "demo-free-key"))
        .andExpect(status().isOk())
        .andExpect(header().string(RateLimitFilter.LIMIT_HEADER, "20"))
        .andExpect(header().string(RateLimitFilter.REMAINING_HEADER, "19"));
  }

  @Test
  void sixthPostIsRejectedWhileReadsStillPass() throws Exception {
    for (int i = 0; i < 5; i++) {
      mvc.perform(createPayment()).andExpect(status().isCreated());
    }

    mvc.perform(createPayment())
        .andExpect(status().isTooManyRequests())
        .andExpect(header().string(RateLimitFilter.LIMIT_HEADER, "5"));
    mvc.perform(fromClient(get(PAYMENTS)).header(RateLimitFilter.API_KEY_HEADER, "demo-pro-key"))
        .andExpect(status().isOk());
  }

  @Test
  void unknownApiKeyIs401WithIpLayerHeaders() throws Exception {
    mvc.perform(fromClient(get(PAYMENTS)).header(RateLimitFilter.API_KEY_HEADER, UNKNOWN_KEY))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string(RateLimitFilter.LIMIT_HEADER, "300"))
        .andExpect(header().string(RateLimitFilter.REMAINING_HEADER, "299"))
        .andExpect(jsonPath("$.error.code").value("invalid_api_key"));
  }

  @Test
  void ipLayerRunsBeforeTheApiKeyCheck() throws Exception {
    for (int i = 0; i < 300; i++) {
      mvc.perform(fromClient(get(PAYMENTS)).header(RateLimitFilter.API_KEY_HEADER, UNKNOWN_KEY))
          .andExpect(status().isUnauthorized());
    }

    mvc.perform(fromClient(get(PAYMENTS)).header(RateLimitFilter.API_KEY_HEADER, UNKNOWN_KEY))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().string(RateLimitFilter.LIMIT_HEADER, "300"));
  }

  @Test
  void unknownApiPathsAreLimitedButOtherPathsAreNot() throws Exception {
    mvc.perform(fromClient(get("/api/unknown")))
        .andExpect(status().isNotFound())
        .andExpect(header().exists(RateLimitFilter.LIMIT_HEADER));
    mvc.perform(fromClient(get("/elsewhere")))
        .andExpect(status().isNotFound())
        .andExpect(header().doesNotExist(RateLimitFilter.LIMIT_HEADER));
  }

  @Test
  void playgroundLimitsEachAlgorithmSeparately() throws Exception {
    for (int i = 0; i < 5; i++) {
      mvc.perform(fromClient(get("/demo/sliding-window-log"))).andExpect(status().isOk());
    }

    mvc.perform(fromClient(get("/demo/sliding-window-log")))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().string(RateLimitFilter.LIMIT_HEADER, "5"));
    mvc.perform(fromClient(get("/demo/fixed-window")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.algorithm").value("fixed-window"));
  }

  @Test
  void headSpendsThePlaygroundQuotaOfGet() throws Exception {
    for (int i = 0; i < 5; i++) {
      mvc.perform(fromClient(get(TOKEN_BUCKET_DEMO))).andExpect(status().isOk());
    }

    MockHttpServletResponse rejected =
        mvc.perform(fromClient(head(TOKEN_BUCKET_DEMO))).andReturn().getResponse();
    assertThat(rejected.getStatus()).isEqualTo(429);
    assertThat(rejected.getHeader(RateLimitFilter.LIMIT_HEADER)).isEqualTo("5");
  }

  @Test
  void unknownPlaygroundAlgorithmIs404WithoutHeaders() throws Exception {
    mvc.perform(fromClient(get("/demo/unknown")))
        .andExpect(status().isNotFound())
        .andExpect(header().doesNotExist(RateLimitFilter.LIMIT_HEADER));
  }

  private static MockHttpServletRequestBuilder createPayment() {
    return fromClient(post(PAYMENTS))
        .header(RateLimitFilter.API_KEY_HEADER, "demo-pro-key")
        .contentType(MediaType.APPLICATION_JSON)
        .content(PAYMENT_BODY);
  }

  private static MockHttpServletRequestBuilder fromClient(MockHttpServletRequestBuilder builder) {
    return builder.with(request -> {
      request.setRemoteAddr(CLIENT_IP);
      return request;
    });
  }
}
