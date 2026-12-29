package org.chs.camlauncher.backend.api;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.instance.content.ContentFileResolver;
import org.chs.camlauncher.backend.instance.content.InstanceInspector;
import org.chs.camlauncher.backend.instance.install.InstanceInstallLock;
import org.chs.camlauncher.backend.instance.install.ModDirectoryLock;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.instance.name.InstanceNameRules;
import org.chs.camlauncher.backend.io.AtomicFiles;
import org.chs.camlauncher.backend.settings.SettingsService;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * 单个 Mod 启停文件事务：唯一候选确认、无覆盖改名与配置失败回滚。
 */
final class ModToggleTransaction {
    private static final Logger LOGGER = LogManager.getLogger(ModToggleTransaction.class);
    private static final String IDENTITY_LINK_PREFIX = ".caml-mod-toggle-identity-";
    private static final String AUXILIARY_LINK_PREFIX = ".caml-mod-toggle-anchor-";
    private static final String IDENTITY_LINK_SUFFIX = ".identity";

    private ModToggleTransaction() {
    }

    @FunctionalInterface
    interface PersistState {
        void write(
                Path modsDirectory,
                String baseFileName,
                boolean disabled
        ) throws IOException;
    }

    static void execute(
            Path gameDirectory,
            String instanceId,
            String baseFileName,
            boolean disabled,
            VersionIsolationMode isolationMode,
            SettingsService settingsService
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(settingsService, "settingsService");
        execute(gameDirectory, instanceId, baseFileName, disabled, isolationMode,
                (modsDirectory, name, value) -> settingsService.setModDisabledForDirectory(
                        modsDirectory, name, value));
    }

    static void execute(
            Path gameDirectory,
            String instanceId,
            String baseFileName,
            boolean disabled,
            VersionIsolationMode isolationMode,
            PersistState persistState
    ) throws IOException, InterruptedException {
        Path normalizedGameDirectory = Objects.requireNonNull(gameDirectory, "gameDirectory")
                .toAbsolutePath()
                .normalize();
        String instance = InstanceNameRules.validate(instanceId);
        validateBaseFileName(baseFileName);
        Objects.requireNonNull(isolationMode, "isolationMode");
        Objects.requireNonNull(persistState, "persistState");

        if (!InstanceInstallLock.isHeldByCurrentThread(normalizedGameDirectory, instance)) {
            throw new IllegalStateException("必须持有实例安装锁: " + instance);
        }

        Path modsDirectory = InstanceInspector.dataDirectory(
                normalizedGameDirectory, instance, isolationMode).resolve("mods");
        try (ModDirectoryLock ignored = ModDirectoryLock.acquire(modsDirectory)) {
            ContentFileResolver.enabledPath(modsDirectory, baseFileName, "mod file");
            ContentFileResolver.disabledPath(modsDirectory, baseFileName, "disabled mod file");

            UniqueCandidate candidate = resolveUniqueCandidate(modsDirectory, baseFileName);
            Path source = candidate.path();
            String sourceName = source.getFileName().toString();
            boolean sourceDisabled = !sourceName.equals(baseFileName);
            boolean needsMove = sourceDisabled != disabled;
            if (!needsMove) {
                persistState.write(modsDirectory, baseFileName, disabled);
                return;
            }

            Path target = disabled
                    ? ContentFileResolver.disabledPath(
                            modsDirectory, baseFileName, "disabled mod file")
                    : ContentFileResolver.enabledPath(modsDirectory, baseFileName, "mod file");
            ModFileIdentity identity = captureIdentity(source);
            boolean moved = false;
            try {
                verifyMovePreconditions(
                        modsDirectory, baseFileName, source, target, identity);
                AtomicFiles.createOnly(source, target);
                moved = true;
                confirmMovedIdentity(target, identity);
                persistState.write(modsDirectory, baseFileName, disabled);
            } catch (IOException | RuntimeException | Error failure) {
                boolean rollbackComplete = true;
                if (moved) {
                    rollbackComplete = rollbackMove(source, target, identity, failure);
                }
                cleanupCredentialsAfterFailure(
                        source, target, identity, failure, rollbackComplete);
                closeChannelAfterFailure(identity, failure);
                throw failure;
            }
            try {
                cleanupCredentialsAfterCommit(target, identity);
            } finally {
                closeChannelAfterCommit(identity);
            }
        }
    }

