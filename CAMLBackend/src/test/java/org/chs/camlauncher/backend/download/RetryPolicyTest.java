package org.chs.camlauncher.backend.download;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RetryPolicyTest {
    @Test
    void capsLinearBackoffAtMaximumDelay() {
        RetryPolicy policy = new RetryPolicy(4, Duration.ofMillis(200), Duration.ofMillis(500));

        assertEquals(Duration.ofMillis(200), policy.delayAfterRound(1));
        assertEquals(Duration.ofMillis(400), policy.delayAfterRound(2));
        assertEquals(Duration.ofMillis(500), policy.delayAfterRound(3));
        assertThrows(IllegalArgumentException.class,
                () -> new RetryPolicy(0, Duration.ZERO, Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> new RetryPolicy(2, Duration.ofSeconds(1), Duration.ofMillis(500)));
    }

    @Test
    void sleepStopsWhenCancelled() {
        DownloadCancellationToken token = new DownloadCancellationToken();
        token.cancel();

        assertThrows(InterruptedException.class,
                () -> RetryPolicy.sleep(Duration.ofSeconds(1), token));
    }
}
