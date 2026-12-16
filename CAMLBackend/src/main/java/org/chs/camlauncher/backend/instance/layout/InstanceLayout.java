package org.chs.camlauncher.backend.instance.layout;

import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.instance.name.InstancePaths;
import org.chs.camlauncher.backend.io.SafePaths;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 实例目录与隔离数据目录的统一入口。
 */
public final class InstanceLayout {
    private final InstancePaths paths;

    private InstanceLayout(InstancePaths paths) {
        this.paths = Objects.requireNonNull(paths, "paths");
    }

    public static InstanceLayout of(Path gameDirectory, String instanceId) {
        return new InstanceLayout(InstancePaths.of(gameDirectory, instanceId));
    }

    public InstancePaths paths() {
        return paths;
    }

    public Path gameDirectory() {
        return paths.gameDirectory();
    }

    public InstanceId instanceId() {
        return paths.instanceId();
    }

    public Path versionDirectory() {
        return paths.versionDirectory();
    }

    public boolean isModpack() {
        return GameDataLayout.isModpack(versionDirectory());
    }

    public VersionIsolationMode effectiveIsolation(VersionIsolationMode configuredMode) {
        return GameDataLayout.effectiveIsolation(versionDirectory(), configuredMode);
    }

    public Path gameDataDirectory(VersionIsolationMode configuredMode) {
        return GameDataLayout.resolveForInstance(gameDirectory(), versionDirectory(), configuredMode);
    }

    public Path contentDirectory(String directoryName, VersionIsolationMode configuredMode) {
        return SafePaths.resolveChild(
                gameDataDirectory(configuredMode), directoryName, "instance content directory");
    }
}
