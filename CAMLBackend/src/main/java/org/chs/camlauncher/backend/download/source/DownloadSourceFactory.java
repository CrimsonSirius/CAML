package org.chs.camlauncher.backend.download.source;

import java.net.URI;
import java.util.List;

/**
 * 根据设置创建按优先级排列的下载源。
 */
public final class DownloadSourceFactory {
    private static final MirrorDownloadSource BMCLAPI_MIRROR =
            new MirrorDownloadSource(MirrorDownloadSource.BMCLAPI_ROOT);

    private DownloadSourceFactory() {
    }

    public static List<DownloadSource> create(DownloadSourceMode mode, String customApi) {
        List<DownloadSource> officialFirst = List.of(
                OfficialDownloadSource.INSTANCE,
                BMCLAPI_MIRROR
        );
        return switch (mode) {
            case OFFICIAL -> officialFirst;
            case MIRROR -> List.of(BMCLAPI_MIRROR, OfficialDownloadSource.INSTANCE);
            case CUSTOM -> customApi != null && isValidCustomApi(customApi)
                    ? List.of(new MirrorDownloadSource(customApi), OfficialDownloadSource.INSTANCE)
                    : officialFirst;
        };
    }

    public static boolean isValidCustomApi(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(value.trim());
            return ("http".equalsIgnoreCase(uri.getScheme())
                    || "https".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null
                    && !uri.getHost().isBlank();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
