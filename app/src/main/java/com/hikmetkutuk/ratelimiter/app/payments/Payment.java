package com.hikmetkutuk.ratelimiter.app.payments;

import java.time.Instant;

/**
 * A stored payment.
 *
 * @param amount in minor units (cents), as Stripe does
 */
public record Payment(String id, long amount, String currency, Instant createdAt) {}
