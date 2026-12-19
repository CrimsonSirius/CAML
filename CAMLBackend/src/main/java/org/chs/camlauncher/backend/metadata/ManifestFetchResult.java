package org.chs.camlauncher.backend.metadata;

import org.chs.camlauncher.backend.metadata.model.VersionManifest;

import java.util.Objects;

/**
 * 版本清单获取结果及其来源。
 */
public record ManifestFetchResult(VersionManifest manifest, Origin origin) {
    public ManifestFetchResult {
        Objects.requireNonNull(manifest, "manifest");
        Objects.requireNonNull(origin, "origin");
    }

    public enum Origin {
        NETWORK,
        SOURCE_CACHE,
        LEGACY_CACHE
    }
}
