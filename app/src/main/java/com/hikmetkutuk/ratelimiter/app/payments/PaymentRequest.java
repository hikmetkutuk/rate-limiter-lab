package com.hikmetkutuk.ratelimiter.app.payments;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

/**
 * Body of {@code POST /api/payments}.
 *
 * @param amount in minor units (cents)
 * @param currency ISO 4217 code, such as {@code EUR}
 */
public record PaymentRequest(
    @NotNull @Positive Long amount, @NotNull @Pattern(regexp = "[A-Z]{3}") String currency) {}
