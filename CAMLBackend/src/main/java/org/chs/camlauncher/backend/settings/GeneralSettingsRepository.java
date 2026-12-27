package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;

import java.io.IOException;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;

/**
 * 内存、JVM、隔离、窗口、更新检查和最后启动实例。
 */
final class GeneralSettingsRepository {
    private final SettingsStore store;

    GeneralSettingsRepository(SettingsStore store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    int maxMemoryMb() throws IOException {
        String raw = store.load().getProperty(SettingsSchema.MAX_MEMORY_KEY);
        if (raw == null) {
            return SettingsSchema.DEFAULT_MAX_MEMORY_MB;
        }
        try {
            int value = Integer.parseInt(raw.trim());
            return value >= SettingsSchema.MIN_MAX_MEMORY_MB
                    ? value : SettingsSchema.DEFAULT_MAX_MEMORY_MB;
        } catch (NumberFormatException ignored) {
            return SettingsSchema.DEFAULT_MAX_MEMORY_MB;
        }
    }

    void setMaxMemoryMb(int value) throws IOException {
        if (value < SettingsSchema.MIN_MAX_MEMORY_MB) {
            throw new IllegalArgumentException(
                    "最大内存不能小于 " + SettingsSchema.MIN_MAX_MEMORY_MB + " MB");
        }
        store.update(properties -> properties.setProperty(
                SettingsSchema.MAX_MEMORY_KEY, Integer.toString(value)));
    }

    String jvmArguments() throws IOException {
        String raw = store.load().getProperty(SettingsSchema.JVM_ARGUMENTS_KEY);
        return raw == null ? SettingsSchema.DEFAULT_JVM_ARGUMENTS : raw.trim();
    }

    void setJvmArguments(String arguments) throws IOException {
        String normalized = arguments == null
                ? SettingsSchema.DEFAULT_JVM_ARGUMENTS : arguments.trim();
        store.update(properties -> {
            if (normalized.isEmpty()) {
                properties.remove(SettingsSchema.JVM_ARGUMENTS_KEY);
            } else {
                properties.setProperty(SettingsSchema.JVM_ARGUMENTS_KEY, normalized);
            }
        });
    }

    VersionIsolationMode versionIsolationMode() throws IOException {
        return parseVersionIsolationMode(
                store.load().getProperty(SettingsSchema.VERSION_ISOLATION_KEY));
    }

    VersionIsolationMode versionIsolationModeStrict() throws IOException {
        return parseVersionIsolationMode(
                store.loadStrict().getProperty(SettingsSchema.VERSION_ISOLATION_KEY));
    }

    private static VersionIsolationMode parseVersionIsolationMode(String raw) {
        if (raw == null) {
            return SettingsSchema.DEFAULT_VERSION_ISOLATION;
        }
        return switch (raw.trim().toLowerCase()) {
            case "full" -> VersionIsolationMode.FULL;
            case "none" -> VersionIsolationMode.NONE;
            default -> SettingsSchema.DEFAULT_VERSION_ISOLATION;
        };
    }

    void setVersionIsolationMode(VersionIsolationMode mode) throws IOException {
        Objects.requireNonNull(mode, "mode");
        store.update(properties -> properties.setProperty(
                SettingsSchema.VERSION_ISOLATION_KEY, mode.name().toLowerCase()));
    }

    UpdateCheckMode updateCheckMode() throws IOException {
        String raw = store.load().getProperty(SettingsSchema.UPDATE_CHECK_MODE_KEY);
        return raw == null ? SettingsSchema.DEFAULT_UPDATE_CHECK_MODE
                : UpdateCheckMode.fromStored(raw);
    }

    void setUpdateCheckMode(UpdateCheckMode mode) throws IOException {
        Objects.requireNonNull(mode, "mode");
        store.update(properties -> properties.setProperty(
                SettingsSchema.UPDATE_CHECK_MODE_KEY,
                mode.name().toLowerCase(Locale.ROOT)));
    }

    Optional<String> lastLaunchedInstanceId() throws IOException {
        String raw = store.load().getProperty(SettingsSchema.LAST_LAUNCHED_INSTANCE_KEY);
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(raw.trim());
    }

    void setLastLaunchedInstanceId(String instanceId) throws IOException {
        String value = Objects.requireNonNull(instanceId, "instanceId").trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("最后启动的实例不能为空");
        }
        store.update(properties -> properties.setProperty(
                SettingsSchema.LAST_LAUNCHED_INSTANCE_KEY, value));
    }

    Optional<WindowState> windowState() throws IOException {
        Properties properties = store.load();
        String x = properties.getProperty(SettingsSchema.WINDOW_X_KEY);
        String y = properties.getProperty(SettingsSchema.WINDOW_Y_KEY);
        String width = properties.getProperty(SettingsSchema.WINDOW_WIDTH_KEY);
        String height = properties.getProperty(SettingsSchema.WINDOW_HEIGHT_KEY);
        if (x == null || y == null || width == null || height == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(new WindowState(
                    Double.parseDouble(x.trim()),
                    Double.parseDouble(y.trim()),
                    Double.parseDouble(width.trim()),
                    Double.parseDouble(height.trim()),
                    Boolean.parseBoolean(properties.getProperty(
                            SettingsSchema.WINDOW_MAXIMIZED_KEY, "false"))
            ));
        } catch (IllegalArgumentException ignored) {
            return Optional.empty();
        }
    }

    void setWindowState(WindowState state) throws IOException {
        Objects.requireNonNull(state, "state");
        store.update(properties -> {
            properties.setProperty(SettingsSchema.WINDOW_X_KEY, Double.toString(state.x()));
            properties.setProperty(SettingsSchema.WINDOW_Y_KEY, Double.toString(state.y()));
            properties.setProperty(SettingsSchema.WINDOW_WIDTH_KEY, Double.toString(state.width()));
            properties.setProperty(SettingsSchema.WINDOW_HEIGHT_KEY, Double.toString(state.height()));
            properties.setProperty(SettingsSchema.WINDOW_MAXIMIZED_KEY,
                    Boolean.toString(state.maximized()));
        });
    }
}
