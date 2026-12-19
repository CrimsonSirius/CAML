package org.chs.camlauncher.backend.metadata;

import org.chs.camlauncher.backend.download.source.DownloadSourceFactory;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * 按下载来源隔离版本清单磁盘缓存，避免相互覆盖。
 */
public final class ManifestCachePaths {
    private static final String FILE_NAME = "version_manifest_v2.json";

    private ManifestCachePaths() {
    }

    public static Path forSource(Path legacyFile, DownloadSourceSnapshot sources) {
        Path normalized = Objects.requireNonNull(legacyFile, "legacyFile")
                .toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent == null) {
            parent = normalized;
        }
        return parent.resolve("manifests")
                .resolve(sourceDirectory(sources))
                .resolve(FILE_NAME);
    }

    private static String sourceDirectory(DownloadSourceSnapshot sources) {
        if (sources == null || sources.mode() == DownloadSourceMode.OFFICIAL) {
            return "official";
        }
        if (sources.mode() == DownloadSourceMode.MIRROR) {
            return "mirror";
        }
        if (sources.mode() == DownloadSourceMode.CUSTOM
                && DownloadSourceFactory.isValidCustomApi(sources.customApi())) {
            String normalized = DownloadSourceFactory.normalizeCustomApi(sources.customApi());
            return "custom-" + sha256Hex(normalized);
        }
        return "official";
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
