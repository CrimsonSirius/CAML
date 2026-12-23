package org.chs.camlauncher.backend.settings;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModStateMigrationHistoryTest {
    @TempDir
    Path temp;

    @Test
    void t31EmptyHistoryIsEmpty() {
        ModStateMigrationHistory history = ModStateMigrationHistory.empty();

        assertTrue(history.isEmpty());
        assertEquals(0, history.size());
        assertTrue(history.processed().isEmpty());
    }

    @Test
    void t32OfEmptySetIsLogicallyEmpty() {
        ModStateMigrationHistory history = ModStateMigrationHistory.of(Set.of());

        assertTrue(history.isEmpty());
        assertEquals(0, history.size());
        assertTrue(history.processed().isEmpty());
    }

    @Test
    void t33OfNonEmptySetStoresAllEntries() {
        LegacyModEntryKey first = entry("instance-a", "old.jar");
        LegacyModEntryKey second = entry("instance-b", "old.jar");
        Set<LegacyModEntryKey> input = new LinkedHashSet<>(List.of(first, second));

        ModStateMigrationHistory history = ModStateMigrationHistory.of(input);

        assertEquals(2, history.size());
        assertTrue(history.contains(first));
        assertTrue(history.contains(second));
        assertEquals(input, history.processed());
    }

    @Test
    void t34MutatingOriginalInputSetDoesNotAffectHistory() {
        LegacyModEntryKey first = entry("instance-a", "old.jar");
        LegacyModEntryKey second = entry("instance-b", "old.jar");
        Set<LegacyModEntryKey> input = new LinkedHashSet<>();
        input.add(first);

        ModStateMigrationHistory history = ModStateMigrationHistory.of(input);
        input.add(second);
        input.remove(first);

        assertEquals(1, history.size());
        assertTrue(history.contains(first));
        assertFalse(history.contains(second));
    }

    @Test
    void t35ToT37ProcessedSetIsUnmodifiable() {
        LegacyModEntryKey first = entry("instance-a", "old.jar");
        LegacyModEntryKey second = entry("instance-b", "old.jar");
        ModStateMigrationHistory history = ModStateMigrationHistory.of(Set.of(first));
        Set<LegacyModEntryKey> processed = history.processed();

        assertThrows(UnsupportedOperationException.class, () -> processed.add(second));
        assertThrows(UnsupportedOperationException.class, () -> processed.remove(first));
        assertThrows(UnsupportedOperationException.class, processed::clear);
    }

    @Test
    void t38AndT39NullCollectionAndNullElementsAreRejected() {
        assertThrows(NullPointerException.class,
                () -> ModStateMigrationHistory.of(null));
        Set<LegacyModEntryKey> withNull = new LinkedHashSet<>();
        withNull.add(null);
        assertThrows(NullPointerException.class,
                () -> ModStateMigrationHistory.of(withNull));
    }

    @Test
    void t40AndT41NullQueriesAndAppendAreRejected() {
        ModStateMigrationHistory history = ModStateMigrationHistory.empty();

        assertThrows(NullPointerException.class, () -> history.contains(null));
        assertThrows(NullPointerException.class, () -> history.with(null));
    }

    @Test
    void t42WithNewEntryReturnsNewImmutableInstance() {
        ModStateMigrationHistory empty = ModStateMigrationHistory.empty();
        LegacyModEntryKey first = entry("instance-a", "old.jar");

        ModStateMigrationHistory updated = empty.with(first);

        assertNotSame(empty, updated);
        assertTrue(updated.contains(first));
        assertEquals(1, updated.size());
        assertTrue(empty.isEmpty());
        assertFalse(empty.contains(first));
    }

    @Test
    void t43WithExistingEntryReturnsSameReference() {
        LegacyModEntryKey first = entry("instance-a", "old.jar");
        ModStateMigrationHistory history = ModStateMigrationHistory.empty().with(first);

        assertSame(history, history.with(first));
    }

    @Test
    void t44AndT45WithAllWithoutNewEntriesReturnsSameReference() {
        LegacyModEntryKey first = entry("instance-a", "old.jar");
        LegacyModEntryKey second = entry("instance-b", "old.jar");
        ModStateMigrationHistory history = ModStateMigrationHistory.empty()
                .withAll(List.of(first, second));

        assertSame(history, history.withAll(List.of()));
        assertSame(history, history.withAll(Set.of()));
        assertSame(history, history.withAll(List.of(second, first)));
    }

    @Test
    void t46AndT47WithAllAddsMultipleAndDeduplicatesBatch() {
        LegacyModEntryKey first = entry("instance-a", "old.jar");
        LegacyModEntryKey second = entry("instance-b", "old.jar");
        LegacyModEntryKey third = entry("instance-c", "old.jar");
        ModStateMigrationHistory history = ModStateMigrationHistory.empty().with(first);

        ModStateMigrationHistory updated =
                history.withAll(List.of(second, second, third, second));

        assertNotSame(history, updated);
        assertEquals(1, history.size());
        assertEquals(3, updated.size());
        assertTrue(updated.contains(first));
        assertTrue(updated.contains(second));
        assertTrue(updated.contains(third));
    }

    @Test
    void t48AndT49WithAllRejectsNullCollectionAndNullElements() {
        LegacyModEntryKey first = entry("instance-a", "old.jar");
        LegacyModEntryKey second = entry("instance-b", "old.jar");
        ModStateMigrationHistory history = ModStateMigrationHistory.empty().with(first);

        assertThrows(NullPointerException.class, () -> history.withAll(null));

        List<LegacyModEntryKey> withNull = new ArrayList<>();
        withNull.add(second);
        withNull.add(null);
        assertThrows(NullPointerException.class, () -> history.withAll(withNull));
        assertEquals(1, history.size());
        assertFalse(history.contains(second));
    }

    @Test
    void t50TwoHistoricalIdentitiesForSharedModAreBothKept() {
        LegacyModEntryKey first = entry("instance-a", "old.jar");
        LegacyModEntryKey second = entry("instance-b", "old.jar");
        ModStateMigrationHistory history = ModStateMigrationHistory.empty()
                .withAll(List.of(first, second));
        ModStateKey sharedTarget = ModStateKey.of(
                temp.resolve("t50/mods"), "old.jar");
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(sharedTarget, ModEnabledState.DISABLED);

        assertEquals(2, history.size());
        assertTrue(history.contains(first));
        assertTrue(history.contains(second));
        assertEquals(1, snapshot.size());
    }

    @Test
    void t51SameInstanceOldAndNewFilesKeepIndependentHistory() {
        LegacyModEntryKey oldEntry = entry("instance-a", "old.jar");
        LegacyModEntryKey newEntry = entry("instance-a", "new.jar");
        ModStateMigrationHistory history = ModStateMigrationHistory.empty()
                .with(oldEntry)
                .with(newEntry);

        assertEquals(2, history.size());
        assertTrue(history.contains(oldEntry));
        assertTrue(history.contains(newEntry));
        assertNotEquals(oldEntry, newEntry);
    }

    @Test
    void t52RenameUpdateKeepsOldHistoricalIdentity() {
        Path mods = temp.resolve("t52/mods");
        ModStateKey oldKey = ModStateKey.of(mods, "old.jar");
        ModStateKey newKey = ModStateKey.of(mods, "new.jar");
        ModStateSnapshot original = ModStateSnapshot.empty()
                .with(oldKey, ModEnabledState.DISABLED);
        LegacyModEntryKey historical = entry("instance-a", "old.jar");
        ModStateMigrationHistory history = ModStateMigrationHistory.empty()
                .with(historical);

        ModStateSnapshot updated = original.replace(
                oldKey, newKey, ModEnabledState.DISABLED);

        assertTrue(original.contains(oldKey));
        assertFalse(original.contains(newKey));
        assertFalse(updated.contains(oldKey));
        assertTrue(updated.contains(newKey));
        assertEquals(ModEnabledState.DISABLED, updated.find(newKey).orElseThrow());
        assertTrue(history.contains(historical));
        assertEquals(1, history.size());
    }

    @Test
    void t53ReappearingOldNameStillMatchesHistoricalIdentity() {
        LegacyModEntryKey historical = entry("instance-a", "old.jar");
        ModStateMigrationHistory history = ModStateMigrationHistory.empty()
                .with(historical);
        Path mods = temp.resolve("t53/mods");
        ModStateKey oldKey = ModStateKey.of(mods, "old.jar");
        ModStateKey newKey = ModStateKey.of(mods, "new.jar");
        ModStateSnapshot afterRename = ModStateSnapshot.empty()
                .with(oldKey, ModEnabledState.DISABLED)
                .replace(oldKey, newKey, ModEnabledState.DISABLED);
        ModStateSnapshot reappeared = afterRename.with(oldKey, ModEnabledState.ENABLED);

        assertTrue(history.contains(historical));
        assertTrue(reappeared.contains(oldKey));
        assertTrue(reappeared.contains(newKey));
        assertEquals(2, reappeared.size());
    }

    @Test
    void t54CurrentDirectoryStateAndHistoryCountAreIndependent() {
        LegacyModEntryKey first = entry("instance-a", "old.jar");
        LegacyModEntryKey second = entry("instance-b", "old.jar");
        ModStateMigrationHistory history = ModStateMigrationHistory.empty()
                .withAll(List.of(first, second));
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(ModStateKey.of(temp.resolve("t54/mods"), "old.jar"),
                        ModEnabledState.DISABLED);

        assertEquals(2, history.size());
        assertEquals(1, snapshot.size());
        assertEquals(0, ModStateMigrationHistory.empty().size());
    }

    @Test
    void t55ToT57EqualityAndHashCodeDependOnLogicalContents() {
        LegacyModEntryKey first = entry("instance-a", "old.jar");
        LegacyModEntryKey second = entry("instance-b", "old.jar");
        LegacyModEntryKey third = entry("instance-c", "old.jar");
        ModStateMigrationHistory forward = ModStateMigrationHistory.empty()
                .withAll(List.of(first, second, third));
        ModStateMigrationHistory reversed = ModStateMigrationHistory.empty()
                .withAll(List.of(third, first, second));
        ModStateMigrationHistory different = ModStateMigrationHistory.empty()
                .withAll(List.of(first, second));

        assertEquals(forward, reversed);
        assertEquals(forward.hashCode(), reversed.hashCode());
        assertNotSame(forward, reversed);
        assertNotEquals(forward, different);

        Set<ModStateMigrationHistory> set = new HashSet<>();
        set.add(forward);
        assertTrue(set.contains(reversed));
    }

    @Test
    void t58DerivedHistoriesRemainImmutable() {
        LegacyModEntryKey first = entry("instance-a", "old.jar");
        LegacyModEntryKey second = entry("instance-b", "old.jar");
        LegacyModEntryKey third = entry("instance-c", "old.jar");
        ModStateMigrationHistory empty = ModStateMigrationHistory.empty();
        ModStateMigrationHistory one = empty.with(first);
        ModStateMigrationHistory two = one.with(second);
        ModStateMigrationHistory three = two.withAll(List.of(third));

        assertEquals(0, empty.size());
        assertEquals(1, one.size());
        assertEquals(2, two.size());
        assertEquals(3, three.size());
        assertFalse(empty.contains(first));
        assertFalse(one.contains(second));
        assertFalse(two.contains(third));
        assertTrue(three.contains(first));
        assertTrue(three.contains(second));
        assertTrue(three.contains(third));
        assertThrows(UnsupportedOperationException.class,
                () -> three.processed().clear());
    }

    @Test
    void t59BatchAppendOfFiveThousandEntries() {
        int count = 5000;
        List<LegacyModEntryKey> entries = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            entries.add(entry("legacy-" + index, "mod-" + index + ".jar"));
        }

        ModStateMigrationHistory history =
                ModStateMigrationHistory.empty().withAll(entries);

        assertEquals(count, history.size());
        assertEquals(count, history.processed().size());
        assertTrue(history.processed().containsAll(entries));
    }

    @Test
    void t60MutatingInputCollectionAfterBatchAppendDoesNotAffectHistory() {
        LegacyModEntryKey first = entry("instance-a", "old.jar");
        LegacyModEntryKey second = entry("instance-b", "old.jar");
        LegacyModEntryKey third = entry("instance-c", "old.jar");
        List<LegacyModEntryKey> input = new ArrayList<>(List.of(first, second));

        ModStateMigrationHistory history =
                ModStateMigrationHistory.empty().withAll(input);
        input.clear();
        input.add(third);

        assertEquals(2, history.size());
        assertTrue(history.contains(first));
        assertTrue(history.contains(second));
        assertFalse(history.contains(third));
    }

    private static LegacyModEntryKey entry(String instanceKey, String fileName) {
        return new LegacyModEntryKey(instanceKey, fileName);
    }
}
