package org.chs.camlauncher.backend.settings;

import com.google.gson.Gson;
import org.chs.camlauncher.backend.instance.layout.GameDataLayout;
import org.chs.camlauncher.backend.settings.ModStateMigrationCollector.KnownInstance;
import org.chs.camlauncher.backend.settings.ModStateMigrationCoordinator.Result;
import org.chs.camlauncher.backend.settings.ModStateMigrationCoordinator.Status;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.Decision;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.DiskState;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.MigrationPlan;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.Outcome;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.PlanStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModStateMigrationCoordinatorTest {
    private static final Gson GSON = new Gson();
    private static final SettingsStore.TemporaryFileWriter REAL_WRITER =
            (file, content) -> Files.write(file, content);
    private static final SettingsStore.StrictPublisher REAL_PUBLISHER =
            (source, target) -> Files.move(
                    source,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);

    @TempDir
    Path temp;

    @Test
    void t33MissingConfigWithoutInstancesIsUnchangedAndCreatesNothing() throws IOException {
        Path data = dataDir();

        Result result = coordinator(data).migrate(List.of());

        assertEquals(Status.UNCHANGED, result.status());
        assertFalse(result.plan().isBlocked());
        assertTrue(result.writtenKeys().isEmpty());
        assertTrue(result.deferred().isEmpty());
        assertFalse(Files.exists(settingsFile(data)));
        if (Files.exists(data)) {
            assertTrue(directoryEntries(data).isEmpty());
        }
    }

    @Test
    void t34OrdinarySettingsWithoutModKeysIsUnchangedWithoutBackup() throws IOException {
        Path data = dataDir();
        writeProperties(data, Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings(data);

        Result result = coordinator(data).migrate(List.of());

        assertEquals(Status.UNCHANGED, result.status());
        assertTrue(result.writtenKeys().isEmpty());
        assertArrayEquals(before, readSettings(data));
        assertTrue(backupFiles(data).isEmpty());
        assertTrue(temporaryFiles(data).isEmpty());
    }

    @Test
    void t35ExistingValidSnapshotWithoutLegacyIsUnchangedAndPreserved() throws IOException {
        Path data = dataDir();
        ModStateSnapshot current = snapshot(
                ModStateKey.of(temp.resolve("t35/mods"), "keep.jar"),
                ModEnabledState.ENABLED);
        writeProperties(data, Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                ModStateSnapshotCodec.encode(current)));
        byte[] before = readSettings(data);

        Result result = coordinator(data).migrate(List.of());

        assertEquals(Status.UNCHANGED, result.status());
        assertTrue(result.plan().decisions().isEmpty());
        assertTrue(result.writtenKeys().isEmpty());
        assertArrayEquals(before, readSettings(data));
        assertEquals(current, repository(data).readStateInputs()
                .current().snapshot().orElseThrow());
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t36LegacyWithEmptyKnownInstancesIsDeferredAndUnchanged() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t36/game", "A");
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));
        byte[] before = readSettings(data);

        Result result = coordinator(data).migrate(List.of());

        assertEquals(Status.UNCHANGED, result.status());
        Decision decision = onlyDecision(result);
        assertEquals(Outcome.UNRESOLVED_UNKNOWN_INSTANCE, decision.outcome());
        assertEquals(List.of(decision), result.deferred());
        assertTrue(result.writtenKeys().isEmpty());
        assertArrayEquals(before, readSettings(data));
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t37UnknownLegacyInstanceIsDeferredWithoutCreatingMissingGameDirectory()
            throws IOException {
        Path data = dataDir();
        Path knownGame = createInstance("t37/known/game", "A");
        Path unknownGame = temp.resolve("t37/unknown/game");
        String legacyRaw = legacyJson(
                Map.of(key(unknownGame, "B"), List.of("old.jar")));
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(knownGame, "A")));

        assertEquals(Status.UNCHANGED, result.status());
        Decision decision = onlyDecision(result);
        assertEquals(Outcome.UNRESOLVED_UNKNOWN_INSTANCE, decision.outcome());
        assertEquals(List.of(decision), result.deferred());
        assertFalse(Files.exists(unknownGame));
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t38UniqueSharedDisabledFileWritesDisabledState() throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t38");
        byte[] before = readSettings(data);

        Result result = coordinator(data).migrate(List.of(setup.instance()));

        assertEquals(Status.WRITTEN, result.status());
        assertEquals(Set.of(setup.target()), result.writtenKeys());
        assertEquals(1, result.plan().decisions().size());
        assertModState(setup.target(), ModEnabledState.DISABLED, data);
        assertEquals(setup.legacyRaw(), loadStrict(data)
                .getProperty(SettingsSchema.DISABLED_MODS_KEY));
        assertEquals(1, backupFiles(data).size());
        assertArrayEquals(before, Files.readAllBytes(backupFiles(data).get(0)));
        assertTrue(temporaryFiles(data).isEmpty());
    }

    @Test
    void t39UniqueFullDirectoryDisabledFileWritesOnlyIsolatedTarget() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t39/game", "A");
        Path isolated = isolatedMods(game, "A");
        writeFile(isolated.resolve("old.jar.disabled"), "disabled");
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));
        ModStateKey target = ModStateKey.of(isolated, "old.jar");

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.WRITTEN, result.status());
        assertEquals(Set.of(target), result.writtenKeys());
        ModStateSnapshot snapshot = currentSnapshot(data);
        assertEquals(Optional.of(ModEnabledState.DISABLED), snapshot.find(target));
        assertTrue(snapshot.find(
                ModStateKey.of(sharedMods(game), "old.jar")).isEmpty());
    }

    @Test
    void t40ModpackMarkerForcesFullAndIgnoresRootSameNameFile() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t40/game", "A");
        markModpack(game, "A");
        Path rootFile = sharedMods(game).resolve("old.jar");
        writeFile(rootFile, "root-enabled");
        Path versionFile = isolatedMods(game, "A").resolve("old.jar.disabled");
        writeFile(versionFile, "version-disabled");
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));
        ModStateKey target = ModStateKey.of(isolatedMods(game, "A"), "old.jar");

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.WRITTEN, result.status());
        assertEquals(Set.of(target), result.writtenKeys());
        ModStateSnapshot snapshot = currentSnapshot(data);
        assertEquals(1, snapshot.size());
        assertEquals(Optional.of(ModEnabledState.DISABLED), snapshot.find(target));
        assertEquals("root-enabled", Files.readString(rootFile));
        assertEquals("version-disabled", Files.readString(versionFile));
    }

    @Test
    void t41LegacyDisabledWithEnabledDiskFileIsDeferred() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t41/game", "A");
        writeFile(sharedMods(game).resolve("old.jar"), "enabled");
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.UNCHANGED, result.status());
        Decision decision = onlyDecision(result);
        assertEquals(Outcome.CANDIDATE_ENABLED_FILE, decision.outcome());
        assertEquals(List.of(decision), result.deferred());
        assertTrue(result.writtenKeys().isEmpty());
        assertNull(loadStrict(data).getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertEquals(legacyRaw, loadStrict(data)
                .getProperty(SettingsSchema.DISABLED_MODS_KEY));
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t42HistoryDisabledWithEnabledDiskKeepsLegacyAndExistingExplicitState()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t42/game", "A");
        writeFile(sharedMods(game).resolve("old.jar"), "enabled");
        ModStateKey keepKey = ModStateKey.of(
                temp.resolve("t42/other/mods"), "keep.jar");
        ModStateSnapshot current = snapshot(keepKey, ModEnabledState.ENABLED);
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyRaw,
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                ModStateSnapshotCodec.encode(current)));

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.UNCHANGED, result.status());
        assertTrue(result.writtenKeys().isEmpty());
        Decision decision = decisionFor(result, Outcome.CANDIDATE_ENABLED_FILE);
        assertEquals(List.of(decision), result.deferred());
        Properties loaded = loadStrict(data);
        assertEquals(legacyRaw, loaded.getProperty(SettingsSchema.DISABLED_MODS_KEY));
        ModStateSnapshot reloaded = ModStateSnapshotCodec.decode(
                loaded.getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY))
                .snapshot().orElseThrow();
        assertEquals(current, reloaded);
        assertFalse(reloaded.contains(
                ModStateKey.of(sharedMods(game), "old.jar")));
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t43SameFileInRootAndVersionDirectoryIsAmbiguousAndFilesUnchanged()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t43/game", "A");
        Path rootFile = sharedMods(game).resolve("old.jar");
        Path versionFile = isolatedMods(game, "A").resolve("old.jar");
        writeFile(rootFile, "root");
        writeFile(versionFile, "isolated");
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.UNCHANGED, result.status());
        Decision decision = onlyDecision(result);
        assertEquals(Outcome.UNRESOLVED_AMBIGUOUS, decision.outcome());
        assertEquals(List.of(decision), result.deferred());
        assertTrue(result.writtenKeys().isEmpty());
        assertEquals("root", Files.readString(rootFile));
        assertEquals("isolated", Files.readString(versionFile));
        assertNull(loadStrict(data).getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t44BothDirectoriesMissingAreUnresolvedWithoutCreatingModsDirectories()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t44/game", "A");
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.UNCHANGED, result.status());
        Decision decision = onlyDecision(result);
        assertEquals(Outcome.UNRESOLVED_MISSING, decision.outcome());
        assertTrue(result.writtenKeys().isEmpty());
        assertFalse(Files.exists(sharedMods(game)));
        assertFalse(Files.exists(isolatedMods(game, "A")));
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t45EnabledAndDisabledFilesCoexistingAreConflictAndFilesUnchanged()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t45/game", "A");
        Path enabledFile = sharedMods(game).resolve("old.jar");
        Path disabledFile = sharedMods(game).resolve("old.jar.disabled");
        writeFile(enabledFile, "enabled");
        writeFile(disabledFile, "disabled");
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.UNCHANGED, result.status());
        Decision decision = onlyDecision(result);
        assertEquals(Outcome.UNRESOLVED_CONFLICT, decision.outcome());
        assertTrue(result.writtenKeys().isEmpty());
        assertArrayEquals("enabled".getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(enabledFile));
        assertArrayEquals("disabled".getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(disabledFile));
    }

    @Test
    void t46InjectedUnavailableObservationDoesNotCommit() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t46/game", "A");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));
        ModStateMigrationCollector.ModDirectoryObserver unavailableObserver =
                (directory, fileNames) -> {
                    Map<ModStateKey, DiskState> result = new LinkedHashMap<>();
                    for (String name : fileNames) {
                        result.put(ModStateKey.of(directory, name), DiskState.UNAVAILABLE);
                    }
                    return result;
                };

        Result result = coordinator(data, unavailableObserver).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.UNCHANGED, result.status());
        Decision decision = onlyDecision(result);
        assertEquals(Outcome.UNRESOLVED_UNAVAILABLE, decision.outcome());
        assertTrue(result.writtenKeys().isEmpty());
        assertNull(loadStrict(data).getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t47ExplicitEnabledIsPreservedOverLegacyAndDisabledDiskFile() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t47/game", "A");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        ModStateKey target = ModStateKey.of(sharedMods(game), "old.jar");
        ModStateSnapshot current = snapshot(target, ModEnabledState.ENABLED);
        String snapshotRaw = ModStateSnapshotCodec.encode(current);
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyRaw,
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, snapshotRaw));
        byte[] before = readSettings(data);
        LegacyModEntryKey historyEntry = new LegacyModEntryKey(
                key(game, "A"), "old.jar");
        ModStateMigrationCoordinator coordinator = coordinator(data);
        List<KnownInstance> instances = List.of(new KnownInstance(game, "A"));

        Result result = coordinator.migrate(instances);

        assertEquals(Status.WRITTEN, result.status());
        Decision decision = onlyDecision(result);
        assertEquals(Outcome.KEEP_EXPLICIT_ENABLED, decision.outcome());
        assertTrue(result.writtenKeys().isEmpty());
        assertEquals(Set.of(historyEntry), result.recordedEntries());
        assertTrue(result.deferred().isEmpty());
        assertEquals(snapshotRaw, loadStrict(data)
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertModState(target, ModEnabledState.ENABLED, data);
        assertEquals(1, backupFiles(data).size());
        assertArrayEquals(before,
                Files.readAllBytes(backupFiles(data).get(0)));

        Result second = coordinator.migrate(instances);

        assertEquals(Status.UNCHANGED, second.status());
        assertTrue(second.plan().decisions().isEmpty());
        assertTrue(second.writtenKeys().isEmpty());
        assertTrue(second.recordedEntries().isEmpty());
        assertEquals(1, backupFiles(data).size());
        assertEquals(snapshotRaw, loadStrict(data)
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
    }

    @Test
    void t48ExplicitDisabledIsPreservedOverLegacyAndEnabledDiskFile() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t48/game", "A");
        writeFile(sharedMods(game).resolve("old.jar"), "enabled");
        ModStateKey target = ModStateKey.of(sharedMods(game), "old.jar");
        ModStateSnapshot current = snapshot(target, ModEnabledState.DISABLED);
        String snapshotRaw = ModStateSnapshotCodec.encode(current);
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyRaw,
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, snapshotRaw));
        byte[] before = readSettings(data);
        LegacyModEntryKey historyEntry = new LegacyModEntryKey(
                key(game, "A"), "old.jar");
        ModStateMigrationCoordinator coordinator = coordinator(data);
        List<KnownInstance> instances = List.of(new KnownInstance(game, "A"));

        Result result = coordinator.migrate(instances);

        assertEquals(Status.WRITTEN, result.status());
        Decision decision = onlyDecision(result);
        assertEquals(Outcome.KEEP_EXPLICIT_DISABLED, decision.outcome());
        assertTrue(result.writtenKeys().isEmpty());
        assertEquals(Set.of(historyEntry), result.recordedEntries());
        assertTrue(result.deferred().isEmpty());
        assertEquals(snapshotRaw, loadStrict(data)
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertModState(target, ModEnabledState.DISABLED, data);
        assertEquals(1, backupFiles(data).size());
        assertArrayEquals(before,
                Files.readAllBytes(backupFiles(data).get(0)));

        Result second = coordinator.migrate(instances);

        assertEquals(Status.UNCHANGED, second.status());
        assertTrue(second.plan().decisions().isEmpty());
        assertTrue(second.writtenKeys().isEmpty());
        assertTrue(second.recordedEntries().isEmpty());
        assertEquals(1, backupFiles(data).size());
        assertEquals(snapshotRaw, loadStrict(data)
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
    }

    @Test
    void t49TwoNoneInstancesSharingDisabledTargetWriteOnceAndKeepBothLegacyEntries()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t49/game", "A");
        addInstance(game, "B");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        Map<String, List<String>> legacy = new LinkedHashMap<>();
        legacy.put(key(game, "A"), List.of("old.jar"));
        legacy.put(key(game, "B"), List.of("old.jar"));
        String legacyRaw = legacyJson(legacy);
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));
        byte[] before = readSettings(data);
        ModStateKey target = ModStateKey.of(sharedMods(game), "old.jar");

        Result result = coordinator(data).migrate(List.of(
                new KnownInstance(game, "A"),
                new KnownInstance(game, "B")));

        assertEquals(Status.WRITTEN, result.status());
        assertEquals(2, result.plan().candidates().size());
        assertEquals(1, result.writtenKeys().size());
        assertEquals(Set.of(target), result.writtenKeys());
        Set<LegacyModEntryKey> expectedHistory = Set.of(
                new LegacyModEntryKey(key(game, "A"), "old.jar"),
                new LegacyModEntryKey(key(game, "B"), "old.jar"));
        assertEquals(expectedHistory, result.recordedEntries());
        ModStateSnapshot snapshot = currentSnapshot(data);
        assertEquals(1, snapshot.size());
        assertEquals(Optional.of(ModEnabledState.DISABLED), snapshot.find(target));
        assertEquals(expectedHistory, repository(data).readStateInputs()
                .history().history().orElseThrow().processed());
        assertEquals(1, backupFiles(data).size());
        assertArrayEquals(before, Files.readAllBytes(backupFiles(data).get(0)));
        String legacyAfter = loadStrict(data).getProperty(SettingsSchema.DISABLED_MODS_KEY);
        assertEquals(legacyRaw, legacyAfter);
        assertTrue(legacyAfter.contains(key(game, "A")));
        assertTrue(legacyAfter.contains(key(game, "B")));
    }

    @Test
    void t50SharedEnabledFileWithOnlyOneHistoricalEntryIsDeferred()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t50/game", "A");
        addInstance(game, "B");
        writeFile(sharedMods(game).resolve("old.jar"), "enabled");
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));

        Result result = coordinator(data).migrate(List.of(
                new KnownInstance(game, "A"),
                new KnownInstance(game, "B")));

        assertEquals(Status.UNCHANGED, result.status());
        assertTrue(result.writtenKeys().isEmpty());
        Decision decision = onlyDecision(result);
        assertEquals(Outcome.CANDIDATE_ENABLED_FILE, decision.outcome());
        assertEquals(List.of(decision), result.deferred());
        assertNull(loadStrict(data).getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertEquals(legacyRaw, loadStrict(data)
                .getProperty(SettingsSchema.DISABLED_MODS_KEY));
        assertTrue(repository(data).disabledMods(game, "B").isEmpty());
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t51TwoFullIndependentInstancesProduceTwoTargets() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t51/game", "A");
        addInstance(game, "B");
        markModpack(game, "A");
        markModpack(game, "B");
        writeFile(isolatedMods(game, "A").resolve("old.jar.disabled"), "a");
        writeFile(isolatedMods(game, "B").resolve("old.jar.disabled"), "b");
        Map<String, List<String>> legacy = new LinkedHashMap<>();
        legacy.put(key(game, "A"), List.of("old.jar"));
        legacy.put(key(game, "B"), List.of("old.jar"));
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyJson(legacy)));
        ModStateKey targetA = ModStateKey.of(isolatedMods(game, "A"), "old.jar");
        ModStateKey targetB = ModStateKey.of(isolatedMods(game, "B"), "old.jar");

        Result result = coordinator(data).migrate(List.of(
                new KnownInstance(game, "A"),
                new KnownInstance(game, "B")));

        assertEquals(Status.WRITTEN, result.status());
        assertEquals(Set.of(targetA, targetB), result.writtenKeys());
        ModStateSnapshot snapshot = currentSnapshot(data);
        assertEquals(2, snapshot.size());
        assertEquals(Optional.of(ModEnabledState.DISABLED), snapshot.find(targetA));
        assertEquals(Optional.of(ModEnabledState.DISABLED), snapshot.find(targetB));
    }

    @Test
    void t52SharedDirectoryIsObservedOnceForMultipleInstances() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t52/game", "A");
        addInstance(game, "B");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        Map<String, List<String>> legacy = new LinkedHashMap<>();
        legacy.put(key(game, "A"), List.of("old.jar"));
        legacy.put(key(game, "B"), List.of("old.jar"));
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyJson(legacy)));
        RecordingObserver observer = new RecordingObserver();

        Result result = coordinator(data, observer).migrate(List.of(
                new KnownInstance(game, "A"),
                new KnownInstance(game, "B")));

        assertEquals(Status.WRITTEN, result.status());
        assertEquals(1, observer.callCount(sharedMods(game)));
        assertEquals(1, observer.callCount(isolatedMods(game, "A")));
        assertEquals(1, observer.callCount(isolatedMods(game, "B")));
        assertEquals(Set.of("old.jar"), observer.requestedNames(sharedMods(game)));
    }

    @Test
    void t53MixedMigrationAddsOnlySafeDisabledCandidate() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t53/game", "A");
        addInstance(game, "B");
        addInstance(game, "C");
        addInstance(game, "D");
        addInstance(game, "E");
        writeFile(sharedMods(game).resolve("a-disabled.jar.disabled"), "a");
        writeFile(sharedMods(game).resolve("b-enabled.jar"), "b");
        writeFile(sharedMods(game).resolve("c-explicit.jar.disabled"), "c");
        writeFile(sharedMods(game).resolve("d-conflict.jar"), "d");
        writeFile(sharedMods(game).resolve("d-conflict.jar.disabled"), "d2");
        Map<String, List<String>> legacy = new LinkedHashMap<>();
        legacy.put(key(game, "A"), List.of("a-disabled.jar"));
        legacy.put(key(game, "B"), List.of("b-enabled.jar"));
        legacy.put(key(game, "C"), List.of("c-explicit.jar"));
        legacy.put(key(game, "D"), List.of("d-conflict.jar"));
        legacy.put(key(game, "E"), List.of("e-missing.jar"));
        ModStateKey explicitKey = ModStateKey.of(
                sharedMods(game), "c-explicit.jar");
        ModStateSnapshot current = snapshot(explicitKey, ModEnabledState.ENABLED);
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyJson(legacy),
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                ModStateSnapshotCodec.encode(current)));

        Result result = coordinator(data).migrate(List.of(
                new KnownInstance(game, "A"),
                new KnownInstance(game, "B"),
                new KnownInstance(game, "C"),
                new KnownInstance(game, "D"),
                new KnownInstance(game, "E")));

        assertEquals(Status.WRITTEN, result.status());
        ModStateKey added = ModStateKey.of(sharedMods(game), "a-disabled.jar");
        assertEquals(Set.of(added), result.writtenKeys());
        Set<LegacyModEntryKey> expectedHistory = Set.of(
                new LegacyModEntryKey(key(game, "A"), "a-disabled.jar"),
                new LegacyModEntryKey(key(game, "C"), "c-explicit.jar"));
        assertEquals(expectedHistory, result.recordedEntries());
        assertEquals(5, result.plan().decisions().size());
        assertTrue(result.hasDeferred());
        assertTrue(result.deferred().stream()
                .anyMatch(d -> d.outcome() == Outcome.CANDIDATE_ENABLED_FILE));
        assertTrue(result.deferred().stream()
                .anyMatch(d -> d.outcome() == Outcome.UNRESOLVED_CONFLICT));
        assertTrue(result.deferred().stream()
                .anyMatch(d -> d.outcome() == Outcome.UNRESOLVED_MISSING));
        ModStateSnapshot snapshot = currentSnapshot(data);
        assertEquals(Optional.of(ModEnabledState.DISABLED), snapshot.find(added));
        assertEquals(Optional.of(ModEnabledState.ENABLED), snapshot.find(explicitKey));
        assertTrue(snapshot.find(ModStateKey.of(
                sharedMods(game), "b-enabled.jar")).isEmpty());
        assertTrue(snapshot.find(ModStateKey.of(
                sharedMods(game), "d-conflict.jar")).isEmpty());
    }

    @Test
    void t54AndT55RepeatedMigrationIsIdempotentAndKeepsDeferredResults()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t54/game", "A");
        addInstance(game, "B");
        writeFile(sharedMods(game).resolve("a.jar.disabled"), "a");
        writeFile(sharedMods(game).resolve("b.jar"), "b");
        Map<String, List<String>> legacy = new LinkedHashMap<>();
        legacy.put(key(game, "A"), List.of("a.jar"));
        legacy.put(key(game, "B"), List.of("b.jar"));
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyJson(legacy)));
        List<KnownInstance> instances = List.of(
                new KnownInstance(game, "A"),
                new KnownInstance(game, "B"));
        ModStateMigrationCoordinator coordinator = coordinator(data);

        Result first = coordinator.migrate(instances);
        assertEquals(Status.WRITTEN, first.status());
        assertEquals(Set.of(ModStateKey.of(sharedMods(game), "a.jar")),
                first.writtenKeys());
        assertEquals(Set.of(new LegacyModEntryKey(key(game, "A"), "a.jar")),
                first.recordedEntries());
        assertEquals(1, backupFiles(data).size());
        ModStateSnapshot afterFirst = currentSnapshot(data);

        Result second = coordinator.migrate(instances);
        assertEquals(Status.UNCHANGED, second.status());
        assertTrue(second.writtenKeys().isEmpty());
        assertTrue(second.recordedEntries().isEmpty());
        assertEquals(1, backupFiles(data).size());
        assertTrue(second.hasDeferred());
        assertEquals(1, second.plan().decisions().size());
        assertEquals(Outcome.CANDIDATE_ENABLED_FILE,
                second.plan().decisions().get(0).outcome());
        assertTrue(second.deferred().stream()
                .anyMatch(d -> d.outcome() == Outcome.CANDIDATE_ENABLED_FILE));
        assertEquals(afterFirst, currentSnapshot(data));
        assertTrue(temporaryFiles(data).isEmpty());
    }

    @Test
    void t56DeferredTargetCanBeMigratedLaterWhenDiskBecomesUniquelyDisabled()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t56/game", "A");
        Path enabledFile = sharedMods(game).resolve("old.jar");
        writeFile(enabledFile, "enabled");
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));
        ModStateMigrationCoordinator coordinator = coordinator(data);
        List<KnownInstance> instances = List.of(new KnownInstance(game, "A"));

        Result first = coordinator.migrate(instances);
        assertEquals(Status.UNCHANGED, first.status());
        assertEquals(Outcome.CANDIDATE_ENABLED_FILE, onlyDecision(first).outcome());
        assertTrue(backupFiles(data).isEmpty());
        assertNull(loadStrict(data).getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));

        Files.delete(enabledFile);
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        Result second = coordinator.migrate(instances);

        assertEquals(Status.WRITTEN, second.status());
        ModStateKey target = ModStateKey.of(sharedMods(game), "old.jar");
        assertEquals(Set.of(target), second.writtenKeys());
        assertModState(target, ModEnabledState.DISABLED, data);
        assertEquals(1, backupFiles(data).size());
    }

    @Test
    void t57NewSnapshotPreservesUnrelatedDirectoryFileAndExplicitEnabledState()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t57/game", "A");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        Path unrelatedFile = temp.resolve("t57/unrelated/mods/keep.jar");
        writeFile(unrelatedFile, "keep");
        ModStateKey keepKey = ModStateKey.of(
                temp.resolve("t57/unrelated/mods"), "keep.jar");
        ModStateSnapshot current = snapshot(keepKey, ModEnabledState.ENABLED);
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyRaw,
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                ModStateSnapshotCodec.encode(current)));

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.WRITTEN, result.status());
        ModStateKey target = ModStateKey.of(sharedMods(game), "old.jar");
        ModStateSnapshot snapshot = currentSnapshot(data);
        assertEquals(2, snapshot.size());
        assertEquals(Optional.of(ModEnabledState.ENABLED), snapshot.find(keepKey));
        assertEquals(Optional.of(ModEnabledState.DISABLED), snapshot.find(target));
        assertEquals("keep", Files.readString(unrelatedFile));
    }

    @Test
    void t58ChineseAndEmojiDirectoriesAndFileNamesRoundTrip() throws IOException {
        Path data = dataDir();
        Path game = temp.resolve("中文游戏-😀").resolve("game");
        String instanceId = "实例-😀";
        addInstance(game, instanceId);
        Path disabledFile = sharedMods(game).resolve("中文Mod-😀.jar.disabled");
        writeFile(disabledFile, "disabled");
        String legacyRaw = legacyJson(
                Map.of(key(game, instanceId), List.of("中文Mod-😀.jar")));
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, instanceId)));

        assertEquals(Status.WRITTEN, result.status());
        ModStateKey target = ModStateKey.of(
                sharedMods(game), "中文Mod-😀.jar");
        assertEquals(Set.of(target), result.writtenKeys());
        ModStateSnapshot snapshot = currentSnapshot(data);
        assertEquals(Optional.of(ModEnabledState.DISABLED), snapshot.find(target));
        assertEquals(legacyRaw, loadStrict(data)
                .getProperty(SettingsSchema.DISABLED_MODS_KEY));
        assertTrue(Files.exists(disabledFile));
    }

    @Test
    void t59UppercaseDisabledSuffixIsRecognizedAsDisabled() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t59/game", "A");
        Path disabledFile = sharedMods(game).resolve("old.jar.DISABLED");
        writeFile(disabledFile, "disabled");
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.WRITTEN, result.status());
        ModStateKey target = ModStateKey.of(sharedMods(game), "old.jar");
        assertEquals(Set.of(target), result.writtenKeys());
        assertModState(target, ModEnabledState.DISABLED, data);
        assertTrue(Files.exists(disabledFile));
    }

    @Test
    void t60RawPropertiesCommentsEscapesUnknownKeysAndAccountsArePreserved()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t60/game", "A");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        String content = "# CAML settings\n"
                + "maxMemoryMb=4096\n"
                + "unknownKey=keep-me\n"
                + "unknownUnicode=\\u4e2d\\u6587\n"
                + "instanceAccounts={\"binding\":\"acc\"}\n"
                + SettingsSchema.DISABLED_MODS_KEY + "=" + legacyRaw + "\n";
        writeRaw(data, content);
        byte[] before = readSettings(data);

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.WRITTEN, result.status());
        Properties loaded = loadStrict(data);
        assertEquals("4096", loaded.getProperty("maxMemoryMb"));
        assertEquals("keep-me", loaded.getProperty("unknownKey"));
        assertEquals("中文", loaded.getProperty("unknownUnicode"));
        assertEquals("{\"binding\":\"acc\"}",
                loaded.getProperty(SettingsSchema.INSTANCE_ACCOUNTS_KEY));
        assertEquals(legacyRaw, loaded.getProperty(SettingsSchema.DISABLED_MODS_KEY));
        assertEquals(1, backupFiles(data).size());
        assertArrayEquals(before, Files.readAllBytes(backupFiles(data).get(0)));
    }

    @Test
    void t61ToT64BlockedConfigurationsDoNotObserveDiskOrWrite() throws IOException {
        assertBlockedConfiguration(
                dataDir().resolve("t61"),
                SettingsSchema.DISABLED_MODS_KEY,
                "{\"bad\":null,\"good\":[\"old.jar\"]}",
                PlanStatus.BLOCKED_LEGACY_PARTIAL);
        assertBlockedConfiguration(
                dataDir().resolve("t62"),
                SettingsSchema.DISABLED_MODS_KEY,
                "{not-json",
                PlanStatus.BLOCKED_LEGACY_INVALID);
        assertBlockedConfiguration(
                dataDir().resolve("t63"),
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                "{\"version\":1,\"entries\":\"bad\"}",
                PlanStatus.BLOCKED_CURRENT_INVALID);
        assertBlockedConfiguration(
                dataDir().resolve("t64"),
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                "{\"version\":2,\"entries\":[]}",
                PlanStatus.BLOCKED_CURRENT_UNSUPPORTED);
    }

    @Test
    void t65DuplicatePropertiesAreRejectedWithoutQuarantine() throws IOException {
        Path data = dataDir();
        writeRaw(data, "disabledMods={}\ndisabledMods={}\n");
        byte[] before = readSettings(data);

        assertThrows(IOException.class, () -> coordinator(data).migrate(List.of()));

        assertArrayEquals(before, readSettings(data));
        assertEquals(List.of("settings.properties"), directoryEntries(data));
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t66InvalidUnicodeEscapeIsRejectedWithCauseAndUnchangedConfig()
            throws IOException {
        Path data = dataDir();
        writeRaw(data, "disabledMods=\\uZZZZ\n");
        byte[] before = readSettings(data);

        IOException failure = assertThrows(IOException.class,
                () -> coordinator(data).migrate(List.of()));

        assertNotNull(failure.getCause());
        assertArrayEquals(before, readSettings(data));
        assertTrue(backupFiles(data).isEmpty());
        assertTrue(directoryEntries(data).stream()
                .noneMatch(name -> name.contains("corrupt")));
    }

    @Test
    void t67InvalidMatchedInstanceLayoutPropagatesCollectorIOException()
            throws IOException {
        Path data = dataDir();
        Path game = temp.resolve("t67/game");
        Files.createDirectories(game);
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));
        byte[] before = readSettings(data);

        assertThrows(IOException.class, () -> coordinator(data).migrate(
                List.of(new KnownInstance(game, "A"))));

        assertArrayEquals(before, readSettings(data));
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t68BackupTargetCollisionFailsWithoutPublishing() throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t68");
        byte[] before = readSettings(data);
        Path collision = data.resolve("collision.bak");
        Files.writeString(collision, "historical", StandardCharsets.UTF_8);
        SettingsStore store = new SettingsStore(
                data, REAL_WRITER, REAL_PUBLISHER, settings -> collision);
        ModStateMigrationCoordinator coordinator = new ModStateMigrationCoordinator(
                new ModStateSettingsRepository(store));

        FileAlreadyExistsException failure = assertThrows(
                FileAlreadyExistsException.class,
                () -> coordinator.migrate(List.of(setup.instance())));

        assertNotNull(failure);
        assertArrayEquals(before, readSettings(data));
        assertEquals("historical", Files.readString(collision));
        assertTrue(backupFiles(data).isEmpty());
        assertTrue(temporaryFiles(data).isEmpty());
    }

    @Test
    void t69TemporaryFileWriteFailureFailsWithoutPublishing() throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t69");
        byte[] before = readSettings(data);
        IOException injected = new IOException("synthetic-temp-write");
        SettingsStore store = new SettingsStore(
                data,
                (file, content) -> {
                    throw injected;
                },
                REAL_PUBLISHER,
                uniqueBackupTarget(data));
        ModStateMigrationCoordinator coordinator = new ModStateMigrationCoordinator(
                new ModStateSettingsRepository(store));

        IOException failure = assertThrows(IOException.class,
                () -> coordinator.migrate(List.of(setup.instance())));

        assertSame(injected, failure);
        assertArrayEquals(before, readSettings(data));
        assertTrue(backupFiles(data).isEmpty());
        assertTrue(temporaryFiles(data).isEmpty());

        Path data2 = temp.resolve("data2");
        MigrationSetup setup2 = prepareDisabledCandidate(data2, "t69-strict");
        byte[] before2 = readSettings(data2);
        AtomicInteger writeCalls = new AtomicInteger();
        IOException strictInjected = new IOException("synthetic-strict-temp-write");
        SettingsStore secondStore = new SettingsStore(
                data2,
                (file, content) -> {
                    if (writeCalls.getAndIncrement() == 0) {
                        Files.write(file, content);
                    } else {
                        throw strictInjected;
                    }
                },
                REAL_PUBLISHER,
                uniqueBackupTarget(data2));
        ModStateMigrationCoordinator secondCoordinator =
                new ModStateMigrationCoordinator(
                        new ModStateSettingsRepository(secondStore));

        IOException secondFailure = assertThrows(IOException.class,
                () -> secondCoordinator.migrate(List.of(setup2.instance())));

        assertSame(strictInjected, secondFailure);
        assertArrayEquals(before2, readSettings(data2));
        assertEquals(1, backupFiles(data2).size());
        assertArrayEquals(before2, Files.readAllBytes(backupFiles(data2).get(0)));
        assertTrue(temporaryFiles(data2).isEmpty());
    }

    @Test
    void t70PublishFailureKeepsPublishedBackupAndOriginalConfig() throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t70");
        byte[] before = readSettings(data);
        IOException injected = new IOException("synthetic-publish");
        SettingsStore store = new SettingsStore(
                data,
                REAL_WRITER,
                (source, target) -> {
                    throw injected;
                },
                uniqueBackupTarget(data));
        ModStateMigrationCoordinator coordinator = new ModStateMigrationCoordinator(
                new ModStateSettingsRepository(store));

        IOException failure = assertThrows(IOException.class,
                () -> coordinator.migrate(List.of(setup.instance())));

        assertSame(injected, failure);
        assertArrayEquals(before, readSettings(data));
        assertEquals(1, backupFiles(data).size());
        assertArrayEquals(before, Files.readAllBytes(backupFiles(data).get(0)));
        assertTrue(temporaryFiles(data).isEmpty());
    }

    @Test
    void t71AtomicMoveNotSupportedPropagatesWithoutFallback() throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t71");
        byte[] before = readSettings(data);
        AtomicMoveNotSupportedException injected =
                new AtomicMoveNotSupportedException("source", "target", "no-atomic");
        SettingsStore store = new SettingsStore(
                data,
                REAL_WRITER,
                (source, target) -> {
                    throw injected;
                },
                uniqueBackupTarget(data));
        ModStateMigrationCoordinator coordinator = new ModStateMigrationCoordinator(
                new ModStateSettingsRepository(store));

        AtomicMoveNotSupportedException failure = assertThrows(
                AtomicMoveNotSupportedException.class,
                () -> coordinator.migrate(List.of(setup.instance())));

        assertSame(injected, failure);
        assertArrayEquals(before, readSettings(data));
        assertEquals(1, backupFiles(data).size());
        assertTrue(temporaryFiles(data).isEmpty());
    }

    @Test
    void t72AssertionErrorDuringPublishPreservesBackupAndCleansTemporaryFile()
            throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t72");
        byte[] before = readSettings(data);
        AssertionError injected = new AssertionError("synthetic-publish-error");
        SettingsStore store = new SettingsStore(
                data,
                REAL_WRITER,
                (source, target) -> {
                    throw injected;
                },
                uniqueBackupTarget(data));
        ModStateMigrationCoordinator coordinator = new ModStateMigrationCoordinator(
                new ModStateSettingsRepository(store));

        AssertionError failure = assertThrows(AssertionError.class,
                () -> coordinator.migrate(List.of(setup.instance())));

        assertSame(injected, failure);
        assertArrayEquals(before, readSettings(data));
        assertEquals(1, backupFiles(data).size());
        assertArrayEquals(before, Files.readAllBytes(backupFiles(data).get(0)));
        assertTrue(temporaryFiles(data).isEmpty());
    }

    @Test
    void t73LegacyChangeDuringObservationReturnsStaleAndPreservesChange()
            throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t73");
        SettingsStore store = new SettingsStore(data);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        String changedLegacy = legacyJson(Map.of(
                key(setup.game(), "A"), List.of("old.jar"),
                key(setup.game(), "B"), List.of("other.jar")));
        RecordingObserver observer = new RecordingObserver();
        AtomicBoolean changed = new AtomicBoolean();
        observer.onObserve(() -> {
            if (changed.compareAndSet(false, true)) {
                runIoUnchecked(() -> store.update(properties -> properties.setProperty(
                        SettingsSchema.DISABLED_MODS_KEY, changedLegacy)));
            }
        });
        ModStateMigrationCoordinator coordinator = new ModStateMigrationCoordinator(
                repository, new ModStateMigrationCollector(observer));

        Result result = coordinator.migrate(List.of(setup.instance()));

        assertEquals(Status.STALE, result.status());
        assertTrue(result.writtenKeys().isEmpty());
        assertNull(store.loadStrict().getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertEquals(changedLegacy, store.loadStrict()
                .getProperty(SettingsSchema.DISABLED_MODS_KEY));
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t74SnapshotChangeDuringObservationReturnsStaleAndPreservesNewState()
            throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t74");
        SettingsStore store = new SettingsStore(data);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        ModStateSnapshot replacement = snapshot(
                ModStateKey.of(temp.resolve("t74/explicit/mods"), "explicit.jar"),
                ModEnabledState.DISABLED);
        String replacementRaw = ModStateSnapshotCodec.encode(replacement);
        RecordingObserver observer = new RecordingObserver();
        AtomicBoolean changed = new AtomicBoolean();
        observer.onObserve(() -> {
            if (changed.compareAndSet(false, true)) {
                runIoUnchecked(() -> store.update(properties -> properties.setProperty(
                        SettingsSchema.MOD_STATE_SNAPSHOT_KEY, replacementRaw)));
            }
        });
        ModStateMigrationCoordinator coordinator = new ModStateMigrationCoordinator(
                repository, new ModStateMigrationCollector(observer));

        Result result = coordinator.migrate(List.of(setup.instance()));

        assertEquals(Status.STALE, result.status());
        assertTrue(result.writtenKeys().isEmpty());
        assertEquals(replacement, ModStateSnapshotCodec.decode(
                store.loadStrict().getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY))
                .snapshot().orElseThrow());
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t75UnrelatedSettingChangeDuringObservationStillWritesAndIsPreserved()
            throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t75");
        SettingsStore store = new SettingsStore(data);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        RecordingObserver observer = new RecordingObserver();
        AtomicBoolean changed = new AtomicBoolean();
        observer.onObserve(() -> {
            if (changed.compareAndSet(false, true)) {
                runIoUnchecked(() -> store.update(properties -> properties.setProperty(
                        SettingsSchema.MAX_MEMORY_KEY, "8192")));
            }
        });
        ModStateMigrationCoordinator coordinator = new ModStateMigrationCoordinator(
                repository, new ModStateMigrationCollector(observer));

        Result result = coordinator.migrate(List.of(setup.instance()));

        assertEquals(Status.WRITTEN, result.status());
        assertEquals(Set.of(setup.target()), result.writtenKeys());
        assertEquals("8192", store.loadStrict()
                .getProperty(SettingsSchema.MAX_MEMORY_KEY));
        assertModState(setup.target(), ModEnabledState.DISABLED, data);
    }

    @Test
    void t76ObservationDoesNotHoldSettingsWriteLock() throws Exception {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t76");
        SettingsStore store = new SettingsStore(data);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        CountDownLatch observing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        RecordingObserver observer = new RecordingObserver();
        observer.onObserve(() -> {
            observing.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("等待释放目录观察超时");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        });
        ModStateMigrationCoordinator coordinator = new ModStateMigrationCoordinator(
                repository, new ModStateMigrationCollector(observer));
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Result> migration = executor.submit(
                    () -> coordinator.migrate(List.of(setup.instance())));
            assertTrue(observing.await(5, TimeUnit.SECONDS));
            Future<?> update = executor.submit(() -> {
                store.update(properties -> properties.setProperty(
                        SettingsSchema.MAX_MEMORY_KEY, "8192"));
                return null;
            });
            update.get(5, TimeUnit.SECONDS);
            assertFalse(migration.isDone());
            release.countDown();
            Result result = migration.get(5, TimeUnit.SECONDS);
            assertEquals(Status.WRITTEN, result.status());
            assertEquals("8192", store.loadStrict()
                    .getProperty(SettingsSchema.MAX_MEMORY_KEY));
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void t77NoAddedTargetsStillDetectsStaleInsteadOfReturningUnchanged()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t77/game", "A");
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));
        SettingsStore store = new SettingsStore(data);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        String changedLegacy = legacyJson(Map.of(
                key(game, "A"), List.of("old.jar", "other.jar")));
        RecordingObserver observer = new RecordingObserver();
        AtomicBoolean changed = new AtomicBoolean();
        observer.onObserve(() -> {
            if (changed.compareAndSet(false, true)) {
                runIoUnchecked(() -> store.update(properties -> properties.setProperty(
                        SettingsSchema.DISABLED_MODS_KEY, changedLegacy)));
            }
        });
        ModStateMigrationCoordinator coordinator = new ModStateMigrationCoordinator(
                repository, new ModStateMigrationCollector(observer));

        Result result = coordinator.migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.STALE, result.status());
        assertFalse(result.plan().isBlocked());
        assertTrue(result.writtenKeys().isEmpty());
        assertEquals(Outcome.UNRESOLVED_MISSING, onlyDecision(result).outcome());
        assertEquals(changedLegacy, store.loadStrict()
                .getProperty(SettingsSchema.DISABLED_MODS_KEY));
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t78AfterStaleMigrationRereadsConfigAndReplans() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t78/game", "A");
        addInstance(game, "B");
        Path enabledFile = sharedMods(game).resolve("old.jar");
        writeFile(enabledFile, "enabled");
        Map<String, List<String>> initialLegacy = new LinkedHashMap<>();
        initialLegacy.put(key(game, "A"), List.of("old.jar"));
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyJson(initialLegacy)));
        Map<String, List<String>> updatedLegacy = new LinkedHashMap<>();
        updatedLegacy.put(key(game, "A"), List.of("old.jar"));
        updatedLegacy.put(key(game, "B"), List.of("old.jar"));
        String updatedLegacyRaw = legacyJson(updatedLegacy);
        AtomicBoolean mutate = new AtomicBoolean(true);
        SettingsStore store = new SettingsStore(data);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        RecordingObserver observer = new RecordingObserver();
        observer.onObserve(() -> {
            if (mutate.getAndSet(false)) {
                runIoUnchecked(() -> store.update(properties ->
                        properties.setProperty(
                                SettingsSchema.DISABLED_MODS_KEY, updatedLegacyRaw)));
            }
        });
        ModStateMigrationCoordinator coordinator = new ModStateMigrationCoordinator(
                repository, new ModStateMigrationCollector(observer));
        List<KnownInstance> instances = List.of(
                new KnownInstance(game, "A"),
                new KnownInstance(game, "B"));

        Result first = coordinator.migrate(instances);

        assertEquals(Status.STALE, first.status());
        assertEquals(1, first.plan().decisions().size());
        assertTrue(first.writtenKeys().isEmpty());
        int callsAfterFirst = observer.totalCalls();

        Files.delete(enabledFile);
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        Result second = coordinator.migrate(instances);

        assertEquals(Status.WRITTEN, second.status());
        assertEquals(2, second.plan().decisions().size());
        assertEquals(1, second.writtenKeys().size());
        assertTrue(observer.totalCalls() > callsAfterFirst);
        assertEquals(1, backupFiles(data).size());
    }

    @Test
    void t79TwoCoordinatorsSharingRepositoryWriteOnceAndStaleOnce() throws Exception {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t79");
        SettingsStore store = new SettingsStore(data);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        BarrierObserver observer = new BarrierObserver();
        ModStateMigrationCoordinator first = new ModStateMigrationCoordinator(
                repository, new ModStateMigrationCollector(observer));
        ModStateMigrationCoordinator second = new ModStateMigrationCoordinator(
                repository, new ModStateMigrationCollector(observer));
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<Result> firstFuture = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return first.migrate(List.of(setup.instance()));
            });
            Future<Result> secondFuture = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return second.migrate(List.of(setup.instance()));
            });
            start.countDown();
            Result firstResult = firstFuture.get(10, TimeUnit.SECONDS);
            Result secondResult = secondFuture.get(10, TimeUnit.SECONDS);
            List<Status> statuses = List.of(
                    firstResult.status(), secondResult.status());
            assertEquals(1, statuses.stream()
                    .filter(status -> status == Status.WRITTEN).count());
            assertEquals(1, statuses.stream()
                    .filter(status -> status == Status.STALE).count());
            Result written = firstResult.status() == Status.WRITTEN
                    ? firstResult : secondResult;
            Result stale = firstResult.status() == Status.STALE
                    ? firstResult : secondResult;
            assertEquals(Set.of(setup.target()), written.writtenKeys());
            LegacyModEntryKey historyEntry = new LegacyModEntryKey(
                    key(setup.game(), "A"), "old.jar");
            assertEquals(Set.of(historyEntry), written.recordedEntries());
            assertTrue(stale.writtenKeys().isEmpty());
            assertTrue(stale.recordedEntries().isEmpty());
            assertEquals(1, backupFiles(data).size());
            ModStateSettingsRepository.StateInputs inputs =
                    repository.readStateInputs();
            ModStateSnapshot snapshot = inputs.current()
                    .snapshot().orElseThrow();
            assertEquals(1, snapshot.size());
            assertEquals(Optional.of(ModEnabledState.DISABLED),
                    snapshot.find(setup.target()));
            assertTrue(inputs.history().history().orElseThrow()
                    .contains(historyEntry));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void t80CallerMutationOfInstanceListDoesNotAffectRunningMigration()
            throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t80");
        List<KnownInstance> instances = new ArrayList<>(
                List.of(setup.instance()));
        RecordingObserver observer = new RecordingObserver();
        observer.onObserve(instances::clear);

        Result result = coordinator(data, observer).migrate(instances);

        assertEquals(Status.WRITTEN, result.status());
        assertEquals(Set.of(setup.target()), result.writtenKeys());
        assertTrue(instances.isEmpty());
        assertThrows(NullPointerException.class,
                () -> coordinator(data).migrate(null));
        List<KnownInstance> withNull = new ArrayList<>();
        withNull.add(null);
        assertThrows(NullPointerException.class,
                () -> coordinator(data).migrate(withNull));
    }

    @Test
    void t80bInputsFrozenBeforeReadingProperties() throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t80b");
        SettingsStore store = new SettingsStore(data);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        RecordingObserver observer = new RecordingObserver();
        AtomicBoolean visited = new AtomicBoolean();
        AbstractList<KnownInstance> instances = new AbstractList<>() {
            @Override
            public KnownInstance get(int index) {
                if (index != 0) {
                    throw new IndexOutOfBoundsException("index: " + index);
                }
                if (visited.compareAndSet(false, true)) {
                    runIoUnchecked(() -> store.update(properties ->
                            properties.remove(SettingsSchema.DISABLED_MODS_KEY)));
                }
                return setup.instance();
            }

            @Override
            public int size() {
                return 1;
            }
        };
        ModStateMigrationCoordinator coordinator = new ModStateMigrationCoordinator(
                repository, new ModStateMigrationCollector(observer));

        Result result = coordinator.migrate(instances);

        assertTrue(visited.get());
        assertEquals(Status.UNCHANGED, result.status());
        assertFalse(result.plan().isBlocked());
        assertTrue(result.plan().decisions().isEmpty());
        assertTrue(result.writtenKeys().isEmpty());
        assertEquals(0, observer.totalCalls());
        assertTrue(backupFiles(data).isEmpty());
        assertNull(store.loadStrict().getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertNull(store.loadStrict().getProperty(SettingsSchema.DISABLED_MODS_KEY));
    }

    @Test
    void t81ResultCollectionsAreDefensivelyCopiedAndUnmodifiable() {
        ModStateKey writtenKey = ModStateKey.of(temp.resolve("t81/mods"), "a.jar");
        ModStateKey deferredKey = ModStateKey.of(temp.resolve("t81/mods"), "b.jar");
        Decision writtenDecision = new Decision(
                "legacy-a", "a.jar", Outcome.CANDIDATE_DISABLED_FILE,
                Optional.of(writtenKey));
        Decision deferredDecision = new Decision(
                "legacy-b", "b.jar", Outcome.CANDIDATE_ENABLED_FILE,
                Optional.of(deferredKey));
        MigrationPlan plan = new MigrationPlan(
                PlanStatus.READY, List.of(writtenDecision, deferredDecision));
        LegacyModEntryKey recordedKey = new LegacyModEntryKey(
                "legacy-a", "a.jar");
        LegacyModEntryKey extraRecordedKey = new LegacyModEntryKey(
                "legacy-b", "b.jar");
        Set<ModStateKey> writtenInput = new LinkedHashSet<>();
        writtenInput.add(writtenKey);
        Set<LegacyModEntryKey> recordedInput = new LinkedHashSet<>();
        recordedInput.add(recordedKey);
        List<Decision> deferredInput = new ArrayList<>();
        deferredInput.add(deferredDecision);

        Result result = new Result(
                Status.WRITTEN, plan, writtenInput, recordedInput, deferredInput);
        writtenInput.add(deferredKey);
        recordedInput.add(extraRecordedKey);
        deferredInput.clear();

        assertEquals(Set.of(writtenKey), result.writtenKeys());
        assertEquals(Set.of(recordedKey), result.recordedEntries());
        assertEquals(List.of(deferredDecision), result.deferred());
        assertTrue(result.hasDeferred());
        assertThrows(UnsupportedOperationException.class,
                () -> result.writtenKeys().add(writtenKey));
        assertThrows(UnsupportedOperationException.class,
                () -> result.recordedEntries().add(recordedKey));
        assertThrows(UnsupportedOperationException.class,
                () -> result.deferred().add(deferredDecision));
    }

    @Test
    void t82ToT84ResultInvariantsAreEnforced() {
        ModStateKey key = ModStateKey.of(temp.resolve("t82/mods"), "a.jar");
        Decision decision = new Decision(
                "legacy-a", "a.jar", Outcome.CANDIDATE_DISABLED_FILE, Optional.of(key));
        MigrationPlan ready = new MigrationPlan(PlanStatus.READY, List.of(decision));
        MigrationPlan blocked = new MigrationPlan(
                PlanStatus.BLOCKED_LEGACY_INVALID, List.of());
        LegacyModEntryKey recordedKey = new LegacyModEntryKey(
                "legacy-a", "a.jar");

        assertThrows(IllegalArgumentException.class,
                () -> new Result(Status.BLOCKED, ready, Set.of(), Set.of(), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new Result(Status.UNCHANGED, blocked, Set.of(), Set.of(), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new Result(Status.BLOCKED, blocked, Set.of(key), Set.of(), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new Result(Status.BLOCKED, blocked, Set.of(),
                        Set.of(recordedKey), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new Result(Status.BLOCKED, blocked, Set.of(), Set.of(), List.of(decision)));
        assertThrows(IllegalArgumentException.class,
                () -> new Result(Status.STALE, ready, Set.of(key), Set.of(), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new Result(Status.STALE, ready, Set.of(),
                        Set.of(recordedKey), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new Result(Status.UNCHANGED, ready, Set.of(),
                        Set.of(recordedKey), List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new Result(Status.WRITTEN, ready, Set.of(), Set.of(), List.of()));
        Set<LegacyModEntryKey> nullRecordedEntries = new LinkedHashSet<>();
        nullRecordedEntries.add(null);
        assertThrows(NullPointerException.class,
                () -> new Result(Status.WRITTEN, ready, Set.of(key),
                        nullRecordedEntries, List.of()));

        Result valid = new Result(
                Status.WRITTEN, ready, Set.of(key), Set.of(), List.of());
        assertEquals(Status.WRITTEN, valid.status());
        assertEquals(Set.of(key), valid.writtenKeys());
        Result historyOnly = new Result(Status.WRITTEN, ready, Set.of(),
                Set.of(recordedKey), List.of());
        assertEquals(Set.of(recordedKey), historyOnly.recordedEntries());
    }

    @Test
    void t85MigrationWritesNoCompletionMarker() throws IOException {
        Path data = dataDir();
        prepareDisabledCandidate(data, "t85");
        Path game = temp.resolve("t85/game");

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.WRITTEN, result.status());
        assertEquals(Set.of(
                new LegacyModEntryKey(key(game, "A"), "old.jar")),
                result.recordedEntries());
        Properties loaded = loadStrict(data);
        Set<String> names = loaded.stringPropertyNames();
        assertEquals(Set.of(
                SettingsSchema.DISABLED_MODS_KEY,
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY), names);
        ModStateMigrationHistoryCodec.Decoded history =
                repository(data).readStateInputs().history();
        assertEquals(ModStateMigrationHistoryCodec.Status.VALID,
                history.status());
        assertTrue(history.history().orElseThrow().contains(
                new LegacyModEntryKey(key(game, "A"), "old.jar")));
    }

    @Test
    void t86MigrationLeavesAllModFilesAndDirectoryTreeUnchanged() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t86/game", "A");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        writeFile(sharedMods(game).resolve("unrelated.jar"), "unrelated");
        writeFile(sharedMods(game).resolve("sub/data.txt"), "data");
        writeFile(isolatedMods(game, "A").resolve("other.jar"), "other");
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));
        List<String> entriesBefore = treeEntries(game);
        Map<String, byte[]> filesBefore = fileContents(game);

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.WRITTEN, result.status());
        assertEquals(entriesBefore, treeEntries(game));
        Map<String, byte[]> filesAfter = fileContents(game);
        assertEquals(filesBefore.keySet(), filesAfter.keySet());
        for (Map.Entry<String, byte[]> entry : filesBefore.entrySet()) {
            assertArrayEquals(entry.getValue(), filesAfter.get(entry.getKey()),
                    entry.getKey());
        }
    }

    private Path dataDir() {
        return temp.resolve("data");
    }

    private static Path settingsFile(Path dataDirectory) {
        return dataDirectory.resolve("settings.properties");
    }

    private ModStateMigrationCoordinator coordinator(Path dataDirectory) {
        return new ModStateMigrationCoordinator(repository(dataDirectory));
    }

    private ModStateMigrationCoordinator coordinator(
            Path dataDirectory,
            ModStateMigrationCollector.ModDirectoryObserver observer
    ) {
        return new ModStateMigrationCoordinator(
                repository(dataDirectory),
                new ModStateMigrationCollector(observer));
    }

    private SettingsStore store(Path dataDirectory) {
        return new SettingsStore(dataDirectory);
    }

    private ModStateSettingsRepository repository(Path dataDirectory) {
        return new ModStateSettingsRepository(store(dataDirectory));
    }

    private Path createInstance(String relativeName, String instanceId)
            throws IOException {
        Path game = temp.resolve(relativeName);
        addInstance(game, instanceId);
        return game;
    }

    private static void addInstance(Path game, String instanceId) throws IOException {
        Path version = game.resolve("versions").resolve(instanceId);
        Files.createDirectories(version);
        Files.writeString(
                version.resolve(instanceId + ".json"),
                "{}",
                StandardCharsets.UTF_8);
    }

    private static void markModpack(Path game, String instanceId) throws IOException {
        writeFile(
                game.resolve("versions").resolve(instanceId)
                        .resolve(GameDataLayout.MODPACK_MARKER_FILE),
                "{}");
    }

    private static Path sharedMods(Path game) {
        return game.resolve("mods");
    }

    private static Path isolatedMods(Path game, String instanceId) {
        return game.resolve("versions").resolve(instanceId).resolve("mods");
    }

    private static String key(Path game, String instanceId) {
        return SettingsCodec.instanceKey(game, instanceId);
    }

    private static void writeFile(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private void writeProperties(Path dataDirectory, Map<String, String> values)
            throws IOException {
        Files.createDirectories(dataDirectory);
        Properties properties = new Properties();
        values.forEach(properties::setProperty);
        try (var output = Files.newOutputStream(settingsFile(dataDirectory))) {
            properties.store(output, null);
        }
        Properties loaded = new Properties();
        try (var input = Files.newInputStream(settingsFile(dataDirectory))) {
            loaded.load(input);
        }
        assertEquals(properties, loaded);
    }

    private void writeRaw(Path dataDirectory, String content) throws IOException {
        Files.createDirectories(dataDirectory);
        Files.write(settingsFile(dataDirectory),
                content.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static byte[] readSettings(Path dataDirectory) throws IOException {
        return Files.readAllBytes(settingsFile(dataDirectory));
    }

    private static Properties loadStrict(Path dataDirectory) throws IOException {
        return new SettingsStore(dataDirectory).loadStrict();
    }

    private static ModStateSnapshot currentSnapshot(Path dataDirectory)
            throws IOException {
        return new ModStateSettingsRepository(new SettingsStore(dataDirectory))
                .readStateInputs().current().snapshot().orElseThrow();
    }

    private static ModStateSnapshot snapshot(
            ModStateKey key,
            ModEnabledState state
    ) {
        return ModStateSnapshot.empty().with(key, state);
    }

    private static String legacyJson(Map<String, List<String>> states) {
        return GSON.toJson(states);
    }

    private static SettingsStore.BackupTargetProvider uniqueBackupTarget(Path data) {
        return settings -> data.resolve(
                "settings.properties.pre-update-" + UUID.randomUUID() + ".bak");
    }

    private MigrationSetup prepareDisabledCandidate(Path data, String name)
            throws IOException {
        Path game = createInstance(name + "/game", "A");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        String legacyRaw = legacyJson(Map.of(key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));
        return new MigrationSetup(
                game,
                new KnownInstance(game, "A"),
                ModStateKey.of(sharedMods(game), "old.jar"),
                legacyRaw);
    }

    private void assertModState(
            ModStateKey target,
            ModEnabledState expected,
            Path data
    ) throws IOException {
        assertEquals(Optional.of(expected), currentSnapshot(data).find(target));
    }

    private static Decision onlyDecision(Result result) {
        assertEquals(1, result.plan().decisions().size());
        return result.plan().decisions().get(0);
    }

    private static Decision decisionFor(Result result, Outcome outcome) {
        return result.plan().decisions().stream()
                .filter(decision -> decision.outcome() == outcome)
                .findFirst()
                .orElseThrow();
    }

    private void assertBlockedConfiguration(
            Path data,
            String propertyKey,
            String raw,
            PlanStatus expectedStatus
    ) throws IOException {
        Path game = temp.resolve("blocked-" + data.getFileName()).resolve("game");
        addInstance(game, "A");
        writeProperties(data, Map.of(propertyKey, raw));
        byte[] before = readSettings(data);
        RecordingObserver observer = new RecordingObserver();

        Result result = coordinator(data, observer).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.BLOCKED, result.status());
        assertEquals(expectedStatus, result.plan().status());
        assertTrue(result.plan().isBlocked());
        assertTrue(result.writtenKeys().isEmpty());
        assertTrue(result.deferred().isEmpty());
        assertEquals(0, observer.totalCalls());
        assertArrayEquals(before, readSettings(data));
        assertTrue(backupFiles(data).isEmpty());
        assertTrue(temporaryFiles(data).isEmpty());
        assertTrue(directoryEntries(data).stream()
                .noneMatch(name -> name.contains("corrupt")));
    }

    private static List<String> directoryEntries(Path directory) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            return entries
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    private static List<Path> backupFiles(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(directory)) {
            return entries
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.startsWith("settings.properties.pre-update-")
                                && name.endsWith(".bak");
                    })
                    .sorted()
                    .toList();
        }
    }

    private static List<Path> temporaryFiles(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(directory)) {
            return entries
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.startsWith(".caml-settings-")
                                || name.startsWith(".caml-atomic-");
                    })
                    .sorted()
                    .toList();
        }
    }

    private static List<String> treeEntries(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths
                    .map(path -> root.relativize(path).toString())
                    .sorted()
                    .toList();
        }
    }

    private static Map<String, byte[]> fileContents(Path root) throws IOException {
        Map<String, byte[]> result = new TreeMap<>();
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                result.put(root.relativize(path).toString(), Files.readAllBytes(path));
            }
        }
        return result;
    }

    private static void runIoUnchecked(IoAction action) {
        try {
            action.run();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @FunctionalInterface
    private interface IoAction {
        void run() throws IOException;
    }

    private record MigrationSetup(
            Path game,
            KnownInstance instance,
            ModStateKey target,
            String legacyRaw
    ) {
    }

    private static final class RecordingObserver
            implements ModStateMigrationCollector.ModDirectoryObserver {
        private final ModStateDiskObserver delegate = new ModStateDiskObserver();
        private final Map<Path, Integer> callCounts = new LinkedHashMap<>();
        private final Map<Path, Set<String>> requestedNames = new LinkedHashMap<>();
        private Runnable onObserve = () -> {
        };
        private int totalCalls;

        void onObserve(Runnable action) {
            this.onObserve = action;
        }

        @Override
        public Map<ModStateKey, DiskState> observe(
                Path modsDirectory,
                Set<String> baseFileNames
        ) {
            totalCalls++;
            callCounts.merge(modsDirectory, 1, Integer::sum);
            requestedNames.put(modsDirectory, Set.copyOf(baseFileNames));
            onObserve.run();
            return delegate.observe(modsDirectory, baseFileNames);
        }

        int callCount(Path directory) {
            return callCounts.getOrDefault(directory, 0);
        }

        Set<String> requestedNames(Path directory) {
            return requestedNames.getOrDefault(directory, Set.of());
        }

        int totalCalls() {
            return totalCalls;
        }
    }

    private static final class BarrierObserver
            implements ModStateMigrationCollector.ModDirectoryObserver {
        private final CountDownLatch arrived = new CountDownLatch(2);

        @Override
        public Map<ModStateKey, DiskState> observe(
                Path modsDirectory,
                Set<String> baseFileNames
        ) {
            arrived.countDown();
            try {
                if (!arrived.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("等待并发迁移观察屏障超时");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            return new ModStateDiskObserver().observe(modsDirectory, baseFileNames);
        }
    }
}
