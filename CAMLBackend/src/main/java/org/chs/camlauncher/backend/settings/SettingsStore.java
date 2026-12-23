package org.chs.camlauncher.backend.settings;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.io.AtomicFiles;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * settings.properties 的并发访问与原子持久化。
 */
final class SettingsStore {
    private static final Logger LOGGER = LogManager.getLogger(SettingsStore.class);
    private static final String STRICT_TEMP_PREFIX = ".caml-settings-";
    private static final String BACKUP_TEMP_PREFIX = ".caml-settings-backup-";
    private static final String TEMP_SUFFIX = ".tmp";

    private final Path settingsFile;
    private final Object writeLock = new Object();
    private boolean strictOperationActive;
    private final TemporaryFileWriter temporaryFileWriter;
    private final StrictPublisher strictPublisher;
    private final BackupTargetProvider backupTargetProvider;

    SettingsStore(Path dataDirectory) {
        this(
                dataDirectory,
                (file, content) -> Files.write(file, content),
                (source, target) -> Files.move(
                        source,
                        target,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING),
                SettingsStore::defaultBackupTarget
        );
    }

    SettingsStore(
            Path dataDirectory,
            TemporaryFileWriter temporaryFileWriter,
            StrictPublisher strictPublisher,
            BackupTargetProvider backupTargetProvider
    ) {
        this.settingsFile = dataDirectory.resolve("settings.properties");
        this.temporaryFileWriter = Objects.requireNonNull(
                temporaryFileWriter, "temporaryFileWriter");
        this.strictPublisher = Objects.requireNonNull(strictPublisher, "strictPublisher");
        this.backupTargetProvider = Objects.requireNonNull(
                backupTargetProvider, "backupTargetProvider");
    }

    Properties load() throws IOException {
        synchronized (writeLock) {
            return loadLocked();
        }
    }

    void update(Consumer<Properties> change) throws IOException {
        synchronized (writeLock) {
            ensureNoStrictOperationActive();
            Properties properties = loadLocked();
            change.accept(properties);
            storeLocked(properties);
        }
    }

    <T> T compute(Function<Properties, Computed<T>> change) throws IOException {
        synchronized (writeLock) {
            ensureNoStrictOperationActive();
            Properties properties = loadLocked();
            Computed<T> result = change.apply(properties);
            if (result.writeBack()) {
                storeLocked(properties);
            }
            return result.value();
        }
    }

    Properties loadStrict() throws IOException {
        synchronized (writeLock) {
            return copyProperties(loadStrictLocked().properties());
        }
    }

    <T> T computeStrict(StrictChange<T> change) throws IOException {
        Objects.requireNonNull(change, "change");
        if (Thread.holdsLock(writeLock)) {
            throw new IllegalStateException("不允许嵌套严格配置写事务");
        }
        synchronized (writeLock) {
            strictOperationActive = true;
            try {
                StrictDocument document = loadStrictLocked();
                Properties working = copyProperties(document.properties());
                StrictComputed<T> result = Objects.requireNonNull(
                        change.apply(working), "result");
                if (!result.writeBack()) {
                    return result.value();
                }
                validateStrictEntries(working);
                byte[] serialized = serializeStrict(working);
                Properties reparsed = parseStrictProperties(serialized);
                if (!sameProperties(working, reparsed)) {
                    throw new IOException("设置序列化结果校验失败");
                }
                if (sameProperties(document.properties(), working)) {
                    return result.value();
                }
                if (result.backupBeforeWrite() && document.existed()) {
                    createBackupLocked(document.originalBytes());
                }
                publishStrictLocked(serialized);
                return result.value();
            } finally {
                strictOperationActive = false;
            }
        }
    }

    private void ensureNoStrictOperationActive() {
        if (strictOperationActive) {
            throw new IllegalStateException("严格配置事务期间禁止嵌套写入");
        }
    }

