package org.chs.camlauncher.backend.settings;

import java.io.IOException;
import java.nio.file.Path;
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
            String currentRaw
    ) {
        LegacyModStateCodec.Decoded legacy() {
            return LegacyModStateCodec.decode(legacyRaw);
        }

        ModStateSnapshotCodec.Decoded current() {
            return ModStateSnapshotCodec.decode(currentRaw);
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

    void setModDisabled(Path gameDirectory, String instanceId, String fileName,
                        boolean disabled) throws IOException {
        Objects.requireNonNull(fileName, "fileName");
        updateModState(gameDirectory, instanceId, null, fileName, disabled);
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
        return store.computeStrict(properties -> {
            StateInputs actual = inputsFrom(properties);
            if (!Objects.equals(expected.legacyRaw(), actual.legacyRaw())
                    || !Objects.equals(expected.currentRaw(), actual.currentRaw())) {
                return new SettingsStore.StrictComputed<>(
                        CommitResult.STALE, false, false);
            }

            LegacyModStateCodec.Decoded legacy = actual.legacy();
            switch (legacy.status()) {
                case PARTIAL -> throw new IOException("旧 Mod 状态配置部分损坏，拒绝覆盖");
                case INVALID -> throw new IOException("旧 Mod 状态配置损坏，拒绝覆盖");
                case ABSENT, VALID -> {
                }
            }

            ModStateSnapshotCodec.Decoded current = actual.current();
            ModStateSnapshot currentSnapshot = switch (current.status()) {
                case ABSENT -> ModStateSnapshot.empty();
                case VALID -> current.snapshot().orElseThrow();
                case INVALID -> throw new IOException("新 Mod 状态配置损坏，拒绝覆盖");
                case UNSUPPORTED_VERSION -> throw new IOException(
                        "新 Mod 状态配置版本不受支持，拒绝覆盖");
            };
            if (currentSnapshot.equals(next)) {
                return new SettingsStore.StrictComputed<>(
                        CommitResult.UNCHANGED, false, false);
            }

            String encoded;
            try {
                encoded = ModStateSnapshotCodec.encode(next);
            } catch (IllegalArgumentException e) {
                throw new IOException("Mod 状态快照包含无法无损编码的路径", e);
            }
            ModStateSnapshotCodec.Decoded roundTrip =
                    ModStateSnapshotCodec.decode(encoded);
            if (roundTrip.status() != ModStateSnapshotCodec.Status.VALID
                    || !roundTrip.snapshot().orElseThrow().equals(next)) {
                throw new IOException("Mod 状态快照编码回读校验失败");
            }

            properties.setProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY, encoded);
            return new SettingsStore.StrictComputed<>(
                    CommitResult.WRITTEN, true, true);
        });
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
                properties.getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
    }
}