    private record UniqueCandidate(Path path, BasicFileAttributes attributes) {
    }

    private record IdentityCredentials(Path identityLink, Path auxiliaryLink) {
    }

    private record ModFileIdentity(
            Path originalSource,
            Object fileKey,
            long size,
            String sha256,
            FileChannel sourceChannel,
            Path identityLink,
            Path auxiliaryLink
    ) {
        boolean hasCredentials() {
            return identityLink != null || auxiliaryLink != null;
        }
    }

    private enum FileIdentity {
        MATCH,
        MISMATCH,
        UNKNOWN
    }

    private static void validateBaseFileName(String baseFileName) {
        Objects.requireNonNull(baseFileName, "baseFileName");
        if (baseFileName.isEmpty() || baseFileName.isBlank()) {
            throw new IllegalArgumentException("基础文件名不能为空");
        }
        if (baseFileName.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("基础文件名不能包含 NUL");
        }
        if (!baseFileName.equals(baseFileName.strip())
                || Character.isSpaceChar(baseFileName.charAt(0))
                || Character.isSpaceChar(
                        baseFileName.charAt(baseFileName.length() - 1))) {
            throw new IllegalArgumentException("基础文件名不能包含首尾空白");
        }
        if (baseFileName.indexOf('/') >= 0 || baseFileName.indexOf('\\') >= 0) {
            throw new IllegalArgumentException("基础文件名不能包含目录分隔符");
        }
        if (baseFileName.length() >= 2
                && baseFileName.charAt(1) == ':'
                && isAsciiDriveLetter(baseFileName.charAt(0))) {
            throw new IllegalArgumentException("基础文件名不能是 Windows 盘符路径");
        }
        if (ContentFileResolver.isDisabled(baseFileName)) {
            throw new IllegalArgumentException("基础文件名不能包含禁用后缀");
        }
        if (!baseFileName.toLowerCase(Locale.ROOT).endsWith(".jar")) {
            throw new IllegalArgumentException("不是有效的 Mod jar: " + baseFileName);
        }
    }

    private static boolean isAsciiDriveLetter(char character) {
        return (character >= 'A' && character <= 'Z')
                || (character >= 'a' && character <= 'z');
    }

