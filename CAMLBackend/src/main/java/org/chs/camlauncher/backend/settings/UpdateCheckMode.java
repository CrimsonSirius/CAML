package org.chs.camlauncher.backend.settings;

/**
 * 启动器更新检查模式。
 */
public enum UpdateCheckMode {
    AUTO,
    MANUAL;

    public static UpdateCheckMode fromStored(String value) {
        return "manual".equalsIgnoreCase(value == null ? "" : value.trim())
                ? MANUAL
                : AUTO;
    }
}
