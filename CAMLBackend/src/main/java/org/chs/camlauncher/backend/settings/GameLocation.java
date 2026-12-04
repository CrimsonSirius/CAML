package org.chs.camlauncher.backend.settings;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 一个使用过的游戏位置及其显示名称。
 */
public record GameLocation(String displayName, Path path) {
    public GameLocation {
        Path normalizedPath = Objects.requireNonNull(path, "path")
                .toAbsolutePath()
                .normalize();
        String normalizedDisplayName = displayName == null ? "" : displayName.trim();
        if (normalizedDisplayName.isEmpty()) {
            normalizedDisplayName = defaultName(normalizedPath);
        }
        displayName = normalizedDisplayName;
        path = normalizedPath;
    }

    public static String defaultName(Path path) {
        Path fileName = path == null ? null : path.getFileName();
        return fileName == null ? String.valueOf(path) : fileName.toString();
    }
}
