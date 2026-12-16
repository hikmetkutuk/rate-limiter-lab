package com.hikmetkutuk.ratelimiter.client;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/**
 * JDK {@link HttpServer} that answers with scripted responses in order; the last one repeats. It
 * records the method of every request it receives.
 */
final class ScriptedServer implements AutoCloseable {

  /** A scripted response; {@code headers} may be empty. */
  record Reply(int status, Map<String, String> headers) {

    static Reply of(int status) {
      return new Reply(status, Map.of());
    }

    static Reply tooManyRequests(String retryAfter) {
      return new Reply(RetryingHttpClient.TOO_MANY_REQUESTS, Map.of(RetryAfter.HEADER, retryAfter));
    }
  }

  private final HttpServer server;
  private final Deque<Reply> replies = new ArrayDeque<>();
  private final List<String> receivedMethods = new ArrayList<>();

  ScriptedServer(Reply... script) throws IOException {
    this(0, script);
  }

  /** Listens on {@code port}; 0 picks a free one. */
  ScriptedServer(int port, Reply... script) throws IOException {
    replies.addAll(List.of(script));
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
    server.createContext("/", this::handle);
    server.start();
  }

  URI uri() {
    return URI.create(
        "http://%s:%d/api/payments"
            .formatted(server.getAddress().getHostString(), server.getAddress().getPort()));
  }

  synchronized List<String> methods() {
    return List.copyOf(receivedMethods);
  }

  private void handle(HttpExchange exchange) throws IOException {
    Reply reply;
    synchronized (this) {
      receivedMethods.add(exchange.getRequestMethod());
      reply = replies.size() > 1 ? replies.removeFirst() : replies.getFirst();
    }
    exchange.getRequestBody().readAllBytes();
    reply.headers().forEach(exchange.getResponseHeaders()::add);
    exchange.sendResponseHeaders(reply.status(), -1);
    exchange.close();
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
