package org.chs.camlauncher.backend.settings;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * 不可变的已完成迁移历史记录集合。
 */
final class ModStateMigrationHistory {
    private static final ModStateMigrationHistory EMPTY =
            new ModStateMigrationHistory(Set.of());

    private final Set<LegacyModEntryKey> processed;

    private ModStateMigrationHistory(Set<LegacyModEntryKey> processed) {
        Objects.requireNonNull(processed, "processed");
        Set<LegacyModEntryKey> copied = new LinkedHashSet<>();
        for (LegacyModEntryKey key : processed) {
            copied.add(Objects.requireNonNull(key, "key"));
        }
        this.processed = Collections.unmodifiableSet(copied);
    }

    static ModStateMigrationHistory empty() {
        return EMPTY;
    }

    static ModStateMigrationHistory of(Set<LegacyModEntryKey> processed) {
        Objects.requireNonNull(processed, "processed");
        if (processed.isEmpty()) {
            return EMPTY;
        }
        return new ModStateMigrationHistory(processed);
    }

    boolean contains(LegacyModEntryKey key) {
        Objects.requireNonNull(key, "key");
        return processed.contains(key);
    }

    int size() {
        return processed.size();
    }

    boolean isEmpty() {
        return processed.isEmpty();
    }

    Set<LegacyModEntryKey> processed() {
        return processed;
    }

    ModStateMigrationHistory with(LegacyModEntryKey key) {
        Objects.requireNonNull(key, "key");
        if (processed.contains(key)) {
            return this;
        }
        Set<LegacyModEntryKey> updated = new LinkedHashSet<>(processed);
        updated.add(key);
        return new ModStateMigrationHistory(updated);
    }

    ModStateMigrationHistory withAll(Collection<LegacyModEntryKey> keys) {
        Objects.requireNonNull(keys, "keys");
        Set<LegacyModEntryKey> added = new LinkedHashSet<>();
        for (LegacyModEntryKey key : keys) {
            Objects.requireNonNull(key, "key");
            if (!processed.contains(key)) {
                added.add(key);
            }
        }
        if (added.isEmpty()) {
            return this;
        }
        Set<LegacyModEntryKey> updated = new LinkedHashSet<>(processed);
        updated.addAll(added);
        return new ModStateMigrationHistory(updated);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ModStateMigrationHistory history)) {
            return false;
        }
        return processed.equals(history.processed);
    }

    @Override
    public int hashCode() {
        return processed.hashCode();
    }
}
