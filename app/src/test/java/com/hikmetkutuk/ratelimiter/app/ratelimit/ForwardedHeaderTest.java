package com.hikmetkutuk.ratelimiter.app.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.hikmetkutuk.ratelimiter.app.TestClockConfiguration;
import com.hikmetkutuk.ratelimiter.core.ManualClock;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Runs on a real Tomcat because {@code RemoteIpValve} is a Tomcat valve, which MockMvc skips. The
 * playground limiter is keyed by client IP, so its quota shows which address the app used.
 */
class ForwardedHeaderTest {

  private static final String FIRST_IP = "198.51.100.1";
  private static final String SECOND_IP = "198.51.100.2";
  private static final int PLAYGROUND_LIMIT = 5;

  @Nested
  @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
  @Import(TestClockConfiguration.class)
  class FromTrustedProxy extends Client {

    @Test
    void eachForwardedAddressGetsItsOwnQuota() throws Exception {
      exhaustFirstIpQuota();

      assertThat(statusFor(SECOND_IP)).isEqualTo(200);
    }
  }

  @Nested
  @SpringBootTest(
      webEnvironment = WebEnvironment.RANDOM_PORT,
      properties = "server.tomcat.remoteip.internal-proxies=192\\.0\\.2\\.1")
  @Import(TestClockConfiguration.class)
  class FromUntrustedPeer extends Client {

    @Test
    void forwardedAddressIsIgnored() throws Exception {
      exhaustFirstIpQuota();

      assertThat(statusFor(SECOND_IP)).isEqualTo(429);
    }
  }

  abstract static class Client {

    private final HttpClient http = HttpClient.newHttpClient();
    @LocalServerPort private int port;
    @Autowired private ManualClock clock;

    @BeforeEach
    void startFromFreshQuotas() {
      clock.advance(Duration.ofHours(1));
    }

    void exhaustFirstIpQuota() throws IOException, InterruptedException {
      for (int i = 0; i < PLAYGROUND_LIMIT; i++) {
        assertThat(statusFor(FIRST_IP)).isEqualTo(200);
      }
      assertThat(statusFor(FIRST_IP)).isEqualTo(429);
    }

    int statusFor(String forwardedFor) throws IOException, InterruptedException {
      HttpRequest request =
          HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/demo/token-bucket"))
              .header("X-Forwarded-For", forwardedFor)
              .build();
      return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }
  }
}
