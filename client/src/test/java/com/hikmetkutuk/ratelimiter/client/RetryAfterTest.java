package com.hikmetkutuk.ratelimiter.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpHeaders;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Both {@code Retry-After} forms of RFC 9110: delay seconds and HTTP-date. */
class RetryAfterTest {

  private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");

  @Test
  void readsDelaySeconds() {
    assertThat(parse(" 120 ")).contains(Duration.ofMinutes(2));
  }

  @Test
  void readsAnHttpDate() {
    assertThat(parse("Wed, 16 Dec 2026 10:00:05 GMT")).contains(Duration.ofSeconds(5));
  }

  @Test
  void aDateInThePastMeansNow() {
    assertThat(parse("Wed, 16 Dec 2026 09:59:00 GMT")).contains(Duration.ZERO);
  }

  @Test
  void ignoresMalformedValues() {
    assertThat(parse("-1")).isEmpty();
    assertThat(parse("1.5")).isEmpty();
    assertThat(parse("soon")).isEmpty();
  }

  @Test
  void isEmptyWithoutTheHeader() {
    assertThat(RetryAfter.parse(headers(Map.of()), NOW)).isEmpty();
  }

  private static Optional<Duration> parse(String value) {
    return RetryAfter.parse(headers(Map.of(RetryAfter.HEADER, List.of(value))), NOW);
  }

  private static HttpHeaders headers(Map<String, List<String>> values) {
    return HttpHeaders.of(values, (_, _) -> true);
  }
}
