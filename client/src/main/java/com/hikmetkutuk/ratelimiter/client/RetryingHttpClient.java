package com.hikmetkutuk.ratelimiter.client;

import java.io.Closeable;
import java.io.IOException;
import java.lang.System.Logger.Level;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Flow;
import java.util.random.RandomGenerator;
import java.util.stream.BaseStream;

/**
 * Wraps {@link HttpClient} and retries rate-limited and transient failures with backoff + jitter.
 *
 * <ul>
 *   <li><b>429</b> is retried for every method, {@code POST} included: the rate limit filter
 *       rejects the request before any controller runs, so nothing was processed.
 *   <li><b>503</b> and {@link IOException} are retried only for idempotent methods ({@code GET},
 *       {@code HEAD}, {@code PUT}, {@code DELETE}, {@code OPTIONS}); a {@code POST} may have been
 *       processed, and retrying it safely needs an idempotency key.
 *   <li>Every other response is returned as is.
 * </ul>
 *
 * <p>A {@code Retry-After} header (seconds or HTTP-date) wins over the backoff: the client waits
 * {@code Retry-After + random(0, baseDelay)}. If it asks for more than {@code maxDelay}, the
 * response is returned without waiting. When the attempts run out the last response is returned; if
 * the last attempt failed with an {@link IOException}, that exception is thrown with the earlier
 * ones as suppressed exceptions.
 *
 * <p>Every attempt sends the same {@link HttpRequest}, so its body publisher must be replayable:
 * {@code BodyPublishers.noBody()}, {@code ofString}, {@code ofByteArray} and {@code ofFile} are; a
 * one-shot source such as {@code ofInputStream} over a single stream or {@code fromPublisher} is
 * not, and a retry would send an empty or truncated body.
 *
 * <p>{@code maxDelay} bounds each wait, not the whole call. In the worst case {@code send} blocks
 * for {@code (maxAttempts - 1) × (maxDelay + baseDelay)} plus one request timeout per attempt; with
 * {@link RetryPolicy#defaults()} that is about 92 s of waiting. Callers that need a deadline must
 * pick a smaller policy.
 *
 * <p>The body of a response that is retried is released before waiting: a {@link Closeable} body
 * ({@code ofInputStream()}) or a {@link BaseStream} body ({@code ofLines()}) is closed, and a
 * {@link Flow.Publisher} body ({@code ofPublisher()}) is cancelled. A handler that maps the body
 * into another type must read it fully, otherwise the connection stays busy until garbage
 * collection. The returned response belongs to the caller.
 *
 * <p>Timeouts belong to the {@link HttpClient} ({@code connectTimeout}) and to each request ({@code
 * HttpRequest.Builder.timeout}). Without them a server that accepts the connection and never
 * answers blocks the call forever, and the {@link java.net.http.HttpTimeoutException} retry never
 * happens.
 *
 * <p>Log lines name the request URI without its query and user info, which may carry credentials.
 */
public final class RetryingHttpClient {

  static final int TOO_MANY_REQUESTS = 429;
  static final int SERVICE_UNAVAILABLE = 503;
  static final Set<String> IDEMPOTENT_METHODS = Set.of("GET", "HEAD", "PUT", "DELETE", "OPTIONS");

  private static final System.Logger LOG = System.getLogger(RetryingHttpClient.class.getName());

  private final HttpClient http;
  private final RetryPolicy policy;
  private final BackoffCalculator backoff;
  private final Sleeper sleeper;
  private final Clock clock;

  private RetryingHttpClient(Builder builder) {
    this.http = builder.http;
    this.policy = builder.retryPolicy;
    this.backoff = new BackoffCalculator(builder.retryPolicy, builder.randomGenerator);
    this.sleeper = builder.waiter;
    this.clock = builder.dateClock;
  }

  public static Builder builder(HttpClient http) {
    return new Builder(http);
  }

  /**
   * Sends {@code request}, retrying as described in the class comment.
   *
   * @return the last response
   * @throws IOException if the last attempt failed with one
   * @throws InterruptedException if interrupted while sending or waiting
   */
  public <T> HttpResponse<T> send(HttpRequest request, BodyHandler<T> handler)
      throws IOException, InterruptedException {
    List<IOException> failures = new ArrayList<>();
    for (int retry = 0; ; retry++) {
      HttpResponse<T> response = null;
      try {
        response = http.send(request, handler);
      } catch (IOException e) {
        failures.add(e);
      }
      Optional<Duration> delay =
          retry + 1 < policy.maxAttempts()
              ? nextDelay(request.method(), response, retry)
              : Optional.empty();
      if (delay.isEmpty()) {
        return lastResult(response, failures);
      }
      release(response);
      logRetry(request, response, failures, retry, delay.get());
      sleeper.sleep(delay.get());
    }
  }

  /** How long to wait before retrying, or empty when the outcome is final. */
  private Optional<Duration> nextDelay(String method, HttpResponse<?> response, int retry) {
    boolean idempotent = IDEMPOTENT_METHODS.contains(method);
    if (response == null) {
      return idempotent ? Optional.of(backoff.backoff(retry)) : Optional.empty();
    }
    int status = response.statusCode();
    boolean retryable =
        status == TOO_MANY_REQUESTS || (status == SERVICE_UNAVAILABLE && idempotent);
    return retryable ? delayFor(response, retry) : Optional.empty();
  }

