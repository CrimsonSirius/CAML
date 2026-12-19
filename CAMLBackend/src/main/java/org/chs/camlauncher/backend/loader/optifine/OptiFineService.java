package org.chs.camlauncher.backend.loader.optifine;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.download.DownloadUriLogFormatter;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceFactory;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.download.source.SourceAwareHttpClient;
import org.chs.camlauncher.backend.version.VersionOrder;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 获取 OptiFine 版本和 installer 地址，并按设置选择官方或镜像源。
 */
public final class OptiFineService {
    private static final Logger LOGGER = LogManager.getLogger(OptiFineService.class);
    private static final URI DEFAULT_BASE = URI.create("https://bmclapi2.bangbang93.com/optifine/");
    private static final URI OFFICIAL_BASE = URI.create("https://optifine.net/");
    private static final URI OFFICIAL_DOWNLOADS = URI.create("https://optifine.net/downloads");

    private final SourceAwareHttpClient httpClient;
    private final Gson gson;
    private final URI defaultMirrorBase;
    private final URI officialDownloadsUri;
    private final DownloadSourceProvider sourceProvider;

    public OptiFineService() {
        this(defaultClient(), new Gson(), DEFAULT_BASE, OFFICIAL_DOWNLOADS,
                DownloadSourceProvider.defaults());
    }

    public OptiFineService(HttpClient httpClient, Gson gson, URI base) {
        this(httpClient, gson, base, OFFICIAL_DOWNLOADS, DownloadSourceProvider.defaults());
    }

    public OptiFineService(DownloadSourceProvider sourceProvider) {
        this(defaultClient(), new Gson(), DEFAULT_BASE, OFFICIAL_DOWNLOADS, sourceProvider);
    }

    OptiFineService(HttpClient httpClient, Gson gson, URI base, URI officialDownloadsUri) {
        this(httpClient, gson, base, officialDownloadsUri, DownloadSourceProvider.defaults());
    }

    OptiFineService(HttpClient httpClient, Gson gson, URI base, URI officialDownloadsUri,
                    DownloadSourceProvider sourceProvider) {
        this.sourceProvider = Objects.requireNonNull(sourceProvider, "sourceProvider");
        this.httpClient = new SourceAwareHttpClient(
                Objects.requireNonNull(httpClient, "httpClient"), sourceProvider);
        this.gson = Objects.requireNonNull(gson, "gson");
        String value = Objects.requireNonNull(base, "base").toString();
        this.defaultMirrorBase = URI.create(value.endsWith("/") ? value : value + "/");
        this.officialDownloadsUri = Objects.requireNonNull(officialDownloadsUri, "officialDownloadsUri");
    }

    private static OptiFineVersion parseOfficialVersion(
            String gameVersion, String lookupVersion, String filename, String forgeVersion) {
        if (filename == null || !filename.endsWith(".jar")) {
            return null;
        }
        String value = filename.substring(0, filename.length() - ".jar".length());
        if (value.startsWith("preview_")) {
            value = value.substring("preview_".length());
        }
        if (value.startsWith("OptiFine_")) {
            value = value.substring("OptiFine_".length());
        }
        String prefix = lookupVersion + "_";
        if (!value.startsWith(prefix)) {
            return null;
        }
        String[] parts = value.substring(prefix.length()).split("_");
        if (parts.length < 2) {
            return null;
        }
        String patch = parts[parts.length - 1];
        String type = String.join("_", Arrays.copyOf(parts, parts.length - 1));
        if (blank(type) || blank(patch)) {
            return null;
        }
        URI download = OFFICIAL_BASE.resolve(
                "adloadx?f=" + encodeQuery(filename));
        return new OptiFineVersion(
                gameVersion,
                type,
                patch,
                filename,
                blank(forgeVersion) ? null : forgeVersion,
                download
        );
    }

    private static String forgeOf(String row) {
        Matcher matcher = Pattern.compile(
                "(?is)<td\\s+class=['\"]colForge['\"][^>]*>(.*?)</td>"
        ).matcher(row);
        if (!matcher.find()) {
            return null;
        }
        return matcher.group(1).replaceAll("<[^>]+>", "").trim();
    }

