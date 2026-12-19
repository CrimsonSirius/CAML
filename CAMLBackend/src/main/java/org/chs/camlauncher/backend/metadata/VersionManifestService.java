package org.chs.camlauncher.backend.metadata;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.download.DownloadUriLogFormatter;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.io.AtomicFiles;
import org.chs.camlauncher.backend.metadata.model.VersionInfo;
import org.chs.camlauncher.backend.metadata.model.VersionManifest;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class VersionManifestService {
    public static final URI DEFAULT_MANIFEST_URI = URI.create(
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
    );

    private static final Logger LOGGER = LogManager.getLogger(VersionManifestService.class);
    private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(10);
    private static final int DEFAULT_SOURCE_ATTEMPTS = 1;
    private static final int MAX_REDIRECTS = 10;
    private static final ConcurrentHashMap<Path, CacheWriteState> CACHE_WRITE_STATES =
            new ConcurrentHashMap<>();

    private final HttpClient httpClient;
    private final MetadataService metadata;
    private final Duration requestTimeout;
    private final int sourceAttempts;
    private final DownloadSourceProvider sourceProvider;

    public VersionManifestService() {
        this(defaultClient(), new MetadataService(), DEFAULT_REQUEST_TIMEOUT,
                DEFAULT_SOURCE_ATTEMPTS, DownloadSourceProvider.defaults());
    }

    public VersionManifestService(HttpClient httpClient, MetadataService metadata) {
        this(httpClient, metadata, DEFAULT_REQUEST_TIMEOUT, DEFAULT_SOURCE_ATTEMPTS,
                DownloadSourceProvider.defaults());
    }

    public VersionManifestService(DownloadSourceProvider sourceProvider) {
        this(defaultClient(), new MetadataService(), DEFAULT_REQUEST_TIMEOUT,
                DEFAULT_SOURCE_ATTEMPTS, sourceProvider);
    }

    VersionManifestService(HttpClient httpClient, MetadataService metadata,
                           Duration requestTimeout, int sourceAttempts) {
        this(httpClient, metadata, requestTimeout, sourceAttempts,
                DownloadSourceProvider.defaults());
    }

    VersionManifestService(HttpClient httpClient, MetadataService metadata,
                           Duration requestTimeout, int sourceAttempts,
                           DownloadSourceProvider sourceProvider) {
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        this.requestTimeout = Objects.requireNonNull(requestTimeout, "requestTimeout");
        this.sourceProvider = Objects.requireNonNull(sourceProvider, "sourceProvider");
        if (requestTimeout.isZero() || requestTimeout.isNegative()) {
            throw new IllegalArgumentException("requestTimeout must be positive");
        }
        if (sourceAttempts < 1) {
            throw new IllegalArgumentException("sourceAttempts must be positive");
        }
        this.sourceAttempts = sourceAttempts;
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303
                || status == 307 || status == 308;
    }

    private static URI resolveRedirect(URI current, String location) {
        try {
            return current.resolve(location);
        } catch (IllegalArgumentException e) {
            Throwable diagnostic = e.getCause() == null ? e : e.getCause();
            throw new IllegalArgumentException(
                    "Invalid redirect location "
                            + DownloadUriLogFormatter.format(location)
                            + " from "
                            + DownloadUriLogFormatter.format(current)
                            + " (" + diagnostic.getClass().getSimpleName() + ")");
        }
    }

    /**
     * 直接对响应字节校验 SHA-1；绝不先解码再重编码。
     */
    private static void verifyVersionJsonSha1(VersionManifest.Version version, byte[] body)
            throws IOException {
        if (version.sha1() == null || version.sha1().isBlank()) {
            throw new BackendException(BackendError.of(
                    "metadata.versionJsonSha1Missing", version.id()));
        }
        String actual = HashVerifier.sha1(body);
        if (!actual.equalsIgnoreCase(version.sha1())) {
            throw new BackendException(BackendError.of(
                    "metadata.versionJsonHashMismatch", version.id()));
        }
    }

    private static void writeCache(Path cacheFile, String text) throws IOException {
        AtomicFiles.writeString(cacheFile, text, StandardCharsets.UTF_8);
    }

    private static HttpClient defaultClient() {
        return HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    public VersionManifest fetchManifest() throws IOException, InterruptedException {
        return fetchManifest(DEFAULT_MANIFEST_URI);
    }

    public void setSources(List<DownloadSource> sources) {
        sourceProvider.replaceSources(sources);
    }

    public DownloadSourceProvider sourceProvider() {
        return sourceProvider;
    }

    public VersionManifest fetchManifest(URI uri) throws IOException, InterruptedException {
        return fetchManifest(uri, sourceProvider.snapshot());
    }

    public VersionManifest fetchManifest(URI uri, DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        return fetchParsedFromSources(uri, sources, this::parseManifest);
    }

    public VersionInfo fetchVersionInfo(VersionManifest.Version version)
            throws IOException, InterruptedException {
        return fetchVersionInfo(version, sourceProvider.snapshot());
    }

    public VersionInfo fetchVersionInfo(VersionManifest.Version version,
                                        DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        return metadata.parseVersionInfo(fetchVersionJson(version, sources));
    }

    public VersionInfo fetchVersionInfo(URI uri) throws IOException, InterruptedException {
        return fetchVersionInfo(uri, sourceProvider.snapshot());
    }

    public VersionInfo fetchVersionInfo(URI uri, DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        return fetchParsedFromSources(uri, sources, this::parseVersionInfo);
    }

    public String fetchVersionJson(VersionManifest.Version version)
            throws IOException, InterruptedException {
        return fetchVersionJson(version, sourceProvider.snapshot());
    }

    public String fetchVersionJson(VersionManifest.Version version,
                                   DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        if (version.url() == null || version.url().isBlank()) {
            throw new IOException("Version has no metadata URL: " + version.id());
        }
        // 用原始字节校验 SHA-1，再解码成文本解析；顺序不能反。
        return fetchParsedFromSourcesBytes(URI.create(version.url()), sources, bytes -> {
            verifyVersionJsonSha1(version, bytes);
            String text = new String(bytes, StandardCharsets.UTF_8);
            parseVersionInfo(text);
            return text;
        });
    }

    public VersionManifest fetchManifestOrCache(URI uri, Path cacheFile)
            throws IOException, InterruptedException {
        return fetchManifestOrCacheAtPath(uri, cacheFile, sourceProvider.snapshot());
    }

    /**
     * 使用指定来源快照获取清单，但保留旧入口的精确缓存文件路径语义，不按来源分目录。
     * 仅供兼容旧安装入口使用。
     */
    public VersionManifest fetchManifestOrCacheAtPath(URI uri, Path cacheFile,
                                                       DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        Objects.requireNonNull(sources, "sources");
        Path legacyCacheFile = cacheFile.toAbsolutePath().normalize();
        return fetchManifestResult(uri, legacyCacheFile, legacyCacheFile, sources, false).manifest();
    }

    public VersionManifest fetchManifestOrCache(URI uri, Path cacheFile,
                                                DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        return fetchManifestResult(uri, cacheFile, sources).manifest();
    }

    public ManifestFetchResult fetchManifestResult(URI uri, Path cacheFile,
                                                   DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        DownloadSourceSnapshot actual = Objects.requireNonNull(sources, "sources");
        Path legacyCacheFile = cacheFile.toAbsolutePath().normalize();
        return fetchManifestResult(uri, legacyCacheFile,
                ManifestCachePaths.forSource(legacyCacheFile, actual), actual, true);
    }

    private ManifestFetchResult fetchManifestResult(URI uri, Path legacyCacheFile,
                                                   Path cacheFile,
                                                   DownloadSourceSnapshot sources,
                                                   boolean sourceAware)
            throws IOException, InterruptedException {
        Path normalizedCache = cacheFile.toAbsolutePath().normalize();
        CacheWriteState state = CACHE_WRITE_STATES.computeIfAbsent(
                normalizedCache, ignored -> new CacheWriteState());
        long requestSequence = state.register();
        List<URI> candidates = List.copyOf(
                Objects.requireNonNull(sources, "sources").candidates(uri));
        IOException lastFailure = null;
        for (URI candidate : candidates) {
            try {
                String text = fetchText(candidate);
                VersionManifest manifest = parseManifest(text);
                state.writeIfCurrent(requestSequence, normalizedCache, text);
                return new ManifestFetchResult(manifest, ManifestFetchResult.Origin.NETWORK);
            } catch (IOException e) {
                lastFailure = e;
                LOGGER.warn("Failed to fetch version manifest from {}, trying next source",
                        DownloadUriLogFormatter.format(candidate), e);
            } catch (RuntimeException e) {
                lastFailure = new IOException(
                        "Invalid version manifest from " + DownloadUriLogFormatter.format(candidate), e);
                LOGGER.warn("Invalid version manifest from {}, trying next source",
                        DownloadUriLogFormatter.format(candidate), e);
            }
        }
        if (Files.isRegularFile(normalizedCache)) {
            LOGGER.warn("Failed to fetch version manifest, using cache: {}",
                    normalizedCache, lastFailure);
            return new ManifestFetchResult(
                    metadata.readVersionManifest(normalizedCache),
                    ManifestFetchResult.Origin.SOURCE_CACHE);
        }
        if (sourceAware && sources.mode() == DownloadSourceMode.OFFICIAL
                && legacyCacheFile != null && Files.isRegularFile(legacyCacheFile)) {
            LOGGER.warn("Failed to fetch version manifest, using legacy official-compatible cache: {}",
                    legacyCacheFile, lastFailure);
            return new ManifestFetchResult(
                    metadata.readVersionManifest(legacyCacheFile),
                    ManifestFetchResult.Origin.LEGACY_CACHE);
        }
        throw lastFailure == null
                ? new IOException("No download source available for version manifest")
                : lastFailure;
    }

    public VersionManifest loadCachedManifest(Path cacheFile) throws IOException {
        return metadata.readVersionManifest(cacheFile);
    }

    private String fetchText(URI uri) throws IOException, InterruptedException {
        IOException lastFailure = null;
        for (int attempt = 1; attempt <= sourceAttempts; attempt++) {
            try {
                long deadline = System.nanoTime() + requestTimeout.toNanos();
                return fetchFollowingRedirects(uri, deadline);
            } catch (IOException e) {
                lastFailure = e;
            }

            if (attempt < sourceAttempts) {
                LOGGER.warn("请求 {} 失败，重试 {}/{}: {}",
                        DownloadUriLogFormatter.format(uri), attempt + 1, sourceAttempts,
                        DownloadUriLogFormatter.format(lastFailure.getMessage()));
            }
        }
        throw lastFailure == null
                ? new BackendException(BackendError.of("network.requestFailed",
                        DownloadUriLogFormatter.format(uri),
                        DownloadUriLogFormatter.format(uri)))
                : lastFailure;
    }

    /**
     * 取回原始字节。
     *
     * <p>版本 JSON 的 SHA-1 必须对<b>服务器发回的字节</b>求值：先按 UTF-8 解码再重新编码，
     * 只要响应里出现非法 UTF-8 序列（会被替换成 U+FFFD），重编码结果就和原始字节不同，
     * 于是产生一个假的 {@code metadata.versionJsonHashMismatch}，并把所有下载源都判死。</p>
     */
    private byte[] fetchBytes(URI uri) throws IOException, InterruptedException {
        IOException lastFailure = null;
        for (int attempt = 1; attempt <= sourceAttempts; attempt++) {
            try {
                long deadline = System.nanoTime() + requestTimeout.toNanos();
                return fetchFollowingRedirects(uri, deadline, HttpResponse.BodyHandlers.ofByteArray());
            } catch (IOException e) {
                lastFailure = e;
            }

            if (attempt < sourceAttempts) {
                LOGGER.warn("请求 {} 失败，重试 {}/{}: {}",
                        DownloadUriLogFormatter.format(uri), attempt + 1, sourceAttempts,
                        DownloadUriLogFormatter.format(lastFailure.getMessage()));
            }
        }
        throw lastFailure == null
                ? new BackendException(BackendError.of("network.requestFailed",
                        DownloadUriLogFormatter.format(uri),
                        DownloadUriLogFormatter.format(uri)))
                : lastFailure;
    }

    private String fetchFollowingRedirects(URI uri, long deadline)
            throws IOException, InterruptedException {
        byte[] body = fetchFollowingRedirects(
                uri, deadline, HttpResponse.BodyHandlers.ofByteArray());
        return new String(body, StandardCharsets.UTF_8);
    }

    private <T> T fetchFollowingRedirects(URI uri, long deadline,
                                          HttpResponse.BodyHandler<T> handler)
            throws IOException, InterruptedException {
        URI current = uri;
        for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
            long remainingNanos = deadline - System.nanoTime();
            if (remainingNanos <= 0) {
                throw new BackendException(BackendError.of(
                        "network.timeout", requestTimeout.toMillis(),
                        DownloadUriLogFormatter.format(uri)));
            }

            HttpRequest request = HttpRequest.newBuilder(current)
                    .header("User-Agent", org.chs.camlauncher.backend.version.VersionInfo.userAgent())
                    .GET()
                    .build();
            CompletableFuture<HttpResponse<T>> future = httpClient.sendAsync(request, handler);

            HttpResponse<T> response;
            try {
                response = future.get(remainingNanos, TimeUnit.NANOSECONDS);
            } catch (TimeoutException e) {
                future.cancel(true);
                throw new BackendException(
                        BackendError.of("network.timeout", requestTimeout.toMillis(),
                                DownloadUriLogFormatter.format(uri)), e);
            } catch (ExecutionException e) {
                Throwable cause = e.getCause() == null ? e : e.getCause();
                throw cause instanceof IOException ioException
                        ? ioException
                        : new BackendException(
                        BackendError.of("network.requestFailed",
                                DownloadUriLogFormatter.format(current),
                                DownloadUriLogFormatter.format(current)), cause);
            } catch (InterruptedException e) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                throw e;
            }

            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                return response.body();
            }
            if (isRedirect(status)) {
                String location = response.headers().firstValue("Location").orElse(null);
                if (location == null || location.isBlank()) {
                    throw new BackendException(
                            BackendError.of("network.redirectLocationMissing",
                                    DownloadUriLogFormatter.format(current)));
                }
                current = resolveRedirect(current, location);
                continue;
            }
            throw new BackendException(
                    BackendError.of("network.httpError", status,
                            DownloadUriLogFormatter.format(current)));
        }
        throw new BackendException(BackendError.of("network.tooManyRedirects",
                DownloadUriLogFormatter.format(uri)));
    }

    private <T> T fetchParsedFromSources(URI uri, DownloadSourceSnapshot sources,
                                         TextParser<T> parser)
            throws IOException, InterruptedException {
        List<URI> candidates = List.copyOf(
                Objects.requireNonNull(sources, "sources").candidates(uri));
        IOException lastFailure = null;
        for (URI candidate : candidates) {
            try {
                return parser.parse(fetchText(candidate));
            } catch (IOException e) {
                lastFailure = e;
                LOGGER.warn("Failed to fetch metadata from {}, trying next source",
                        DownloadUriLogFormatter.format(candidate), e);
            } catch (RuntimeException e) {
                lastFailure = new BackendException(
                        BackendError.of("network.responseInvalid",
                                DownloadUriLogFormatter.format(candidate)), e);
                LOGGER.warn("Invalid metadata from {}, trying next source",
                        DownloadUriLogFormatter.format(candidate), e);
            }
        }
        throw lastFailure == null
                ? new BackendException(BackendError.of("network.noSource",
                        DownloadUriLogFormatter.format(uri)))
                : lastFailure;
    }

    /**
     * 按候选源逐个尝试，把响应原始字节交给解析器。
     *
     * <p>与 {@link #fetchParsedFromSources} 的唯一区别是解析器拿到的是字节而不是文本，
     * 供需要校验内容哈希的调用方使用。</p>
     */
    private <T> T fetchParsedFromSourcesBytes(URI uri, DownloadSourceSnapshot sources,
                                              ByteParser<T> parser)
            throws IOException, InterruptedException {
        List<URI> candidates = List.copyOf(
                Objects.requireNonNull(sources, "sources").candidates(uri));
        IOException lastFailure = null;
        for (URI candidate : candidates) {
            try {
                return parser.parse(fetchBytes(candidate));
            } catch (IOException e) {
                lastFailure = e;
                LOGGER.warn("Failed to fetch metadata from {}, trying next source",
                        DownloadUriLogFormatter.format(candidate), e);
            } catch (RuntimeException e) {
                lastFailure = new BackendException(
                        BackendError.of("network.responseInvalid",
                                DownloadUriLogFormatter.format(candidate)), e);
                LOGGER.warn("Invalid metadata from {}, trying next source",
                        DownloadUriLogFormatter.format(candidate), e);
            }
        }
        throw lastFailure == null
                ? new BackendException(BackendError.of("network.noSource",
                        DownloadUriLogFormatter.format(uri)))
                : lastFailure;
    }

    private VersionManifest parseManifest(String text) throws IOException {
        VersionManifest manifest = metadata.parseVersionManifest(text);
        if (manifest == null || manifest.versions().isEmpty()) {
            throw new BackendException(BackendError.of("metadata.manifestEmpty"));
        }
        return manifest;
    }

    private VersionInfo parseVersionInfo(String text) throws IOException {
        VersionInfo info = metadata.parseVersionInfo(text);
        if (info == null) {
            throw new BackendException(BackendError.of("metadata.versionJsonEmpty"));
        }
        return info;
    }

    private static final class CacheWriteState {
        private final Object lock = new Object();
        private long nextSequence;
        private long latestSuccessfulSequence;

        private long register() {
            synchronized (lock) {
                return ++nextSequence;
            }
        }

        private boolean writeIfCurrent(long sequence, Path target, String text)
                throws IOException {
            synchronized (lock) {
                if (sequence <= latestSuccessfulSequence) {
                    return false;
                }
                writeCache(target, text);
                latestSuccessfulSequence = sequence;
                return true;
            }
        }
    }

    @FunctionalInterface
    private interface TextParser<T> {
        T parse(String text) throws IOException;
    }

    @FunctionalInterface
    private interface ByteParser<T> {
        T parse(byte[] body) throws IOException;
    }
}
