package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.instance.layout.InstanceLayout;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModStateSnapshotTest {
    @TempDir
    Path temp;

    @Test
    void t23EmptySnapshotHasNoRecords() {
        ModStateKey key = key(temp.resolve("game/mods"), "old.jar");
        ModStateSnapshot snapshot = ModStateSnapshot.empty();

        assertEquals(0, snapshot.size());
        assertTrue(snapshot.isEmpty());
        assertEquals(Optional.empty(), snapshot.find(key));
        assertFalse(snapshot.contains(key));
        assertTrue(snapshot.states().isEmpty());
    }

    @Test
    void t24WithDisabledStoresExplicitDisabledState() {
        ModStateKey key = key(temp.resolve("game/mods"), "old.jar");

        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(key, ModEnabledState.DISABLED);

        assertEquals(Optional.of(ModEnabledState.DISABLED), snapshot.find(key));
        assertTrue(snapshot.contains(key));
        assertEquals(1, snapshot.size());
    }

    @Test
    void t25WithEnabledKeepsExplicitEnabledRecord() {
        ModStateKey key = key(temp.resolve("game/mods"), "old.jar");

        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(key, ModEnabledState.ENABLED);

        assertEquals(Optional.of(ModEnabledState.ENABLED), snapshot.find(key));
        assertTrue(snapshot.contains(key));
        assertEquals(1, snapshot.size());
        assertEquals(snapshot, snapshot.with(key, ModEnabledState.ENABLED));
    }

    @Test
    void t26ChangingDisabledToEnabledKeepsSize() {
        ModStateKey key = key(temp.resolve("game/mods"), "old.jar");
        ModStateSnapshot disabled = ModStateSnapshot.empty()
                .with(key, ModEnabledState.DISABLED);

        ModStateSnapshot enabled = disabled.with(key, ModEnabledState.ENABLED);

        assertEquals(Optional.of(ModEnabledState.DISABLED), disabled.find(key));
        assertEquals(Optional.of(ModEnabledState.ENABLED), enabled.find(key));
        assertEquals(1, disabled.size());
        assertEquals(1, enabled.size());
        assertNotEquals(disabled, enabled);
    }

    @Test
    void t27ExplicitEnabledDiffersFromMissingRecord() {
        ModStateKey key = key(temp.resolve("game/mods"), "old.jar");
        ModStateSnapshot empty = ModStateSnapshot.empty();
        ModStateSnapshot enabled = empty.with(key, ModEnabledState.ENABLED);

        assertEquals(Optional.empty(), empty.find(key));
        assertEquals(Optional.of(ModEnabledState.ENABLED), enabled.find(key));
        assertNotEquals(enabled.find(key), empty.find(key));
        assertFalse(empty.contains(key));
        assertTrue(enabled.contains(key));
    }

    @Test
    void t28WithoutRemovesOnlySpecifiedRecord() {
        Path mods = temp.resolve("game/mods");
        ModStateKey first = key(mods, "first.jar");
        ModStateKey second = key(mods, "second.jar");
        ModStateKey missing = key(mods, "missing.jar");
        ModStateSnapshot original = ModStateSnapshot.empty()
                .with(first, ModEnabledState.DISABLED)
                .with(second, ModEnabledState.ENABLED);

        ModStateSnapshot reduced = original.without(first);

        assertFalse(reduced.contains(first));
        assertEquals(Optional.empty(), reduced.find(first));
        assertEquals(Optional.of(ModEnabledState.ENABLED), reduced.find(second));
        assertEquals(1, reduced.size());
        assertTrue(original.contains(first));
        assertEquals(2, original.size());
        assertEquals(original, original.without(missing));
    }

    @Test
    void t29SameNameReplaceUpdatesCurrentRecord() {
        ModStateKey key = key(temp.resolve("game/mods"), "old.jar");
        ModStateSnapshot original = ModStateSnapshot.empty()
                .with(key, ModEnabledState.ENABLED);

        ModStateSnapshot replaced = original.replace(
                key, key, ModEnabledState.DISABLED);

        assertEquals(Optional.of(ModEnabledState.ENABLED), original.find(key));
        assertEquals(Optional.of(ModEnabledState.DISABLED), replaced.find(key));
        assertEquals(1, replaced.size());
    }

    @Test
    void t30DifferentNameReplaceMovesStateAndKeepsOthers() {
        Path mods = temp.resolve("game/mods");
        ModStateKey oldKey = key(mods, "old.jar");
        ModStateKey newKey = key(mods, "new.jar");
        ModStateKey otherKey = key(mods, "other.jar");
        ModStateSnapshot original = ModStateSnapshot.empty()
                .with(oldKey, ModEnabledState.DISABLED)
                .with(otherKey, ModEnabledState.ENABLED);

        ModStateSnapshot replaced = original.replace(
                oldKey, newKey, ModEnabledState.DISABLED);

        assertTrue(original.contains(oldKey));
        assertFalse(original.contains(newKey));
        assertFalse(replaced.contains(oldKey));
        assertEquals(Optional.of(ModEnabledState.DISABLED), replaced.find(newKey));
        assertEquals(Optional.of(ModEnabledState.ENABLED), replaced.find(otherKey));
        assertEquals(2, replaced.size());
    }

    @Test
    void t31ReplaceCreatesNewStateWhenOldKeyIsMissing() {
        Path mods = temp.resolve("game/mods");
        ModStateKey oldKey = key(mods, "old.jar");
        ModStateKey newKey = key(mods, "new.jar");

        ModStateSnapshot replaced = ModStateSnapshot.empty()
                .replace(oldKey, newKey, ModEnabledState.ENABLED);

        assertFalse(replaced.contains(oldKey));
        assertEquals(Optional.of(ModEnabledState.ENABLED), replaced.find(newKey));
        assertEquals(1, replaced.size());
    }

    @Test
    void t32ReplaceAcrossDirectoriesIsRejected() {
        ModStateKey oldKey = key(temp.resolve("gameA/mods"), "old.jar");
        ModStateKey newKey = key(temp.resolve("gameB/mods"), "new.jar");
        ModStateSnapshot original = ModStateSnapshot.empty()
                .with(oldKey, ModEnabledState.DISABLED);

        assertThrows(IllegalArgumentException.class, () ->
                original.replace(oldKey, newKey, ModEnabledState.ENABLED));
        assertTrue(original.contains(oldKey));
        assertFalse(original.contains(newKey));
        assertEquals(1, original.size());
    }

    @Test
    void t33ReplaceRejectsExistingDifferentTarget() {
        Path mods = temp.resolve("game/mods");
        ModStateKey oldKey = key(mods, "old.jar");
        ModStateKey newKey = key(mods, "new.jar");
        ModStateKey otherKey = key(mods, "other.jar");
        ModStateSnapshot original = ModStateSnapshot.empty()
                .with(oldKey, ModEnabledState.DISABLED)
                .with(newKey, ModEnabledState.ENABLED)
                .with(otherKey, ModEnabledState.DISABLED);

        assertThrows(IllegalStateException.class, () ->
                original.replace(oldKey, newKey, ModEnabledState.DISABLED));
        assertEquals(Optional.of(ModEnabledState.DISABLED), original.find(oldKey));
        assertEquals(Optional.of(ModEnabledState.ENABLED), original.find(newKey));
        assertEquals(Optional.of(ModEnabledState.DISABLED), original.find(otherKey));
        assertEquals(3, original.size());

        ModStateSnapshot targetOnly = ModStateSnapshot.empty()
                .with(newKey, ModEnabledState.ENABLED);
        assertThrows(IllegalStateException.class, () ->
                targetOnly.replace(oldKey, newKey, ModEnabledState.DISABLED));
        assertFalse(targetOnly.contains(oldKey));
        assertEquals(Optional.of(ModEnabledState.ENABLED), targetOnly.find(newKey));
    }

    @Test
    void t34TwoNoneInstancesShareStateThroughActualDirectory() {
        Path game = temp.resolve("games/shared-none");
        Path modsA = InstanceLayout.of(game, "A")
                .contentDirectory("mods", VersionIsolationMode.NONE);
        Path modsB = InstanceLayout.of(game, "B")
                .contentDirectory("mods", VersionIsolationMode.NONE);
        ModStateKey keyA = key(modsA, "shared.jar");
        ModStateKey keyB = key(modsB, "shared.jar");
        assertEquals(keyA, keyB);

        ModStateSnapshot empty = ModStateSnapshot.empty();
        ModStateSnapshot afterA = empty.with(keyA, ModEnabledState.DISABLED);
        ModStateSnapshot afterB = afterA.with(keyB, ModEnabledState.ENABLED);

        assertEquals(Optional.of(ModEnabledState.DISABLED), afterA.find(keyB));
        assertEquals(Optional.of(ModEnabledState.ENABLED), afterB.find(keyA));
        assertEquals(Optional.empty(), empty.find(keyA));
        assertEquals(Optional.of(ModEnabledState.DISABLED), afterA.find(keyA));
    }

    @Test
    void t35SameInstanceDifferentIsolationKeepsSeparateStates() {
        Path game = temp.resolve("games/same-instance");
        InstanceLayout layout = InstanceLayout.of(game, "A");
        ModStateKey noneKey = key(
                layout.contentDirectory("mods", VersionIsolationMode.NONE), "shared.jar");
        ModStateKey fullKey = key(
                layout.contentDirectory("mods", VersionIsolationMode.FULL), "shared.jar");
        assertNotEquals(noneKey, fullKey);

        ModStateSnapshot afterNone = ModStateSnapshot.empty()
                .with(noneKey, ModEnabledState.DISABLED);
        ModStateSnapshot afterFull = afterNone.with(fullKey, ModEnabledState.ENABLED);

        assertTrue(afterNone.contains(noneKey));
        assertFalse(afterNone.contains(fullKey));
        assertEquals(Optional.empty(), afterNone.find(fullKey));
        assertEquals(Optional.of(ModEnabledState.DISABLED), afterFull.find(noneKey));
        assertEquals(Optional.of(ModEnabledState.ENABLED), afterFull.find(fullKey));
    }

    @Test
    void t36TwoFullInstancesKeepIndependentStates() {
        Path game = temp.resolve("games/two-full");
        ModStateKey keyA = key(
                InstanceLayout.of(game, "A")
                        .contentDirectory("mods", VersionIsolationMode.FULL),
                "shared.jar");
        ModStateKey keyB = key(
                InstanceLayout.of(game, "B")
                        .contentDirectory("mods", VersionIsolationMode.FULL),
                "shared.jar");

        ModStateSnapshot afterA = ModStateSnapshot.empty()
                .with(keyA, ModEnabledState.DISABLED);
        ModStateSnapshot afterB = afterA.with(keyB, ModEnabledState.ENABLED);

        assertFalse(afterA.contains(keyB));
        assertEquals(Optional.empty(), afterA.find(keyB));
        assertEquals(Optional.of(ModEnabledState.DISABLED), afterB.find(keyA));
        assertEquals(Optional.of(ModEnabledState.ENABLED), afterB.find(keyB));
    }

    @Test
    void t37StatesForDirectoryReturnsOnlyMatchingDirectory() {
        Path modsA = temp.resolve("gameA/mods");
        Path modsB = temp.resolve("gameB/mods");
        ModStateKey first = key(modsA, "first.jar");
        ModStateKey second = key(modsA, "second.jar");
        ModStateKey other = key(modsB, "third.jar");
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(first, ModEnabledState.DISABLED)
                .with(other, ModEnabledState.DISABLED)
                .with(second, ModEnabledState.ENABLED);

        Map<String, ModEnabledState> statesA = snapshot.statesForDirectory(modsA);

        assertEquals(2, statesA.size());
        assertEquals(ModEnabledState.DISABLED, statesA.get("first.jar"));
        assertEquals(ModEnabledState.ENABLED, statesA.get("second.jar"));
        assertFalse(statesA.containsKey("third.jar"));
        assertEquals(statesA, snapshot.statesForDirectory(
                modsA.resolve("..").resolve("mods")));
        assertEquals(1, snapshot.statesForDirectory(modsB).size());
        assertTrue(snapshot.statesForDirectory(temp.resolve("unknown/mods")).isEmpty());
    }

    @Test
    void t38InputMapIsDefensivelyCopied() {
        Path mods = temp.resolve("game/mods");
        ModStateKey first = key(mods, "first.jar");
        ModStateKey second = key(mods, "second.jar");
        Map<ModStateKey, ModEnabledState> input = new LinkedHashMap<>();
        input.put(first, ModEnabledState.DISABLED);

        ModStateSnapshot snapshot = ModStateSnapshot.of(input);
        input.put(first, ModEnabledState.ENABLED);
        input.put(second, ModEnabledState.ENABLED);

        assertEquals(Optional.of(ModEnabledState.DISABLED), snapshot.find(first));
        assertFalse(snapshot.contains(second));
        assertEquals(1, snapshot.size());

        input.clear();
        assertEquals(1, snapshot.size());
        assertEquals(Optional.of(ModEnabledState.DISABLED), snapshot.find(first));
    }

    @Test
    void t39ReturnedMapsAreImmutable() {
        Path mods = temp.resolve("game/mods");
        ModStateKey first = key(mods, "first.jar");
        ModStateKey second = key(mods, "second.jar");
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(first, ModEnabledState.DISABLED)
                .with(second, ModEnabledState.ENABLED);

        Map<ModStateKey, ModEnabledState> states = snapshot.states();
        assertThrows(UnsupportedOperationException.class, () ->
                states.put(first, ModEnabledState.ENABLED));
        assertThrows(UnsupportedOperationException.class, () -> states.remove(first));
        assertThrows(UnsupportedOperationException.class, states::clear);

        Map<String, ModEnabledState> forDirectory = snapshot.statesForDirectory(mods);
        assertThrows(UnsupportedOperationException.class, () ->
                forDirectory.put("new.jar", ModEnabledState.ENABLED));
        assertThrows(UnsupportedOperationException.class, () ->
                forDirectory.remove(first.baseFileName()));
        assertThrows(UnsupportedOperationException.class, forDirectory::clear);
    }

    @Test
    void t40NullInputsAreRejected() {
        Path mods = temp.resolve("game/mods");
        ModStateKey first = key(mods, "first.jar");
        ModStateKey second = key(mods, "second.jar");
        Map<ModStateKey, ModEnabledState> nullKeyMap = new HashMap<>();
        nullKeyMap.put(null, ModEnabledState.ENABLED);
        Map<ModStateKey, ModEnabledState> nullValueMap = new HashMap<>();
        nullValueMap.put(first, null);
        ModStateSnapshot snapshot = ModStateSnapshot.empty();

        assertThrows(NullPointerException.class, () -> ModStateSnapshot.of(null));
        assertThrows(NullPointerException.class, () -> ModStateSnapshot.of(nullKeyMap));
        assertThrows(NullPointerException.class, () -> ModStateSnapshot.of(nullValueMap));
        assertThrows(NullPointerException.class, () -> snapshot.find(null));
        assertThrows(NullPointerException.class, () -> snapshot.contains(null));
        assertThrows(NullPointerException.class, () ->
                snapshot.with(null, ModEnabledState.ENABLED));
        assertThrows(NullPointerException.class, () -> snapshot.with(first, null));
        assertThrows(NullPointerException.class, () -> snapshot.without(null));
        assertThrows(NullPointerException.class, () ->
                snapshot.replace(null, second, ModEnabledState.ENABLED));
        assertThrows(NullPointerException.class, () ->
                snapshot.replace(first, null, ModEnabledState.ENABLED));
        assertThrows(NullPointerException.class, () ->
                snapshot.replace(first, second, null));
        assertThrows(NullPointerException.class, () -> snapshot.statesForDirectory(null));
    }

    @Test
    void t41SnapshotsWithSameEntriesAreEqualRegardlessOfOrder() {
        Path mods = temp.resolve("game/mods");
        ModStateKey first = key(mods, "first.jar");
        ModStateKey second = key(mods, "second.jar");
        Map<ModStateKey, ModEnabledState> firstOrder = new LinkedHashMap<>();
        firstOrder.put(first, ModEnabledState.ENABLED);
        firstOrder.put(second, ModEnabledState.DISABLED);
        Map<ModStateKey, ModEnabledState> secondOrder = new LinkedHashMap<>();
        secondOrder.put(second, ModEnabledState.DISABLED);
        secondOrder.put(first, ModEnabledState.ENABLED);

        ModStateSnapshot firstSnapshot = ModStateSnapshot.of(firstOrder);
        ModStateSnapshot secondSnapshot = ModStateSnapshot.of(secondOrder);

        assertEquals(firstSnapshot, secondSnapshot);
        assertEquals(firstSnapshot.hashCode(), secondSnapshot.hashCode());
        assertNotEquals(firstSnapshot,
                firstSnapshot.with(first, ModEnabledState.DISABLED));
    }

    @Test
    void t42RepeatedTransitionsLeaveHistoricalSnapshotsUnchanged() {
        Path mods = temp.resolve("game/mods");
        ModStateKey first = key(mods, "one.jar");
        ModStateKey second = key(mods, "two.jar");
        ModStateKey third = key(mods, "three.jar");

        ModStateSnapshot s0 = ModStateSnapshot.empty();
        ModStateSnapshot s1 = s0.with(first, ModEnabledState.ENABLED);
        ModStateSnapshot s2 = s1.with(second, ModEnabledState.DISABLED);
        ModStateSnapshot s3 = s2.with(first, ModEnabledState.DISABLED);
        ModStateSnapshot s4 = s3.replace(first, third, ModEnabledState.ENABLED);
        ModStateSnapshot s5 = s4.without(second);

        assertTrue(s0.isEmpty());
        assertEquals(Map.of(first, ModEnabledState.ENABLED), s1.states());
        assertEquals(Map.of(first, ModEnabledState.ENABLED,
                second, ModEnabledState.DISABLED), s2.states());
        assertEquals(Map.of(first, ModEnabledState.DISABLED,
                second, ModEnabledState.DISABLED), s3.states());
        assertEquals(Map.of(third, ModEnabledState.ENABLED,
                second, ModEnabledState.DISABLED), s4.states());
        assertEquals(Map.of(third, ModEnabledState.ENABLED), s5.states());
        assertTrue(s1.contains(first));
        assertEquals(Optional.empty(), s1.find(second));
        assertTrue(s2.contains(second));
        assertEquals(Optional.of(ModEnabledState.DISABLED), s3.find(first));
        assertEquals(Optional.of(ModEnabledState.ENABLED), s4.find(third));
        assertFalse(s4.contains(first));
        assertFalse(s5.contains(second));
    }

    private static ModStateKey key(Path modsDirectory, String fileName) {
        return ModStateKey.of(modsDirectory, fileName);
    }
}
