package com.hikmetkutuk.ratelimiter.app.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitOutcome.Status;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.ApiKey;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.KeyType;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.Layer;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.Quota;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.RedisFailure;
import com.hikmetkutuk.ratelimiter.app.ratelimit.RateLimitProperties.Store;
import com.hikmetkutuk.ratelimiter.core.Decision;
import com.hikmetkutuk.ratelimiter.core.ManualClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;

class RateLimitPolicyFactoryTest {

  private static final String API = "/api/**";
  private static final Quota TEN_PER_MINUTE = new Quota(10, Duration.ofMinutes(1), null);
  private final ManualClock clock = new ManualClock(Instant.parse("2026-12-16T10:00:00Z"));
  private final RateLimitMetrics metrics = new RateLimitMetrics(new SimpleMeterRegistry());

  @Test
  void missingPlanForAnApiKeyFailsAtStartup() {
    Layer plan =
        layer(
            KeyType.PLAN, LimiterAlgorithm.TOKEN_BUCKET, null, Map.of("anonymous", TEN_PER_MINUTE));
    RateLimitProperties properties =
        properties(Store.MEMORY, Map.of("k", new ApiKey("acme", "gold")), plan);

    assertThatIllegalStateException()
        .isThrownBy(() ->
            RateLimitPolicyFactory.create(
                properties, LayerLimiters.inMemory(clock), clock, metrics))
        .withMessage("rate limit layer 'test': missing plans [gold]");
  }

  @Test
  void redisStoreRejectsAlgorithmWithoutRedisImplementation() {
    RateLimitProperties properties =
        properties(
            Store.REDIS,
            Map.of(),
            layer(KeyType.IP, LimiterAlgorithm.FIXED_WINDOW, TEN_PER_MINUTE, Map.of()));

    assertThatIllegalStateException()
        .isThrownBy(() ->
            RateLimitPolicyFactory.create(
                properties, LayerLimiters.inMemory(clock), clock, metrics))
        .withMessageContaining("fixed-window has no Redis implementation");
  }

  @Test
  void windowAlgorithmWithoutWindowFailsAtStartup() {
    RateLimitProperties properties =
        properties(
            Store.MEMORY,
            Map.of(),
            layer(
                KeyType.IP,
                LimiterAlgorithm.SLIDING_WINDOW_LOG,
                new Quota(10, null, 10.0),
                Map.of()));

    assertThatIllegalStateException()
        .isThrownBy(() ->
            RateLimitPolicyFactory.create(
                properties, LayerLimiters.inMemory(clock), clock, metrics))
        .withMessageContaining("window is required");
  }

  @Test
  void ipLayerWithoutQuotaFailsAtStartup() {
    RateLimitProperties properties =
        properties(
            Store.MEMORY,
            Map.of(),
            layer(KeyType.IP, LimiterAlgorithm.TOKEN_BUCKET, null, Map.of()));

    assertThatIllegalStateException()
        .isThrownBy(() ->
            RateLimitPolicyFactory.create(
                properties, LayerLimiters.inMemory(clock), clock, metrics))
        .withMessage("rate limit layer 'test': needs a quota and no plans");
  }

  @Test
  void bucketWithoutRateRefillsAtLimitPerWindow() {
    RateLimitPolicy policy =
        RateLimitPolicyFactory.create(
            properties(
                Store.MEMORY,
                Map.of(),
                layer(KeyType.IP, LimiterAlgorithm.LEAKY_BUCKET, TEN_PER_MINUTE, Map.of())),
            LayerLimiters.inMemory(clock),
            clock,
            metrics);
    RateLimitRequest request = new RateLimitRequest("GET", "/api/payments", "10.0.0.1", null);
    for (int i = 0; i < 10; i++) {
      policy.evaluate(request);
    }

    RateLimitOutcome rejected = policy.evaluate(request);

    assertThat(rejected.status()).isEqualTo(Status.RATE_LIMITED);
    Decision decision = Objects.requireNonNull(rejected.decision(), "decision");
    assertThat(decision.retryAfter()).isEqualTo(Duration.ofSeconds(6));
  }

  @Test
  void evictIdleRemovesOnlyKeysBackToTheirInitialState() {
    RateLimitPolicy policy =
        RateLimitPolicyFactory.create(
            properties(
                Store.MEMORY,
                Map.of(),
                layer(KeyType.IP, LimiterAlgorithm.FIXED_WINDOW, TEN_PER_MINUTE, Map.of())),
            LayerLimiters.inMemory(clock),
            clock,
            metrics);
    policy.evaluate(new RateLimitRequest("GET", "/api/payments", "10.0.0.1", null));
    policy.evaluate(new RateLimitRequest("GET", "/demo/token-bucket", "10.0.0.2", null));

    assertThat(policy.evictIdle()).isZero();

    clock.advance(Duration.ofMinutes(1));

    assertThat(policy.evictIdle()).isEqualTo(2);
    assertThat(policy.evictIdle()).isZero();
  }

  private static Layer layer(
      KeyType key, LimiterAlgorithm algorithm, Quota quota, Map<String, Quota> plans) {
    return new Layer("test", key, null, List.of(API), algorithm, quota, plans);
  }

  private static RateLimitProperties properties(
      Store store, Map<String, ApiKey> apiKeys, Layer layer) {
    return new RateLimitProperties(
        store,
        RedisFailure.FAIL_OPEN,
        apiKeys,
        List.of(layer),
        new Quota(5, Duration.ofSeconds(10), null),
        Duration.ofMinutes(1));
  }
}
