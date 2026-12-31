package com.hikmetkutuk.ratelimiter.core;

import java.time.Clock;
import java.time.Duration;

/**
 * Sliding window counter: the previous window's count is added with a weight that shrinks as the
 * current window advances.
 *
 * <p>{@code estimate = previous × (1 − elapsed / W) + current}. Example from the article: 42 × 0.75
 * + 18 = 49.5. A request passes when {@code estimate + permits <= limit}.
 *
 * <p>If the clock steps back, the counts stay in the later window until the clock reaches it again.
 */
public final class SlidingWindowCounterRateLimiter
    extends KeyedRateLimiter<SlidingWindowCounterRateLimiter.State> {

  static final class State {
    long windowStart;
    long previous;
    long current;
  }

  private final long windowMillis;

  public SlidingWindowCounterRateLimiter(Clock clock, long limit, Duration window) {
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
    roll(state, nowMillis);
    double elapsed = (double) elapsedMillis(state.windowStart, nowMillis);
    double estimate = estimate(state, elapsed);
    if (estimate + permits <= (double) limit) {
      state.current += permits;
      return allow(remaining(estimate + permits), resetAt(state, nowMillis));
    }
    return reject(
        remaining(estimate), resetAt(state, nowMillis), retryAfter(state, permits, nowMillis));
  }

  @Override
  boolean isIdle(State state, long nowMillis) {
    return nowMillis >= state.windowStart + 2 * windowMillis;
  }

  /** Shifts the current count into "previous" when a new window has started. */
  private void roll(State state, long nowMillis) {
    long windowStart = windowStartOf(nowMillis, windowMillis);
    if (windowStart <= state.windowStart) {
      return;
    }
    state.previous = windowStart == state.windowStart + windowMillis ? state.current : 0;
    state.current = 0;
    state.windowStart = windowStart;
  }

  private double estimate(State state, double elapsedMillis) {
    return (double) state.previous * (1 - elapsedMillis / (double) windowMillis)
        + (double) state.current;
  }

  private long remaining(double used) {
    return Math.max(0, (long) Math.floor((double) limit - used));
  }

  /**
   * The moment the estimate drops to zero: the current count fades out two windows later, the
   * previous count one window later.
   */
  private long resetAt(State state, long nowMillis) {
    if (state.current > 0) {
      return state.windowStart + 2 * windowMillis;
    }
    if (state.previous > 0) {
      return state.windowStart + windowMillis;
    }
    return nowMillis;
  }

  /**
   * Earliest moment the request fits. First searched in this window (as the previous count's weight
   * shrinks), otherwise in the next one (once the current count becomes "previous").
   */
  private long retryAfter(State state, int permits, long nowMillis) {
    long free = limit - state.current - permits;
    if (free >= 0) {
      double elapsedNeeded = (double) windowMillis * (1 - (double) free / (double) state.previous);
      return ceilMillis((double) state.windowStart + elapsedNeeded - (double) nowMillis);
    }
    long nextStart = state.windowStart + windowMillis;
    double elapsedNeeded =
        (double) windowMillis * (1 - (double) (limit - permits) / (double) state.current);
    return ceilMillis((double) nextStart + elapsedNeeded - (double) nowMillis);
  }
}
