package com.hikmetkutuk.ratelimiter.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hikmetkutuk.ratelimiter.client.ScriptedServer.Reply;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.net.http.HttpResponse.BodySubscribers;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Retry rules of {@link RetryingHttpClient} against a scripted JDK {@code HttpServer}. */
class RetryingHttpClientTest {

  private static final int OK = 200;
  private static final int SERVER_ERROR = 500;
  private static final long SEED = 7;
  private static final RetryPolicy POLICY = RetryPolicy.defaults();
  private static final long BASE_MILLIS = POLICY.baseDelay().toMillis();
  private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");
  private static final String GET = "GET";
  private static final String POST = "POST";

  private final HttpClient http = HttpClient.newHttpClient();
  private final List<Duration> waits = new ArrayList<>();
  private final RetryingHttpClient client = clientWith(waits::add);

  @AfterEach
  void closeClient() {
    http.close();
  }

  @Test
  void waitsForRetryAfterPlusJitterThenSucceeds() throws Exception {
    try (var server = new ScriptedServer(Reply.tooManyRequests("2"), Reply.of(OK))) {
      HttpResponse<Void> response = send(POST, server.uri());

      assertThat(response.statusCode()).isEqualTo(OK);
      assertThat(server.methods()).containsExactly(POST, POST);
      assertThat(waits)
          .singleElement()
          .satisfies(wait -> assertBetween(wait, 2_000, 2_000 + BASE_MILLIS));
    }
  }

  /** Without {@code Retry-After} the waits are the calculator's backoffs, in order. */
  @Test
  void backsOffExponentiallyAndReturnsTheLast429() throws Exception {
    try (var server = new ScriptedServer(Reply.of(RetryingHttpClient.TOO_MANY_REQUESTS))) {
      HttpResponse<Void> response = send(GET, server.uri());

      var expected = new BackoffCalculator(POLICY, new SplittableRandom(SEED));
      assertThat(response.statusCode()).isEqualTo(RetryingHttpClient.TOO_MANY_REQUESTS);
      assertThat(server.methods()).hasSize(POLICY.maxAttempts());
      assertThat(waits)
          .containsExactly(expected.backoff(0), expected.backoff(1), expected.backoff(2));
    }
  }

  /** {@code maxDelay} itself is still obeyed; only longer waits make the client give up. */
  @Test
  void waitsForARetryAfterOfExactlyMaxDelay() throws Exception {
    long maxMillis = POLICY.maxDelay().toMillis();
    String atMax = Long.toString(POLICY.maxDelay().toSeconds());
    try (var server = new ScriptedServer(Reply.tooManyRequests(atMax), Reply.of(OK))) {
      assertThat(send(GET, server.uri()).statusCode()).isEqualTo(OK);
      assertThat(waits)
          .singleElement()
          .satisfies(wait -> assertBetween(wait, maxMillis, maxMillis + BASE_MILLIS));
    }
  }

  @Test
  void fallsBackToBackoffWhenRetryAfterIsMalformed() throws Exception {
    try (var server = new ScriptedServer(Reply.tooManyRequests("soon"), Reply.of(OK))) {
      assertThat(send(GET, server.uri()).statusCode()).isEqualTo(OK);

      var expected = new BackoffCalculator(POLICY, new SplittableRandom(SEED));
      assertThat(waits).containsExactly(expected.backoff(0));
    }
  }

  @Test
  void returnsAtOnceWhenRetryAfterExceedsMaxDelay() throws Exception {
    String tooLong = Long.toString(POLICY.maxDelay().toSeconds() + 1);
    try (var server = new ScriptedServer(Reply.tooManyRequests(tooLong))) {
      HttpResponse<Void> response = send(GET, server.uri());

      assertThat(response.statusCode()).isEqualTo(RetryingHttpClient.TOO_MANY_REQUESTS);
      assertThat(server.methods()).hasSize(1);
      assertThat(waits).isEmpty();
    }
  }

  @Test
  void readsAnHttpDateRetryAfter() throws Exception {
    String date =
        DateTimeFormatter.RFC_1123_DATE_TIME.format(
            ZonedDateTime.ofInstant(NOW.plusSeconds(3), ZoneOffset.UTC));
    try (var server = new ScriptedServer(Reply.tooManyRequests(date), Reply.of(OK))) {
      assertThat(send(GET, server.uri()).statusCode()).isEqualTo(OK);
      assertThat(waits)
          .singleElement()
          .satisfies(wait -> assertBetween(wait, 3_000, 3_000 + BASE_MILLIS));
    }
  }

