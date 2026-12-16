package com.hikmetkutuk.ratelimiter.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.hikmetkutuk.ratelimiter.client.ClientDemo.HerdMode;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** The {@code herd} histogram: jitter spreads 100 simultaneous retries over time. */
class ClientDemoTest {

  @Test
  void everyClientLandsInABucket() {
    for (HerdMode mode : HerdMode.values()) {
      assertThat(Arrays.stream(ClientDemo.herdHistogram(mode)).sum())
          .as(mode.name())
          .isEqualTo(ClientDemo.HERD_SIZE);
    }
  }

  @Test
  void withoutJitterTheWholeHerdReturnsTogether() {
    int baseBucket = (int) (RetryPolicy.DEFAULT_BASE_DELAY.toMillis() / ClientDemo.BUCKET_MILLIS);

    assertThat(ClientDemo.herdHistogram(HerdMode.NO_JITTER)[baseBucket])
        .isEqualTo(ClientDemo.HERD_SIZE);
  }

  @Test
  void jitterFlattensThePeak() {
    int noJitterPeak = peak(HerdMode.NO_JITTER);

    assertThat(peak(HerdMode.FULL)).isLessThan(noJitterPeak);
    assertThat(peak(HerdMode.ADDITIVE)).isLessThan(noJitterPeak);
  }

  private static int peak(HerdMode mode) {
    return Arrays.stream(ClientDemo.herdHistogram(mode)).max().orElseThrow();
  }
}
