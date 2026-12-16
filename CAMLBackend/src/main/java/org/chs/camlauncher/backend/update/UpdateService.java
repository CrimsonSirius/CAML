package org.chs.camlauncher.backend.update;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.version.Version;
import org.chs.camlauncher.backend.version.VersionInfo;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * 查询 GitHub 最新 release，并缓存成功结果 24 小时。
 *
 * <p>版本解析与数值比较由 {@link Version} 负责，本类只保留“检查策略”：
 * 何时跳过、何时缓存、失败如何降级。</p>
 */
public final class UpdateService {
    public static final URI DEFAULT_LATEST_RELEASE_URI =
            URI.create("https://api.github.com/repos/CrimsonSirius/CAML/releases/latest");
    private static final Logger LOGGER = LogManager.getLogger(UpdateService.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Duration CACHE_TTL = Duration.ofHours(24);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    private final URI latestReleaseUri;
    private final Path cacheFile;
    private final HttpClient httpClient;
    private final Clock clock;
    private final String currentVersion;
    private final boolean diagnosticOverride;

    public UpdateService(Path cacheFile) {
        this(DEFAULT_LATEST_RELEASE_URI, cacheFile, defaultHttpClient(),
                Clock.systemUTC(), VersionInfo.version(),
                VersionInfo.source() == VersionInfo.Source.SYSTEM_PROPERTY);
    }

    UpdateService(URI latestReleaseUri, Path cacheFile,
                  HttpClient httpClient, Clock clock, String currentVersion) {
        this(latestReleaseUri, cacheFile, httpClient, clock, currentVersion, false);
    }

    UpdateService(URI latestReleaseUri, Path cacheFile,
                  HttpClient httpClient, Clock clock, String currentVersion,
                  boolean diagnosticOverride) {
        this.latestReleaseUri = Objects.requireNonNull(latestReleaseUri, "latestReleaseUri");
        this.cacheFile = Objects.requireNonNull(cacheFile, "cacheFile");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.currentVersion = Objects.requireNonNull(currentVersion, "currentVersion");
        this.diagnosticOverride = diagnosticOverride;
    }

    /**
     * 检查是否有新版本。
     *
     * <p>版本来自 {@code -Dcaml.version} 时直接返回 {@link UpdateCheckResult.Status#SKIPPED}：
     * 诊断用的假版本号与远端发布号不可比，若照常比较会把真实更新吞掉（{@code 9.9.9}）
     * 或反复提示（{@code 0.0.1}）。</p>
     */
    public UpdateCheckResult checkForUpdate() throws IOException, InterruptedException {
        if (diagnosticOverride) {
            LOGGER.debug("-Dcaml.version 覆盖生效，跳过更新检查");
            return new UpdateCheckResult(
                    UpdateCheckResult.Status.SKIPPED, currentVersion, currentVersion);
        }
        Optional<String> cachedVersion = readCachedVersion();
        String latestVersion = cachedVersion.isPresent()
                ? cachedVersion.get()
                : fetchLatestVersion();
        return new UpdateCheckResult(compare(currentVersion, latestVersion),
                currentVersion, latestVersion);
    }

    private String fetchLatestVersion() throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(latestReleaseUri)
                .timeout(REQUEST_TIMEOUT)
                .header("User-Agent", VersionInfo.userAgent())
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .GET()
                .build();
        HttpResponse<String> response = httpClient.send(
                request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 404) {
            throw new VersionUpdateException("update.error.noRelease");
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new VersionUpdateException(
                    "network.httpError", response.statusCode(), latestReleaseUri);
        }
        String latestVersion = parseLatestVersion(response.body());
        writeCache(latestVersion);
        return latestVersion;
    }

    private String parseLatestVersion(String body) throws IOException {
        try {
            JsonObject release = JsonParser.parseString(body).getAsJsonObject();
            String tag = release.has("tag_name") && !release.get("tag_name").isJsonNull()
                    ? release.get("tag_name").getAsString().trim()
                    : "";
            String normalized = Version.parse(tag).map(Version::toString).orElse(null);
            if (normalized == null) {
                throw new VersionUpdateException(
                        "network.responseInvalid", latestReleaseUri);
            }
            return normalized;
        } catch (VersionUpdateException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new VersionUpdateException(
                    "network.responseInvalid", e, latestReleaseUri);
        }
    }

    private Optional<String> readCachedVersion() {
        if (!Files.isRegularFile(cacheFile)) {
            return Optional.empty();
        }
        try {
            CacheEntry entry = GSON.fromJson(
                    Files.readString(cacheFile, StandardCharsets.UTF_8), CacheEntry.class);
            if (entry == null) {
                return Optional.empty();
            }
            Optional<Version> cached = Version.parse(entry.latestVersion());
            if (cached.isEmpty()) {
                return Optional.empty();
            }
            Instant checkedAt = Instant.ofEpochSecond(entry.checkedAtEpochSecond());
            if (checkedAt.plus(CACHE_TTL).isAfter(clock.instant())) {
                return cached.map(Version::toString);
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("无法读取更新检查缓存: {}", cacheFile, e);
        }
        return Optional.empty();
    }

    private void writeCache(String latestVersion) {
        try {
            Path parent = cacheFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path temporary = Files.createTempFile(
                    cacheFile.toAbsolutePath().getParent(), "caml-update-", ".tmp");
            try {
                Files.writeString(temporary,
                        GSON.toJson(new CacheEntry(clock.instant().getEpochSecond(), latestVersion))
                                + System.lineSeparator(),
                        StandardCharsets.UTF_8);
                try {
                    Files.move(temporary, cacheFile, StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temporary, cacheFile, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("无法写入更新检查缓存: {}", cacheFile, e);
        }
    }

    /**
     * 比较当前版本与远端最新版本。
     *
     * <p>最新版本必须可解析，否则说明上游数据异常；当前版本不可比较（{@code dev}、
     * 构建期未注入）时按“有新版”处理，因为这种包一定早于任何正式发布。</p>
     */
    static UpdateCheckResult.Status compare(String currentVersion, String latestVersion) {
        Version latest = Version.parse(latestVersion)
                .orElseThrow(() -> new IllegalArgumentException("latestVersion must be numeric"));
        return Version.parse(currentVersion)
                .map(current -> current.compareTo(latest) < 0
                        ? UpdateCheckResult.Status.UPDATE_AVAILABLE
                        : UpdateCheckResult.Status.UP_TO_DATE)
                .orElse(UpdateCheckResult.Status.UPDATE_AVAILABLE);
    }

    private static HttpClient defaultHttpClient() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    private record CacheEntry(long checkedAtEpochSecond, String latestVersion) {
    }

}