  private Optional<Duration> delayFor(HttpResponse<?> response, int retry) {
    Optional<Duration> retryAfter = RetryAfter.parse(response.headers(), clock.instant());
    if (retryAfter.isEmpty()) {
      return Optional.of(backoff.backoff(retry));
    }
    Duration wait = retryAfter.get();
    if (wait.compareTo(policy.maxDelay()) > 0) {
      LOG.log(
          Level.WARNING,
          () ->
              "%s %s -> %d, Retry-After %d s exceeds maxDelay %d s; giving up"
                  .formatted(
                      response.request().method(),
                      forLog(response.uri()),
                      response.statusCode(),
                      wait.toSeconds(),
                      policy.maxDelay().toSeconds()));
      return Optional.empty();
    }
    return Optional.of(backoff.afterRetryAfter(wait));
  }

  private static <T> HttpResponse<T> lastResult(
      HttpResponse<T> response, List<IOException> failures) throws IOException {
    if (response != null) {
      return response;
    }
    IOException last = failures.getLast();
    failures.subList(0, failures.size() - 1).forEach(last::addSuppressed);
    throw last;
  }

  /** Frees the body of a response that is replaced by a retry, so its connection is reusable. */
  // PMD misses close() on a pattern variable; closing the body is this method's whole job.
  @SuppressWarnings("PMD.CloseResource")
  private static void release(HttpResponse<?> response) {
    if (response == null) {
      return;
    }
    Object body = response.body();
    try {
      if (body instanceof Closeable closeable) {
        closeable.close();
      } else if (body instanceof BaseStream<?, ?> stream) {
        stream.close();
      } else if (body instanceof Flow.Publisher<?> publisher) {
        publisher.subscribe(new CancellingSubscriber());
      }
    } catch (IOException e) {
      LOG.log(Level.DEBUG, "Could not close the body of a retried response", e);
    }
  }

  /** Scheme, host, port and path of {@code uri}; the query and user info may hold credentials. */
  static String forLog(URI uri) {
    String port = uri.getPort() == -1 ? "" : ":" + uri.getPort();
    String path = uri.getRawPath() == null ? "" : uri.getRawPath();
    return uri.getScheme() + "://" + uri.getHost() + port + path;
  }

  private void logRetry(
      HttpRequest request,
      HttpResponse<?> response,
      List<IOException> failures,
      int retry,
      Duration delay) {
    LOG.log(
        Level.INFO,
        () ->
            "%s %s -> %s; retry %d/%d in %d ms"
                .formatted(
                    request.method(),
                    forLog(request.uri()),
                    outcome(response, failures),
                    retry + 1,
                    policy.maxAttempts() - 1,
                    delay.toMillis()));
  }

  private static String outcome(HttpResponse<?> response, List<IOException> failures) {
    if (response == null) {
      return failures.getLast().getClass().getSimpleName();
    }
    return response
        .headers()
        .firstValue(RetryAfter.HEADER)
        .map(value -> response.statusCode() + " (Retry-After " + value + ")")
        .orElseGet(() -> String.valueOf(response.statusCode()));
  }

  /** Cancels the body publisher of a discarded response, which releases its connection. */
  private static final class CancellingSubscriber implements Flow.Subscriber<Object> {

    @Override
    public void onSubscribe(Flow.Subscription subscription) {
      subscription.cancel();
    }

    @Override
    public void onNext(Object item) {
      // Cancelled in onSubscribe; nothing is requested.
    }

    @Override
    public void onError(Throwable throwable) {
      // The response is discarded; its errors do not matter.
    }

    @Override
    public void onComplete() {
      // Nothing to finish.
    }
  }

  /**
   * Builds a {@link RetryingHttpClient}; every setting except the {@link HttpClient} is optional.
   */
  public static final class Builder {

    private final HttpClient http;
    private RetryPolicy retryPolicy = RetryPolicy.defaults();
    private Sleeper waiter = Thread::sleep;
    // Jitter only spreads load, so a non-cryptographic generator is fine. Random is thread-safe.
    private RandomGenerator randomGenerator = new Random(); // NOSONAR S2245: jitter, not security
    private Clock dateClock = Clock.systemUTC();

    private Builder(HttpClient http) {
      this.http = Objects.requireNonNull(http, "http");
    }

    public Builder policy(RetryPolicy newPolicy) {
      this.retryPolicy = Objects.requireNonNull(newPolicy, "policy");
      return this;
    }

    /** Replaces {@link Thread#sleep(Duration)}; tests record the waits instead. */
    public Builder sleeper(Sleeper newSleeper) {
      this.waiter = Objects.requireNonNull(newSleeper, "sleeper");
      return this;
    }

    /**
     * A seeded generator makes the waits repeatable. Must be thread-safe if the client is shared.
     */
    public Builder random(RandomGenerator newRandom) {
      this.randomGenerator = Objects.requireNonNull(newRandom, "random");
      return this;
    }

    /** Clock used to turn an HTTP-date {@code Retry-After} into a wait. */
    public Builder clock(Clock newClock) {
      this.dateClock = Objects.requireNonNull(newClock, "clock");
      return this;
    }

    public RetryingHttpClient build() {
      return new RetryingHttpClient(this);
    }
  }
}
