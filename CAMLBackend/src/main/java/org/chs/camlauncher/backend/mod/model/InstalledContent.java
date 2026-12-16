package org.chs.camlauncher.backend.mod.model;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 已经展开并发布为目录的内容（地图世界目录或整合包实例目录）。
 */
public record InstalledContent(Path path, ModFile file) implements ModDownloadResult {
    public InstalledContent {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(file, "file");
    }
}
