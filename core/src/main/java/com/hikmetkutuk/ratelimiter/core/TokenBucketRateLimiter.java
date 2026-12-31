package com.hikmetkutuk.ratelimiter.core;

import java.time.Clock;

/**
 * Token bucket: the bucket starts full with {@code capacity} tokens and refills at {@code
 * refillPerSecond}; every request spends tokens. Allows bursts up to the capacity.
 *
 * <p>If the clock steps back, refilling pauses until the clock reaches the last refill again.
 */
public final class TokenBucketRateLimiter extends KeyedRateLimiter<TokenBucketRateLimiter.State> {

  static final class State {
    double tokens;
    long lastRefill;
  }

  private final double refillPerMilli;

  /** {@code limit} as a double; precision loss only above 2^53 tokens. */
  private final double capacity;

  public TokenBucketRateLimiter(Clock clock, long capacity, double refillPerSecond) {
    super(clock, capacity);
    this.refillPerMilli = positiveRatePerMilli(refillPerSecond, "refillPerSecond");
    this.capacity = (double) capacity;
  }

  @Override
  State newState(long nowMillis) {
    State state = new State();
    state.tokens = capacity;
    state.lastRefill = nowMillis;
    return state;
  }

  @Override
  Decision acquire(State state, int permits, long nowMillis) {
    state.tokens = tokensAt(state, nowMillis);
    state.lastRefill = Math.max(state.lastRefill, nowMillis);
    if (state.tokens >= permits) {
      state.tokens -= permits;
      return allow(remaining(state), resetAt(state));
    }
    long fitsAt = state.lastRefill + ceilMillis((permits - state.tokens) / refillPerMilli);
    return reject(remaining(state), resetAt(state), fitsAt - nowMillis);
  }

  @Override
  boolean isIdle(State state, long nowMillis) {
    return tokensAt(state, nowMillis) >= capacity;
  }

  private double tokensAt(State state, long nowMillis) {
    double elapsed = (double) elapsedMillis(state.lastRefill, nowMillis);
    return Math.min(capacity, state.tokens + elapsed * refillPerMilli);
  }

  private static long remaining(State state) {
    return (long) Math.floor(state.tokens);
  }

  private long resetAt(State state) {
    return state.lastRefill + ceilMillis((capacity - state.tokens) / refillPerMilli);
  }
}
