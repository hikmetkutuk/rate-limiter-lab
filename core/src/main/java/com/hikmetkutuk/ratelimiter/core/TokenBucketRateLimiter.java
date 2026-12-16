package com.hikmetkutuk.ratelimiter.core;

import java.time.Clock;

/**
 * Token bucket: the bucket starts full with {@code capacity} tokens and refills at {@code
 * refillPerSecond}; every request spends tokens. Allows bursts up to the capacity.
 */
public final class TokenBucketRateLimiter extends KeyedRateLimiter<TokenBucketRateLimiter.State> {

  static final class State {
    double tokens;
    long lastRefill;
  }

  private final double refillPerMilli;

  public TokenBucketRateLimiter(Clock clock, long capacity, double refillPerSecond) {
    super(clock, capacity);
    this.refillPerMilli = positiveRatePerMilli(refillPerSecond, "refillPerSecond");
  }

  @Override
  protected State newState(long nowMillis) {
    State state = new State();
    state.tokens = limit;
    state.lastRefill = nowMillis;
    return state;
  }

  @Override
  protected Decision acquire(State state, int permits, long nowMillis) {
    state.tokens = tokensAt(state, nowMillis);
    state.lastRefill = nowMillis;
    if (state.tokens >= permits) {
      state.tokens -= permits;
      return allow(remaining(state), resetAt(state, nowMillis));
    }
    long retryAfter = ceilMillis((permits - state.tokens) / refillPerMilli);
    return reject(remaining(state), resetAt(state, nowMillis), retryAfter);
  }

  @Override
  protected boolean isIdle(State state, long nowMillis) {
    return tokensAt(state, nowMillis) >= limit;
  }

  private double tokensAt(State state, long nowMillis) {
    return Math.min(limit, state.tokens + (nowMillis - state.lastRefill) * refillPerMilli);
  }

  private static long remaining(State state) {
    return (long) Math.floor(state.tokens);
  }

  private long resetAt(State state, long nowMillis) {
    return nowMillis + ceilMillis((limit - state.tokens) / refillPerMilli);
  }
}
