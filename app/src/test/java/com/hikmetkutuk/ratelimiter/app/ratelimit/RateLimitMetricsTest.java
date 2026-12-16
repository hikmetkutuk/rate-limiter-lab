package com.hikmetkutuk.ratelimiter.app.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitOutcome.Status;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.ApiKey;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.KeyType;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.Layer;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.Quota;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.RedisFailure;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.Store;
import com.hikmetkutuk.ratelimiter.core.ManualClock;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Allowed/rejected counters per layer and algorithm, as the policy records them. */
class RateLimitMetricsTest {

  private static final String API = "/api/**";
  private static final String PAYMENTS = "/api/payments";
  private static final String CLIENT_IP = "203.0.113.7";
  private static final String API_KEY = "demo-free-key"; // NOSONAR public demo key, not a secret
  private static final String IP_LAYER = "ip";
  private static final String PLAN_LAYER = "plan";
  private static final String SLIDING_WINDOW_COUNTER = "sliding-window-counter";
  private static final String TOKEN_BUCKET = "token-bucket";

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final ManualClock clock = new ManualClock(Instant.parse("2026-12-16T10:00:00Z"));
  private final RateLimitPolicy policy =
      RateLimitPolicyFactory.create(
          properties(), LayerLimiters.inMemory(clock), clock, new RateLimitMetrics(registry));

  @Test
  void everySeriesExistsAtZeroBeforeTheFirstRequest() {
    assertThat(count(IP_LAYER, SLIDING_WINDOW_COUNTER, RateLimitMetrics.ALLOWED)).isZero();
    assertThat(count(PLAN_LAYER, TOKEN_BUCKET, RateLimitMetrics.REJECTED)).isZero();
    assertThat(
            count(
                RateLimitPolicyFactory.PLAYGROUND_LAYER, "leaky-bucket", RateLimitMetrics.REJECTED))
        .isZero();
  }

  @Test
  void rejectionIsCountedOnTheRejectingLayerAndLaterLayersAreSkipped() {
    for (int i = 0; i < 3; i++) {
      policy.evaluate(anonymous());
    }

    assertThat(count(IP_LAYER, SLIDING_WINDOW_COUNTER, RateLimitMetrics.ALLOWED)).isEqualTo(2);
    assertThat(count(IP_LAYER, SLIDING_WINDOW_COUNTER, RateLimitMetrics.REJECTED)).isEqualTo(1);
    assertThat(count(PLAN_LAYER, TOKEN_BUCKET, RateLimitMetrics.ALLOWED)).isEqualTo(2);
    assertThat(count(PLAN_LAYER, TOKEN_BUCKET, RateLimitMetrics.REJECTED)).isZero();
  }

  @Test
  void unknownApiKeyIsNotCountedAsAPlanDecision() {
    RateLimitOutcome outcome =
        policy.evaluate(new RateLimitRequest("GET", PAYMENTS, CLIENT_IP, "not-a-key"));

    assertThat(outcome.status()).isEqualTo(Status.INVALID_API_KEY);
    assertThat(count(IP_LAYER, SLIDING_WINDOW_COUNTER, RateLimitMetrics.ALLOWED)).isEqualTo(1);
    assertThat(count(PLAN_LAYER, TOKEN_BUCKET, RateLimitMetrics.ALLOWED)).isZero();
  }

  @Test
  void playgroundIsCountedPerAlgorithm() {
    RateLimitRequest request = new RateLimitRequest("GET", "/demo/fixed-window", CLIENT_IP, null);
    for (int i = 0; i < 6; i++) {
      policy.evaluate(request);
    }

    String layer = RateLimitPolicyFactory.PLAYGROUND_LAYER;
    assertThat(count(layer, "fixed-window", RateLimitMetrics.ALLOWED)).isEqualTo(5);
    assertThat(count(layer, "fixed-window", RateLimitMetrics.REJECTED)).isEqualTo(1);
    assertThat(count(layer, TOKEN_BUCKET, RateLimitMetrics.ALLOWED)).isZero();
  }

  @Test
  void tagsNeverCarryClientIpOrApiKey() {
    policy.evaluate(anonymous());
    policy.evaluate(new RateLimitRequest("GET", PAYMENTS, CLIENT_IP, API_KEY));

    List<String> tagValues =
        registry.getMeters().stream()
            .map(Meter::getId)
            .flatMap(id -> id.getTags().stream())
            .map(Tag::getValue)
            .toList();
    assertThat(tagValues).isNotEmpty().doesNotContain(CLIENT_IP, API_KEY, "acme");
  }

  @Test
  void evictionAddsTheNumberOfRemovedKeys() {
    RateLimitMetrics metrics = new RateLimitMetrics(registry);

    metrics.recordEviction(3);
    metrics.recordEviction(0);

    assertThat(registry.get(RateLimitMetrics.EVICTED_KEYS).counter().count()).isEqualTo(3);
  }

  private double count(String layer, String algorithm, String outcome) {
    return registry
        .get(RateLimitMetrics.REQUESTS)
        .tag(RateLimitMetrics.LAYER_TAG, layer)
        .tag(RateLimitMetrics.ALGORITHM_TAG, algorithm)
        .tag(RateLimitMetrics.OUTCOME_TAG, outcome)
        .counter()
        .count();
  }

  private static RateLimitRequest anonymous() {
    return new RateLimitRequest("GET", PAYMENTS, CLIENT_IP, null);
  }

  private static RateLimitProperties properties() {
    Quota tenPerMinute = new Quota(10, Duration.ofMinutes(1), null);
    Layer ip =
        new Layer(
            IP_LAYER,
            KeyType.IP,
            null,
            List.of(API),
            LimiterAlgorithm.SLIDING_WINDOW_COUNTER,
            new Quota(2, Duration.ofMinutes(1), null),
            Map.of());
    Layer plan =
        new Layer(
            PLAN_LAYER,
            KeyType.PLAN,
            null,
            List.of(API),
            LimiterAlgorithm.TOKEN_BUCKET,
            null,
            Map.of("anonymous", tenPerMinute, "free", tenPerMinute));
    return new RateLimitProperties(
        Store.MEMORY,
        RedisFailure.FAIL_OPEN,
        Map.of(API_KEY, new ApiKey("acme", "free")),
        List.of(ip, plan),
        new Quota(5, Duration.ofSeconds(10), null),
        Duration.ofMinutes(1));
  }
}
