package com.hikmetkutuk.ratelimiter.client;

import java.net.http.HttpHeaders;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Parses {@code Retry-After} (RFC 9110, section 10.2.3): either delay seconds or an HTTP-date. A
 * date in the past means "now".
 */
final class RetryAfter {

  static final String HEADER = "Retry-After";

  private static final Pattern DELAY_SECONDS = Pattern.compile("\\d{1,18}");

  private RetryAfter() {}

  /** The wait the header asks for, or empty when the header is missing or malformed. */
  static Optional<Duration> parse(HttpHeaders headers, Instant now) {
    return headers.firstValue(HEADER).map(String::strip).flatMap(value -> parse(value, now));
  }

  private static Optional<Duration> parse(String value, Instant now) {
    if (DELAY_SECONDS.matcher(value).matches()) {
      return Optional.of(Duration.ofSeconds(Long.parseLong(value)));
    }
    try {
      Instant date = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
      Duration wait = Duration.between(now, date);
      return Optional.of(wait.isNegative() ? Duration.ZERO : wait);
    } catch (DateTimeParseException _) {
      return Optional.empty();
    }
  }
}
