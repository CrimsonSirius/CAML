package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.settings.ModStateSettingsRepository.CommitResult;
import org.chs.camlauncher.backend.settings.ModStateSettingsRepository.StateInputs;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModStatePersistenceTest {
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
    void t01MissingFileReadsBothAbsentWithoutCreatingFile() throws IOException {
        StateInputs inputs = repository().readStateInputs();

        assertNull(inputs.legacyRaw());
        assertNull(inputs.currentRaw());
        assertEquals(LegacyModStateCodec.Status.ABSENT, inputs.legacy().status());
        assertEquals(ModStateSnapshotCodec.Status.ABSENT, inputs.current().status());
        assertFalse(Files.exists(settingsFile(dataDirectory)));
        assertTrue(directoryEntries(dataDirectory).isEmpty());
    }

    @Test
    void t02ExistingConfigWithoutModKeysReadsBothAbsent() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=8192\n");
        byte[] before = readSettings(dataDirectory);

        StateInputs inputs = repository().readStateInputs();

        assertNull(inputs.legacyRaw());
        assertNull(inputs.currentRaw());
        assertEquals(LegacyModStateCodec.Status.ABSENT, inputs.legacy().status());
        assertEquals(ModStateSnapshotCodec.Status.ABSENT, inputs.current().status());
        assertEquals("8192", storeAt(dataDirectory).loadStrict().getProperty("maxMemoryMb"));
        assertArrayEquals(before, readSettings(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
    }

    @Test
    void t03OnlyValidLegacyDisabledModsIsRead() throws IOException {
        Path game = dataDirectory.resolve("t03/game");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        String legacyRaw = legacyJson(instanceKey, "old.jar");
        writeRaw(dataDirectory, SettingsSchema.DISABLED_MODS_KEY + "=" + legacyRaw + "\n");

        StateInputs inputs = repository().readStateInputs();

        assertEquals(legacyRaw, inputs.legacyRaw());
        assertNull(inputs.currentRaw());
        assertEquals(LegacyModStateCodec.Status.VALID, inputs.legacy().status());
        assertEquals(ModStateSnapshotCodec.Status.ABSENT, inputs.current().status());
        assertEquals(Set.of("old.jar"), repository().disabledMods(game, "A"));
    }

    @Test
    void t04OnlyValidSnapshotIsRead() throws IOException {
        ModStateSnapshot next = snapshot(
                ModStateKey.of(dataDirectory.resolve("t04/mods"), "old.jar"),
                ModEnabledState.ENABLED);
        String encoded = ModStateSnapshotCodec.encode(next);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, encoded));

        StateInputs inputs = repository().readStateInputs();

        assertNull(inputs.legacyRaw());
        assertEquals(encoded, inputs.currentRaw());
        assertEquals(LegacyModStateCodec.Status.ABSENT, inputs.legacy().status());
        assertEquals(ModStateSnapshotCodec.Status.VALID, inputs.current().status());
        assertEquals(next, inputs.current().snapshot().orElseThrow());
    }

    @Test
    void t05BothValidLegacyAndSnapshotAreRead() throws IOException {
        Path game = dataDirectory.resolve("t05/game");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        String legacyRaw = legacyJson(instanceKey, "old.jar");
        ModStateSnapshot next = snapshot(
                ModStateKey.of(dataDirectory.resolve("t05/mods"), "old.jar"),
                ModEnabledState.DISABLED);
        String encoded = ModStateSnapshotCodec.encode(next);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyRaw,
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, encoded));

        StateInputs inputs = repository().readStateInputs();

        assertEquals(legacyRaw, inputs.legacyRaw());
        assertEquals(encoded, inputs.currentRaw());
        assertEquals(LegacyModStateCodec.Status.VALID, inputs.legacy().status());
        assertEquals(ModStateSnapshotCodec.Status.VALID, inputs.current().status());
        assertEquals(next, inputs.current().snapshot().orElseThrow());
    }

    @Test
    void t06EmptyAndBlankLegacyValuesArePreservedAndInvalid() throws IOException {
        writeRaw(dataDirectory, SettingsSchema.DISABLED_MODS_KEY + "=\n");
        StateInputs empty = repository().readStateInputs();
        assertEquals("", empty.legacyRaw());
        assertEquals(LegacyModStateCodec.Status.INVALID, empty.legacy().status());

        writeRaw(dataDirectory, SettingsSchema.DISABLED_MODS_KEY + "=\\ \\ \\ \n");
        StateInputs blank = repository().readStateInputs();
        assertEquals("   ", blank.legacyRaw());
        assertEquals(LegacyModStateCodec.Status.INVALID, blank.legacy().status());
    }

    @Test
    void t07EmptyAndBlankSnapshotValuesArePreservedAndInvalid() throws IOException {
        writeRaw(dataDirectory, SettingsSchema.MOD_STATE_SNAPSHOT_KEY + "=\n");
        StateInputs empty = repository().readStateInputs();
        assertEquals("", empty.currentRaw());
        assertEquals(ModStateSnapshotCodec.Status.INVALID, empty.current().status());

        writeRaw(dataDirectory, SettingsSchema.MOD_STATE_SNAPSHOT_KEY + "=\\ \\ \\ \n");
        StateInputs blank = repository().readStateInputs();
        assertEquals("   ", blank.currentRaw());
        assertEquals(ModStateSnapshotCodec.Status.INVALID, blank.current().status());
    }

    @Test
    void t08PartialLegacyStateIsReported() throws IOException {
        String legacyRaw = "{\"bad\":null,\"good\":[\"old.jar\"]}";
        writeRaw(dataDirectory, SettingsSchema.DISABLED_MODS_KEY + "=" + legacyRaw + "\n");

        StateInputs inputs = repository().readStateInputs();

        assertEquals(legacyRaw, inputs.legacyRaw());
        assertEquals(LegacyModStateCodec.Status.PARTIAL, inputs.legacy().status());
    }

    @Test
    void t09InvalidLegacyStateIsReported() throws IOException {
        String legacyRaw = "{not-json";
        writeRaw(dataDirectory, SettingsSchema.DISABLED_MODS_KEY + "=" + legacyRaw + "\n");

        StateInputs inputs = repository().readStateInputs();

        assertEquals(legacyRaw, inputs.legacyRaw());
        assertEquals(LegacyModStateCodec.Status.INVALID, inputs.legacy().status());
    }

    @Test
    void t10InvalidSnapshotStateIsReported() throws IOException {
        String currentRaw = "{\"version\":1,\"entries\":\"bad\"}";
        writeRaw(dataDirectory,
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY + "=" + currentRaw + "\n");

        StateInputs inputs = repository().readStateInputs();

        assertEquals(currentRaw, inputs.currentRaw());
        assertEquals(ModStateSnapshotCodec.Status.INVALID, inputs.current().status());
    }

    @Test
    void t11UnsupportedSnapshotVersionIsReported() throws IOException {
        String currentRaw = "{\"version\":2,\"entries\":[]}";
        writeRaw(dataDirectory,
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY + "=" + currentRaw + "\n");

        StateInputs inputs = repository().readStateInputs();

        assertEquals(currentRaw, inputs.currentRaw());
        assertEquals(ModStateSnapshotCodec.Status.UNSUPPORTED_VERSION,
                inputs.current().status());
    }

    @Test
    void t12DuplicateBusinessPropertyIsRejected() throws IOException {
        for (String content : List.of(
                "disabledMods=bad\ndisabledMods={}\n",
                "modStateSnapshot={}\nmodStateSnapshot={}\n")) {
            writeRaw(dataDirectory, content);
            byte[] before = readSettings(dataDirectory);
            assertThrows(IOException.class, () -> repository().readStateInputs());
            assertArrayEquals(before, readSettings(dataDirectory));
        }
    }

    @Test
    void t13DuplicateUnrelatedPropertyIsRejected() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\nmaxMemoryMb=8192\n");
        byte[] before = readSettings(dataDirectory);

        assertThrows(IOException.class, () -> repository().readStateInputs());

        assertArrayEquals(before, readSettings(dataDirectory));
    }

    @Test
    void t14InvalidUnicodeEscapeFailsWithoutQuarantine() throws IOException {
        writeRaw(dataDirectory, "disabledMods=\\uZZZZ\n");
        byte[] before = readSettings(dataDirectory);

        assertThrows(IOException.class, () -> repository().readStateInputs());

        assertArrayEquals(before, readSettings(dataDirectory));
        assertEquals(List.of("settings.properties"), directoryEntries(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t15OriginalRawPropertyStringsArePreserved() throws IOException {
        Path game = dataDirectory.resolve("t15/game");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        String legacyRaw = "{\"" + instanceKey + "\" : [ \"old.jar\" ] }";
        ModStateSnapshot next = snapshot(
                ModStateKey.of(dataDirectory.resolve("t15/mods"), "old.jar"),
                ModEnabledState.ENABLED);
        String currentRaw = nonCanonicalJson(next);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyRaw,
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, currentRaw));

        StateInputs inputs = repository().readStateInputs();

        assertEquals(legacyRaw, inputs.legacyRaw());
        assertEquals(currentRaw, inputs.currentRaw());
        assertEquals(LegacyModStateCodec.Status.VALID, inputs.legacy().status());
        assertEquals(ModStateSnapshotCodec.Status.VALID, inputs.current().status());
        assertEquals(next, inputs.current().snapshot().orElseThrow());
    }

    @Test
    void t16FirstNonEmptySnapshotCreatesConfigWithoutFalseBackup() throws IOException {
        ModStateSettingsRepository repository = repository();
        StateInputs expected = repository.readStateInputs();
        ModStateSnapshot next = snapshot(
                ModStateKey.of(dataDirectory.resolve("t16/mods"), "a.jar"),
                ModEnabledState.ENABLED);

        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(expected, next));

        assertTrue(Files.isRegularFile(settingsFile(dataDirectory)));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
        assertEquals(next, repository().readStateInputs()
                .current().snapshot().orElseThrow());
    }

    @Test
    void t17ExistingConfigCreatesExactRawBackup() throws IOException {
        writeRaw(dataDirectory,
                "# original comment\nmaxMemoryMb=8192\njvmArguments=-Xmx2G\n");
        byte[] before = readSettings(dataDirectory);
        ModStateSettingsRepository repository = repository();
        StateInputs expected = repository.readStateInputs();
        ModStateSnapshot next = snapshot(
                ModStateKey.of(dataDirectory.resolve("t17/mods"), "a.jar"),
                ModEnabledState.ENABLED);

        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(expected, next));

        List<Path> backups = backupFiles(dataDirectory);
        assertEquals(1, backups.size());
        assertArrayEquals(before, Files.readAllBytes(backups.get(0)));
        Properties loaded = storeAt(dataDirectory).loadStrict();
        assertEquals("8192", loaded.getProperty("maxMemoryMb"));
        assertEquals("-Xmx2G", loaded.getProperty("jvmArguments"));
        assertEquals(next, repository().readStateInputs()
                .current().snapshot().orElseThrow());
    }

    @Test
    void t18ExplicitEnabledStateRoundTrips() throws IOException {
        ModStateKey key = ModStateKey.of(dataDirectory.resolve("t18/mods"), "a.jar");
        ModStateSnapshot next = snapshot(key, ModEnabledState.ENABLED);
        ModStateSettingsRepository repository = repository();

        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(repository.readStateInputs(), next));

        ModStateSnapshot reloaded = repository().readStateInputs()
                .current().snapshot().orElseThrow();
        assertEquals(ModEnabledState.ENABLED, reloaded.states().get(key));
    }

    @Test
    void t19ExplicitDisabledStateRoundTrips() throws IOException {
        ModStateKey key = ModStateKey.of(dataDirectory.resolve("t19/mods"), "a.jar");
        ModStateSnapshot next = snapshot(key, ModEnabledState.DISABLED);
        ModStateSettingsRepository repository = repository();

        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(repository.readStateInputs(), next));

        ModStateSnapshot reloaded = repository().readStateInputs()
                .current().snapshot().orElseThrow();
        assertEquals(ModEnabledState.DISABLED, reloaded.states().get(key));
    }

    @Test
    void t20MultipleStatesInSameDirectoryRoundTrip() throws IOException {
        Path mods = dataDirectory.resolve("t20/mods");
        ModStateSnapshot next = ModStateSnapshot.empty()
                .with(ModStateKey.of(mods, "a.jar"), ModEnabledState.ENABLED)
                .with(ModStateKey.of(mods, "b.jar"), ModEnabledState.DISABLED);
        ModStateSettingsRepository repository = repository();

        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(repository.readStateInputs(), next));

        assertEquals(next, repository().readStateInputs()
                .current().snapshot().orElseThrow());
    }

    @Test
    void t21SameFileNameInDifferentDirectoriesRoundTrips() throws IOException {
        ModStateSnapshot next = ModStateSnapshot.empty()
                .with(ModStateKey.of(dataDirectory.resolve("t21/a/mods"), "same.jar"),
                        ModEnabledState.ENABLED)
                .with(ModStateKey.of(dataDirectory.resolve("t21/b/mods"), "same.jar"),
                        ModEnabledState.DISABLED);
        ModStateSettingsRepository repository = repository();

        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(repository.readStateInputs(), next));

        assertEquals(next, repository().readStateInputs()
                .current().snapshot().orElseThrow());
    }

    @Test
    void t22EquivalentDirectorySpellingsMapToOneStateKey() throws IOException {
        Path mods = dataDirectory.resolve("t22/mods");
        ModStateKey first = ModStateKey.of(mods, "same.jar");
        ModStateKey equivalent = ModStateKey.of(
                mods.resolve("sub").resolve(".."), "same.jar");
        assertEquals(first, equivalent);
        ModStateSnapshot next = ModStateSnapshot.empty()
                .with(first, ModEnabledState.ENABLED)
                .with(equivalent, ModEnabledState.DISABLED);
        assertEquals(1, next.size());
        ModStateSettingsRepository repository = repository();

        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(repository.readStateInputs(), next));

        ModStateSnapshot reloaded = repository().readStateInputs()
                .current().snapshot().orElseThrow();
        assertEquals(1, reloaded.size());
        assertEquals(ModEnabledState.DISABLED, reloaded.states().get(first));
    }

    @Test
    void t23NonEmptySnapshotCanBeReplacedByValidEmptySnapshot() throws IOException {
        ModStateSettingsRepository repository = repository();
        ModStateSnapshot nonEmpty = snapshot(
                ModStateKey.of(dataDirectory.resolve("t23/mods"), "a.jar"),
                ModEnabledState.ENABLED);
        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(
                        repository.readStateInputs(), nonEmpty));

        StateInputs expected = repository.readStateInputs();
        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(
                        expected, ModStateSnapshot.empty()));

        StateInputs reloaded = repository().readStateInputs();
        assertEquals(ModStateSnapshotCodec.Status.VALID, reloaded.current().status());
        assertTrue(reloaded.current().snapshot().orElseThrow().isEmpty());
        assertNotNull(reloaded.currentRaw());
        assertTrue(reloaded.currentRaw().contains("\"entries\":[]"));
    }

    @Test
    void t24LegacyDisabledModsStringIsPreserved() throws IOException {
        Path game = dataDirectory.resolve("t24/game");
        String legacyRaw = legacyJson(SettingsCodec.instanceKey(game, "A"), "old.jar");
        writeRaw(dataDirectory, SettingsSchema.DISABLED_MODS_KEY + "=" + legacyRaw + "\n");
        ModStateSettingsRepository repository = repository();
        ModStateSnapshot next = snapshot(
                ModStateKey.of(dataDirectory.resolve("t24/mods"), "new.jar"),
                ModEnabledState.ENABLED);

        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(repository.readStateInputs(), next));

        assertEquals(legacyRaw,
                storeAt(dataDirectory).loadStrict().getProperty(SettingsSchema.DISABLED_MODS_KEY));
    }

    @Test
    void t25AccountPropertiesArePreserved() throws IOException {
        Path game = dataDirectory.resolve("t25/game");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        writeRaw(dataDirectory,
                "instanceAccounts={\"" + instanceKey + "\":\"account-123\"}\n"
                        + "defaultAccountId=account-123\n"
                        + "clientToken=token-abc\n"
                        + "authlibInjectorPath=/opt/injector.jar\n");
        Properties before = storeAt(dataDirectory).loadStrict();
        ModStateSettingsRepository repository = repository();
        ModStateSnapshot next = snapshot(
                ModStateKey.of(dataDirectory.resolve("t25/mods"), "a.jar"),
                ModEnabledState.ENABLED);

        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(repository.readStateInputs(), next));

        Properties after = storeAt(dataDirectory).loadStrict();
        for (String key : List.of(
                "instanceAccounts", "defaultAccountId", "clientToken", "authlibInjectorPath")) {
            assertEquals(before.getProperty(key), after.getProperty(key), key);
        }
    }

    @Test
    void t26DownloadMemoryAndUnknownPropertiesArePreserved() throws IOException {
        writeRaw(dataDirectory,
                "downloadConcurrency=32\nmaxMemoryMb=8192\nunknownKey=keepMe\n"
                        + "downloadSource=OFFICIAL\n");
        Properties before = storeAt(dataDirectory).loadStrict();
        ModStateSettingsRepository repository = repository();
        ModStateSnapshot next = snapshot(
                ModStateKey.of(dataDirectory.resolve("t26/mods"), "a.jar"),
                ModEnabledState.ENABLED);

        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(repository.readStateInputs(), next));

        Properties after = storeAt(dataDirectory).loadStrict();
        for (String key : List.of(
                "downloadConcurrency", "maxMemoryMb", "unknownKey", "downloadSource")) {
            assertEquals(before.getProperty(key), after.getProperty(key), key);
        }
    }

    @Test
    void t27BackupPreservesCommentsUnicodeEscapesAndMixedLineEndings() throws IOException {
        writeRaw(dataDirectory,
                "# comment\r\njvmArguments=-Dgreeting=\\u4e2d\\u6587 -Dx=a\\:b\n"
                        + "unknown=keep\r\n");
        byte[] before = readSettings(dataDirectory);
        ModStateSettingsRepository repository = repository();
        ModStateSnapshot next = snapshot(
                ModStateKey.of(dataDirectory.resolve("t27/mods"), "a.jar"),
                ModEnabledState.ENABLED);

        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(repository.readStateInputs(), next));

        List<Path> backups = backupFiles(dataDirectory);
        assertEquals(1, backups.size());
        assertArrayEquals(before, Files.readAllBytes(backups.get(0)));
    }

    @Test
    void t28FreshStoreAndRepositoryReadSameSnapshot() throws IOException {
        ModStateSnapshot next = ModStateSnapshot.empty()
                .with(ModStateKey.of(dataDirectory.resolve("t28/a/mods"), "a.jar"),
                        ModEnabledState.ENABLED)
                .with(ModStateKey.of(dataDirectory.resolve("t28/b/mods"), "b.jar"),
                        ModEnabledState.DISABLED);
        ModStateSettingsRepository repository = repository();
        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(repository.readStateInputs(), next));

        ModStateSettingsRepository fresh =
                new ModStateSettingsRepository(new SettingsStore(dataDirectory));
        StateInputs reloaded = fresh.readStateInputs();

        assertEquals(LegacyModStateCodec.Status.ABSENT, reloaded.legacy().status());
        assertEquals(ModStateSnapshotCodec.Status.VALID, reloaded.current().status());
        assertEquals(next, reloaded.current().snapshot().orElseThrow());
    }

    @Test
    void t29MissingFileWithEmptySnapshotIsUnchangedWithoutCreatingFile() throws IOException {
        ModStateSettingsRepository repository = repository();

        CommitResult result = repository.commitSnapshotIfUnchanged(
                repository.readStateInputs(), ModStateSnapshot.empty());

        assertEquals(CommitResult.UNCHANGED, result);
        assertFalse(Files.exists(settingsFile(dataDirectory)));
        assertTrue(directoryEntries(dataDirectory).isEmpty());
    }

    @Test
    void t30ExistingConfigWithoutSnapshotWithEmptyNextIsUnchanged() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        byte[] before = readSettings(dataDirectory);
        ModStateSettingsRepository repository = repository();

        CommitResult result = repository.commitSnapshotIfUnchanged(
                repository.readStateInputs(), ModStateSnapshot.empty());

        assertEquals(CommitResult.UNCHANGED, result);
        assertArrayEquals(before, readSettings(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t31SameLogicalSnapshotIsUnchanged() throws IOException {
        ModStateSnapshot next = snapshot(
                ModStateKey.of(dataDirectory.resolve("t31/mods"), "a.jar"),
                ModEnabledState.ENABLED);
        String encoded = ModStateSnapshotCodec.encode(next);
        writeProperties(dataDirectory, Map.of(
                "maxMemoryMb", "4096",
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, encoded));
        byte[] before = readSettings(dataDirectory);
        ModStateSettingsRepository repository = repository();

        CommitResult result = repository.commitSnapshotIfUnchanged(
                repository.readStateInputs(), next);

        assertEquals(CommitResult.UNCHANGED, result);
        assertArrayEquals(before, readSettings(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t32NonCanonicalButEquivalentJsonIsUnchangedWithoutReformatting() throws IOException {
        ModStateSnapshot next = snapshot(
                ModStateKey.of(dataDirectory.resolve("t32/mods"), "a.jar"),
                ModEnabledState.DISABLED);
        String raw = nonCanonicalJson(next);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, raw));
        byte[] before = readSettings(dataDirectory);
        ModStateSettingsRepository repository = repository();
        StateInputs expected = repository.readStateInputs();
        assertEquals(ModStateSnapshotCodec.Status.VALID, expected.current().status());
        assertEquals(next, expected.current().snapshot().orElseThrow());

        CommitResult result = repository.commitSnapshotIfUnchanged(expected, next);

        assertEquals(CommitResult.UNCHANGED, result);
        assertArrayEquals(before, readSettings(dataDirectory));
        assertEquals(raw,
                storeAt(dataDirectory).loadStrict()
                        .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
    }

    @Test
    void t33SecondIdenticalCommitIsUnchangedWithOnlyFirstBackup() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        ModStateSnapshot next = snapshot(
                ModStateKey.of(dataDirectory.resolve("t33/mods"), "a.jar"),
                ModEnabledState.ENABLED);
        ModStateSettingsRepository repository = repository();

        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(repository.readStateInputs(), next));
        assertEquals(1, backupFiles(dataDirectory).size());

        StateInputs expectedSecond = repository.readStateInputs();
        assertEquals(CommitResult.UNCHANGED,
                repository.commitSnapshotIfUnchanged(expectedSecond, next));
        assertEquals(1, backupFiles(dataDirectory).size());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t34LegacyChangeAfterExpectedReadIsStale() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        ModStateSettingsRepository repository = repository();
        StateInputs expected = repository.readStateInputs();
        Path game = dataDirectory.resolve("t34/game");
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(SettingsCodec.instanceKey(game, "A"), "old.jar")));
        byte[] afterMutation = readSettings(dataDirectory);

        CommitResult result = repository.commitSnapshotIfUnchanged(
                expected,
                snapshot(ModStateKey.of(dataDirectory.resolve("t34/mods"), "a.jar"),
                        ModEnabledState.ENABLED));

        assertEquals(CommitResult.STALE, result);
        assertArrayEquals(afterMutation, readSettings(dataDirectory));
        assertNull(storeAt(dataDirectory).loadStrict()
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t35SnapshotChangeAfterExpectedReadIsStale() throws IOException {
        ModStateSnapshot first = snapshot(
                ModStateKey.of(dataDirectory.resolve("t35/a/mods"), "a.jar"),
                ModEnabledState.ENABLED);
        ModStateSnapshot modified = snapshot(
                ModStateKey.of(dataDirectory.resolve("t35/b/mods"), "b.jar"),
                ModEnabledState.DISABLED);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                ModStateSnapshotCodec.encode(first)));
        ModStateSettingsRepository repository = repository();
        StateInputs expected = repository.readStateInputs();
        assertEquals(ModStateSnapshotCodec.Status.VALID, expected.current().status());
        assertEquals(first, expected.current().snapshot().orElseThrow());
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                ModStateSnapshotCodec.encode(modified)));
        byte[] afterMutation = readSettings(dataDirectory);

        CommitResult result = repository.commitSnapshotIfUnchanged(
                expected,
                snapshot(ModStateKey.of(dataDirectory.resolve("t35/c/mods"), "c.jar"),
                        ModEnabledState.ENABLED));

        assertEquals(CommitResult.STALE, result);
        assertArrayEquals(afterMutation, readSettings(dataDirectory));
        assertEquals(modified, repository.readStateInputs()
                .current().snapshot().orElseThrow());
    }

    @Test
    void t36BothProtectedPropertiesChangingIsStale() throws IOException {
        ModStateSnapshot first = snapshot(
                ModStateKey.of(dataDirectory.resolve("t36/mod1"), "a.jar"),
                ModEnabledState.ENABLED);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                ModStateSnapshotCodec.encode(first)));
        ModStateSettingsRepository repository = repository();
        StateInputs expected = repository.readStateInputs();
        assertEquals(LegacyModStateCodec.Status.ABSENT, expected.legacy().status());
        assertEquals(ModStateSnapshotCodec.Status.VALID, expected.current().status());
        assertEquals(first, expected.current().snapshot().orElseThrow());
        Path game = dataDirectory.resolve("t36/game");
        storeAt(dataDirectory).update(properties -> {
            properties.setProperty(
                    SettingsSchema.DISABLED_MODS_KEY,
                    legacyJson(SettingsCodec.instanceKey(game, "A"), "old.jar"));
            properties.setProperty(
                    SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                    ModStateSnapshotCodec.encode(snapshot(
                            ModStateKey.of(dataDirectory.resolve("t36/mod2"), "b.jar"),
                            ModEnabledState.DISABLED)));
        });
        byte[] afterMutation = readSettings(dataDirectory);

        assertEquals(CommitResult.STALE,
                repository.commitSnapshotIfUnchanged(expected, first));
        assertArrayEquals(afterMutation, readSettings(dataDirectory));
    }

    @Test
    void t37LegacyFromAbsentToPresentIsStale() throws IOException {
        ModStateSnapshot current = snapshot(
                ModStateKey.of(dataDirectory.resolve("t37/mods"), "a.jar"),
                ModEnabledState.ENABLED);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                ModStateSnapshotCodec.encode(current)));
        ModStateSettingsRepository repository = repository();
        StateInputs expected = repository.readStateInputs();
        assertEquals(LegacyModStateCodec.Status.ABSENT, expected.legacy().status());
        assertEquals(ModStateSnapshotCodec.Status.VALID, expected.current().status());
        assertEquals(current, expected.current().snapshot().orElseThrow());
        Path game = dataDirectory.resolve("t37/game");
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(SettingsCodec.instanceKey(game, "A"), "old.jar")));

        assertEquals(CommitResult.STALE, repository.commitSnapshotIfUnchanged(
                expected, ModStateSnapshot.empty()));
    }

    @Test
    void t38SnapshotFromPresentToAbsentIsStale() throws IOException {
        ModStateSnapshot current = snapshot(
                ModStateKey.of(dataDirectory.resolve("t38/mods"), "a.jar"),
                ModEnabledState.ENABLED);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                ModStateSnapshotCodec.encode(current)));
        ModStateSettingsRepository repository = repository();
        StateInputs expected = repository.readStateInputs();
        assertEquals(ModStateSnapshotCodec.Status.VALID, expected.current().status());
        assertEquals(current, expected.current().snapshot().orElseThrow());
        storeAt(dataDirectory).update(properties ->
                properties.remove(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));

        assertEquals(CommitResult.STALE, repository.commitSnapshotIfUnchanged(
                expected, ModStateSnapshot.empty()));
    }

    @Test
    void t39WhitespaceOrKeyOrderChangeIsStale() throws IOException {
        ModStateSnapshot next = snapshot(
                ModStateKey.of(dataDirectory.resolve("t39/mods"), "a.jar"),
                ModEnabledState.ENABLED);
        String canonical = ModStateSnapshotCodec.encode(next);
        String reformatted = nonCanonicalJson(next);
        ModStateSnapshotCodec.Decoded canonicalDecoded =
                ModStateSnapshotCodec.decode(canonical);
        ModStateSnapshotCodec.Decoded reformattedDecoded =
                ModStateSnapshotCodec.decode(reformatted);
        assertEquals(ModStateSnapshotCodec.Status.VALID, canonicalDecoded.status());
        assertEquals(ModStateSnapshotCodec.Status.VALID, reformattedDecoded.status());
        assertEquals(canonicalDecoded.snapshot().orElseThrow(),
                reformattedDecoded.snapshot().orElseThrow());
        assertNotEquals(canonical, reformatted);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, canonical));
        ModStateSettingsRepository repository = repository();
        StateInputs expected = repository.readStateInputs();
        assertEquals(canonical, expected.currentRaw());
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, reformatted));
        byte[] afterMutation = readSettings(dataDirectory);

        CommitResult result = repository.commitSnapshotIfUnchanged(expected, next);

        assertEquals(CommitResult.STALE, result);
        assertArrayEquals(afterMutation, readSettings(dataDirectory));
        assertEquals(reformatted, storeAt(dataDirectory).loadStrict()
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t40UnrelatedSettingChangeAllowsCommitAndIsPreserved() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        ModStateSettingsRepository repository = repository();
        StateInputs expected = repository.readStateInputs();
        storeAt(dataDirectory).update(properties ->
                properties.setProperty("maxMemoryMb", "8192"));
        ModStateSnapshot next = snapshot(
                ModStateKey.of(dataDirectory.resolve("t40/mods"), "a.jar"),
                ModEnabledState.ENABLED);

        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(expected, next));

        Properties loaded = storeAt(dataDirectory).loadStrict();
        assertEquals("8192", loaded.getProperty("maxMemoryMb"));
        assertEquals(next, repository.readStateInputs()
                .current().snapshot().orElseThrow());
    }

    @Test
    void t41OldExpectedCannotOverwriteLaterCommit() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        ModStateSettingsRepository repository = repository();
        StateInputs oldExpected = repository.readStateInputs();
        ModStateSnapshot first = snapshot(
                ModStateKey.of(dataDirectory.resolve("t41/a/mods"), "a.jar"),
                ModEnabledState.ENABLED);
        ModStateSnapshot second = snapshot(
                ModStateKey.of(dataDirectory.resolve("t41/b/mods"), "b.jar"),
                ModEnabledState.DISABLED);

        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(oldExpected, first));
        assertEquals(CommitResult.STALE,
                repository.commitSnapshotIfUnchanged(oldExpected, second));

        assertEquals(first, repository.readStateInputs()
                .current().snapshot().orElseThrow());
        assertEquals(1, backupFiles(dataDirectory).size());
    }

    @Test
    void t42AfterStaleRefreshAndRetrySucceeds() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        ModStateSettingsRepository repository = repository();
        StateInputs oldExpected = repository.readStateInputs();
        ModStateSnapshot first = snapshot(
                ModStateKey.of(dataDirectory.resolve("t42/a/mods"), "a.jar"),
                ModEnabledState.ENABLED);
        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(oldExpected, first));
        assertEquals(CommitResult.STALE,
                repository.commitSnapshotIfUnchanged(oldExpected, ModStateSnapshot.empty()));

        StateInputs refreshed = repository.readStateInputs();
        ModStateSnapshot next = first.with(
                ModStateKey.of(dataDirectory.resolve("t42/b/mods"), "b.jar"),
                ModEnabledState.DISABLED);
        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(refreshed, next));

        assertEquals(next, repository.readStateInputs()
                .current().snapshot().orElseThrow());
    }

    @Test
    void t43StalePathCreatesNoBackupOrTemporaryFile() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        ModStateSettingsRepository repository = repository();
        StateInputs expected = repository.readStateInputs();
        Path game = dataDirectory.resolve("t43/game");
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.DISABLED_MODS_KEY,
                legacyJson(SettingsCodec.instanceKey(game, "A"), "old.jar")));
        byte[] afterMutation = readSettings(dataDirectory);

        assertEquals(CommitResult.STALE, repository.commitSnapshotIfUnchanged(
                expected,
                snapshot(ModStateKey.of(dataDirectory.resolve("t43/mods"), "a.jar"),
                        ModEnabledState.ENABLED)));

        assertArrayEquals(afterMutation, readSettings(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t44CorruptCurrentValueStillReturnsStaleWhenMismatched() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        ModStateSettingsRepository repository = repository();
        StateInputs expected = repository.readStateInputs();
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, "{broken"));
        byte[] afterMutation = readSettings(dataDirectory);

        CommitResult result = repository.commitSnapshotIfUnchanged(
                expected,
                snapshot(ModStateKey.of(dataDirectory.resolve("t44/mods"), "a.jar"),
                        ModEnabledState.ENABLED));

        assertEquals(CommitResult.STALE, result);
        assertArrayEquals(afterMutation, readSettings(dataDirectory));
        assertEquals("{broken", storeAt(dataDirectory).loadStrict()
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
    }

    @Test
    void t45PartialLegacyStateRejectsCommit() throws IOException {
        Path dir = dataDirectory;
        writeRaw(dir,
                SettingsSchema.DISABLED_MODS_KEY
                        + "={\"bad\":null,\"good\":[\"old.jar\"]}\n");
        byte[] before = readSettings(dir);
        StateInputs expected = repositoryAt(dir).readStateInputs();

        assertCommitRejectedWithoutSideEffects(
                dir, before, expected, nonEmptySnapshot("t45/mods"), "部分损坏");
    }

    @Test
    void t46InvalidLegacyStateRejectsCommit() throws IOException {
        Path dir = dataDirectory;
        writeRaw(dir, SettingsSchema.DISABLED_MODS_KEY + "={not-json\n");
        byte[] before = readSettings(dir);
        StateInputs expected = repositoryAt(dir).readStateInputs();

        assertCommitRejectedWithoutSideEffects(
                dir, before, expected, nonEmptySnapshot("t46/mods"), "旧 Mod 状态配置损坏");
    }

    @Test
    void t47InvalidSnapshotStateRejectsCommit() throws IOException {
        Path dir = dataDirectory;
        writeRaw(dir, SettingsSchema.MOD_STATE_SNAPSHOT_KEY + "={not-json\n");
        byte[] before = readSettings(dir);
        StateInputs expected = repositoryAt(dir).readStateInputs();

        assertCommitRejectedWithoutSideEffects(
                dir, before, expected, nonEmptySnapshot("t47/mods"), "新 Mod 状态配置损坏");
    }

    @Test
    void t48UnsupportedSnapshotVersionRejectsCommit() throws IOException {
        Path dir = dataDirectory;
        writeRaw(dir,
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY
                        + "={\"version\":2,\"entries\":[]}\n");
        byte[] before = readSettings(dir);
        StateInputs expected = repositoryAt(dir).readStateInputs();

        assertCommitRejectedWithoutSideEffects(
                dir, before, expected, nonEmptySnapshot("t48/mods"), "版本不受支持");
    }

    @Test
    void t49BothLegacyAndSnapshotCorruptRejectCommit() throws IOException {
        Path dir = dataDirectory;
        writeRaw(dir,
                SettingsSchema.DISABLED_MODS_KEY + "={not-json\n"
                        + SettingsSchema.MOD_STATE_SNAPSHOT_KEY
                        + "={\"version\":2,\"entries\":[]}\n");
        byte[] before = readSettings(dir);
        StateInputs expected = repositoryAt(dir).readStateInputs();

        assertCommitRejectedWithoutSideEffects(
                dir, before, expected, nonEmptySnapshot("t49/mods"), "旧 Mod 状态配置损坏");
    }

    @Test
    void t50CorruptStateWithEmptyNextStillRejects() throws IOException {
        Path partialDir = subDir("t50-partial");
        writeRaw(partialDir,
                SettingsSchema.DISABLED_MODS_KEY
                        + "={\"bad\":null,\"good\":[\"old.jar\"]}\n");
        byte[] partialBefore = readSettings(partialDir);
        StateInputs partialExpected = repositoryAt(partialDir).readStateInputs();
        assertCommitRejectedWithoutSideEffects(
                partialDir, partialBefore, partialExpected,
                ModStateSnapshot.empty(), "部分损坏");

        Path versionDir = subDir("t50-version");
        writeRaw(versionDir,
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY
                        + "={\"version\":2,\"entries\":[]}\n");
        byte[] versionBefore = readSettings(versionDir);
        StateInputs versionExpected = repositoryAt(versionDir).readStateInputs();
        assertCommitRejectedWithoutSideEffects(
                versionDir, versionBefore, versionExpected,
                ModStateSnapshot.empty(), "版本不受支持");
    }

    @Test
    void t51DuplicateStateKeyInSnapshotJsonRejectsCommit() throws IOException {
        Path dir = dataDirectory;
        ModStateKey key = ModStateKey.of(dataDirectory.resolve("t51/mods"), "dup.jar");
        String enabledRaw = ModStateSnapshotCodec.encode(
                snapshot(key, ModEnabledState.ENABLED));
        String disabledRaw = ModStateSnapshotCodec.encode(
                snapshot(key, ModEnabledState.DISABLED));
        ModStateSnapshotCodec.Decoded singleDecoded =
                ModStateSnapshotCodec.decode(enabledRaw);
        assertEquals(ModStateSnapshotCodec.Status.VALID, singleDecoded.status());
        assertEquals(snapshot(key, ModEnabledState.ENABLED),
                singleDecoded.snapshot().orElseThrow());
        String enabledEntry = enabledRaw.substring(
                enabledRaw.indexOf('[') + 1, enabledRaw.lastIndexOf(']'));
        String disabledEntry = disabledRaw.substring(
                disabledRaw.indexOf('[') + 1, disabledRaw.lastIndexOf(']'));
        String raw = "{\"version\":1,\"entries\":["
                + enabledEntry + "," + disabledEntry + "]}";
        writeProperties(dir, Map.of(SettingsSchema.MOD_STATE_SNAPSHOT_KEY, raw));
        byte[] before = readSettings(dir);
        StateInputs expected = repositoryAt(dir).readStateInputs();
        assertEquals(raw, expected.currentRaw());
        assertEquals(ModStateSnapshotCodec.Status.INVALID, expected.current().status());
        assertTrue(expected.current().problems().stream()
                .anyMatch(problem -> problem.contains("重复状态键")));

        assertCommitRejectedWithoutSideEffects(
                dir, before, expected, nonEmptySnapshot("t51/mods"), "新 Mod 状态配置损坏");
    }

    @Test
    void t52InvalidPropertiesDocumentRejectsCommit() throws IOException {
        Path dir = dataDirectory;
        writeRaw(dir, "maxMemoryMb=\\uZZZZ\n");
        byte[] before = readSettings(dir);

        assertCommitRejectedWithoutSideEffects(
                dir, before, new StateInputs(null, null),
                nonEmptySnapshot("t52/mods"), "格式损坏");
    }

    @Test
    void t53BackupTargetCollisionFailsWithoutPublishing() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        byte[] before = readSettings(dataDirectory);
        Path collision = dataDirectory.resolve("historical-backup.bak");
        byte[] historical = "historical".getBytes(StandardCharsets.ISO_8859_1);
        Files.write(collision, historical);
        SettingsStore store = customStore(
                REAL_WRITER, REAL_PUBLISHER, settings -> collision);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        StateInputs expected = repository.readStateInputs();

        assertThrows(IOException.class, () -> repository.commitSnapshotIfUnchanged(
                expected, nonEmptySnapshot("t53/mods")));

        assertArrayEquals(before, readSettings(dataDirectory));
        assertArrayEquals(historical, Files.readAllBytes(collision));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
        assertNull(storeAt(dataDirectory).loadStrict()
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
    }

    @Test
    void t54BackupTempWriteFailureFailsWithoutPublishing() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        byte[] before = readSettings(dataDirectory);
        IOException injected = new IOException("backup-write-failure");
        SettingsStore store = customStore(
                (file, content) -> {
                    throw injected;
                },
                REAL_PUBLISHER,
                ModStatePersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        StateInputs expected = repository.readStateInputs();

        IOException thrown = assertThrows(IOException.class,
                () -> repository.commitSnapshotIfUnchanged(
                        expected, nonEmptySnapshot("t54/mods")));

        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t55StrictTempWriteFailureFailsWithoutPublishing() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        byte[] before = readSettings(dataDirectory);
        IOException injected = new IOException("strict-write-failure");
        SettingsStore store = customStore(
                (file, content) -> {
                    if (file.getFileName().toString().startsWith(".caml-settings-backup-")) {
                        Files.write(file, content);
                        return;
                    }
                    throw injected;
                },
                REAL_PUBLISHER,
                ModStatePersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        StateInputs expected = repository.readStateInputs();

        IOException thrown = assertThrows(IOException.class,
                () -> repository.commitSnapshotIfUnchanged(
                        expected, nonEmptySnapshot("t55/mods")));

        List<Path> backups = backupFiles(dataDirectory);
        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings(dataDirectory));
        assertEquals(1, backups.size());
        assertArrayEquals(before, Files.readAllBytes(backups.get(0)));
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
        assertNull(storeAt(dataDirectory).loadStrict()
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
    }

    @Test
    void t56PublishFailureKeepsBackupAndOriginalConfig() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        byte[] before = readSettings(dataDirectory);
        IOException injected = new IOException("publish-failure");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    throw injected;
                },
                ModStatePersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        StateInputs expected = repository.readStateInputs();

        IOException thrown = assertThrows(IOException.class,
                () -> repository.commitSnapshotIfUnchanged(
                        expected, nonEmptySnapshot("t56/mods")));

        List<Path> backups = backupFiles(dataDirectory);
        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings(dataDirectory));
        assertEquals(1, backups.size());
        assertArrayEquals(before, Files.readAllBytes(backups.get(0)));
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t57AtomicMoveNotSupportedPropagatesWithoutFallback() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        byte[] before = readSettings(dataDirectory);
        AtomicMoveNotSupportedException injected = new AtomicMoveNotSupportedException(
                "source", "target", "not supported");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    throw injected;
                },
                ModStatePersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        StateInputs expected = repository.readStateInputs();

        AtomicMoveNotSupportedException thrown = assertThrows(
                AtomicMoveNotSupportedException.class,
                () -> repository.commitSnapshotIfUnchanged(
                        expected, nonEmptySnapshot("t57/mods")));

        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings(dataDirectory));
        assertEquals(1, backupFiles(dataDirectory).size());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t58AssertionErrorDuringPublishPreservesBackupAndCleansTemp() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        byte[] before = readSettings(dataDirectory);
        AssertionError injected = new AssertionError("publish-error");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    throw injected;
                },
                ModStatePersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        StateInputs expected = repository.readStateInputs();

        AssertionError thrown = assertThrows(AssertionError.class,
                () -> repository.commitSnapshotIfUnchanged(
                        expected, nonEmptySnapshot("t58/mods")));

        List<Path> backups = backupFiles(dataDirectory);
        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings(dataDirectory));
        assertEquals(1, backups.size());
        assertArrayEquals(before, Files.readAllBytes(backups.get(0)));
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t59RetryWithSameRepositorySucceedsAfterPublishFailure() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        byte[] before = readSettings(dataDirectory);
        AtomicInteger attempts = new AtomicInteger();
        IOException injected = new IOException("first-publish-failure");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    if (attempts.getAndIncrement() == 0) {
                        throw injected;
                    }
                    Files.move(
                            source,
                            target,
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                },
                ModStatePersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        StateInputs expected = repository.readStateInputs();
        ModStateSnapshot next = nonEmptySnapshot("t59/mods");

        assertSame(injected, assertThrows(IOException.class,
                () -> repository.commitSnapshotIfUnchanged(expected, next)));
        assertArrayEquals(before, readSettings(dataDirectory));

        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(expected, next));
        assertEquals(next, repository.readStateInputs()
                .current().snapshot().orElseThrow());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t60NullExpectedOrNextIsRejected() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        byte[] before = readSettings(dataDirectory);
        ModStateSettingsRepository repository = repository();
        StateInputs expected = repository.readStateInputs();
        ModStateSnapshot next = nonEmptySnapshot("t60/mods");

        assertThrows(NullPointerException.class,
                () -> repository.commitSnapshotIfUnchanged(null, next));
        assertThrows(NullPointerException.class,
                () -> repository.commitSnapshotIfUnchanged(expected, null));

        assertArrayEquals(before, readSettings(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t61LossyPathEncodingFailsWithCausedIOException() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        byte[] before = readSettings(dataDirectory);
        ModStateSettingsRepository repository = repository();
        StateInputs expected = repository.readStateInputs();
        Path base = dataDirectory.resolve("t61-lossy-base");
        Files.createDirectories(base);
        Path lossyDirectory;
        try {
            lossyDirectory = Path.of(
                    URI.create(base.toUri().toASCIIString() + "bad-%FF"));
        } catch (IllegalArgumentException | FileSystemNotFoundException
                 | SecurityException e) {
            Assumptions.assumeTrue(false,
                    "当前平台无法构造不可无损表示的路径: " + e.getMessage());
            return;
        }
        Path lossyName = lossyDirectory.getFileName();
        if (lossyName.equals(Path.of(lossyName.toString()))) {
            Assumptions.assumeTrue(false,
                    "当前平台将路径无损表示为字符串，无法复现编码失败");
            return;
        }
        ModStateSnapshot next = snapshot(
                ModStateKey.of(lossyDirectory, "old.jar"), ModEnabledState.ENABLED);

        IOException failure = assertThrows(IOException.class,
                () -> repository.commitSnapshotIfUnchanged(expected, next));

        assertInstanceOf(IllegalArgumentException.class, failure.getCause());
        assertArrayEquals(before, readSettings(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t62ConcurrentCommitsWithSameExpectedWriteExactlyOneSnapshot() throws Exception {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        SettingsStore store = storeAt(dataDirectory);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        StateInputs expected = repository.readStateInputs();
        ModStateSnapshot first = nonEmptySnapshot("t62/a/mods");
        ModStateSnapshot second = ModStateSnapshot.empty().with(
                ModStateKey.of(dataDirectory.resolve("t62/b/mods"), "b.jar"),
                ModEnabledState.DISABLED);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        List<CommitResult> results;
        try {
            Future<CommitResult> one = executor.submit(() -> {
                start.await();
                return repository.commitSnapshotIfUnchanged(expected, first);
            });
            Future<CommitResult> two = executor.submit(() -> {
                start.await();
                return repository.commitSnapshotIfUnchanged(expected, second);
            });
            start.countDown();
            results = List.of(
                    one.get(10, TimeUnit.SECONDS),
                    two.get(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }

        assertEquals(1, results.stream().filter(CommitResult.WRITTEN::equals).count());
        assertEquals(1, results.stream().filter(CommitResult.STALE::equals).count());
        ModStateSnapshot committed = repository.readStateInputs()
                .current().snapshot().orElseThrow();
        assertTrue(committed.equals(first) || committed.equals(second));
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t63ConcurrentUnrelatedUpdateAndCommitPreserveBoth() throws Exception {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        SettingsStore store = storeAt(dataDirectory);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        StateInputs expected = repository.readStateInputs();
        ModStateSnapshot next = nonEmptySnapshot("t63/mods");
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CommitResult result;
        try {
            Future<CommitResult> commit = executor.submit(() -> {
                start.await();
                return repository.commitSnapshotIfUnchanged(expected, next);
            });
            Future<?> update = executor.submit(() -> {
                start.await();
                store.update(properties ->
                        properties.setProperty("maxMemoryMb", "8192"));
                return null;
            });
            start.countDown();
            result = commit.get(10, TimeUnit.SECONDS);
            update.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        assertEquals(CommitResult.WRITTEN, result);
        Properties loaded = store.loadStrict();
        assertEquals("8192", loaded.getProperty("maxMemoryMb"));
        assertEquals(next, repository.readStateInputs()
                .current().snapshot().orElseThrow());
    }

    @Test
    void t64LegacyUpdateAndStrictCommitRespectLockOrder() throws IOException {
        Path oldFirstDirectory = subDir("t64-old-first");
        writeRaw(oldFirstDirectory, "maxMemoryMb=4096\n");
        ModStateSettingsRepository oldFirstRepo = repositoryAt(oldFirstDirectory);
        StateInputs oldFirstExpected = oldFirstRepo.readStateInputs();
        Path game = dataDirectory.resolve("t64/game");
        oldFirstRepo.setModDisabled(game, "A", "old.jar", true);
        assertEquals(CommitResult.STALE, oldFirstRepo.commitSnapshotIfUnchanged(
                oldFirstExpected, nonEmptySnapshot("t64-old-first/mods")));
        assertTrue(oldFirstRepo.disabledMods(game, "A").contains("old.jar"));
        assertNull(storeAt(oldFirstDirectory).loadStrict()
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));

        Path strictFirstDirectory = subDir("t64-strict-first");
        writeRaw(strictFirstDirectory, "maxMemoryMb=4096\n");
        ModStateSettingsRepository strictFirstRepo = repositoryAt(strictFirstDirectory);
        StateInputs strictFirstExpected = strictFirstRepo.readStateInputs();
        ModStateSnapshot next = nonEmptySnapshot("t64-strict-first/mods");
        assertEquals(CommitResult.WRITTEN, strictFirstRepo.commitSnapshotIfUnchanged(
                strictFirstExpected, next));
        strictFirstRepo.setModDisabled(game, "A", "old.jar", true);
        assertTrue(strictFirstRepo.disabledMods(game, "A").contains("old.jar"));
        assertEquals(next, strictFirstRepo.readStateInputs()
                .current().snapshot().orElseThrow());
    }

    @Test
    void t65TwoRepositoriesSharingStoreSerializeProtectedCommits() throws Exception {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        SettingsStore shared = storeAt(dataDirectory);
        ModStateSettingsRepository firstRepo = new ModStateSettingsRepository(shared);
        ModStateSettingsRepository secondRepo = new ModStateSettingsRepository(shared);
        StateInputs expected = firstRepo.readStateInputs();
        ModStateSnapshot first = nonEmptySnapshot("t65/a/mods");
        ModStateSnapshot second = nonEmptySnapshot("t65/b/mods");
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        List<CommitResult> results;
        try {
            Future<CommitResult> one = executor.submit(() -> {
                start.await();
                return firstRepo.commitSnapshotIfUnchanged(expected, first);
            });
            Future<CommitResult> two = executor.submit(() -> {
                start.await();
                return secondRepo.commitSnapshotIfUnchanged(expected, second);
            });
            start.countDown();
            results = List.of(
                    one.get(10, TimeUnit.SECONDS),
                    two.get(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }

        assertEquals(1, results.stream().filter(CommitResult.WRITTEN::equals).count());
        assertEquals(1, results.stream().filter(CommitResult.STALE::equals).count());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t66ThreadCanContinueAfterIoFailureReleasesTransaction() throws Exception {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        byte[] before = readSettings(dataDirectory);
        AtomicInteger attempts = new AtomicInteger();
        IOException injected = new IOException("first-publish-failure");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    if (attempts.getAndIncrement() == 0) {
                        throw injected;
                    }
                    Files.move(
                            source,
                            target,
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                },
                ModStatePersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        StateInputs expected = repository.readStateInputs();
        ModStateSnapshot first = nonEmptySnapshot("t66/a/mods");
        ModStateSnapshot second = nonEmptySnapshot("t66/b/mods");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<CommitResult> failing = executor.submit(
                    () -> repository.commitSnapshotIfUnchanged(expected, first));
            ExecutionException failure = assertThrows(
                    ExecutionException.class, () -> failing.get(10, TimeUnit.SECONDS));
            assertSame(injected, failure.getCause());
            assertArrayEquals(before, readSettings(dataDirectory));

            Future<CommitResult> retry = executor.submit(() -> repository
                    .commitSnapshotIfUnchanged(repository.readStateInputs(), second));
            assertEquals(CommitResult.WRITTEN, retry.get(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }

        assertEquals(second, repository.readStateInputs()
                .current().snapshot().orElseThrow());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t67LegacyDisabledModsReadRemainsCompatibleWithSnapshot() throws IOException {
        Path game = dataDirectory.resolve("t67/game");
        String legacyRaw = legacyJson(
                SettingsCodec.instanceKey(game, "A"), "old.jar");
        writeRaw(dataDirectory, SettingsSchema.DISABLED_MODS_KEY + "=" + legacyRaw + "\n");
        ModStateSettingsRepository repository = repository();
        ModStateSnapshot next = nonEmptySnapshot("t67/mods");
        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(repository.readStateInputs(), next));

        assertEquals(Set.of("old.jar"), repository.disabledMods(game, "A"));
        assertTrue(repository.disabledMods(game, "B").isEmpty());
    }

    @Test
    void t68LegacySetModDisabledDoesNotTouchSnapshot() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        Path game = dataDirectory.resolve("t68/game");
        ModStateSettingsRepository repository = repository();
        ModStateSnapshot next = nonEmptySnapshot("t68/mods");
        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(repository.readStateInputs(), next));
        String snapshotBefore = storeAt(dataDirectory).loadStrict()
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY);

        repository.setModDisabled(game, "A", "old.jar", true);

        assertEquals(snapshotBefore, storeAt(dataDirectory).loadStrict()
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertEquals(Set.of("old.jar"), repository.disabledMods(game, "A"));
    }

    @Test
    void t69LegacyReplaceModStateDoesNotTouchSnapshot() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        Path game = dataDirectory.resolve("t69/game");
        ModStateSettingsRepository repository = repository();
        ModStateSnapshot next = nonEmptySnapshot("t69/mods");
        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(repository.readStateInputs(), next));
        String snapshotBefore = storeAt(dataDirectory).loadStrict()
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY);

        repository.replaceModState(game, "A", "old.jar", "new.jar", true);

        assertEquals(snapshotBefore, storeAt(dataDirectory).loadStrict()
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertEquals(Set.of("new.jar"), repository.disabledMods(game, "A"));
    }

    @Test
    void t70AccountInstanceKeyAndBindingsRemainUnchanged() throws IOException {
        Path game = dataDirectory.resolve("t70/game");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        writeRaw(dataDirectory,
                "instanceAccounts={\"" + instanceKey + "\":\"account-123\"}\n"
                        + "defaultAccountId=account-123\n");
        Properties before = storeAt(dataDirectory).loadStrict();
        ModStateSettingsRepository repository = repository();

        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(
                        repository.readStateInputs(), nonEmptySnapshot("t70/mods")));

        Properties after = storeAt(dataDirectory).loadStrict();
        assertEquals(instanceKey, SettingsCodec.instanceKey(game, "A"));
        assertEquals(before.getProperty("instanceAccounts"),
                after.getProperty("instanceAccounts"));
        assertEquals(before.getProperty("defaultAccountId"),
                after.getProperty("defaultAccountId"));
        assertTrue(after.getProperty("instanceAccounts").contains(instanceKey));
    }

    @Test
    void t71UnicodeEmojiAndDisabledSuffixSemanticsRemainIntact() throws IOException {
        Path mods = dataDirectory.resolve("t71/mods");
        ModStateKey unicodeKey = ModStateKey.of(mods, "中文-😀.jar");
        ModStateKey normalizedKey = ModStateKey.of(mods, "Mixed.JAR.DISABLED");
        assertEquals("Mixed.JAR", normalizedKey.baseFileName());
        ModStateSnapshot next = ModStateSnapshot.empty()
                .with(unicodeKey, ModEnabledState.ENABLED)
                .with(normalizedKey, ModEnabledState.DISABLED);
        ModStateSettingsRepository repository = repository();

        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(repository.readStateInputs(), next));

        ModStateSnapshot reloaded = repository.readStateInputs()
                .current().snapshot().orElseThrow();
        assertEquals(next, reloaded);
        assertEquals(ModEnabledState.ENABLED, reloaded.states().get(unicodeKey));
        assertEquals(ModEnabledState.DISABLED, reloaded.states().get(normalizedKey));
    }

    @Test
    void t72SnapshotWriteAddsNoMigrationCompletionMarker() throws IOException {
        writeRaw(dataDirectory, "maxMemoryMb=4096\n");
        ModStateSettingsRepository repository = repository();

        assertEquals(CommitResult.WRITTEN,
                repository.commitSnapshotIfUnchanged(
                        repository.readStateInputs(), nonEmptySnapshot("t72/mods")));

        Set<String> propertyNames = storeAt(dataDirectory)
                .loadStrict().stringPropertyNames();
        assertEquals(Set.of("maxMemoryMb", SettingsSchema.MOD_STATE_SNAPSHOT_KEY),
                propertyNames);
        assertTrue(propertyNames.stream()
                .noneMatch(name -> name.toLowerCase().contains("migrat")));
    }

    @Test
    void t73UnicodeDirectoryAndFileNamesRoundTrip() throws IOException {
        Path mods = dataDirectory.resolve("t73/中文目录/😀目录/mods");
        ModStateKey chineseKey = ModStateKey.of(mods, "中文.jar");
        ModStateKey emojiKey = ModStateKey.of(mods, "😀.jar");
        ModStateSnapshot next = ModStateSnapshot.empty()
                .with(chineseKey, ModEnabledState.ENABLED)
                .with(emojiKey, ModEnabledState.DISABLED);
        String encoded = ModStateSnapshotCodec.encode(next);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, encoded));

        ModStateSettingsRepository repository = repository();
        StateInputs inputs = repository.readStateInputs();

        assertEquals(encoded, inputs.currentRaw());
        assertEquals(ModStateSnapshotCodec.Status.VALID, inputs.current().status());
        assertEquals(next, inputs.current().snapshot().orElseThrow());
        assertEquals(CommitResult.UNCHANGED,
                repository.commitSnapshotIfUnchanged(inputs, next));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t74PropertiesRoundTripsBackslashJsonString() throws IOException {
        String fixtureRaw = "{\"modsDirectory\":\"C:\\\\Users\\\\测试\\\\mods\"}";
        writeProperties(dataDirectory, Map.of("fixtureJson", fixtureRaw));

        Properties loaded = storeAt(dataDirectory).loadStrict();

        assertEquals(fixtureRaw, loaded.getProperty("fixtureJson"));
    }

    @Test
    void t75PathWithLiteralBackslashRoundTrips() throws IOException {
        Path mods = dataDirectory.resolve("game\\mods");
        ModStateKey key = ModStateKey.of(mods, "mod.jar");
        ModStateSnapshot next = snapshot(key, ModEnabledState.ENABLED);
        String encoded = ModStateSnapshotCodec.encode(next);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, encoded));

        ModStateSettingsRepository repository = repository();
        StateInputs expected = repository.readStateInputs();

        assertEquals(encoded, expected.currentRaw());
        assertEquals(ModStateSnapshotCodec.Status.VALID, expected.current().status());
        ModStateSnapshot reloaded = expected.current().snapshot().orElseThrow();
        assertEquals(next, reloaded);
        assertTrue(reloaded.contains(key));
        assertEquals(CommitResult.UNCHANGED,
                repository.commitSnapshotIfUnchanged(expected, next));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t76SpecialPathCanonicalAndNonCanonicalJsonIsStale() throws IOException {
        Path mods = dataDirectory.resolve("t76/中文-😀/game\\mods");
        ModStateKey key = ModStateKey.of(mods, "中文-😀.jar");
        ModStateSnapshot next = snapshot(key, ModEnabledState.DISABLED);
        String canonical = ModStateSnapshotCodec.encode(next);
        String nonCanonical = nonCanonicalJson(next);
        ModStateSnapshotCodec.Decoded canonicalDecoded =
                ModStateSnapshotCodec.decode(canonical);
        ModStateSnapshotCodec.Decoded nonCanonicalDecoded =
                ModStateSnapshotCodec.decode(nonCanonical);
        assertEquals(ModStateSnapshotCodec.Status.VALID, canonicalDecoded.status());
        assertEquals(ModStateSnapshotCodec.Status.VALID, nonCanonicalDecoded.status());
        assertEquals(canonicalDecoded.snapshot().orElseThrow(),
                nonCanonicalDecoded.snapshot().orElseThrow());
        assertNotEquals(canonical, nonCanonical);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, canonical));

        ModStateSettingsRepository repository = repository();
        StateInputs expected = repository.readStateInputs();
        assertEquals(canonical, expected.currentRaw());
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, nonCanonical));
        byte[] afterMutation = readSettings(dataDirectory);

        assertEquals(CommitResult.STALE,
                repository.commitSnapshotIfUnchanged(expected, next));
        assertArrayEquals(afterMutation, readSettings(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t77SpecialPathDuplicateStateKeyIsRejected() throws IOException {
        Path dir = dataDirectory;
        Path mods = dataDirectory.resolve("t77/中文-😀/game\\mods");
        ModStateKey key = ModStateKey.of(mods, "重复-😀.jar");
        String enabledRaw = ModStateSnapshotCodec.encode(
                snapshot(key, ModEnabledState.ENABLED));
        String disabledRaw = ModStateSnapshotCodec.encode(
                snapshot(key, ModEnabledState.DISABLED));
        ModStateSnapshotCodec.Decoded singleDecoded =
                ModStateSnapshotCodec.decode(enabledRaw);
        assertEquals(ModStateSnapshotCodec.Status.VALID, singleDecoded.status());
        assertEquals(snapshot(key, ModEnabledState.ENABLED),
                singleDecoded.snapshot().orElseThrow());
        String enabledEntry = enabledRaw.substring(
                enabledRaw.indexOf('[') + 1, enabledRaw.lastIndexOf(']'));
        String disabledEntry = disabledRaw.substring(
                disabledRaw.indexOf('[') + 1, disabledRaw.lastIndexOf(']'));
        String raw = "{\"version\":1,\"entries\":["
                + enabledEntry + "," + disabledEntry + "]}";
        writeProperties(dir, Map.of(SettingsSchema.MOD_STATE_SNAPSHOT_KEY, raw));
        byte[] before = readSettings(dir);
        StateInputs expected = repositoryAt(dir).readStateInputs();

        assertEquals(raw, expected.currentRaw());
        assertEquals(ModStateSnapshotCodec.Status.INVALID, expected.current().status());
        assertTrue(expected.current().problems().stream()
                .anyMatch(problem -> problem.contains("重复状态键")));

        assertCommitRejectedWithoutSideEffects(
                dir, before, expected,
                snapshot(ModStateKey.of(dataDirectory.resolve("t77/other/mods"), "other.jar"),
                        ModEnabledState.ENABLED),
                "新 Mod 状态配置损坏");
    }

    private Path settingsFile(Path directory) {
        return directory.resolve("settings.properties");
    }

    private SettingsStore storeAt(Path directory) {
        return new SettingsStore(directory);
    }

    private ModStateSettingsRepository repository() {
        return new ModStateSettingsRepository(storeAt(dataDirectory));
    }

    private ModStateSettingsRepository repositoryAt(Path directory) {
        return new ModStateSettingsRepository(storeAt(directory));
    }

    private SettingsStore customStore(
            SettingsStore.TemporaryFileWriter writer,
            SettingsStore.StrictPublisher publisher,
            SettingsStore.BackupTargetProvider backupTargetProvider
    ) {
        return new SettingsStore(dataDirectory, writer, publisher, backupTargetProvider);
    }

    private Path subDir(String name) throws IOException {
        Path directory = dataDirectory.resolve(name);
        Files.createDirectories(directory);
        return directory;
    }

    private ModStateSnapshot nonEmptySnapshot(String relativeModsDirectory) {
        return snapshot(
                ModStateKey.of(dataDirectory.resolve(relativeModsDirectory), "mod.jar"),
                ModEnabledState.ENABLED);
    }

    private static ModStateSnapshot snapshot(ModStateKey key, ModEnabledState state) {
        return ModStateSnapshot.empty().with(key, state);
    }

    private static String legacyJson(String instanceKey, String... files) {
        StringBuilder builder = new StringBuilder("{\"")
                .append(instanceKey)
                .append("\":[");
        for (int index = 0; index < files.length; index++) {
            if (index > 0) {
                builder.append(',');
            }
            builder.append('"').append(files[index]).append('"');
        }
        return builder.append("]}").toString();
    }

    private static String nonCanonicalJson(ModStateSnapshot snapshot) {
        String canonical = ModStateSnapshotCodec.encode(snapshot);
        String entries = canonical.substring(
                canonical.indexOf('['), canonical.lastIndexOf(']') + 1);
        return "{ \"entries\" : " + entries + ", \"version\" : 1 }";
    }

    private static Path uuidBackupTarget(Path settingsFile) {
        return settingsFile.resolveSibling(
                "settings.properties.pre-update-" + UUID.randomUUID() + ".bak");
    }

    private void writeProperties(
            Path directory,
            Map<String, String> values
    ) throws IOException {
        Files.createDirectories(directory);

        Properties properties = new Properties();
        values.forEach(properties::setProperty);

        try (var output =
                     Files.newOutputStream(settingsFile(directory))) {
            properties.store(output, null);
        }

        Properties loaded = new Properties();

        try (var input =
                     Files.newInputStream(settingsFile(directory))) {
            loaded.load(input);
        }

        assertEquals(properties, loaded);
    }

    private void writeRaw(Path directory, String content) throws IOException {
        Files.createDirectories(directory);
        Files.write(settingsFile(directory), content.getBytes(StandardCharsets.ISO_8859_1));
    }

    private byte[] readSettings(Path directory) throws IOException {
        return Files.readAllBytes(settingsFile(directory));
    }

    private List<String> directoryEntries(Path directory) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            return entries
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    private List<Path> backupFiles(Path directory) throws IOException {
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

    private List<Path> temporaryFiles(Path directory) throws IOException {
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

    private void assertCommitRejectedWithoutSideEffects(
            Path directory,
            byte[] before,
            StateInputs expected,
            ModStateSnapshot next,
            String messagePart
    ) throws IOException {
        List<String> entriesBefore = directoryEntries(directory);
        IOException failure = assertThrows(IOException.class,
                () -> repositoryAt(directory).commitSnapshotIfUnchanged(expected, next));

        assertTrue(failure.getMessage().contains(messagePart), failure.getMessage());
        assertArrayEquals(before, readSettings(directory));
        assertEquals(entriesBefore, directoryEntries(directory));
        assertTrue(backupFiles(directory).isEmpty());
        assertTrue(temporaryFiles(directory).isEmpty());
        assertTrue(directoryEntries(directory).stream()
                .noneMatch(name -> name.startsWith("settings.properties.corrupt-")));
    }
}
