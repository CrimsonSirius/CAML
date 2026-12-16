package org.chs.camlauncher.backend.loader.forge;

import org.chs.camlauncher.backend.loader.LoaderVersion;

import java.net.URI;
import java.util.Objects;

/**
 * 某个 Minecraft 版本可用的 Forge 版本。
 */
public record ForgeVersion(String gameVersion, String version, URI installerUri)
        implements LoaderVersion {
    public ForgeVersion {
        Objects.requireNonNull(gameVersion, "gameVersion");
        version = normalizeVersion(gameVersion, Objects.requireNonNull(version, "version"));
        Objects.requireNonNull(installerUri, "installerUri");
    }

    static String normalizeVersion(String gameVersion, String version) {
        String prefix = gameVersion + "-";
        return version.startsWith(prefix) ? version.substring(prefix.length()) : version;
    }

    public String versionId() {
        return gameVersion + "-forge-" + version;
    }
}
