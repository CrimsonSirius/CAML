package org.chs.camlauncher.backend.update;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.json.JsonService;
import org.chs.camlauncher.version.VersionInfo;

import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 查询 GitHub 最新 release，并缓存成功结果 24 小时。
 */
public final class UpdateService {
    public static final URI DEFAULT_LATEST_RELEASE_URI =
            URI.create("https://api.github.com/repos/CrimsonSirius/CAML/releases/latest");
    private static final Logger LOGGER = LogManager.getLogger(UpdateService.class);
    private static final Duration CACHE_TTL = Duration.ofHours(24);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
    private static final Pattern VERSION_PATTERN = Pattern.compile("[0-9]+(\\.[0-9]+)*");

    private final URI latestReleaseUri;
    private final Path cacheFile;
    private final JsonService jsonService;
    private final HttpClient httpClient;
    private final Clock clock;
    private final String currentVersion;

    public UpdateService(Path cacheFile, JsonService jsonService) {
        this(DEFAULT_LATEST_RELEASE_URI, cacheFile, jsonService,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(),
                Clock.systemUTC(), VersionInfo.version());
    }

    UpdateService(URI latestReleaseUri, Path cacheFile, JsonService jsonService,
                  HttpClient httpClient, Clock clock, String currentVersion) {
        this.latestReleaseUri = Objects.requireNonNull(latestReleaseUri, "latestReleaseUri");
        this.cacheFile = Objects.requireNonNull(cacheFile, "cacheFile");
        this.jsonService = Objects.requireNonNull(jsonService, "jsonService");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.currentVersion = Objects.requireNonNull(currentVersion, "currentVersion");
    }

    public UpdateCheckResult checkForUpdate() throws IOException, InterruptedException {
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
            throw new BackendException(BackendError.of("update.error.noRelease"));
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new BackendException(BackendError.of(
                    "network.httpError", response.statusCode(), latestReleaseUri));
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
            String normalized = normalizeVersion(tag);
            if (normalized == null) {
                throw new BackendException(BackendError.of(
                        "network.responseInvalid", latestReleaseUri));
            }
            return normalized;
        } catch (BackendException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new BackendException(BackendError.of(
                    "network.responseInvalid", latestReleaseUri), e);
        }
    }

    private Optional<String> readCachedVersion() {
        if (!Files.isRegularFile(cacheFile)) {
            return Optional.empty();
        }
        try {
            CacheEntry entry = jsonService.read(cacheFile, CacheEntry.class);
            if (entry == null || normalizeVersion(entry.latestVersion()) == null) {
                return Optional.empty();
            }
            Instant checkedAt = Instant.ofEpochSecond(entry.checkedAtEpochSecond());
            if (checkedAt.plus(CACHE_TTL).isAfter(clock.instant())) {
                return Optional.of(normalizeVersion(entry.latestVersion()));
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
            Path temporary = cacheFile.resolveSibling(cacheFile.getFileName() + ".tmp");
            jsonService.write(temporary, new CacheEntry(clock.instant().getEpochSecond(), latestVersion));
            try {
                Files.move(temporary, cacheFile, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, cacheFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("无法写入更新检查缓存: {}", cacheFile, e);
        }
    }

    static UpdateCheckResult.Status compare(String currentVersion, String latestVersion) {
        String latest = normalizeVersion(latestVersion);
        if (latest == null) {
            throw new IllegalArgumentException("latestVersion must be numeric");
        }
        String current = normalizeVersion(currentVersion);
        if (current == null) {
            return UpdateCheckResult.Status.UPDATE_AVAILABLE;
        }
        return compareNumeric(current, latest) < 0
                ? UpdateCheckResult.Status.UPDATE_AVAILABLE
                : UpdateCheckResult.Status.UP_TO_DATE;
    }

    private static String normalizeVersion(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.startsWith("v") || value.startsWith("V")) {
            value = value.substring(1).trim();
        }
        return VERSION_PATTERN.matcher(value).matches() ? value : null;
    }

    private static int compareNumeric(String left, String right) {
        String[] leftParts = left.split("\\.");
        String[] rightParts = right.split("\\.");
        int length = Math.max(leftParts.length, rightParts.length);
        for (int i = 0; i < length; i++) {
            BigInteger a = i < leftParts.length ? new BigInteger(leftParts[i]) : BigInteger.ZERO;
            BigInteger b = i < rightParts.length ? new BigInteger(rightParts[i]) : BigInteger.ZERO;
            int comparison = a.compareTo(b);
            if (comparison != 0) {
                return comparison;
            }
        }
        return 0;
    }

    private record CacheEntry(long checkedAtEpochSecond, String latestVersion) {
    }

}
