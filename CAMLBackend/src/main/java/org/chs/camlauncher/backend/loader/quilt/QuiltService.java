package org.chs.camlauncher.backend.loader.quilt;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;
import org.chs.camlauncher.backend.download.DownloadUriLogFormatter;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.download.source.SourceAwareHttpClient;
import org.chs.camlauncher.backend.error.BackendErrorCarrier;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.loader.LoaderMetaSupport;
import org.chs.camlauncher.backend.version.VersionOrder;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/**
 * Quilt Meta 与 Modrinth Quilted Fabric API 元数据客户端。
 */
public final class QuiltService {
    private static final URI DEFAULT_META_BASE = URI.create("https://meta.quiltmc.org/");
    private static final URI DEFAULT_MODRINTH_BASE = URI.create("https://api.modrinth.com/");
    /**
     * Modrinth 上 Quilted Fabric API 与 QSL 共用同一项目，slug 为 `qsl`。
     */
    private static final String API_PROJECT = "qsl";

    private final SourceAwareHttpClient httpClient;
    private final Gson gson;
    private final URI metaBase;
    private final URI modrinthBase;

    public QuiltService() {
        this(LoaderMetaSupport.defaultClient(), new Gson(), DEFAULT_META_BASE, DEFAULT_MODRINTH_BASE,
                DownloadSourceProvider.defaults());
    }

    public QuiltService(DownloadSourceProvider sourceProvider) {
        this(LoaderMetaSupport.defaultClient(), new Gson(), DEFAULT_META_BASE, DEFAULT_MODRINTH_BASE,
                sourceProvider);
    }

    public QuiltService(HttpClient httpClient, Gson gson, URI metaBase, URI modrinthBase) {
        this(httpClient, gson, metaBase, modrinthBase, DownloadSourceProvider.defaults());
    }

    public QuiltService(HttpClient httpClient, Gson gson, URI metaBase, URI modrinthBase,
                        DownloadSourceProvider sourceProvider) {
        this.httpClient = new SourceAwareHttpClient(
                Objects.requireNonNull(httpClient, "httpClient"),
                Objects.requireNonNull(sourceProvider, "sourceProvider"));
        this.gson = Objects.requireNonNull(gson, "gson");
        this.metaBase = LoaderMetaSupport.ensureTrailingSlash(metaBase);
        this.modrinthBase = LoaderMetaSupport.ensureTrailingSlash(modrinthBase);
    }