    private static UniqueCandidate resolveUniqueCandidate(
            Path modsDirectory,
            String baseFileName
    ) throws IOException {
        requireModsDirectory(modsDirectory);
        List<Path> matches = new ArrayList<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(modsDirectory)) {
            if (entries == null) {
                throw new IOException("无法打开 Mod 目录: " + modsDirectory);
            }
            for (Path entry : entries) {
                if (entry == null) {
                    throw new IOException("Mod 目录条目不可用: " + modsDirectory);
                }
                String entryName = losslessFileName(entry);
                if (entryName == null) {
                    Path rawName = entry.getFileName();
                    if (rawName == null || rawName.toString().isEmpty()) {
                        throw new IOException("无法识别 Mod 目录条目: " + modsDirectory);
                    }
                    String possibleBaseName =
                            ContentFileResolver.baseName(rawName.toString());
                    if (possibleBaseName.equals(baseFileName)) {
                        throw new IOException(
                                "Mod 目录包含无法可靠识别的同名条目: " + modsDirectory);
                    }
                    continue;
                }
                if (matchesBaseName(entryName, baseFileName)) {
                    matches.add(entry);
                }
            }
        } catch (DirectoryIteratorException e) {
            throw new IOException("无法枚举 Mod 目录: " + modsDirectory, e.getCause());
        } catch (SecurityException e) {
            throw new IOException("无法枚举 Mod 目录: " + modsDirectory, e);
        }
        if (matches.isEmpty()) {
            throw new IOException("Mod 文件不存在: "
                    + modsDirectory.resolve(baseFileName));
        }
        if (matches.size() > 1) {
            matches.sort(Comparator.comparing(path -> path.getFileName().toString()));
            throw new IOException("Mod 文件存在多个冲突候选: " + matches);
        }
        Path source = matches.get(0);
        BasicFileAttributes attributes = requireRegularFileAttributes(source, "Mod 文件");
        return new UniqueCandidate(source, attributes);
    }

    private static void requireModsDirectory(Path modsDirectory) throws IOException {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(
                    modsDirectory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            throw new IOException("Mod 目录不存在: " + modsDirectory, e);
        } catch (SecurityException e) {
            throw new IOException("无法读取 Mod 目录属性: " + modsDirectory, e);
        }
        if (attributes.isSymbolicLink()) {
            throw new IOException("Mod 目录是符号链接: " + modsDirectory);
        }
        if (!attributes.isDirectory()) {
            throw new IOException("Mod 路径不是目录: " + modsDirectory);
        }
    }

    private static boolean matchesBaseName(String fileName, String baseFileName) {
        if (fileName.equals(baseFileName)) {
            return true;
        }
        return ContentFileResolver.isDisabled(fileName)
                && ContentFileResolver.baseName(fileName).equals(baseFileName);
    }

    private static String losslessFileName(Path entry) {
        Path fileName = entry.getFileName();
        if (fileName == null) {
            return null;
        }
        String text = fileName.toString();
        if (text.isEmpty()) {
            return null;
        }
        try {
            Path reparsed = Path.of(text);
            if (!reparsed.equals(fileName) || !reparsed.toString().equals(text)) {
                return null;
            }
            return text;
        } catch (InvalidPathException e) {
            return null;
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

    private static ModFileIdentity captureIdentity(Path source) throws IOException {
        BasicFileAttributes beforeOpen = requireRegularFileAttributes(source, "Mod 文件");
        FileChannel sourceChannel = FileChannel.open(
                source, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
        Path identityLink = null;
        Path auxiliaryLink = null;
        try {
            BasicFileAttributes afterOpen = requireRegularFileAttributes(source, "Mod 文件");
            if (beforeOpen.size() != afterOpen.size()
                    || identityChanged(beforeOpen.fileKey(), afterOpen.fileKey())
                    || sourceChannel.size() != afterOpen.size()) {
                throw new IOException("Mod 文件在打开只读句柄期间发生变化: " + source);
            }
            String sha256 = sha256(sourceChannel);
            BasicFileAttributes afterRead = requireRegularFileAttributes(source, "Mod 文件");
            if (afterOpen.size() != afterRead.size()
                    || identityChanged(afterOpen.fileKey(), afterRead.fileKey())
                    || sourceChannel.size() != afterRead.size()) {
                throw new IOException("Mod 文件在读取身份期间发生变化: " + source);
            }
            if (afterRead.fileKey() != null) {
                return new ModFileIdentity(
                        source, afterRead.fileKey(), afterRead.size(), sha256,
                        sourceChannel, null, null);
            }
            IdentityCredentials credentials = createIdentityCredentials(
                    source, sourceChannel, afterRead.size(), sha256);
            if (credentials == null) {
                throw new IOException(
                        "文件系统无法提供文件标识且不支持硬链接，拒绝移动 Mod 文件: " + source);
            }
            identityLink = credentials.identityLink();
            auxiliaryLink = credentials.auxiliaryLink();
            ModFileIdentity identity = new ModFileIdentity(
                    source, null, afterRead.size(), sha256,
                    sourceChannel, identityLink, auxiliaryLink);
            requireCredentialOwnership(source, identity);
            BasicFileAttributes beforeCredentialHash = requireRegularFileAttributes(
                    source, "Mod 文件");
            String credentialSha256 = HashVerifier.sha256(source);
            BasicFileAttributes afterCredentials = requireRegularFileAttributes(source, "Mod 文件");
            if (afterRead.size() != afterCredentials.size()
                    || identityChanged(afterRead.fileKey(), afterCredentials.fileKey())
                    || beforeCredentialHash.size() != afterCredentials.size()
                    || sourceChannel.size() != afterCredentials.size()
                    || !credentialSha256.equals(sha256)) {
                throw new IOException("Mod 文件在建立身份凭据期间发生变化: " + source);
            }
            return identity;
        } catch (IOException | RuntimeException | Error failure) {
            cleanupCredentialsOnCaptureFailure(
                    source, identityLink, auxiliaryLink, failure);
            closeChannelAfterFailure(source, sourceChannel, failure);
            throw failure;
        }
    }

    private static IdentityCredentials createIdentityCredentials(
            Path source,
            FileChannel sourceChannel,
            long expectedSize,
            String expectedSha256
    ) throws IOException {
        Path identityLink = source.resolveSibling(
                IDENTITY_LINK_PREFIX + UUID.randomUUID() + IDENTITY_LINK_SUFFIX);
        Path auxiliaryLink = source.resolveSibling(
                AUXILIARY_LINK_PREFIX + UUID.randomUUID() + IDENTITY_LINK_SUFFIX);
        try {
            Files.createLink(identityLink, source);
        } catch (UnsupportedOperationException e) {
            LOGGER.warn("文件系统不支持硬链接，无法为 Mod 启停建立身份凭据: {}", source);
            return null;
        } catch (FileSystemException e) {
            if (ModUpdateTransaction.isHardLinkUnsupported(e)) {
                LOGGER.warn(
                        "文件系统不支持硬链接，无法为 Mod 启停建立身份凭据: {}", source, e);
                return null;
            }
            throw e;
        }
        try {
            Files.createLink(auxiliaryLink, source);
        } catch (IOException | RuntimeException | Error e) {
            LOGGER.warn(
                    "无法建立完整 Mod 身份凭据，尝试清理已创建身份链接: {}，辅助路径: {}，源文件: {}",
                    identityLink, auxiliaryLink, source, e);
            cleanupPartialIdentityLink(
                    source, identityLink, sourceChannel,
                    expectedSize, expectedSha256, e);
            throw e;
        }
        return new IdentityCredentials(identityLink, auxiliaryLink);
    }

    private static void cleanupPartialIdentityLink(
            Path source,
            Path identityLink,
            FileChannel sourceChannel,
            long expectedSize,
            String expectedSha256,
            Throwable primary
    ) {
        try {
            if (!isTrustedPartialIdentityLink(
                    source, identityLink, sourceChannel, expectedSize, expectedSha256)) {
                IOException conflict = new IOException(
                        "无法确认部分初始化 Mod 身份链接归属，保守保留: identity=" + identityLink
                                + "，源文件=" + source);
                addSuppressed(primary, conflict);
                LOGGER.warn(conflict.getMessage(), conflict);
                return;
            }
            Files.delete(identityLink);
        } catch (IOException | RuntimeException | Error cleanupFailure) {
            addSuppressed(primary, cleanupFailure);
            LOGGER.warn("无法安全清理部分初始化的 Mod 身份链接: {}，源文件: {}",
                    identityLink, source, cleanupFailure);
        }
    }

    private static boolean isTrustedPartialIdentityLink(
            Path source,
            Path identityLink,
            FileChannel sourceChannel,
            long expectedSize,
            String expectedSha256
    ) throws IOException {
        return matchesPartialLink(source, identityLink, sourceChannel, expectedSize)
                && HashVerifier.sha256(source).equals(expectedSha256)
                && sha256(sourceChannel).equals(expectedSha256)
                && matchesPartialLink(source, identityLink, sourceChannel, expectedSize);
    }

    private static boolean matchesPartialLink(
            Path source,
            Path identityLink,
            FileChannel sourceChannel,
            long expectedSize
    ) throws IOException {
        if (!sourceChannel.isOpen()) {
            return false;
        }
        BasicFileAttributes sourceAttributes;
        BasicFileAttributes linkAttributes;
        try {
            sourceAttributes = requireRegularFileAttributes(source, "Mod 源文件");
            linkAttributes = requireRegularFileAttributes(identityLink, "Mod 身份链接");
        } catch (NoSuchFileException e) {
            return false;
        }
        if (sourceAttributes.size() != expectedSize
                || linkAttributes.size() != expectedSize
                || sourceChannel.size() != expectedSize) {
            return false;
        }
        return Files.isSameFile(identityLink, source);
    }

    private static void requireCredentialOwnership(Path file, ModFileIdentity identity)
            throws IOException {
        Path identityLink = identity.identityLink();
        Path auxiliaryLink = identity.auxiliaryLink();
        if (identityLink == null || auxiliaryLink == null) {
            throw new IOException("缺少 Mod 身份凭据，无法确认文件身份: " + file);
        }
        requireRegularFileAttributes(file, "Mod 文件");
        requireRegularFileAttributes(identityLink, "Mod 身份链接");
        requireRegularFileAttributes(auxiliaryLink, "Mod 辅助身份凭据");
        if (!Files.isSameFile(file, identityLink)
                || !Files.isSameFile(file, auxiliaryLink)
                || !Files.isSameFile(identityLink, auxiliaryLink)) {
            throw new IOException("Mod 文件身份与身份凭据不一致: " + file);
        }
    }

    private static void verifyMovePreconditions(
            Path modsDirectory,
            String baseFileName,
            Path expectedSource,
            Path target,
            ModFileIdentity identity
    ) throws IOException {
        UniqueCandidate current = resolveUniqueCandidate(modsDirectory, baseFileName);
        if (!current.path().equals(expectedSource)) {
            throw new IOException("Mod 文件在移动前发生变化: " + expectedSource);
        }
        BasicFileAttributes before = current.attributes();
        requireOpenSourceChannel(identity);
        String currentSha256 = HashVerifier.sha256(current.path());
        BasicFileAttributes after = requireRegularFileAttributes(current.path(), "Mod 文件");
        if (before.size() != after.size()
                || identityChanged(before.fileKey(), after.fileKey())
                || before.size() != identity.size()
                || identityChanged(identity.fileKey(), before.fileKey())
                || identity.sourceChannel().size() != identity.size()
                || !currentSha256.equals(identity.sha256())) {
            throw new IOException("Mod 文件在移动前发生变化: " + current.path());
        }
        if (identity.fileKey() == null) {
            requireCredentialOwnership(current.path(), identity);
        }
        requireTargetAbsent(target);
    }

    private static void requireTargetAbsent(Path target) throws IOException {
        try {
            Files.readAttributes(
                    target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException expected) {
            return;
        }
        throw new IOException("Mod 目标位置已存在: " + target);
    }

    private static void confirmMovedIdentity(Path target, ModFileIdentity identity)
            throws IOException {
        requireOpenSourceChannel(identity);
        BasicFileAttributes attributes = requireRegularFileAttributes(
                target, "Mod 移动后文件");
        if (attributes.size() != identity.size()
                || identity.sourceChannel().size() != identity.size()) {
            throw new IOException("Mod 文件移动后大小发生变化: " + target);
        }
        if (identity.fileKey() != null) {
            FileIdentity comparison = compareFileIdentity(
                    identity.fileKey(), attributes.fileKey());
            if (comparison == FileIdentity.MISMATCH) {
                throw new IOException("Mod 文件移动后身份发生变化: " + target);
            }
            if (comparison == FileIdentity.UNKNOWN) {
                throw new IOException("无法确认 Mod 文件移动后身份: " + target);
            }
        } else if (identity.hasCredentials()) {
            requireCredentialOwnership(target, identity);
        } else {
            throw new IOException("无法确认 Mod 文件移动后身份: " + target);
        }
    }

    private static boolean rollbackMove(
            Path originalSource,
            Path target,
            ModFileIdentity identity,
            Throwable primary
    ) {
        try {
            requireAbsent(originalSource, "Mod 回滚源位置");
            BasicFileAttributes attributes = requireRegularFileAttributes(
                    target, "Mod 回滚目标");
            requireOwnership(target, attributes, identity);
            requireAbsent(originalSource, "Mod 回滚源位置");
            confirmMovedIdentity(target, identity);
            AtomicFiles.createOnly(target, originalSource);
            return true;
        } catch (IOException | RuntimeException | Error rollbackFailure) {
            addSuppressed(primary, rollbackFailure);
            LOGGER.warn("Mod 启停回滚失败，未移动目标: {}，原始位置: {}",
                    target, originalSource, rollbackFailure);
            return false;
        }
    }

    private static void requireAbsent(Path path, String label) throws IOException {
        try {
            Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException expected) {
            return;
        }
        throw new IOException(label + "已被占用: " + path);
    }

    private static void requireOwnership(
            Path file,
            BasicFileAttributes attributes,
            ModFileIdentity identity
    ) throws IOException {
        if (attributes.size() != identity.size()) {
            throw new IOException("Mod 文件大小已变化: " + file);
        }
        requireOpenSourceChannel(identity);
        if (identity.sourceChannel().size() != identity.size()) {
            throw new IOException("Mod 源文件大小已变化: " + file);
        }
        if (identity.fileKey() != null) {
            FileIdentity comparison = compareFileIdentity(
                    identity.fileKey(), attributes.fileKey());
            if (comparison == FileIdentity.MISMATCH) {
                throw new IOException("Mod 文件身份已变化: " + file);
            }
            if (comparison == FileIdentity.UNKNOWN) {
                throw new IOException("无法可靠确认 Mod 文件身份: " + file);
            }
        } else if (identity.hasCredentials()) {
            requireCredentialOwnership(file, identity);
        } else {
            throw new IOException("无法可靠确认 Mod 文件身份: " + file);
        }
        if (!HashVerifier.sha256(file).equals(identity.sha256())) {
            throw new IOException("Mod 文件内容已变化: " + file);
        }
    }

    private static FileIdentity compareFileIdentity(Object expected, Object actual) {
        if (expected == null || actual == null) {
            return FileIdentity.UNKNOWN;
        }
        return expected.equals(actual) ? FileIdentity.MATCH : FileIdentity.MISMATCH;
    }

    private static boolean identityChanged(Object expected, Object current) {
        if (expected == null && current == null) {
            return false;
        }
        if (expected == null || current == null) {
            return true;
        }
        return !expected.equals(current);
    }

    private static void cleanupCredentialsOnCaptureFailure(
            Path source,
            Path identityLink,
            Path auxiliaryLink,
            Throwable failure
    ) {
        if (identityLink == null && auxiliaryLink == null) {
            return;
        }
        if (identityLink == null || auxiliaryLink == null) {
            LOGGER.warn(
                    "Mod 身份凭据不完整，保守保留: identity={}，auxiliary={}，源文件={}",
                    identityLink, auxiliaryLink, source);
            return;
        }
        cleanupCredentialsWithPrimary(source, identityLink, auxiliaryLink, failure);
    }

    private static void cleanupCredentialsAfterFailure(
            Path originalSource,
            Path target,
            ModFileIdentity identity,
            Throwable primary,
            boolean rollbackComplete
    ) {
        if (!identity.hasCredentials()) {
            return;
        }
        if (identity.identityLink() == null || identity.auxiliaryLink() == null) {
            IOException conflict = new IOException(
                    "Mod 身份凭据不完整，保守保留: identity=" + identity.identityLink()
                            + "，auxiliary=" + identity.auxiliaryLink());
            addSuppressed(primary, conflict);
            LOGGER.warn(conflict.getMessage(), conflict);
            return;
        }
        if (!rollbackComplete) {
            LOGGER.warn(
                    "Mod 启停回滚未完成，保留身份凭据: identity={}，auxiliary={}；原位置: {}；目标: {}",
                    identity.identityLink(), identity.auxiliaryLink(), originalSource, target);
            return;
        }
        cleanupCredentialsWithPrimary(
                originalSource, identity.identityLink(), identity.auxiliaryLink(), primary);
    }

    private static void cleanupCredentialsWithPrimary(
            Path ownerFile,
            Path identityLink,
            Path auxiliaryLink,
            Throwable primary
    ) {
        try {
            if (!credentialsMatch(ownerFile, identityLink, auxiliaryLink)) {
                IOException conflict = new IOException(
                        "Mod 身份凭据无法确认所有权，保守保留: identity=" + identityLink
                                + "，auxiliary=" + auxiliaryLink
                                + "，owner=" + ownerFile);
                addSuppressed(primary, conflict);
                LOGGER.warn(conflict.getMessage(), conflict);
                return;
            }
            if (!deleteCredentialWithPrimary(
                    identityLink, ownerFile, auxiliaryLink, primary)) {
                return;
            }
            deleteCredentialWithPrimary(auxiliaryLink, ownerFile, null, primary);
        } catch (IOException | RuntimeException | Error cleanupFailure) {
            addSuppressed(primary, cleanupFailure);
            LOGGER.warn(
                    "无法安全清理 Mod 身份凭据: identity={}，auxiliary={}，owner={}",
                    identityLink, auxiliaryLink, ownerFile, cleanupFailure);
        }
    }

    private static boolean deleteCredentialWithPrimary(
            Path credential,
            Path ownerFile,
            Path otherWitness,
            Throwable primary
    ) {
        try {
            if (!areSameRegularFile(credential, ownerFile)) {
                throw new IOException("Mod 身份凭据所有权已变化，拒绝删除: " + credential);
            }
            if (otherWitness != null && !areSameRegularFile(credential, otherWitness)) {
                throw new IOException("Mod 身份凭据与其他凭据不一致，拒绝删除: " + credential);
            }
            Files.delete(credential);
            return true;
        } catch (IOException | RuntimeException | Error cleanupFailure) {
            addSuppressed(primary, cleanupFailure);
            LOGGER.warn("无法安全删除 Mod 身份凭据: {}", credential, cleanupFailure);
            return false;
        }
    }

    private static void cleanupCredentialsAfterCommit(
            Path committedFile,
            ModFileIdentity identity
    ) {
        if (!identity.hasCredentials()) {
            return;
        }
        Path identityLink = identity.identityLink();
        Path auxiliaryLink = identity.auxiliaryLink();
        try {
            if (!credentialsMatch(committedFile, identityLink, auxiliaryLink)) {
                LOGGER.warn(
                        "Mod 启停已提交，但身份凭据被替换或缺失，保守保留: identity={}，auxiliary={}，目标={}",
                        identityLink, auxiliaryLink, committedFile);
                return;
            }
            if (!deleteCredentialAfterCommit(identityLink, committedFile, auxiliaryLink)) {
                return;
            }
            deleteCredentialAfterCommit(auxiliaryLink, committedFile, null);
        } catch (IOException | RuntimeException cleanupFailure) {
            LOGGER.warn(
                    "Mod 启停已提交，但身份凭据清理失败，保留必要凭据: identity={}，auxiliary={}，目标={}",
                    identityLink, auxiliaryLink, committedFile, cleanupFailure);
        } catch (Error cleanupFailure) {
            LOGGER.warn(
                    "Mod 启停已提交，但身份凭据清理出现错误，保留必要凭据: identity={}，auxiliary={}，目标={}",
                    identityLink, auxiliaryLink, committedFile, cleanupFailure);
            throw cleanupFailure;
        }
    }

    private static boolean deleteCredentialAfterCommit(
            Path credential,
            Path ownerFile,
            Path otherWitness
    ) {
        try {
            if (!areSameRegularFile(credential, ownerFile)) {
                LOGGER.warn("Mod 启停已提交，但身份凭据所有权已变化，拒绝删除: {}", credential);
                return false;
            }
            if (otherWitness != null && !areSameRegularFile(credential, otherWitness)) {
                LOGGER.warn("Mod 启停已提交，但身份凭据与其他凭据不一致，拒绝删除: {}", credential);
                return false;
            }
            Files.delete(credential);
            return true;
        } catch (IOException | RuntimeException cleanupFailure) {
            LOGGER.warn("Mod 启停已提交，但身份凭据删除失败，保留路径: {}",
                    credential, cleanupFailure);
            return false;
        }
    }

    private static boolean credentialsMatch(
            Path ownerFile,
            Path identityLink,
            Path auxiliaryLink
    ) throws IOException {
        if (ownerFile == null || identityLink == null || auxiliaryLink == null) {
            return false;
        }
        if (!isRegularFileNoFollow(ownerFile)
                || !isRegularFileNoFollow(identityLink)
                || !isRegularFileNoFollow(auxiliaryLink)) {
            return false;
        }
        return sameFileIfPresent(ownerFile, identityLink)
                && sameFileIfPresent(ownerFile, auxiliaryLink)
                && sameFileIfPresent(identityLink, auxiliaryLink);
    }

    private static boolean areSameRegularFile(Path first, Path second) throws IOException {
        return isRegularFileNoFollow(first)
                && isRegularFileNoFollow(second)
                && sameFileIfPresent(first, second);
    }

    private static boolean isRegularFileNoFollow(Path path) throws IOException {
        try {
            BasicFileAttributes attributes = Files.readAttributes(
                    path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return attributes.isRegularFile() && !attributes.isSymbolicLink();
        } catch (NoSuchFileException e) {
            return false;
        }
    }

    private static boolean sameFileIfPresent(Path first, Path second) throws IOException {
        try {
            return Files.isSameFile(first, second);
        } catch (NoSuchFileException e) {
            return false;
        }
    }

    private static void requireOpenSourceChannel(ModFileIdentity identity) throws IOException {
        if (!identity.sourceChannel().isOpen()) {
            throw new IOException("Mod 源文件只读句柄已关闭: " + identity.originalSource());
        }
    }

    private static void closeChannelAfterFailure(ModFileIdentity identity, Throwable primary) {
        closeChannelAfterFailure(identity.originalSource(), identity.sourceChannel(), primary);
    }

    private static void closeChannelAfterFailure(
            Path source,
            FileChannel channel,
            Throwable primary
    ) {
        try {
            channel.close();
        } catch (IOException | RuntimeException | Error closeFailure) {
            addSuppressed(primary, closeFailure);
            LOGGER.warn("无法关闭 Mod 源文件只读句柄: {}", source, closeFailure);
        }
    }

    private static void closeChannelAfterCommit(ModFileIdentity identity) {
        try {
            identity.sourceChannel().close();
        } catch (IOException | RuntimeException closeFailure) {
            LOGGER.warn(
                    "Mod 启停已提交，但关闭源文件只读句柄失败: {}",
                    identity.originalSource(), closeFailure);
        } catch (Error closeFailure) {
            LOGGER.warn(
                    "Mod 启停已提交，但关闭源文件只读句柄出现错误: {}",
                    identity.originalSource(), closeFailure);
            throw closeFailure;
        }
    }

    private static String sha256(FileChannel channel) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
        ByteBuffer buffer = ByteBuffer.allocate(8192);
        channel.position(0);
        while (true) {
            int read = channel.read(buffer);
            if (read < 0) {
                break;
            }
            buffer.flip();
            digest.update(buffer);
            buffer.clear();
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void addSuppressed(Throwable primary, Throwable secondary) {
        if (secondary == null || secondary == primary) {
            return;
        }
        for (Throwable existing : primary.getSuppressed()) {
            if (existing == secondary) {
                return;
            }
        }
        primary.addSuppressed(secondary);
    }
}
