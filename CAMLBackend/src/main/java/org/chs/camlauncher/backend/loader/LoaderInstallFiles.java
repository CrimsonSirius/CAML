package org.chs.camlauncher.backend.loader;

import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.io.AtomicFiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.stream.Stream;

/**
 * loader 安装使用的 staging、目录复制和原子移动工具。
 */
public final class LoaderInstallFiles {
    private LoaderInstallFiles() {
    }

    public static void prepareStaging(Path staging, String gameVersion, InstalledVersion base)
            throws IOException {
        Path stagedVersionDirectory = staging.resolve("versions").resolve(gameVersion);
        Files.createDirectories(stagedVersionDirectory);
        Files.copy(base.versionJson(),
                stagedVersionDirectory.resolve(gameVersion + ".json"),
                StandardCopyOption.REPLACE_EXISTING);
        if (Files.isRegularFile(base.clientJar())) {
            Files.copy(base.clientJar(),
                    stagedVersionDirectory.resolve(gameVersion + ".jar"),
                    StandardCopyOption.REPLACE_EXISTING);
        }
        Files.writeString(
                staging.resolve("launcher_profiles.json"),
                "{\"profiles\":{},\"settings\":{}}\n",
                StandardCharsets.UTF_8
        );
    }

    public static void copyTree(Path source, Path target) throws IOException {
        Path sourceRoot = source.toAbsolutePath().normalize();
        try (Stream<Path> paths = Files.walk(sourceRoot)) {
            for (Path path : paths.toList()) {
                Path destination = target.resolve(sourceRoot.relativize(path)).normalize();
                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination);
                } else if (Files.isRegularFile(path)) {
                    Files.createDirectories(destination.getParent());
                    Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    public static void moveVersionDirectory(
            Path source,
            Path target,
            String installedVersionId,
            String instanceId
    ) throws IOException {
        Files.createDirectories(target.getParent());
        AtomicFiles.createOnly(source, target);

        if (!installedVersionId.equals(instanceId)) {
            Path json = target.resolve(installedVersionId + ".json");
            if (!Files.isRegularFile(json)) {
                throw new IOException("安装器生成的版本 JSON 不存在: " + json);
            }
            AtomicFiles.replace(json, target.resolve(instanceId + ".json"));

            Path jar = target.resolve(installedVersionId + ".jar");
            if (Files.isRegularFile(jar)) {
                AtomicFiles.replace(jar, target.resolve(instanceId + ".jar"));
            }
        }
    }

    public static void moveFile(Path source, Path target) throws IOException {
        AtomicFiles.replace(source, target);
    }

    public static void deleteRecursively(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted((left, right) -> right.compareTo(left)).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException ignored) {
        }
    }
}
