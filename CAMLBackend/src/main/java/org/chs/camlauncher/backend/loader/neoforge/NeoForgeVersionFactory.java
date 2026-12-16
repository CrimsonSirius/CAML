package org.chs.camlauncher.backend.loader.neoforge;

import java.net.URI;
import java.util.Objects;

/**
 * 统一 NeoForge 版本号规范化与安装器 Maven 坐标构建。
 */
public final class NeoForgeVersionFactory {
    public static final String DEFAULT_MAVEN_BASE =
            "https://maven.neoforged.net/releases/net/neoforged/neoforge/";
    public static final String LEGACY_MAVEN_BASE =
            "https://maven.neoforged.net/releases/net/neoforged/forge/";
    private static final String LEGACY_GAME_VERSION = "1.20.1";

    private final String mavenBase;

    public NeoForgeVersionFactory() {
        this(DEFAULT_MAVEN_BASE);
    }

    public NeoForgeVersionFactory(String mavenBase) {
        String normalized = Objects.requireNonNull(mavenBase, "mavenBase");
        this.mavenBase = normalized.endsWith("/") ? normalized : normalized + "/";
    }

    public static boolean isLegacy(String gameVersion) {
        return LEGACY_GAME_VERSION.equals(gameVersion);
    }

    public static boolean matchesMetadataVersion(String gameVersion, String version) {
        if (version.contains("-installer")) {
            return false;
        }
        return isLegacy(gameVersion) || gameVersion.equals(minecraftVersionOf(version));
    }

    public NeoForgeVersion create(String gameVersion, String version) {
        return create(gameVersion, version, version);
    }

    public NeoForgeVersion create(String gameVersion, String version, String rawVersion) {
        Objects.requireNonNull(gameVersion, "gameVersion");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(rawVersion, "rawVersion");
        if (!isLegacy(gameVersion)) {
            return new NeoForgeVersion(gameVersion, version,
                    URI.create(mavenBase + version + "/neoforge-" + version + "-installer.jar"));
        }
        String normalized = normalizeLegacyVersion(gameVersion, version);
        String installerVersion = legacyInstallerVersion(gameVersion, rawVersion);
        return new NeoForgeVersion(gameVersion, normalized,
                URI.create(LEGACY_MAVEN_BASE + installerVersion + "/forge-"
                        + installerVersion + "-installer.jar"));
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
}
