package org.chs.camlauncher.backend.loader.optifine;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.instance.install.ModDirectoryLock;
import org.chs.camlauncher.backend.io.AtomicFiles;
import org.chs.camlauncher.backend.io.DurableFiles;
import org.chs.camlauncher.backend.io.SafePaths;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * 共享 mods 目录中待发布的 OptiFine mod 文件。
 *
 * <p>FULL 隔离或没有 mod 产物时使用空操作实例；NONE 隔离先把产物复制到与目标同文件系统的
 * 唯一临时文件，等安装完成最后一次取消检查后再发布。正常失败只回滚本次创建且身份和内容
 * 仍然匹配的目标文件。</p>
 */
final class PendingOptiFineMod implements AutoCloseable {
    private static final Logger LOGGER = LogManager.getLogger(PendingOptiFineMod.class);
    private static final String TEMP_PREFIX = ".caml-optifine-mod-";
    private static final String TEMP_SUFFIX = ".tmp";
    private static final int DIRECTORY_LOCK_STRIPES = 64;
    private static final ReentrantLock[] DIRECTORY_LOCKS = createDirectoryLocks();
    private static final Map<Path, TargetState> TARGET_STATES = new ConcurrentHashMap<>();

    private final Path temporary;
    private final Path target;
    private final String sha256;
    private final FileIdentity temporaryIdentity;
    private final FileIdentityCapture identityCapture;
    private final FileDeleter fileDeleter;
    private TargetState joinedState;
    private boolean completed;
    private boolean published;
    private boolean closed;

    private PendingOptiFineMod(Path temporary, Path target, String sha256,
            FileIdentity temporaryIdentity, FileIdentityCapture identityCapture,
            FileDeleter fileDeleter) {
        this.temporary = temporary;
        this.target = target;
        this.sha256 = sha256;
        this.temporaryIdentity = temporaryIdentity;
        this.identityCapture = identityCapture;
        this.fileDeleter = fileDeleter;
    }

    private PendingOptiFineMod() {
        this(null, null, null, null, FileIdentity::capture, Files::deleteIfExists);
    }

    static PendingOptiFineMod noop() {
        return new PendingOptiFineMod();
    }

    static PendingOptiFineMod prepare(Path source, Path gameDirectory, Path target)
            throws IOException {
        return prepare(source, gameDirectory, target,
                FileIdentity::capture, Files::deleteIfExists);
    }

    static PendingOptiFineMod prepare(Path source, Path gameDirectory, Path target,
            FileIdentityCapture identityCapture) throws IOException {
        return prepare(source, gameDirectory, target, identityCapture, Files::deleteIfExists);
    }

