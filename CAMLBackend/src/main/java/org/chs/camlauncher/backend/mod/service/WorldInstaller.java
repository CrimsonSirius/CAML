package org.chs.camlauncher.backend.mod.service;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.io.ArchiveExtractionGuard;
import org.chs.camlauncher.backend.io.AtomicFiles;
import org.chs.camlauncher.backend.io.SafeArchiveExtractor;
import org.chs.camlauncher.backend.io.SafePaths;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * 将地图 ZIP 解压为 Minecraft 世界目录，并安装到实例的 saves 目录。
 */
final class WorldInstaller {
    private final ArchiveExtractionGuard extractionGuard;

    WorldInstaller() {
        this(new ArchiveExtractionGuard());
    }

    WorldInstaller(ArchiveExtractionGuard extractionGuard) {
        this.extractionGuard = extractionGuard;
    }

    private static Path findWorldRoot(Path temporary) throws IOException {
        if (Files.isRegularFile(temporary.resolve("level.dat"))) {
            return temporary;
        }
        try (Stream<Path> children = Files.list(temporary)) {
            List<Path> candidates = children
                    .filter(Files::isDirectory)
                    .filter(path -> Files.isRegularFile(path.resolve("level.dat")))
                    .toList();
            return candidates.size() == 1 ? candidates.getFirst() : null;
        }
    }

    private static Path uniqueTarget(Path savesDirectory, String name) {
        String candidate = name;
        int suffix = 2;
        while (true) {
            Path target = SafePaths.resolveChild(savesDirectory, candidate, "world name");
            if (!Files.exists(target)) {
                return target;
            }
            candidate = name + " (" + suffix++ + ")";
        }
    }

    private static String baseName(String fileName) {
        String name = fileName == null ? "" : fileName;
        int separator = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (separator >= 0) {
            name = name.substring(separator + 1);
        }
        int extension = name.lastIndexOf('.');
        if (extension > 0) {
            name = name.substring(0, extension);
        }
        return name;
    }

    private static String sanitize(String name) {
        String cleaned = name == null ? "" : name
                .replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_")
                .trim()
                .replaceAll("[. ]+$", "");
        return cleaned.isBlank() ? "world" : cleaned;
    }

    private static BackendException invalidArchive(String displayName) {
        return new BackendException(BackendError.of("mod.error.worldArchiveInvalid", displayName));
    }

    private static BackendException invalidArchive(String displayName, Throwable cause) {
        return new BackendException(
                BackendError.of("mod.error.worldArchiveInvalid", displayName), cause);
    }

    private static void deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 临时目录清理失败不覆盖安装结果。
                }
            });
        } catch (IOException ignored) {
            // 临时目录清理失败不覆盖安装结果。
        }
    }

    Path install(Path archive, Path savesDirectory, String fallbackName,
                 DownloadCancellationToken token) throws IOException, InterruptedException {
        Objects.requireNonNull(token, "token");
        token.throwIfCancelled();
        Files.createDirectories(savesDirectory);
        Path temporary = Files.createTempDirectory(savesDirectory, ".caml-world-");
        String displayName = fallbackName == null || fallbackName.isBlank() ? "world" : fallbackName;
        try {
            try {
                SafeArchiveExtractor.extractAll(archive, temporary, extractionGuard, token);
            } catch (IOException | RuntimeException e) {
                throw invalidArchive(displayName, e);
            }
            token.throwIfCancelled();
            Path worldRoot = findWorldRoot(temporary);
            if (worldRoot == null) {
                throw invalidArchive(displayName);
            }
            String name = worldRoot.equals(temporary)
                    ? sanitize(baseName(fallbackName))
                    : sanitize(worldRoot.getFileName().toString());
            Path target = uniqueTarget(savesDirectory, name);
            token.throwIfCancelled();
            AtomicFiles.createOnly(worldRoot, target);
            return target;
        } finally {
            deleteRecursively(temporary);
        }
    }
}
