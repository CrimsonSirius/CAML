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
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * 普通 Mod 下载的独立暂存事务：预检、无目录锁下载、目录锁下复核并发布。
 */
final class ModDownloadTransaction {
    private static final Logger LOGGER = LogManager.getLogger(ModDownloadTransaction.class);
    private static final String STAGING_PREFIX = ".caml-mod-download-";
    private static final String STAGING_MARKER_PREFIX = ".caml-mod-download-owner-";
    private static final String STAGED_FILE_NAME = "download.jar";
    private static final String IDENTITY_LINK_NAME = "target-identity";
    private static final String IDENTITY_AUXILIARY_PREFIX = "target-identity-aux-";
    private static final String STAGED_IDENTITY_PREFIX = "download-identity-";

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
            OwnedIdentityLink identityLink
    ) {
        static TargetSnapshot absent(Path path) {
            return new TargetSnapshot(TargetState.ABSENT, path, null, 0, null, null);
        }

        static TargetSnapshot present(Path path, Object fileKey, long size, String sha256) {
            return new TargetSnapshot(TargetState.PRESENT, path, fileKey, size, sha256, null);
        }

        TargetSnapshot withIdentityLink(OwnedIdentityLink link) {
            return new TargetSnapshot(state, path, fileKey, size, sha256, link);
        }
    }

    private record OwnedIdentityLink(
            Path path,
            Object linkFileKey,
            Path auxiliaryPath,
            Object auxiliaryFileKey,
            long targetSize,
            String targetSha256
    ) {
    }

    private record StagingDirectory(
            Path path,
            Object fileKey,
            Path markerPath,
            String markerContent,
            Object markerFileKey
    ) {
    }

    private record StagedFileIdentity(
            Path path,
            Object fileKey,
            long size,
            Path identityLink,
            Object identityLinkFileKey
    ) {
    }

    private enum IdentityCredentialBasis {
        NONE,
        PRIMARY_FILE_KEY,
        DESTINATION_IDENTITY,
        ORIGINAL_DIGEST
    }

    private record IdentityCredentialCleanup(
            boolean deletePrimary,
            boolean deleteAuxiliary,
            IdentityCredentialBasis basis
    ) {
        static IdentityCredentialCleanup none() {
            return new IdentityCredentialCleanup(
                    false, false, IdentityCredentialBasis.NONE);
        }

        boolean hasDeletions() {
            return deletePrimary || deleteAuxiliary;
        }
    }

    private record IdentityCredentialDeletion(
            boolean primaryDeleted,
            boolean auxiliaryDeleted
    ) {
        static IdentityCredentialDeletion none() {
            return new IdentityCredentialDeletion(false, false);
        }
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
        StagedFileIdentity stagedIdentity = null;
        TargetSnapshot snapshot = null;
        boolean published = false;
        Throwable failure = null;
        try {
            CacheHit cacheHit = null;
            try (ModDirectoryLock ignored = ModDirectoryLock.acquire(normalizedMods, token)) {
                token.throwIfCancelled();
                TargetSnapshot initial = inspectTarget(
                        normalizedMods, expectedDestination, fileName, true);
                if (initial.state() == TargetState.PRESENT
                        && isCacheHit(initial, integrity, expectedSize)) {
                    long total = expectedSize > 0 ? expectedSize : initial.size();
                    cacheHit = new CacheHit(total);
                } else {
                    DownloadPlan plan = prepareStaging(normalizedMods, initial);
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
            stagedIdentity = captureStagedFile(stagedFile);
            token.throwIfCancelled();
            verifyStagingDirectory(staging);

            token.throwIfCancelled();
            try (ModDirectoryLock ignored = ModDirectoryLock.acquire(normalizedMods, token)) {
                token.throwIfCancelled();
                verifyStagingDirectory(staging);
                verifyStagedFileIdentity(stagedIdentity);
                TargetSnapshot current = inspectTarget(
                        normalizedMods, expectedDestination, fileName, false);
                verifySnapshotUnchanged(snapshot, current, expectedDestination);
                verifyStagedFile(stagedFile, integrity, expectedSize);
                verifyStagingDirectory(staging);
                verifyStagedFileIdentity(stagedIdentity);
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
                cleanupStaging(
                        staging,
                        snapshot == null ? null : snapshot.identityLink(),
                        stagedIdentity,
                        expectedDestination,
                        failure,
                        published);
            }
        }
    }

    private static DownloadPlan prepareStaging(Path modsDirectory, TargetSnapshot snapshot)
            throws IOException {
        ensureModsDirectory(modsDirectory);
        Path stagingPath = Files.createTempDirectory(modsDirectory, STAGING_PREFIX);
        StagingDirectory staging;
        try {
            staging = captureStagingDirectory(stagingPath);
        } catch (IOException | RuntimeException | Error failure) {
            LOGGER.warn("无法确认新建下载暂存目录身份，保守保留: {}", stagingPath, failure);
            throw failure;
        }
        try {
            TargetSnapshot frozen = snapshot;
            if (frozen.state() == TargetState.PRESENT && frozen.fileKey() == null) {
                frozen = frozen.withIdentityLink(establishOwnedIdentityLink(stagingPath, frozen));
            }
            return new DownloadPlan(staging, frozen);
        } catch (IOException | RuntimeException | Error failure) {
            cleanupStaging(staging, null, null, null, failure, false);
            throw failure;
        }
    }

    private static StagingDirectory captureStagingDirectory(Path stagingPath) throws IOException {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(
                    stagingPath, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法读取下载暂存目录身份: " + stagingPath, failure);
        }
        if (attributes.isSymbolicLink() || !attributes.isDirectory()) {
            throw new IOException("下载暂存路径不是目录: " + stagingPath);
        }
        Object fileKey = attributes.fileKey();
        if (fileKey != null) {
            return new StagingDirectory(stagingPath, fileKey, null, null, null);
        }

        Path markerPath = stagingPath.resolve(STAGING_MARKER_PREFIX + UUID.randomUUID());
        String markerContent = UUID.randomUUID().toString();
        byte[] contentBytes = markerContent.getBytes(StandardCharsets.UTF_8);
        try {
            Files.write(markerPath, contentBytes,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法创建下载暂存目录所有权标记: " + markerPath, failure);
        }
        BasicFileAttributes markerAttributes = readRegularFileAttributes(
                markerPath, "下载暂存目录所有权标记");
        if (markerAttributes.size() != contentBytes.length
                || !Arrays.equals(contentBytes, readBounded(markerPath, contentBytes.length))) {
            throw new IOException("下载暂存目录所有权标记不完整: " + markerPath);
        }
        return new StagingDirectory(
                stagingPath,
                null,
                markerPath,
                markerContent,
                markerAttributes.fileKey());
    }

    private static StagedFileIdentity captureStagedFile(Path stagedFile) throws IOException {
        BasicFileAttributes attributes = readRegularFileAttributes(
                stagedFile, "Mod 下载暂存文件");
        long size = attributes.size();
        Object fileKey = attributes.fileKey();
        if (fileKey != null) {
            return new StagedFileIdentity(stagedFile, fileKey, size, null, null);
        }

        Path identityLink = stagedFile.resolveSibling(
                STAGED_IDENTITY_PREFIX + UUID.randomUUID());
        try {
            Files.createLink(identityLink, stagedFile);
        } catch (UnsupportedOperationException failure) {
            throw new IOException("文件系统不支持硬链接，无法建立 Mod 下载暂存文件身份凭据: "
                    + stagedFile, failure);
        } catch (FileSystemException failure) {
            if (isHardLinkUnsupported(failure)) {
                throw new IOException("文件系统不支持硬链接，无法建立 Mod 下载暂存文件身份凭据: "
                        + stagedFile, failure);
            }
            throw failure;
        }
        BasicFileAttributes linkAttributes = readRegularFileAttributes(
                identityLink, "Mod 下载暂存文件身份凭据");
        if (linkAttributes.size() != size || !Files.isSameFile(identityLink, stagedFile)) {
            throw new IOException("Mod 下载暂存文件身份凭据与暂存文件不一致: " + identityLink);
        }
        return new StagedFileIdentity(
                stagedFile, null, size, identityLink, linkAttributes.fileKey());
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
        OwnedIdentityLink identityLink = expected.identityLink();
        if (identityLink == null) {
            throw new IOException("缺少 Mod 目标身份凭据: " + destination);
        }
        BasicFileAttributes linkAttributes = readRegularFileAttributes(
                identityLink.path(), "Mod 目标身份凭据");
        if (linkAttributes.size() != expected.size()) {
            throw new IOException("Mod 目标身份凭据大小不一致: " + identityLink.path());
        }
        if (identityLink.linkFileKey() != null) {
            if (linkAttributes.fileKey() == null
                    || !identityLink.linkFileKey().equals(linkAttributes.fileKey())) {
                throw new IOException("Mod 目标身份凭据不可信: " + identityLink.path());
            }
            if (!Files.isSameFile(identityLink.path(), destination)) {
                throw new IOException("Mod 目标文件身份在发布前发生变化: " + destination);
            }
            return;
        }
        if (identityLink.auxiliaryPath() == null) {
            throw new IOException("缺少 Mod 目标辅助身份凭据: " + destination);
        }
        BasicFileAttributes auxiliaryAttributes = readRegularFileAttributes(
                identityLink.auxiliaryPath(), "Mod 辅助身份凭据");
        if (auxiliaryAttributes.size() != expected.size()) {
            throw new IOException("Mod 辅助身份凭据大小不一致: " + identityLink.auxiliaryPath());
        }
        if (identityLink.auxiliaryFileKey() != null
                && (auxiliaryAttributes.fileKey() == null
                || !identityLink.auxiliaryFileKey().equals(auxiliaryAttributes.fileKey()))) {
            throw new IOException("Mod 辅助身份凭据不可信: " + identityLink.auxiliaryPath());
        }
        if (!Files.isSameFile(identityLink.path(), identityLink.auxiliaryPath())
                || !Files.isSameFile(identityLink.path(), destination)
                || !Files.isSameFile(identityLink.auxiliaryPath(), destination)) {
            throw new IOException("Mod 目标身份凭据关系在发布前发生变化: " + destination);
        }
    }

    private static void verifyStagingDirectory(StagingDirectory staging) throws IOException {
        if (!verifyStagingOwnership(staging)) {
            throw new IOException("Mod 下载暂存目录不存在: " + staging.path());
        }
    }

    private static void verifyStagedFileIdentity(StagedFileIdentity identity) throws IOException {
        BasicFileAttributes attributes = readRegularFileAttributes(
                identity.path(), "Mod 下载暂存文件");
        if (attributes.size() != identity.size()) {
            throw new IOException("Mod 下载暂存文件大小发生变化: " + identity.path());
        }
        if (identity.fileKey() != null) {
            if (attributes.fileKey() == null
                    || !identity.fileKey().equals(attributes.fileKey())) {
                throw new IOException("Mod 下载暂存文件身份发生变化: " + identity.path());
            }
            return;
        }
        if (identity.identityLink() == null) {
            throw new IOException("缺少 Mod 下载暂存文件身份凭据: " + identity.path());
        }
        BasicFileAttributes linkAttributes = readRegularFileAttributes(
                identity.identityLink(), "Mod 下载暂存文件身份凭据");
        if (identity.identityLinkFileKey() != null
                && (linkAttributes.fileKey() == null
                || !identity.identityLinkFileKey().equals(linkAttributes.fileKey()))) {
            throw new IOException("Mod 下载暂存文件身份凭据已变化: " + identity.identityLink());
        }
        if (linkAttributes.size() != identity.size()
                || !Files.isSameFile(identity.identityLink(), identity.path())) {
            throw new IOException("Mod 下载暂存文件身份发生变化: " + identity.path());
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

    static void createIdentityLink(Path identityLink, Path target) throws IOException {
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
        readRegularFileAttributes(identityLink, "Mod 目标身份凭据");
        if (!Files.isSameFile(identityLink, target)) {
            throw new IOException("Mod 目标身份凭据与目标不一致: " + identityLink);
        }
    }

    private static OwnedIdentityLink establishOwnedIdentityLink(
            Path stagingPath,
            TargetSnapshot snapshot
    ) throws IOException {
        Path primaryLink = stagingPath.resolve(IDENTITY_LINK_NAME);
        createIdentityLink(primaryLink, snapshot.path());
        BasicFileAttributes primaryAttributes;
        try {
            primaryAttributes = readRegularFileAttributes(primaryLink, "Mod 目标身份凭据");
        } catch (IOException | RuntimeException | Error failure) {
            cleanupPartialPrimary(primaryLink, snapshot.path(), failure);
            throw failure;
        }
        if (primaryAttributes.fileKey() != null) {
            return captureOwnedIdentityLink(primaryLink, null, snapshot);
        }
        Path auxiliaryLink = stagingPath.resolve(IDENTITY_AUXILIARY_PREFIX + UUID.randomUUID());
        createAuxiliaryIdentityLink(primaryLink, auxiliaryLink, snapshot.path());
        try {
            return captureOwnedIdentityLink(primaryLink, auxiliaryLink, snapshot);
        } catch (IOException | RuntimeException | Error failure) {
            cleanupTrustedDualCredentials(primaryLink, auxiliaryLink, snapshot.path(), failure);
            throw failure;
        }
    }

    static void createAuxiliaryIdentityLink(
            Path primaryLink,
            Path auxiliaryLink,
            Path target
    ) throws IOException {
        try {
            Files.createLink(auxiliaryLink, primaryLink);
        } catch (IOException | RuntimeException | Error failure) {
            cleanupPartialPrimary(primaryLink, target, failure);
            throw failure;
        }
        try {
            BasicFileAttributes primaryAttributes = readRegularFileAttributes(
                    primaryLink, "Mod 目标身份凭据");
            BasicFileAttributes auxiliaryAttributes = readRegularFileAttributes(
                    auxiliaryLink, "Mod 辅助身份凭据");
            if (primaryAttributes.size() != auxiliaryAttributes.size()
                    || !Files.isSameFile(primaryLink, auxiliaryLink)
                    || !Files.isSameFile(primaryLink, target)
                    || !Files.isSameFile(auxiliaryLink, target)) {
                throw new IOException("Mod 目标身份凭据关系不一致: " + primaryLink
                        + "，auxiliary=" + auxiliaryLink);
            }
        } catch (IOException | RuntimeException | Error failure) {
            cleanupTrustedDualCredentials(primaryLink, auxiliaryLink, target, failure);
            throw failure;
        }
    }

    private static void cleanupPartialPrimary(Path primaryLink, Path target, Throwable primary) {
        try {
            if (!isTrustedPartialPrimary(primaryLink, target)) {
                LOGGER.warn("无法确认部分初始化 Mod 主身份凭据归属，保守保留: {}", primaryLink);
                return;
            }
            Files.deleteIfExists(primaryLink);
        } catch (IOException | RuntimeException | Error cleanupFailure) {
            suppressDistinct(primary, cleanupFailure);
            LOGGER.warn("无法安全清理部分初始化 Mod 主身份凭据: {}", primaryLink, cleanupFailure);
        }
    }

    private static boolean isTrustedPartialPrimary(Path primaryLink, Path target) throws IOException {
        BasicFileAttributes primaryAttributes = readRegularFileOrNull(primaryLink);
        BasicFileAttributes targetAttributes = readRegularFileOrNull(target);
        if (primaryAttributes == null || targetAttributes == null
                || primaryAttributes.size() != targetAttributes.size()) {
            return false;
        }
        return Files.isSameFile(primaryLink, target);
    }

    private static void cleanupTrustedDualCredentials(
            Path primaryLink,
            Path auxiliaryLink,
            Path target,
            Throwable primary
    ) {
        try {
            if (!areTrustedDualCredentials(primaryLink, auxiliaryLink, target)) {
                LOGGER.warn("无法确认部分初始化 Mod 双身份凭据归属，保守保留: primary={}，auxiliary={}",
                        primaryLink, auxiliaryLink);
                return;
            }
            Files.deleteIfExists(auxiliaryLink);
            Files.deleteIfExists(primaryLink);
        } catch (IOException | RuntimeException | Error cleanupFailure) {
            suppressDistinct(primary, cleanupFailure);
            LOGGER.warn("无法安全清理部分初始化 Mod 双身份凭据: primary={}，auxiliary={}",
                    primaryLink, auxiliaryLink, cleanupFailure);
        }
    }

    private static boolean areTrustedDualCredentials(
            Path primaryLink,
            Path auxiliaryLink,
            Path target
    ) throws IOException {
        BasicFileAttributes primaryAttributes = readRegularFileOrNull(primaryLink);
        BasicFileAttributes auxiliaryAttributes = readRegularFileOrNull(auxiliaryLink);
        BasicFileAttributes targetAttributes = readRegularFileOrNull(target);
        if (primaryAttributes == null || auxiliaryAttributes == null || targetAttributes == null
                || primaryAttributes.size() != auxiliaryAttributes.size()
                || primaryAttributes.size() != targetAttributes.size()) {
            return false;
        }
        return Files.isSameFile(primaryLink, auxiliaryLink)
                && Files.isSameFile(primaryLink, target)
                && Files.isSameFile(auxiliaryLink, target);
    }

    private static OwnedIdentityLink captureOwnedIdentityLink(
            Path identityLink,
            Path auxiliaryLink,
            TargetSnapshot snapshot
    ) throws IOException {
        BasicFileAttributes primaryBefore = readRegularFileAttributes(
                identityLink, "Mod 目标身份凭据");
        if (primaryBefore.size() != snapshot.size()
                || !Files.isSameFile(identityLink, snapshot.path())) {
            throw new IOException("Mod 目标身份凭据与目标内容不一致: " + identityLink);
        }
        Object primaryFileKey = primaryBefore.fileKey();
        BasicFileAttributes auxiliaryBefore = null;
        Object auxiliaryFileKey = null;
        if (primaryFileKey == null) {
            if (auxiliaryLink == null) {
                throw new IOException("缺少 Mod 目标辅助身份凭据: " + identityLink);
            }
            auxiliaryBefore = readRegularFileAttributes(auxiliaryLink, "Mod 辅助身份凭据");
            if (auxiliaryBefore.size() != snapshot.size()
                    || !Files.isSameFile(identityLink, auxiliaryLink)
                    || !Files.isSameFile(auxiliaryLink, snapshot.path())) {
                throw new IOException("Mod 目标辅助身份凭据关系不一致: " + auxiliaryLink);
            }
            auxiliaryFileKey = auxiliaryBefore.fileKey();
        } else if (auxiliaryLink != null) {
            throw new IOException("目标身份 fileKey 可用时不得创建辅助凭据: " + auxiliaryLink);
        }
        if (!HashVerifier.sha256(identityLink).equals(snapshot.sha256())) {
            throw new IOException("Mod 目标身份凭据与目标内容不一致: " + identityLink);
        }
        BasicFileAttributes primaryAfter = readRegularFileAttributes(
                identityLink, "Mod 目标身份凭据");
        if (primaryAfter.size() != primaryBefore.size()
                || identityChanged(primaryBefore.fileKey(), primaryAfter.fileKey())
                || !Files.isSameFile(identityLink, snapshot.path())) {
            throw new IOException("Mod 目标身份凭据在建立期间发生变化: " + identityLink);
        }
        if (auxiliaryBefore != null) {
            BasicFileAttributes auxiliaryAfter = readRegularFileAttributes(
                    auxiliaryLink, "Mod 辅助身份凭据");
            if (auxiliaryAfter.size() != primaryAfter.size()
                    || identityChanged(auxiliaryBefore.fileKey(), auxiliaryAfter.fileKey())
                    || !Files.isSameFile(identityLink, auxiliaryLink)
                    || !Files.isSameFile(auxiliaryLink, snapshot.path())) {
                throw new IOException("Mod 目标辅助身份凭据在建立期间发生变化: " + auxiliaryLink);
            }
        }
        return new OwnedIdentityLink(
                identityLink,
                primaryFileKey,
                auxiliaryLink,
                auxiliaryFileKey,
                snapshot.size(),
                snapshot.sha256());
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

    private static BasicFileAttributes readRegularFileAttributes(Path path, String label)
            throws IOException {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(
                    path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            throw new IOException(label + "不存在: " + path, missing);
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法读取" + label + "属性: " + path, failure);
        }
        if (attributes.isSymbolicLink() || !attributes.isRegularFile()) {
            throw new IOException(label + "不是普通文件: " + path);
        }
        return attributes;
    }

    private static BasicFileAttributes readRegularFileOrNull(Path path) throws IOException {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(
                    path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            return null;
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法读取 Mod 身份凭据属性: " + path, failure);
        }
        if (attributes.isSymbolicLink() || !attributes.isRegularFile()) {
            return null;
        }
        return attributes;
    }

    private static byte[] readBounded(Path path, int expectedLength) throws IOException {
        try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[expectedLength + 1];
            int total = 0;
            while (total < buffer.length) {
                int read = input.read(buffer, total, buffer.length - total);
                if (read < 0) {
                    break;
                }
                total += read;
            }
            return Arrays.copyOf(buffer, total);
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法读取下载暂存目录所有权标记: " + path, failure);
        }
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
            OwnedIdentityLink ownedTargetLink,
            StagedFileIdentity stagedIdentity,
            Path destination,
            Throwable primary,
            boolean afterPublish
    ) {
        try {
            if (!verifyStagingOwnership(staging)) {
                return;
            }
            IdentityCredentialCleanup credentialCleanup =
                    decideIdentityCredentialCleanup(ownedTargetLink, destination);
            List<Path> entries = listStagingEntries(staging.path());
            List<Path> deletable = new ArrayList<>();
            List<Path> retained = new ArrayList<>();
            List<Path> credentialEntries = new ArrayList<>();
            for (Path entry : entries) {
                String name = entry.getFileName() == null ? "" : entry.getFileName().toString();
                if (STAGED_FILE_NAME.equals(name)) {
                    if (isStagedFileOwned(stagedIdentity)) {
                        deletable.add(entry);
                    } else {
                        retained.add(entry);
                        LOGGER.warn("Mod 下载暂存文件无法确认归属，保守保留: {}", entry);
                    }
                } else if (ownedTargetLink != null && entry.equals(ownedTargetLink.path())) {
                    credentialEntries.add(entry);
                } else if (ownedTargetLink != null
                        && ownedTargetLink.auxiliaryPath() != null
                        && entry.equals(ownedTargetLink.auxiliaryPath())) {
                    credentialEntries.add(entry);
                } else if (IDENTITY_LINK_NAME.equals(name)) {
                    retained.add(entry);
                    LOGGER.warn("Mod 下载目标身份条目无法确认归属，保守保留: {}", entry);
                } else if (staging.markerPath() != null && entry.equals(staging.markerPath())) {
                    // 目录所有权标记保留到最终目录复核完成后再删除。
                } else if (stagedIdentity != null
                        && stagedIdentity.identityLink() != null
                        && entry.equals(stagedIdentity.identityLink())) {
                    if (isOwnedStagedIdentityLink(stagedIdentity, destination, afterPublish)) {
                        deletable.add(entry);
                    } else {
                        retained.add(entry);
                        LOGGER.warn("Mod 下载暂存文件身份凭据无法确认归属，保守保留: {}", entry);
                    }
                } else {
                    retained.add(entry);
                    LOGGER.warn("Mod 下载暂存目录包含非本次任务拥有条目，保守保留: {}", entry);
                }
            }
            if (ownedTargetLink != null && credentialCleanup.hasDeletions()
                    && credentialCleanup.basis() == IdentityCredentialBasis.ORIGINAL_DIGEST) {
                try {
                    if (!HashVerifier.sha256(ownedTargetLink.path())
                            .equals(ownedTargetLink.targetSha256())) {
                        LOGGER.warn("Mod 目标双身份凭据指向的旧文件内容已变化，保守保留: primary={}，auxiliary={}",
                                ownedTargetLink.path(), ownedTargetLink.auxiliaryPath());
                        credentialCleanup = IdentityCredentialCleanup.none();
                    }
                } catch (NoSuchFileException missing) {
                    credentialCleanup = IdentityCredentialCleanup.none();
                }
            }
            IdentityCredentialDeletion credentialDeletion = deleteOwnedIdentityCredentials(
                    staging, ownedTargetLink, destination, credentialCleanup);
            if (ownedTargetLink != null) {
                for (Path entry : credentialEntries) {
                    boolean deleted = entry.equals(ownedTargetLink.path())
                            ? credentialDeletion.primaryDeleted()
                            : credentialDeletion.auxiliaryDeleted();
                    if (!deleted) {
                        retained.add(entry);
                        LOGGER.warn("Mod 下载目标身份条目无法确认归属，保守保留: {}", entry);
                    }
                }
            }
            deleteOwnedStagingEntries(
                    staging, stagedIdentity, destination, afterPublish, deletable);
            if (retained.isEmpty()) {
                if (!verifyStagingOwnership(staging)) {
                    return;
                }
                List<Path> remaining = listStagingEntries(staging.path());
                boolean onlyOwnedMarker = remaining.isEmpty()
                        || (staging.markerPath() != null && remaining.size() == 1
                        && remaining.getFirst().equals(staging.markerPath()));
                if (!onlyOwnedMarker) {
                    LOGGER.warn("Mod 下载暂存目录仍包含未知条目，保守保留: {}", staging.path());
                    return;
                }
                if (staging.markerPath() != null) {
                    Files.deleteIfExists(staging.markerPath());
                }
                Files.deleteIfExists(staging.path());
            }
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

    private static void deleteOwnedStagingEntries(
            StagingDirectory staging,
            StagedFileIdentity stagedIdentity,
            Path destination,
            boolean afterPublish,
            List<Path> deletable
    ) throws IOException {
        if (deletable.isEmpty()) {
            return;
        }
        if (!verifyStagingOwnership(staging)) {
            return;
        }
        if (stagedIdentity == null) {
            LOGGER.warn("Mod 下载暂存文件身份信息缺失，保守保留: {}", staging.path());
            return;
        }
        boolean trusted = true;
        for (Path entry : deletable) {
            if (entry.equals(stagedIdentity.path())) {
                trusted &= isStagedFileOwned(stagedIdentity);
            } else if (stagedIdentity.identityLink() != null
                    && entry.equals(stagedIdentity.identityLink())) {
                trusted &= isOwnedStagedIdentityLink(
                        stagedIdentity, destination, afterPublish);
            } else {
                trusted = false;
            }
        }
        if (!trusted) {
            LOGGER.warn("Mod 下载暂存文件或身份凭据已变化，保守保留: {}", staging.path());
            return;
        }
        for (Path entry : deletable) {
            Files.delete(entry);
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
        if (staging.fileKey() != null) {
            if (attributes.fileKey() == null
                    || !staging.fileKey().equals(attributes.fileKey())) {
                throw new IOException("下载暂存目录身份已变化: " + staging.path());
            }
            return true;
        }
        verifyStagingMarker(staging);
        return true;
    }

    private static void verifyStagingMarker(StagingDirectory staging) throws IOException {
        if (staging.markerPath() == null || staging.markerContent() == null) {
            throw new IOException("缺少下载暂存目录身份凭据: " + staging.path());
        }
        BasicFileAttributes attributes = readRegularFileAttributes(
                staging.markerPath(), "下载暂存目录身份凭据");
        if (staging.markerFileKey() != null
                && (attributes.fileKey() == null
                || !staging.markerFileKey().equals(attributes.fileKey()))) {
            throw new IOException("下载暂存目录身份凭据已变化: " + staging.markerPath());
        }
        byte[] expected = staging.markerContent().getBytes(StandardCharsets.UTF_8);
        if (attributes.size() != expected.length
                || !Arrays.equals(expected, readBounded(staging.markerPath(), expected.length))) {
            throw new IOException("下载暂存目录身份凭据内容不一致: " + staging.markerPath());
        }
    }

    private static boolean isStagedFileOwned(StagedFileIdentity stagedIdentity) throws IOException {
        if (stagedIdentity == null) {
            return false;
        }
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(
                    stagedIdentity.path(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            return false;
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法读取 Mod 下载暂存文件属性: " + stagedIdentity.path(),
                    failure);
        }
        if (attributes.isSymbolicLink() || !attributes.isRegularFile()
                || attributes.size() != stagedIdentity.size()) {
            return false;
        }
        if (stagedIdentity.fileKey() != null) {
            return attributes.fileKey() != null
                    && stagedIdentity.fileKey().equals(attributes.fileKey());
        }
        if (stagedIdentity.identityLink() == null) {
            return false;
        }
        BasicFileAttributes linkAttributes;
        try {
            linkAttributes = Files.readAttributes(
                    stagedIdentity.identityLink(), BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            return false;
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法读取 Mod 下载暂存文件身份凭据: "
                    + stagedIdentity.identityLink(), failure);
        }
        if (linkAttributes.isSymbolicLink() || !linkAttributes.isRegularFile()
                || linkAttributes.size() != stagedIdentity.size()) {
            return false;
        }
        if (stagedIdentity.identityLinkFileKey() != null
                && (linkAttributes.fileKey() == null
                || !stagedIdentity.identityLinkFileKey().equals(linkAttributes.fileKey()))) {
            return false;
        }
        return isSameFileIfPresent(stagedIdentity.identityLink(), stagedIdentity.path());
    }

    private static IdentityCredentialCleanup decideIdentityCredentialCleanup(
            OwnedIdentityLink owned,
            Path destination
    ) throws IOException {
        if (owned == null) {
            return IdentityCredentialCleanup.none();
        }
        if (owned.linkFileKey() != null) {
            BasicFileAttributes primary = readRegularFileOrNull(owned.path());
            boolean trusted = primary != null
                    && primary.size() == owned.targetSize()
                    && primary.fileKey() != null
                    && owned.linkFileKey().equals(primary.fileKey());
            return trusted
                    ? new IdentityCredentialCleanup(
                            true, false, IdentityCredentialBasis.PRIMARY_FILE_KEY)
                    : IdentityCredentialCleanup.none();
        }
        if (owned.auxiliaryPath() == null) {
            return IdentityCredentialCleanup.none();
        }
        BasicFileAttributes primary = readRegularFileOrNull(owned.path());
        BasicFileAttributes auxiliary = readRegularFileOrNull(owned.auxiliaryPath());
        boolean primaryValid = matchesIdentityCredential(
                primary, owned.linkFileKey(), owned.targetSize());
        boolean auxiliaryValid = matchesIdentityCredential(
                auxiliary, owned.auxiliaryFileKey(), owned.targetSize());
        if (primaryValid && auxiliaryValid
                && isSameFileIfPresent(owned.path(), owned.auxiliaryPath())) {
            if (destination != null && isSameFileIfPresent(owned.path(), destination)) {
                return new IdentityCredentialCleanup(
                        true, true, IdentityCredentialBasis.DESTINATION_IDENTITY);
            }
            return new IdentityCredentialCleanup(
                    true, true, IdentityCredentialBasis.ORIGINAL_DIGEST);
        }
        boolean deletePrimary = primaryValid
                && destination != null
                && isSameFileIfPresent(owned.path(), destination);
        boolean deleteAuxiliary = auxiliaryValid
                && destination != null
                && isSameFileIfPresent(owned.auxiliaryPath(), destination);
        if (!deletePrimary && !deleteAuxiliary) {
            return IdentityCredentialCleanup.none();
        }
        return new IdentityCredentialCleanup(
                deletePrimary, deleteAuxiliary, IdentityCredentialBasis.DESTINATION_IDENTITY);
    }

    private static IdentityCredentialDeletion deleteOwnedIdentityCredentials(
            StagingDirectory staging,
            OwnedIdentityLink owned,
            Path destination,
            IdentityCredentialCleanup cleanup
    ) throws IOException {
        if (owned == null || cleanup == null || !cleanup.hasDeletions()) {
            return IdentityCredentialDeletion.none();
        }
        if (!verifyStagingOwnership(staging)) {
            LOGGER.warn("下载暂存目录已不在本次任务控制下，保守保留目标身份凭据: primary={}，auxiliary={}",
                    owned.path(), owned.auxiliaryPath());
            return IdentityCredentialDeletion.none();
        }
        boolean deletePrimary = cleanup.deletePrimary();
        boolean deleteAuxiliary = cleanup.deleteAuxiliary();
        boolean trusted;
        switch (cleanup.basis()) {
            case PRIMARY_FILE_KEY -> trusted = !deleteAuxiliary
                    && deletePrimary
                    && isTrustedIdentityCredential(
                            owned.path(), owned.linkFileKey(), owned.targetSize());
            case DESTINATION_IDENTITY -> trusted = isTrustedDestinationCleanup(
                    owned, destination, deletePrimary, deleteAuxiliary);
            case ORIGINAL_DIGEST -> trusted = deletePrimary && deleteAuxiliary
                    && areTrustedDualCredentials(owned);
            case NONE -> trusted = false;
            default -> trusted = false;
        }
        if (!trusted) {
            LOGGER.warn("Mod 目标身份凭据最终身份复核失败，保守保留: primary={}，auxiliary={}",
                    owned.path(), owned.auxiliaryPath());
            return IdentityCredentialDeletion.none();
        }
        boolean primaryDeleted = false;
        boolean auxiliaryDeleted = false;
        if (deletePrimary) {
            Files.delete(owned.path());
            primaryDeleted = true;
        }
        if (deleteAuxiliary) {
            Files.delete(owned.auxiliaryPath());
            auxiliaryDeleted = true;
        }
        return new IdentityCredentialDeletion(primaryDeleted, auxiliaryDeleted);
    }

    private static boolean isTrustedDestinationCleanup(
            OwnedIdentityLink owned,
            Path destination,
            boolean deletePrimary,
            boolean deleteAuxiliary
    ) throws IOException {
        if (destination == null) {
            return false;
        }
        if (deletePrimary && !isTrustedIdentityCredential(
                owned.path(), owned.linkFileKey(), owned.targetSize())) {
            return false;
        }
        if (deleteAuxiliary && !isTrustedIdentityCredential(
                owned.auxiliaryPath(), owned.auxiliaryFileKey(), owned.targetSize())) {
            return false;
        }
        if (deletePrimary && !isSameFileIfPresent(owned.path(), destination)) {
            return false;
        }
        if (deleteAuxiliary && !isSameFileIfPresent(owned.auxiliaryPath(), destination)) {
            return false;
        }
        return !deleteAuxiliary || !deletePrimary
                || isSameFileIfPresent(owned.path(), owned.auxiliaryPath());
    }

    private static boolean areTrustedDualCredentials(OwnedIdentityLink owned) throws IOException {
        return isTrustedIdentityCredential(
                        owned.path(), owned.linkFileKey(), owned.targetSize())
                && isTrustedIdentityCredential(
                        owned.auxiliaryPath(), owned.auxiliaryFileKey(), owned.targetSize())
                && isSameFileIfPresent(owned.path(), owned.auxiliaryPath());
    }

    private static boolean isTrustedIdentityCredential(
            Path path,
            Object expectedFileKey,
            long expectedSize
    ) throws IOException {
        return matchesIdentityCredential(
                readRegularFileOrNull(path), expectedFileKey, expectedSize);
    }

    private static boolean matchesIdentityCredential(
            BasicFileAttributes attributes,
            Object expectedFileKey,
            long expectedSize
    ) {
        if (attributes == null || attributes.size() != expectedSize) {
            return false;
        }
        if (expectedFileKey == null) {
            return true;
        }
        return attributes.fileKey() != null && expectedFileKey.equals(attributes.fileKey());
    }

    private static boolean isOwnedStagedIdentityLink(
            StagedFileIdentity stagedIdentity,
            Path destination,
            boolean afterPublish
    ) throws IOException {
        if (stagedIdentity == null || stagedIdentity.identityLink() == null) {
            return false;
        }
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(
                    stagedIdentity.identityLink(), BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            return false;
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法读取 Mod 下载暂存文件身份凭据属性: "
                    + stagedIdentity.identityLink(), failure);
        }
        if (attributes.isSymbolicLink() || !attributes.isRegularFile()
                || attributes.size() != stagedIdentity.size()) {
            return false;
        }
        if (stagedIdentity.identityLinkFileKey() != null) {
            return attributes.fileKey() != null
                    && stagedIdentity.identityLinkFileKey().equals(attributes.fileKey());
        }
        Path comparison = afterPublish ? destination : stagedIdentity.path();
        if (comparison == null) {
            return false;
        }
        return isSameFileIfPresent(stagedIdentity.identityLink(), comparison);
    }

    private static List<Path> listStagingEntries(Path stagingDirectory) throws IOException {
        List<Path> entries = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(stagingDirectory)) {
            for (Path entry : stream) {
                entries.add(entry);
            }
        } catch (DirectoryIteratorException failure) {
            throw new IOException("无法枚举下载暂存目录: " + stagingDirectory,
                    failure.getCause());
        } catch (IOException | SecurityException failure) {
            throw new IOException("无法枚举下载暂存目录: " + stagingDirectory, failure);
        }
        return entries;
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
