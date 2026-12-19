package org.chs.camlauncher.backend.loader.neoforge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.chs.camlauncher.backend.download.DownloadUriLogFormatter;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.loader.MavenLoaderService;
import org.chs.camlauncher.backend.loader.MavenMetadataClient;
import org.chs.camlauncher.backend.version.VersionOrder;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * 从 NeoForge Maven/API 获取与 Minecraft 版本匹配的 NeoForge 版本。
 */
public final class NeoForgeService extends MavenLoaderService<NeoForgeVersion> {
    private static final URI METADATA_URI = URI.create(
            NeoForgeVersionFactory.DEFAULT_MAVEN_BASE + "maven-metadata.xml"
    );
    private static final URI LEGACY_METADATA_URI = URI.create(
            NeoForgeVersionFactory.LEGACY_MAVEN_BASE + "maven-metadata.xml"
    );
    private final NeoForgeVersionFactory versionFactory;

    public NeoForgeService() {
        this(DownloadSourceProvider.defaults());
    }

    public NeoForgeService(DownloadSourceProvider sourceProvider) {
        this(new MavenMetadataClient(sourceProvider), METADATA_URI,
                NeoForgeVersionFactory.DEFAULT_MAVEN_BASE, sourceProvider);
    }

    public NeoForgeService(MavenMetadataClient metadataClient, URI metadataUri, String mavenBase) {
        this(metadataClient, metadataUri, mavenBase, DownloadSourceProvider.defaults());
    }

    public NeoForgeService(MavenMetadataClient metadataClient, URI metadataUri, String mavenBase,
                           DownloadSourceProvider sourceProvider) {
        super("NeoForge", metadataClient, metadataUri, mavenBase, sourceProvider);
        this.versionFactory = new NeoForgeVersionFactory(this.mavenBase);
    }

    @Override
    protected List<NeoForgeVersion> fetchApiVersions(String apiRoot, String gameVersion)
            throws IOException, InterruptedException {
        URI uri = URI.create(apiRoot + "/neoforge/list/" + encodePath(gameVersion));
        JsonArray entries = fetchApiJson(uri);
        List<NeoForgeVersion> result = new ArrayList<>();
        boolean legacy = NeoForgeVersionFactory.isLegacy(gameVersion);
        for (JsonElement element : entries) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject object = element.getAsJsonObject();
            if (!object.has("version") || !object.has("mcversion")) {
                continue;
            }
            String version = object.get("version").getAsString();
            String minecraft = object.get("mcversion").getAsString();
            if (!gameVersion.equals(minecraft) || version.contains("-installer")) {
                continue;
            }
            String rawVersion = legacy && object.has("rawVersion")
                    ? object.get("rawVersion").getAsString()
                    : version;
            result.add(versionFactory.create(gameVersion, version, rawVersion));
        }
        result.sort((left, right) -> VersionOrder.SEMVER.compare(right.version(), left.version()));
        if (result.isEmpty()) {
            throw new IOException("NeoForge 版本列表为空: "
                    + DownloadUriLogFormatter.format(uri));
        }
        return List.copyOf(result);
    }

    @Override
    protected List<NeoForgeVersion> fetchMetadataVersions(String gameVersion,
                                                          DownloadSourceSnapshot sources)
            throws IOException, InterruptedException {
        boolean legacy = NeoForgeVersionFactory.isLegacy(gameVersion);
        URI metadata = legacy ? LEGACY_METADATA_URI : metadataUri;
        return metadataVersions(gameVersion, metadataClient.fetchVersions(
                metadata,
                sources,
                versions -> versions.stream().anyMatch(version ->
                        NeoForgeVersionFactory.matchesMetadataVersion(gameVersion, version))
        ));
    }

    @Override
    protected List<NeoForgeVersion> fetchMetadataVersions(String gameVersion)
            throws IOException, InterruptedException {
        boolean legacy = NeoForgeVersionFactory.isLegacy(gameVersion);
        URI metadata = legacy ? LEGACY_METADATA_URI : metadataUri;
        return metadataVersions(gameVersion, metadataClient.fetchVersions(
                metadata,
                versions -> versions.stream().anyMatch(version ->
                        NeoForgeVersionFactory.matchesMetadataVersion(gameVersion, version))
        ));
    }

    private List<NeoForgeVersion> metadataVersions(
            String gameVersion, List<String> metadataVersions) {
        List<NeoForgeVersion> result = new ArrayList<>();
        for (String version : metadataVersions) {
            if (!NeoForgeVersionFactory.matchesMetadataVersion(gameVersion, version)) {
                continue;
            }
            result.add(versionFactory.create(gameVersion, version));
        }
        result.sort((left, right) -> VersionOrder.SEMVER.compare(right.version(), left.version()));
        return List.copyOf(result);
    }
}
