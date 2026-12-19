package org.chs.camlauncher.backend.download.source;

import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.download.DownloadUriLogFormatter;
import org.chs.camlauncher.backend.download.RetryPolicy;
import org.chs.camlauncher.backend.version.VersionInfo;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 按下载源候选顺序执行 HTTP 请求。
 *
 * <p>{@link #getText} / {@link #getBytes} 只在传输或 HTTP 状态失败时切换候选源；
 * 需要把无效 JSON/XML 或空结果也视为失败时，调用方必须使用
 * {@link #getParsedText} / {@link #getParsedBytes}。</p>
 */
public final class SourceAwareHttpClient {
    private final HttpClient httpClient;
    private final DownloadSourceProvider sourceProvider;
    private final RetryPolicy retryPolicy;

    public SourceAwareHttpClient(HttpClient httpClient) {
        this(httpClient, DownloadSourceProvider.defaults(), RetryPolicy.SINGLE_ATTEMPT);
    }

    public SourceAwareHttpClient(HttpClient httpClient, DownloadSourceProvider sourceProvider) {
        this(httpClient, sourceProvider, RetryPolicy.SINGLE_ATTEMPT);
    }

    public SourceAwareHttpClient(HttpClient httpClient, DownloadSourceProvider sourceProvider,
                                 RetryPolicy retryPolicy) {
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.sourceProvider = Objects.requireNonNull(sourceProvider, "sourceProvider");
        this.retryPolicy = Objects.requireNonNull(retryPolicy, "retryPolicy");
    }

    public void setSources(List<DownloadSource> sources) {
        sourceProvider.replaceSources(sources);
    }

    public String getText(URI uri, Duration timeout, String accept) throws IOException, InterruptedException {
        return getText(uri, timeout, accept, sourceProvider.snapshot());
    }

    public String getText(URI uri, Duration timeout, String accept, DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        return get(uri, timeout, accept, HttpResponse.BodyHandlers.ofString(), sources);
    }

    public byte[] getBytes(URI uri, Duration timeout, String accept)
            throws IOException, InterruptedException {
        return getBytes(uri, timeout, accept, sourceProvider.snapshot());
    }

    public byte[] getBytes(URI uri, Duration timeout, String accept, DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        return get(uri, timeout, accept, HttpResponse.BodyHandlers.ofByteArray(), sources);
    }

    /**
     * 解析文本响应；解析结果为空时继续尝试下一个候选源。
     */
    public <T> Optional<T> getParsedText(URI uri, Duration timeout, String accept,
                                         ResponseParser<String, T> parser)
            throws IOException, InterruptedException {
        return getParsedText(uri, timeout, accept, sourceProvider.snapshot(), parser);
    }

    public <T> Optional<T> getParsedText(URI uri, Duration timeout, String accept,
                                         DownloadSourceSnapshot sources,
                                         ResponseParser<String, T> parser)
            throws IOException, InterruptedException {
        return getParsed(uri, timeout, accept, HttpResponse.BodyHandlers.ofString(), sources, parser);
    }

    /**
     * 解析二进制响应；解析结果为空时继续尝试下一个候选源。
     */
    public <T> Optional<T> getParsedBytes(URI uri, Duration timeout, String accept,
                                          ResponseParser<byte[], T> parser)
            throws IOException, InterruptedException {
        return getParsedBytes(uri, timeout, accept, sourceProvider.snapshot(), parser);
    }

    public <T> Optional<T> getParsedBytes(URI uri, Duration timeout, String accept,
                                          DownloadSourceSnapshot sources,
                                          ResponseParser<byte[], T> parser)
            throws IOException, InterruptedException {
        return getParsed(uri, timeout, accept, HttpResponse.BodyHandlers.ofByteArray(), sources, parser);
    }

    private <T> T get(URI original, Duration timeout, String accept,
                      HttpResponse.BodyHandler<T> bodyHandler,
                      DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        List<URI> candidates = List.copyOf(
                Objects.requireNonNull(sources, "sources").candidates(original));
        IOException lastFailure = null;
        URI lastUri = null;
        for (int round = 1; round <= retryPolicy.maxAttempts(); round++) {
            for (URI candidate : candidates) {
                lastUri = candidate;
                try {
                    return send(candidate, timeout, accept, bodyHandler);
                } catch (IOException e) {
                    lastFailure = e;
                }
            }
            if (round < retryPolicy.maxAttempts()) {
                retryPolicy.sleepAfterRound(round, null);
            }
        }
        throw new BackendException(BackendError.of(
                "network.requestFailed",
                DownloadUriLogFormatter.format(original),
                lastUri == null ? "" : DownloadUriLogFormatter.format(lastUri)
        ), lastFailure);
    }

    private <T, R> Optional<R> getParsed(URI original, Duration timeout, String accept,
                                         HttpResponse.BodyHandler<T> bodyHandler,
                                         DownloadSourceSnapshot sources,
                                         ResponseParser<T, R> parser)
            throws IOException, InterruptedException {
        List<URI> candidates = List.copyOf(
                Objects.requireNonNull(sources, "sources").candidates(original));
        Objects.requireNonNull(parser, "parser");
        IOException lastFailure = null;
        URI lastUri = null;
        boolean lastWasEmpty = false;
        for (int round = 1; round <= retryPolicy.maxAttempts(); round++) {
            for (URI candidate : candidates) {
                lastUri = candidate;
                try {
                    Optional<R> parsed = parser.parse(send(candidate, timeout, accept, bodyHandler));
                    if (parsed.isPresent()) {
                        return parsed;
                    }
                    lastFailure = null;
                    lastWasEmpty = true;
                } catch (IOException e) {
                    lastFailure = e;
                    lastWasEmpty = false;
                } catch (RuntimeException e) {
                    lastFailure = new BackendException(
                            BackendError.of("network.responseInvalid",
                                    DownloadUriLogFormatter.format(candidate)), e);
                    lastWasEmpty = false;
                }
            }
            if (round < retryPolicy.maxAttempts()) {
                retryPolicy.sleepAfterRound(round, null);
            }
        }
        if (lastWasEmpty) {
            return Optional.empty();
        }
        throw new BackendException(BackendError.of(
                "network.requestFailed",
                DownloadUriLogFormatter.format(original),
                lastUri == null ? "" : DownloadUriLogFormatter.format(lastUri)
        ), lastFailure);
    }

    private <T> T send(URI uri, Duration timeout, String accept,
                       HttpResponse.BodyHandler<T> bodyHandler)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("User-Agent", VersionInfo.userAgent())
                .GET();
        if (accept != null && !accept.isBlank()) {
            builder.header("Accept", accept);
        }
        CompletableFuture<HttpResponse<T>> future = httpClient.sendAsync(
                builder.build(), bodyHandler);
        HttpResponse<T> response;
        try {
            response = future.get(Math.max(1, timeout.toMillis()), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new BackendException(
                    BackendError.of("network.timeout", timeout.toMillis(),
                            DownloadUriLogFormatter.format(uri)), e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof IOException ioException) {
                throw ioException;
            }
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new BackendException(BackendError.of("network.requestFailed",
                    DownloadUriLogFormatter.format(uri),
                    DownloadUriLogFormatter.format(uri)), cause);
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw e;
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new BackendException(
                    BackendError.of("network.httpError", response.statusCode(),
                            DownloadUriLogFormatter.format(uri)));
        }
        return response.body();
    }

    @FunctionalInterface
    public interface ResponseParser<T, R> {
        Optional<R> parse(T body) throws IOException;
    }
}
