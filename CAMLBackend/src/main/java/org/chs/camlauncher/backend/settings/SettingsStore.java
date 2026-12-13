package org.chs.camlauncher.backend.settings;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * settings.properties 的并发访问与原子持久化。
 */
final class SettingsStore {
    private static final Logger LOGGER = LogManager.getLogger(SettingsStore.class);

    private final Path settingsFile;
    private final Object writeLock = new Object();

    SettingsStore(Path dataDirectory) {
        this.settingsFile = dataDirectory.resolve("settings.properties");
    }

    Properties load() throws IOException {
        synchronized (writeLock) {
            return loadLocked();
        }
    }

    void update(Consumer<Properties> change) throws IOException {
        synchronized (writeLock) {
            Properties properties = loadLocked();
            change.accept(properties);
            storeLocked(properties);
        }
    }

    <T> T compute(Function<Properties, Computed<T>> change) throws IOException {
        synchronized (writeLock) {
            Properties properties = loadLocked();
            Computed<T> result = change.apply(properties);
            if (result.writeBack()) {
                storeLocked(properties);
            }
            return result.value();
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
        Files.move(settingsFile, backup);
        LOGGER.warn("设置文件损坏，已备份到 {} 并使用默认值", backup, cause);
    }

    private void storeLocked(Properties properties) throws IOException {
        Path parent = settingsFile.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, "caml-settings-", ".tmp");
        try {
            try (OutputStream output = Files.newOutputStream(temporary)) {
                properties.store(output, "CAML settings");
            }
            try {
                Files.move(temporary, settingsFile,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, settingsFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    record Computed<T>(T value, boolean writeBack) {
    }
}
