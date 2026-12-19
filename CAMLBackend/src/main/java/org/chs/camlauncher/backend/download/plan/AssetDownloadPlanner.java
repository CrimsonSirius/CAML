package org.chs.camlauncher.backend.download.plan;

import org.chs.camlauncher.backend.download.model.DownloadItem;
import org.chs.camlauncher.backend.download.model.DownloadPlan;
import org.chs.camlauncher.backend.download.DownloadUrl;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.io.SafePaths;
import org.chs.camlauncher.backend.metadata.model.AssetIndexFile;
import org.chs.camlauncher.backend.metadata.model.AssetObject;

import java.net.URI;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class AssetDownloadPlanner {
    private static final String DEFAULT_BASE_URL = "https://resources.download.minecraft.net/";
    private final URI baseUri;
    private final DownloadSourceProvider sourceProvider;

    public AssetDownloadPlanner() {
        this(DownloadSourceProvider.defaults(), DEFAULT_BASE_URL);
    }

    public AssetDownloadPlanner(List<DownloadSource> sources, String baseUrl) {
        this(DownloadSourceProvider.ofSources(sources), baseUrl);
    }

    public AssetDownloadPlanner(DownloadSourceProvider sourceProvider) {
        this(sourceProvider, DEFAULT_BASE_URL);
    }

    public AssetDownloadPlanner(DownloadSourceProvider sourceProvider, String baseUrl) {
        this.sourceProvider = Objects.requireNonNull(sourceProvider, "sourceProvider");
        String value = Objects.requireNonNull(baseUrl, "baseUrl");
        this.baseUri = URI.create(value.endsWith("/") ? value : value + "/");
    }

    public void setSources(List<DownloadSource> sources) {
        sourceProvider.replaceSources(sources);
    }

    public DownloadSourceProvider sourceProvider() {
        return sourceProvider;
    }

    public DownloadPlan plan(AssetIndexFile index, Path assetsDirectory) {
        return plan(index, assetsDirectory, sourceProvider.snapshot());
    }

    public DownloadPlan plan(AssetIndexFile index, Path assetsDirectory,
                             DownloadSourceSnapshot sources) {
        Objects.requireNonNull(sources, "sources");
        Map<Path, DownloadItem> items = new LinkedHashMap<>();
        for (AssetObject object : index.objects().values()) {
            String hash = object.hash();
            if (hash == null || !hash.matches("[0-9a-fA-F]{40}")) {
                throw new IllegalArgumentException("非法 asset hash: " + hash);
            }

            Path destination = SafePaths.resolveUnder(
                    assetsDirectory.resolve("objects"),
                    hash.substring(0, 2) + "/" + hash,
                    "asset object");
            String url = DownloadUrl.resolve(
                    baseUri, hash.substring(0, 2) + "/" + hash).toString();
            items.putIfAbsent(destination.toAbsolutePath().normalize(), new DownloadItem(
                    "asset " + hash,
                    sources.candidates(url),
                    destination,
                    hash,
                    object.size() == null ? -1 : object.size()
            ));
        }
        return new DownloadPlan(items.values().stream().toList());
    }
}
