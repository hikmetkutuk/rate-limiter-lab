package com.hikmetkutuk.ratelimiter.client;

/**
 * How {@link BackoffCalculator} spreads retries so clients rejected together do not come back
 * together (thundering herd). {@code n} is the zero-based retry index.
 */
public enum Jitter {

  /** {@code random(0, min(maxDelay, baseDelay × 2^n))}: the widest spread; the default. */
  FULL,

  /**
   * {@code min(baseDelay × 2^n + random(0, 1000 ms), maxDelay)}: the formula from the <a
   * href="https://hikmetkutuk.com/blog/rate-limiting-algoritmalari-ve-production-uygulamasi">blog
   * post</a>.
   */
  ADDITIVE
}
