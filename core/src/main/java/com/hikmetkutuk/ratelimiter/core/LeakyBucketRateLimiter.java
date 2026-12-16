package com.hikmetkutuk.ratelimiter.core;

import java.time.Clock;

/**
 * Leaky bucket (counter model): every request adds water to the bucket, which drains at {@code
 * leakPerSecond}; a request that would overflow it is rejected.
 *
 * <p>In the counter model the accept/reject decisions mirror a token bucket with the same capacity
 * and rate; the two only differ in the queue model (holding requests and processing them at a
 * constant rate), which is outside the first release.
 */
public final class LeakyBucketRateLimiter extends KeyedRateLimiter<LeakyBucketRateLimiter.State> {

  static final class State {
    double level;
    long lastLeak;
  }

  private final double leakPerMilli;

  public LeakyBucketRateLimiter(Clock clock, long capacity, double leakPerSecond) {
    super(clock, capacity);
    this.leakPerMilli = positiveRatePerMilli(leakPerSecond, "leakPerSecond");
  }

  @Override
  protected State newState(long nowMillis) {
    State state = new State();
    state.lastLeak = nowMillis;
    return state;
  }

  @Override
  protected Decision acquire(State state, int permits, long nowMillis) {
    state.level = levelAt(state, nowMillis);
    state.lastLeak = nowMillis;
    if (state.level + permits <= limit) {
      state.level += permits;
      return allow(remaining(state), resetAt(state, nowMillis));
    }
    long retryAfter = ceilMillis((state.level + permits - limit) / leakPerMilli);
    return reject(remaining(state), resetAt(state, nowMillis), retryAfter);
  }

  @Override
  protected boolean isIdle(State state, long nowMillis) {
    return levelAt(state, nowMillis) <= 0;
  }

  private double levelAt(State state, long nowMillis) {
    return Math.max(0, state.level - (nowMillis - state.lastLeak) * leakPerMilli);
  }

  private long remaining(State state) {
    return (long) Math.floor(limit - state.level);
  }

  private long resetAt(State state, long nowMillis) {
    return nowMillis + ceilMillis(state.level / leakPerMilli);
  }
}
