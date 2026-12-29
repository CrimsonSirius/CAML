package org.chs.camlauncher.backend.api;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.instance.content.ContentFileResolver;
import org.chs.camlauncher.backend.instance.install.ModDirectoryLock;
import org.chs.camlauncher.backend.io.AtomicFiles;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

final class ModUpdateTransaction {
    private static final Logger LOGGER = LogManager.getLogger(ModUpdateTransaction.class);

    private ModUpdateTransaction() {
    }

    @FunctionalInterface
    interface ConfiguredDisabled {
        boolean read() throws IOException;
    }

    @FunctionalInterface
    interface StageDownload {
        void write(Path destination) throws IOException, InterruptedException;
    }

    @FunctionalInterface
    interface PersistState {
        void write(boolean disabled) throws IOException;
    }

    private record ModUpdateSource(
            Path path,
            Object fileKey,
            long size,
            boolean disabled,
            String sha256
    ) {
    }

    private record PublishedModFile(
            Path path,
            Object fileKey,
            long size,
            String sha256,
            Path identityLink
    ) {
    }

    private enum FileIdentity {
        MATCH,
        MISMATCH,
        UNKNOWN
    }

    static Path execute(
            Path modsDirectory,
            String oldBase,
            String newBase,
            DownloadCancellationToken token,
            ConfiguredDisabled configuredDisabled,
            StageDownload download,
            PersistState persist
    ) throws IOException, InterruptedException {
        ModUpdateSource source;
        Path target;
        boolean configuredDisabledBefore;
        boolean wasDisabled;
        try (ModDirectoryLock ignored = ModDirectoryLock.acquire(modsDirectory, token)) {
            ContentFileResolver.enabledPath(modsDirectory, oldBase, "mod file");
            ContentFileResolver.disabledPath(modsDirectory, oldBase, "disabled mod file");
            ContentFileResolver.enabledPath(modsDirectory, newBase, "mod file");
            ContentFileResolver.disabledPath(modsDirectory, newBase, "disabled mod file");
            source = resolveUpdateSource(modsDirectory, oldBase);
            validateUpdateTarget(modsDirectory, oldBase, newBase);
            configuredDisabledBefore = configuredDisabled.read();
            wasDisabled = configuredDisabledBefore || source.disabled();
            target = wasDisabled
                    ? ContentFileResolver.disabledPath(modsDirectory, newBase, "disabled mod file")
                    : ContentFileResolver.enabledPath(modsDirectory, newBase, "mod file");
            validateTargetPath(source, target);
            token.throwIfCancelled();
        }
        Path staging = Files.createTempDirectory(modsDirectory, ".caml-mod-update-");
        boolean cleanupStaging = true;
        try {
            Path stagedFile = staging.resolve("download.jar");
            download.write(stagedFile);
            token.throwIfCancelled();
            try (ModDirectoryLock ignored = ModDirectoryLock.acquire(modsDirectory, token)) {
                token.throwIfCancelled();
                boolean configuredDisabledNow = configuredDisabled.read();
                if (configuredDisabledNow != configuredDisabledBefore) {
                    throw new IOException(
                            "Mod 启停状态在下载期间发生变化，请重新尝试更新: "
                                    + modsDirectory.resolve(oldBase));
                }
                ModUpdateSource confirmed = verifyUpdateSourceUnchanged(
                        modsDirectory, oldBase, newBase, target, source);
                Path backup = backupUpdateSource(confirmed, staging.resolve("backup"));
                token.throwIfCancelled();
                verifyUpdateBackup(backup, source);
                PublishedModFile published = capturePublishedModFile(stagedFile);
                token.throwIfCancelled();
                boolean inPlaceReplace = target.equals(confirmed.path());
                confirmed = verifyUpdateSourceUnchanged(
                        modsDirectory, oldBase, newBase, target, source);
                token.throwIfCancelled();

                boolean targetPublished = false;
                boolean sourceDeleted = false;
                try {
                    if (inPlaceReplace) {
                        AtomicFiles.replace(stagedFile, target);
                        targetPublished = true;
                        published = confirmPublishedTarget(target, published);
                    } else {
                        AtomicFiles.createOnly(stagedFile, target);
                        targetPublished = true;
                        published = confirmPublishedTarget(target, published);
                        Files.delete(confirmed.path());
                        sourceDeleted = true;
                    }
                    persist.write(wasDisabled);
                } catch (IOException | RuntimeException | Error e) {
                    cleanupStaging = false;
                    try {
                        cleanupStaging = rollbackModUpdate(
                                confirmed, backup, target, inPlaceReplace, targetPublished,
                                sourceDeleted, published, e);
                    } catch (IOException | RuntimeException | Error rollbackFailure) {
                        suppressDistinct(e, rollbackFailure);
                    }
                    throw e;
                }
            }

            return target;
        } finally {
            if (cleanupStaging) {
                deleteRecursivelyQuietly(staging);
            } else {
                LOGGER.warn("Mod 更新回滚未完成，保留 staging 以便人工恢复: {}，未恢复目标: {}",
                        staging, target);
            }
        }
    }

