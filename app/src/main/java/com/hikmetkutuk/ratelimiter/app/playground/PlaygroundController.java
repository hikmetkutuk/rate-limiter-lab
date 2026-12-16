package com.hikmetkutuk.ratelimiter.app.playground;

import com.hikmetkutuk.ratelimiter.app.ratelimit.LimiterAlgorithm;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * {@code GET /demo/{algorithm}}: try one algorithm in isolation. The rate limit filter does the
 * counting; this endpoint only confirms that the request got through.
 */
@RestController
public class PlaygroundController {

  /** Response of an allowed playground request. */
  public record PlaygroundResponse(String algorithm, String result) {}

  @GetMapping("/demo/{algorithm}")
  public PlaygroundResponse demo(@PathVariable String algorithm) {
    LimiterAlgorithm known =
        LimiterAlgorithm.fromSlug(algorithm)
            .orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "unknown algorithm"));
    return new PlaygroundResponse(known.getSlug(), "allowed");
  }
}
