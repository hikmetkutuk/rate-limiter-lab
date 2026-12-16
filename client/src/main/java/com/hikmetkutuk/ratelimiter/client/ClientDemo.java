package com.hikmetkutuk.ratelimiter.client;

import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.SplittableRandom;
import java.util.stream.IntStream;

/**
 * Command-line demo of the client.
 *
 * <ul>
 *   <li>{@code herd}: no server. 100 clients get a 429 at the same moment; prints when each one
 *       retries for the first time, without jitter, with {@link Jitter#ADDITIVE} and with {@link
 *       Jitter#FULL}, as a text histogram with a fixed seed.
 *   <li>{@code payments [baseUrl]}: against the compose stack (default {@code
 *       http://localhost:8080}), sends 8 {@code POST /api/payments} with the same API key; the
 *       endpoint layer allows 5, so the client logs the 429s and the waits it takes.
 * </ul>
 */
final class ClientDemo {

  static final int HERD_SIZE = 100;
  static final int BUCKET_MILLIS = 100;
  static final int BUCKET_COUNT = 16;

  private static final long SEED = 42;
  private static final int CLIENTS_PER_MARK = 2;
  private static final int PAYMENT_COUNT = 8;
  private static final URI DEFAULT_BASE_URI = URI.create("http://localhost:8080");

  // The lab server's own header; IntelliJ only knows registered ones.
  @SuppressWarnings("UastIncorrectHttpHeaderInspection")
  private static final String API_KEY_HEADER = "X-API-Key"; // NOSONAR header name, not a secret

  private static final String API_KEY = "demo-free-key"; // NOSONAR public demo key, not a secret
  // A demo meant to be copied: every external call gets a deadline.
  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
  private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);
  private static final String PAYMENT_BODY = "{\"amount\":1000,\"currency\":\"EUR\"}";

  /** First-retry delay without jitter and with each {@link Jitter} mode. */
  enum HerdMode {
    NO_JITTER,
    ADDITIVE,
    FULL
  }

  private ClientDemo() {}

  static void main(String[] args) throws IOException, InterruptedException {
    PrintStream out = System.out; // NOSONAR S106: the console is this demo's output
    String scenario = args.length > 0 ? args[0] : "";
    switch (scenario) {
      case "herd" -> printHerd(out);
      case "payments" -> payments(args.length > 1 ? URI.create(args[1]) : DEFAULT_BASE_URI, out);
      default -> out.println("usage: ClientDemo herd | payments [baseUrl]");
    }
  }

  /**
   * How many of the {@link #HERD_SIZE} clients retry in each {@link #BUCKET_MILLIS} bucket; the
   * last bucket also holds anything later.
   */
  static int[] herdHistogram(HerdMode mode) {
    var policy =
        RetryPolicy.defaults()
            .withJitter(mode == HerdMode.ADDITIVE ? Jitter.ADDITIVE : Jitter.FULL);
    var calculator = new BackoffCalculator(policy, new SplittableRandom(SEED));
    int[] buckets = new int[BUCKET_COUNT];
    for (int client = 0; client < HERD_SIZE; client++) {
      long delay =
          mode == HerdMode.NO_JITTER
              ? calculator.exponentialMillis(0)
              : calculator.backoff(0).toMillis();
      buckets[(int) Math.min(delay / BUCKET_MILLIS, BUCKET_COUNT - 1L)]++;
    }
    return buckets;
  }

  private static void printHerd(PrintStream out) {
    out.printf(
        "%d clients get a 429 at t = 0; first retry, base delay %d ms, seed %d%n",
        HERD_SIZE, RetryPolicy.DEFAULT_BASE_DELAY.toMillis(), SEED);
    for (HerdMode mode : HerdMode.values()) {
      out.printf("%n%s (# = %d clients)%n", mode, CLIENTS_PER_MARK);
      int[] buckets = herdHistogram(mode);
      IntStream.range(0, BUCKET_COUNT)
          .forEach(i ->
              out.printf(
                  "%5d ms | %-50s %3d%n",
                  i * BUCKET_MILLIS, "#".repeat(buckets[i] / CLIENTS_PER_MARK), buckets[i]));
    }
  }

  private static void payments(URI baseUri, PrintStream out)
      throws IOException, InterruptedException {
    URI uri = baseUri.resolve("/api/payments");
    try (HttpClient http = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build()) {
      var client = RetryingHttpClient.builder(http).random(new SplittableRandom(SEED)).build();
      for (int i = 1; i <= PAYMENT_COUNT; i++) {
        HttpRequest request =
            HttpRequest.newBuilder(uri)
                .timeout(REQUEST_TIMEOUT)
                .header(API_KEY_HEADER, API_KEY)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(PAYMENT_BODY))
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        out.printf("payment %d -> %d %s%n", i, response.statusCode(), response.body());
      }
    }
  }
}
