/**
 * Redis + Lua implementations of the core {@code RateLimiter}: every instance behind the load
 * balancer shares one counter, so the limit no longer multiplies by the number of instances.
 */
@NullMarked
package com.hikmetkutuk.ratelimiter.app.ratelimit.redis;

import org.jspecify.annotations.NullMarked;