  /** A 503 {@code POST} may have been processed; only idempotent methods retry it. */
  @Test
  void retries503OnlyForIdempotentMethods() throws Exception {
    Reply unavailable = Reply.of(RetryingHttpClient.SERVICE_UNAVAILABLE);
    try (var server = new ScriptedServer(unavailable, unavailable, Reply.of(OK))) {
      assertThat(send(POST, server.uri()).statusCode())
          .isEqualTo(RetryingHttpClient.SERVICE_UNAVAILABLE);
      assertThat(waits).isEmpty();

      assertThat(send(GET, server.uri()).statusCode()).isEqualTo(OK);
      assertThat(server.methods()).containsExactly(POST, GET, GET);
      assertThat(waits).hasSize(1);
    }
  }

  /** Listed by hand, not read from the production set, so dropping a method breaks the test. */
  @ParameterizedTest
  @ValueSource(strings = {GET, "HEAD", "PUT", "DELETE", "OPTIONS"})
  void retries503ForEveryIdempotentMethod(String method) throws Exception {
    Reply unavailable = Reply.of(RetryingHttpClient.SERVICE_UNAVAILABLE);
    try (var server = new ScriptedServer(unavailable, Reply.of(OK))) {
      assertThat(send(method, server.uri()).statusCode()).isEqualTo(OK);
      assertThat(server.methods()).containsExactly(method, method);
      assertThat(waits).hasSize(1);
    }
  }

  @Test
  void closesTheBodyOfARetriedResponseButNotTheReturnedOne() throws Exception {
    List<TrackedStream> bodies = new CopyOnWriteArrayList<>();
    BodyHandler<InputStream> tracking =
        _ ->
            BodySubscribers.mapping(
                BodySubscribers.ofInputStream(),
                in -> {
                  var body = new TrackedStream(in);
                  bodies.add(body);
                  return body;
                });
    try (var server = new ScriptedServer(Reply.tooManyRequests("1"), Reply.of(OK))) {
      HttpResponse<InputStream> response = client.send(request(GET, server.uri()), tracking);
      try (InputStream body = response.body()) {
        assertThat(response.statusCode()).isEqualTo(OK);
        assertThat(bodies).hasSize(2);
        assertThat(bodies.getFirst().closed).isTrue();
        assertThat(bodies.getLast().closed).isFalse();
        assertThat(body).isSameAs(bodies.getLast());
      }
    }
  }

  @Test
  void closesALinesBodyOfARetriedResponseButNotTheReturnedOne() throws Exception {
    List<AtomicBoolean> closedFlags = new CopyOnWriteArrayList<>();
    BodyHandler<Stream<String>> tracking =
        _ ->
            BodySubscribers.mapping(
                BodySubscribers.ofLines(StandardCharsets.UTF_8),
                lines -> {
                  var closed = new AtomicBoolean();
                  closedFlags.add(closed);
                  return lines.onClose(() -> closed.set(true));
                });
    try (var server = new ScriptedServer(Reply.tooManyRequests("1"), Reply.of(OK))) {
      HttpResponse<Stream<String>> response = client.send(request(GET, server.uri()), tracking);
      try (Stream<String> body = response.body()) {
        assertThat(response.statusCode()).isEqualTo(OK);
        assertThat(closedFlags).hasSize(2);
        assertThat(closedFlags.getFirst()).isTrue();
        assertThat(closedFlags.getLast()).isFalse();
        assertThat(body).isNotNull();
      }
    }
  }

  @Test
  void cancelsAPublisherBodyOfARetriedResponseButNotTheReturnedOne() throws Exception {
    List<TrackedPublisher> bodies = new CopyOnWriteArrayList<>();
    BodyHandler<Flow.Publisher<List<ByteBuffer>>> tracking =
        _ ->
            BodySubscribers.mapping(
                BodySubscribers.ofPublisher(),
                publisher -> {
                  var body = new TrackedPublisher(publisher);
                  bodies.add(body);
                  return body;
                });
    try (var server = new ScriptedServer(Reply.tooManyRequests("1"), Reply.of(OK))) {
      HttpResponse<Flow.Publisher<List<ByteBuffer>>> response =
          client.send(request(GET, server.uri()), tracking);

      assertThat(response.statusCode()).isEqualTo(OK);
      assertThat(bodies).hasSize(2);
      assertThat(bodies.getFirst().awaitCancel()).isTrue();
      assertThat(bodies.getLast().cancelled.getCount()).isEqualTo(1);
      // The returned body belongs to the test; release it so the client can close.
      bodies.getLast().subscribe(new CancelOnSubscribe());
      assertThat(bodies.getLast().awaitCancel()).isTrue();
    }
  }

