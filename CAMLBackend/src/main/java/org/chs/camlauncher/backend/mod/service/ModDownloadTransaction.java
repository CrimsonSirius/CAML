package org.chs.camlauncher.backend.mod.service;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadIntegrity;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.instance.content.ContentFileResolver;
import org.chs.camlauncher.backend.instance.install.ModDirectoryLock;
import org.chs.camlauncher.backend.io.AtomicFiles;
import org.chs.camlauncher.backend.io.SafePaths;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 普通 Mod 下载的独立暂存事务：预检、无目录锁下载、目录锁下复核并发布。
 */
final class ModDownloadTransaction {
    private static final Logger LOGGER = LogManager.getLogger(ModDownloadTransaction.class);
    private static final String STAGING_PREFIX = ".caml-mod-download-";
    private static final String STAGED_FILE_NAME = "download.jar";
    private static final String IDENTITY_LINK_NAME = "target-identity";
    private static final List<String> OWNED_STAGING_ENTRIES = List.of(
            STAGED_FILE_NAME,
            STAGED_FILE_NAME + ".part",
            STAGED_FILE_NAME + ".part.json",
            IDENTITY_LINK_NAME
    );

    private ModDownloadTransaction() {
    }

    @FunctionalInterface
    interface StageDownload {
        void write(Path destination) throws IOException, InterruptedException;
    }

    private enum TargetState {
        ABSENT,
        PRESENT
    }

    private record TargetSnapshot(
            TargetState state,
            Path path,
            Object fileKey,
            long size,
            String sha256,
            Path identityLink
    ) {
        static TargetSnapshot absent(Path path) {
            return new TargetSnapshot(TargetState.ABSENT, path, null, 0, null, null);
        }

        static TargetSnapshot present(Path path, Object fileKey, long size, String sha256) {
            return new TargetSnapshot(TargetState.PRESENT, path, fileKey, size, sha256, null);
        }

        TargetSnapshot withIdentityLink(Path link) {
            return new TargetSnapshot(state, path, fileKey, size, sha256, link);
        }
    }

    private record StagingDirectory(Path path, Object fileKey) {
    }

    private record DownloadPlan(StagingDirectory staging, TargetSnapshot snapshot) {
    }

    private record CacheHit(long total) {
    }

