package com.hikmetkutuk.ratelimiter.core;

import java.time.Clock;

/**
 * Leaky bucket (counter model): every request adds water to the bucket, which drains at {@code
 * leakPerSecond}; a request that would overflow it is rejected.
 *
 * <p>In the counter model the accept/reject decisions mirror a token bucket with the same capacity
 * and rate; the two only differ in the queue model (holding requests and processing them at a
 * constant rate), which is outside the first release.
 *
 * <p>If the clock steps back, draining pauses until the clock reaches the last leak again.
 */
public final class LeakyBucketRateLimiter extends KeyedRateLimiter<LeakyBucketRateLimiter.State> {

  static final class State {
    double level;
    long lastLeak;
  }

  private final double leakPerMilli;

  /** {@code limit} as a double; precision loss only above 2^53 units. */
  private final double capacity;

  public LeakyBucketRateLimiter(Clock clock, long capacity, double leakPerSecond) {
    super(clock, capacity);
    this.leakPerMilli = positiveRatePerMilli(leakPerSecond, "leakPerSecond");
    this.capacity = (double) capacity;
  }

  @Override
  State newState(long nowMillis) {
    State state = new State();
    state.lastLeak = nowMillis;
    return state;
  }

  @Override
  Decision acquire(State state, int permits, long nowMillis) {
    state.level = levelAt(state, nowMillis);
    state.lastLeak = Math.max(state.lastLeak, nowMillis);
    if (state.level + permits <= capacity) {
      state.level += permits;
      return allow(remaining(state), resetAt(state));
    }
    long fitsAt = state.lastLeak + ceilMillis((state.level + permits - capacity) / leakPerMilli);
    return reject(remaining(state), resetAt(state), fitsAt - nowMillis);
  }

  @Override
  boolean isIdle(State state, long nowMillis) {
    return levelAt(state, nowMillis) <= 0;
  }

  private double levelAt(State state, long nowMillis) {
    double elapsed = (double) elapsedMillis(state.lastLeak, nowMillis);
    return Math.max(0, state.level - elapsed * leakPerMilli);
  }

  private long remaining(State state) {
    return (long) Math.floor(capacity - state.level);
  }

  private long resetAt(State state) {
    return state.lastLeak + ceilMillis(state.level / leakPerMilli);
  }
}
