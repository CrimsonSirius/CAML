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

    /**
     * 规范化自定义 API 地址：去除空白，合法 HTTP(S) 地址去掉一个末尾斜杠。
     * 非法地址只做 trim，保留配置值与回退模式的区别。
     */
    public static String normalizeCustomApi(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (isValidCustomApi(trimmed) && trimmed.endsWith("/")) {
            return trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
