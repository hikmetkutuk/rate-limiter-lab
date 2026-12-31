package com.hikmetkutuk.ratelimiter.app.ratelimit;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The {@code ratelimit} block of {@code application.yaml}. Field-level rules are checked by Bean
 * Validation; rules that span fields (missing plan, unsupported algorithm) are checked when the
 * policy is built, so a bad configuration stops the application at startup.
 *
 * @param store where limiter state lives ({@code RATELIMIT_STORE} overrides it)
 * @param redisFailure what to do when Redis is unreachable
 * @param apiKeys known {@code X-API-Key} values mapped to a client and a plan
 * @param layers applied in order; the first rejection stops the chain
 * @param playground quota of every {@code /demo/{algorithm}} limiter
 * @param evictionInterval pause between two runs that remove idle limiter keys
 */
@Validated
@ConfigurationProperties("ratelimit")
public record RateLimitProperties(
    @DefaultValue("memory") @NotNull Store store,
    @DefaultValue("fail-open") @NotNull RedisFailure redisFailure,
    @DefaultValue Map<String, @Valid ApiKey> apiKeys,
    @DefaultValue @NotEmpty List<@Valid Layer> layers,
    @DefaultValue @Valid Quota playground,
    @DefaultValue("1m") @NotNull Duration evictionInterval) {

  public RateLimitProperties {
    apiKeys = Map.copyOf(apiKeys);
    layers = List.copyOf(layers);
  }

  /** Where the limiter state is kept. */
  public enum Store {
    MEMORY,
    REDIS
  }

  /** Behaviour when the Redis store fails: let the request through or reject it. */
  public enum RedisFailure {
    FAIL_OPEN,
    FAIL_CLOSED
  }

  /** What a layer counts requests by. */
  public enum KeyType {
    /** The client IP address. */
    IP,
    /** The caller identity, with a quota that depends on its plan. */
    PLAN,
    /** The caller identity together with the matched endpoint. */
    IDENTITY
  }

  /**
   * @param client stable client id; used in limiter keys instead of the raw key
   * @param plan name of a plan defined by the plan layer
   */
  public record ApiKey(@NotBlank String client, @NotBlank String plan) {}

  /**
   * @param name label used in errors, metrics and Redis keys; unique, and not {@code playground}
   * @param key what requests are counted by
   * @param method HTTP method to match, {@code GET} includes {@code HEAD}; {@code null} matches
   *     every method
   * @param paths path patterns to match, such as {@code /api/**}
   * @param algorithm limiter algorithm
   * @param quota quota for {@code ip} and {@code identity} layers
   * @param plans quota per plan for the {@code plan} layer
   */
  public record Layer(
      @NotBlank String name,
      @NotNull KeyType key,
      @Nullable String method,
      @DefaultValue @NotEmpty List<@NotBlank String> paths,
      @NotNull LimiterAlgorithm algorithm,
      @Nullable @Valid Quota quota,
      @DefaultValue Map<String, @Valid Quota> plans) {

    public Layer {
      paths = List.copyOf(paths);
      plans = Map.copyOf(plans);
    }
  }

  /**
   * Window algorithms use {@code limit} per {@code window}. Bucket algorithms use {@code limit} as
   * the capacity and refill at {@code refillPerMinute}, or at {@code limit} per {@code window} when
   * no rate is given.
   */
  public record Quota(
      @Positive long limit, @Nullable Duration window, @Nullable @Positive Double refillPerMinute) {

    private static final double SECONDS_PER_MINUTE = 60;

    public Duration requireWindow() {
      Duration value = window;
      if (value == null || value.toMillis() < 1) {
        throw new IllegalStateException("window is required and must be at least 1 ms");
      }
      return value;
    }

    public double refillPerSecond() {
      Double perMinute = refillPerMinute;
      if (perMinute != null) {
        return perMinute / SECONDS_PER_MINUTE;
      }
      return (double) limit * 1000 / (double) requireWindow().toMillis();
    }
  }
}
