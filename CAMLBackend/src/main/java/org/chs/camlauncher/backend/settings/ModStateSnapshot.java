package org.chs.camlauncher.backend.settings;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 按实际目录与基础文件名记录的不可变 Mod 状态快照。
 */
final class ModStateSnapshot {
    private static final ModStateSnapshot EMPTY =
            new ModStateSnapshot(Map.of());

    private final Map<ModStateKey, ModEnabledState> states;

    private ModStateSnapshot(Map<ModStateKey, ModEnabledState> states) {
        Map<ModStateKey, ModEnabledState> copied = new LinkedHashMap<>();
        for (Map.Entry<ModStateKey, ModEnabledState> entry
                : Objects.requireNonNull(states, "states").entrySet()) {
            ModStateKey key = Objects.requireNonNull(entry.getKey(), "key");
            ModEnabledState state = Objects.requireNonNull(entry.getValue(), "state");
            copied.put(key, state);
        }
        this.states = Collections.unmodifiableMap(copied);
    }

    static ModStateSnapshot empty() {
        return EMPTY;
    }

    static ModStateSnapshot of(Map<ModStateKey, ModEnabledState> states) {
        return new ModStateSnapshot(states);
    }

    Optional<ModEnabledState> find(ModStateKey key) {
        Objects.requireNonNull(key, "key");
        return Optional.ofNullable(states.get(key));
    }

    boolean contains(ModStateKey key) {
        Objects.requireNonNull(key, "key");
        return states.containsKey(key);
    }

    int size() {
        return states.size();
    }

    boolean isEmpty() {
        return states.isEmpty();
    }

    Map<ModStateKey, ModEnabledState> states() {
        return states;
    }

    ModStateSnapshot with(ModStateKey key, ModEnabledState state) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(state, "state");
        if (states.get(key) == state) {
            return this;
        }
        Map<ModStateKey, ModEnabledState> updated = new LinkedHashMap<>(states);
        updated.put(key, state);
        return new ModStateSnapshot(updated);
    }

    ModStateSnapshot without(ModStateKey key) {
        Objects.requireNonNull(key, "key");
        if (!states.containsKey(key)) {
            return this;
        }
        Map<ModStateKey, ModEnabledState> updated = new LinkedHashMap<>(states);
        updated.remove(key);
        return new ModStateSnapshot(updated);
    }

    ModStateSnapshot replace(
            ModStateKey oldKey,
            ModStateKey newKey,
            ModEnabledState state
    ) {
        Objects.requireNonNull(oldKey, "oldKey");
        Objects.requireNonNull(newKey, "newKey");
        Objects.requireNonNull(state, "state");
        if (!oldKey.modsDirectory().equals(newKey.modsDirectory())) {
            throw new IllegalArgumentException("不能跨目录替换 Mod 状态");
        }
        if (oldKey.equals(newKey)) {
            return with(oldKey, state);
        }
        if (states.containsKey(newKey)) {
            throw new IllegalStateException(
                    "目标 Mod 状态已存在: " + newKey.baseFileName());
        }
        Map<ModStateKey, ModEnabledState> updated = new LinkedHashMap<>(states);
        updated.remove(oldKey);
        updated.put(newKey, state);
        return new ModStateSnapshot(updated);
    }

    Map<String, ModEnabledState> statesForDirectory(Path modsDirectory) {
        Path normalizedDirectory = Objects.requireNonNull(modsDirectory, "modsDirectory")
                .toAbsolutePath()
                .normalize();
        Map<String, ModEnabledState> result = new LinkedHashMap<>();
        for (Map.Entry<ModStateKey, ModEnabledState> entry : states.entrySet()) {
            if (entry.getKey().modsDirectory().equals(normalizedDirectory)) {
                result.put(entry.getKey().baseFileName(), entry.getValue());
            }
        }
        return Collections.unmodifiableMap(result);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ModStateSnapshot snapshot)) {
            return false;
        }
        return states.equals(snapshot.states);
    }

    @Override
    public int hashCode() {
        return states.hashCode();
    }
}
