package org.chs.camlauncher.backend.instance.name;

import org.chs.camlauncher.backend.io.SafePaths;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 版本实例在游戏目录中的标准路径。
 */
public final class InstancePaths {
    private final Path gameDirectory;
    private final InstanceId instanceId;

    private InstancePaths(Path gameDirectory, InstanceId instanceId) {
        this.gameDirectory = Objects.requireNonNull(gameDirectory, "gameDirectory")
                .toAbsolutePath()
                .normalize();
        this.instanceId = Objects.requireNonNull(instanceId, "instanceId");
    }

    public static InstancePaths of(Path gameDirectory, String instanceId) {
        return new InstancePaths(gameDirectory, InstanceId.of(instanceId));
    }

    public static InstancePaths of(Path gameDirectory, InstanceId instanceId) {
        return new InstancePaths(gameDirectory, instanceId);
    }

    public Path gameDirectory() {
        return gameDirectory;
    }

    public InstanceId instanceId() {
        return instanceId;
    }

    public Path versionsDirectory() {
        return gameDirectory.resolve("versions");
    }

    public Path versionDirectory() {
        return SafePaths.resolveChild(versionsDirectory(), instanceId.value(), "version id");
    }

    public Path versionJson() {
        return versionJson(versionDirectory(), instanceId);
    }

    public static Path versionJson(Path versionDirectory, InstanceId instanceId) {
        return SafePaths.resolveChild(
                versionDirectory, instanceId.value() + ".json", "version json");
    }

    public static Path versionJar(Path versionDirectory, String versionId) {
        return SafePaths.resolveChild(versionDirectory, versionId + ".jar", "client jar");
    }

    public Path librariesDirectory() {
        return gameDirectory.resolve("libraries");
    }

    public Path assetsDirectory() {
        return gameDirectory.resolve("assets");
    }
}
