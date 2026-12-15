package com.hikmetkutuk.ratelimiter.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Entry point of the demo API that showcases layered rate limiting. */
@SpringBootApplication
public class RateLimiterLabApplication {

  public static void main(String[] args) {
    SpringApplication.run(RateLimiterLabApplication.class, args);
  }
}
