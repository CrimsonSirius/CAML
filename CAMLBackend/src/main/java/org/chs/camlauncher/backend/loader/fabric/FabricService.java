package org.chs.camlauncher.backend.loader.fabric;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;
import org.chs.camlauncher.backend.download.DownloadUriLogFormatter;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.download.source.SourceAwareHttpClient;
import org.chs.camlauncher.backend.loader.LoaderMetaSupport;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/**
 * Fabric Meta 与 Modrinth Fabric API 元数据客户端。
 */
public final class FabricService {
    private static final URI DEFAULT_META_BASE = URI.create("https://meta.fabricmc.net/");
    private static final URI DEFAULT_MODRINTH_BASE = URI.create("https://api.modrinth.com/");

    private final SourceAwareHttpClient httpClient;
    private final Gson gson;
    private final URI metaBase;
    private final URI modrinthBase;

    public FabricService() {
        this(LoaderMetaSupport.defaultClient(), new Gson(), DEFAULT_META_BASE, DEFAULT_MODRINTH_BASE,
                DownloadSourceProvider.defaults());
    }

    public FabricService(DownloadSourceProvider sourceProvider) {
        this(LoaderMetaSupport.defaultClient(), new Gson(), DEFAULT_META_BASE, DEFAULT_MODRINTH_BASE,
                sourceProvider);
    }

    public FabricService(HttpClient httpClient, Gson gson, URI metaBase, URI modrinthBase) {
        this(httpClient, gson, metaBase, modrinthBase, DownloadSourceProvider.defaults());
    }

    public FabricService(HttpClient httpClient, Gson gson, URI metaBase, URI modrinthBase,
                         DownloadSourceProvider sourceProvider) {
        this.httpClient = new SourceAwareHttpClient(
                Objects.requireNonNull(httpClient, "httpClient"),
                Objects.requireNonNull(sourceProvider, "sourceProvider"));
        this.gson = Objects.requireNonNull(gson, "gson");
        this.metaBase = LoaderMetaSupport.ensureTrailingSlash(metaBase);
        this.modrinthBase = LoaderMetaSupport.ensureTrailingSlash(modrinthBase);
    }

    public void setSources(List<DownloadSource> sources) {
        httpClient.setSources(sources);
    }

    public List<FabricLoaderVersion> fetchLoaderVersions(String gameVersion)
            throws IOException, InterruptedException {
        String game = LoaderMetaSupport.encodePath(gameVersion);
        return httpClient.getParsedText(
                metaBase.resolve("v2/versions/loader/" + game),
                Duration.ofSeconds(30),
                "application/json",
                this::parseLoaderVersions
        ).orElse(List.of());
    }

    public List<FabricLoaderVersion> fetchLoaderVersions(String gameVersion,
                                                         DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        String game = LoaderMetaSupport.encodePath(gameVersion);
        return httpClient.getParsedText(
                metaBase.resolve("v2/versions/loader/" + game),
                Duration.ofSeconds(30),
                "application/json",
                sources,
                this::parseLoaderVersions
        ).orElse(List.of());
    }

    private Optional<List<FabricLoaderVersion>> parseLoaderVersions(String text) {
        LoaderEntry[] entries = gson.fromJson(text, LoaderEntry[].class);
        if (entries == null) {
            return Optional.empty();
        }

        List<FabricLoaderVersion> result = new ArrayList<>();
        for (LoaderEntry entry : entries) {
            if (entry != null && entry.loader() != null
                    && entry.loader().version() != null
                    && !entry.loader().version().isBlank()) {
                result.add(new FabricLoaderVersion(
                        entry.loader().version(),
                        Boolean.TRUE.equals(entry.loader().stable())
                ));
            }
        }
        return result.isEmpty() ? Optional.empty() : Optional.of(List.copyOf(result));
    }

    public String fetchLoaderProfile(String gameVersion, String loaderVersion)
            throws IOException, InterruptedException {
        String game = LoaderMetaSupport.encodePath(gameVersion);
        String loader = LoaderMetaSupport.encodePath(loaderVersion);
        URI uri = metaBase.resolve(
                "v2/versions/loader/" + game + "/" + loader + "/profile/json");
        return httpClient.getParsedText(uri, Duration.ofSeconds(30), "application/json",
                        LoaderMetaSupport::parseLoaderProfile)
                .orElseThrow(() -> new IOException(
                        "Fabric Meta 没有返回有效的 Loader profile: "
                                + DownloadUriLogFormatter.format(uri)));
    }

    public String fetchLoaderProfile(String gameVersion, String loaderVersion,
                                     DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        String game = LoaderMetaSupport.encodePath(gameVersion);
        String loader = LoaderMetaSupport.encodePath(loaderVersion);
        URI uri = metaBase.resolve(
                "v2/versions/loader/" + game + "/" + loader + "/profile/json");
        return httpClient.getParsedText(uri, Duration.ofSeconds(30), "application/json",
                        sources, LoaderMetaSupport::parseLoaderProfile)
                .orElseThrow(() -> new IOException(
                        "Fabric Meta 没有返回有效的 Loader profile: "
                                + DownloadUriLogFormatter.format(uri)));
    }

    public List<FabricApiVersion> fetchApiVersions(String gameVersion)
            throws IOException, InterruptedException {
        String gameFilter = URLEncoder.encode("[\"" + gameVersion + "\"]", StandardCharsets.UTF_8);
        String loaderFilter = URLEncoder.encode("[\"fabric\"]", StandardCharsets.UTF_8);
        URI uri = modrinthBase.resolve(
                "v2/project/fabric-api/version?game_versions=" + gameFilter + "&loaders=" + loaderFilter
        );

        return httpClient.getParsedText(uri, Duration.ofSeconds(30), "application/json",
                        this::parseApiVersions)
                .orElse(List.of());
    }

    public List<FabricApiVersion> fetchApiVersions(String gameVersion,
                                                   DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        String gameFilter = URLEncoder.encode("[\"" + gameVersion + "\"]", StandardCharsets.UTF_8);
        String loaderFilter = URLEncoder.encode("[\"fabric\"]", StandardCharsets.UTF_8);
        URI uri = modrinthBase.resolve(
                "v2/project/fabric-api/version?game_versions=" + gameFilter + "&loaders=" + loaderFilter
        );

        return httpClient.getParsedText(uri, Duration.ofSeconds(30), "application/json",
                        sources, this::parseApiVersions)
                .orElse(List.of());
    }

    private Optional<List<FabricApiVersion>> parseApiVersions(String text) {
        return LoaderMetaSupport.parseModrinthApiVersions(text, gson, false)
                .map(releases -> releases.stream()
                        .map(release -> new FabricApiVersion(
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
            @SerializedName("version") String version,
            @SerializedName("stable") Boolean stable
    ) {
    }

}
