package org.chs.camlauncher.backend.settings;

import com.google.gson.Gson;
import org.chs.camlauncher.backend.instance.content.InstanceDetails;
import org.chs.camlauncher.backend.instance.content.InstanceInspector;
import org.chs.camlauncher.backend.instance.content.InstanceMod;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.settings.ModStateMigrationCollector.KnownInstance;
import org.chs.camlauncher.backend.settings.ModStateSettingsRepository.CommitResult;
import org.chs.camlauncher.backend.settings.ModStateSettingsRepository.StateInputs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModStateTogglePersistenceTest {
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
    Path dataDirectory;

    @Test
    void t01FirstDisableWritesDisabledWithoutExistingConfig() throws IOException {
        Path mods = dataDirectory.resolve("t01/game/mods");
        assertFalse(Files.exists(settingsFile()));

        CommitResult result = repository().setModDisabledForDirectory(
                mods, "old.jar", true);

        assertEquals(CommitResult.WRITTEN, result);
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "old.jar"));
        assertTrue(Files.exists(settingsFile()));
        assertTrue(backupFiles().isEmpty());
        assertFalse(Files.exists(mods));
    }

    @Test
    void t02FirstEnableWritesExplicitEnabledWithoutExistingConfig() throws IOException {
        Path mods = dataDirectory.resolve("t02/game/mods");
        assertFalse(Files.exists(settingsFile()));

        CommitResult result = repository().setModDisabledForDirectory(
                mods, "old.jar", false);

        assertEquals(CommitResult.WRITTEN, result);
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "old.jar"));
        assertNotNull(readStateInputs().currentRaw());
        assertTrue(backupFiles().isEmpty());
        assertFalse(Files.exists(mods));
    }

    @Test
    void t03ExistingEnabledConvertsToDisabled() throws IOException {
        Path mods = dataDirectory.resolve("t03/game/mods");
        repository().setModDisabledForDirectory(mods, "old.jar", false);

        CommitResult result = repository().setModDisabledForDirectory(
                mods, "old.jar", true);

        assertEquals(CommitResult.WRITTEN, result);
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "old.jar"));
    }

    @Test
    void t04ExistingDisabledConvertsToEnabled() throws IOException {
        Path mods = dataDirectory.resolve("t04/game/mods");
        repository().setModDisabledForDirectory(mods, "old.jar", true);

        CommitResult result = repository().setModDisabledForDirectory(
                mods, "old.jar", false);

        assertEquals(CommitResult.WRITTEN, result);
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "old.jar"));
    }

    @Test
    void t05ExistingEnabledEnableIsUnchanged() throws IOException {
        Path mods = dataDirectory.resolve("t05/game/mods");
        repository().setModDisabledForDirectory(mods, "old.jar", false);
        byte[] before = readSettings();

        CommitResult result = repository().setModDisabledForDirectory(
                mods, "old.jar", false);

        assertEquals(CommitResult.UNCHANGED, result);
        assertArrayEquals(before, readSettings());
    }

    @Test
    void t06ExistingDisabledDisableIsUnchanged() throws IOException {
        Path mods = dataDirectory.resolve("t06/game/mods");
        repository().setModDisabledForDirectory(mods, "old.jar", true);
        byte[] before = readSettings();

        CommitResult result = repository().setModDisabledForDirectory(
                mods, "old.jar", true);

        assertEquals(CommitResult.UNCHANGED, result);
        assertArrayEquals(before, readSettings());
    }

    @Test
    void t07FreshStoreAndRepositoryReadExplicitState() throws IOException {
        Path mods = dataDirectory.resolve("t07/game/mods");
        repository().setModDisabledForDirectory(mods, "old.jar", true);

        ModStateSettingsRepository fresh =
                new ModStateSettingsRepository(new SettingsStore(dataDirectory));

        assertEquals(ModEnabledState.DISABLED,
                fresh.readStateInputs().current().snapshot().orElseThrow()
                        .find(ModStateKey.of(mods, "old.jar")).orElseThrow());
        assertEquals(Set.of("old.jar"), fresh.configuredDisabledModsForDirectory(
                dataDirectory.resolve("t07/game"), "A", mods));
    }

    @Test
    void t08ServiceFacadeDisableWritesSnapshot() throws IOException {
        Path mods = dataDirectory.resolve("t08/game/mods");
        new SettingsService(dataDirectory).setModDisabledForDirectory(
                mods, "old.jar", true);

        assertEquals(ModEnabledState.DISABLED,
                repository().readStateInputs().current().snapshot().orElseThrow()
                        .find(ModStateKey.of(mods, "old.jar")).orElseThrow());
    }

    @Test
    void t09ServiceFacadeEnableWritesSnapshot() throws IOException {
        Path mods = dataDirectory.resolve("t09/game/mods");
        new SettingsService(dataDirectory).setModDisabledForDirectory(
                mods, "old.jar", false);

        assertEquals(ModEnabledState.ENABLED,
                repository().readStateInputs().current().snapshot().orElseThrow()
                        .find(ModStateKey.of(mods, "old.jar")).orElseThrow());
    }

    @Test
    void t10EnableDisableEnableEnableSequence() throws IOException {
        Path mods = dataDirectory.resolve("t10/game/mods");
        ModStateSettingsRepository repository = repository();

        assertEquals(CommitResult.WRITTEN,
                repository.setModDisabledForDirectory(mods, "old.jar", false));
        assertEquals(CommitResult.WRITTEN,
                repository.setModDisabledForDirectory(mods, "old.jar", true));
        assertEquals(CommitResult.WRITTEN,
                repository.setModDisabledForDirectory(mods, "old.jar", false));
        assertEquals(CommitResult.UNCHANGED,
                repository.setModDisabledForDirectory(mods, "old.jar", false));

        ModStateSnapshot snapshot = currentSnapshot();
        assertEquals(1, snapshot.size());
        assertEquals(ModEnabledState.ENABLED,
                snapshot.find(ModStateKey.of(mods, "old.jar")).orElseThrow());
    }

    @Test
    void t11NoneAndFullSameFileNameDoNotOverwriteEachOther() throws IOException {
        Path game = dataDirectory.resolve("t11/game");
        Path none = game.resolve("mods");
        Path full = game.resolve("versions/A/mods");
        ModStateSettingsRepository repository = repository();

        assertEquals(CommitResult.WRITTEN,
                repository.setModDisabledForDirectory(none, "same.jar", true));
        assertEquals(CommitResult.WRITTEN,
                repository.setModDisabledForDirectory(full, "same.jar", false));

        assertEquals(ModEnabledState.DISABLED, explicitState(none, "same.jar"));
        assertEquals(ModEnabledState.ENABLED, explicitState(full, "same.jar"));
        assertEquals(2, currentSnapshot().size());
    }

    @Test
    void t12NoneDisabledLeavesFullEnabledUnchanged() throws IOException {
        Path game = dataDirectory.resolve("t12/game");
        Path none = game.resolve("mods");
        Path full = game.resolve("versions/A/mods");
        ModStateSettingsRepository repository = repository();
        repository.setModDisabledForDirectory(full, "same.jar", false);

        repository.setModDisabledForDirectory(none, "same.jar", true);

        assertEquals(ModEnabledState.DISABLED, explicitState(none, "same.jar"));
        assertEquals(ModEnabledState.ENABLED, explicitState(full, "same.jar"));
    }

    @Test
    void t13FullDisabledLeavesNoneEnabledUnchanged() throws IOException {
        Path game = dataDirectory.resolve("t13/game");
        Path none = game.resolve("mods");
        Path full = game.resolve("versions/A/mods");
        ModStateSettingsRepository repository = repository();
        repository.setModDisabledForDirectory(none, "same.jar", false);

        repository.setModDisabledForDirectory(full, "same.jar", true);

        assertEquals(ModEnabledState.ENABLED, explicitState(none, "same.jar"));
        assertEquals(ModEnabledState.DISABLED, explicitState(full, "same.jar"));
    }

    @Test
    void t14TwoNoneInstancesShareSameModsDirectoryState() throws IOException {
        Path game = dataDirectory.resolve("t14/game");
        Path shared = game.resolve("mods");
        SettingsService service = new SettingsService(dataDirectory);

        service.setModDisabledForDirectory(shared, "shared.jar", true);

        assertTrue(service.configuredDisabledModsForDirectory(
                game, "A", shared).contains("shared.jar"));
        assertTrue(service.configuredDisabledModsForDirectory(
                game, "B", shared).contains("shared.jar"));
    }

    @Test
    void t15TwoFullInstancesKeepIndependentState() throws IOException {
        Path game = dataDirectory.resolve("t15/game");
        Path fullA = game.resolve("versions/A/mods");
        Path fullB = game.resolve("versions/B/mods");
        SettingsService service = new SettingsService(dataDirectory);

        service.setModDisabledForDirectory(fullA, "same.jar", true);
        service.setModDisabledForDirectory(fullB, "same.jar", false);

        assertTrue(service.configuredDisabledModsForDirectory(
                game, "A", fullA).contains("same.jar"));
        assertFalse(service.configuredDisabledModsForDirectory(
                game, "B", fullB).contains("same.jar"));
    }

    @Test
    void t16DifferentGameDirectoriesKeepIndependentState() throws IOException {
        Path modsA = dataDirectory.resolve("t16/gameA/mods");
        Path modsB = dataDirectory.resolve("t16/gameB/mods");
        ModStateSettingsRepository repository = repository();

        repository.setModDisabledForDirectory(modsA, "same.jar", true);
        repository.setModDisabledForDirectory(modsB, "same.jar", false);

        assertEquals(ModEnabledState.DISABLED, explicitState(modsA, "same.jar"));
        assertEquals(ModEnabledState.ENABLED, explicitState(modsB, "same.jar"));
        assertEquals(2, currentSnapshot().size());
    }

    @Test
    void t17EquivalentDirectorySpellingsMapToOneStateKey() throws IOException {
        Path first = dataDirectory.resolve("t17/game/mods");
        Path second = dataDirectory.resolve("t17/game/other/../mods");
        ModStateSettingsRepository repository = repository();

        assertEquals(CommitResult.WRITTEN,
                repository.setModDisabledForDirectory(first, "same.jar", true));
        assertEquals(CommitResult.UNCHANGED,
                repository.setModDisabledForDirectory(second, "same.jar", true));

        assertEquals(ModStateKey.of(first, "same.jar"),
                ModStateKey.of(second, "same.jar"));
        assertEquals(1, currentSnapshot().size());
    }

    @Test
    void t18CaseVariantsRemainDistinctEntries() throws IOException {
        Path mods = dataDirectory.resolve("t18/game/mods");
        ModStateSettingsRepository repository = repository();

        repository.setModDisabledForDirectory(mods, "old.jar", true);
        repository.setModDisabledForDirectory(mods, "OLD.jar", false);

        assertEquals(2, currentSnapshot().size());
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "old.jar"));
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "OLD.jar"));
    }

    @Test
    void t19UpdatingOneFileKeepsOtherStates() throws IOException {
        Path mods = dataDirectory.resolve("t19/game/mods");
        ModStateSettingsRepository repository = repository();
        repository.setModDisabledForDirectory(mods, "a.jar", true);
        repository.setModDisabledForDirectory(mods, "b.jar", false);
        repository.setModDisabledForDirectory(mods, "c.jar", true);

        repository.setModDisabledForDirectory(mods, "a.jar", false);

        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "a.jar"));
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "b.jar"));
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "c.jar"));
        assertEquals(3, currentSnapshot().size());
    }

    @Test
    void t20MissingModsDirectoryIsNotCreatedByToggle() throws IOException {
        Path missing = dataDirectory.resolve("t20/missing/mods");

        assertEquals(CommitResult.WRITTEN,
                repository().setModDisabledForDirectory(missing, "a.jar", true));

        assertTrue(Files.notExists(missing));
        assertTrue(Files.notExists(missing.getParent()));
    }

    @Test
    void t21ExplicitEnabledOverridesLegacyDisabledRecord() throws IOException {
        Path game = dataDirectory.resolve("t21/game");
        Path mods = game.resolve("mods");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        writeProperties(Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(instanceKey, "old.jar")));
        SettingsService service = new SettingsService(dataDirectory);

        service.setModDisabledForDirectory(mods, "old.jar", false);

        assertFalse(service.configuredDisabledModsForDirectory(
                game, "A", mods).contains("old.jar"));
    }

    @Test
    void t22ExplicitDisabledKeepsLegacyDisabledRecord() throws IOException {
        Path game = dataDirectory.resolve("t22/game");
        Path mods = game.resolve("mods");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        writeProperties(Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(instanceKey, "old.jar")));
        SettingsService service = new SettingsService(dataDirectory);

        service.setModDisabledForDirectory(mods, "old.jar", true);

        assertTrue(service.configuredDisabledModsForDirectory(
                game, "A", mods).contains("old.jar"));
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "old.jar"));
    }

    @Test
    void t23ExplicitEnabledPersistsWithoutLegacyRecord() throws IOException {
        Path mods = dataDirectory.resolve("t23/game/mods");
        assertNull(readStateInputs().legacyRaw());

        CommitResult result = repository().setModDisabledForDirectory(
                mods, "old.jar", false);

        assertEquals(CommitResult.WRITTEN, result);
        assertNotNull(readStateInputs().currentRaw());
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "old.jar"));
    }

    @Test
    void t24EnableKeepsLegacyRawStringUnchanged() throws IOException {
        Path game = dataDirectory.resolve("t24/game");
        Path mods = game.resolve("mods");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        String legacyRaw = nonCanonicalLegacyJson(instanceKey, "old.jar");
        writeProperties(Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));

        new SettingsService(dataDirectory).setModDisabledForDirectory(
                mods, "old.jar", false);

        assertEquals(legacyRaw, readStateInputs().legacyRaw());
    }

    @Test
    void t25DisableKeepsLegacyRawStringUnchanged() throws IOException {
        Path game = dataDirectory.resolve("t25/game");
        Path mods = game.resolve("mods");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        String legacyRaw = nonCanonicalLegacyJson(instanceKey, "old.jar");
        writeProperties(Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));

        new SettingsService(dataDirectory).setModDisabledForDirectory(
                mods, "old.jar", true);

        assertEquals(legacyRaw, readStateInputs().legacyRaw());
    }

    @Test
    void t26EnableKeepsHistoryRawStringUnchanged() throws IOException {
        Path game = dataDirectory.resolve("t26/game");
        Path mods = game.resolve("mods");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        ModStateMigrationHistory migrationHistory =
                history(entry(instanceKey, "old.jar"));
        String historyRaw = nonCanonicalHistoryJson(migrationHistory);
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, historyRaw));

        new SettingsService(dataDirectory).setModDisabledForDirectory(
                mods, "old.jar", false);

        assertEquals(historyRaw, readStateInputs().historyRaw());
    }

    @Test
    void t27DisableKeepsHistoryRawStringUnchanged() throws IOException {
        Path game = dataDirectory.resolve("t27/game");
        Path mods = game.resolve("mods");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        ModStateMigrationHistory migrationHistory =
                history(entry(instanceKey, "old.jar"));
        String historyRaw = nonCanonicalHistoryJson(migrationHistory);
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, historyRaw));

        new SettingsService(dataDirectory).setModDisabledForDirectory(
                mods, "old.jar", true);

        assertEquals(historyRaw, readStateInputs().historyRaw());
    }

    @Test
    void t28ToggleDoesNotCreateMigrationHistory() throws IOException {
        Path mods = dataDirectory.resolve("t28/game/mods");
        SettingsService service = new SettingsService(dataDirectory);

        service.setModDisabledForDirectory(mods, "old.jar", true);
        service.setModDisabledForDirectory(mods, "old.jar", false);

        assertNull(loadStrict().getProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertEquals(ModStateMigrationHistoryCodec.Status.ABSENT,
                readStateInputs().history().status());
    }

    @Test
    void t29OtherInstanceHistoryIdentitiesRemainUnchanged() throws IOException {
        Path game = dataDirectory.resolve("t29/game");
        Path mods = game.resolve("mods");
        String instanceKeyA = SettingsCodec.instanceKey(game, "A");
        String instanceKeyB = SettingsCodec.instanceKey(
                dataDirectory.resolve("t29/gameB"), "B");
        ModStateMigrationHistory original = history(
                entry(instanceKeyA, "other.jar"),
                entry(instanceKeyB, "x.jar"));
        String historyRaw = encodeHistory(original);
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, historyRaw));

        new SettingsService(dataDirectory).setModDisabledForDirectory(
                mods, "target.jar", true);

        StateInputs inputs = readStateInputs();
        assertEquals(ModStateMigrationHistoryCodec.Status.VALID,
                inputs.history().status());
        assertEquals(original, inputs.history().history().orElseThrow());
        assertEquals(historyRaw, inputs.historyRaw());
    }

    @Test
    void t30LegacyMultipleFilesOnlyTargetEffectiveStateChanges() throws IOException {
        Path game = dataDirectory.resolve("t30/game");
        Path mods = game.resolve("mods");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        writeProperties(Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(instanceKey, "old1.jar", "old2.jar")));
        SettingsService service = new SettingsService(dataDirectory);

        service.setModDisabledForDirectory(mods, "old1.jar", false);

        assertEquals(Set.of("old2.jar"),
                service.configuredDisabledModsForDirectory(game, "A", mods));
    }

    @Test
    void t31ExplicitEnabledStaysEnabledAfterRealMigration() throws IOException {
        Path game = dataDirectory.resolve("t31/game");
        Path version = game.resolve("versions/A");
        Files.createDirectories(version);
        Files.writeString(version.resolve("A.json"), "{}", StandardCharsets.UTF_8);
        Path mods = game.resolve("mods");
        Files.createDirectories(mods);
        Files.writeString(mods.resolve("old.jar"), "mod", StandardCharsets.UTF_8);
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        LegacyModEntryKey processed = entry(instanceKey, "old.jar");
        ModStateSnapshot initial = snapshot(
                ModStateKey.of(mods, "old.jar"), ModEnabledState.DISABLED);
        writeProperties(Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyJson(instanceKey, "old.jar"),
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, encodeSnapshot(initial),
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                encodeHistory(history(processed))));
        SettingsService service = new SettingsService(dataDirectory);

        assertEquals(CommitResult.WRITTEN,
                repository().setModDisabledForDirectory(mods, "old.jar", false));
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "old.jar"));

        ModStateMigrationCoordinator.Result result =
                new ModStateMigrationCoordinator(repository())
                        .migrate(List.of(new KnownInstance(game, "A")));

        assertNotEquals(ModStateMigrationCoordinator.Status.BLOCKED, result.status());
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "old.jar"));
        assertFalse(service.configuredDisabledModsForDirectory(
                game, "A", mods).contains("old.jar"));
    }

    @Test
    void t32UnprocessedLegacyStillAppliesConservativelyToFullDirectory()
            throws IOException {
        Path game = dataDirectory.resolve("t32/game");
        Path none = game.resolve("mods");
        Path full = game.resolve("versions/A/mods");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        writeProperties(Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(instanceKey, "old.jar")));
        SettingsService service = new SettingsService(dataDirectory);

        service.setModDisabledForDirectory(none, "old.jar", false);

        assertFalse(service.configuredDisabledModsForDirectory(
                game, "A", none).contains("old.jar"));
        assertTrue(service.configuredDisabledModsForDirectory(
                game, "A", full).contains("old.jar"));
    }

    @Test
    void t33ToggleNeverAutoClaimsLegacyHistoryEvenWithSingleFile() throws IOException {
        Path game = dataDirectory.resolve("t33/game");
        Path mods = game.resolve("mods");
        Files.createDirectories(mods);
        Files.writeString(mods.resolve("only.jar"), "mod", StandardCharsets.UTF_8);

        new SettingsService(dataDirectory).setModDisabledForDirectory(
                mods, "only.jar", true);

        StateInputs inputs = readStateInputs();
        assertNull(inputs.historyRaw());
        assertEquals(ModStateMigrationHistoryCodec.Status.ABSENT,
                inputs.history().status());
    }

    @Test
    void t34FirstWriteWithoutExistingConfigCreatesNoBackup() throws IOException {
        Path mods = dataDirectory.resolve("t34/game/mods");

        assertEquals(CommitResult.WRITTEN,
                repository().setModDisabledForDirectory(mods, "a.jar", true));

        assertTrue(Files.exists(settingsFile()));
        assertTrue(backupFiles().isEmpty());
    }

    @Test
    void t35ExistingConfigFirstSnapshotCreatesOneBackup() throws IOException {
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings();

        repository().setModDisabledForDirectory(
                dataDirectory.resolve("t35/game/mods"), "a.jar", true);

        assertEquals(1, backupFiles().size());
        assertArrayEquals(before, Files.readAllBytes(backupFiles().get(0)));
    }

    @Test
    void t36FirstBackupIsByteIdenticalToOriginalConfig() throws IOException {
        writeProperties(Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096",
                "unknownKey", "keep-me"));
        byte[] before = readSettings();

        repository().setModDisabledForDirectory(
                dataDirectory.resolve("t36/game/mods"), "a.jar", true);

        assertEquals(1, backupFiles().size());
        assertArrayEquals(before, Files.readAllBytes(backupFiles().get(0)));
    }

    @Test
    void t37TenTogglesAfterSnapshotDoNotAddBackups() throws IOException {
        Path mods = dataDirectory.resolve("t37/game/mods");
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        ModStateSettingsRepository repository = repository();
        repository.setModDisabledForDirectory(mods, "a.jar", true);
        assertEquals(1, backupFiles().size());

        for (int index = 0; index < 10; index++) {
            boolean disabled = index % 2 != 0;
            assertEquals(CommitResult.WRITTEN,
                    repository.setModDisabledForDirectory(mods, "a.jar", disabled));
        }

        assertEquals(1, backupFiles().size());
    }

    @Test
    void t38ExistingEmptySnapshotDoesNotCreateBackup() throws IOException {
        Path mods = dataDirectory.resolve("t38/game/mods");
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                encodeSnapshot(ModStateSnapshot.empty())));

        assertEquals(CommitResult.WRITTEN,
                repository().setModDisabledForDirectory(mods, "a.jar", true));

        assertTrue(backupFiles().isEmpty());
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "a.jar"));
    }

    @Test
    void t39UnchangedKeepsConfigBytesIdentical() throws IOException {
        Path mods = dataDirectory.resolve("t39/game/mods");
        repository().setModDisabledForDirectory(mods, "a.jar", true);
        byte[] before = readSettings();

        assertEquals(CommitResult.UNCHANGED,
                repository().setModDisabledForDirectory(mods, "a.jar", true));

        assertArrayEquals(before, readSettings());
    }

    @Test
    void t40NonCanonicalSnapshotUnchangedIsNotReencoded() throws IOException {
        Path mods = dataDirectory.resolve("t40/game/mods");
        ModStateKey key = ModStateKey.of(mods, "a.jar");
        String nonCanonical = nonCanonicalSnapshotJson(
                snapshot(key, ModEnabledState.DISABLED));
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, nonCanonical));
        byte[] before = readSettings();

        assertEquals(CommitResult.UNCHANGED,
                repository().setModDisabledForDirectory(mods, "a.jar", true));

        assertArrayEquals(before, readSettings());
        assertEquals(nonCanonical, readStateInputs().currentRaw());
    }

    @Test
    void t41NonCanonicalHistoryRawStringSurvivesSnapshotChange() throws IOException {
        Path mods = dataDirectory.resolve("t41/game/mods");
        ModStateKey key = ModStateKey.of(mods, "a.jar");
        String historyRaw = nonCanonicalHistoryJson(history(entry(
                SettingsCodec.instanceKey(dataDirectory.resolve("t41/game"), "A"),
                "old.jar")));
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                encodeSnapshot(snapshot(key, ModEnabledState.DISABLED)),
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, historyRaw));

        assertEquals(CommitResult.WRITTEN,
                repository().setModDisabledForDirectory(mods, "a.jar", false));

        assertEquals(historyRaw, readStateInputs().historyRaw());
    }

    @Test
    void t42NonCanonicalLegacyRawStringSurvivesSnapshotChange() throws IOException {
        Path game = dataDirectory.resolve("t42/game");
        Path mods = game.resolve("mods");
        String legacyRaw = nonCanonicalLegacyJson(
                SettingsCodec.instanceKey(game, "A"), "old.jar");
        writeProperties(Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyRaw,
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                encodeSnapshot(ModStateSnapshot.empty())));

        assertEquals(CommitResult.WRITTEN,
                repository().setModDisabledForDirectory(mods, "a.jar", false));

        assertEquals(legacyRaw, readStateInputs().legacyRaw());
    }

    @Test
    void t43TogglesDoNotTouchExistingBackupFiles() throws IOException {
        Path mods = dataDirectory.resolve("t43/game/mods");
        writeProperties(Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096",
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                encodeSnapshot(snapshot(
                        ModStateKey.of(mods, "a.jar"), ModEnabledState.DISABLED))));
        Path existingBackup = dataDirectory.resolve(
                "settings.properties.pre-update-existing.bak");
        byte[] backupContent = "existing-backup".getBytes(StandardCharsets.UTF_8);
        Files.write(existingBackup, backupContent);
        ModStateSettingsRepository repository = repository();

        repository.setModDisabledForDirectory(mods, "a.jar", false);
        repository.setModDisabledForDirectory(mods, "a.jar", true);

        assertEquals(1, backupFiles().size());
        assertArrayEquals(backupContent, Files.readAllBytes(existingBackup));
    }

    @Test
    void t44PartialLegacyRejectsWrite() throws IOException {
        assertEquals(LegacyModStateCodec.Status.PARTIAL,
                LegacyModStateCodec.decode("{\"k\":[1]}").status());
        writeProperties(Map.of(
                SettingsSchema.DISABLED_MODS_KEY, "{\"k\":[1]}"));

        assertRejectedWithoutSideEffects(() -> repository()
                .setModDisabledForDirectory(
                        dataDirectory.resolve("t44/game/mods"), "old.jar", true));
    }

    @Test
    void t45InvalidLegacyRejectsWrite() throws IOException {
        assertEquals(LegacyModStateCodec.Status.INVALID,
                LegacyModStateCodec.decode("{bad").status());
        writeProperties(Map.of(SettingsSchema.DISABLED_MODS_KEY, "{bad"));

        assertRejectedWithoutSideEffects(() -> repository()
                .setModDisabledForDirectory(
                        dataDirectory.resolve("t45/game/mods"), "old.jar", true));
    }

    @Test
    void t46InvalidSnapshotRejectsWrite() throws IOException {
        writeProperties(Map.of(SettingsSchema.MOD_STATE_SNAPSHOT_KEY, "{bad"));

        assertRejectedWithoutSideEffects(() -> repository()
                .setModDisabledForDirectory(
                        dataDirectory.resolve("t46/game/mods"), "old.jar", true));
    }

    @Test
    void t47FutureSnapshotVersionRejectsWrite() throws IOException {
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                "{\"version\":2,\"entries\":[]}"));

        assertRejectedWithoutSideEffects(() -> repository()
                .setModDisabledForDirectory(
                        dataDirectory.resolve("t47/game/mods"), "old.jar", true));
    }

    @Test
    void t48InvalidHistoryRejectsWrite() throws IOException {
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, "{bad"));

        assertRejectedWithoutSideEffects(() -> repository()
                .setModDisabledForDirectory(
                        dataDirectory.resolve("t48/game/mods"), "old.jar", true));
    }

    @Test
    void t49FutureHistoryVersionRejectsWrite() throws IOException {
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                "{\"version\":2,\"processed\":[]}"));

        assertRejectedWithoutSideEffects(() -> repository()
                .setModDisabledForDirectory(
                        dataDirectory.resolve("t49/game/mods"), "old.jar", true));
    }

    @Test
    void t50DuplicateLegacyPropertyRejectsWrite() throws IOException {
        writeRaw(SettingsSchema.DISABLED_MODS_KEY + "={}\n"
                + SettingsSchema.DISABLED_MODS_KEY + "={}\n");

        assertRejectedWithoutSideEffects(() -> repository()
                .setModDisabledForDirectory(
                        dataDirectory.resolve("t50/game/mods"), "old.jar", true));
    }

    @Test
    void t51DuplicateSnapshotPropertyRejectsWrite() throws IOException {
        writeRaw(SettingsSchema.MOD_STATE_SNAPSHOT_KEY + "={}\n"
                + SettingsSchema.MOD_STATE_SNAPSHOT_KEY + "={}\n");

        assertRejectedWithoutSideEffects(() -> repository()
                .setModDisabledForDirectory(
                        dataDirectory.resolve("t51/game/mods"), "old.jar", true));
    }

    @Test
    void t52DuplicateHistoryPropertyRejectsWrite() throws IOException {
        writeRaw(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY + "={}\n"
                + SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY + "={}\n");

        assertRejectedWithoutSideEffects(() -> repository()
                .setModDisabledForDirectory(
                        dataDirectory.resolve("t52/game/mods"), "old.jar", true));
    }

    @Test
    void t53IllegalPropertiesUnicodeEscapeRejectsWrite() throws IOException {
        writeRaw(SettingsSchema.MAX_MEMORY_KEY + "=\\u12G4\n");

        assertRejectedWithoutSideEffects(() -> repository()
                .setModDisabledForDirectory(
                        dataDirectory.resolve("t53/game/mods"), "old.jar", true));
    }

    @Test
    void t54UnchangedTargetStillRejectsDamagedHistory() throws IOException {
        Path mods = dataDirectory.resolve("t54/game/mods");
        ModStateKey key = ModStateKey.of(mods, "old.jar");
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                encodeSnapshot(snapshot(key, ModEnabledState.DISABLED)),
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, "{bad"));

        assertRejectedWithoutSideEffects(() -> repository()
                .setModDisabledForDirectory(mods, "old.jar", true));
    }

    @Test
    void t55UnchangedTargetStillRejectsPartialLegacy() throws IOException {
        Path mods = dataDirectory.resolve("t55/game/mods");
        ModStateKey key = ModStateKey.of(mods, "old.jar");
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                encodeSnapshot(snapshot(key, ModEnabledState.DISABLED)),
                SettingsSchema.DISABLED_MODS_KEY, "{\"k\":[1]}"));

        assertRejectedWithoutSideEffects(() -> repository()
                .setModDisabledForDirectory(mods, "old.jar", true));
    }

    @Test
    void t56NullModsDirectoryRejected() throws IOException {
        assertParameterRejected(null, "old.jar", NullPointerException.class);
    }

    @Test
    void t57NullBaseFileNameRejected() throws IOException {
        assertParameterRejected(
                dataDirectory.resolve("t57/game/mods"),
                null,
                NullPointerException.class);
    }

    @Test
    void t58EmptyAndBlankBaseFileNamesRejected() throws IOException {
        Path mods = dataDirectory.resolve("t58/game/mods");
        for (String name : List.of("", " ", "\t", "\u3000", "\u2003", "   \u3000\t")) {
            assertParameterRejected(mods, name, IllegalArgumentException.class);
        }
    }

    @Test
    void t59NulInBaseFileNameRejected() throws IOException {
        Path mods = dataDirectory.resolve("t59/game/mods");
        for (String name : List.of("\0old.jar", "old\0.jar", "old.jar\0")) {
            assertParameterRejected(mods, name, IllegalArgumentException.class);
        }
    }

    @Test
    void t60PathSeparatorsAndTraversalRejected() throws IOException {
        Path mods = dataDirectory.resolve("t60/game/mods");
        for (String name : List.of(
                "../old.jar", "a/b.jar", "a\\b.jar", "a/../old.jar")) {
            assertParameterRejected(mods, name, IllegalArgumentException.class);
        }
    }

    @Test
    void t61NonJarExtensionsRejected() throws IOException {
        Path mods = dataDirectory.resolve("t61/game/mods");
        for (String name : List.of("old.zip", "old.txt", "old")) {
            assertParameterRejected(mods, name, IllegalArgumentException.class);
        }
    }

    @Test
    void t62DisabledSuffixesAndRepeatedSuffixesRejected() throws IOException {
        Path mods = dataDirectory.resolve("t62/game/mods");
        for (String name : List.of(
                "old.jar.disabled",
                "old.jar.DISABLED",
                "old.jar.DiSaBlEd",
                "old.jar.disabled.disabled")) {
            assertParameterRejected(mods, name, IllegalArgumentException.class);
        }
    }

    @Test
    void t63LeadingAndTrailingUnicodeWhitespaceRejected() throws IOException {
        Path mods = dataDirectory.resolve("t63/game/mods");
        for (String name : List.of(
                " old.jar", "old.jar ",
                "\told.jar", "old.jar\t",
                "\u3000old.jar", "old.jar\u3000",
                "\u2003old.jar", "old.jar\u2003",
                "\u00A0old.jar", "old.jar\u00A0")) {
            assertParameterRejected(mods, name, IllegalArgumentException.class);
        }
    }

    @Test
    void t64UnicodeSpacesAndUppercaseExtensionRoundTrip() throws IOException {
        Path mods = dataDirectory.resolve("t64/game/mods");
        List<String> names = List.of(
                "中文 模组😀.JAR", "内部 空格.jar", "大写扩展.JAR");
        ModStateSettingsRepository repository = repository();

        for (String name : names) {
            assertEquals(CommitResult.WRITTEN,
                    repository.setModDisabledForDirectory(mods, name, true));
        }

        Map<String, ModEnabledState> states = currentSnapshot()
                .statesForDirectory(mods);
        assertEquals(Set.copyOf(names), states.keySet());
        names.forEach(name ->
                assertEquals(ModEnabledState.DISABLED, states.get(name)));
        assertEquals(states,
                new ModStateSettingsRepository(new SettingsStore(dataDirectory))
                        .readStateInputs().current().snapshot().orElseThrow()
                        .statesForDirectory(mods));
    }

    @Test
    void t65AsciiDriveLetterPrefixRejectedEvenOnLinux() throws IOException {
        Path mods = dataDirectory.resolve("t65/game/mods");
        for (String name : List.of("C:old.jar", "c:old.jar", "Z:old.jar")) {
            assertParameterRejected(mods, name, IllegalArgumentException.class);
        }
    }

    @Test
    void t66FirstBackupTargetCollisionKeepsOriginalAndExistingBackup()
            throws IOException {
        Path mods = dataDirectory.resolve("t66/game/mods");
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        Path existingBackup = dataDirectory.resolve(
                "settings.properties.pre-update-existing.bak");
        Files.writeString(existingBackup, "existing-backup");
        byte[] backupBytes = Files.readAllBytes(existingBackup);
        byte[] before = readSettings();
        SettingsStore store = customStore(
                REAL_WRITER, REAL_PUBLISHER, settingsFile -> existingBackup);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);

        assertThrows(IOException.class,
                () -> repository.setModDisabledForDirectory(mods, "old.jar", true));

        assertArrayEquals(before, readSettings());
        assertArrayEquals(backupBytes, Files.readAllBytes(existingBackup));
        assertEquals(1, backupFiles().size());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t67FirstBackupTemporaryWriteFailureKeepsOriginal() throws IOException {
        Path mods = dataDirectory.resolve("t67/game/mods");
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings();
        IOException injected = new IOException("backup write failed");
        SettingsStore store = customStore(
                (file, content) -> {
                    if (file.getFileName().toString()
                            .startsWith(".caml-settings-backup-")) {
                        throw injected;
                    }
                    Files.write(file, content);
                },
                REAL_PUBLISHER,
                ModStateTogglePersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);

        Throwable thrown = assertThrows(IOException.class,
                () -> repository.setModDisabledForDirectory(mods, "old.jar", true));

        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings());
        assertTrue(backupFiles().isEmpty());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t68SnapshotTemporaryWriteFailureKeepsOriginalAndCompletedBackup()
            throws IOException {
        Path mods = dataDirectory.resolve("t68/game/mods");
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings();
        IOException injected = new IOException("snapshot temp write failed");
        SettingsStore store = customStore(
                (file, content) -> {
                    String name = file.getFileName().toString();
                    if (name.startsWith(".caml-settings-")
                            && !name.startsWith(".caml-settings-backup-")) {
                        throw injected;
                    }
                    Files.write(file, content);
                },
                REAL_PUBLISHER,
                ModStateTogglePersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);

        Throwable thrown = assertThrows(IOException.class,
                () -> repository.setModDisabledForDirectory(mods, "old.jar", true));

        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings());
        assertEquals(1, backupFiles().size());
        assertArrayEquals(before, Files.readAllBytes(backupFiles().get(0)));
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t69StrictPublishIOExceptionKeepsOriginal() throws IOException {
        Path mods = dataDirectory.resolve("t69/game/mods");
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings();
        IOException injected = new IOException("publish failed");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    throw injected;
                },
                ModStateTogglePersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);

        Throwable thrown = assertThrows(IOException.class,
                () -> repository.setModDisabledForDirectory(mods, "old.jar", true));

        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings());
        assertEquals(1, backupFiles().size());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t70AtomicMoveNotSupportedPropagatesUnchanged() throws IOException {
        Path mods = dataDirectory.resolve("t70/game/mods");
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings();
        AtomicMoveNotSupportedException injected =
                new AtomicMoveNotSupportedException("source", "target", "no atomic move");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    throw injected;
                },
                ModStateTogglePersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);

        AtomicMoveNotSupportedException thrown = assertThrows(
                AtomicMoveNotSupportedException.class,
                () -> repository.setModDisabledForDirectory(mods, "old.jar", true));

        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t71StrictPublishRuntimeExceptionPropagatesUnchanged() throws IOException {
        Path mods = dataDirectory.resolve("t71/game/mods");
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings();
        IllegalStateException injected = new IllegalStateException("publish runtime");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    throw injected;
                },
                ModStateTogglePersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> repository.setModDisabledForDirectory(mods, "old.jar", true));

        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t72StrictPublishAssertionErrorPropagatesUnchanged() throws IOException {
        Path mods = dataDirectory.resolve("t72/game/mods");
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings();
        AssertionError injected = new AssertionError("publish error");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    throw injected;
                },
                ModStateTogglePersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);

        AssertionError thrown = assertThrows(AssertionError.class,
                () -> repository.setModDisabledForDirectory(mods, "old.jar", true));

        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t73FirstFailureRecoversOnSameRepository() throws IOException {
        Path mods = dataDirectory.resolve("t73/game/mods");
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        AtomicBoolean failFirst = new AtomicBoolean(true);
        IOException injected = new IOException("first publish failed");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    if (failFirst.getAndSet(false)) {
                        throw injected;
                    }
                    REAL_PUBLISHER.publish(source, target);
                },
                ModStateTogglePersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);

        Throwable thrown = assertThrows(IOException.class,
                () -> repository.setModDisabledForDirectory(mods, "old.jar", true));

        assertSame(injected, thrown);
        assertNull(loadStrict().getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        failFirst.set(false);
        assertEquals(CommitResult.WRITTEN,
                repository.setModDisabledForDirectory(mods, "old.jar", true));
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "old.jar"));
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t74ConcurrentDifferentFilesSameDirectoryBothPersist() throws Exception {
        Path mods = dataDirectory.resolve("t74/game/mods");
        SettingsStore shared = store();
        ModStateSettingsRepository first = new ModStateSettingsRepository(shared);
        ModStateSettingsRepository second = new ModStateSettingsRepository(shared);

        List<CommitResult> results = runConcurrently(
                () -> first.setModDisabledForDirectory(mods, "a.jar", true),
                () -> second.setModDisabledForDirectory(mods, "b.jar", false));

        assertEquals(List.of(CommitResult.WRITTEN, CommitResult.WRITTEN), results);
        assertEquals(2, currentSnapshot().size());
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "a.jar"));
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "b.jar"));
    }

    @Test
    void t75ConcurrentSameFileDifferentDirectoriesBothPersist() throws Exception {
        Path firstMods = dataDirectory.resolve("t75/gameA/mods");
        Path secondMods = dataDirectory.resolve("t75/gameB/mods");
        SettingsStore shared = store();
        ModStateSettingsRepository first = new ModStateSettingsRepository(shared);
        ModStateSettingsRepository second = new ModStateSettingsRepository(shared);

        List<CommitResult> results = runConcurrently(
                () -> first.setModDisabledForDirectory(firstMods, "same.jar", true),
                () -> second.setModDisabledForDirectory(secondMods, "same.jar", false));

        assertEquals(List.of(CommitResult.WRITTEN, CommitResult.WRITTEN), results);
        assertEquals(2, currentSnapshot().size());
        assertEquals(ModEnabledState.DISABLED, explicitState(firstMods, "same.jar"));
        assertEquals(ModEnabledState.ENABLED, explicitState(secondMods, "same.jar"));
    }

    @Test
    void t76ConcurrentSameKeyDisabledHasSingleWinner() throws Exception {
        Path mods = dataDirectory.resolve("t76/game/mods");
        SettingsStore shared = store();
        ModStateSettingsRepository first = new ModStateSettingsRepository(shared);
        ModStateSettingsRepository second = new ModStateSettingsRepository(shared);

        List<CommitResult> results = runConcurrently(
                () -> first.setModDisabledForDirectory(mods, "same.jar", true),
                () -> second.setModDisabledForDirectory(mods, "same.jar", true));

        assertEquals(1, results.stream().filter(CommitResult.WRITTEN::equals).count());
        assertEquals(1, results.stream().filter(CommitResult.UNCHANGED::equals).count());
        assertEquals(1, currentSnapshot().size());
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "same.jar"));
    }

    @Test
    void t77ConcurrentSameKeyEnabledHasSingleWinner() throws Exception {
        Path mods = dataDirectory.resolve("t77/game/mods");
        SettingsStore shared = store();
        ModStateSettingsRepository first = new ModStateSettingsRepository(shared);
        ModStateSettingsRepository second = new ModStateSettingsRepository(shared);

        List<CommitResult> results = runConcurrently(
                () -> first.setModDisabledForDirectory(mods, "same.jar", false),
                () -> second.setModDisabledForDirectory(mods, "same.jar", false));

        assertEquals(1, results.stream().filter(CommitResult.WRITTEN::equals).count());
        assertEquals(1, results.stream().filter(CommitResult.UNCHANGED::equals).count());
        assertEquals(1, currentSnapshot().size());
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "same.jar"));
    }

    @Test
    void t78ConcurrentOppositeStatesKeepValidSnapshotAndOtherEntries()
            throws Exception {
        Path mods = dataDirectory.resolve("t78/game/mods");
        SettingsStore shared = store();
        ModStateSettingsRepository repository = new ModStateSettingsRepository(shared);
        repository.setModDisabledForDirectory(mods, "other.jar", true);

        List<CommitResult> results = runConcurrently(
                () -> repository.setModDisabledForDirectory(mods, "target.jar", true),
                () -> repository.setModDisabledForDirectory(mods, "target.jar", false));

        assertEquals(2, results.stream().filter(CommitResult.WRITTEN::equals).count());
        ModStateSnapshot snapshot = currentSnapshot();
        assertEquals(2, snapshot.size());
        ModEnabledState target = snapshot
                .find(ModStateKey.of(mods, "target.jar"))
                .orElseThrow();
        assertTrue(target == ModEnabledState.ENABLED
                || target == ModEnabledState.DISABLED);
        assertEquals(ModEnabledState.DISABLED,
                snapshot.find(ModStateKey.of(mods, "other.jar")).orElseThrow());
    }

    @Test
    void t79ToggleAndUnrelatedUpdateBothSurvive() throws Exception {
        Path mods = dataDirectory.resolve("t79/game/mods");
        SettingsStore shared = store();
        ModStateSettingsRepository repository = new ModStateSettingsRepository(shared);

        List<CommitResult> results = runConcurrently(
                () -> repository.setModDisabledForDirectory(mods, "a.jar", true),
                () -> {
                    shared.update(properties -> properties.setProperty(
                            SettingsSchema.MAX_MEMORY_KEY, "4096"));
                    return CommitResult.WRITTEN;
                });

        assertEquals(List.of(CommitResult.WRITTEN, CommitResult.WRITTEN), results);
        Properties loaded = loadStrict();
        assertEquals("4096", loaded.getProperty(SettingsSchema.MAX_MEMORY_KEY));
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "a.jar"));
    }

    @Test
    void t80TwoRepositoriesSharingStoreBothPersist() throws Exception {
        Path mods = dataDirectory.resolve("t80/game/mods");
        SettingsStore shared = store();
        ModStateSettingsRepository first = new ModStateSettingsRepository(shared);
        ModStateSettingsRepository second = new ModStateSettingsRepository(shared);

        List<CommitResult> results = runConcurrently(
                () -> first.setModDisabledForDirectory(mods, "a.jar", true),
                () -> second.setModDisabledForDirectory(mods, "b.jar", false));

        assertEquals(List.of(CommitResult.WRITTEN, CommitResult.WRITTEN), results);
        assertEquals(2, currentSnapshot().size());
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "a.jar"));
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "b.jar"));
    }

    @Test
    void t81OldExpectedCommitIsStaleAfterSingleToggle() throws IOException {
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        Path mods = dataDirectory.resolve("t81/game/mods");
        ModStateSettingsRepository repository = repository();
        StateInputs expected = repository.readStateInputs();

        assertEquals(CommitResult.WRITTEN,
                repository.setModDisabledForDirectory(mods, "a.jar", true));

        ModStateSnapshot next = snapshot(
                ModStateKey.of(dataDirectory.resolve("t81/other/mods"), "x.jar"),
                ModEnabledState.ENABLED);
        ModStateMigrationHistory additions = history(entry(
                SettingsCodec.instanceKey(dataDirectory.resolve("t81/game"), "A"),
                "old.jar"));
        assertEquals(CommitResult.STALE,
                repository.commitMigrationIfUnchanged(expected, next, additions));
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "a.jar"));
        assertEquals(1, currentSnapshot().size());
        assertNull(loadStrict().getProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
    }

    @Test
    void t82ServiceDisableReadBackThroughConfiguredDisabled() throws IOException {
        Path game = dataDirectory.resolve("t82/game");
        Path mods = game.resolve("mods");
        SettingsService service = new SettingsService(dataDirectory);

        service.setModDisabledForDirectory(mods, "a.jar", true);

        assertTrue(service.configuredDisabledModsForDirectory(
                game, "A", mods).contains("a.jar"));
    }

    @Test
    void t83ServiceEnableOverridesLegacyDisabledReadBack() throws IOException {
        Path game = dataDirectory.resolve("t83/game");
        Path mods = game.resolve("mods");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        writeProperties(Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(instanceKey, "old.jar")));
        SettingsService service = new SettingsService(dataDirectory);

        service.setModDisabledForDirectory(mods, "old.jar", false);

        assertFalse(service.configuredDisabledModsForDirectory(
                game, "A", mods).contains("old.jar"));
    }

    @Test
    void t84InspectorShowsExplicitDisabledJarAsDisabled() throws IOException {
        Path game = dataDirectory.resolve("t84/game");
        createInstance(game, "A");
        Path mods = game.resolve("mods");
        writeFile(mods.resolve("old.jar"), "mod");
        new SettingsService(dataDirectory).setModDisabledForDirectory(
                mods, "old.jar", true);

        InstanceDetails details = inspect(game, "A", VersionIsolationMode.NONE);

        assertFalse(mod(details, "old.jar").enabled());
    }

    @Test
    void t85InspectorShowsExplicitEnabledJarAsEnabledOverLegacy() throws IOException {
        Path game = dataDirectory.resolve("t85/game");
        createInstance(game, "A");
        Path mods = game.resolve("mods");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        writeProperties(Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(instanceKey, "old.jar")));
        writeFile(mods.resolve("old.jar"), "mod");
        SettingsService service = new SettingsService(dataDirectory);
        service.setModDisabledForDirectory(mods, "old.jar", false);

        InstanceDetails details = inspect(game, "A", VersionIsolationMode.NONE);

        assertTrue(mod(details, "old.jar").enabled());
    }

    @Test
    void t86DisabledFileSuffixStillShowsDisabledWithExplicitEnabled()
            throws IOException {
        Path game = dataDirectory.resolve("t86/game");
        createInstance(game, "A");
        Path mods = game.resolve("mods");
        writeFile(mods.resolve("old.jar.disabled"), "mod");
        SettingsService service = new SettingsService(dataDirectory);
        service.setModDisabledForDirectory(mods, "old.jar", false);

        InstanceDetails details = inspect(game, "A", VersionIsolationMode.NONE);

        assertFalse(mod(details, "old.jar").enabled());
        assertTrue(Files.exists(mods.resolve("old.jar.disabled")));
        assertFalse(Files.exists(mods.resolve("old.jar")));
    }

    @Test
    void t87ToggleDoesNotChangeActualModFiles() throws IOException {
        Path game = dataDirectory.resolve("t87/game");
        createInstance(game, "A");
        Path mods = game.resolve("mods");
        writeFile(mods.resolve("a.jar"), "aaa");
        writeFile(mods.resolve("b.jar.disabled"), "bbb");
        writeFile(mods.resolve("c.txt"), "ccc");
        List<String> treeBefore = treeEntries(mods);
        Map<String, byte[]> contentsBefore = fileContents(mods);
        SettingsService service = new SettingsService(dataDirectory);

        service.setModDisabledForDirectory(mods, "a.jar", true);
        service.setModDisabledForDirectory(mods, "b.jar", false);

        assertEquals(treeBefore, treeEntries(mods));
        Map<String, byte[]> contentsAfter = fileContents(mods);
        assertEquals(contentsBefore.keySet(), contentsAfter.keySet());
        contentsBefore.forEach((name, bytes) ->
                assertArrayEquals(bytes, contentsAfter.get(name)));
    }

    @Test
    void t88LegacyDisabledModsStillReadsOnlyLegacyConfig() throws IOException {
        Path game = dataDirectory.resolve("t88/game");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        writeProperties(Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(instanceKey, "legacy.jar")));
        SettingsService service = new SettingsService(dataDirectory);
        service.setModDisabledForDirectory(
                game.resolve("mods"), "snapshot-only.jar", true);

        assertEquals(Set.of("legacy.jar"), service.disabledMods(game, "A"));
    }

    @Test
    void t89LegacySetModDisabledKeepsSnapshotRawString() throws IOException {
        Path game = dataDirectory.resolve("t89/game");
        Path mods = game.resolve("mods");
        String snapshotRaw = nonCanonicalSnapshotJson(snapshot(
                ModStateKey.of(mods, "a.jar"), ModEnabledState.DISABLED));
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, snapshotRaw));
        SettingsService service = new SettingsService(dataDirectory);

        service.setModDisabled(game, "A", "legacy.jar", true);

        assertEquals(snapshotRaw, loadStrict().getProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
    }

    @Test
    void t90AccountSettingsArePreserved() throws IOException {
        Path game = dataDirectory.resolve("t90/game");
        Path mods = game.resolve("mods");
        String accountsJson = GSON.toJson(Map.of(
                SettingsCodec.instanceKey(game, "A"), "account-1"));
        writeProperties(Map.of(
                SettingsSchema.DEFAULT_ACCOUNT_KEY, "account-1",
                SettingsSchema.INSTANCE_ACCOUNTS_KEY, accountsJson,
                SettingsSchema.CLIENT_TOKEN_KEY, "token-abc"));

        new SettingsService(dataDirectory).setModDisabledForDirectory(
                mods, "a.jar", true);

        Properties loaded = loadStrict();
        assertEquals("account-1", loaded.getProperty(
                SettingsSchema.DEFAULT_ACCOUNT_KEY));
        assertEquals(accountsJson, loaded.getProperty(
                SettingsSchema.INSTANCE_ACCOUNTS_KEY));
        assertEquals("token-abc", loaded.getProperty(
                SettingsSchema.CLIENT_TOKEN_KEY));
    }

    @Test
    void t91UnrelatedSettingsArePreserved() throws IOException {
        Path mods = dataDirectory.resolve("t91/game/mods");
        writeProperties(Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "6144",
                SettingsSchema.JVM_ARGUMENTS_KEY, "-Xmx4G -Dfoo=bar",
                SettingsSchema.DOWNLOAD_CONCURRENCY_KEY, "4",
                "unknownKey", "keep-me"));

        new SettingsService(dataDirectory).setModDisabledForDirectory(
                mods, "a.jar", true);

        Properties loaded = loadStrict();
        assertEquals("6144", loaded.getProperty(SettingsSchema.MAX_MEMORY_KEY));
        assertEquals("-Xmx4G -Dfoo=bar", loaded.getProperty(
                SettingsSchema.JVM_ARGUMENTS_KEY));
        assertEquals("4", loaded.getProperty(
                SettingsSchema.DOWNLOAD_CONCURRENCY_KEY));
        assertEquals("keep-me", loaded.getProperty("unknownKey"));
    }

    @Test
    void t92UnicodeAndBackslashPathsRoundTripIdentically() throws IOException {
        Path game = dataDirectory.resolve("t92/game");
        Path mods = dataDirectory.resolve("t92/游戏-😀\\反斜杠\\mods");
        String fileName = "模组 中文😀.JAR";
        SettingsService service = new SettingsService(dataDirectory);

        service.setModDisabledForDirectory(mods, fileName, true);

        ModStateSettingsRepository fresh =
                new ModStateSettingsRepository(new SettingsStore(dataDirectory));
        StateInputs inputs = fresh.readStateInputs();
        assertEquals(ModStateSnapshotCodec.Status.VALID, inputs.current().status());
        ModStateSnapshot snapshot = inputs.current().snapshot().orElseThrow();
        assertEquals(ModEnabledState.DISABLED,
                snapshot.find(ModStateKey.of(mods, fileName)).orElseThrow());
        assertEquals(Set.of(fileName), snapshot.statesForDirectory(mods).keySet());
        assertEquals(Set.of(fileName),
                fresh.configuredDisabledModsForDirectory(game, "A", mods));
    }

    private Path settingsFile() {
        return dataDirectory.resolve("settings.properties");
    }

    private SettingsStore store() {
        return new SettingsStore(dataDirectory);
    }

    private ModStateSettingsRepository repository() {
        return new ModStateSettingsRepository(store());
    }

    private SettingsStore customStore(
            SettingsStore.TemporaryFileWriter writer,
            SettingsStore.StrictPublisher publisher,
            SettingsStore.BackupTargetProvider backupTargetProvider
    ) {
        return new SettingsStore(dataDirectory, writer, publisher, backupTargetProvider);
    }

    private StateInputs readStateInputs() throws IOException {
        return repository().readStateInputs();
    }

    private Properties loadStrict() throws IOException {
        return store().loadStrict();
    }

    private ModStateSnapshot currentSnapshot() throws IOException {
        ModStateSnapshotCodec.Decoded decoded = ModStateSnapshotCodec.decode(
                loadStrict().getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertEquals(ModStateSnapshotCodec.Status.VALID, decoded.status());
        return decoded.snapshot().orElseThrow();
    }

    private ModEnabledState explicitState(Path modsDirectory, String fileName)
            throws IOException {
        return currentSnapshot()
                .find(ModStateKey.of(modsDirectory, fileName))
                .orElse(null);
    }

    private static ModStateSnapshot snapshot(
            ModStateKey key,
            ModEnabledState state
    ) {
        return ModStateSnapshot.empty().with(key, state);
    }

    private static String encodeSnapshot(ModStateSnapshot snapshot) {
        return ModStateSnapshotCodec.encode(snapshot);
    }

    private static String encodeHistory(ModStateMigrationHistory history) {
        return ModStateMigrationHistoryCodec.encode(history);
    }

    private static LegacyModEntryKey entry(String instanceKey, String fileName) {
        return new LegacyModEntryKey(instanceKey, fileName);
    }

    private static ModStateMigrationHistory history(LegacyModEntryKey... entries) {
        return ModStateMigrationHistory.of(Set.of(entries));
    }

    private static String legacyJson(String instanceKey, String... files) {
        return GSON.toJson(Map.of(instanceKey, List.of(files)));
    }

    private static String nonCanonicalLegacyJson(String instanceKey, String... files) {
        String canonical = legacyJson(instanceKey, files);
        String nonCanonical = canonical.replace("\":", "\" : ").replace(",\"", ", \"");
        assertNotEquals(canonical, nonCanonical);
        LegacyModStateCodec.Decoded decoded = LegacyModStateCodec.decode(nonCanonical);
        assertEquals(LegacyModStateCodec.Status.VALID, decoded.status());
        assertEquals(
                LegacyModStateCodec.decode(legacyJson(instanceKey, files)).states(),
                decoded.states());
        return nonCanonical;
    }

    private static String nonCanonicalSnapshotJson(ModStateSnapshot snapshot) {
        String canonical = ModStateSnapshotCodec.encode(snapshot);
        String entries = canonical.substring(
                canonical.indexOf('['), canonical.lastIndexOf(']') + 1);
        String nonCanonical = "{ \"entries\" : " + entries + ", \"version\" : 1 }";
        assertNotEquals(canonical, nonCanonical);
        ModStateSnapshotCodec.Decoded decoded = ModStateSnapshotCodec.decode(nonCanonical);
        assertEquals(ModStateSnapshotCodec.Status.VALID, decoded.status());
        assertEquals(snapshot, decoded.snapshot().orElseThrow());
        return nonCanonical;
    }

    private static String nonCanonicalHistoryJson(ModStateMigrationHistory history) {
        String canonical = ModStateMigrationHistoryCodec.encode(history);
        String processed = canonical.substring(
                canonical.indexOf('['), canonical.lastIndexOf(']') + 1);
        String nonCanonical = "{ \"processed\" : " + processed + ", \"version\" : 1 }";
        assertNotEquals(canonical, nonCanonical);
        ModStateMigrationHistoryCodec.Decoded decoded =
                ModStateMigrationHistoryCodec.decode(nonCanonical);
        assertEquals(ModStateMigrationHistoryCodec.Status.VALID, decoded.status());
        assertEquals(history, decoded.history().orElseThrow());
        return nonCanonical;
    }

    private void writeProperties(Map<String, String> values) throws IOException {
        Files.createDirectories(dataDirectory);
        Properties properties = new Properties();
        values.forEach(properties::setProperty);
        try (var output = Files.newOutputStream(settingsFile())) {
            properties.store(output, null);
        }
        Properties loaded = new Properties();
        try (var input = Files.newInputStream(settingsFile())) {
            loaded.load(input);
        }
        assertEquals(properties, loaded);
    }

    private void writeRaw(String content) throws IOException {
        Files.createDirectories(dataDirectory);
        Files.write(settingsFile(), content.getBytes(StandardCharsets.ISO_8859_1));
    }

    private byte[] readSettings() throws IOException {
        return Files.readAllBytes(settingsFile());
    }

    private List<String> directoryEntries() throws IOException {
        if (!Files.exists(dataDirectory)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(dataDirectory)) {
            return entries
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    private List<Path> backupFiles() throws IOException {
        if (!Files.exists(dataDirectory)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(dataDirectory)) {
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

    private List<Path> temporaryFiles() throws IOException {
        if (!Files.exists(dataDirectory)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(dataDirectory)) {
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

    private static Path uuidBackupTarget(Path settingsFile) {
        return settingsFile.resolveSibling(
                "settings.properties.pre-update-" + UUID.randomUUID() + ".bak");
    }

    private void assertRejectedWithoutSideEffects(Executable action)
            throws IOException {
        byte[] before = readSettings();
        List<String> entriesBefore = directoryEntries();
        List<Path> backupsBefore = backupFiles();

        IOException thrown = assertThrows(IOException.class, action);

        assertNotNull(thrown.getMessage());
        assertArrayEquals(before, readSettings());
        assertEquals(entriesBefore, directoryEntries());
        assertEquals(backupsBefore, backupFiles());
        assertTrue(temporaryFiles().isEmpty());
        assertTrue(directoryEntries().stream()
                .noneMatch(name -> name.startsWith("settings.properties.corrupt-")));
    }

    private void assertParameterRejected(
            Path modsDirectory,
            String fileName,
            Class<? extends Throwable> expectedType
    ) throws IOException {
        assertFalse(Files.exists(settingsFile()));

        Throwable thrown = assertThrows(expectedType,
                () -> repository().setModDisabledForDirectory(
                        modsDirectory, fileName, true));

        assertNotNull(thrown);
        assertFalse(Files.exists(settingsFile()));
        assertTrue(backupFiles().isEmpty());
        assertTrue(temporaryFiles().isEmpty());
        if (modsDirectory != null) {
            assertTrue(Files.notExists(modsDirectory));
        }
    }

    private <T> List<T> runConcurrently(Callable<T> first, Callable<T> second)
            throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<T> firstFuture = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return first.call();
            });
            Future<T> secondFuture = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return second.call();
            });
            return List.of(
                    firstFuture.get(10, TimeUnit.SECONDS),
                    secondFuture.get(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private static void createInstance(Path game, String instanceId)
            throws IOException {
        Path version = game.resolve("versions").resolve(instanceId);
        Files.createDirectories(version);
        Files.writeString(
                version.resolve(instanceId + ".json"),
                "{}",
                StandardCharsets.UTF_8);
    }

    private static void writeFile(Path path, String content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content, StandardCharsets.UTF_8);
    }

    private InstanceDetails inspect(
            Path game,
            String instanceId,
            VersionIsolationMode isolationMode
    ) throws IOException {
        SettingsService service = new SettingsService(dataDirectory);
        return InstanceInspector.inspectWithModState(
                game,
                instanceId,
                isolationMode,
                modsDirectory -> service.configuredDisabledModsForDirectory(
                        game, instanceId, modsDirectory));
    }

    private static InstanceMod mod(InstanceDetails details, String fileName) {
        return details.mods().stream()
                .filter(mod -> mod.fileName().equals(fileName))
                .findFirst()
                .orElseThrow();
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
                result.put(root.relativize(path).toString(), Files.readAllBytes(path));
            }
        }
        return result;
    }
}
