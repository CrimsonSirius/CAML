package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Java 选择模式、当前路径、手动添加和禁用列表。
 */
final class JavaSettingsRepository {
    private final SettingsStore store;

    JavaSettingsRepository(SettingsStore store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    JavaSelectionMode javaSelectionMode() throws IOException {
        return JavaSelectionMode.fromStored(
                store.load().getProperty(SettingsSchema.JAVA_SELECTION_MODE_KEY));
    }

    Optional<Path> selectedJavaPath() throws IOException {
        return SettingsCodec.parsePath(
                store.load().getProperty(SettingsSchema.SELECTED_JAVA_PATH_KEY));
    }

    List<Path> manualJavaPaths() throws IOException {
        String raw = store.load().getProperty(SettingsSchema.MANUAL_JAVA_PATHS_KEY);
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<Path> paths = new ArrayList<>();
        for (String line : raw.split("\\R")) {
            SettingsCodec.parsePath(line).ifPresent(paths::add);
        }
        return List.copyOf(paths);
    }

    void addManualJavaPath(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        String value = path.toAbsolutePath().normalize().toString();
        store.update(properties -> {
            List<String> values = new ArrayList<>();
            String raw = properties.getProperty(SettingsSchema.MANUAL_JAVA_PATHS_KEY);
            if (raw != null && !raw.isBlank()) {
                for (String line : raw.split("\\R")) {
                    if (!line.isBlank()) {
                        values.add(line.trim());
                    }
                }
            }
            if (values.stream().noneMatch(value::equals)) {
                values.add(value);
            }
            properties.setProperty(SettingsSchema.MANUAL_JAVA_PATHS_KEY, String.join("\n", values));
        });
    }

    List<Path> disabledJavaPaths() throws IOException {
        String raw = store.load().getProperty(SettingsSchema.DISABLED_JAVA_PATHS_KEY);
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<Path> paths = new ArrayList<>();
        for (String line : raw.split("\\R")) {
            SettingsCodec.parsePath(line).ifPresent(paths::add);
        }
        return List.copyOf(paths);
    }

    void setJavaDisabled(Path path, boolean disabled) throws IOException {
        Objects.requireNonNull(path, "path");
        String value = path.toAbsolutePath().normalize().toString();
        store.update(properties -> {
            List<String> values = new ArrayList<>();
            String raw = properties.getProperty(SettingsSchema.DISABLED_JAVA_PATHS_KEY);
            if (raw != null && !raw.isBlank()) {
                for (String line : raw.split("\\R")) {
                    if (!line.isBlank()) {
                        values.add(line.trim());
                    }
                }
            }
            values.removeIf(value::equals);
            if (disabled) {
                values.add(value);
            }
            if (values.isEmpty()) {
                properties.remove(SettingsSchema.DISABLED_JAVA_PATHS_KEY);
            } else {
                properties.setProperty(
                        SettingsSchema.DISABLED_JAVA_PATHS_KEY, String.join("\n", values));
            }
        });
    }

    void setJavaSelection(JavaSelectionMode mode, Path selectedJavaPath) throws IOException {
        Objects.requireNonNull(mode, "mode");
        store.update(properties -> {
            properties.setProperty(SettingsSchema.JAVA_SELECTION_MODE_KEY, mode.storedName());
            if (selectedJavaPath == null) {
                properties.remove(SettingsSchema.SELECTED_JAVA_PATH_KEY);
            } else {
                properties.setProperty(SettingsSchema.SELECTED_JAVA_PATH_KEY,
                        selectedJavaPath.toAbsolutePath().normalize().toString());
            }
        });
    }
}
