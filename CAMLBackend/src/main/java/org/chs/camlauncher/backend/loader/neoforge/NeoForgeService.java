package org.chs.camlauncher.backend.loader.neoforge;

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
 * 从 NeoForge Maven/API 获取与 Minecraft 版本匹配的 NeoForge 版本。
 */
public final class NeoForgeService extends MavenLoaderService<NeoForgeVersion> {
    private static final String LEGACY_GAME_VERSION = "1.20.1";
    private static final URI METADATA_URI = URI.create(
            "https://maven.neoforged.net/releases/net/neoforged/neoforge/maven-metadata.xml"
    );
    private static final String MAVEN_BASE =
            "https://maven.neoforged.net/releases/net/neoforged/neoforge/";
    private static final URI LEGACY_METADATA_URI = URI.create(
            "https://maven.neoforged.net/releases/net/neoforged/forge/maven-metadata.xml"
    );
    private static final String LEGACY_MAVEN_BASE =
            "https://maven.neoforged.net/releases/net/neoforged/forge/";

    public NeoForgeService() {
        this(DownloadSourceProvider.defaults());
    }

    public NeoForgeService(DownloadSourceProvider sourceProvider) {
        this(new MavenMetadataClient(sourceProvider), METADATA_URI, MAVEN_BASE, sourceProvider);
    }

    public NeoForgeService(MavenMetadataClient metadataClient, URI metadataUri, String mavenBase) {
        this(metadataClient, metadataUri, mavenBase, DownloadSourceProvider.defaults());
    }

    public NeoForgeService(MavenMetadataClient metadataClient, URI metadataUri, String mavenBase,
                           DownloadSourceProvider sourceProvider) {
        super("NeoForge", metadataClient, metadataUri, mavenBase, sourceProvider);
    }

    private static boolean isLegacy(String gameVersion) {
        return LEGACY_GAME_VERSION.equals(gameVersion);
    }

    private static boolean isUsableLegacyVersion(String version) {
        return !version.contains("-installer");
    }

    private static String normalizeLegacyVersion(String gameVersion, String version) {
        String prefix = gameVersion + "-";
        String normalized = version.startsWith(prefix) ? version.substring(prefix.length()) : version;
        return normalized.startsWith("forge-")
                ? normalized.substring("forge-".length())
                : normalized;
    }

    private static String legacyInstallerVersion(String gameVersion, String version) {
        String forgePrefix = gameVersion + "-forge-";
        if (version.startsWith(forgePrefix)) {
            return gameVersion + "-" + version.substring(forgePrefix.length());
        }
        if (version.startsWith(gameVersion + "-")) {
            return version;
        }
        return gameVersion + "-" + version;
    }

    private static boolean isNeoForgeVersion(String gameVersion, String version) {
        return !version.contains("-installer")
                && gameVersion.equals(minecraftVersionOf(version));
    }

    private static String minecraftVersionOf(String version) {
        try {
            int si1 = version.indexOf('.');
            int si2 = version.indexOf('.', si1 + 1);
            if (si1 < 0 || si2 < 0) {
                return null;
            }

            int major = Integer.parseInt(version.substring(0, si1));
            if (major == 0) {
                return version.substring(si1 + 1, si2);
            }
            if (major >= 26) {
                int si3 = version.indexOf('.', si2 + 1);
                if (si3 < 0) {
                    return null;
                }
                String minecraft = Integer.parseInt(version.substring(si2 + 1, si3)) == 0
                        ? version.substring(0, si2)
                        : version.substring(0, si3);
                int snapshot = version.indexOf('+');
                return snapshot < 0
                        ? minecraft
                        : minecraft + "-" + version.substring(snapshot + 1);
            }

            String minecraft = Integer.parseInt(version.substring(si1 + 1, si2)) == 0
                    ? version.substring(0, si1)
                    : version.substring(0, si2);
            return "1." + minecraft;
        } catch (RuntimeException e) {
            return null;
        }
    }

    @Override
    protected List<NeoForgeVersion> fetchApiVersions(String apiRoot, String gameVersion)
            throws IOException, InterruptedException {
        URI uri = URI.create(apiRoot + "/neoforge/list/" + encodePath(gameVersion));
        JsonArray entries = fetchApiJson(uri);
        List<NeoForgeVersion> result = new ArrayList<>();
        boolean legacy = isLegacy(gameVersion);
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
            result.add(legacyVersion(
                    gameVersion,
                    version,
                    rawVersion,
                    legacy
            ));
        }
        result.sort((left, right) -> VersionOrder.SEMVER.compare(right.version(), left.version()));
        if (result.isEmpty()) {
            throw new IOException("NeoForge 版本列表为空: " + uri);
        }
        return List.copyOf(result);
    }

    @Override
    protected List<NeoForgeVersion> fetchMetadataVersions(String gameVersion)
            throws IOException, InterruptedException {
        boolean legacy = isLegacy(gameVersion);
        URI metadata = legacy ? LEGACY_METADATA_URI : metadataUri;
        List<String> metadataVersions = new ArrayList<>(metadataClient.fetchVersions(
                metadata,
                versions -> versions.stream().anyMatch(version ->
                        legacy ? isUsableLegacyVersion(version) : isNeoForgeVersion(gameVersion, version))
        ));
        List<NeoForgeVersion> result = new ArrayList<>();
        for (String version : metadataVersions) {
            if (legacy ? !isUsableLegacyVersion(version) : !isNeoForgeVersion(gameVersion, version)) {
                continue;
            }
            result.add(legacyVersion(gameVersion, version, version, legacy));
        }
        result.sort((left, right) -> VersionOrder.SEMVER.compare(right.version(), left.version()));
        return List.copyOf(result);
    }

    private NeoForgeVersion legacyVersion(String gameVersion, String version,
                                          String rawVersion, boolean legacy) {
        if (!legacy) {
            return new NeoForgeVersion(
                    gameVersion,
                    version,
                    URI.create(mavenBase + version + "/neoforge-" + version + "-installer.jar")
            );
        }

        String normalized = normalizeLegacyVersion(gameVersion, version);
        String installerVersion = legacyInstallerVersion(gameVersion, rawVersion);
        return new NeoForgeVersion(
                gameVersion,
                normalized,
                URI.create(LEGACY_MAVEN_BASE + installerVersion + "/forge-"
                        + installerVersion + "-installer.jar")
        );
    }
}
