package com.hikmetkutuk.ratelimiter.core;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;

/**
 * Sliding window log: every permit is stored as a timestamp; the window is {@code (now - W, now]}.
 *
 * <p>Exact, but memory grows with the limit: up to {@code limit} timestamps per key.
 *
 * <p>Timestamps never decrease: if the clock steps back, new entries repeat the latest one.
 */
public final class SlidingWindowLogRateLimiter extends KeyedRateLimiter<Deque<Long>> {

  private final long windowMillis;

  public SlidingWindowLogRateLimiter(Clock clock, long limit, Duration window) {
    super(clock, limit);
    this.windowMillis = positiveMillis(window);
  }

  @Override
  Deque<Long> newState(long nowMillis) {
    return new ArrayDeque<>();
  }

  @Override
  Decision acquire(Deque<Long> log, int permits, long nowMillis) {
    prune(log, nowMillis);
    if (log.size() + permits <= limit) {
      long timestamp = log.isEmpty() ? nowMillis : Math.max(nowMillis, log.getLast());
      for (int i = 0; i < permits; i++) {
        log.addLast(timestamp);
      }
      return allow(limit - log.size(), log.getLast() + windowMillis);
    }
    long resetAt = log.getLast() + windowMillis;
    // The request fits once the oldest (size + permits - limit) entries have expired.
    long mustExpire = log.size() + (long) permits - limit;
    long retryAfter = nthOldest(log, mustExpire) + windowMillis - nowMillis;
    return reject(limit - log.size(), resetAt, retryAfter);
  }

  @Override
  boolean isIdle(Deque<Long> log, long nowMillis) {
    return log.isEmpty() || log.getLast() <= nowMillis - windowMillis;
  }

  private void prune(Deque<Long> log, long nowMillis) {
    while (!log.isEmpty() && log.getFirst() <= nowMillis - windowMillis) {
      log.removeFirst();
    }
  }

  private static long nthOldest(Deque<Long> log, long n) {
    Iterator<Long> it = log.iterator();
    long value = it.next();
    for (long i = 1; i < n; i++) {
      value = it.next();
    }
    return value;
  }
}
