package org.chs.camlauncher.backend.download.source;

/**
 * 下载源模式。
 */
public enum DownloadSourceMode {
    MIRROR,
    OFFICIAL,
    CUSTOM;

    public static DownloadSourceMode fromStored(String value) {
        if (value == null) {
            return OFFICIAL;
        }
        return switch (value.trim().toLowerCase()) {
            case "mirror" -> MIRROR;
            case "official" -> OFFICIAL;
            case "custom" -> CUSTOM;
            default -> OFFICIAL;
        };
    }

    public String storedName() {
        return name().toLowerCase();
    }
}
