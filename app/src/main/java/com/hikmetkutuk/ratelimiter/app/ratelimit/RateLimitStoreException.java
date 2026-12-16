package com.hikmetkutuk.ratelimiter.app.ratelimit;

import java.io.Serial;

/**
 * The shared limiter store (Redis) could not answer. {@link RateLimitPolicy} turns it into a pass
 * (fail-open) or a 503 (fail-closed), depending on {@code ratelimit.redis-failure}.
 */
public final class RateLimitStoreException extends RuntimeException {

  @Serial private static final long serialVersionUID = 1L;

  public RateLimitStoreException(String message, Throwable cause) {
    super(message, cause);
  }

  public RateLimitStoreException(String message) {
    super(message);
  }
}
