package org.chs.camlauncher.backend.settings;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Set;

/**
 * 每个实例的 Mod 禁用状态。
 */
final class ModStateSettingsRepository {
    private final SettingsStore store;

    ModStateSettingsRepository(SettingsStore store) {
        this.store = Objects.requireNonNull(store, "store");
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
}
