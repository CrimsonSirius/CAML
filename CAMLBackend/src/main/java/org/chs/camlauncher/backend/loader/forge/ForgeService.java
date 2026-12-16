package org.chs.camlauncher.backend.loader.forge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.loader.MavenLoaderService;
import org.chs.camlauncher.backend.loader.MavenMetadataClient;
import org.chs.camlauncher.backend.version.VersionOrder;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * 从 Forge Maven 获取与 Minecraft 版本匹配的 Forge 版本。
 */
public final class ForgeService extends MavenLoaderService<ForgeVersion> {
    private static final URI METADATA_URI = URI.create(
            "https://maven.minecraftforge.net/net/minecraftforge/forge/maven-metadata.xml"
    );
    private static final String MAVEN_BASE = "https://maven.minecraftforge.net/net/minecraftforge/forge/";

    public ForgeService() {
        this(DownloadSourceProvider.defaults());
    }

    public ForgeService(DownloadSourceProvider sourceProvider) {
        this(new MavenMetadataClient(sourceProvider), METADATA_URI, MAVEN_BASE, sourceProvider);
    }

    public ForgeService(MavenMetadataClient metadataClient, URI metadataUri, String mavenBase) {
        this(metadataClient, metadataUri, mavenBase, DownloadSourceProvider.defaults());
    }

    public ForgeService(MavenMetadataClient metadataClient, URI metadataUri, String mavenBase,
                        DownloadSourceProvider sourceProvider) {
        super("Forge", metadataClient, metadataUri, mavenBase, sourceProvider);
    }

    private static boolean isForgeVersion(String prefix, String fullVersion) {
        return fullVersion.startsWith(prefix)
                && fullVersion.length() > prefix.length()
                && !fullVersion.contains("-installer");
    }

    private static boolean hasInstaller(JsonElement files) {
        if (files == null || !files.isJsonArray()) {
            return false;
        }
        for (JsonElement file : files.getAsJsonArray()) {
            if (!file.isJsonObject()) {
                continue;
            }
            JsonObject object = file.getAsJsonObject();
            if (object.has("category") && object.has("format")
                    && "installer".equals(object.get("category").getAsString())
                    && "jar".equals(object.get("format").getAsString())) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected List<ForgeVersion> fetchMetadataVersions(String gameVersion)
            throws IOException, InterruptedException {
        String prefix = gameVersion + "-";
        List<String> metadataVersions = new ArrayList<>(metadataClient.fetchVersions(
                metadataUri,
                versions -> versions.stream().anyMatch(version -> isForgeVersion(prefix, version))
        ));

        List<ForgeVersion> result = new ArrayList<>();
        for (String fullVersion : metadataVersions) {
            if (!isForgeVersion(prefix, fullVersion)) {
                continue;
            }
            String version = fullVersion.substring(prefix.length());
            result.add(new ForgeVersion(
                    gameVersion,
                    version,
                    URI.create(mavenBase + fullVersion + "/forge-" + fullVersion + "-installer.jar")
            ));
        }
        result.sort((left, right) -> VersionOrder.SEMVER.compare(right.version(), left.version()));
        return List.copyOf(result);
    }

    @Override
    protected List<ForgeVersion> fetchApiVersions(String apiRoot, String gameVersion)
            throws IOException, InterruptedException {
        URI uri = URI.create(apiRoot + "/forge/minecraft/" + encodePath(gameVersion));
        JsonArray entries = fetchApiJson(uri);
        List<ForgeVersion> result = new ArrayList<>();
        for (JsonElement element : entries) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject object = element.getAsJsonObject();
            if (!object.has("version") || !hasInstaller(object.get("files"))) {
                continue;
            }
            String version = object.get("version").getAsString();
            String fullVersion = gameVersion + "-" + version;
            result.add(new ForgeVersion(
                    gameVersion,
                    version,
                    URI.create(mavenBase + fullVersion + "/forge-" + fullVersion + "-installer.jar")
            ));
        }
        result.sort((left, right) -> VersionOrder.SEMVER.compare(right.version(), left.version()));
        if (result.isEmpty()) {
            throw new IOException("Forge 版本列表为空: " + uri);
        }
        return List.copyOf(result);
    }
}
