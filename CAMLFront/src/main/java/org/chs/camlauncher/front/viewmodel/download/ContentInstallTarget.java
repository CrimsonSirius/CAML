package org.chs.camlauncher.front.viewmodel.download;

import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 一次内容安装提交时捕获的不可变目标。
 */
public record ContentInstallTarget(
        Path gameDirectory,
        String instanceId,
        VersionIsolationMode isolationMode
) {
    public ContentInstallTarget {
        gameDirectory = Objects.requireNonNull(gameDirectory, "gameDirectory")
                .toAbsolutePath()
                .normalize();
        instanceId = Objects.requireNonNull(instanceId, "instanceId").trim();
        if (instanceId.isBlank()) {
            throw new IllegalArgumentException("instanceId must not be blank");
        }
        isolationMode = Objects.requireNonNull(isolationMode, "isolationMode");
    }
}
