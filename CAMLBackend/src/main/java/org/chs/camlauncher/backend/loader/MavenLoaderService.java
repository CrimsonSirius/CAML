package org.chs.camlauncher.backend.loader;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.download.DownloadUriLogFormatter;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.version.VersionInfo;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * Maven 系加载器（Forge/NeoForge）共用的镜像 API 优先、Maven 回退与源切换逻辑。
 */
public abstract class MavenLoaderService<T> {
    private static final Duration API_TIMEOUT = Duration.ofSeconds(20);
    protected final MavenMetadataClient metadataClient;
    protected final URI metadataUri;
    protected final String mavenBase;
    protected final DownloadSourceProvider sourceProvider;
    private final HttpClient httpClient;
    private final Logger logger;
    private final String loaderName;

    protected MavenLoaderService(
            String loaderName,
            MavenMetadataClient metadataClient,
            URI metadataUri,
            String mavenBase,
            DownloadSourceProvider sourceProvider
    ) {
        this.loaderName = Objects.requireNonNull(loaderName, "loaderName");
        this.metadataClient = Objects.requireNonNull(metadataClient, "metadataClient");
        this.metadataUri = Objects.requireNonNull(metadataUri, "metadataUri");
        String normalizedBase = Objects.requireNonNull(mavenBase, "mavenBase");
        this.mavenBase = normalizedBase.endsWith("/") ? normalizedBase : normalizedBase + "/";
        this.sourceProvider = Objects.requireNonNull(sourceProvider, "sourceProvider");
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_2)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(15))
                .build();
        this.logger = LogManager.getLogger(getClass());
    }

    protected static String encodePath(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    public void setSources(List<DownloadSource> sources) {
        sourceProvider.replaceSources(sources);
        metadataClient.setSources(sources);
    }

    public void setSourceMode(DownloadSourceMode mode, String customApi) {
        sourceProvider.update(Objects.requireNonNull(mode, "mode"), customApi);
    }

    public List<T> fetchVersions(String gameVersion)
            throws IOException, InterruptedException {
        DownloadSourceSnapshot apiSources = sourceProvider.snapshot();
        DownloadSourceSnapshot metadataSources = metadataClient.provider() == sourceProvider
                ? apiSources
                : metadataClient.snapshot();
        List<T> versions = fetchApiVersionsOrNull(apiSources.mirrorApiRoot(), gameVersion);
        return versions != null ? versions : fetchMetadataVersions(gameVersion, metadataSources);
    }

    public List<T> fetchVersions(String gameVersion, DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        Objects.requireNonNull(sources, "sources");
        List<T> versions = fetchApiVersionsOrNull(sources.mirrorApiRoot(), gameVersion);
        return versions != null ? versions : fetchMetadataVersions(gameVersion, sources);
    }

    private List<T> fetchApiVersionsOrNull(String apiRoot, String gameVersion)
            throws InterruptedException {
        if (apiRoot == null) {
            return null;
        }
        try {
            List<T> versions = fetchApiVersions(apiRoot, gameVersion);
            if (!versions.isEmpty()) {
                return versions;
            }
            logger.warn("从 {} 获取 {} 版本为空，回退 Maven 元数据",
                    DownloadUriLogFormatter.format(apiRoot), loaderName);
        } catch (IOException | RuntimeException e) {
            logger.warn("从 {} 获取 {} 版本失败，回退 Maven 元数据",
                    DownloadUriLogFormatter.format(apiRoot), loaderName, e);
        }
        return null;
    }

    protected abstract List<T> fetchMetadataVersions(String gameVersion)
            throws IOException, InterruptedException;

    protected List<T> fetchMetadataVersions(String gameVersion, DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        return fetchMetadataVersions(gameVersion);
    }

    protected abstract List<T> fetchApiVersions(String apiRoot, String gameVersion)
            throws IOException, InterruptedException;

    protected JsonArray fetchApiJson(URI uri) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(API_TIMEOUT)
                .header("User-Agent", VersionInfo.userAgent())
                .GET()
                .build();
        HttpResponse<String> response = httpClient.send(
                request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("HTTP " + response.statusCode() + " for "
                    + DownloadUriLogFormatter.format(uri));
        }
        return JsonParser.parseString(response.body()).getAsJsonArray();
    }
}