    private static String encodePath(String value) {
        return URLEncoder.encode(Objects.requireNonNull(value, "value"), StandardCharsets.UTF_8)
                .replace("+", "%20");
    }

    private static String encodeQuery(String value) {
        return URLEncoder.encode(Objects.requireNonNull(value, "value"), StandardCharsets.UTF_8)
                .replace("+", "%20");
    }

    private static String toLookupVersion(String version) {
        return switch (version) {
            case "1.8" -> "1.8.0";
            case "1.9" -> "1.9.0";
            default -> version;
        };
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static HttpClient defaultClient() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_2)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    public void setSources(List<DownloadSource> sources) {
        sourceProvider.replaceSources(sources);
    }

    public void setSourceMode(DownloadSourceMode mode, String customApi) {
        sourceProvider.update(mode, customApi);
    }

    public List<OptiFineVersion> fetchVersions(String gameVersion)
            throws IOException, InterruptedException {
        return fetchVersions(gameVersion, sourceProvider.snapshot());
    }

    public List<OptiFineVersion> fetchVersions(String gameVersion,
                                               DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        Objects.requireNonNull(sources, "sources");
        return switch (effectiveMode(sources)) {
            case OFFICIAL -> fetchOfficialVersionsWithFallback(gameVersion, sources);
            case MIRROR, CUSTOM -> fetchMirrorVersionsWithFallback(gameVersion, sources);
        };
    }

    public URI resolveDownloadUri(OptiFineVersion version)
            throws IOException, InterruptedException {
        return resolveDownloadUri(version, sourceProvider.snapshot());
    }

    public URI resolveDownloadUri(OptiFineVersion version, DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(sources, "sources");
        URI downloadUri = version.downloadUri();
        if (!"optifine.net".equalsIgnoreCase(downloadUri.getHost())) {
            return downloadUri;
        }

        return resolveOfficialDownload(version, sources);
    }

    private URI resolveOfficialDownload(OptiFineVersion version, DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        URI downloadUri = OFFICIAL_BASE.resolve(
                "adloadx?f=" + encodeQuery(version.filename()));

        return httpClient.getParsedText(downloadUri, Duration.ofSeconds(30), "text/html",
                sources, page -> {
            Matcher matcher = Pattern.compile(
                    "downloadx\\?f=[^\"'&]+(?:&amp;|&)x=[0-9a-fA-F]+"
            ).matcher(page);
            return matcher.find()
                    ? Optional.of(OFFICIAL_BASE.resolve(matcher.group().replace("&amp;", "&")))
                    : Optional.empty();
        }).orElseThrow(() -> new IOException("无法从 OptiFine 下载页解析安装器地址: "
                + DownloadUriLogFormatter.format(downloadUri)));
    }

