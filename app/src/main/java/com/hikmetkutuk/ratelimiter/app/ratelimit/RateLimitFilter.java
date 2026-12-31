package com.hikmetkutuk.ratelimiter.app.ratelimit;

import com.hikmetkutuk.ratelimiter.core.Decision;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Applies {@link RateLimitPolicy} to {@code /api/**} and {@code /demo/**} before the request
 * reaches Spring MVC, so unknown paths under {@code /api} are limited too. Every limited response
 * carries the {@code x-ratelimit-*} headers; a rejection gets 429, {@code Retry-After} and a JSON
 * body. A failed store gets 503 in fail-closed mode.
 */
public final class RateLimitFilter extends OncePerRequestFilter {

  static final String API_KEY_HEADER = "X-API-Key"; // NOSONAR header name, not a secret
  static final String LIMIT_HEADER = "x-ratelimit-limit";
  static final String REMAINING_HEADER = "x-ratelimit-remaining";
  static final String RESET_HEADER = "x-ratelimit-reset";

  private static final List<PathPattern> SCOPE =
      List.of(
          PathPatternParser.defaultInstance.parse("/api/**"),
          PathPatternParser.defaultInstance.parse("/demo/**"));

  private static final String RATE_LIMITED_BODY =
      "{\"error\":{\"code\":\"rate_limit_exceeded\","
          + "\"message\":\"Rate limit exceeded. Retry after %d seconds.\"}}";
  private static final String STORE_UNAVAILABLE_BODY =
      "{\"error\":{\"code\":\"rate_limiter_unavailable\","
          + "\"message\":\"Rate limiting is temporarily unavailable. Try again later.\"}}";
  private static final String INVALID_API_KEY_BODY =
      "{\"error\":{\"code\":\"invalid_api_key\","
          + "\"message\":\"The X-API-Key header is not a known key.\"}}";

  private final RateLimitPolicy policy;

  public RateLimitFilter(RateLimitPolicy policy) {
    this.policy = policy;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    PathContainer path = PathContainer.parsePath(pathWithinApplication(request));
    return SCOPE.stream().noneMatch(pattern -> pattern.matches(path));
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    RateLimitOutcome outcome =
        policy.evaluate(
            new RateLimitRequest(
                request.getMethod(),
                pathWithinApplication(request),
                request.getRemoteAddr(),
                request.getHeader(API_KEY_HEADER)));
    Decision decision = outcome.decision();
    if (decision != null) {
      writeRateLimitHeaders(response, decision);
    }
    switch (outcome.status()) {
      case ALLOWED -> chain.doFilter(request, response);
      case RATE_LIMITED -> writeRateLimited(response, Objects.requireNonNull(decision));
      case INVALID_API_KEY -> writeJson(response, HttpStatus.UNAUTHORIZED, INVALID_API_KEY_BODY);
      case STORE_UNAVAILABLE ->
          writeJson(response, HttpStatus.SERVICE_UNAVAILABLE, STORE_UNAVAILABLE_BODY);
    }
  }

  private static String pathWithinApplication(HttpServletRequest request) {
    return request.getRequestURI().substring(request.getContextPath().length());
  }

  private static void writeRateLimitHeaders(HttpServletResponse response, Decision decision) {
    response.setHeader(LIMIT_HEADER, Long.toString(decision.limit()));
    response.setHeader(REMAINING_HEADER, Long.toString(decision.remaining()));
    response.setHeader(RESET_HEADER, Long.toString(decision.resetEpochSeconds()));
  }

  private static void writeRateLimited(HttpServletResponse response, Decision decision)
      throws IOException {
    long retryAfter = decision.retryAfterSeconds();
    response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(retryAfter));
    writeJson(
        response,
        HttpStatus.TOO_MANY_REQUESTS,
        String.format(Locale.ROOT, RATE_LIMITED_BODY, retryAfter));
  }

  private static void writeJson(HttpServletResponse response, HttpStatus status, String body)
      throws IOException {
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    response.getWriter().write(body);
  }
}
