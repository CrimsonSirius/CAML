package org.chs.camlauncher.backend.settings;

import com.google.gson.Gson;
import org.chs.camlauncher.backend.instance.content.InstanceDetails;
import org.chs.camlauncher.backend.instance.content.InstanceInspector;
import org.chs.camlauncher.backend.instance.content.InstanceMod;
import org.chs.camlauncher.backend.instance.content.InstanceResourcePack;
import org.chs.camlauncher.backend.instance.content.InstanceSave;
import org.chs.camlauncher.backend.instance.layout.GameDataLayout;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.instance.name.InstanceNameRules;
import org.chs.camlauncher.backend.settings.ModStateMigrationCollector.KnownInstance;
import org.chs.camlauncher.backend.settings.ModStateMigrationCoordinator.Result;
import org.chs.camlauncher.backend.settings.ModStateMigrationCoordinator.Status;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.Outcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstanceModStateReadTest {
    private static final Gson GSON = new Gson();

    @TempDir
    Path temp;

    @Test
    void t38NoneModeReadsGameRootMods() throws IOException {
        Path game = game("t38");
        createInstance(game, "A");
        Path shared = sharedMods(game);
        writeFile(shared.resolve("shared.jar"), "shared");
        writeConfig(null, snapshotJson(snapshotFor(
                shared, "shared.jar", ModEnabledState.DISABLED)), null);

        InstanceDetails details = inspect(game, "A", VersionIsolationMode.NONE);

        assertEquals(game, details.gameDataDirectory());
        assertEquals(shared, details.modsDirectory());
        assertEquals(1, details.modCount());
        assertFalse(mod(details, "shared.jar").enabled());
    }

    @Test
    void t39FullModeReadsVersionModsDirectory() throws IOException {
        Path game = game("t39");
        createInstance(game, "A");
        Path isolated = isolatedMods(game, "A");
        writeFile(isolated.resolve("isolated.jar"), "isolated");
        writeConfig(null, snapshotJson(snapshotFor(
                isolated, "isolated.jar", ModEnabledState.DISABLED)), null);

        InstanceDetails details = inspect(game, "A", VersionIsolationMode.FULL);

        assertEquals(versionDir(game, "A"), details.gameDataDirectory());
        assertEquals(isolated, details.modsDirectory());
        assertEquals(1, details.modCount());
        assertFalse(mod(details, "isolated.jar").enabled());
    }

    @Test
    void t40ModpackForcesFullDirectoryEvenWhenNoneRequested()
            throws IOException {
        Path game = game("t40");
        createInstance(game, "A");
        markModpack(game, "A");
        Path isolated = isolatedMods(game, "A");
        writeFile(isolated.resolve("pack.jar"), "pack");
        writeFile(sharedMods(game).resolve("root.jar"), "root");
        writeConfig(null, snapshotJson(snapshotFor(
                isolated, "pack.jar", ModEnabledState.DISABLED)), null);

        InstanceDetails details = inspect(game, "A", VersionIsolationMode.NONE);

        assertEquals(isolated, details.modsDirectory());
        assertEquals(1, details.modCount());
        assertEquals("pack.jar", details.mods().get(0).fileName());
        assertFalse(details.mods().get(0).enabled());
    }

    @Test
    void t41NoneDisabledAndFullEnabledDoNotPolluteEachOther()
            throws IOException {
        Path game = game("t41");
        createInstance(game, "A");
        Path shared = sharedMods(game);
        Path isolated = isolatedMods(game, "A");
        writeFile(shared.resolve("shared.jar"), "shared");
        writeFile(isolated.resolve("shared.jar"), "isolated");
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(ModStateKey.of(shared, "shared.jar"),
                        ModEnabledState.DISABLED)
                .with(ModStateKey.of(isolated, "shared.jar"),
                        ModEnabledState.ENABLED);
        writeConfig(null, snapshotJson(snapshot), null);

        InstanceDetails none = inspect(game, "A", VersionIsolationMode.NONE);
        InstanceDetails full = inspect(game, "A", VersionIsolationMode.FULL);

        assertFalse(mod(none, "shared.jar").enabled());
        assertTrue(mod(full, "shared.jar").enabled());
    }

    @Test
    void t42FullDisabledAndNoneEnabledDoNotPolluteEachOther()
            throws IOException {
        Path game = game("t42");
        createInstance(game, "A");
        Path shared = sharedMods(game);
        Path isolated = isolatedMods(game, "A");
        writeFile(shared.resolve("shared.jar"), "shared");
        writeFile(isolated.resolve("shared.jar"), "isolated");
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(ModStateKey.of(shared, "shared.jar"),
                        ModEnabledState.ENABLED)
                .with(ModStateKey.of(isolated, "shared.jar"),
                        ModEnabledState.DISABLED);
        writeConfig(null, snapshotJson(snapshot), null);

        InstanceDetails none = inspect(game, "A", VersionIsolationMode.NONE);
        InstanceDetails full = inspect(game, "A", VersionIsolationMode.FULL);

        assertTrue(mod(none, "shared.jar").enabled());
        assertFalse(mod(full, "shared.jar").enabled());
    }

    @Test
    void t43TwoNoneInstancesReadSharedExplicitDisabled() throws IOException {
        Path game = game("t43");
        createInstance(game, "A");
        createInstance(game, "B");
        Path shared = sharedMods(game);
        writeFile(shared.resolve("shared.jar"), "shared");
        writeConfig(null, snapshotJson(snapshotFor(
                shared, "shared.jar", ModEnabledState.DISABLED)), null);

        InstanceDetails first = inspect(game, "A", VersionIsolationMode.NONE);
        InstanceDetails second = inspect(game, "B", VersionIsolationMode.NONE);

        assertFalse(mod(first, "shared.jar").enabled());
        assertFalse(mod(second, "shared.jar").enabled());
    }

    @Test
    void t44TwoNoneInstancesReadSharedExplicitEnabled() throws IOException {
        Path game = game("t44");
        createInstance(game, "A");
        createInstance(game, "B");
        Path shared = sharedMods(game);
        writeFile(shared.resolve("shared.jar"), "shared");
        Map<String, List<String>> legacy = new LinkedHashMap<>();
        legacy.put(key(game, "A"), List.of("shared.jar"));
        legacy.put(key(game, "B"), List.of("shared.jar"));
        writeConfig(
                legacyJson(legacy),
                snapshotJson(snapshotFor(
                        shared, "shared.jar", ModEnabledState.ENABLED)),
                null);

        InstanceDetails first = inspect(game, "A", VersionIsolationMode.NONE);
        InstanceDetails second = inspect(game, "B", VersionIsolationMode.NONE);

        assertTrue(mod(first, "shared.jar").enabled());
        assertTrue(mod(second, "shared.jar").enabled());
    }

    @Test
    void t45TwoFullInstancesKeepSameFileStateIndependent() throws IOException {
        Path game = game("t45");
        createInstance(game, "A");
        createInstance(game, "B");
        Path isolatedA = isolatedMods(game, "A");
        Path isolatedB = isolatedMods(game, "B");
        writeFile(isolatedA.resolve("old.jar"), "a");
        writeFile(isolatedB.resolve("old.jar"), "b");
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(ModStateKey.of(isolatedA, "old.jar"),
                        ModEnabledState.DISABLED)
                .with(ModStateKey.of(isolatedB, "old.jar"),
                        ModEnabledState.ENABLED);
        writeConfig(null, snapshotJson(snapshot), null);

        InstanceDetails first = inspect(game, "A", VersionIsolationMode.FULL);
        InstanceDetails second = inspect(game, "B", VersionIsolationMode.FULL);

        assertFalse(mod(first, "old.jar").enabled());
        assertTrue(mod(second, "old.jar").enabled());
    }

    @Test
    void t46OrdinaryJarWithoutConfigIsEnabled() throws IOException {
        Path game = game("t46");
        createInstance(game, "A");
        writeFile(sharedMods(game).resolve("old.jar"), "old");

        InstanceDetails details = inspect(game, "A", VersionIsolationMode.NONE);

        assertEquals(1, details.modCount());
        assertTrue(mod(details, "old.jar").enabled());
    }

    @Test
    void t47OrdinaryJarWithExplicitDisabledIsDisabled() throws IOException {
        Path game = game("t47");
        createInstance(game, "A");
        Path shared = sharedMods(game);
        writeFile(shared.resolve("old.jar"), "old");
        writeConfig(null, snapshotJson(snapshotFor(
                shared, "old.jar", ModEnabledState.DISABLED)), null);

        InstanceDetails details = inspect(game, "A", VersionIsolationMode.NONE);

        assertFalse(mod(details, "old.jar").enabled());
    }

    @Test
    void t48DisabledSuffixRemainsDisabledEvenWithExplicitEnabled()
            throws IOException {
        Path game = game("t48");
        createInstance(game, "A");
        Path shared = sharedMods(game);
        writeFile(shared.resolve("old.jar.disabled"), "old");
        writeConfig(null, snapshotJson(snapshotFor(
                shared, "old.jar", ModEnabledState.ENABLED)), null);

        InstanceDetails details = inspect(game, "A", VersionIsolationMode.NONE);

        assertFalse(mod(details, "old.jar").enabled());
    }

    @Test
    void t49UppercaseDisabledSuffixRemainsDisabledEvenWithExplicitEnabled()
            throws IOException {
        Path game = game("t49");
        createInstance(game, "A");
        Path shared = sharedMods(game);
        writeFile(shared.resolve("old.jar.DISABLED"), "old");
        writeConfig(null, snapshotJson(snapshotFor(
                shared, "old.jar", ModEnabledState.ENABLED)), null);

        InstanceDetails details = inspect(game, "A", VersionIsolationMode.NONE);

        assertFalse(mod(details, "old.jar").enabled());
    }

    @Test
    void t50UnprocessedLegacyDisabledRecordKeepsJarDisabled() throws IOException {
        Path game = game("t50");
        createInstance(game, "A");
        writeFile(sharedMods(game).resolve("old.jar"), "old");
        writeConfig(
                legacyJson(Map.of(key(game, "A"), List.of("old.jar"))),
                null,
                null);

        InstanceDetails details = inspect(game, "A", VersionIsolationMode.NONE);

        assertFalse(mod(details, "old.jar").enabled());
    }

    @Test
    void t51BothEnabledAndDisabledConflictFilesAreListedWithoutWrites()
            throws IOException {
        Path game = game("t51");
        createInstance(game, "A");
        Path shared = sharedMods(game);
        writeFile(shared.resolve("conflict.jar"), "enabled-content");
        writeFile(shared.resolve("conflict.jar.disabled"), "disabled-content");
        Map<String, byte[]> before = fileContents(shared);

        InstanceDetails details = inspect(game, "A", VersionIsolationMode.NONE);

        assertEquals(2, details.modCount());
        assertEquals(1, details.mods().stream()
                .filter(InstanceMod::enabled).count());
        Map<String, byte[]> after = fileContents(shared);
        assertEquals(before.keySet(), after.keySet());
        for (Map.Entry<String, byte[]> entry : before.entrySet()) {
            assertArrayEquals(entry.getValue(), after.get(entry.getKey()),
                    entry.getKey());
        }
    }

    @Test
    void t52MissingModsDirectoryReturnsEmptyWithoutCreatingIt()
            throws IOException {
        Path game = game("t52");
        createInstance(game, "A");
        assertFalse(Files.exists(sharedMods(game)));

        InstanceDetails details = inspect(game, "A", VersionIsolationMode.NONE);

        assertTrue(details.mods().isEmpty());
        assertFalse(Files.exists(details.modsDirectory()));
        assertFalse(Files.exists(sharedMods(game)));
    }

    @Test
    void t53LookupIsCalledExactlyOnceForMultipleMods() throws IOException {
        Path game = game("t53");
        createInstance(game, "A");
        Path shared = sharedMods(game);
        writeFile(shared.resolve("a.jar"), "a");
        writeFile(shared.resolve("b.jar"), "b");
        writeFile(shared.resolve("c.jar"), "c");
        AtomicInteger calls = new AtomicInteger();
        SettingsService service = new SettingsService(dataDir());

        InstanceDetails details = InstanceInspector.inspectWithModState(
                game, "A", VersionIsolationMode.NONE, modsDirectory -> {
                    calls.incrementAndGet();
                    return service.configuredDisabledModsForDirectory(
                            game, "A", modsDirectory);
                });

        assertEquals(1, calls.get());
        assertEquals(3, details.modCount());
    }

    @Test
    void t54LookupReceivesExactModsDirectoryUsedByDetails() throws IOException {
        Path game = game("t54");
        createInstance(game, "A");
        writeFile(sharedMods(game).resolve("a.jar"), "a");
        AtomicReference<Path> received = new AtomicReference<>();
        SettingsService service = new SettingsService(dataDir());

        InstanceDetails details = InstanceInspector.inspectWithModState(
                game, "A", VersionIsolationMode.NONE, modsDirectory -> {
                    received.set(modsDirectory);
                    return service.configuredDisabledModsForDirectory(
                            game, "A", modsDirectory);
                });

        assertSame(received.get(), details.modsDirectory());
        assertEquals(received.get(), details.modsDirectory());
    }

    @Test
    void t55LookupIOExceptionPropagatesWithoutWrites() throws IOException {
        Path game = game("t55");
        createInstance(game, "A");
        writeFile(sharedMods(game).resolve("a.jar"), "a");
        writeConfig(
                legacyJson(Map.of(key(game, "A"), List.of("a.jar"))),
                null,
                null);
        byte[] configBefore = readSettings();
        List<String> entriesBefore = directoryEntryNames();
        IOException injected = new IOException("lookup-failure");

        IOException failure = assertThrows(IOException.class,
                () -> InstanceInspector.inspectWithModState(
                        game, "A", VersionIsolationMode.NONE, modsDirectory -> {
                            throw injected;
                        }));

        assertSame(injected, failure);
        assertArrayEquals(configBefore, readSettings());
        assertEquals(entriesBefore, directoryEntryNames());
        assertEquals("a", Files.readString(
                sharedMods(game).resolve("a.jar"), StandardCharsets.UTF_8));
    }

    @Test
    void t56LegacyInspectEntryKeepsOriginalBehavior() throws IOException {
        Path game = game("t56");
        createInstance(game, "A");
        Path shared = sharedMods(game);
        writeFile(shared.resolve("a.jar"), "a");
        writeFile(shared.resolve("b.jar.disabled"), "b");
        writeFile(shared.resolve("c.jar"), "c");
        writeConfig(null, snapshotJson(snapshotFor(
                shared, "a.jar", ModEnabledState.ENABLED)), null);

        InstanceDetails details = InstanceInspector.inspect(
                game, "A", VersionIsolationMode.NONE, Set.of("a.jar"));

        assertFalse(mod(details, "a.jar").enabled());
        assertFalse(mod(details, "b.jar").enabled());
        assertTrue(mod(details, "c.jar").enabled());
    }

    @Test
    void t57ResourcePacksAndSavesScanningRemainUnchanged() throws IOException {
        Path game = game("t57");
        createInstance(game, "A");
        writeFile(sharedMods(game).resolve("old.jar"), "old");
        Path resourcePacks = game.resolve("resourcepacks");
        writeResourcePack(resourcePacks.resolve("Vanilla.zip"), 34);
        writeResourcePack(resourcePacks.resolve("Old.zip.disabled"), 15);
        Path save = game.resolve("saves").resolve("world");
        writeFile(save.resolve("level.dat"), "level");
        writeFile(save.resolve("levelname.txt"), "Village Test");
        Set<String> disabled = Set.of("old.jar");

        InstanceDetails oldDetails = InstanceInspector.inspect(
                game, "A", VersionIsolationMode.NONE, disabled);
        InstanceDetails newDetails = InstanceInspector.inspectWithModState(
                game, "A", VersionIsolationMode.NONE, ignored -> disabled);

        assertEquals(oldDetails.resourcePacksDirectory(),
                newDetails.resourcePacksDirectory());
        assertEquals(oldDetails.resourcePacks(), newDetails.resourcePacks());
        assertEquals(oldDetails.savesDirectory(), newDetails.savesDirectory());
        assertEquals(oldDetails.saves(), newDetails.saves());

        assertEquals(resourcePacks, newDetails.resourcePacksDirectory());
        assertTrue(Files.isDirectory(newDetails.resourcePacksDirectory()));
        assertTrue(Files.isRegularFile(resourcePacks.resolve("Vanilla.zip")));
        assertTrue(Files.isRegularFile(resourcePacks.resolve("Old.zip.disabled")));
        assertEquals(2, newDetails.resourcePacks().size());
        InstanceResourcePack vanilla = resourcePack(newDetails, "Vanilla.zip");
        assertEquals("34", vanilla.version());
        assertTrue(vanilla.enabled());
        InstanceResourcePack old = resourcePack(newDetails, "Old.zip");
        assertEquals("15", old.version());
        assertFalse(old.enabled());

        assertEquals(game.resolve("saves"), newDetails.savesDirectory());
        assertTrue(Files.isDirectory(newDetails.savesDirectory()));
        assertTrue(Files.isDirectory(save));
        assertTrue(Files.isRegularFile(save.resolve("level.dat")));
        assertEquals(1, newDetails.saves().size());
        InstanceSave world = newDetails.saves().get(0);
        assertEquals("world", world.folderName());
        assertEquals("Village Test", world.displayName());
    }

    @Test
    void t58AfterRealNoneMigrationFullModeIsNotPolluted() throws IOException {
        Path game = game("t58");
        createInstance(game, "A");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        writeConfig(
                legacyJson(Map.of(key(game, "A"), List.of("old.jar"))),
                null,
                null);
        assertEquals(Status.WRITTEN, migrate(game, "A").status());
        writeFile(isolatedMods(game, "A").resolve("old.jar"), "enabled");

        InstanceDetails details = inspect(game, "A", VersionIsolationMode.FULL);

        assertEquals(isolatedMods(game, "A"), details.modsDirectory());
        assertEquals(1, details.modCount());
        assertTrue(mod(details, "old.jar").enabled());
    }

    @Test
    void t59AfterRealFullMigrationNoneModeIsNotPolluted() throws IOException {
        Path game = game("t59");
        createInstance(game, "A");
        writeFile(isolatedMods(game, "A").resolve("old.jar.disabled"), "disabled");
        writeConfig(
                legacyJson(Map.of(key(game, "A"), List.of("old.jar"))),
                null,
                null);
        assertEquals(Status.WRITTEN, migrate(game, "A").status());
        writeFile(sharedMods(game).resolve("old.jar"), "enabled");

        InstanceDetails details = inspect(game, "A", VersionIsolationMode.NONE);

        assertEquals(sharedMods(game), details.modsDirectory());
        assertEquals(1, details.modCount());
        assertTrue(mod(details, "old.jar").enabled());
    }

    @Test
    void t60ProcessedHistoryDoesNotReactivateOldRecordAfterStateRemoval()
            throws IOException {
        Path game = game("t60");
        createInstance(game, "A");
        Path disabledFile = sharedMods(game).resolve("old.jar.disabled");
        writeFile(disabledFile, "disabled");
        writeConfig(
                legacyJson(Map.of(key(game, "A"), List.of("old.jar"))),
                null,
                null);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(
                new SettingsStore(dataDir()));
        assertEquals(Status.WRITTEN, new ModStateMigrationCoordinator(repository)
                .migrate(List.of(new KnownInstance(game, "A"))).status());
        ModStateSettingsRepository.StateInputs inputs = repository.readStateInputs();
        assertEquals(ModStateSettingsRepository.CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(
                        inputs, ModStateSnapshot.empty()));
        Files.delete(disabledFile);
        writeFile(sharedMods(game).resolve("old.jar"), "enabled");

        InstanceDetails details = inspect(game, "A", VersionIsolationMode.NONE);

        assertEquals(1, details.modCount());
        assertTrue(mod(details, "old.jar").enabled());
    }

    @Test
    void t61DeferredEnabledCandidateKeepsLegacyDisabledCompatibility()
            throws IOException {
        Path game = game("t61");
        createInstance(game, "A");
        Path modsDirectory = sharedMods(game);
        writeFile(modsDirectory.resolve("old.jar"), "enabled");
        String instanceKey = key(game, "A");
        writeConfig(
                legacyJson(Map.of(instanceKey, List.of("old.jar"))),
                null,
                null);

        Result migration = migrate(game, "A");
        assertEquals(Status.UNCHANGED, migration.status());
        assertTrue(migration.hasDeferred());
        assertEquals(1, migration.deferred().size());
        ModStateMigrationPlanner.Decision deferred = migration.deferred().get(0);
        assertEquals(Outcome.CANDIDATE_ENABLED_FILE, deferred.outcome());
        assertEquals(instanceKey, deferred.legacyInstanceKey());
        assertEquals("old.jar", deferred.legacyFileName());
        ModStateKey target = ModStateKey.of(modsDirectory, "old.jar");
        assertEquals(Optional.of(target), deferred.target());
        assertEquals(modsDirectory, deferred.target().orElseThrow().modsDirectory());
        assertEquals("old.jar", deferred.target().orElseThrow().baseFileName());
        assertTrue(migration.writtenKeys().isEmpty());
        assertTrue(migration.recordedEntries().isEmpty());
        assertNull(property(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertNull(property(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertEquals(ModStateSnapshotCodec.Status.ABSENT,
                ModStateSnapshotCodec.decode(
                        property(SettingsSchema.MOD_STATE_SNAPSHOT_KEY)).status());
        assertEquals(ModStateMigrationHistoryCodec.Status.ABSENT,
                ModStateMigrationHistoryCodec.decode(
                        property(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY)).status());

        InstanceDetails details = inspect(game, "A", VersionIsolationMode.NONE);

        assertEquals(1, details.modCount());
        assertFalse(mod(details, "old.jar").enabled());
    }

    @Test
    void t62RepeatedReadsAfterMigrationCreateNoBackupOrRawChanges()
            throws IOException {
        Path game = game("t62");
        createInstance(game, "A");
        writeFile(sharedMods(game).resolve("old.jar.disabled"), "disabled");
        writeConfig(
                legacyJson(Map.of(key(game, "A"), List.of("old.jar"))),
                null,
                null);
        assertEquals(Status.WRITTEN, migrate(game, "A").status());
        String snapshotRaw = property(SettingsSchema.MOD_STATE_SNAPSHOT_KEY);
        String historyRaw = property(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY);
        byte[] configBefore = readSettings();
        int backupsBefore = backupFiles().size();

        for (int index = 0; index < 3; index++) {
            InstanceDetails details = inspect(
                    game, "A", VersionIsolationMode.NONE);
            assertEquals(1, details.modCount());
            assertFalse(mod(details, "old.jar").enabled());
        }

        assertEquals(snapshotRaw,
                property(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertEquals(historyRaw,
                property(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertArrayEquals(configBefore, readSettings());
        assertEquals(backupsBefore, backupFiles().size());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t63ChangingModpackMarkerInsideLookupDoesNotReResolveDirectory()
            throws IOException {
        Path game = game("t63");
        createInstance(game, "A");
        Path shared = sharedMods(game);
        Path isolated = isolatedMods(game, "A");
        writeFile(shared.resolve("shared.jar"), "shared");
        writeFile(isolated.resolve("isolated.jar"), "isolated");
        SettingsService service = new SettingsService(dataDir());

        InstanceDetails details = InstanceInspector.inspectWithModState(
                game, "A", VersionIsolationMode.NONE, modsDirectory -> {
                    Files.writeString(
                            versionDir(game, "A").resolve(
                                    GameDataLayout.MODPACK_MARKER_FILE),
                            "{}",
                            StandardCharsets.UTF_8);
                    return service.configuredDisabledModsForDirectory(
                            game, "A", modsDirectory);
                });

        assertEquals(shared, details.modsDirectory());
        assertEquals(1, details.modCount());
        assertEquals("shared.jar", details.mods().get(0).fileName());
    }

    @Test
    void t64ReadsLeaveAllTestModFilesAndTreeUnchanged() throws IOException {
        Path game = game("t64");
        createInstance(game, "A");
        Path shared = sharedMods(game);
        Path isolated = isolatedMods(game, "A");
        writeFile(shared.resolve("a.jar"), "a");
        writeFile(shared.resolve("b.jar.disabled"), "b");
        writeFile(isolated.resolve("c.jar"), "c");
        writeConfig(null, snapshotJson(snapshotFor(
                shared, "a.jar", ModEnabledState.DISABLED)), null);
        List<String> treeBefore = treeEntries(game);
        Map<String, byte[]> filesBefore = fileContents(game);
        byte[] configBefore = readSettings();

        inspect(game, "A", VersionIsolationMode.NONE);
        inspect(game, "A", VersionIsolationMode.FULL);

        assertEquals(treeBefore, treeEntries(game));
        Map<String, byte[]> filesAfter = fileContents(game);
        assertEquals(filesBefore.keySet(), filesAfter.keySet());
        for (Map.Entry<String, byte[]> entry : filesBefore.entrySet()) {
            assertArrayEquals(entry.getValue(), filesAfter.get(entry.getKey()),
                    entry.getKey());
        }
        assertArrayEquals(configBefore, readSettings());
    }

    @Test
    void t65NormalizedInstanceIdMatchesStandardInput() throws IOException {
        Path game = game("t65");
        createInstance(game, "A");
        Path modsDirectory = sharedMods(game);
        writeFile(modsDirectory.resolve("old.jar"), "old");
        String instanceKey = key(game, "A");
        writeConfig(
                legacyJson(Map.of(instanceKey, List.of("old.jar"))),
                null,
                null);

        String normalized = InstanceNameRules.validate(" A ");
        assertEquals("A", normalized);
        assertEquals(InstanceId.of("A"), InstanceId.of(" A "));
        SettingsService service = new SettingsService(dataDir());
        assertTrue(service.configuredDisabledModsForDirectory(
                game, " A ", modsDirectory).isEmpty());

        InstanceDetails standard = inspect(game, "A", VersionIsolationMode.NONE);
        InstanceDetails fromSpaced = InstanceInspector.inspectWithModState(
                game, normalized, VersionIsolationMode.NONE,
                mods -> service.configuredDisabledModsForDirectory(
                        game, normalized, mods));

        assertEquals(standard.instanceId(), fromSpaced.instanceId());
        assertEquals("A", fromSpaced.instanceId());
        assertEquals(standard.modsDirectory(), fromSpaced.modsDirectory());
        assertEquals(modsDirectory, fromSpaced.modsDirectory());
        assertEquals(1, standard.modCount());
        assertEquals(1, fromSpaced.modCount());
        assertFalse(mod(standard, "old.jar").enabled());
        assertFalse(mod(fromSpaced, "old.jar").enabled());
    }

    @Test
    void t66MissingModsDirectoryStillRequiresStrictLookup() throws IOException {
        Path game = game("t66");
        createInstance(game, "A");
        assertFalse(Files.exists(sharedMods(game)));
        assertFalse(Files.exists(dataDir()));
        IOException injected = new IOException("missing-directory-lookup-failure");

        IOException failure = assertThrows(IOException.class,
                () -> InstanceInspector.inspectWithModState(
                        game, "A", VersionIsolationMode.NONE, modsDirectory -> {
                            assertEquals(sharedMods(game), modsDirectory);
                            assertFalse(Files.exists(modsDirectory));
                            throw injected;
                        }));

        assertSame(injected, failure);
        assertFalse(Files.exists(sharedMods(game)));
        assertFalse(Files.exists(dataDir()));
        assertFalse(Files.exists(settingsFile()));
    }

    private InstanceDetails inspect(
            Path game,
            String instanceId,
            VersionIsolationMode isolationMode
    ) throws IOException {
        SettingsService service = new SettingsService(dataDir());
        return InstanceInspector.inspectWithModState(
                game,
                instanceId,
                isolationMode,
                modsDirectory -> service.configuredDisabledModsForDirectory(
                        game, instanceId, modsDirectory));
    }

    private Result migrate(Path game, String instanceId) throws IOException {
        return new ModStateMigrationCoordinator(
                new ModStateSettingsRepository(new SettingsStore(dataDir())))
                .migrate(List.of(new KnownInstance(game, instanceId)));
    }

    private static InstanceMod mod(InstanceDetails details, String fileName) {
        return details.mods().stream()
                .filter(mod -> mod.fileName().equals(fileName))
                .findFirst()
                .orElseThrow();
    }

    private static InstanceResourcePack resourcePack(InstanceDetails details,
                                                     String fileName) {
        return details.resourcePacks().stream()
                .filter(pack -> pack.fileName().equals(fileName))
                .findFirst()
                .orElseThrow();
    }

    private Path dataDir() {
        return temp.resolve("data");
    }

    private Path settingsFile() {
        return dataDir().resolve("settings.properties");
    }

    private Path game(String name) {
        return temp.resolve(name).toAbsolutePath().normalize();
    }

    private static Path versionDir(Path game, String instanceId) {
        return game.resolve("versions").resolve(instanceId);
    }

    private static Path sharedMods(Path game) {
        return game.resolve("mods");
    }

    private static Path isolatedMods(Path game, String instanceId) {
        return versionDir(game, instanceId).resolve("mods");
    }

    private static void createInstance(Path game, String instanceId)
            throws IOException {
        Path version = versionDir(game, instanceId);
        Files.createDirectories(version);
        Files.writeString(
                version.resolve(instanceId + ".json"), "{}", StandardCharsets.UTF_8);
    }

    private static void markModpack(Path game, String instanceId)
            throws IOException {
        writeFile(
                versionDir(game, instanceId).resolve(
                        GameDataLayout.MODPACK_MARKER_FILE),
                "{}");
    }

    private static void writeFile(Path path, String content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content, StandardCharsets.UTF_8);
    }

    private static void writeResourcePack(Path path, int packFormat)
            throws IOException {
        Files.createDirectories(path.getParent());
        try (ZipOutputStream output = new ZipOutputStream(
                Files.newOutputStream(path))) {
            output.putNextEntry(new ZipEntry("pack.mcmeta"));
            output.write(("{\"pack\":{\"pack_format\":" + packFormat + "}}")
                    .getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
    }

    private static String key(Path game, String instanceId) {
        return SettingsCodec.instanceKey(game, instanceId);
    }

    private void writeConfig(String legacyRaw, String currentRaw, String historyRaw)
            throws IOException {
        Map<String, String> values = new LinkedHashMap<>();
        if (legacyRaw != null) {
            values.put(SettingsSchema.DISABLED_MODS_KEY, legacyRaw);
        }
        if (currentRaw != null) {
            values.put(SettingsSchema.MOD_STATE_SNAPSHOT_KEY, currentRaw);
        }
        if (historyRaw != null) {
            values.put(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, historyRaw);
        }
        Files.createDirectories(dataDir());
        Properties properties = new Properties();
        values.forEach(properties::setProperty);
        try (OutputStream output = Files.newOutputStream(settingsFile())) {
            properties.store(output, null);
        }
        Properties loaded = new Properties();
        try (InputStream input = Files.newInputStream(settingsFile())) {
            loaded.load(input);
        }
        assertEquals(properties, loaded);
    }

    private static String legacyJson(Map<String, List<String>> states) {
        return GSON.toJson(states);
    }

    private static String snapshotJson(ModStateSnapshot snapshot) {
        return ModStateSnapshotCodec.encode(snapshot);
    }

    private static ModStateSnapshot snapshotFor(
            Path modsDirectory,
            String fileName,
            ModEnabledState state
    ) {
        return ModStateSnapshot.empty().with(
                ModStateKey.of(modsDirectory, fileName), state);
    }

    private byte[] readSettings() throws IOException {
        return Files.readAllBytes(settingsFile());
    }

    private String property(String name) throws IOException {
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(settingsFile())) {
            properties.load(input);
        }
        return properties.getProperty(name);
    }

    private List<String> directoryEntryNames() throws IOException {
        if (!Files.exists(dataDir())) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(dataDir())) {
            return entries.map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    private List<Path> backupFiles() throws IOException {
        return matchingFiles(name ->
                name.startsWith("settings.properties.pre-update-")
                        && name.endsWith(".bak"));
    }

    private List<Path> temporaryFiles() throws IOException {
        return matchingFiles(name ->
                name.startsWith(".caml-settings-")
                        || name.startsWith(".caml-atomic-"));
    }

    private List<Path> matchingFiles(java.util.function.Predicate<String> filter)
            throws IOException {
        if (!Files.exists(dataDir())) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(dataDir())) {
            return entries
                    .filter(path -> filter.test(path.getFileName().toString()))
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
}
