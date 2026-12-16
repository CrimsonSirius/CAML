package org.chs.camlauncher.backend.mod.model;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 直接下载到目标位置的单个文件（Mod、光影、资源包或更新 staging 文件）。
 */
public record DownloadedFile(Path path, ModFile file) implements ModDownloadResult {
    public DownloadedFile {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(file, "file");
    }
}