    static PendingOptiFineMod prepare(Path source, Path gameDirectory, Path target,
            FileIdentityCapture identityCapture, FileDeleter fileDeleter) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(identityCapture, "identityCapture");
        Objects.requireNonNull(fileDeleter, "fileDeleter");
        Path normalizedGameDirectory = gameDirectory.toAbsolutePath().normalize();
        Path normalizedTarget = target.toAbsolutePath().normalize();
        if (!normalizedTarget.startsWith(normalizedGameDirectory)
                || normalizedTarget.equals(normalizedGameDirectory)) {
            throw new IllegalArgumentException("OptiFine 目标路径越出游戏目录: " + target);
        }
        Path targetParent = normalizedTarget.getParent();
        if (targetParent == null) {
            throw new IllegalArgumentException("OptiFine 目标路径没有父目录: " + target);
        }
        Path checkedTarget = SafePaths.resolveChild(
                targetParent, normalizedTarget.getFileName().toString(), "OptiFine mod file");
        if (!checkedTarget.equals(normalizedTarget)) {
            throw new IllegalArgumentException("OptiFine 目标路径无效: " + target);
        }
        if (!Files.isRegularFile(source)) {
            throw new IOException("OptiFine mod 产物不存在: " + source);
        }
        Files.createDirectories(normalizedGameDirectory);
        Path temporary = Files.createTempFile(
                normalizedGameDirectory, TEMP_PREFIX, TEMP_SUFFIX);
        try {
            Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING);
            String digest = sha256(temporary);
            FileIdentity identity = identityCapture.capture(temporary);
            return new PendingOptiFineMod(
                    temporary, normalizedTarget, digest, identity, identityCapture, fileDeleter);
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanupFailure) {
                e.addSuppressed(cleanupFailure);
            }
            throw e;
        }
    }

    void publishIfNeeded() throws IOException, InterruptedException {
        if (target == null || published) {
            return;
        }
        ReentrantLock lock = lockFor(target.getParent());
        lock.lockInterruptibly();
        try {
            if (published) {
                return;
            }
            publishUnderLock();
        } finally {
            lock.unlock();
        }
    }

    boolean requiresSharedDirectoryLock() {
        return target != null;
    }

    ModDirectoryLock acquirePublicationLock(DownloadCancellationToken token)
            throws IOException, InterruptedException {
        if (!requiresSharedDirectoryLock()) {
            return null;
        }
        return ModDirectoryLock.acquire(target.getParent(), token);
    }

    void markCommitted() {
        completed = true;
        TargetState state = joinedState;
        if (state == null) {
            return;
        }
        ReentrantLock lock = lockFor(target.getParent());
        lock.lock();
        try {
            state.retained = true;
        } finally {
            lock.unlock();
        }
    }

    private void publishUnderLock() throws IOException {
        Path modsDirectory = target.getParent();
        if (Files.exists(modsDirectory, LinkOption.NOFOLLOW_LINKS)
                && !Files.isDirectory(modsDirectory, LinkOption.NOFOLLOW_LINKS)) {
            throw conflict(modsDirectory.getFileName().toString());
        }
        if (Files.isDirectory(modsDirectory, LinkOption.NOFOLLOW_LINKS)) {
            try (Stream<Path> entries = Files.list(modsDirectory)) {
                for (Path entry : entries.toList()) {
                    String name = entry.getFileName().toString();
                    if (name.equals(target.getFileName().toString())) {
                        continue;
                    }
                    if (OptiFineModFileNames.isActiveOptiFineMod(name)) {
                        throw conflict(name);
                    }
                }
            }
        }
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                    || !sha256.equals(sha256(target))) {
                throw conflict(target.getFileName().toString());
            }
            joinExistingTarget();
            return;
        }
        try {
            AtomicFiles.createOnly(temporary, target);
        } catch (FileAlreadyExistsException exists) {
            if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                    && sha256.equals(sha256(target))) {
                joinExistingTarget();
                return;
            }
            throw conflict(target.getFileName().toString());
        }
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            LOGGER.warn("OptiFine mod 发布后的目标不是普通文件，保留目标文件: {}", target);
            markPublishedOwnershipUnknown();
            throw conflict(target.getFileName().toString());
        }
        FileIdentity publishedIdentity;
        try {
            publishedIdentity = identityCapture.capture(target);
        } catch (IOException e) {
            LOGGER.warn("无法确认 OptiFine mod 发布后的文件身份，保留目标文件: {}", target, e);
            markPublishedOwnershipUnknown();
            throw e;
        }
        String publishedSha256;
        try {
            publishedSha256 = sha256(target);
        } catch (IOException e) {
            LOGGER.warn("无法校验 OptiFine mod 发布后的文件内容，保留目标文件: {}", target, e);
            markPublishedOwnershipUnknown();
            throw e;
        }
        if (!sha256.equals(publishedSha256)) {
            LOGGER.warn("OptiFine mod 发布后的文件内容与临时文件不一致，保留目标文件: {}", target);
            markPublishedOwnershipUnknown();
            throw conflict(target.getFileName().toString());
        }
        if (temporaryIdentity == null
                || !temporaryIdentity.matchesAfterMove(publishedIdentity)) {
            LOGGER.warn("OptiFine mod 发布后的文件身份无法确认，保留目标文件并放弃删除权: {}", target);
            markPublishedOwnershipUnknown();
            return;
        }
        TargetState state = new TargetState();
        state.createdByTask = true;
        state.createdIdentity = publishedIdentity;
        state.createdSha256 = sha256;
        state.active.add(this);
        TARGET_STATES.put(target, state);
        joinedState = state;
        published = true;
    }

    private void joinExistingTarget() throws IOException {
        TargetState state = TARGET_STATES.get(target);
        if (state != null && state.createdByTask) {
            boolean identityMatches = false;
            try {
                identityMatches = state.createdIdentity != null
                        && state.createdIdentity.matches(target);
            } catch (IOException e) {
                LOGGER.warn("无法确认共享 OptiFine mod 的文件身份，保留目标文件: {}", target, e);
            }
            if (!identityMatches) {
                state = null;
            }
        }
        if (state == null) {
            state = new TargetState();
            TARGET_STATES.put(target, state);
        }
        state.active.add(this);
        joinedState = state;
        published = true;
    }

    private void markPublishedOwnershipUnknown() {
        TargetState state = new TargetState();
        state.active.add(this);
        TARGET_STATES.put(target, state);
        joinedState = state;
        published = true;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        IOException cleanupFailure = null;
        if (temporary != null) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException e) {
                cleanupFailure = e;
            }
        }
        if (target != null && published) {
            TargetState state = joinedState;
            if (state != null) {
                ReentrantLock lock = lockFor(target.getParent());
                lock.lock();
                boolean removeState = false;
                try {
                    boolean participant = state.active.remove(this);
                    if (completed) {
                        state.retained = true;
                    }
                    if (state.active.isEmpty()) {
                        removeState = true;
                        boolean current = TARGET_STATES.get(target) == state;
                        if (participant && current && !state.retained && state.createdByTask) {
                            boolean matched;
                            try {
                                matched = matchesCreatedFile(state);
                            } catch (IOException e) {
                                LOGGER.warn(
                                        "无法确认 OptiFine mod 文件身份，保留目标文件: {}", target, e);
                                matched = false;
                            }
                            if (matched) {
                                fileDeleter.deleteIfExists(target);
                                DurableFiles.forceDirectory(target.getParent());
                            } else if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                                LOGGER.warn(
                                        "OptiFine mod 文件身份或内容无法确认，保留目标文件: {}", target);
                            }
                        } else if (current && Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                            LOGGER.debug("保留共享 OptiFine mod: {}", target);
                        }
                    }
                } catch (IOException e) {
                    if (cleanupFailure == null) {
                        cleanupFailure = e;
                    } else {
                        cleanupFailure.addSuppressed(e);
                    }
                } finally {
                    if (removeState) {
                        TARGET_STATES.remove(target, state);
                    }
                    lock.unlock();
                }
            }
        }
        if (cleanupFailure != null) {
            LOGGER.warn("清理 OptiFine mod 临时文件失败: {}",
                    target != null ? target : temporary, cleanupFailure);
        }
    }

    private boolean matchesCreatedFile(TargetState state) throws IOException {
        if (state.createdIdentity == null || state.createdSha256 == null
                || !Files.exists(target, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        if (!state.createdIdentity.matches(target)
                || !state.createdSha256.equals(sha256(target))) {
            return false;
        }
        return state.createdIdentity.matches(target);
    }

    private static ReentrantLock lockFor(Path modsDirectory) {
        Path normalized = Objects.requireNonNull(modsDirectory, "modsDirectory")
                .toAbsolutePath().normalize();
        return DIRECTORY_LOCKS[Math.floorMod(normalized.hashCode(), DIRECTORY_LOCKS.length)];
    }

    private static ReentrantLock[] createDirectoryLocks() {
        ReentrantLock[] locks = new ReentrantLock[DIRECTORY_LOCK_STRIPES];
        for (int index = 0; index < locks.length; index++) {
            locks[index] = new ReentrantLock();
        }
        return locks;
    }

    private static BackendException conflict(String conflictingName) {
        return new BackendException(BackendError.of(
                "download.setup.optifineModConflict", conflictingName));
    }

    private static String sha256(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    @FunctionalInterface
    interface FileIdentityCapture {
        FileIdentity capture(Path file) throws IOException;
    }

    @FunctionalInterface
    interface FileDeleter {
        boolean deleteIfExists(Path file) throws IOException;
    }

    record FileIdentity(
            Object fileKey,
            long size,
            FileTime creationTime,
            FileTime lastModifiedTime
    ) {
        static FileIdentity capture(Path file) throws IOException {
            BasicFileAttributes attributes = Files.readAttributes(
                    file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return new FileIdentity(
                    attributes.fileKey(),
                    attributes.size(),
                    attributes.creationTime(),
                    attributes.lastModifiedTime()
            );
        }

        boolean matches(Path file) throws IOException {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
            return matchesIdentity(capture(file));
        }

        boolean matchesIdentity(FileIdentity other) {
            Objects.requireNonNull(other, "other");
            return Objects.equals(creationTime, other.creationTime())
                    && matchesAfterMove(other);
        }

        boolean matchesAfterMove(FileIdentity other) {
            Objects.requireNonNull(other, "other");
            if (fileKey != null || other.fileKey() != null) {
                return Objects.equals(fileKey, other.fileKey())
                        && size == other.size()
                        && Objects.equals(creationTime, other.creationTime())
                        && Objects.equals(lastModifiedTime, other.lastModifiedTime());
            }
            return size == other.size()
                    && Objects.equals(lastModifiedTime, other.lastModifiedTime());
        }
    }

    private static final class TargetState {
        private boolean createdByTask;
        private FileIdentity createdIdentity;
        private String createdSha256;
        private boolean retained;
        private final Set<PendingOptiFineMod> active =
                Collections.newSetFromMap(new IdentityHashMap<>());
    }
}