  @Test
  void neverRetriesWhenOneAttemptIsAllowed() throws Exception {
    RetryPolicy once = new RetryPolicy(1, POLICY.baseDelay(), POLICY.maxDelay(), POLICY.jitter());
    RetryingHttpClient single =
        RetryingHttpClient.builder(http).policy(once).sleeper(waits::add).build();
    try (var server = new ScriptedServer(Reply.tooManyRequests("1"), Reply.of(OK))) {
      HttpResponse<Void> response =
          single.send(request(GET, server.uri()), HttpResponse.BodyHandlers.discarding());

      assertThat(response.statusCode()).isEqualTo(RetryingHttpClient.TOO_MANY_REQUESTS);
      assertThat(server.methods()).hasSize(1);
      assertThat(waits).isEmpty();
    }
  }

  @Test
  void obeysRetryAfterOnA503() throws Exception {
    var unavailable =
        new Reply(RetryingHttpClient.SERVICE_UNAVAILABLE, Map.of(RetryAfter.HEADER, "2"));
    try (var server = new ScriptedServer(unavailable, Reply.of(OK))) {
      assertThat(send(GET, server.uri()).statusCode()).isEqualTo(OK);
      assertThat(waits)
          .singleElement()
          .satisfies(wait -> assertBetween(wait, 2_000, 2_000 + BASE_MILLIS));
    }
  }

  @Test
  void stopsWhenInterruptedWhileWaiting() throws Exception {
    RetryingHttpClient interrupted =
        clientWith(_ -> {
          throw new InterruptedException("test");
        });
    try (var server = new ScriptedServer(Reply.tooManyRequests("1"), Reply.of(OK))) {
      assertThatThrownBy(() ->
              interrupted.send(request(GET, server.uri()), HttpResponse.BodyHandlers.discarding()))
          .isInstanceOf(InterruptedException.class);
      assertThat(server.methods()).hasSize(1);
    }
  }

  /** Without a sleeper the client really sleeps; a 1 ms policy keeps the test fast. */
  @Test
  void retriesWithTheDefaultSleeper() throws Exception {
    Duration oneMilli = Duration.ofMillis(1);
    RetryingHttpClient sleeping =
        RetryingHttpClient.builder(http)
            .policy(new RetryPolicy(2, oneMilli, oneMilli, Jitter.FULL))
            .build();
    try (var server =
        new ScriptedServer(Reply.of(RetryingHttpClient.TOO_MANY_REQUESTS), Reply.of(OK))) {
      HttpResponse<Void> response =
          sleeping.send(request(GET, server.uri()), HttpResponse.BodyHandlers.discarding());

      assertThat(response.statusCode()).isEqualTo(OK);
      assertThat(server.methods()).hasSize(2);
    }
  }

  @Test
  void neverRetriesOtherStatuses() throws Exception {
    try (var server = new ScriptedServer(Reply.of(SERVER_ERROR), Reply.of(OK))) {
      assertThat(send(GET, server.uri()).statusCode()).isEqualTo(SERVER_ERROR);
      assertThat(server.methods()).hasSize(1);
      assertThat(waits).isEmpty();
    }
  }

  @Test
  void throwsTheLastConnectionFailureWithTheEarlierOnesSuppressed() throws IOException {
    URI closed = closedPortUri();

    assertThatThrownBy(() -> send(GET, closed))
        .isInstanceOf(ConnectException.class)
        .satisfies(e -> assertThat(e.getSuppressed()).hasSize(POLICY.maxAttempts() - 1));
    assertThat(waits).hasSize(POLICY.maxAttempts() - 1);
  }

  @Test
  void doesNotRetryAConnectionFailureForPost() throws IOException {
    URI closed = closedPortUri();

    assertThatThrownBy(() -> send(POST, closed)).isInstanceOf(ConnectException.class);
    assertThat(waits).isEmpty();
  }

