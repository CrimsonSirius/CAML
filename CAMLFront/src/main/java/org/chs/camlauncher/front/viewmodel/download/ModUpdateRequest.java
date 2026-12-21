package org.chs.camlauncher.front.viewmodel.download;

import org.chs.camlauncher.backend.mod.model.ModFile;

import java.util.Objects;

/**
 * 一次 Mod 更新的不可变提交请求。
 */
public record ModUpdateRequest(
        ContentInstallTarget target,
        String currentFileName,
        ModFile latestFile
) {
    public ModUpdateRequest {
        target = Objects.requireNonNull(target, "target");
        currentFileName = Objects.requireNonNull(currentFileName, "currentFileName");
        if (currentFileName.isBlank()) {
            throw new IllegalArgumentException("currentFileName must not be blank");
        }
        latestFile = Objects.requireNonNull(latestFile, "latestFile");
    }
}
