package com.hikmetkutuk.ratelimiter.core;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Shared skeleton for algorithms that keep state per key.
 *
 * <p>Each key's state is updated inside {@link ConcurrentHashMap#compute}: requests for the same
 * key are serialized, different keys never wait for each other. Eviction is atomic per key as well
 * ({@code computeIfPresent}), so it cannot race with a request.
 *
 * <p>The clock is read inside {@code compute} too. Read before it, a request could take the time
 * just before a window boundary and be applied after a request that already opened the new window.
 * The clock itself may still step back (NTP), so algorithms must accept a {@code nowMillis} that is
 * earlier than the state.
 *
 * @param <S> mutable, algorithm specific state
 */
abstract class KeyedRateLimiter<S> implements RateLimiter {

  private final ConcurrentMap<String, S> states = new ConcurrentHashMap<>();
  private final Clock clock;
  protected final long limit;

  protected KeyedRateLimiter(Clock clock, long limit) {
    if (limit < 1) {
      throw new IllegalArgumentException("limit must be >= 1");
    }
    this.clock = Objects.requireNonNull(clock, "clock");
    this.limit = limit;
  }

  @Override
  public final Decision tryAcquire(String key, int permits) {
    Objects.requireNonNull(key, "key");
    if (permits < 1 || permits > limit) {
      throw new IllegalArgumentException("permits must be in [1, " + limit + "]");
    }
    AtomicReference<Decision> result = new AtomicReference<>();
    states.compute(
        key,
        (_, state) -> {
          long now = clock.millis();
          S current = state == null ? newState(now) : state;
          result.set(acquire(current, permits, now));
          return current;
        });
    return result.get();
  }

  @Override
  public final int evictIdle() {
    long now = clock.millis();
    AtomicInteger removed = new AtomicInteger();
    for (String key : states.keySet()) {
      states.computeIfPresent(
          key,
          (_, state) -> {
            if (isIdle(state, now)) {
              removed.incrementAndGet();
              return null;
            }
            return state;
          });
    }
    return removed.get();
  }

  /** Number of tracked keys; visible for tests. */
  int size() {
    return states.size();
  }

  abstract S newState(long nowMillis);

  abstract Decision acquire(S state, int permits, long nowMillis);

  /** Returns {@code true} when the state behaves exactly like a freshly created one. */
  abstract boolean isIdle(S state, long nowMillis);

  protected final Decision allow(long remaining, long resetAtMillis) {
    return new Decision(true, limit, remaining, Instant.ofEpochMilli(resetAtMillis), Duration.ZERO);
  }

  protected final Decision reject(long remaining, long resetAtMillis, long retryAfterMillis) {
    return new Decision(
        false,
        limit,
        remaining,
        Instant.ofEpochMilli(resetAtMillis),
        Duration.ofMillis(retryAfterMillis));
  }

  protected static long ceilMillis(double millis) {
    return (long) Math.ceil(millis);
  }

  /** Time since {@code sinceMillis}; zero, never negative, when the clock has stepped back. */
  protected static long elapsedMillis(long sinceMillis, long nowMillis) {
    return Math.max(0, nowMillis - sinceMillis);
  }

  /** Start of the epoch-aligned window that contains {@code nowMillis}. */
  protected static long windowStartOf(long nowMillis, long windowMillis) {
    return nowMillis - Math.floorMod(nowMillis, windowMillis);
  }

  protected static long positiveMillis(Duration window) {
    long millis = Objects.requireNonNull(window, "window").toMillis();
    if (millis < 1) {
      throw new IllegalArgumentException("window must be at least 1 ms");
    }
    return millis;
  }

  protected static double positiveRatePerMilli(double perSecond, String name) {
    if (!Double.isFinite(perSecond) || perSecond <= 0) {
      throw new IllegalArgumentException(name + " must be a positive finite number");
    }
    return perSecond / 1000;
  }
}