  /** The server comes up while the client waits, so the retry after the failure succeeds. */
  @Test
  void returnsTheResponseWhenAConnectionFailureIsFollowedBySuccess() throws Exception {
    URI closed = closedPortUri();
    List<ScriptedServer> started = new ArrayList<>();
    RetryingHttpClient recovering =
        clientWith(wait -> {
          waits.add(wait);
          started.add(startServer(closed.getPort()));
        });
    try {
      HttpResponse<Void> response =
          recovering.send(request(GET, closed), HttpResponse.BodyHandlers.discarding());

      assertThat(response.statusCode()).isEqualTo(OK);
      assertThat(waits).hasSize(1);
      assertThat(started).singleElement().satisfies(s -> assertThat(s.methods()).hasSize(1));
    } finally {
      started.forEach(ScriptedServer::close);
    }
  }

  @Test
  void logsTheUriWithoutQueryOrUserInfo() {
    URI uri = URI.create("https://alice@api.example.com:8443/v1/pay%20ments?api_key=k#frag");

    assertThat(RetryingHttpClient.forLog(uri))
        .isEqualTo("https://api.example.com:8443/v1/pay%20ments");
    assertThat(RetryingHttpClient.forLog(URI.create("http://localhost")))
        .isEqualTo("http://localhost");
  }

  private RetryingHttpClient clientWith(Sleeper sleeper) {
    return RetryingHttpClient.builder(http)
        .policy(POLICY)
        .sleeper(sleeper)
        .random(new SplittableRandom(SEED))
        .clock(Clock.fixed(NOW, ZoneOffset.UTC))
        .build();
  }

  private HttpResponse<Void> send(String method, URI uri) throws IOException, InterruptedException {
    return client.send(request(method, uri), HttpResponse.BodyHandlers.discarding());
  }

  private static HttpRequest request(String method, URI uri) {
    return HttpRequest.newBuilder(uri).method(method, HttpRequest.BodyPublishers.noBody()).build();
  }

  private static ScriptedServer startServer(int port) {
    try {
      return new ScriptedServer(port, Reply.of(OK));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void assertBetween(Duration wait, long minMillis, long maxMillis) {
    assertThat(wait.toMillis()).isBetween(minMillis, maxMillis);
  }

  private static URI closedPortUri() throws IOException {
    int port;
    try (var socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    return URI.create("http://127.0.0.1:" + port + "/");
  }

  /** Records whether the client closed the body. */
  private static final class TrackedStream extends FilterInputStream {

    private volatile boolean closed;

    TrackedStream(InputStream in) {
      super(in);
    }

    @Override
    public void close() throws IOException {
      closed = true;
      super.close();
    }
  }

  /** Records whether a subscriber cancelled the body. */
  private static final class TrackedPublisher implements Flow.Publisher<List<ByteBuffer>> {

    private final Flow.Publisher<List<ByteBuffer>> delegate;
    private final CountDownLatch cancelled = new CountDownLatch(1);

    TrackedPublisher(Flow.Publisher<List<ByteBuffer>> delegate) {
      this.delegate = delegate;
    }

    boolean awaitCancel() throws InterruptedException {
      return cancelled.await(5, TimeUnit.SECONDS);
    }

    @Override
    public void subscribe(Flow.Subscriber<? super List<ByteBuffer>> subscriber) {
      delegate.subscribe(
          new Flow.Subscriber<>() {
            @Override
            public void onSubscribe(Flow.Subscription subscription) {
              subscriber.onSubscribe(
                  new Flow.Subscription() {
                    @Override
                    public void request(long n) {
                      subscription.request(n);
                    }

                    @Override
                    public void cancel() {
                      cancelled.countDown();
                      subscription.cancel();
                    }
                  });
            }

            @Override
            public void onNext(List<ByteBuffer> item) {
              subscriber.onNext(item);
            }

            @Override
            public void onError(Throwable throwable) {
              subscriber.onError(throwable);
            }

            @Override
            public void onComplete() {
              subscriber.onComplete();
            }
          });
    }
  }

  /** Cancels as soon as it subscribes, the way the client discards a body. */
  private static final class CancelOnSubscribe implements Flow.Subscriber<List<ByteBuffer>> {

    @Override
    public void onSubscribe(Flow.Subscription subscription) {
      subscription.cancel();
    }

    @Override
    public void onNext(List<ByteBuffer> item) {
      // Nothing is requested.
    }

    @Override
    public void onError(Throwable throwable) {
      // Discarded.
    }

    @Override
    public void onComplete() {
      // Nothing to finish.
    }
  }
}
