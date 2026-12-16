package com.hikmetkutuk.ratelimiter.client;

import java.time.Duration;

/** Waits between attempts; tests replace it with a recorder so they never sleep. */
@FunctionalInterface
public interface Sleeper {

  void sleep(Duration duration) throws InterruptedException;
}
