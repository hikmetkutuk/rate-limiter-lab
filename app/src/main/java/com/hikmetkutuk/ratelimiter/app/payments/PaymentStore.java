package com.hikmetkutuk.ratelimiter.app.payments;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * In-memory payments, oldest first. Keeps only the latest {@value #CAPACITY} so the demo cannot
 * grow without bound.
 */
@Component
public class PaymentStore {

  static final int CAPACITY = 1000;

  private final Clock clock;
  private final Map<String, Payment> payments =
      new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Payment> eldest) {
          return size() > CAPACITY;
        }
      };
  private long sequence;

  public PaymentStore(Clock clock) {
    this.clock = clock;
  }

  public synchronized Payment create(PaymentRequest request) {
    sequence++;
    Payment payment =
        new Payment("pay_" + sequence, request.amount(), request.currency(), clock.instant());
    payments.put(payment.id(), payment);
    return payment;
  }

  public synchronized List<Payment> findAll() {
    return List.copyOf(payments.values());
  }

  public synchronized Optional<Payment> findById(String id) {
    return Optional.ofNullable(payments.get(id));
  }
}
