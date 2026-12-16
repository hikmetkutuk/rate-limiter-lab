package com.hikmetkutuk.ratelimiter.app.ratelimit;

import org.jspecify.annotations.Nullable;

/**
 * What the policy needs from an HTTP request.
 *
 * @param method HTTP method
 * @param path path within the application, as received (undecoded)
 * @param clientIp client address after trusted proxy headers are applied
 * @param apiKey value of {@code X-API-Key}, or {@code null}
 */
public record RateLimitRequest(
    String method, String path, String clientIp, @Nullable String apiKey) {}
