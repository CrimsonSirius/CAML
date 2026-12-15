package org.chs.camlauncher.backend.download;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 下载器统一重试策略：总尝试次数与线性增长、带封顶的退避延迟。
 */
public record RetryPolicy(int maxAttempts, Duration initialDelay, Duration maxDelay) {
    public static final RetryPolicy DOWNLOAD =
            new RetryPolicy(6, Duration.ofMillis(200), Duration.ofSeconds(2));
    public static final RetryPolicy SINGLE_ATTEMPT =
            new RetryPolicy(1, Duration.ZERO, Duration.ZERO);

    public RetryPolicy {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be positive");
        }
        Objects.requireNonNull(initialDelay, "initialDelay");
        Objects.requireNonNull(maxDelay, "maxDelay");
        if (initialDelay.isNegative() || maxDelay.isNegative()) {
            throw new IllegalArgumentException("retry delay must not be negative");
        }
        if (maxDelay.compareTo(initialDelay) < 0) {
            throw new IllegalArgumentException("maxDelay must not be less than initialDelay");
        }
    }

    public Duration delayAfterRound(int round) {
        if (initialDelay.isZero()) {
            return Duration.ZERO;
        }
        long baseMillis = initialDelay.toMillis();
        long maxMillis = maxDelay.toMillis();
        long multiplier = Math.max(1, round);
        long delayMillis = baseMillis > Long.MAX_VALUE / multiplier
                ? Long.MAX_VALUE
                : baseMillis * multiplier;
        return Duration.ofMillis(Math.min(delayMillis, maxMillis));
    }

    public void sleepAfterRound(int round, DownloadCancellationToken token)
            throws InterruptedException {
        sleep(delayAfterRound(round), token);
    }

    public static void sleep(Duration delay, DownloadCancellationToken token)
            throws InterruptedException {
        Objects.requireNonNull(delay, "delay");
        long remaining = delay.toNanos();
        while (remaining > 0) {
            if (token != null) {
                token.throwIfCancelled();
            }
            long slice = Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(200));
            TimeUnit.NANOSECONDS.sleep(slice);
            remaining -= slice;
        }
        if (token != null) {
            token.throwIfCancelled();
        }
    }
}
