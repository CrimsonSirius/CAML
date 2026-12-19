package org.chs.camlauncher.backend.download.engine;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadUriLogFormatter;
import org.chs.camlauncher.backend.download.DownloadValidator;
import org.chs.camlauncher.backend.download.RetryPolicy;
import org.chs.camlauncher.backend.download.model.DownloadItem;
import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;

/**
 * 按候选地址执行下载重试，并把单次下载委托给 {@link DownloadAttempt}。
 */
public final class FileDownloader {
    private static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(30);

    private final RetryPolicy retryPolicy;
    private final DownloadAttempt attempt;

    public FileDownloader() {
        this(DownloadIo.defaultClient(), RetryPolicy.DOWNLOAD, DEFAULT_READ_TIMEOUT);
    }

    public FileDownloader(HttpClient httpClient, int maxAttempts) {
        this(httpClient, new RetryPolicy(
                maxAttempts,
                RetryPolicy.DOWNLOAD.initialDelay(),
                RetryPolicy.DOWNLOAD.maxDelay()
        ), DEFAULT_READ_TIMEOUT);
    }

    public FileDownloader(HttpClient httpClient, int maxAttempts, Duration readTimeout) {
        this(httpClient, new RetryPolicy(
                maxAttempts,
                RetryPolicy.DOWNLOAD.initialDelay(),
                RetryPolicy.DOWNLOAD.maxDelay()
        ), readTimeout);
    }

    public FileDownloader(HttpClient httpClient, RetryPolicy retryPolicy, Duration readTimeout) {
        Objects.requireNonNull(httpClient, "httpClient");
        this.retryPolicy = Objects.requireNonNull(retryPolicy, "retryPolicy");
        Objects.requireNonNull(readTimeout, "readTimeout");
        if (readTimeout.isZero() || readTimeout.isNegative()) {
            throw new IllegalArgumentException("readTimeout must be positive");
        }
        this.attempt = new DownloadAttempt(httpClient, readTimeout);
    }

    public void download(DownloadItem item, DownloadListener listener)
            throws IOException, InterruptedException {
        download(item, listener, null);
    }

    public void download(DownloadItem item, DownloadListener listener,
                         DownloadValidator validator)
            throws IOException, InterruptedException {
        download(item, listener, validator, new DownloadCancellationToken());
    }

    public void download(DownloadItem item, DownloadListener listener,
                         DownloadValidator validator, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        download(item, listener, validator, token, retryPolicy.maxAttempts());
    }

    /**
     * 按当前候选顺序让每个地址各尝试一次；供调用方实现自己的长期重试策略。
     */
    public void downloadOneRound(DownloadItem item, DownloadListener listener,
                                 DownloadValidator validator, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        download(item, listener, validator, token, item.candidates().size());
    }

    private void download(DownloadItem item, DownloadListener listener,
                          DownloadValidator validator, DownloadCancellationToken token,
                          int attemptLimit)
            throws IOException, InterruptedException {
        Objects.requireNonNull(token, "token");
        if (attemptLimit < 1) {
            throw new IllegalArgumentException("attemptLimit must be positive");
        }
        token.throwIfCancelled();
        DownloadListener progress = listener == null ? DownloadListener.NONE : listener;
        if (item.existsAndValid()
                && DownloadIo.validatesExistingFile(item.destination(), validator)) {
            long actualSize = item.size() > 0 ? item.size() : Files.size(item.destination());
            progress.onProgress(new DownloadListener.DownloadProgress(
                    item.label(), actualSize, actualSize));
            return;
        }

        Path parent = item.destination().toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        IOException lastFailure = null;
        URI lastUri = null;
        int attempted = 0;
        int round = 0;
        while (attempted < attemptLimit) {
            token.throwIfCancelled();
            for (URI uri : item.candidates()) {
                if (attempted >= attemptLimit) {
                    break;
                }
                token.throwIfCancelled();
                attempted++;
                lastUri = uri;
                try {
                    attempt.download(uri, item, progress, validator, token);
                    return;
                } catch (IOException e) {
                    lastFailure = e;
                }
            }
            round++;
            if (attempted < attemptLimit) {
                retryPolicy.sleepAfterRound(round, token);
            }
        }

        throw new BackendException(BackendError.of(
                "download.error.failed",
                item.label(),
                attempted,
                lastUri == null ? "" : DownloadUriLogFormatter.format(lastUri)
        ), lastFailure);
    }
}
