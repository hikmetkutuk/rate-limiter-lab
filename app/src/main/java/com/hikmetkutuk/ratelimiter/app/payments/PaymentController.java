package com.hikmetkutuk.ratelimiter.app.payments;

import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Stripe-like demo API. Reads are cheap; {@code POST} is the expensive endpoint with its own limit
 * layer.
 */
@RestController
@RequestMapping("/api/payments")
public class PaymentController {

  private final PaymentStore store;

  public PaymentController(PaymentStore store) {
    this.store = store;
  }

  @GetMapping
  public List<Payment> list() {
    return store.findAll();
  }

  @GetMapping("/{id}")
  public Payment get(@PathVariable String id) {
    return store
        .findById(id)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "payment not found"));
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  public Payment create(@Valid @RequestBody PaymentRequest request) {
    return store.create(request);
  }
}