    private List<OptiFineVersion> fetchMirrorVersionsWithFallback(
            String gameVersion, DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        try {
            List<OptiFineVersion> versions = fetchMirrorVersions(gameVersion, sources);
            if (!versions.isEmpty()) {
                return versions;
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("OptiFine 镜像源查询失败，尝试官方下载页: {}", gameVersion, e);
        }
        return fetchOfficialVersions(gameVersion, sources);
    }

    private List<OptiFineVersion> fetchOfficialVersionsWithFallback(
            String gameVersion, DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        try {
            List<OptiFineVersion> versions = fetchOfficialVersions(gameVersion, sources);
            if (!versions.isEmpty()) {
                return versions;
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("OptiFine 官方源查询失败，尝试镜像源: {}", gameVersion, e);
        }
        return fetchMirrorVersions(gameVersion, sources);
    }

    private List<OptiFineVersion> fetchMirrorVersions(
            String gameVersion, DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        String lookupVersion = toLookupVersion(gameVersion);
        String game = encodePath(lookupVersion);
        URI uri = mirrorBase(sources).resolve(game);
        return httpClient.getParsedText(uri, Duration.ofSeconds(30), "application/json", sources,
                        text -> parseMirrorVersions(gameVersion, lookupVersion, text, sources))
                .orElse(List.of());
    }

    private Optional<List<OptiFineVersion>> parseMirrorVersions(
            String gameVersion, String lookupVersion, String text,
            DownloadSourceSnapshot sources) {
        String game = encodePath(lookupVersion);
        Entry[] entries = gson.fromJson(text, Entry[].class);
        if (entries == null) {
            return Optional.empty();
        }

        List<OptiFineVersion> result = new ArrayList<>();
        for (Entry entry : entries) {
            if (entry == null
                    || blank(entry.mcversion())
                    || blank(entry.type())
                    || blank(entry.patch())
                    || !lookupVersion.equals(entry.mcversion())) {
                continue;
            }
            String filename = blank(entry.filename())
                    ? "OptiFine_" + gameVersion + "_" + entry.type() + "_" + entry.patch() + ".jar"
                    : entry.filename();
            URI download = mirrorBase(sources).resolve(
                    game + "/" + encodePath(entry.type()) + "/" + encodePath(entry.patch()));
            result.add(new OptiFineVersion(
                    gameVersion,
                    entry.type(),
                    entry.patch(),
                    filename,
                    entry.forge(),
                    download
            ));
        }
        result.sort(Comparator
                .comparing(OptiFineVersion::preview)
                .thenComparing(OptiFineVersion::version, VersionOrder.SEMVER.reversed()));
        return result.isEmpty() ? Optional.empty() : Optional.of(List.copyOf(result));
    }

    private List<OptiFineVersion> fetchOfficialVersions(
            String gameVersion, DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        String lookupVersion = toLookupVersion(gameVersion);
        return httpClient.getParsedText(officialDownloadsUri, Duration.ofSeconds(30), "text/html",
                        sources,
                        html -> parseOfficialVersions(gameVersion, lookupVersion, html))
                .orElse(List.of());
    }

    private Optional<List<OptiFineVersion>> parseOfficialVersions(
            String gameVersion, String lookupVersion, String html) {
        Matcher matcher = Pattern.compile(
                "(?is)<h2>\\s*Minecraft\\s+([^<]+?)\\s*</h2>|"
                        + "(<tr\\s+class=['\"]downloadLine[^'\"]*['\"][^>]*>.*?</tr>)"
        ).matcher(html);

        String currentVersion = null;
        List<OptiFineVersion> result = new ArrayList<>();
        while (matcher.find()) {
            if (matcher.group(1) != null) {
                currentVersion = matcher.group(1).trim();
                continue;
            }
            if (!lookupVersion.equals(currentVersion)) {
                continue;
            }
            String row = matcher.group(2);
            Matcher fileMatcher = Pattern.compile("adloadx\\?f=([^&\"']+)").matcher(row);
            if (!fileMatcher.find()) {
                continue;
            }
            String filename = fileMatcher.group(1).replace("&amp;", "&");
            OptiFineVersion version = parseOfficialVersion(
                    gameVersion, lookupVersion, filename, forgeOf(row));
            if (version != null) {
                result.add(version);
            }
        }
        result.sort(Comparator
                .comparing(OptiFineVersion::preview)
                .thenComparing(OptiFineVersion::version, VersionOrder.SEMVER.reversed()));
        return result.isEmpty() ? Optional.empty() : Optional.of(List.copyOf(result));
    }

    private DownloadSourceMode effectiveMode(DownloadSourceSnapshot sources) {
        DownloadSourceMode mode = sources.mode();
        if (mode == DownloadSourceMode.CUSTOM
                && !DownloadSourceFactory.isValidCustomApi(sources.customApi())) {
            return DownloadSourceMode.OFFICIAL;
        }
        return mode;
    }

    private URI mirrorBase(DownloadSourceSnapshot sources) {
        if (effectiveMode(sources) == DownloadSourceMode.CUSTOM) {
            String root = sources.customApi().trim();
            if (root.endsWith("/")) {
                root = root.substring(0, root.length() - 1);
            }
            return URI.create(root + "/optifine/");
        }
        return defaultMirrorBase;
    }

    private record Entry(
            @SerializedName("mcversion") String mcversion,
            @SerializedName("type") String type,
            @SerializedName("patch") String patch,
            @SerializedName("filename") String filename,
            @SerializedName("forge") String forge
    ) {
    }
}
