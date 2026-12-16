package org.chs.camlauncher.backend.io;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * ZIP 安全解压：统一路径边界、重复条目、条目数/体积限制与取消检查。
 *
 * <p>解压目标应位于 staging 或临时目录；发布到最终目录仍由 {@link AtomicFiles}
 * 完成原子移动。</p>
 */
public final class SafeArchiveExtractor {
    private SafeArchiveExtractor() {
    }

    public static void extractAll(Path archive, Path outputDirectory,
                                  ArchiveExtractionGuard guard,
                                  DownloadCancellationToken token)
            throws IOException, InterruptedException {
        extract(archive, outputDirectory, guard, token, name -> name);
    }

    public static void extractPrefixes(Path archive, Path outputDirectory,
                                       List<String> prefixes, ArchiveExtractionGuard guard,
                                       DownloadCancellationToken token)
            throws IOException, InterruptedException {
        List<String> normalizedPrefixes = prefixes.stream()
                .map(prefix -> prefix.replace('\\', '/'))
                .toList();
        extract(archive, outputDirectory, guard, token, name -> {
            for (String prefix : normalizedPrefixes) {
                if (name.startsWith(prefix)) {
                    return name.substring(prefix.length());
                }
            }
            return null;
        });
    }

    public static Optional<byte[]> readEntry(Path archive, String entryName,
                                             ArchiveExtractionGuard guard,
                                             DownloadCancellationToken token)
            throws IOException, InterruptedException {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            ZipEntry entry = zip.getEntry(entryName);
            if (entry == null || entry.isDirectory()) {
                return Optional.empty();
            }
            guard.beginEntry();
            try (InputStream input = zip.getInputStream(entry)) {
                return Optional.of(guard.readAll(input, token));
            }
        }
    }

    private static void extract(Path archive, Path outputDirectory,
                                ArchiveExtractionGuard guard, DownloadCancellationToken token,
                                EntryMapper mapper)
            throws IOException, InterruptedException {
        Files.createDirectories(outputDirectory);
        Path root = outputDirectory.toAbsolutePath().normalize();
        Set<Path> extractedFiles = new HashSet<>();
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                token.throwIfCancelled();
                ZipEntry entry = entries.nextElement();
                String normalized = normalizeName(entry.getName());
                if (normalized == null) {
                    continue;
                }
                String relative = normalizeName(mapper.relative(normalized));
                if (relative == null) {
                    continue;
                }
                guard.beginEntry();
                Path target = SafePaths.resolveUnder(root, relative, "archive entry");
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                    continue;
                }
                if (!extractedFiles.add(target)) {
                    throw new IOException("压缩包包含重复条目: " + entry.getName());
                }
                Files.createDirectories(target.getParent());
                try (InputStream input = zip.getInputStream(entry);
                     OutputStream output = Files.newOutputStream(target,
                             StandardOpenOption.CREATE,
                             StandardOpenOption.TRUNCATE_EXISTING,
                             StandardOpenOption.WRITE)) {
                    guard.copy(input, output, token);
                }
            }
        }
    }

    private static String normalizeName(String name) {
        if (name == null) {
            return null;
        }
        String normalized = name.replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        return normalized.isBlank() || ".".equals(normalized) ? null : normalized;
    }

    @FunctionalInterface
    private interface EntryMapper {
        String relative(String normalizedName);
    }
}
