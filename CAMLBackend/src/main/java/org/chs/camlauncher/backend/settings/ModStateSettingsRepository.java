package org.chs.camlauncher.backend.settings;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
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
        Map<String, List<String>> states = SettingsCodec.parseDisabledMods(
                store.load().getProperty(SettingsSchema.DISABLED_MODS_KEY));
        List<String> files = states.getOrDefault(
                SettingsCodec.instanceKey(gameDirectory, instanceId), List.of());
        return Set.copyOf(new LinkedHashSet<>(files.stream().filter(Objects::nonNull).toList()));
    }

    void setModDisabled(Path gameDirectory, String instanceId, String fileName,
                        boolean disabled) throws IOException {
        Objects.requireNonNull(fileName, "fileName");
        store.update(properties -> SettingsCodec.updateModState(
                properties, gameDirectory, instanceId, null, fileName, disabled));
    }

    void replaceModState(Path gameDirectory, String instanceId,
                         String oldFileName, String newFileName, boolean disabled)
            throws IOException {
        Objects.requireNonNull(oldFileName, "oldFileName");
        Objects.requireNonNull(newFileName, "newFileName");
        store.update(properties -> SettingsCodec.updateModState(
                properties, gameDirectory, instanceId,
                oldFileName, newFileName, disabled));
    }
}
