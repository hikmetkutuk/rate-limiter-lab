package com.hikmetkutuk.ratelimiter.core;

import java.time.Clock;
import java.time.Duration;

/**
 * Fixed window: time is split into epoch-aligned windows and the counter restarts in each one.
 *
 * <p>Weakness: around a window boundary up to twice the limit can pass.
 *
 * <p>If the clock steps back, the count stays in the later window until the clock reaches it again.
 */
public final class FixedWindowRateLimiter extends KeyedRateLimiter<FixedWindowRateLimiter.State> {

  static final class State {
    long windowStart;
    long count;
  }

  private final long windowMillis;

  public FixedWindowRateLimiter(Clock clock, long limit, Duration window) {
    super(clock, limit);
    this.windowMillis = positiveMillis(window);
  }

  @Override
  State newState(long nowMillis) {
    State state = new State();
    state.windowStart = windowStartOf(nowMillis, windowMillis);
    return state;
  }

  @Override
  Decision acquire(State state, int permits, long nowMillis) {
    long windowStart = windowStartOf(nowMillis, windowMillis);
    if (windowStart > state.windowStart) {
      state.windowStart = windowStart;
      state.count = 0;
    }
    long windowEnd = state.windowStart + windowMillis;
    if (state.count + permits <= limit) {
      state.count += permits;
      return allow(limit - state.count, windowEnd);
    }
    return reject(limit - state.count, windowEnd, windowEnd - nowMillis);
  }

  @Override
  boolean isIdle(State state, long nowMillis) {
    return nowMillis >= state.windowStart + windowMillis;
  }
}