    private static boolean matchesModVariant(String fileName, String baseName) {
        if (fileName.equals(baseName)) {
            return true;
        }
        return ContentFileResolver.isDisabled(fileName)
                && ContentFileResolver.baseName(fileName).equals(baseName);
    }

    private static List<Path> findRelatedModEntries(Path modsDirectory, String baseName)
            throws IOException {
        if (!Files.exists(modsDirectory, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        BasicFileAttributes directoryAttributes = Files.readAttributes(
                modsDirectory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (directoryAttributes.isSymbolicLink() || !directoryAttributes.isDirectory()) {
            throw new IOException("Mod 更新目录不是普通目录: " + modsDirectory);
        }
        List<Path> matches = new ArrayList<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(modsDirectory)) {
            for (Path entry : entries) {
                Path name = entry.getFileName();
                if (name == null) {
                    throw new IOException("Mod 目录条目无法识别");
                }
                String text = name.toString();
                if (!matchesModVariant(text, baseName)) {
                    continue;
                }
                requireLosslessFileName(name, modsDirectory);
                matches.add(entry);
            }
        }
        matches.sort(Comparator.comparing(path -> path.getFileName().toString()));
        return List.copyOf(matches);
    }

    private static void requireLosslessFileName(Path name, Path modsDirectory)
            throws IOException {
        String text = name.toString();
        try {
            Path roundTrip = name.getFileSystem().getPath(text);
            if (!roundTrip.equals(name)
                    || !roundTrip.toString().equals(text)) {
                throw new IOException(
                        "Mod 目录包含无法可靠识别的同名条目: " + modsDirectory);
            }
        } catch (InvalidPathException e) {
            throw new IOException("Mod 文件名无法无损转换: " + text, e);
        }
    }

    private static BasicFileAttributes requireRegularFileAttributes(Path path, String label)
            throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(
                path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attributes.isSymbolicLink()) {
            throw new IOException(label + "是符号链接: " + path);
        }
        if (!attributes.isRegularFile()) {
            throw new IOException(label + "不是普通文件: " + path);
        }
        return attributes;
    }

    private static void requireRegularFile(Path path, String label) throws IOException {
        requireRegularFileAttributes(path, label);
    }

    private static FileIdentity compareFileIdentity(Object expected, Object actual) {
        if (expected == null || actual == null) {
            return FileIdentity.UNKNOWN;
        }
        return expected.equals(actual) ? FileIdentity.MATCH : FileIdentity.MISMATCH;
    }

    private static boolean sourceIdentityChanged(Object expected, Object current) {
        if (expected == null && current == null) {
            return false;
        }
        if (expected == null || current == null) {
            return true;
        }
        return !expected.equals(current);
    }

    private static ModUpdateSource resolveUpdateSource(Path modsDirectory, String oldBase)
            throws IOException {
        List<Path> matches = findRelatedModEntries(modsDirectory, oldBase);
        if (matches.isEmpty()) {
            throw new IOException("Mod 更新源不存在: " + modsDirectory.resolve(oldBase));
        }
        if (matches.size() > 1) {
            throw new IOException("Mod 更新源存在多个冲突文件: " + matches);
        }
        Path source = matches.getFirst();
        BasicFileAttributes before = requireRegularFileAttributes(source, "Mod 更新源");
        String sha256 = HashVerifier.sha256(source);
        BasicFileAttributes after = requireRegularFileAttributes(source, "Mod 更新源");
        if (before.size() != after.size()
                || sourceIdentityChanged(before.fileKey(), after.fileKey())) {
            throw new IOException("Mod 更新源在读取期间发生变化: " + source);
        }
        boolean disabled = !source.getFileName().toString().equals(oldBase);
        return new ModUpdateSource(
                source, before.fileKey(), before.size(), disabled, sha256);
    }

    private static void validateUpdateTarget(Path modsDirectory, String oldBase, String newBase)
            throws IOException {
        if (oldBase.equals(newBase)) {
            return;
        }
        List<Path> targetEntries = findRelatedModEntries(modsDirectory, newBase);
        if (!targetEntries.isEmpty()) {
            throw new IOException("Mod 更新目标已存在: " + targetEntries.getFirst());
        }
    }

    private static void validateTargetPath(ModUpdateSource source, Path target) throws IOException {
        String sourceName = source.path().getFileName().toString();
        String targetName = target.getFileName().toString();
        if (source.path().equals(target) && sourceName.equals(targetName)) {
            return;
        }
        if (source.path().equals(target)) {
            throw new IOException("Mod 更新目标与源文件存在无法可靠判定的大小写别名: " + target);
        }
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSameFile(source.path(), target)) {
                throw new IOException("Mod 更新目标与源文件存在无法可靠判定的大小写别名: " + target);
            }
            throw new IOException("Mod 更新目标已存在: " + target);
        }
    }

    private static ModUpdateSource verifyUpdateSourceUnchanged(
            Path modsDirectory, String oldBase, String newBase, Path target,
            ModUpdateSource expected) throws IOException {
        ModUpdateSource current = resolveUpdateSource(modsDirectory, oldBase);
        validateUpdateTarget(modsDirectory, oldBase, newBase);
        validateTargetPath(current, target);
        if (!current.path().equals(expected.path())
                || current.size() != expected.size()
                || current.disabled() != expected.disabled()
                || !current.sha256().equals(expected.sha256())
                || sourceIdentityChanged(expected.fileKey(), current.fileKey())) {
            throw new IOException("Mod 更新源在更新期间发生变化: " + expected.path());
        }
        return current;
    }

    private static Path backupUpdateSource(ModUpdateSource source, Path backupDirectory)
            throws IOException {
        Files.createDirectories(backupDirectory);
        Path backup = backupDirectory.resolve(source.path().getFileName().toString());
        Files.copy(source.path(), backup, LinkOption.NOFOLLOW_LINKS,
                StandardCopyOption.REPLACE_EXISTING);
        return backup;
    }

    private static void verifyUpdateBackup(Path backup, ModUpdateSource expected) throws IOException {
        requireRegularFile(backup, "Mod 更新备份");
        if (!HashVerifier.sha256(backup).equals(expected.sha256())) {
            throw new IOException("Mod 更新备份内容与源文件不一致: " + backup);
        }
    }

    private static PublishedModFile capturePublishedModFile(Path file) throws IOException {
        BasicFileAttributes before = requireRegularFileAttributes(file, "Mod 下载结果");
        String sha256 = HashVerifier.sha256(file);
        BasicFileAttributes after = requireRegularFileAttributes(file, "Mod 下载结果");
        if (before.size() != after.size()
                || sourceIdentityChanged(before.fileKey(), after.fileKey())) {
            throw new IOException("Mod 下载结果在读取期间发生变化: " + file);
        }
        Path identityLink = before.fileKey() == null ? createIdentityLink(file) : null;
        return new PublishedModFile(
                file, before.fileKey(), before.size(), sha256, identityLink);
    }

    private static Path createIdentityLink(Path file) throws IOException {
        Path identityLink = file.resolveSibling("download.identity");
        try {
            Files.createLink(identityLink, file);
        } catch (UnsupportedOperationException e) {
            LOGGER.warn("文件系统不支持硬链接，Mod 更新回滚将采用保守身份校验: {}", file);
            return null;
        } catch (FileSystemException e) {
            if (isHardLinkUnsupported(e)) {
                LOGGER.warn("文件系统不支持硬链接，Mod 更新回滚将采用保守身份校验: {}", file, e);
                return null;
            }
            throw e;
        }
        requireRegularFileAttributes(identityLink, "Mod 更新身份链接");
        if (!Files.isSameFile(file, identityLink)) {
            throw new IOException("Mod 更新身份链接未指向下载结果: " + identityLink);
        }
        return identityLink;
    }

    static boolean isHardLinkUnsupported(FileSystemException failure) {
        if (failure.getClass() != FileSystemException.class) {
            return false;
        }
        String reason = failure.getReason();
        if (reason == null || reason.isBlank()) {
            return false;
        }
        return switch (reason.strip().toLowerCase(Locale.ROOT)) {
            case "operation not supported",
                 "not supported",
                 "function not implemented",
                 "the request is not supported.",
                 "incorrect function.",
                 "invalid function." -> true;
            default -> false;
        };
    }

    private static void requireHardLinkIdentity(Path identityLink, Path target) throws IOException {
        requireRegularFileAttributes(identityLink, "Mod 更新身份链接");
        if (!Files.isSameFile(identityLink, target)) {
            throw new IOException("Mod 更新发布文件身份与身份链接不一致: " + target);
        }
    }

    private static PublishedModFile confirmPublishedTarget(Path target, PublishedModFile published)
            throws IOException {
        BasicFileAttributes attributes = requireRegularFileAttributes(target, "Mod 更新发布文件");
        if (attributes.size() != published.size()) {
            throw new IOException("Mod 更新发布文件大小发生变化: " + target);
        }
        if (published.fileKey() != null) {
            FileIdentity identity = compareFileIdentity(published.fileKey(), attributes.fileKey());
            if (identity != FileIdentity.MATCH) {
                throw new IOException("Mod 更新发布文件身份无法确认: " + target);
            }
        } else if (published.identityLink() != null) {
            requireHardLinkIdentity(published.identityLink(), target);
        }
        return new PublishedModFile(
                target, published.fileKey(), attributes.size(), published.sha256(),
                published.identityLink());
    }

    private static void requirePublishedFileOwnership(Path file, PublishedModFile published)
            throws IOException {
        BasicFileAttributes attributes = requireRegularFileAttributes(file, "Mod 更新发布文件");
        if (attributes.size() != published.size()) {
            throw new IOException("Mod 更新发布文件大小已变化: " + file);
        }
        if (published.fileKey() != null) {
            FileIdentity identity = compareFileIdentity(published.fileKey(), attributes.fileKey());
            if (identity == FileIdentity.MISMATCH) {
                throw new IOException("Mod 更新发布文件身份已变化: " + file);
            }
            if (identity == FileIdentity.UNKNOWN) {
                throw new IOException("无法可靠确认 Mod 更新发布文件身份: " + file);
            }
        } else if (published.identityLink() != null) {
            requireHardLinkIdentity(published.identityLink(), file);
        } else {
            throw new IOException("无法可靠确认 Mod 更新发布文件身份: " + file);
        }
        if (!HashVerifier.sha256(file).equals(published.sha256())) {
            throw new IOException("Mod 更新发布文件内容已变化: " + file);
        }
    }

    private static boolean rollbackModUpdate(
            ModUpdateSource source,
            Path backup,
            Path target,
            boolean inPlaceReplace,
            boolean targetPublished,
            boolean sourceDeleted,
            PublishedModFile published,
            Throwable failure
    ) throws IOException {
        if (!targetPublished) {
            return true;
        }
        if (inPlaceReplace) {
            return restoreInPlaceTarget(target, backup, published, failure);
        }
        if (sourceDeleted) {
            if (existsNoFollow(source.path())) {
                suppressDistinct(failure, new IOException(
                        "回滚旧源位置已被其他文件占用: " + source.path()));
                return false;
            }
            try {
                AtomicFiles.createOnly(backup, source.path());
            } catch (IOException | RuntimeException e) {
                suppressDistinct(failure, e);
                return false;
            }
        }
        return removePublishedTarget(target, published, failure);
    }

    private static boolean restoreInPlaceTarget(
            Path target, Path backup, PublishedModFile published, Throwable failure) {
        try {
            if (!existsNoFollow(target)) {
                AtomicFiles.createOnly(backup, target);
                return true;
            }
            requirePublishedFileOwnership(target, published);
            AtomicFiles.replace(backup, target);
            return true;
        } catch (IOException | RuntimeException e) {
            suppressDistinct(failure, e);
            return false;
        }
    }

    private static boolean removePublishedTarget(
            Path target, PublishedModFile published, Throwable failure) {
        try {
            if (!existsNoFollow(target)) {
                return true;
            }
            requirePublishedFileOwnership(target, published);
            Files.delete(target);
            return true;
        } catch (IOException | RuntimeException e) {
            suppressDistinct(failure, e);
            return false;
        }
    }

    private static boolean existsNoFollow(Path path) throws IOException {
        try {
            Files.readAttributes(
                    path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return true;
        } catch (NoSuchFileException e) {
            return false;
        }
    }

    private static void suppressDistinct(Throwable primary, Throwable secondary) {
        if (secondary == null || primary == null || primary == secondary) {
            return;
        }
        for (Throwable suppressed : primary.getSuppressed()) {
            if (suppressed == secondary) {
                return;
            }
        }
        primary.addSuppressed(secondary);
    }

    private static void deleteRecursivelyQuietly(Path root) {
        if (root == null) {
            return;
        }
        try {
            if (!existsNoFollow(root)) {
                return;
            }
            try (Stream<Path> paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException | RuntimeException ignored) {
                        // 不影响已经提交的更新结果。
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("无法清理 Mod 更新临时目录: {}", root, e);
        }
    }
}
