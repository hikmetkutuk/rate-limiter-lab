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
import org.assertj.core.api.ThrowableAssertAlternative;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class RateLimitPolicyFactoryTest {

  private static final String API = "/api/**";
  private static final String PAYMENTS = "/api/payments";
  private static final String CLIENT_IP = "10.0.0.1";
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

  /** A typo would otherwise leave a layer that never matches, so its limit is silently off. */
  @Test
  void unknownHttpMethodFailsAtStartup() {
    assertStartupFailure(ipLayer("test", "PSOT", API))
        .withMessageStartingWith("rate limit layer 'test': unknown HTTP method 'PSOT'");
  }

  /** Two layers with one name would share Redis keys and counters. */
  @Test
  void repeatedLayerNameFailsAtStartup() {
    assertStartupFailure(ipLayer("test", "GET", API), ipLayer("test", "POST", API))
        .withMessage("rate limit layer 'test': the name is already in use");
  }

  @Test
  void playgroundLayerNameIsReserved() {
    assertStartupFailure(ipLayer(RateLimitPolicyFactory.PLAYGROUND_LAYER, null, API))
        .withMessage("rate limit layer 'playground': the name is already in use");
  }

  @Test
  void invalidPathPatternNamesTheLayer() {
    assertStartupFailure(ipLayer("test", null, "/api/{id"))
        .withMessageStartingWith("rate limit layer 'test': ");
  }

  @Test
  void playgroundWithoutWindowNamesThePlayground() {
    RateLimitProperties properties =
        new RateLimitProperties(
            Store.MEMORY,
            RedisFailure.FAIL_OPEN,
            Map.of(),
            List.of(ipLayer("test", null, API)),
            new Quota(5, null, 10.0),
            Duration.ofMinutes(1));

    assertThatIllegalStateException()
        .isThrownBy(() ->
            RateLimitPolicyFactory.create(
                properties, LayerLimiters.inMemory(clock), clock, metrics))
        .withMessageStartingWith("rate limit layer 'playground': window is required");
  }

  /** Spring MVC serves HEAD with the GET handler, so both must spend the same quota. */
  @Test
  void headSpendsTheQuotaOfAGetLayer() {
    Layer reads =
        new Layer(
            "reads",
            KeyType.IDENTITY,
            "GET",
            List.of(API),
            LimiterAlgorithm.TOKEN_BUCKET,
            new Quota(1, Duration.ofMinutes(1), null),
            Map.of());
    RateLimitPolicy policy =
        RateLimitPolicyFactory.create(
            properties(Store.MEMORY, Map.of(), reads),
            LayerLimiters.inMemory(clock),
            clock,
            metrics);

    assertThat(policy.evaluate(paymentsRequest("GET")).status()).isEqualTo(Status.ALLOWED);
    assertThat(policy.evaluate(paymentsRequest("HEAD")).status()).isEqualTo(Status.RATE_LIMITED);
    assertThat(policy.evaluate(paymentsRequest("POST")).decision()).isNull();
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
    RateLimitRequest request = new RateLimitRequest("GET", PAYMENTS, CLIENT_IP, null);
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
    policy.evaluate(new RateLimitRequest("GET", PAYMENTS, CLIENT_IP, null));
    policy.evaluate(new RateLimitRequest("GET", "/demo/token-bucket", "10.0.0.2", null));

    assertThat(policy.evictIdle()).isZero();

    clock.advance(Duration.ofMinutes(1));

    assertThat(policy.evictIdle()).isEqualTo(2);
    assertThat(policy.evictIdle()).isZero();
  }

  private ThrowableAssertAlternative<IllegalStateException> assertStartupFailure(Layer... layers) {
    RateLimitProperties properties = properties(Store.MEMORY, Map.of(), layers);
    return assertThatIllegalStateException()
        .isThrownBy(() ->
            RateLimitPolicyFactory.create(
                properties, LayerLimiters.inMemory(clock), clock, metrics));
  }

  private static RateLimitRequest paymentsRequest(String method) {
    return new RateLimitRequest(method, PAYMENTS, CLIENT_IP, null);
  }

  private static Layer ipLayer(String name, @Nullable String method, String path) {
    return new Layer(
        name,
        KeyType.IP,
        method,
        List.of(path),
        LimiterAlgorithm.TOKEN_BUCKET,
        TEN_PER_MINUTE,
        Map.of());
  }

  private static Layer layer(
      KeyType key, LimiterAlgorithm algorithm, Quota quota, Map<String, Quota> plans) {
    return new Layer("test", key, null, List.of(API), algorithm, quota, plans);
  }

  private static RateLimitProperties properties(
      Store store, Map<String, ApiKey> apiKeys, Layer... layers) {
    return new RateLimitProperties(
        store,
        RedisFailure.FAIL_OPEN,
        apiKeys,
        List.of(layers),
        new Quota(5, Duration.ofSeconds(10), null),
        Duration.ofMinutes(1));
  }
}
