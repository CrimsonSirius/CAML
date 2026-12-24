package org.chs.camlauncher.backend.settings;

import com.google.gson.Gson;
import org.chs.camlauncher.backend.instance.layout.GameDataLayout;
import org.chs.camlauncher.backend.settings.ModStateMigrationCollector.KnownInstance;
import org.chs.camlauncher.backend.settings.ModStateMigrationCoordinator.Result;
import org.chs.camlauncher.backend.settings.ModStateMigrationCoordinator.Status;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.DiskState;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.MigrationPlan;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.Outcome;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.PlanStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModStateMigrationHistoryIntegrationTest {
    private static final Gson GSON = new Gson();
    private static final SettingsStore.TemporaryFileWriter REAL_WRITER =
            (file, content) -> Files.write(file, content);

    @TempDir
    Path temp;

    @Test
    void t41FirstMigrationCommitsSnapshotAndCredentialTogether()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t41/game", "A");
        String instanceKey = key(game, "A");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey, List.of("old.jar")))));
        ModStateKey target = ModStateKey.of(sharedMods(game), "old.jar");

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.WRITTEN, result.status());
        assertEquals(Set.of(target), result.writtenKeys());
        assertEquals(Set.of(entry(instanceKey, "old.jar")),
                result.recordedEntries());
        assertEquals(Optional.of(ModEnabledState.DISABLED),
                currentSnapshot(data).find(target));
        assertTrue(storedHistory(data).history().orElseThrow()
                .contains(entry(instanceKey, "old.jar")));
        assertEquals(1, backupFiles(data).size());
        assertTrue(temporaryFiles(data).isEmpty());
    }

    @Test
    void t42RepeatedMigrationDoesNotWriteBackupOrObserveProcessedFile()
            throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t42");
        ModStateMigrationCoordinator coordinator = coordinator(data);

        Result first = coordinator.migrate(List.of(setup.instance()));
        assertEquals(Status.WRITTEN, first.status());
        byte[] afterFirst = readSettings(data);
        RecordingObserver observer = new RecordingObserver();

        Result second = new ModStateMigrationCoordinator(
                repository(data), new ModStateMigrationCollector(observer))
                .migrate(List.of(setup.instance()));

        assertEquals(Status.UNCHANGED, second.status());
        assertTrue(second.writtenKeys().isEmpty());
        assertTrue(second.recordedEntries().isEmpty());
        assertTrue(second.plan().decisions().isEmpty());
        assertTrue(second.deferred().isEmpty());
        assertEquals(0, observer.totalCalls());
        assertEquals(1, backupFiles(data).size());
        assertArrayEquals(afterFirst, readSettings(data));
    }

    @Test
    void t43ProcessedIdentityIsNotMigratedAgain() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t43/game", "A");
        String instanceKey = key(game, "A");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey, List.of("old.jar"))),
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                ModStateMigrationHistoryCodec.encode(history(
                        entry(instanceKey, "old.jar")))));
        RecordingObserver observer = new RecordingObserver();

        Result result = coordinator(data, observer).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.UNCHANGED, result.status());
        assertTrue(result.writtenKeys().isEmpty());
        assertTrue(result.recordedEntries().isEmpty());
        assertTrue(result.plan().decisions().isEmpty());
        assertEquals(0, observer.totalCalls());
        assertNull(loadStrict(data).getProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t44RenamedOldNameDoesNotReplayAfterReappearing() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t44/game", "A");
        String instanceKey = key(game, "A");
        Path oldFile = sharedMods(game).resolve("old.jar.disabled");
        writeFile(oldFile, "old");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey, List.of("old.jar")))));
        ModStateSettingsRepository repository = repository(data);
        ModStateMigrationCoordinator coordinator = new ModStateMigrationCoordinator(
                repository);

        Result first = coordinator.migrate(
                List.of(new KnownInstance(game, "A")));
        assertEquals(Status.WRITTEN, first.status());
        ModStateSettingsRepository.StateInputs inputs =
                repository.readStateInputs();
        ModStateSnapshot oldSnapshot = inputs.current().snapshot().orElseThrow();
        ModStateKey oldKey = ModStateKey.of(sharedMods(game), "old.jar");
        ModStateKey newKey = ModStateKey.of(sharedMods(game), "new.jar");
        ModStateSnapshot renamed = oldSnapshot.replace(
                oldKey, newKey, ModEnabledState.DISABLED);
        assertEquals(
                ModStateSettingsRepository.CommitResult.WRITTEN,
                repository.commitMigrationIfUnchanged(
                        inputs, renamed, ModStateMigrationHistory.empty()));
        Files.delete(oldFile);
        writeFile(sharedMods(game).resolve("new.jar.disabled"), "new");
        writeFile(oldFile, "old-again");
        RecordingObserver observer = new RecordingObserver();

        Result second = new ModStateMigrationCoordinator(
                repository, new ModStateMigrationCollector(observer))
                .migrate(List.of(new KnownInstance(game, "A")));

        assertEquals(Status.UNCHANGED, second.status());
        assertTrue(second.recordedEntries().isEmpty());
        assertEquals(0, observer.totalCalls());
        assertEquals(2, backupFiles(data).size());
        ModStateSnapshot after = currentSnapshot(data);
        assertEquals(1, after.size());
        assertFalse(after.find(oldKey).isPresent());
        assertEquals(Optional.of(ModEnabledState.DISABLED), after.find(newKey));
    }

    @Test
    void t45ReappearingEnabledOldNameDoesNotProducePlanOrDeferred()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t45/game", "A");
        String instanceKey = key(game, "A");
        Path oldDisabled = sharedMods(game).resolve("old.jar.disabled");
        writeFile(oldDisabled, "old");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey, List.of("old.jar")))));
        ModStateSettingsRepository repository = repository(data);
        ModStateMigrationCoordinator coordinator = new ModStateMigrationCoordinator(
                repository);
        assertEquals(Status.WRITTEN, coordinator.migrate(
                List.of(new KnownInstance(game, "A"))).status());
        ModStateSettingsRepository.StateInputs inputs =
                repository.readStateInputs();
        ModStateKey oldKey = ModStateKey.of(sharedMods(game), "old.jar");
        ModStateKey newKey = ModStateKey.of(sharedMods(game), "new.jar");
        assertEquals(
                ModStateSettingsRepository.CommitResult.WRITTEN,
                repository.commitMigrationIfUnchanged(
                        inputs,
                        inputs.current().snapshot().orElseThrow().replace(
                                oldKey, newKey, ModEnabledState.DISABLED),
                        ModStateMigrationHistory.empty()));
        Files.delete(oldDisabled);
        writeFile(sharedMods(game).resolve("new.jar.disabled"), "new");
        writeFile(sharedMods(game).resolve("old.jar"), "enabled-again");

        Result second = coordinator.migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.UNCHANGED, second.status());
        assertTrue(second.plan().decisions().isEmpty());
        assertTrue(second.deferred().isEmpty());
        assertTrue(second.recordedEntries().isEmpty());
        ModStateSnapshot after = currentSnapshot(data);
        assertEquals(1, after.size());
        assertEquals(Optional.of(ModEnabledState.DISABLED), after.find(newKey));
    }

    @Test
    void t46SharedToIsolatedDirectoryDoesNotReplaySameIdentity()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t46/game", "A");
        String instanceKey = key(game, "A");
        Path sharedFile = sharedMods(game).resolve("old.jar.disabled");
        writeFile(sharedFile, "shared");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey, List.of("old.jar")))));
        ModStateMigrationCoordinator coordinator = coordinator(data);
        assertEquals(Status.WRITTEN, coordinator.migrate(
                List.of(new KnownInstance(game, "A"))).status());
        Files.delete(sharedFile);
        writeFile(isolatedMods(game, "A").resolve("old.jar.disabled"), "isolated");

        Result second = coordinator.migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.UNCHANGED, second.status());
        ModStateSnapshot snapshot = currentSnapshot(data);
        assertEquals(Set.of(ModStateKey.of(sharedMods(game), "old.jar")),
                snapshot.states().keySet());
    }

    @Test
    void t47IsolatedToSharedDirectoryDoesNotReplaySameIdentity()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t47/game", "A");
        String instanceKey = key(game, "A");
        markModpack(game, "A");
        Path isolatedFile = isolatedMods(game, "A").resolve("old.jar.disabled");
        writeFile(isolatedFile, "isolated");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey, List.of("old.jar")))));
        ModStateMigrationCoordinator coordinator = coordinator(data);
        assertEquals(Status.WRITTEN, coordinator.migrate(
                List.of(new KnownInstance(game, "A"))).status());
        Files.delete(isolatedFile);
        Files.delete(game.resolve("versions").resolve("A")
                .resolve(GameDataLayout.MODPACK_MARKER_FILE));
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "shared");

        Result second = coordinator.migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.UNCHANGED, second.status());
        assertEquals(Set.of(ModStateKey.of(isolatedMods(game, "A"), "old.jar")),
                currentSnapshot(data).states().keySet());
    }

    @Test
    void t48LegacyJsonOrderChangeStillMatchesHistoryIdentity()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t48/game", "A");
        String instanceKey = key(game, "A");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        Map<String, List<String>> firstOrder = new LinkedHashMap<>();
        firstOrder.put(instanceKey, List.of("old.jar", "missing.jar"));
        String firstRaw = legacyJson(firstOrder);
        writeProperties(data, Map.of(SettingsSchema.DISABLED_MODS_KEY, firstRaw));
        ModStateSettingsRepository repository = repository(data);
        ModStateMigrationCoordinator coordinator = new ModStateMigrationCoordinator(
                repository);
        assertEquals(Status.WRITTEN, coordinator.migrate(
                List.of(new KnownInstance(game, "A"))).status());

        Map<String, List<String>> secondOrder = new LinkedHashMap<>();
        secondOrder.put(instanceKey, List.of("missing.jar", "old.jar"));
        String secondRaw = legacyJson(secondOrder);
        assertNotEquals(firstRaw, secondRaw);
        assertTrue(repository(data).readStateInputs().legacy().status()
                == LegacyModStateCodec.Status.VALID);
        RecordingObserver observer = new RecordingObserver();
        new SettingsStore(data).update(properties -> properties.setProperty(
                SettingsSchema.DISABLED_MODS_KEY, secondRaw));

        Result second = new ModStateMigrationCoordinator(
                repository, new ModStateMigrationCollector(observer))
                .migrate(List.of(new KnownInstance(game, "A")));

        assertEquals(Status.UNCHANGED, second.status());
        assertTrue(second.recordedEntries().isEmpty());
        assertEquals(1, second.plan().decisions().size());
        assertEquals("missing.jar", second.plan().decisions().get(0).legacyFileName());
        for (Set<String> names : observer.requestedNames.values()) {
            assertFalse(names.contains("old.jar"));
            assertTrue(names.contains("missing.jar"));
        }
        assertEquals(1, currentSnapshot(data).size());
    }

    @Test
    void t49RemovingAndReaddingSameLegacyRecordKeepsProcessedSemantics()
            throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t49");
        ModStateMigrationCoordinator coordinator = coordinator(data);
        assertEquals(Status.WRITTEN, coordinator.migrate(
                List.of(setup.instance())).status());
        SettingsStore store = store(data);
        store.update(properties -> properties.remove(
                SettingsSchema.DISABLED_MODS_KEY));
        store.update(properties -> properties.setProperty(
                SettingsSchema.DISABLED_MODS_KEY, setup.legacyRaw()));
        RecordingObserver observer = new RecordingObserver();

        Result result = new ModStateMigrationCoordinator(
                repository(data), new ModStateMigrationCollector(observer))
                .migrate(List.of(setup.instance()));

        assertEquals(Status.UNCHANGED, result.status());
        assertTrue(result.recordedEntries().isEmpty());
        assertEquals(0, observer.totalCalls());
        assertEquals(1, backupFiles(data).size());
    }

    @Test
    void t50TwoInstancesSharingActualFileWriteOneStateAndTwoCredentials()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t50/game", "A");
        addInstance(game, "B");
        writeFile(sharedMods(game).resolve("shared.jar.disabled"), "disabled");
        Map<String, List<String>> legacy = new LinkedHashMap<>();
        legacy.put(key(game, "A"), List.of("shared.jar"));
        legacy.put(key(game, "B"), List.of("shared.jar"));
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyJson(legacy)));

        Result result = coordinator(data).migrate(List.of(
                new KnownInstance(game, "A"),
                new KnownInstance(game, "B")));

        assertEquals(Status.WRITTEN, result.status());
        assertEquals(1, result.writtenKeys().size());
        assertEquals(Set.of(ModStateKey.of(sharedMods(game), "shared.jar")),
                result.writtenKeys());
        assertEquals(Set.of(
                entry(key(game, "A"), "shared.jar"),
                entry(key(game, "B"), "shared.jar")),
                result.recordedEntries());
    }

    @Test
    void t51TwoFullInstancesWriteTwoStatesAndTwoCredentials()
            throws IOException {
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

        Result result = coordinator(data).migrate(List.of(
                new KnownInstance(game, "A"),
                new KnownInstance(game, "B")));

        assertEquals(Status.WRITTEN, result.status());
        assertEquals(Set.of(
                ModStateKey.of(isolatedMods(game, "A"), "old.jar"),
                ModStateKey.of(isolatedMods(game, "B"), "old.jar")),
                result.writtenKeys());
        assertEquals(Set.of(
                entry(key(game, "A"), "old.jar"),
                entry(key(game, "B"), "old.jar")),
                result.recordedEntries());
    }

    @Test
    void t52PartlyProcessedSharedTargetStillRecordsUnprocessedIdentity()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t52/game", "A");
        addInstance(game, "B");
        writeFile(sharedMods(game).resolve("shared.jar.disabled"), "disabled");
        ModStateKey target = ModStateKey.of(sharedMods(game), "shared.jar");
        ModStateSnapshot current = snapshot(target, ModEnabledState.DISABLED);
        String snapshotRaw = nonCanonicalSnapshot(current);
        Map<String, List<String>> legacy = new LinkedHashMap<>();
        legacy.put(key(game, "A"), List.of("shared.jar"));
        legacy.put(key(game, "B"), List.of("shared.jar"));
        String historyRaw = ModStateMigrationHistoryCodec.encode(
                history(entry(key(game, "A"), "shared.jar")));
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyJson(legacy),
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, snapshotRaw,
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, historyRaw));
        assertEquals(snapshotRaw, loadStrict(data).getProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY));

        Result result = coordinator(data).migrate(List.of(
                new KnownInstance(game, "A"),
                new KnownInstance(game, "B")));

        assertEquals(Status.WRITTEN, result.status());
        assertTrue(result.writtenKeys().isEmpty());
        assertEquals(Set.of(entry(key(game, "B"), "shared.jar")),
                result.recordedEntries());
        assertEquals(snapshotRaw, loadStrict(data).getProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        String finalHistoryRaw = loadStrict(data).getProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY);
        assertNotEquals(historyRaw, finalHistoryRaw);
        ModStateMigrationHistory finalHistory = storedHistory(data)
                .history().orElseThrow();
        assertTrue(finalHistory.contains(entry(key(game, "A"), "shared.jar")));
        assertTrue(finalHistory.contains(entry(key(game, "B"), "shared.jar")));
    }

    @Test
    void t53ModpackFullInstanceRecordsOriginalLegacyIdentity() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t53/game", "A");
        markModpack(game, "A");
        String instanceKey = key(game, "A");
        writeFile(isolatedMods(game, "A").resolve("old.jar.disabled"), "disabled");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey, List.of("old.jar")))));

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.WRITTEN, result.status());
        assertEquals(Set.of(ModStateKey.of(isolatedMods(game, "A"), "old.jar")),
                result.writtenKeys());
        assertEquals(Set.of(entry(instanceKey, "old.jar")),
                result.recordedEntries());
    }

    @Test
    void t54ExplicitEnabledOnlyAppendsHistoryWithoutRewritingSnapshot()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t54/game", "A");
        String instanceKey = key(game, "A");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        ModStateKey target = ModStateKey.of(sharedMods(game), "old.jar");
        ModStateSnapshot current = snapshot(target, ModEnabledState.ENABLED);
        String snapshotRaw = nonCanonicalSnapshot(current);
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey, List.of("old.jar"))),
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, snapshotRaw));
        ModStateMigrationCoordinator coordinator = coordinator(data);
        List<KnownInstance> instances = List.of(new KnownInstance(game, "A"));

        Result result = coordinator.migrate(instances);

        assertEquals(Status.WRITTEN, result.status());
        assertTrue(result.writtenKeys().isEmpty());
        assertEquals(Set.of(entry(instanceKey, "old.jar")),
                result.recordedEntries());
        assertEquals(snapshotRaw, loadStrict(data).getProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertTrue(storedHistory(data).history().orElseThrow().contains(
                entry(instanceKey, "old.jar")));
        assertEquals(1, backupFiles(data).size());

        Result second = coordinator.migrate(instances);
        assertEquals(Status.UNCHANGED, second.status());
        assertTrue(second.recordedEntries().isEmpty());
        assertEquals(1, backupFiles(data).size());
    }

    @Test
    void t55ExplicitDisabledOnlyAppendsHistoryWithoutRewritingSnapshot()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t55/game", "A");
        String instanceKey = key(game, "A");
        writeFile(sharedMods(game).resolve("old.jar"), "enabled");
        ModStateKey target = ModStateKey.of(sharedMods(game), "old.jar");
        ModStateSnapshot current = snapshot(target, ModEnabledState.DISABLED);
        String snapshotRaw = nonCanonicalSnapshot(current);
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey, List.of("old.jar"))),
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, snapshotRaw));
        ModStateMigrationCoordinator coordinator = coordinator(data);
        List<KnownInstance> instances = List.of(new KnownInstance(game, "A"));

        Result result = coordinator.migrate(instances);

        assertEquals(Status.WRITTEN, result.status());
        assertTrue(result.writtenKeys().isEmpty());
        assertEquals(Set.of(entry(instanceKey, "old.jar")),
                result.recordedEntries());
        assertEquals(snapshotRaw, loadStrict(data).getProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertEquals(Set.of(entry(instanceKey, "old.jar")),
                storedHistory(data).history().orElseThrow().processed());
        assertEquals(1, backupFiles(data).size());
        byte[] afterFirst = readSettings(data);

        Result second = coordinator.migrate(instances);

        assertEquals(Status.UNCHANGED, second.status());
        assertTrue(second.writtenKeys().isEmpty());
        assertTrue(second.recordedEntries().isEmpty());
        assertTrue(second.plan().decisions().isEmpty());
        assertTrue(second.deferred().isEmpty());
        assertEquals(1, backupFiles(data).size());
        assertEquals(snapshotRaw, loadStrict(data).getProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertArrayEquals(afterFirst, readSettings(data));
    }

    @Test
    void t56EnabledDiskFileDoesNotGenerateCredential() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t56/game", "A");
        String instanceKey = key(game, "A");
        writeFile(sharedMods(game).resolve("old.jar"), "enabled");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey, List.of("old.jar")))));

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.UNCHANGED, result.status());
        assertTrue(result.recordedEntries().isEmpty());
        assertEquals(Outcome.CANDIDATE_ENABLED_FILE,
                result.plan().decisions().get(0).outcome());
        assertTrue(result.hasDeferred());
        assertNull(loadStrict(data).getProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t57EnabledCandidateBecomesMigratableWhenOnlyDisabledFileRemains()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t57/game", "A");
        String instanceKey = key(game, "A");
        Path enabledFile = sharedMods(game).resolve("old.jar");
        writeFile(enabledFile, "enabled");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey, List.of("old.jar")))));
        ModStateMigrationCoordinator coordinator = coordinator(data);
        List<KnownInstance> instances = List.of(new KnownInstance(game, "A"));
        assertEquals(Status.UNCHANGED,
                coordinator.migrate(instances).status());
        Files.delete(enabledFile);
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");

        Result second = coordinator.migrate(instances);

        assertEquals(Status.WRITTEN, second.status());
        assertEquals(Set.of(entry(instanceKey, "old.jar")),
                second.recordedEntries());
        assertEquals(Optional.of(ModEnabledState.DISABLED),
                currentSnapshot(data).find(
                        ModStateKey.of(sharedMods(game), "old.jar")));
    }

    @Test
    void t58UnknownInstanceCanMigrateAfterInstanceInformationAppears()
            throws IOException {
        Path data = dataDir();
        Path game = temp.resolve("t58/game");
        String instanceKey = key(game, "A");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey, List.of("old.jar")))));
        ModStateMigrationCoordinator coordinator = coordinator(data);
        Result first = coordinator.migrate(List.of());
        assertEquals(Status.UNCHANGED, first.status());
        assertEquals(Outcome.UNRESOLVED_UNKNOWN_INSTANCE,
                first.plan().decisions().get(0).outcome());
        addInstance(game, "A");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");

        Result second = coordinator.migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.WRITTEN, second.status());
        assertEquals(Set.of(entry(instanceKey, "old.jar")),
                second.recordedEntries());
    }

    @Test
    void t59MissingFileCanMigrateAfterDisabledFileAppears() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t59/game", "A");
        String instanceKey = key(game, "A");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey, List.of("old.jar")))));
        ModStateMigrationCoordinator coordinator = coordinator(data);
        List<KnownInstance> instances = List.of(new KnownInstance(game, "A"));
        assertEquals(Outcome.UNRESOLVED_MISSING,
                coordinator.migrate(instances).plan().decisions().get(0).outcome());
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");

        Result second = coordinator.migrate(instances);

        assertEquals(Status.WRITTEN, second.status());
        assertEquals(Set.of(entry(instanceKey, "old.jar")),
                second.recordedEntries());
    }

    @Test
    void t60AmbiguousFileCanMigrateAfterAmbiguityDisappears() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t60/game", "A");
        String instanceKey = key(game, "A");
        Path isolated = isolatedMods(game, "A").resolve("old.jar.disabled");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "shared");
        writeFile(isolated, "isolated");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey, List.of("old.jar")))));
        ModStateMigrationCoordinator coordinator = coordinator(data);
        List<KnownInstance> instances = List.of(new KnownInstance(game, "A"));
        assertEquals(Outcome.UNRESOLVED_AMBIGUOUS,
                coordinator.migrate(instances).plan().decisions().get(0).outcome());
        Files.delete(isolated);

        Result second = coordinator.migrate(instances);

        assertEquals(Status.WRITTEN, second.status());
        assertEquals(Set.of(ModStateKey.of(sharedMods(game), "old.jar")),
                second.writtenKeys());
        assertEquals(Set.of(entry(instanceKey, "old.jar")),
                second.recordedEntries());
    }

    @Test
    void t61ConflictCanMigrateAfterConflictDisappears() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t61/game", "A");
        String instanceKey = key(game, "A");
        Path enabled = sharedMods(game).resolve("old.jar");
        writeFile(enabled, "enabled");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey, List.of("old.jar")))));
        ModStateMigrationCoordinator coordinator = coordinator(data);
        List<KnownInstance> instances = List.of(new KnownInstance(game, "A"));
        assertEquals(Outcome.UNRESOLVED_CONFLICT,
                coordinator.migrate(instances).plan().decisions().get(0).outcome());
        Files.delete(enabled);

        Result second = coordinator.migrate(instances);

        assertEquals(Status.WRITTEN, second.status());
        assertEquals(Set.of(entry(instanceKey, "old.jar")),
                second.recordedEntries());
    }

    @Test
    void t62UnavailableObservationCanMigrateAfterRecovery() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t62/game", "A");
        String instanceKey = key(game, "A");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey, List.of("old.jar")))));
        AtomicBoolean available = new AtomicBoolean();
        ModStateMigrationCollector.ModDirectoryObserver observer =
                (directory, names) -> {
                    if (!available.get()) {
                        Map<ModStateKey, DiskState> result = new LinkedHashMap<>();
                        for (String name : names) {
                            result.put(ModStateKey.of(directory, name),
                                    DiskState.UNAVAILABLE);
                        }
                        return result;
                    }
                    return new ModStateDiskObserver().observe(directory, names);
                };
        ModStateMigrationCoordinator coordinator = new ModStateMigrationCoordinator(
                repository(data), new ModStateMigrationCollector(observer));
        List<KnownInstance> instances = List.of(new KnownInstance(game, "A"));
        assertEquals(Outcome.UNRESOLVED_UNAVAILABLE,
                coordinator.migrate(instances).plan().decisions().get(0).outcome());
        available.set(true);

        Result second = coordinator.migrate(instances);

        assertEquals(Status.WRITTEN, second.status());
        assertEquals(Set.of(entry(instanceKey, "old.jar")),
                second.recordedEntries());
    }

    @Test
    void t63MixedLegalAndIllegalRecordsOnlyMigrateLegalOnes()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t63/game", "A");
        String instanceKey = key(game, "A");
        String invalidName = "\u3000old.jar";
        Path illegalFile = sharedMods(game).resolve(invalidName + ".disabled");
        Path legalFile = sharedMods(game).resolve("ok.jar.disabled");
        writeFile(illegalFile, "illegal");
        writeFile(legalFile, "legal");
        String legacyRaw = legacyJson(Map.of(instanceKey,
                List.of("C:old.jar", invalidName, "ok.jar")));
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyRaw));

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.WRITTEN, result.status());
        assertEquals(Set.of(ModStateKey.of(sharedMods(game), "ok.jar")),
                result.writtenKeys());
        assertEquals(Set.of(entry(instanceKey, "ok.jar")),
                result.recordedEntries());
        ModStateSnapshot stored = currentSnapshot(data);
        assertEquals(1, stored.size());
        assertFalse(stored.find(ModStateKey.of(
                sharedMods(game), invalidName)).isPresent());
        assertEquals(Optional.of(ModEnabledState.DISABLED),
                stored.find(ModStateKey.of(sharedMods(game), "ok.jar")));
        assertEquals(3, result.plan().decisions().size());
        assertEquals(2, result.deferred().size());
        assertTrue(result.deferred().stream().anyMatch(decision ->
                decision.outcome() == Outcome.UNRESOLVED_INVALID_NAME
                        && decision.legacyFileName().equals("C:old.jar")
                        && decision.target().isEmpty()));
        assertTrue(result.deferred().stream().anyMatch(decision ->
                decision.outcome() == Outcome.UNRESOLVED_INVALID_NAME
                        && decision.legacyFileName().equals(invalidName)
                        && decision.target().isEmpty()));
        assertEquals(Set.of(entry(instanceKey, "ok.jar")),
                storedHistory(data).history().orElseThrow().processed());
        assertEquals("illegal", Files.readString(illegalFile));
        assertEquals("legal", Files.readString(legalFile));
        assertEquals(legacyRaw, loadStrict(data).getProperty(
                SettingsSchema.DISABLED_MODS_KEY));
    }

    @Test
    void t64ExistingHistoryDoesNotAffectDeferredRecord() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t64/game", "A");
        String instanceKey = key(game, "A");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey,
                        List.of("old.jar", "missing.jar"))),
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                ModStateMigrationHistoryCodec.encode(history(
                        entry(instanceKey, "old.jar")))));
        ModStateMigrationCoordinator coordinator = coordinator(data);
        List<KnownInstance> instances = List.of(new KnownInstance(game, "A"));

        Result first = coordinator.migrate(instances);

        assertEquals(Status.UNCHANGED, first.status());
        assertTrue(first.recordedEntries().isEmpty());
        assertEquals(1, first.plan().decisions().size());
        assertEquals("missing.jar",
                first.plan().decisions().get(0).legacyFileName());
        assertEquals(Outcome.UNRESOLVED_MISSING,
                first.plan().decisions().get(0).outcome());
        assertTrue(storedHistory(data).history().orElseThrow().contains(
                entry(instanceKey, "old.jar")));
        writeFile(sharedMods(game).resolve("missing.jar.disabled"), "disabled");

        Result second = coordinator.migrate(instances);

        assertEquals(Status.WRITTEN, second.status());
        assertEquals(Set.of(entry(instanceKey, "missing.jar")),
                second.recordedEntries());
        assertTrue(storedHistory(data).history().orElseThrow().contains(
                entry(instanceKey, "old.jar")));
        assertTrue(storedHistory(data).history().orElseThrow().contains(
                entry(instanceKey, "missing.jar")));
    }

    @Test
    void t65InvalidHistoryBlocksMigration() throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t65");
        new SettingsStore(data).update(properties -> properties.setProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, "{bad"));
        byte[] before = readSettings(data);
        RecordingObserver observer = new RecordingObserver();

        Result result = new ModStateMigrationCoordinator(
                repository(data), new ModStateMigrationCollector(observer))
                .migrate(List.of(setup.instance()));

        assertEquals(Status.BLOCKED, result.status());
        assertEquals(PlanStatus.BLOCKED_HISTORY_INVALID,
                result.plan().status());
        assertTrue(result.writtenKeys().isEmpty());
        assertTrue(result.recordedEntries().isEmpty());
        assertTrue(result.deferred().isEmpty());
        assertEquals(0, observer.totalCalls());
        assertArrayEquals(before, readSettings(data));
        assertTrue(backupFiles(data).isEmpty());
        assertTrue(temporaryFiles(data).isEmpty());
    }

    @Test
    void t66UnsupportedHistoryBlocksMigration() throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t66");
        new SettingsStore(data).update(properties -> properties.setProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                "{\"version\":2}"));
        byte[] before = readSettings(data);

        Result result = coordinator(data).migrate(List.of(setup.instance()));

        assertEquals(Status.BLOCKED, result.status());
        assertEquals(PlanStatus.BLOCKED_HISTORY_UNSUPPORTED,
                result.plan().status());
        assertArrayEquals(before, readSettings(data));
    }

    @Test
    void t67CurrentSnapshotErrorTakesPriorityOverHistoryError()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t67/game", "A");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(key(game, "A"), List.of("old.jar"))),
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, "{bad",
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, "{bad"));
        RecordingObserver observer = new RecordingObserver();

        Result result = coordinator(data, observer).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.BLOCKED, result.status());
        assertEquals(PlanStatus.BLOCKED_CURRENT_INVALID,
                result.plan().status());
        assertEquals(0, observer.totalCalls());
    }

    @Test
    void t68PartialLegacyErrorTakesPriorityOverHistoryError()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t68/game", "A");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                "{\"" + key(game, "A") + "\":[\"old.jar\",null]}",
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, "{bad"));
        RecordingObserver observer = new RecordingObserver();

        Result result = coordinator(data, observer).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.BLOCKED, result.status());
        assertEquals(PlanStatus.BLOCKED_LEGACY_PARTIAL,
                result.plan().status());
        assertEquals(0, observer.totalCalls());
    }

    @Test
    void t69CorruptHistoryNeverInvokesObserver() throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t69");
        new SettingsStore(data).update(properties -> properties.setProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, "not-json"));
        RecordingObserver observer = new RecordingObserver();

        Result result = new ModStateMigrationCoordinator(
                repository(data), new ModStateMigrationCollector(observer))
                .migrate(List.of(setup.instance()));

        assertEquals(Status.BLOCKED, result.status());
        assertEquals(0, observer.totalCalls());
    }

    @Test
    void t70CorruptHistoryCreatesNoBackupTemporaryOrCorruptFiles()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t70/game", "A");
        Path modFile = sharedMods(game).resolve("old.jar.disabled");
        writeFile(modFile, "disabled");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(key(game, "A"), List.of("old.jar"))),
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, "{bad"));
        byte[] before = readSettings(data);
        List<String> entriesBefore = directoryNames(data);
        List<String> treeBefore = treeEntries(game);
        Map<String, byte[]> filesBefore = fileContents(game);

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.BLOCKED, result.status());
        assertArrayEquals(before, readSettings(data));
        assertEquals(entriesBefore, directoryNames(data));
        assertEquals(treeBefore, treeEntries(game));
        Map<String, byte[]> filesAfter = fileContents(game);
        assertEquals(filesBefore.keySet(), filesAfter.keySet());
        for (Map.Entry<String, byte[]> entry : filesBefore.entrySet()) {
            assertArrayEquals(entry.getValue(), filesAfter.get(entry.getKey()),
                    entry.getKey());
        }
    }

    @Test
    void t71HistoryChangeDuringObservationReturnsStale() throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t71");
        SettingsStore store = store(data);
        String externalHistoryRaw = ModStateMigrationHistoryCodec.encode(
                history(entry(key(setup.game(), "B"), "other.jar")));
        RecordingObserver observer = new RecordingObserver();
        AtomicBoolean changed = new AtomicBoolean();
        observer.onObserve(() -> {
            if (changed.compareAndSet(false, true)) {
                runIoUnchecked(() -> store.update(properties ->
                        properties.setProperty(
                                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                                externalHistoryRaw)));
            }
        });

        Result result = new ModStateMigrationCoordinator(
                repository(data), new ModStateMigrationCollector(observer))
                .migrate(List.of(setup.instance()));

        assertEquals(Status.STALE, result.status());
        assertTrue(result.writtenKeys().isEmpty());
        assertTrue(result.recordedEntries().isEmpty());
        assertNull(store.loadStrict().getProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertEquals(externalHistoryRaw, store.loadStrict().getProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t72HistoryBecomingFutureVersionDuringObservationReturnsStale()
            throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t72");
        SettingsStore store = store(data);
        String futureRaw = "{\"version\":2}";
        RecordingObserver observer = new RecordingObserver();
        AtomicBoolean changed = new AtomicBoolean();
        observer.onObserve(() -> {
            if (changed.compareAndSet(false, true)) {
                runIoUnchecked(() -> store.update(properties ->
                        properties.setProperty(
                                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                                futureRaw)));
            }
        });

        Result result = new ModStateMigrationCoordinator(
                repository(data), new ModStateMigrationCollector(observer))
                .migrate(List.of(setup.instance()));

        assertEquals(Status.STALE, result.status());
        assertTrue(result.recordedEntries().isEmpty());
        assertEquals(futureRaw, store.loadStrict().getProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertNull(store.loadStrict().getProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t73HistoryChangeDuringExplicitStateCommitReturnsStale()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t73/game", "A");
        String instanceKey = key(game, "A");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        ModStateKey target = ModStateKey.of(sharedMods(game), "old.jar");
        String snapshotRaw = ModStateSnapshotCodec.encode(
                snapshot(target, ModEnabledState.DISABLED));
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey, List.of("old.jar"))),
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, snapshotRaw));
        SettingsStore store = store(data);
        String externalHistoryRaw = ModStateMigrationHistoryCodec.encode(
                history(entry("instance-b", "other.jar")));
        RecordingObserver observer = new RecordingObserver();
        AtomicBoolean changed = new AtomicBoolean();
        observer.onObserve(() -> {
            if (changed.compareAndSet(false, true)) {
                runIoUnchecked(() -> store.update(properties ->
                        properties.setProperty(
                                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                                externalHistoryRaw)));
            }
        });

        Result result = new ModStateMigrationCoordinator(
                repository(data), new ModStateMigrationCollector(observer))
                .migrate(List.of(new KnownInstance(game, "A")));

        assertEquals(Status.STALE, result.status());
        assertTrue(result.writtenKeys().isEmpty());
        assertTrue(result.recordedEntries().isEmpty());
        assertEquals(externalHistoryRaw, store.loadStrict().getProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertEquals(snapshotRaw, store.loadStrict().getProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t74DeferredOnlyResultStillDetectsRawPropertyChange() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t74/game", "A");
        writeFile(sharedMods(game).resolve("old.jar"), "enabled");
        String legacyRaw = legacyJson(Map.of(
                key(game, "A"), List.of("old.jar")));
        String changedLegacy = legacyJson(Map.of(
                key(game, "A"), List.of("old.jar", "other.jar")));
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyRaw));
        SettingsStore store = store(data);
        RecordingObserver observer = new RecordingObserver();
        AtomicBoolean changed = new AtomicBoolean();
        observer.onObserve(() -> {
            if (changed.compareAndSet(false, true)) {
                runIoUnchecked(() -> store.update(properties ->
                        properties.setProperty(
                                SettingsSchema.DISABLED_MODS_KEY,
                                changedLegacy)));
            }
        });

        Result result = new ModStateMigrationCoordinator(
                repository(data), new ModStateMigrationCollector(observer))
                .migrate(List.of(new KnownInstance(game, "A")));

        assertEquals(Status.STALE, result.status());
        assertTrue(result.writtenKeys().isEmpty());
        assertTrue(result.recordedEntries().isEmpty());
        assertTrue(result.hasDeferred());
        assertEquals(changedLegacy, store.loadStrict().getProperty(
                SettingsSchema.DISABLED_MODS_KEY));
        assertNull(store.loadStrict().getProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertTrue(backupFiles(data).isEmpty());
    }

    @Test
    void t75UnrelatedSettingUpdateDuringObservationIsPreserved()
            throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t75");
        SettingsStore store = store(data);
        store.update(properties -> properties.setProperty(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        RecordingObserver observer = new RecordingObserver();
        AtomicBoolean changed = new AtomicBoolean();
        observer.onObserve(() -> {
            if (changed.compareAndSet(false, true)) {
                runIoUnchecked(() -> store.update(properties ->
                        properties.setProperty(
                                SettingsSchema.MAX_MEMORY_KEY, "8192")));
            }
        });

        Result result = new ModStateMigrationCoordinator(
                repository(data), new ModStateMigrationCollector(observer))
                .migrate(List.of(setup.instance()));

        assertEquals(Status.WRITTEN, result.status());
        assertEquals(Set.of(setup.target()), result.writtenKeys());
        assertTrue(result.recordedEntries().contains(
                entry(key(setup.game(), "A"), "old.jar")));
        assertEquals("8192", store.loadStrict().getProperty(
                SettingsSchema.MAX_MEMORY_KEY));
    }

    @Test
    void t76TwoCoordinatorsRaceWithOneWrittenAndOneStale()
            throws Exception {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t76");
        ModStateSettingsRepository repository = repository(data);
        BarrierObserver observer = new BarrierObserver();
        ModStateMigrationCoordinator first = new ModStateMigrationCoordinator(
                repository, new ModStateMigrationCollector(observer));
        ModStateMigrationCoordinator second = new ModStateMigrationCoordinator(
                repository, new ModStateMigrationCollector(observer));
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Result> firstFuture = executor.submit(
                    () -> first.migrate(List.of(setup.instance())));
            Future<Result> secondFuture = executor.submit(
                    () -> second.migrate(List.of(setup.instance())));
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
            LegacyModEntryKey expectedEntry = entry(
                    key(setup.game(), "A"), "old.jar");
            assertEquals(Set.of(setup.target()), written.writtenKeys());
            assertEquals(Set.of(expectedEntry), written.recordedEntries());
            assertTrue(stale.writtenKeys().isEmpty());
            assertTrue(stale.recordedEntries().isEmpty());
            assertEquals(1, backupFiles(data).size());
            assertEquals(1, currentSnapshot(data).size());
            assertTrue(storedHistory(data).history().orElseThrow()
                    .contains(expectedEntry));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void t77PublisherIoFailureCommitsNeitherSnapshotNorHistory()
            throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t77");
        byte[] before = readSettings(data);
        IOException injected = new IOException("synthetic-publish");
        SettingsStore store = new SettingsStore(
                data,
                REAL_WRITER,
                (source, target) -> {
                    throw injected;
                },
                uniqueBackupTarget(data));

        IOException failure = assertThrows(IOException.class,
                () -> new ModStateMigrationCoordinator(
                        new ModStateSettingsRepository(store))
                        .migrate(List.of(setup.instance())));

        assertSame(injected, failure);
        assertArrayEquals(before, readSettings(data));
        assertNull(loadStrict(data).getProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertNull(loadStrict(data).getProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertEquals(1, backupFiles(data).size());
        assertArrayEquals(before,
                Files.readAllBytes(backupFiles(data).get(0)));
        assertTrue(temporaryFiles(data).isEmpty());
    }

    @Test
    void t78PublisherAssertionErrorPropagatesAndLeavesConfigUnchanged()
            throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t78");
        byte[] before = readSettings(data);
        AssertionError injected = new AssertionError("synthetic-publish-error");
        SettingsStore store = new SettingsStore(
                data,
                REAL_WRITER,
                (source, target) -> {
                    throw injected;
                },
                uniqueBackupTarget(data));

        AssertionError failure = assertThrows(AssertionError.class,
                () -> new ModStateMigrationCoordinator(
                        new ModStateSettingsRepository(store))
                        .migrate(List.of(setup.instance())));

        assertSame(injected, failure);
        assertArrayEquals(before, readSettings(data));
        assertNull(loadStrict(data).getProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertNull(loadStrict(data).getProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertEquals(1, backupFiles(data).size());
        assertTrue(temporaryFiles(data).isEmpty());
    }

    @Test
    void t79MigrationCanSucceedAfterPublishFailure() throws IOException {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t79");
        byte[] before = readSettings(data);
        SettingsStore failing = new SettingsStore(
                data,
                REAL_WRITER,
                (source, target) -> {
                    throw new IOException("synthetic-publish");
                },
                uniqueBackupTarget(data));
        assertThrows(IOException.class,
                () -> new ModStateMigrationCoordinator(
                        new ModStateSettingsRepository(failing))
                        .migrate(List.of(setup.instance())));
        assertArrayEquals(before, readSettings(data));

        Result result = coordinator(data).migrate(List.of(setup.instance()));

        assertEquals(Status.WRITTEN, result.status());
        assertEquals(Set.of(setup.target()), result.writtenKeys());
        assertEquals(Set.of(entry(key(setup.game(), "A"), "old.jar")),
                result.recordedEntries());
        assertEquals(Optional.of(ModEnabledState.DISABLED),
                currentSnapshot(data).find(setup.target()));
        assertTrue(storedHistory(data).history().orElseThrow().contains(
                entry(key(setup.game(), "A"), "old.jar")));
        assertTrue(temporaryFiles(data).isEmpty());
    }

    @Test
    void t80RetryAfterStaleRereadsHistoryAndExcludesProcessedIdentity()
            throws Exception {
        Path data = dataDir();
        MigrationSetup setup = prepareDisabledCandidate(data, "t80");
        ModStateSettingsRepository repository = repository(data);
        BarrierObserver observer = new BarrierObserver();
        ModStateMigrationCoordinator first = new ModStateMigrationCoordinator(
                repository, new ModStateMigrationCollector(observer));
        ModStateMigrationCoordinator second = new ModStateMigrationCoordinator(
                repository, new ModStateMigrationCollector(observer));
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Result> firstFuture = executor.submit(
                    () -> first.migrate(List.of(setup.instance())));
            Future<Result> secondFuture = executor.submit(
                    () -> second.migrate(List.of(setup.instance())));
            Result firstResult = firstFuture.get(10, TimeUnit.SECONDS);
            Result secondResult = secondFuture.get(10, TimeUnit.SECONDS);
            assertEquals(1, List.of(firstResult, secondResult).stream()
                    .filter(result -> result.status() == Status.WRITTEN)
                    .count());
            assertEquals(1, List.of(firstResult, secondResult).stream()
                    .filter(result -> result.status() == Status.STALE)
                    .count());
        } finally {
            executor.shutdownNow();
        }
        RecordingObserver retryObserver = new RecordingObserver();

        Result retry = new ModStateMigrationCoordinator(
                repository, new ModStateMigrationCollector(retryObserver))
                .migrate(List.of(setup.instance()));

        assertEquals(Status.UNCHANGED, retry.status());
        assertTrue(retry.plan().decisions().isEmpty());
        assertTrue(retry.writtenKeys().isEmpty());
        assertTrue(retry.recordedEntries().isEmpty());
        assertEquals(0, retryObserver.totalCalls());
        assertEquals(1, backupFiles(data).size());
    }

    @Test
    void t81WrittenAllowsEmptyWrittenKeysWithRecordedEntries() {
        MigrationPlan ready = new MigrationPlan(PlanStatus.READY, List.of());
        LegacyModEntryKey recorded = entry("instance-a", "old.jar");

        Result result = new Result(Status.WRITTEN, ready, Set.of(),
                Set.of(recorded), List.of());

        assertEquals(Status.WRITTEN, result.status());
        assertTrue(result.writtenKeys().isEmpty());
        assertEquals(Set.of(recorded), result.recordedEntries());
    }

    @Test
    void t82WrittenRejectsEmptyWrittenKeysAndRecordedEntries() {
        MigrationPlan ready = new MigrationPlan(PlanStatus.READY, List.of());

        assertThrows(IllegalArgumentException.class,
                () -> new Result(Status.WRITTEN, ready, Set.of(), Set.of(),
                        List.of()));
    }

    @Test
    void t83BlockedStaleAndUnchangedRejectRecordedEntries() {
        MigrationPlan ready = new MigrationPlan(PlanStatus.READY, List.of());
        MigrationPlan blocked = new MigrationPlan(
                PlanStatus.BLOCKED_HISTORY_INVALID, List.of());
        Set<LegacyModEntryKey> recorded = Set.of(entry("instance-a", "old.jar"));

        assertThrows(IllegalArgumentException.class,
                () -> new Result(Status.BLOCKED, blocked, Set.of(),
                        recorded, List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new Result(Status.STALE, ready, Set.of(),
                        recorded, List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new Result(Status.UNCHANGED, ready, Set.of(),
                        recorded, List.of()));
    }

    @Test
    void t84RecordedEntriesAreCopiedUnmodifiableAndRejectNullElements() {
        MigrationPlan ready = new MigrationPlan(PlanStatus.READY, List.of());
        LegacyModEntryKey first = entry("instance-a", "a.jar");
        LegacyModEntryKey second = entry("instance-b", "b.jar");
        Set<LegacyModEntryKey> input = new LinkedHashSet<>();
        input.add(first);

        Result result = new Result(Status.WRITTEN, ready, Set.of(),
                input, List.of());
        input.add(second);

        assertEquals(Set.of(first), result.recordedEntries());
        assertThrows(UnsupportedOperationException.class,
                () -> result.recordedEntries().add(second));
        Set<LegacyModEntryKey> withNull = new LinkedHashSet<>();
        withNull.add(null);
        assertThrows(NullPointerException.class,
                () -> new Result(Status.WRITTEN, ready, Set.of(),
                        withNull, List.of()));
    }

    @Test
    void t85HistoryOnlyWriteReturnsOnlyNewlyRecordedIdentity() throws IOException {
        Path data = dataDir();
        Path game = createInstance("t85/game", "A");
        String instanceKey = key(game, "A");
        writeFile(sharedMods(game).resolve("new.jar.disabled"), "disabled");
        ModStateKey newKey = ModStateKey.of(sharedMods(game), "new.jar");
        ModStateSnapshot current = snapshot(newKey, ModEnabledState.DISABLED);
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(instanceKey,
                        List.of("old.jar", "new.jar"))),
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                ModStateSnapshotCodec.encode(current),
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                ModStateMigrationHistoryCodec.encode(history(
                        entry(instanceKey, "old.jar")))));

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.WRITTEN, result.status());
        assertTrue(result.writtenKeys().isEmpty());
        assertEquals(Set.of(entry(instanceKey, "new.jar")),
                result.recordedEntries());
        ModStateMigrationHistory stored = storedHistory(data).history().orElseThrow();
        assertTrue(stored.contains(entry(instanceKey, "old.jar")));
        assertTrue(stored.contains(entry(instanceKey, "new.jar")));
    }

    @Test
    void t86SuccessfulMigrationLeavesGameDirectoryTreeAndFilesUnchanged()
            throws IOException {
        Path data = dataDir();
        Path game = createInstance("t86/game", "A");
        markModpack(game, "A");
        writeFile(isolatedMods(game, "A").resolve("old.jar.disabled"), "disabled");
        writeFile(sharedMods(game).resolve("unrelated.jar"), "unrelated");
        writeFile(isolatedMods(game, "A").resolve("other.jar"), "other");
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(Map.of(key(game, "A"), List.of("old.jar")))));
        List<String> treeBefore = treeEntries(game);
        Map<String, byte[]> filesBefore = fileContents(game);

        Result result = coordinator(data).migrate(
                List.of(new KnownInstance(game, "A")));

        assertEquals(Status.WRITTEN, result.status());
        assertEquals(treeBefore, treeEntries(game));
        Map<String, byte[]> filesAfter = fileContents(game);
        assertEquals(filesBefore.keySet(), filesAfter.keySet());
        for (Map.Entry<String, byte[]> entry : filesBefore.entrySet()) {
            assertArrayEquals(entry.getValue(), filesAfter.get(entry.getKey()),
                    entry.getKey());
        }
    }

    private static String nonCanonicalSnapshot(ModStateSnapshot snapshot) {
        String canonical = ModStateSnapshotCodec.encode(snapshot);
        String raw = "{ " + canonical.substring(1);
        assertNotEquals(canonical, raw);
        ModStateSnapshotCodec.Decoded decoded =
                ModStateSnapshotCodec.decode(raw);
        assertEquals(ModStateSnapshotCodec.Status.VALID, decoded.status());
        assertEquals(snapshot, decoded.snapshot().orElseThrow());
        return raw;
    }

    private Path dataDir() {
        return temp.resolve("data");
    }

    private static Path settingsFile(Path dataDirectory) {
        return dataDirectory.resolve("settings.properties");
    }

    private SettingsStore store(Path dataDirectory) {
        return new SettingsStore(dataDirectory);
    }

    private ModStateSettingsRepository repository(Path dataDirectory) {
        return new ModStateSettingsRepository(store(dataDirectory));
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

    private Path createInstance(String relativeName, String instanceId)
            throws IOException {
        Path game = temp.resolve(relativeName);
        addInstance(game, instanceId);
        return game;
    }

    private static void addInstance(Path game, String instanceId)
            throws IOException {
        Path version = game.resolve("versions").resolve(instanceId);
        Files.createDirectories(version);
        Files.writeString(
                version.resolve(instanceId + ".json"),
                "{}",
                StandardCharsets.UTF_8);
    }

    private static void markModpack(Path game, String instanceId)
            throws IOException {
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

    private static Properties loadStrict(Path dataDirectory) throws IOException {
        return new SettingsStore(dataDirectory).loadStrict();
    }

    private static byte[] readSettings(Path dataDirectory) throws IOException {
        return Files.readAllBytes(settingsFile(dataDirectory));
    }

    private static ModStateSnapshot currentSnapshot(Path dataDirectory)
            throws IOException {
        return new ModStateSettingsRepository(new SettingsStore(dataDirectory))
                .readStateInputs().current().snapshot().orElseThrow();
    }

    private static ModStateMigrationHistoryCodec.Decoded storedHistory(
            Path dataDirectory
    ) throws IOException {
        return new ModStateSettingsRepository(new SettingsStore(dataDirectory))
                .readStateInputs().history();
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

    private static LegacyModEntryKey entry(String instanceKey, String fileName) {
        return new LegacyModEntryKey(instanceKey, fileName);
    }

    private static ModStateMigrationHistory history(LegacyModEntryKey... entries) {
        return ModStateMigrationHistory.of(Set.of(entries));
    }

    private static SettingsStore.BackupTargetProvider uniqueBackupTarget(Path data) {
        return settings -> data.resolve(
                "settings.properties.pre-update-" + UUID.randomUUID() + ".bak");
    }

    private static List<Path> backupFiles(Path directory) throws IOException {
        return directoryEntries(directory, name ->
                name.startsWith("settings.properties.pre-update-")
                        && name.endsWith(".bak"));
    }

    private static List<Path> temporaryFiles(Path directory) throws IOException {
        return directoryEntries(directory, name ->
                name.startsWith(".caml-settings-")
                        || name.startsWith(".caml-atomic-"));
    }

    private static List<Path> directoryEntries(
            Path directory,
            java.util.function.Predicate<String> filter
    ) throws IOException {
        if (!Files.exists(directory)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(directory)) {
            return entries
                    .filter(path -> filter.test(path.getFileName().toString()))
                    .sorted()
                    .toList();
        }
    }

    private static List<String> directoryNames(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(directory)) {
            return entries
                    .map(path -> path.getFileName().toString())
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
        Map<String, byte[]> result = new LinkedHashMap<>();
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                result.put(root.relativize(path).toString(),
                        Files.readAllBytes(path));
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

    private MigrationSetup prepareDisabledCandidate(Path data, String name)
            throws IOException {
        Path game = createInstance(name + "/game", "A");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        String legacyRaw = legacyJson(Map.of(
                key(game, "A"), List.of("old.jar")));
        writeProperties(data, Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyRaw));
        return new MigrationSetup(
                game,
                new KnownInstance(game, "A"),
                ModStateKey.of(sharedMods(game), "old.jar"),
                legacyRaw);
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
            requestedNames.put(modsDirectory, Set.copyOf(baseFileNames));
            onObserve.run();
            return delegate.observe(modsDirectory, baseFileNames);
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