    private Properties loadLocked() throws IOException {
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(settingsFile)) {
            properties.load(input);
        } catch (NoSuchFileException missing) {
            return properties;
        } catch (IllegalArgumentException corrupt) {
            try {
                quarantineCorruptFile(corrupt);
            } catch (IOException quarantineFailure) {
                quarantineFailure.addSuppressed(corrupt);
                throw quarantineFailure;
            }
            return new Properties();
        }
        return properties;
    }

    private void quarantineCorruptFile(Throwable cause) throws IOException {
        Path backup = settingsFile.resolveSibling(
                "settings.properties.corrupt-" + System.currentTimeMillis());
        AtomicFiles.createOnly(settingsFile, backup);
        LOGGER.warn("设置文件损坏，已备份到 {} 并使用默认值", backup, cause);
    }

    private void storeLocked(Properties properties) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        properties.store(output, "CAML settings");
        AtomicFiles.writeBytes(settingsFile, output.toByteArray());
    }

    private StrictDocument loadStrictLocked() throws IOException {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(
                    settingsFile,
                    BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS
            );
        } catch (NoSuchFileException missing) {
            return new StrictDocument(new Properties(), new byte[0], false);
        } catch (IOException | SecurityException e) {
            throw new IOException("无法读取设置文件状态: " + settingsFile, e);
        }
        if (attributes.isSymbolicLink()) {
            throw new IOException("设置文件不能是符号链接: " + settingsFile);
        }
        if (!attributes.isRegularFile()) {
            throw new IOException("设置文件不是普通文件: " + settingsFile);
        }
        byte[] originalBytes;
        try (InputStream input = Files.newInputStream(
                settingsFile,
                StandardOpenOption.READ,
                LinkOption.NOFOLLOW_LINKS)) {
            originalBytes = input.readAllBytes();
        } catch (IOException | SecurityException e) {
            throw new IOException("无法读取设置文件: " + settingsFile, e);
        }
        return new StrictDocument(parseStrictProperties(originalBytes), originalBytes, true);
    }

    private static Properties parseStrictProperties(byte[] originalBytes) throws IOException {
        StrictProperties parsed = new StrictProperties();
        try (InputStream input = new ByteArrayInputStream(originalBytes)) {
            parsed.load(input);
        } catch (DuplicatePropertyException e) {
            throw new IOException("设置文件包含重复属性", e);
        } catch (IllegalArgumentException e) {
            throw new IOException("设置文件格式损坏", e);
        }
        return parsed;
    }

    private static Properties copyProperties(Properties source) {
        Properties copy = new Properties();
        copy.putAll(source);
        return copy;
    }

    private static void validateStrictEntries(Properties properties) throws IOException {
        for (Map.Entry<Object, Object> entry : properties.entrySet()) {
            if (!(entry.getKey() instanceof String)
                    || !(entry.getValue() instanceof String)) {
                throw new IOException("设置属性名和值必须是字符串");
            }
        }
    }

    private static byte[] serializeStrict(Properties properties) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        properties.store(output, "CAML settings");
        return output.toByteArray();
    }

    private static boolean sameProperties(Properties left, Properties right) {
        if (left.size() != right.size()) {
            return false;
        }
        for (Map.Entry<Object, Object> entry : left.entrySet()) {
            Object key = entry.getKey();
            if (!right.containsKey(key)
                    || !Objects.equals(entry.getValue(), right.get(key))) {
                return false;
            }
        }
        return true;
    }

    private void createBackupLocked(byte[] originalBytes) throws IOException {
        Path parent = strictParent();
        Path backupTarget = Objects.requireNonNull(
                backupTargetProvider.nextTarget(settingsFile), "backupTarget");
        Path targetParent = backupTarget.toAbsolutePath().normalize().getParent();
        if (targetParent == null || !parent.equals(targetParent)) {
            throw new IOException("备份目标必须与原配置位于同一目录: " + backupTarget);
        }
        Path temporary = Files.createTempFile(
                parent, BACKUP_TEMP_PREFIX, TEMP_SUFFIX);
        try {
            restrictOwnerOnly(temporary);
            temporaryFileWriter.write(temporary, originalBytes);
            AtomicFiles.createOnly(temporary, backupTarget);
        } catch (IOException | RuntimeException | Error e) {
            deleteTemporarySuppressing(temporary, e);
            throw e;
        }
    }

    private void publishStrictLocked(byte[] content) throws IOException {
        Path parent = strictParent();
        try {
            Files.createDirectories(parent);
        } catch (IOException | SecurityException e) {
            throw new IOException("无法创建设置目录: " + parent, e);
        }
        Path temporary = Files.createTempFile(
                parent, STRICT_TEMP_PREFIX, TEMP_SUFFIX);
        try {
            restrictOwnerOnly(temporary);
            temporaryFileWriter.write(temporary, content);
            strictPublisher.publish(temporary, settingsFile);
        } catch (IOException | RuntimeException | Error e) {
            deleteTemporarySuppressing(temporary, e);
            throw e;
        }
    }

    private Path strictParent() throws IOException {
        Path parent = settingsFile.toAbsolutePath().normalize().getParent();
        if (parent == null) {
            throw new IOException("设置文件没有父目录: " + settingsFile);
        }
        return parent;
    }

    private static void restrictOwnerOnly(Path file) throws IOException {
        try {
            Files.setPosixFilePermissions(file, Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException ignored) {
            // 非 POSIX 文件系统由平台默认权限保护。
        }
    }

    private static void deleteTemporarySuppressing(Path temporary, Throwable primary) {
        try {
            Files.deleteIfExists(temporary);
        } catch (IOException | RuntimeException | Error cleanupFailure) {
            if (cleanupFailure != primary) {
                primary.addSuppressed(cleanupFailure);
            }
        }
    }

    private static Path defaultBackupTarget(Path settingsFile) {
        return settingsFile.resolveSibling(
                "settings.properties.pre-update-" + UUID.randomUUID() + ".bak");
    }

    record Computed<T>(T value, boolean writeBack) {
    }

    @FunctionalInterface
    interface StrictChange<T> {
        StrictComputed<T> apply(Properties properties) throws IOException;
    }

    record StrictComputed<T>(
            T value,
            boolean writeBack,
            boolean backupBeforeWrite
    ) {
        StrictComputed {
            if (!writeBack && backupBeforeWrite) {
                throw new IllegalArgumentException("writeBack=false 时不能要求备份");
            }
        }
    }

    @FunctionalInterface
    interface TemporaryFileWriter {
        void write(Path file, byte[] content) throws IOException;
    }

    @FunctionalInterface
    interface StrictPublisher {
        void publish(Path source, Path target) throws IOException;
    }

    @FunctionalInterface
    interface BackupTargetProvider {
        Path nextTarget(Path settingsFile);
    }

    private record StrictDocument(
            Properties properties,
            byte[] originalBytes,
            boolean existed
    ) {
        private StrictDocument {
            Objects.requireNonNull(properties, "properties");
            originalBytes = Objects.requireNonNull(originalBytes, "originalBytes").clone();
        }
    }

    private static final class StrictProperties extends Properties {
        private static final long serialVersionUID = 1L;

        @Override
        public synchronized Object put(Object key, Object value) {
            if (containsKey(key)) {
                throw new DuplicatePropertyException();
            }
            return super.put(key, value);
        }
    }

    private static final class DuplicatePropertyException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private DuplicatePropertyException() {
            super("设置文件包含重复属性");
        }
    }
}