    static Path execute(
            Path modsDirectory,
            Path destination,
            String fileName,
            String label,
            DownloadIntegrity integrity,
            long expectedSize,
            DownloadListener listener,
            DownloadCancellationToken token,
            StageDownload download
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(modsDirectory, "modsDirectory");
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(fileName, "fileName");
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(integrity, "integrity");
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(download, "download");
        DownloadListener progressListener = listener == null ? DownloadListener.NONE : listener;
        if (!integrity.hasAny()) {
            throw new IOException("Mod 下载缺少有效完整性哈希: " + label);
        }
        if (ContentFileResolver.isDisabled(fileName)) {
            throw new IOException("普通 Mod 下载不允许文件名带禁用后缀: " + fileName);
        }
        Path normalizedMods = modsDirectory.toAbsolutePath().normalize();
        Path expectedDestination = SafePaths.resolveChild(normalizedMods, fileName, "mod file");
        if (!expectedDestination.equals(destination.toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("Mod 目标路径与文件名不匹配: " + destination);
        }
        token.throwIfCancelled();

        StagingDirectory staging = null;
        boolean published = false;
        Throwable failure = null;
        try {
            CacheHit cacheHit = null;
            TargetSnapshot snapshot;
            try (ModDirectoryLock ignored = ModDirectoryLock.acquire(normalizedMods, token)) {
                token.throwIfCancelled();
                snapshot = inspectTarget(normalizedMods, expectedDestination, fileName, true);
                if (snapshot.state() == TargetState.PRESENT
                        && isCacheHit(snapshot, integrity, expectedSize)) {
                    long total = expectedSize > 0 ? expectedSize : snapshot.size();
                    cacheHit = new CacheHit(total);
                } else {
                    DownloadPlan plan = prepareStaging(normalizedMods, snapshot);
                    staging = plan.staging();
                    snapshot = plan.snapshot();
                }
            }
            if (cacheHit != null) {
                progressListener.onProgress(new DownloadListener.DownloadProgress(
                        label, cacheHit.total(), cacheHit.total()));
                return expectedDestination;
            }

            Path stagedFile = staging.path().resolve(STAGED_FILE_NAME);
            token.throwIfCancelled();
            download.write(stagedFile);
            token.throwIfCancelled();

            token.throwIfCancelled();
            try (ModDirectoryLock ignored = ModDirectoryLock.acquire(normalizedMods, token)) {
                token.throwIfCancelled();
                TargetSnapshot current = inspectTarget(
                        normalizedMods, expectedDestination, fileName, false);
                verifySnapshotUnchanged(snapshot, current, expectedDestination);
                verifyStagedFile(stagedFile, integrity, expectedSize);
                verifyFinalTargetIdentity(snapshot, expectedDestination);
                token.throwIfCancelled();
                if (snapshot.state() == TargetState.ABSENT) {
                    publishCreateOnly(stagedFile, expectedDestination);
                } else {
                    AtomicFiles.replace(stagedFile, expectedDestination);
                }
                published = true;
            }
            return expectedDestination;
        } catch (IOException | InterruptedException | RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (staging != null) {
                cleanupStaging(staging, failure, published);
            }
        }
    }

    private static DownloadPlan prepareStaging(Path modsDirectory, TargetSnapshot snapshot)
            throws IOException {
        ensureModsDirectory(modsDirectory);
        Path stagingPath = Files.createTempDirectory(modsDirectory, STAGING_PREFIX);
        StagingDirectory staging;
        try {
            staging = new StagingDirectory(stagingPath, readDirectoryFileKey(stagingPath));
        } catch (IOException | RuntimeException | Error failure) {
            LOGGER.warn("无法确认新建下载暂存目录身份，保守保留: {}", stagingPath, failure);
            throw failure;
        }
        try {
            TargetSnapshot frozen = snapshot;
            if (frozen.state() == TargetState.PRESENT && frozen.fileKey() == null) {
                Path identityLink = stagingPath.resolve(IDENTITY_LINK_NAME);
                createIdentityLink(identityLink, frozen.path());
                frozen = frozen.withIdentityLink(identityLink);
            }
            return new DownloadPlan(staging, frozen);
        } catch (IOException | RuntimeException | Error failure) {
            cleanupStaging(staging, failure, false);
            throw failure;
        }
    }

    private static TargetSnapshot inspectTarget(
            Path modsDirectory,
            Path destination,
            String fileName,
            boolean allowMissingDirectory
    ) throws IOException {
        BasicFileAttributes directoryAttributes;
        try {
            directoryAttributes = Files.readAttributes(
                    modsDirectory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            if (allowMissingDirectory) {
                return TargetSnapshot.absent(destination);
            }
            throw new IOException("Mod 目录在下载期间不存在: " + modsDirectory, missing);
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法读取 Mod 目录属性: " + modsDirectory, failure);
        }
        if (directoryAttributes.isSymbolicLink()) {
            throw new IOException("Mod 目录不能是符号链接: " + modsDirectory);
        }
        if (!directoryAttributes.isDirectory()) {
            throw new IOException("Mod 路径不是目录: " + modsDirectory);
        }

        List<Path> entries = new ArrayList<>();
        List<Path> disabledVariants = new ArrayList<>();
        boolean exactTargetEntry = false;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(modsDirectory)) {
            for (Path entry : stream) {
                Path entryName = entry.getFileName();
                if (entryName == null) {
                    throw new IOException("无法识别 Mod 目录条目: " + entry);
                }
                String name = entryName.toString();
                entries.add(entry);
                if (name.equals(fileName)) {
                    exactTargetEntry = true;
                }
                if (ContentFileResolver.isDisabled(name)
                        && ContentFileResolver.baseName(name).equals(fileName)) {
                    disabledVariants.add(entry);
                }
            }
        } catch (DirectoryIteratorException failure) {
            throw new IOException("无法枚举 Mod 目录: " + modsDirectory, failure.getCause());
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法枚举 Mod 目录: " + modsDirectory, failure);
        }

        for (Path entry : entries) {
            String name = entry.getFileName().toString();
            String baseName = ContentFileResolver.isDisabled(name)
                    ? ContentFileResolver.baseName(name)
                    : name;
            if (baseName.equals(fileName)) {
                continue;
            }
            boolean caseVariant = baseName.equalsIgnoreCase(fileName);
            if (!caseVariant) {
                continue;
            }
            Path aliasProbe = ContentFileResolver.isDisabled(name)
                    ? SafePaths.resolveChild(
                            modsDirectory, ContentFileResolver.disabledName(fileName),
                            "disabled mod file")
                    : destination;
            if (isSameFileIfPresent(entry, aliasProbe)) {
                throw new IOException("大小写不敏感文件系统上存在无法区分的 Mod 别名: " + entry);
            }
        }
        if (!disabledVariants.isEmpty()) {
            throw new IOException("普通 Mod 下载目标存在禁用变体冲突: "
                    + disabledVariants.stream()
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList());
        }

        BasicFileAttributes targetAttributes;
        try {
            targetAttributes = Files.readAttributes(
                    destination, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            if (exactTargetEntry) {
                throw new IOException("Mod 目标在预检期间消失: " + destination, missing);
            }
            return TargetSnapshot.absent(destination);
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法读取 Mod 目标属性: " + destination, failure);
        }
        if (targetAttributes.isSymbolicLink()) {
            throw new IOException("Mod 目标不能是符号链接: " + destination);
        }
        if (!targetAttributes.isRegularFile()) {
            throw new IOException("Mod 目标不是普通文件: " + destination);
        }
        if (!exactTargetEntry) {
            throw new IOException("无法可靠区分 Mod 目标的大小写别名: " + destination);
        }
        long size = targetAttributes.size();
        String sha256 = HashVerifier.sha256(destination);
        BasicFileAttributes afterHash;
        try {
            afterHash = Files.readAttributes(
                    destination, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法复核 Mod 目标属性: " + destination, failure);
        }
        if (afterHash.isSymbolicLink() || !afterHash.isRegularFile()
                || afterHash.size() != size
                || identityChanged(targetAttributes.fileKey(), afterHash.fileKey())) {
            throw new IOException("Mod 目标在预检期间发生变化: " + destination);
        }
        return TargetSnapshot.present(
                destination, targetAttributes.fileKey(), size, sha256);
    }

    private static boolean isCacheHit(
            TargetSnapshot snapshot,
            DownloadIntegrity integrity,
            long expectedSize
    ) throws IOException {
        if (snapshot.state() != TargetState.PRESENT || snapshot.size() <= 0) {
            return false;
        }
        if (integrity.hasSha1()) {
            return HashVerifier.matches(snapshot.path(), integrity.sha1());
        }
        if (integrity.hasMd5()) {
            if (expectedSize > 0 && snapshot.size() != expectedSize) {
                return false;
            }
            return HashVerifier.matchesMd5(snapshot.path(), integrity.md5());
        }
        return false;
    }

    private static void verifySnapshotUnchanged(
            TargetSnapshot expected,
            TargetSnapshot current,
            Path destination
    ) throws IOException {
        if (expected.state() == TargetState.ABSENT) {
            if (current.state() != TargetState.ABSENT) {
                throw new IOException("Mod 目标在下载期间出现: " + destination);
            }
            return;
        }
        if (current.state() != TargetState.PRESENT) {
            throw new IOException("Mod 目标在下载期间消失: " + destination);
        }
        if (current.size() != expected.size()) {
            throw new IOException("Mod 目标大小在下载期间发生变化: " + destination);
        }
        if (!Objects.equals(expected.sha256(), current.sha256())) {
            throw new IOException("Mod 目标内容在下载期间发生变化: " + destination);
        }
        verifyIdentity(expected, destination);
    }

    private static void verifyStagedFile(
            Path stagedFile,
            DownloadIntegrity integrity,
            long expectedSize
    ) throws IOException {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(
                    stagedFile, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            throw new IOException("Mod 下载暂存文件不存在: " + stagedFile, missing);
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法读取 Mod 下载暂存文件属性: " + stagedFile, failure);
        }
        if (attributes.isSymbolicLink() || !attributes.isRegularFile()) {
            throw new IOException("Mod 下载暂存文件不是普通文件: " + stagedFile);
        }
        if (expectedSize > 0 && attributes.size() != expectedSize) {
            throw new IOException("Mod 下载暂存文件大小不一致: " + stagedFile);
        }
        if (integrity.hasSha1()) {
            if (!HashVerifier.matches(stagedFile, integrity.sha1())) {
                throw new IOException("Mod 下载暂存文件 SHA-1 校验失败: " + stagedFile);
            }
        } else if (integrity.hasMd5()) {
            if (!HashVerifier.matchesMd5(stagedFile, integrity.md5())) {
                throw new IOException("Mod 下载暂存文件 MD5 校验失败: " + stagedFile);
            }
        } else {
            throw new IOException("Mod 下载缺少有效完整性哈希: " + stagedFile);
        }
    }

    private static void verifyFinalTargetIdentity(TargetSnapshot snapshot, Path destination)
            throws IOException {
        if (snapshot.state() == TargetState.ABSENT) {
            try {
                Files.readAttributes(
                        destination, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException expected) {
                return;
            } catch (IOException | SecurityException failure) {
                if (failure instanceof IOException io) {
                    throw io;
                }
                throw new IOException("无法确认发布前 Mod 目标状态: " + destination, failure);
            }
            throw new IOException("发布前 Mod 目标已被占用: " + destination);
        }
        verifyIdentity(snapshot, destination);
    }

    private static void verifyIdentity(TargetSnapshot expected, Path destination)
            throws IOException {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(
                    destination, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            throw new IOException("Mod 目标在发布前消失: " + destination, missing);
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法读取发布前 Mod 目标属性: " + destination, failure);
        }
        if (attributes.isSymbolicLink() || !attributes.isRegularFile()) {
            throw new IOException("Mod 目标在发布前不再是普通文件: " + destination);
        }
        if (attributes.size() != expected.size()) {
            throw new IOException("Mod 目标大小在发布前发生变化: " + destination);
        }
        if (expected.fileKey() != null) {
            Object currentKey = attributes.fileKey();
            if (currentKey == null || !expected.fileKey().equals(currentKey)) {
                throw new IOException("Mod 目标文件身份在发布前发生变化: " + destination);
            }
            return;
        }
        Path identityLink = expected.identityLink();
        if (identityLink == null) {
            throw new IOException("缺少 Mod 目标身份凭据: " + destination);
        }
        BasicFileAttributes linkAttributes;
        try {
            linkAttributes = Files.readAttributes(
                    identityLink, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            throw new IOException("Mod 目标身份凭据已消失: " + identityLink, missing);
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法读取 Mod 目标身份凭据: " + identityLink, failure);
        }
        if (linkAttributes.isSymbolicLink() || !linkAttributes.isRegularFile()) {
            throw new IOException("Mod 目标身份凭据不可信: " + identityLink);
        }
        if (!Files.isSameFile(identityLink, destination)) {
            throw new IOException("Mod 目标文件身份在发布前发生变化: " + destination);
        }
    }

    static void publishCreateOnly(Path stagedFile, Path destination) throws IOException {
        try {
            AtomicFiles.createOnly(stagedFile, destination);
        } catch (FileAlreadyExistsException exists) {
            throw new IOException("发布前 Mod 目标已被占用: " + destination, exists);
        }
    }

    private static void ensureModsDirectory(Path modsDirectory) throws IOException {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(
                    modsDirectory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            try {
                Files.createDirectories(modsDirectory);
                attributes = Files.readAttributes(
                        modsDirectory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (IOException | SecurityException failure) {
                throw new IOException("无法创建 Mod 目录: " + modsDirectory, failure);
            }
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法读取 Mod 目录属性: " + modsDirectory, failure);
        }
        if (attributes.isSymbolicLink()) {
            throw new IOException("Mod 目录不能是符号链接: " + modsDirectory);
        }
        if (!attributes.isDirectory()) {
            throw new IOException("Mod 路径不是目录: " + modsDirectory);
        }
    }

    private static Object readDirectoryFileKey(Path directory) throws IOException {
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                    directory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attributes.isSymbolicLink() || !attributes.isDirectory()) {
                throw new IOException("下载暂存路径不是目录: " + directory);
            }
            return attributes.fileKey();
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法读取下载暂存目录身份: " + directory, failure);
        }
    }

    private static void createIdentityLink(Path identityLink, Path target) throws IOException {
        try {
            Files.createLink(identityLink, target);
        } catch (UnsupportedOperationException failure) {
            throw new IOException("文件系统不支持硬链接，无法建立 Mod 目标身份凭据: " + target,
                    failure);
        } catch (FileSystemException failure) {
            if (isHardLinkUnsupported(failure)) {
                throw new IOException("文件系统不支持硬链接，无法建立 Mod 目标身份凭据: " + target,
                        failure);
            }
            throw failure;
        }
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                    identityLink, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attributes.isSymbolicLink() || !attributes.isRegularFile()
                    || !Files.isSameFile(identityLink, target)) {
                throw new IOException("Mod 目标身份凭据与目标不一致: " + identityLink);
            }
        } catch (IOException | SecurityException failure) {
            if (failure instanceof IOException io) {
                throw io;
            }
            throw new IOException("无法验证 Mod 目标身份凭据: " + identityLink, failure);
        }
    }

    private static boolean isHardLinkUnsupported(FileSystemException failure) {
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

    private static boolean isSameFileIfPresent(Path first, Path second) throws IOException {
        try {
            return Files.isSameFile(first, second);
        } catch (NoSuchFileException missing) {
            return false;
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法确认 Mod 路径别名: " + first, failure);
        }
    }

    private static boolean identityChanged(Object expected, Object actual) {
        if (expected == null && actual == null) {
            return false;
        }
        if (expected == null || actual == null) {
            return true;
        }
        return !expected.equals(actual);
    }

    private static void cleanupStaging(
            StagingDirectory staging,
            Throwable primary,
            boolean afterPublish
    ) {
        try {
            if (!verifyStagingOwnership(staging)) {
                return;
            }
            deleteKnownStagingEntries(staging.path());
            Files.deleteIfExists(staging.path());
        } catch (IOException | RuntimeException failure) {
            if (afterPublish) {
                LOGGER.warn("Mod 下载已发布，但暂存清理失败，保守保留: {}",
                        staging.path(), failure);
            } else if (primary != null) {
                suppressDistinct(primary, failure);
            } else {
                LOGGER.warn("Mod 下载暂存清理失败，保守保留: {}", staging.path(), failure);
            }
        }
    }

    private static boolean verifyStagingOwnership(StagingDirectory staging) throws IOException {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(
                    staging.path(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            return false;
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法读取下载暂存目录属性: " + staging.path(), failure);
        }
        if (attributes.isSymbolicLink() || !attributes.isDirectory()) {
            throw new IOException("下载暂存目录已被替换: " + staging.path());
        }
        if (staging.fileKey() != null
                && (attributes.fileKey() == null
                || !staging.fileKey().equals(attributes.fileKey()))) {
            throw new IOException("下载暂存目录身份已变化: " + staging.path());
        }
        return true;
    }

    private static void deleteKnownStagingEntries(Path stagingDirectory) throws IOException {
        List<Path> entries;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(stagingDirectory)) {
            entries = new ArrayList<>();
            for (Path entry : stream) {
                entries.add(entry);
            }
        } catch (DirectoryIteratorException failure) {
            throw new IOException("无法枚举下载暂存目录: " + stagingDirectory,
                    failure.getCause());
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法枚举下载暂存目录: " + stagingDirectory, failure);
        }
        for (Path entry : entries) {
            String name = entry.getFileName() == null ? "" : entry.getFileName().toString();
            if (!OWNED_STAGING_ENTRIES.contains(name)) {
                throw new IOException("下载暂存目录包含非本次任务条目，保守保留: " + entry);
            }
        }
        for (String name : OWNED_STAGING_ENTRIES) {
            Path entry = stagingDirectory.resolve(name);
            BasicFileAttributes attributes;
            try {
                attributes = Files.readAttributes(
                        entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException missing) {
                continue;
            } catch (IOException | SecurityException failure) {
                throw new IOException("无法读取下载暂存条目属性: " + entry, failure);
            }
            if (attributes.isSymbolicLink() || attributes.isRegularFile()) {
                Files.deleteIfExists(entry);
            } else {
                throw new IOException("下载暂存条目类型异常，保守保留: " + entry);
            }
        }
    }

    private static void suppressDistinct(Throwable primary, Throwable secondary) {
        if (primary == null || secondary == null || primary == secondary) {
            return;
        }
        for (Throwable suppressed : primary.getSuppressed()) {
            if (suppressed == secondary) {
                return;
            }
        }
        primary.addSuppressed(secondary);
    }
}
