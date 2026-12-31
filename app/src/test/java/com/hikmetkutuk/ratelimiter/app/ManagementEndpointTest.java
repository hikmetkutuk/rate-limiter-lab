package com.hikmetkutuk.ratelimiter.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.autoconfigure.web.server.ManagementServerProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;

/** Actuator lives on its own port and exposes the rate limit counters to Prometheus. */
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = "management.server.port=0")
class ManagementEndpointTest {

  private static final String PROMETHEUS = "/actuator/prometheus";

  private final HttpClient http = HttpClient.newHttpClient();

  @LocalServerPort private int serverPort;
  @LocalManagementPort private int managementPort;

  @Test
  void prometheusShowsDecisionCountersOnTheManagementPort() throws Exception {
    HttpResponse<String> demo = get(serverPort, "/demo/token-bucket");
    assertThat(demo.statusCode()).isEqualTo(200);

    HttpResponse<String> scrape = get(managementPort, PROMETHEUS);

    assertThat(scrape.statusCode()).isEqualTo(200);
    assertThat(scrape.body())
        .contains(
            "ratelimit_requests_total{algorithm=\"token-bucket\",layer=\"playground\","
                + "outcome=\"allowed\"} 1.0")
        .contains("ratelimit_evicted_keys_total");
  }

  @Test
  void actuatorIsNotServedOnTheApplicationPort() throws Exception {
    assertThat(get(serverPort, PROMETHEUS).statusCode()).isEqualTo(404);
  }

  /** The port has no authentication, so it must not be reachable from the network by default. */
  @Test
  void managementPortListensOnLoopbackOnly(@Autowired ManagementServerProperties management) {
    assertThat(management.getAddress()).isNotNull();
    assertThat(management.getAddress().isLoopbackAddress()).isTrue();
  }

  private HttpResponse<String> get(int port, String path) throws IOException, InterruptedException {
    return http.send(
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
        HttpResponse.BodyHandlers.ofString());
  }
}