    private static boolean isNotFound(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof BackendErrorCarrier carrier
                    && "network.httpError".equals(carrier.error().code())
                    && carrier.error().args().contains("404")) {
                return true;
            }
        }
        return false;
    }

    public void setSources(List<DownloadSource> sources) {
        httpClient.setSources(sources);
    }

    public List<QuiltLoaderVersion> fetchLoaderVersions(String gameVersion)
            throws IOException, InterruptedException {
        String game = LoaderMetaSupport.encodePath(gameVersion);
        try {
            return httpClient.getParsedText(
                    metaBase.resolve("v3/versions/loader/" + game),
                    Duration.ofSeconds(30),
                    "application/json",
                    this::parseLoaderVersions
            ).orElse(List.of());
        } catch (BackendException e) {
            if (isNotFound(e)) {
                // Quilt Meta 对尚未收录的游戏版本返回 404（例如刚发布的正式版），按“无可用版本”处理。
                return List.of();
            }
            throw e;
        }
    }

    public List<QuiltLoaderVersion> fetchLoaderVersions(String gameVersion,
                                                        DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        String game = LoaderMetaSupport.encodePath(gameVersion);
        try {
            return httpClient.getParsedText(
                    metaBase.resolve("v3/versions/loader/" + game),
                    Duration.ofSeconds(30),
                    "application/json",
                    sources,
                    this::parseLoaderVersions
            ).orElse(List.of());
        } catch (BackendException e) {
            if (isNotFound(e)) {
                return List.of();
            }
            throw e;
        }
    }

    private Optional<List<QuiltLoaderVersion>> parseLoaderVersions(String text) {
        // 官方结构为 [{"loader":{"maven":..,"version":..,"build":..},"hashed":{..},"intermediary":{..}}]
        LoaderEntry[] entries = gson.fromJson(text, LoaderEntry[].class);
        if (entries == null) {
            return Optional.empty();
        }

        List<QuiltLoaderVersion> result = new ArrayList<>();
        for (LoaderEntry entry : entries) {
            if (entry == null || entry.loader() == null) {
                continue;
            }
            String version = entry.loader().version();
            if (version == null || version.isBlank()) {
                continue;
            }
            Integer build = entry.loader().build();
            result.add(new QuiltLoaderVersion(version, build == null ? 0 : Math.max(0, build)));
        }
        // Quilt Meta 的 build 是各版本自身的构建号（0.24.0 为 0、0.20.0-beta.9 为 9），
        // 不能用来比较版本新旧，界面统一按语义化版本从新到旧排列。
        result.sort((left, right) -> {
            int byVersion = VersionOrder.SEMVER.compare(right.version(), left.version());
            return byVersion != 0 ? byVersion : Integer.compare(right.build(), left.build());
        });
        return result.isEmpty() ? Optional.empty() : Optional.of(List.copyOf(result));
    }

    public String fetchLoaderProfile(String gameVersion, String loaderVersion)
            throws IOException, InterruptedException {
        String game = LoaderMetaSupport.encodePath(gameVersion);
        String loader = LoaderMetaSupport.encodePath(loaderVersion);
        URI uri = metaBase.resolve(
                "v3/versions/loader/" + game + "/" + loader + "/profile/json");
        return httpClient.getParsedText(uri, Duration.ofSeconds(30), "application/json",
                        LoaderMetaSupport::parseLoaderProfile)
                .orElseThrow(() -> new IOException(
                        "Quilt Meta 没有返回有效的 Loader profile: "
                                + DownloadUriLogFormatter.format(uri)));
    }

    public String fetchLoaderProfile(String gameVersion, String loaderVersion,
                                     DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        String game = LoaderMetaSupport.encodePath(gameVersion);
        String loader = LoaderMetaSupport.encodePath(loaderVersion);
        URI uri = metaBase.resolve(
                "v3/versions/loader/" + game + "/" + loader + "/profile/json");
        return httpClient.getParsedText(uri, Duration.ofSeconds(30), "application/json",
                        sources, LoaderMetaSupport::parseLoaderProfile)
                .orElseThrow(() -> new IOException(
                        "Quilt Meta 没有返回有效的 Loader profile: "
                                + DownloadUriLogFormatter.format(uri)));
    }

    public List<QuiltApiVersion> fetchApiVersions(String gameVersion)
            throws IOException, InterruptedException {
        String gameFilter = URLEncoder.encode("[\"" + gameVersion + "\"]", StandardCharsets.UTF_8);
        String loaderFilter = URLEncoder.encode("[\"quilt\"]", StandardCharsets.UTF_8);
        URI uri = modrinthBase.resolve(
                "v2/project/" + API_PROJECT + "/version?game_versions=" + gameFilter
                        + "&loaders=" + loaderFilter
        );

        return httpClient.getParsedText(uri, Duration.ofSeconds(30), "application/json",
                        this::parseApiVersions)
                .orElse(List.of());
    }

    public List<QuiltApiVersion> fetchApiVersions(String gameVersion,
                                                  DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        String gameFilter = URLEncoder.encode("[\"" + gameVersion + "\"]", StandardCharsets.UTF_8);
        String loaderFilter = URLEncoder.encode("[\"quilt\"]", StandardCharsets.UTF_8);
        URI uri = modrinthBase.resolve(
                "v2/project/" + API_PROJECT + "/version?game_versions=" + gameFilter
                        + "&loaders=" + loaderFilter
        );

        return httpClient.getParsedText(uri, Duration.ofSeconds(30), "application/json",
                        sources, this::parseApiVersions)
                .orElse(List.of());
    }

    private Optional<List<QuiltApiVersion>> parseApiVersions(String text) {
        return LoaderMetaSupport.parseModrinthApiVersions(text, gson, true)
                .map(releases -> releases.stream()
                        .map(release -> new QuiltApiVersion(
                                release.versionNumber(),
                                release.name(),
                                release.filename(),
                                release.downloadUri(),
                                release.sha1(),
                                release.size(),
                                release.releaseTime()
                        ))
                        .toList());
    }

    private record LoaderEntry(@SerializedName("loader") Loader loader) {
    }

    private record Loader(
            @SerializedName("maven") String maven,
            @SerializedName("version") String version,
            @SerializedName("build") Integer build
    ) {
    }

}
