package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.instance.content.ContentFileResolver;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;

/**
 * 每个实例的 Mod 禁用状态。
 */
final class ModStateSettingsRepository {
    private final SettingsStore store;

    ModStateSettingsRepository(SettingsStore store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    record StateInputs(
            String legacyRaw,
            String currentRaw,
            String historyRaw
    ) {
        StateInputs(String legacyRaw, String currentRaw) {
            this(legacyRaw, currentRaw, null);
        }

        LegacyModStateCodec.Decoded legacy() {
            return LegacyModStateCodec.decode(legacyRaw);
        }

        ModStateSnapshotCodec.Decoded current() {
            return ModStateSnapshotCodec.decode(currentRaw);
        }

        ModStateMigrationHistoryCodec.Decoded history() {
            return ModStateMigrationHistoryCodec.decode(historyRaw);
        }
    }

    enum CommitResult {
        WRITTEN,
        UNCHANGED,
        STALE
    }

    Set<String> disabledMods(Path gameDirectory, String instanceId) throws IOException {
        return LegacyModStateCodec.disabledMods(
                store.load().getProperty(SettingsSchema.DISABLED_MODS_KEY),
                SettingsCodec.instanceKey(gameDirectory, instanceId));
    }

    Set<String> configuredDisabledModsForDirectory(
            Path gameDirectory,
            String instanceId,
            Path modsDirectory
    ) throws IOException {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Objects.requireNonNull(instanceId, "instanceId");
        Objects.requireNonNull(modsDirectory, "modsDirectory");
        StateInputs inputs = readStateInputs();
        LegacyModStateCodec.Decoded legacy = inputs.legacy();
        validateLegacy(legacy);
        ModStateSnapshot snapshot = requireSnapshot(inputs.current());
        ModStateMigrationHistory history = requireHistory(inputs.history());

        String instanceKey = SettingsCodec.instanceKey(gameDirectory, instanceId);
        Set<String> disabled = new LinkedHashSet<>();
        List<String> legacyFiles = legacy.states().get(instanceKey);
        if (legacyFiles != null) {
            disabled.addAll(legacyFiles);
        }
        for (LegacyModEntryKey processed : history.processed()) {
            if (processed.legacyInstanceKey().equals(instanceKey)) {
                disabled.remove(processed.legacyFileName());
            }
        }
        for (Map.Entry<String, ModEnabledState> entry
                : snapshot.statesForDirectory(modsDirectory).entrySet()) {
            switch (entry.getValue()) {
                case DISABLED -> disabled.add(entry.getKey());
                case ENABLED -> disabled.remove(entry.getKey());
            }
        }
        return Collections.unmodifiableSet(disabled);
    }

    void setModDisabled(Path gameDirectory, String instanceId, String fileName,
                        boolean disabled) throws IOException {
        Objects.requireNonNull(fileName, "fileName");
        updateModState(gameDirectory, instanceId, null, fileName, disabled);
    }

    CommitResult setModDisabledForDirectory(
            Path modsDirectory,
            String baseFileName,
            boolean disabled
    ) throws IOException {
        ModStateKey key = validateExplicitKey(modsDirectory, baseFileName);
        ModEnabledState desired = disabled
                ? ModEnabledState.DISABLED
                : ModEnabledState.ENABLED;
        return store.computeStrict(properties -> {
            StateInputs actual = inputsFrom(properties);

            validateLegacy(actual.legacy());

            ModStateSnapshot current = requireSnapshot(actual.current());

            requireHistory(actual.history());

            if (current.find(key).orElse(null) == desired) {
                return new SettingsStore.StrictComputed<>(
                        CommitResult.UNCHANGED,
                        false,
                        false);
            }

            ModStateSnapshot next = current.with(key, desired);

            String encoded = encodeSnapshotChecked(next);

            properties.setProperty(
                    SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                    encoded);

            return new SettingsStore.StrictComputed<>(
                    CommitResult.WRITTEN,
                    true,
                    actual.currentRaw() == null);
        });
    }

    CommitResult replaceModStateForDirectory(
            Path modsDirectory,
            String oldBaseFileName,
            String newBaseFileName,
            boolean disabled
    ) throws IOException {
        ModStateKey oldKey = validateExplicitKey(modsDirectory, oldBaseFileName);
        ModStateKey newKey = validateExplicitKey(modsDirectory, newBaseFileName);
        ModEnabledState desired = disabled
                ? ModEnabledState.DISABLED
                : ModEnabledState.ENABLED;
        return store.computeStrict(properties -> {
            StateInputs actual = inputsFrom(properties);

            validateLegacy(actual.legacy());

            ModStateSnapshot current = requireSnapshot(actual.current());

            requireHistory(actual.history());

            ModStateSnapshot next;
            try {
                next = current.replace(oldKey, newKey, desired);
            } catch (IllegalStateException conflict) {
                throw new IOException(
                        "目标 Mod 状态已存在: " + newKey.baseFileName(),
                        conflict);
            }

            if (next.equals(current)) {
                return new SettingsStore.StrictComputed<>(
                        CommitResult.UNCHANGED,
                        false,
                        false);
            }

            String encoded = encodeSnapshotChecked(next);

            properties.setProperty(
                    SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                    encoded);

            return new SettingsStore.StrictComputed<>(
                    CommitResult.WRITTEN,
                    true,
                    actual.currentRaw() == null);
        });
    }

    void replaceModState(Path gameDirectory, String instanceId,
                         String oldFileName, String newFileName, boolean disabled)
            throws IOException {
        Objects.requireNonNull(oldFileName, "oldFileName");
        Objects.requireNonNull(newFileName, "newFileName");
        updateModState(gameDirectory, instanceId, oldFileName, newFileName, disabled);
    }

    StateInputs readStateInputs() throws IOException {
        return inputsFrom(store.loadStrict());
    }

    CommitResult commitSnapshotIfUnchanged(
            StateInputs expected,
            ModStateSnapshot next
    ) throws IOException {
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(next, "next");
        return commitMigrationIfUnchanged(
                expected, next, ModStateMigrationHistory.empty());
    }

    CommitResult commitMigrationIfUnchanged(
            StateInputs expected,
            ModStateSnapshot nextSnapshot,
            ModStateMigrationHistory additions
    ) throws IOException {
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(nextSnapshot, "nextSnapshot");
        Objects.requireNonNull(additions, "additions");
        return store.computeStrict(properties -> {
            StateInputs actual = inputsFrom(properties);
            if (!Objects.equals(expected.legacyRaw(), actual.legacyRaw())
                    || !Objects.equals(expected.currentRaw(), actual.currentRaw())
                    || !Objects.equals(expected.historyRaw(), actual.historyRaw())) {
                return new SettingsStore.StrictComputed<>(
                        CommitResult.STALE, false, false);
            }

            validateLegacy(actual.legacy());
            ModStateSnapshot currentSnapshot = requireSnapshot(actual.current());
            ModStateMigrationHistory currentHistory = requireHistory(actual.history());
            ModStateMigrationHistory nextHistory =
                    currentHistory.withAll(additions.processed());

            boolean snapshotChanged = !currentSnapshot.equals(nextSnapshot);
            boolean historyChanged = !currentHistory.equals(nextHistory);
            if (!snapshotChanged && !historyChanged) {
                return new SettingsStore.StrictComputed<>(
                        CommitResult.UNCHANGED, false, false);
            }

            String encodedSnapshot = snapshotChanged
                    ? encodeSnapshotChecked(nextSnapshot)
                    : null;
            String encodedHistory = historyChanged
                    ? encodeHistoryChecked(nextHistory)
                    : null;

            if (snapshotChanged) {
                properties.setProperty(
                        SettingsSchema.MOD_STATE_SNAPSHOT_KEY, encodedSnapshot);
            }
            if (historyChanged) {
                properties.setProperty(
                        SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                        encodedHistory);
            }
            return new SettingsStore.StrictComputed<>(
                    CommitResult.WRITTEN, true, true);
        });
    }

    private static void validateLegacy(LegacyModStateCodec.Decoded legacy)
            throws IOException {
        switch (legacy.status()) {
            case PARTIAL -> throw new IOException("旧 Mod 状态配置部分损坏，拒绝覆盖");
            case INVALID -> throw new IOException("旧 Mod 状态配置损坏，拒绝覆盖");
            case ABSENT, VALID -> {
            }
        }
    }

    private static ModStateSnapshot requireSnapshot(
            ModStateSnapshotCodec.Decoded current
    ) throws IOException {
        return switch (current.status()) {
            case ABSENT -> ModStateSnapshot.empty();
            case VALID -> current.snapshot().orElseThrow();
            case INVALID -> throw new IOException("新 Mod 状态配置损坏，拒绝覆盖");
            case UNSUPPORTED_VERSION -> throw new IOException(
                    "新 Mod 状态配置版本不受支持，拒绝覆盖");
        };
    }

    private static ModStateMigrationHistory requireHistory(
            ModStateMigrationHistoryCodec.Decoded history
    ) throws IOException {
        return switch (history.status()) {
            case ABSENT -> ModStateMigrationHistory.empty();
            case VALID -> history.history().orElseThrow();
            case INVALID -> throw new IOException("Mod 迁移历史配置损坏，拒绝覆盖");
            case UNSUPPORTED_VERSION -> throw new IOException(
                    "Mod 迁移历史配置版本不受支持，拒绝覆盖");
        };
    }

    private static String encodeSnapshotChecked(ModStateSnapshot snapshot)
            throws IOException {
        String encoded;
        try {
            encoded = ModStateSnapshotCodec.encode(snapshot);
        } catch (IllegalArgumentException e) {
            throw new IOException("Mod 状态快照包含无法无损编码的路径", e);
        }
        ModStateSnapshotCodec.Decoded roundTrip =
                ModStateSnapshotCodec.decode(encoded);
        if (roundTrip.status() != ModStateSnapshotCodec.Status.VALID
                || !roundTrip.snapshot().orElseThrow().equals(snapshot)) {
            throw new IOException("Mod 状态快照编码回读校验失败");
        }
        return encoded;
    }

    private static String encodeHistoryChecked(ModStateMigrationHistory history)
            throws IOException {
        String encoded = ModStateMigrationHistoryCodec.encode(history);
        ModStateMigrationHistoryCodec.Decoded roundTrip =
                ModStateMigrationHistoryCodec.decode(encoded);
        if (roundTrip.status() != ModStateMigrationHistoryCodec.Status.VALID
                || !roundTrip.history().orElseThrow().equals(history)) {
            throw new IOException("Mod 迁移历史编码回读校验失败");
        }
        return encoded;
    }

    private static ModStateKey validateExplicitKey(
            Path modsDirectory,
            String baseFileName
    ) {
        Objects.requireNonNull(modsDirectory, "modsDirectory");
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

        ModStateKey key = ModStateKey.of(modsDirectory, baseFileName);
        if (!key.baseFileName().equals(baseFileName)) {
            throw new IllegalArgumentException("基础文件名身份发生变化: " + baseFileName);
        }
        return key;
    }

    private static boolean isAsciiDriveLetter(char c) {
        return (c >= 'A' && c <= 'Z')
                || (c >= 'a' && c <= 'z');
    }

    private void updateModState(Path gameDirectory, String instanceId,
                                String oldFileName, String newFileName, boolean disabled)
            throws IOException {
        try {
            store.update(properties -> SettingsCodec.updateModState(
                    properties, gameDirectory, instanceId,
                    oldFileName, newFileName, disabled));
        } catch (LegacyModStateCodec.InvalidStateException e) {
            throw new IOException(
                    "Mod 禁用状态配置损坏，已拒绝覆盖原始记录", e);
        }
    }

    private static StateInputs inputsFrom(Properties properties) {
        Objects.requireNonNull(properties, "properties");
        return new StateInputs(
                properties.getProperty(SettingsSchema.DISABLED_MODS_KEY),
                properties.getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY),
                properties.getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
    }
}
