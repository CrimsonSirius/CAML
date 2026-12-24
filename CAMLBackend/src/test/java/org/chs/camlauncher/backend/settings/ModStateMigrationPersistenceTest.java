package org.chs.camlauncher.backend.settings;

import com.google.gson.Gson;
import org.chs.camlauncher.backend.settings.ModStateSettingsRepository.CommitResult;
import org.chs.camlauncher.backend.settings.ModStateSettingsRepository.StateInputs;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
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

class ModStateMigrationPersistenceTest {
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
    void t01MissingFileReadsThreeAbsentValues() throws IOException {
        StateInputs inputs = repository().readStateInputs();

        assertNull(inputs.legacyRaw());
        assertNull(inputs.currentRaw());
        assertNull(inputs.historyRaw());
        assertEquals(LegacyModStateCodec.Status.ABSENT, inputs.legacy().status());
        assertEquals(ModStateSnapshotCodec.Status.ABSENT, inputs.current().status());
        assertEquals(ModStateMigrationHistoryCodec.Status.ABSENT,
                inputs.history().status());
        assertFalse(Files.exists(settingsFile(dataDirectory)));
        if (Files.exists(dataDirectory)) {
            assertTrue(directoryEntries(dataDirectory).isEmpty());
        }
    }

    @Test
    void t02OnlyLegacyDisabledModsIsRead() throws IOException {
        Path game = dataDirectory.resolve("t02/game");
        String legacyRaw = legacyEntry(game, "A", "old.jar");
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyRaw));

        StateInputs inputs = repository().readStateInputs();

        assertEquals(legacyRaw, inputs.legacyRaw());
        assertNull(inputs.currentRaw());
        assertNull(inputs.historyRaw());
        assertEquals(LegacyModStateCodec.Status.VALID, inputs.legacy().status());
        assertEquals(ModStateSnapshotCodec.Status.ABSENT, inputs.current().status());
        assertEquals(ModStateMigrationHistoryCodec.Status.ABSENT,
                inputs.history().status());
        assertTrue(backupFiles(dataDirectory).isEmpty());
    }

    @Test
    void t03OnlySnapshotIsReadAndHistoryIsAbsent() throws IOException {
        ModStateSnapshot current = nonEmptySnapshot("t03/mods");
        String currentRaw = ModStateSnapshotCodec.encode(current);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, currentRaw));

        StateInputs inputs = repository().readStateInputs();

        assertNull(inputs.legacyRaw());
        assertEquals(currentRaw, inputs.currentRaw());
        assertNull(inputs.historyRaw());
        assertEquals(LegacyModStateCodec.Status.ABSENT, inputs.legacy().status());
        assertEquals(ModStateSnapshotCodec.Status.VALID, inputs.current().status());
        assertEquals(current, inputs.current().snapshot().orElseThrow());
        assertEquals(ModStateMigrationHistoryCodec.Status.ABSENT,
                inputs.history().status());
    }

    @Test
    void t04OnlyHistoryIsReadAndSnapshotIsAbsent() throws IOException {
        ModStateMigrationHistory history = history(
                entry("instance-a", "old.jar"));
        String historyRaw = ModStateMigrationHistoryCodec.encode(history);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, historyRaw));

        StateInputs inputs = repository().readStateInputs();

        assertNull(inputs.legacyRaw());
        assertNull(inputs.currentRaw());
        assertEquals(historyRaw, inputs.historyRaw());
        assertEquals(LegacyModStateCodec.Status.ABSENT, inputs.legacy().status());
        assertEquals(ModStateSnapshotCodec.Status.ABSENT, inputs.current().status());
        assertEquals(ModStateMigrationHistoryCodec.Status.VALID,
                inputs.history().status());
        assertEquals(history, inputs.history().history().orElseThrow());
    }

    @Test
    void t05AllThreePropertiesAreReadTogether() throws IOException {
        Path game = dataDirectory.resolve("t05/game");
        String legacyRaw = legacyEntry(game, "A", "old.jar");
        ModStateSnapshot snapshot = nonEmptySnapshot("t05/mods");
        String currentRaw = ModStateSnapshotCodec.encode(snapshot);
        ModStateMigrationHistory history = history(
                entry("instance-a", "old.jar"));
        String historyRaw = ModStateMigrationHistoryCodec.encode(history);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyRaw,
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, currentRaw,
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, historyRaw));

        StateInputs inputs = repository().readStateInputs();

        assertEquals(legacyRaw, inputs.legacyRaw());
        assertEquals(currentRaw, inputs.currentRaw());
        assertEquals(historyRaw, inputs.historyRaw());
        assertEquals(LegacyModStateCodec.Status.VALID, inputs.legacy().status());
        assertEquals(ModStateSnapshotCodec.Status.VALID, inputs.current().status());
        assertEquals(ModStateMigrationHistoryCodec.Status.VALID,
                inputs.history().status());
        assertEquals(snapshot, inputs.current().snapshot().orElseThrow());
        assertEquals(history, inputs.history().history().orElseThrow());
    }

    @Test
    void t06EmptyHistoryRawIsPreservedAndInvalid() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, ""));

        StateInputs inputs = repository().readStateInputs();

        assertEquals("", inputs.historyRaw());
        assertEquals(ModStateMigrationHistoryCodec.Status.INVALID,
                inputs.history().status());
        assertFalse(inputs.history().problems().isEmpty());
    }

    @Test
    void t07BlankHistoryRawIsPreservedAndInvalid() throws IOException {
        String blank = " \t ";
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, blank));

        StateInputs inputs = repository().readStateInputs();

        assertEquals(blank, inputs.historyRaw());
        assertEquals(ModStateMigrationHistoryCodec.Status.INVALID,
                inputs.history().status());
        assertFalse(inputs.history().problems().isEmpty());
    }

    @Test
    void t08FutureHistoryVersionIsReadAsUnsupported() throws IOException {
        String future = "{\"version\":2}";
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, future));

        StateInputs inputs = repository().readStateInputs();

        assertEquals(future, inputs.historyRaw());
        assertEquals(ModStateMigrationHistoryCodec.Status.UNSUPPORTED_VERSION,
                inputs.history().status());
    }

    @Test
    void t09TwoArgumentStateInputsHasNullHistoryRaw() {
        StateInputs inputs = new StateInputs("legacy", "current");

        assertNull(inputs.historyRaw());
        assertEquals(ModStateMigrationHistoryCodec.Status.ABSENT,
                inputs.history().status());
        assertEquals("legacy", inputs.legacyRaw());
        assertEquals("current", inputs.currentRaw());
    }

    @Test
    void t10StateInputsEqualityIncludesHistoryRaw() {
        StateInputs first = new StateInputs("legacy", "current", "history-a");
        StateInputs same = new StateInputs("legacy", "current", "history-a");
        StateInputs differentHistory =
                new StateInputs("legacy", "current", "history-b");

        assertEquals(first, same);
        assertEquals(first.hashCode(), same.hashCode());
        assertNotEquals(first, differentHistory);
        assertNotEquals(first, new StateInputs("legacy-2", "current", "history-a"));
        assertNotEquals(first, new StateInputs("legacy", "current-2", "history-a"));
    }

    @Test
    void t11EmptyCommitWithoutConfigIsUnchangedAndCreatesNothing()
            throws IOException {
        StateInputs expected = repository().readStateInputs();

        CommitResult result = repository().commitMigrationIfUnchanged(
                expected, ModStateSnapshot.empty(), ModStateMigrationHistory.empty());

        assertEquals(CommitResult.UNCHANGED, result);
        assertFalse(Files.exists(settingsFile(dataDirectory)));
        if (Files.exists(dataDirectory)) {
            assertTrue(directoryEntries(dataDirectory).isEmpty());
        }
    }

    @Test
    void t12FirstSnapshotOnlyCommitWritesOnlySnapshotProperty()
            throws IOException {
        StateInputs expected = repository().readStateInputs();
        ModStateSnapshot next = nonEmptySnapshot("t12/mods");

        CommitResult result = repository().commitMigrationIfUnchanged(
                expected, next, ModStateMigrationHistory.empty());

        assertEquals(CommitResult.WRITTEN, result);
        Properties loaded = loadStrict(dataDirectory);
        assertEquals(Set.of(SettingsSchema.MOD_STATE_SNAPSHOT_KEY),
                loaded.stringPropertyNames());
        assertEquals(next, currentOrDefault(dataDirectory));
        assertEquals(ModStateMigrationHistoryCodec.Status.ABSENT,
                repository().readStateInputs().history().status());
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t13FirstHistoryOnlyCommitWritesOnlyHistoryProperty()
            throws IOException {
        StateInputs expected = repository().readStateInputs();
        ModStateMigrationHistory additions = history(
                entry("instance-a", "old.jar"));

        CommitResult result = repository().commitMigrationIfUnchanged(
                expected, ModStateSnapshot.empty(), additions);

        assertEquals(CommitResult.WRITTEN, result);
        Properties loaded = loadStrict(dataDirectory);
        assertEquals(Set.of(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY),
                loaded.stringPropertyNames());
        assertEquals(ModStateSnapshotCodec.Status.ABSENT,
                repository().readStateInputs().current().status());
        assertEquals(additions, historyOrDefault(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
    }

    @Test
    void t14FirstJointCommitWritesBothProperties() throws IOException {
        StateInputs expected = repository().readStateInputs();
        ModStateSnapshot next = nonEmptySnapshot("t14/mods");
        ModStateMigrationHistory additions = history(
                entry("instance-a", "old.jar"));

        CommitResult result = repository().commitMigrationIfUnchanged(
                expected, next, additions);

        assertEquals(CommitResult.WRITTEN, result);
        Properties loaded = loadStrict(dataDirectory);
        assertEquals(Set.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY),
                loaded.stringPropertyNames());
        assertEquals(next, currentOrDefault(dataDirectory));
        assertEquals(additions, historyOrDefault(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t15ExistingConfigSnapshotOnlyChangeKeepsHistoryRaw() throws IOException {
        ModStateSnapshot oldSnapshot = nonEmptySnapshot("t15/old/mods");
        ModStateMigrationHistory oldHistory = history(
                entry("instance-a", "old.jar"));
        String canonical =
                ModStateMigrationHistoryCodec.encode(oldHistory);
        String oldHistoryRaw = "{ " + canonical.substring(1);
        assertNotEquals(canonical, oldHistoryRaw);
        ModStateMigrationHistoryCodec.Decoded decoded =
                ModStateMigrationHistoryCodec.decode(oldHistoryRaw);
        assertEquals(
                ModStateMigrationHistoryCodec.Status.VALID,
                decoded.status());
        assertEquals(oldHistory, decoded.history().orElseThrow());
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096",
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                ModStateSnapshotCodec.encode(oldSnapshot),
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, oldHistoryRaw));
        byte[] before = readSettings(dataDirectory);
        StateInputs expected = repository().readStateInputs();
        assertEquals(oldHistoryRaw, expected.historyRaw());
        ModStateSnapshot next = snapshot(
                key("t15/new/mods", "new.jar"), ModEnabledState.DISABLED);

        CommitResult result = repository().commitMigrationIfUnchanged(
                expected, next, ModStateMigrationHistory.empty());

        assertEquals(CommitResult.WRITTEN, result);
        assertEquals(next, currentOrDefault(dataDirectory));
        assertEquals(oldHistoryRaw, loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertNotEquals(canonical, loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertEquals(1, backupFiles(dataDirectory).size());
        assertArrayEquals(before,
                Files.readAllBytes(backupFiles(dataDirectory).get(0)));
    }

    @Test
    void t16ExistingConfigHistoryOnlyChangeKeepsSnapshotRaw() throws IOException {
        ModStateSnapshot oldSnapshot = nonEmptySnapshot("t16/mods");
        String canonical = ModStateSnapshotCodec.encode(oldSnapshot);
        String oldSnapshotRaw = "{ " + canonical.substring(1);
        assertNotEquals(canonical, oldSnapshotRaw);
        ModStateSnapshotCodec.Decoded decoded =
                ModStateSnapshotCodec.decode(oldSnapshotRaw);
        assertEquals(
                ModStateSnapshotCodec.Status.VALID,
                decoded.status());
        assertEquals(oldSnapshot, decoded.snapshot().orElseThrow());
        ModStateMigrationHistory oldHistory = history(
                entry("instance-a", "old.jar"));
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096",
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, oldSnapshotRaw,
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                ModStateMigrationHistoryCodec.encode(oldHistory)));
        byte[] before = readSettings(dataDirectory);
        StateInputs expected = repository().readStateInputs();
        assertEquals(oldSnapshotRaw, expected.currentRaw());
        ModStateMigrationHistory additions = history(
                entry("instance-b", "new.jar"));

        CommitResult result = repository().commitMigrationIfUnchanged(
                expected, oldSnapshot, additions);

        assertEquals(CommitResult.WRITTEN, result);
        assertEquals(oldSnapshotRaw, loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertNotEquals(canonical, loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertEquals(oldHistory.withAll(additions.processed()),
                historyOrDefault(dataDirectory));
        assertEquals(1, backupFiles(dataDirectory).size());
        assertArrayEquals(before,
                Files.readAllBytes(backupFiles(dataDirectory).get(0)));
    }

    @Test
    void t17ExistingConfigJointChangeWritesBoth() throws IOException {
        ModStateSnapshot oldSnapshot = nonEmptySnapshot("t17/old/mods");
        ModStateMigrationHistory oldHistory = history(
                entry("instance-a", "old.jar"));
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096",
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                ModStateSnapshotCodec.encode(oldSnapshot),
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                ModStateMigrationHistoryCodec.encode(oldHistory)));
        StateInputs expected = repository().readStateInputs();
        ModStateSnapshot next = nonEmptySnapshot("t17/new/mods");
        ModStateMigrationHistory additions = history(
                entry("instance-b", "new.jar"));

        CommitResult result = repository().commitMigrationIfUnchanged(
                expected, next, additions);

        assertEquals(CommitResult.WRITTEN, result);
        assertEquals(next, currentOrDefault(dataDirectory));
        assertEquals(oldHistory.withAll(additions.processed()),
                historyOrDefault(dataDirectory));
        assertEquals(1, backupFiles(dataDirectory).size());
    }

    @Test
    void t18ExistingConfigUnchangedCommitDoesNotRewrite() throws IOException {
        ModStateSnapshot current = nonEmptySnapshot("t18/mods");
        ModStateMigrationHistory currentHistory = history(
                entry("instance-a", "old.jar"));
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096",
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                ModStateSnapshotCodec.encode(current),
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                ModStateMigrationHistoryCodec.encode(currentHistory)));
        byte[] before = readSettings(dataDirectory);
        StateInputs expected = repository().readStateInputs();

        CommitResult result = repository().commitMigrationIfUnchanged(
                expected, current, ModStateMigrationHistory.empty());

        assertEquals(CommitResult.UNCHANGED, result);
        assertArrayEquals(before, readSettings(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t19RepeatedIdenticalCommitIsUnchangedAfterRefresh() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        ModStateSettingsRepository repository = repository();
        ModStateSnapshot next = nonEmptySnapshot("t19/mods");
        ModStateMigrationHistory additions = history(
                entry("instance-a", "old.jar"));

        assertEquals(CommitResult.WRITTEN,
                repository.commitMigrationIfUnchanged(
                        repository.readStateInputs(), next, additions));
        assertEquals(1, backupFiles(dataDirectory).size());

        CommitResult second = repository.commitMigrationIfUnchanged(
                repository.readStateInputs(), next, additions);

        assertEquals(CommitResult.UNCHANGED, second);
        assertEquals(1, backupFiles(dataDirectory).size());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t20EmptySubmitWithOnlyUnrelatedSettingKeepsExactBytes() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings(dataDirectory);
        StateInputs expected = repository().readStateInputs();

        CommitResult result = repository().commitMigrationIfUnchanged(
                expected, ModStateSnapshot.empty(), ModStateMigrationHistory.empty());

        assertEquals(CommitResult.UNCHANGED, result);
        assertArrayEquals(before, readSettings(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t21AppendingNewHistoryKeepsExistingHistory() throws IOException {
        LegacyModEntryKey first = entry("instance-a", "old.jar");
        LegacyModEntryKey second = entry("instance-b", "old.jar");
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                encodeHistory(history(first))));
        StateInputs expected = repository().readStateInputs();

        CommitResult result = repository().commitMigrationIfUnchanged(
                expected, ModStateSnapshot.empty(), history(second));

        assertEquals(CommitResult.WRITTEN, result);
        assertEquals(history(first, second), historyOrDefault(dataDirectory));
    }

    @Test
    void t22AppendingExistingHistoryIsUnchanged() throws IOException {
        LegacyModEntryKey first = entry("instance-a", "old.jar");
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                encodeHistory(history(first))));
        byte[] before = readSettings(dataDirectory);
        StateInputs expected = repository().readStateInputs();

        CommitResult result = repository().commitMigrationIfUnchanged(
                expected, ModStateSnapshot.empty(), history(first));

        assertEquals(CommitResult.UNCHANGED, result);
        assertArrayEquals(before, readSettings(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
    }

    @Test
    void t23AppendingExistingAndNewHistoryKeepsOnlyTwoIdentities()
            throws IOException {
        LegacyModEntryKey first = entry("instance-a", "old.jar");
        LegacyModEntryKey second = entry("instance-b", "old.jar");
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                encodeHistory(history(first))));
        StateInputs expected = repository().readStateInputs();

        CommitResult result = repository().commitMigrationIfUnchanged(
                expected, ModStateSnapshot.empty(), history(first, second));

        assertEquals(CommitResult.WRITTEN, result);
        ModStateMigrationHistory reloaded = historyOrDefault(dataDirectory);
        assertEquals(2, reloaded.size());
        assertEquals(history(first, second), reloaded);
    }

    @Test
    void t24EmptyAdditionsNeverClearExistingHistory() throws IOException {
        ModStateMigrationHistory existing = history(
                entry("instance-a", "old.jar"),
                entry("instance-b", "old.jar"));
        String raw = encodeHistory(existing);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, raw));
        StateInputs expected = repository().readStateInputs();

        CommitResult result = repository().commitMigrationIfUnchanged(
                expected, ModStateSnapshot.empty(), ModStateMigrationHistory.empty());

        assertEquals(CommitResult.UNCHANGED, result);
        assertEquals(raw, loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertEquals(existing, historyOrDefault(dataDirectory));
    }

    @Test
    void t25ReplacingNonEmptySnapshotWithEmptyKeepsHistory() throws IOException {
        ModStateSnapshot snapshot = nonEmptySnapshot("t25/mods");
        ModStateMigrationHistory existingHistory = history(
                entry("instance-a", "old.jar"));
        String historyRaw = encodeHistory(existingHistory);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096",
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                ModStateSnapshotCodec.encode(snapshot),
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, historyRaw));
        StateInputs expected = repository().readStateInputs();

        CommitResult result = repository().commitMigrationIfUnchanged(
                expected, ModStateSnapshot.empty(), ModStateMigrationHistory.empty());

        assertEquals(CommitResult.WRITTEN, result);
        assertEquals(ModStateSnapshotCodec.Status.VALID,
                repository().readStateInputs().current().status());
        assertTrue(currentOrDefault(dataDirectory).isEmpty());
        assertEquals(historyRaw, loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertEquals(existingHistory, historyOrDefault(dataDirectory));
        assertEquals(1, backupFiles(dataDirectory).size());
    }

    @Test
    void t26SameInstanceDifferentFilesProduceTwoHistoryIdentities()
            throws IOException {
        StateInputs expected = repository().readStateInputs();
        ModStateMigrationHistory additions = history(
                entry("instance-a", "old.jar"),
                entry("instance-a", "new.jar"));

        assertEquals(CommitResult.WRITTEN,
                repository().commitMigrationIfUnchanged(
                        expected, ModStateSnapshot.empty(), additions));

        ModStateMigrationHistory reloaded = historyOrDefault(dataDirectory);
        assertEquals(2, reloaded.size());
        assertTrue(reloaded.contains(entry("instance-a", "old.jar")));
        assertTrue(reloaded.contains(entry("instance-a", "new.jar")));
    }

    @Test
    void t27DifferentInstancesSameFileProduceTwoHistoryIdentities()
            throws IOException {
        StateInputs expected = repository().readStateInputs();
        ModStateMigrationHistory additions = history(
                entry("instance-a", "old.jar"),
                entry("instance-b", "old.jar"));

        assertEquals(CommitResult.WRITTEN,
                repository().commitMigrationIfUnchanged(
                        expected, ModStateSnapshot.empty(), additions));

        ModStateMigrationHistory reloaded = historyOrDefault(dataDirectory);
        assertEquals(2, reloaded.size());
        assertTrue(reloaded.contains(entry("instance-a", "old.jar")));
        assertTrue(reloaded.contains(entry("instance-b", "old.jar")));
    }

    @Test
    void t28TwoHistoryIdentitiesForOneActualModStateAreBothKept()
            throws IOException {
        StateInputs expected = repository().readStateInputs();
        ModStateSnapshot next = snapshot(
                key("t28/mods", "old.jar"), ModEnabledState.DISABLED);
        ModStateMigrationHistory additions = history(
                entry("instance-a", "old.jar"),
                entry("instance-b", "old.jar"));

        assertEquals(CommitResult.WRITTEN,
                repository().commitMigrationIfUnchanged(
                        expected, next, additions));

        assertEquals(1, currentOrDefault(dataDirectory).size());
        assertEquals(2, historyOrDefault(dataDirectory).size());
        assertEquals(additions, historyOrDefault(dataDirectory));
    }

    @Test
    void t29UnicodeAndCombiningHistoryIdentitiesSurviveRoundTrip()
            throws IOException {
        StateInputs expected = repository().readStateInputs();
        ModStateMigrationHistory additions = history(
                entry("实例-中文", "中文.jar"),
                entry("instance-😀", "😀.jar"),
                entry("é", "é.jar"),
                entry("e\u0301", "e\u0301.jar"));

        assertEquals(CommitResult.WRITTEN,
                repository().commitMigrationIfUnchanged(
                        expected, ModStateSnapshot.empty(), additions));

        ModStateMigrationHistory reloaded = historyOrDefault(dataDirectory);
        assertEquals(4, reloaded.size());
        assertEquals(additions, reloaded);
        assertNotNull(loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
    }

    @Test
    void t30SpacesQuotesBackslashesAndNewlinesRoundTrip() throws IOException {
        String tricky = "a\"b\\c\nd\te";
        LegacyModEntryKey spaced = entry(" legacy ", "old.jar");
        LegacyModEntryKey escaped = entry(tricky, "old.jar");
        StateInputs expected = repository().readStateInputs();

        assertEquals(CommitResult.WRITTEN,
                repository().commitMigrationIfUnchanged(
                        expected,
                        ModStateSnapshot.empty(),
                        history(spaced, escaped)));

        ModStateMigrationHistory reloaded = historyOrDefault(dataDirectory);
        assertEquals(2, reloaded.size());
        assertTrue(reloaded.contains(spaced));
        assertTrue(reloaded.contains(escaped));
        assertEquals(tricky, reloaded.processed().stream()
                .filter(item -> item.legacyFileName().equals("old.jar"))
                .map(LegacyModEntryKey::legacyInstanceKey)
                .filter(value -> value.startsWith("a\""))
                .findFirst()
                .orElseThrow());
    }

    @Test
    void t31HistoryNotInLegacyDisabledModsIsStillPreserved() throws IOException {
        ModStateMigrationHistory existing = history(
                entry("removed-instance", "removed.jar"));
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                encodeHistory(existing)));
        StateInputs expected = repository().readStateInputs();

        assertEquals(CommitResult.WRITTEN,
                repository().commitMigrationIfUnchanged(
                        expected,
                        nonEmptySnapshot("t31/mods"),
                        ModStateMigrationHistory.empty()));

        assertEquals(existing, historyOrDefault(dataDirectory));
        assertNull(loadStrict(dataDirectory)
                .getProperty(SettingsSchema.DISABLED_MODS_KEY));
    }

    @Test
    void t32MissingFilesNeverClearHistoryIdentities() throws IOException {
        LegacyModEntryKey missing = entry("instance-a", "missing.jar");
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                encodeHistory(history(missing))));
        StateInputs expected = repository().readStateInputs();

        assertEquals(CommitResult.WRITTEN,
                repository().commitMigrationIfUnchanged(
                        expected,
                        nonEmptySnapshot("t32/mods"),
                        ModStateMigrationHistory.empty()));

        assertTrue(historyOrDefault(dataDirectory).contains(missing));
    }

    @Test
    void t33LegacyChangeAfterExpectedReadIsStale() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        StateInputs expected = repository().readStateInputs();
        String newLegacy = legacyEntry(
                dataDirectory.resolve("t33/game"), "A", "old.jar");
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.DISABLED_MODS_KEY, newLegacy));

        assertStaleWithoutWrite(
                expected, ModStateSnapshot.empty(), ModStateMigrationHistory.empty());

        assertEquals(newLegacy, loadStrict(dataDirectory)
                .getProperty(SettingsSchema.DISABLED_MODS_KEY));
        assertNull(loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
    }

    @Test
    void t34SnapshotChangeAfterExpectedReadIsStale() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        StateInputs expected = repository().readStateInputs();
        String newSnapshot = ModStateSnapshotCodec.encode(
                nonEmptySnapshot("t34/mods"));
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, newSnapshot));

        assertStaleWithoutWrite(
                expected, ModStateSnapshot.empty(), ModStateMigrationHistory.empty());

        assertEquals(newSnapshot, loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
    }

    @Test
    void t35HistoryChangeAfterExpectedReadIsStale() throws IOException {
        String initialHistory = encodeHistory(history(
                entry("instance-a", "old.jar")));
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, initialHistory));
        StateInputs expected = repository().readStateInputs();
        String changedHistory = encodeHistory(history(
                entry("instance-b", "other.jar")));
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, changedHistory));

        assertStaleWithoutWrite(
                expected, ModStateSnapshot.empty(), ModStateMigrationHistory.empty());

        assertEquals(changedHistory, loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
    }

    @Test
    void t36HistoryMissingToPresentAfterExpectedReadIsStale() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        StateInputs expected = repository().readStateInputs();
        String newHistory = encodeHistory(history(
                entry("instance-a", "old.jar")));
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, newHistory));

        assertStaleWithoutWrite(
                expected, ModStateSnapshot.empty(), ModStateMigrationHistory.empty());
        assertEquals(newHistory, loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
    }

    @Test
    void t37HistoryPresentToMissingAfterExpectedReadIsStale() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                encodeHistory(history(entry("instance-a", "old.jar")))));
        StateInputs expected = repository().readStateInputs();
        storeAt(dataDirectory).update(properties ->
                properties.remove(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));

        assertStaleWithoutWrite(
                expected, ModStateSnapshot.empty(), ModStateMigrationHistory.empty());
        assertNull(loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
    }

    @Test
    void t38HistoryNullToEmptyStringIsStale() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        StateInputs expected = repository().readStateInputs();
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, ""));

        assertStaleWithoutWrite(
                expected, ModStateSnapshot.empty(), ModStateMigrationHistory.empty());
        assertEquals("", loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
    }

    @Test
    void t39EquivalentHistoryWhitespaceOrFieldOrderChangeIsStale()
            throws IOException {
        String canonical = "{\"version\":1,\"processed\":[]}";
        String reformatted = "{ \"processed\" : [], \"version\" : 1 }";
        ModStateMigrationHistoryCodec.Decoded canonicalDecoded =
                ModStateMigrationHistoryCodec.decode(canonical);
        ModStateMigrationHistoryCodec.Decoded reformattedDecoded =
                ModStateMigrationHistoryCodec.decode(reformatted);
        assertEquals(ModStateMigrationHistoryCodec.Status.VALID,
                canonicalDecoded.status());
        assertEquals(ModStateMigrationHistoryCodec.Status.VALID,
                reformattedDecoded.status());
        assertEquals(canonicalDecoded.history().orElseThrow(),
                reformattedDecoded.history().orElseThrow());
        assertNotEquals(canonical, reformatted);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, canonical));
        StateInputs expected = repository().readStateInputs();
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, reformatted));

        assertStaleWithoutWrite(
                expected, ModStateSnapshot.empty(), ModStateMigrationHistory.empty());
        assertEquals(reformatted, loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
    }

    @Test
    void t40HistoryEntryOrderChangeIsStale() throws IOException {
        LegacyModEntryKey first = entry("instance-a", "a.jar");
        LegacyModEntryKey second = entry("instance-b", "b.jar");
        String rawAB = historyDocument(
                historyEntryJson(first), historyEntryJson(second));
        String rawBA = historyDocument(
                historyEntryJson(second), historyEntryJson(first));
        assertNotEquals(rawAB, rawBA);
        ModStateMigrationHistoryCodec.Decoded decodedAB =
                ModStateMigrationHistoryCodec.decode(rawAB);
        ModStateMigrationHistoryCodec.Decoded decodedBA =
                ModStateMigrationHistoryCodec.decode(rawBA);
        assertEquals(ModStateMigrationHistoryCodec.Status.VALID, decodedAB.status());
        assertEquals(ModStateMigrationHistoryCodec.Status.VALID, decodedBA.status());
        assertEquals(decodedAB.history().orElseThrow(),
                decodedBA.history().orElseThrow());
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, rawAB));
        StateInputs expected = repository().readStateInputs();
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, rawBA));

        assertStaleWithoutWrite(
                expected, ModStateSnapshot.empty(), ModStateMigrationHistory.empty());
        assertEquals(rawBA, loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
    }

    @Test
    void t41HistoryBecomingInvalidJsonAfterReadIsStale() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                encodeHistory(history(entry("instance-a", "old.jar")))));
        StateInputs expected = repository().readStateInputs();
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, "{not-json"));

        assertStaleWithoutWrite(
                expected, ModStateSnapshot.empty(), ModStateMigrationHistory.empty());
        assertEquals("{not-json", loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertEquals(ModStateMigrationHistoryCodec.Status.INVALID,
                repository().readStateInputs().history().status());
    }

    @Test
    void t42HistoryBecomingFutureVersionAfterReadIsStale() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                encodeHistory(history(entry("instance-a", "old.jar")))));
        StateInputs expected = repository().readStateInputs();
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                "{\"version\":2}"));

        assertStaleWithoutWrite(
                expected, ModStateSnapshot.empty(), ModStateMigrationHistory.empty());
        assertEquals("{\"version\":2}", loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertEquals(ModStateMigrationHistoryCodec.Status.UNSUPPORTED_VERSION,
                repository().readStateInputs().history().status());
    }

    @Test
    void t43AllThreeProtectedPropertiesChangedAfterReadIsStale()
            throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        StateInputs expected = repository().readStateInputs();
        String newLegacy = legacyEntry(
                dataDirectory.resolve("t43/game"), "A", "old.jar");
        String newSnapshot = ModStateSnapshotCodec.encode(
                nonEmptySnapshot("t43/mods"));
        String newHistory = encodeHistory(history(
                entry("instance-a", "old.jar")));
        storeAt(dataDirectory).update(properties -> {
            properties.setProperty(SettingsSchema.DISABLED_MODS_KEY, newLegacy);
            properties.setProperty(
                    SettingsSchema.MOD_STATE_SNAPSHOT_KEY, newSnapshot);
            properties.setProperty(
                    SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, newHistory);
        });

        assertStaleWithoutWrite(
                expected, ModStateSnapshot.empty(), ModStateMigrationHistory.empty());
        Properties loaded = loadStrict(dataDirectory);
        assertEquals(newLegacy, loaded.getProperty(SettingsSchema.DISABLED_MODS_KEY));
        assertEquals(newSnapshot, loaded.getProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertEquals(newHistory, loaded.getProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
    }

    @Test
    void t44UnrelatedSettingChangeAllowsCommitAndIsPreserved() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        StateInputs expected = repository().readStateInputs();
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.MAX_MEMORY_KEY, "8192"));
        ModStateSnapshot next = nonEmptySnapshot("t44/mods");
        ModStateMigrationHistory additions = history(
                entry("instance-a", "old.jar"));

        CommitResult result = repository().commitMigrationIfUnchanged(
                expected, next, additions);

        assertEquals(CommitResult.WRITTEN, result);
        assertEquals("8192", loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MAX_MEMORY_KEY));
        assertEquals(next, currentOrDefault(dataDirectory));
        assertEquals(additions, historyOrDefault(dataDirectory));
    }

    @Test
    void t45StaleCreatesNoBackupTemporaryOrProtectedChanges() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        StateInputs expected = repository().readStateInputs();
        String newLegacy = legacyEntry(
                dataDirectory.resolve("t45/game"), "A", "old.jar");
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.DISABLED_MODS_KEY, newLegacy));
        byte[] afterMutation = readSettings(dataDirectory);

        CommitResult result = repository().commitMigrationIfUnchanged(
                expected, ModStateSnapshot.empty(), ModStateMigrationHistory.empty());

        assertEquals(CommitResult.STALE, result);
        assertArrayEquals(afterMutation, readSettings(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
        Properties loaded = loadStrict(dataDirectory);
        assertEquals(newLegacy, loaded.getProperty(SettingsSchema.DISABLED_MODS_KEY));
        assertNull(loaded.getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertNull(loaded.getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
    }

    @Test
    void t46TwoArgumentExpectedMismatchesExistingHistory() throws IOException {
        String historyRaw = encodeHistory(history(
                entry("instance-a", "old.jar")));
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, historyRaw));
        StateInputs twoArgumentExpected = new StateInputs(null, null);
        byte[] before = readSettings(dataDirectory);

        CommitResult result = repository().commitSnapshotIfUnchanged(
                twoArgumentExpected, nonEmptySnapshot("t46/mods"));

        assertEquals(CommitResult.STALE, result);
        assertArrayEquals(before, readSettings(dataDirectory));
        assertEquals(historyRaw, loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t47OldSnapshotCommitDetectsHistoryChangeAsStale() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        StateInputs expected = repository().readStateInputs();
        String historyRaw = encodeHistory(history(
                entry("instance-a", "old.jar")));
        storeAt(dataDirectory).update(properties -> properties.setProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, historyRaw));
        byte[] afterMutation = readSettings(dataDirectory);

        CommitResult result = repository().commitSnapshotIfUnchanged(
                expected, nonEmptySnapshot("t47/mods"));

        assertEquals(CommitResult.STALE, result);
        assertArrayEquals(afterMutation, readSettings(dataDirectory));
        assertEquals(historyRaw, loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertNull(loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t48InvalidHistoryRejectsJointCommit() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, "{not-json"));
        byte[] before = readSettings(dataDirectory);
        StateInputs expected = repository().readStateInputs();
        assertEquals(ModStateMigrationHistoryCodec.Status.INVALID,
                expected.history().status());

        assertRejectedWithoutSideEffects(
                before,
                expected,
                nonEmptySnapshot("t48/mods"),
                history(entry("instance-a", "old.jar")),
                "Mod 迁移历史配置损坏");
    }

    @Test
    void t49FutureHistoryVersionRejectsJointCommit() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, "{\"version\":2}"));
        byte[] before = readSettings(dataDirectory);
        StateInputs expected = repository().readStateInputs();
        assertEquals(ModStateMigrationHistoryCodec.Status.UNSUPPORTED_VERSION,
                expected.history().status());

        assertRejectedWithoutSideEffects(
                before,
                expected,
                nonEmptySnapshot("t49/mods"),
                history(entry("instance-a", "old.jar")),
                "Mod 迁移历史配置版本不受支持");
    }

    @Test
    void t50DuplicateHistoryIdentityRejectsJointCommit() throws IOException {
        String duplicate = historyDocument(
                historyEntryJson(entry("instance-a", "old.jar")),
                historyEntryJson(entry("instance-a", "old.jar")));
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, duplicate));
        byte[] before = readSettings(dataDirectory);
        StateInputs expected = repository().readStateInputs();
        assertEquals(ModStateMigrationHistoryCodec.Status.INVALID,
                expected.history().status());
        assertTrue(expected.history().problems().stream()
                .anyMatch(problem -> problem.contains("重复历史记录")));

        assertRejectedWithoutSideEffects(
                before,
                expected,
                nonEmptySnapshot("t50/mods"),
                history(entry("instance-b", "new.jar")),
                "Mod 迁移历史配置损坏");
    }

    @Test
    void t51IllegalHistoryIdentityRejectsJointCommit() throws IOException {
        String illegal = historyDocument(
                "{\"legacyInstanceKey\":\"instance-a\","
                        + "\"legacyFileName\":\"../old.jar\"}");
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, illegal));
        byte[] before = readSettings(dataDirectory);
        StateInputs expected = repository().readStateInputs();
        assertEquals(ModStateMigrationHistoryCodec.Status.INVALID,
                expected.history().status());

        assertRejectedWithoutSideEffects(
                before,
                expected,
                nonEmptySnapshot("t51/mods"),
                history(entry("instance-b", "new.jar")),
                "Mod 迁移历史配置损坏");
    }

    @Test
    void t52DamagedHistoryRejectsEvenEmptyCommit() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, "{not-json"));
        byte[] before = readSettings(dataDirectory);
        StateInputs expected = repository().readStateInputs();

        assertRejectedWithoutSideEffects(
                before,
                expected,
                ModStateSnapshot.empty(),
                ModStateMigrationHistory.empty(),
                "Mod 迁移历史配置损坏");
    }

    @Test
    void t53OldSnapshotCommitRejectsDamagedHistory() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, "{not-json"));
        byte[] before = readSettings(dataDirectory);
        StateInputs expected = repository().readStateInputs();

        IOException failure = assertThrows(IOException.class,
                () -> repository().commitSnapshotIfUnchanged(
                        expected, nonEmptySnapshot("t53/mods")));

        assertTrue(failure.getMessage().contains("Mod 迁移历史配置损坏"),
                failure.getMessage());
        assertArrayEquals(before, readSettings(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t54OldSnapshotCommitRejectsFutureHistoryVersion() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, "{\"version\":2}"));
        byte[] before = readSettings(dataDirectory);
        StateInputs expected = repository().readStateInputs();

        IOException failure = assertThrows(IOException.class,
                () -> repository().commitSnapshotIfUnchanged(
                        expected, nonEmptySnapshot("t54/mods")));

        assertTrue(failure.getMessage().contains("版本不受支持"),
                failure.getMessage());
        assertArrayEquals(before, readSettings(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t55PartialLegacyStateRejectsJointCommit() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.DISABLED_MODS_KEY,
                "{\"bad\":null,\"good\":[\"old.jar\"]}"));
        byte[] before = readSettings(dataDirectory);
        StateInputs expected = repository().readStateInputs();
        assertEquals(LegacyModStateCodec.Status.PARTIAL,
                expected.legacy().status());

        assertRejectedWithoutSideEffects(
                before,
                expected,
                nonEmptySnapshot("t55/mods"),
                history(entry("instance-a", "old.jar")),
                "部分损坏");
    }

    @Test
    void t56InvalidSnapshotRejectsJointCommit() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                "{\"version\":1,\"entries\":\"bad\"}"));
        byte[] before = readSettings(dataDirectory);
        StateInputs expected = repository().readStateInputs();
        assertEquals(ModStateSnapshotCodec.Status.INVALID,
                expected.current().status());

        assertRejectedWithoutSideEffects(
                before,
                expected,
                ModStateSnapshot.empty(),
                history(entry("instance-a", "old.jar")),
                "新 Mod 状态配置损坏");
    }

    @Test
    void t57UnsupportedSnapshotVersionRejectsJointCommit() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                "{\"version\":2,\"entries\":[]}"));
        byte[] before = readSettings(dataDirectory);
        StateInputs expected = repository().readStateInputs();
        assertEquals(ModStateSnapshotCodec.Status.UNSUPPORTED_VERSION,
                expected.current().status());

        assertRejectedWithoutSideEffects(
                before,
                expected,
                ModStateSnapshot.empty(),
                history(entry("instance-a", "old.jar")),
                "版本不受支持");
    }

    @Test
    void t58DuplicateHistoryPropertyIsRejectedByReadAndCommit()
            throws IOException {
        String line = SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY
                + "={\"version\":1,\"processed\":[]}\n";
        writeRaw(dataDirectory, line + line);
        byte[] before = readSettings(dataDirectory);

        assertThrows(IOException.class, () -> repository().readStateInputs());
        assertThrows(IOException.class, () -> repository().commitMigrationIfUnchanged(
                new StateInputs(null, null, null),
                ModStateSnapshot.empty(),
                ModStateMigrationHistory.empty()));

        assertArrayEquals(before, readSettings(dataDirectory));
        assertEquals(List.of("settings.properties"), directoryEntries(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t59JointChangeCreatesSingleExactBackup() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings(dataDirectory);
        StateInputs expected = repository().readStateInputs();
        ModStateSnapshot next = nonEmptySnapshot("t59/mods");
        ModStateMigrationHistory additions = history(
                entry("instance-a", "old.jar"));

        assertEquals(CommitResult.WRITTEN,
                repository().commitMigrationIfUnchanged(
                        expected, next, additions));

        assertEquals(1, backupFiles(dataDirectory).size());
        assertArrayEquals(before,
                Files.readAllBytes(backupFiles(dataDirectory).get(0)));
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
        assertEquals(next, currentOrDefault(dataDirectory));
        assertEquals(additions, historyOrDefault(dataDirectory));
    }

    @Test
    void t60BackupPreservesCommentsUnicodeEscapesAndMixedLineEndings()
            throws IOException {
        String content = "# CAML settings\r\n"
                + "maxMemoryMb=4096\n"
                + "unknownKey=keep-me\r\n"
                + "unknownUnicode=\\u4e2d\\u6587\r\n";
        writeRaw(dataDirectory, content);
        byte[] before = readSettings(dataDirectory);
        StateInputs expected = repository().readStateInputs();
        ModStateSnapshot next = nonEmptySnapshot("t60/mods");
        ModStateMigrationHistory additions = history(
                entry("instance-a", "old.jar"));

        assertEquals(CommitResult.WRITTEN,
                repository().commitMigrationIfUnchanged(
                        expected, next, additions));

        assertEquals(1, backupFiles(dataDirectory).size());
        assertArrayEquals(before,
                Files.readAllBytes(backupFiles(dataDirectory).get(0)));
        Properties loaded = loadStrict(dataDirectory);
        assertEquals("4096", loaded.getProperty(SettingsSchema.MAX_MEMORY_KEY));
        assertEquals("keep-me", loaded.getProperty("unknownKey"));
        assertEquals("中文", loaded.getProperty("unknownUnicode"));
        assertEquals(next, currentOrDefault(dataDirectory));
        assertEquals(additions, historyOrDefault(dataDirectory));
    }

    @Test
    void t61SingleStrictPublicationContainsBothNewProperties() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        AtomicInteger publishCalls = new AtomicInteger();
        List<byte[]> publishedContents = new ArrayList<>();
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    publishCalls.incrementAndGet();
                    publishedContents.add(Files.readAllBytes(source));
                    Files.move(
                            source,
                            target,
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                },
                ModStateMigrationPersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        StateInputs expected = repository.readStateInputs();
        ModStateSnapshot next = nonEmptySnapshot("t61/mods");
        ModStateMigrationHistory additions = history(
                entry("instance-a", "old.jar"));

        assertEquals(CommitResult.WRITTEN,
                repository.commitMigrationIfUnchanged(expected, next, additions));

        assertEquals(1, publishCalls.get());
        Properties published = new Properties();
        published.load(new ByteArrayInputStream(publishedContents.get(0)));
        String snapshotRaw = published.getProperty(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY);
        String historyRaw = published.getProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY);
        assertNotNull(snapshotRaw);
        assertNotNull(historyRaw);
        ModStateSnapshotCodec.Decoded decodedSnapshot =
                ModStateSnapshotCodec.decode(snapshotRaw);
        assertEquals(ModStateSnapshotCodec.Status.VALID,
                decodedSnapshot.status());
        assertEquals(next, decodedSnapshot.snapshot().orElseThrow());
        ModStateMigrationHistoryCodec.Decoded decodedHistory =
                ModStateMigrationHistoryCodec.decode(historyRaw);
        assertEquals(ModStateMigrationHistoryCodec.Status.VALID,
                decodedHistory.status());
        assertEquals(additions, decodedHistory.history().orElseThrow());
    }

    @Test
    void t62BackupTargetCollisionPreservesOriginalAndHistoricalBackup()
            throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings(dataDirectory);
        Path collision = dataDirectory.resolve("historical-backup.bak");
        byte[] historical = "historical".getBytes(StandardCharsets.ISO_8859_1);
        Files.write(collision, historical);
        SettingsStore store = customStore(
                REAL_WRITER, REAL_PUBLISHER, settings -> collision);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        StateInputs expected = repository.readStateInputs();

        assertThrows(IOException.class, () -> repository.commitMigrationIfUnchanged(
                expected,
                nonEmptySnapshot("t62/mods"),
                history(entry("instance-a", "old.jar"))));

        assertArrayEquals(before, readSettings(dataDirectory));
        assertArrayEquals(historical, Files.readAllBytes(collision));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
        Properties loaded = loadStrict(dataDirectory);
        assertNull(loaded.getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertNull(loaded.getProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
    }

    @Test
    void t63BackupTemporaryWriteFailureLeavesConfigUntouched() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings(dataDirectory);
        IOException injected = new IOException("backup-write-failure");
        SettingsStore store = customStore(
                (file, content) -> {
                    throw injected;
                },
                REAL_PUBLISHER,
                ModStateMigrationPersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        StateInputs expected = repository.readStateInputs();

        IOException failure = assertThrows(IOException.class,
                () -> repository.commitMigrationIfUnchanged(
                        expected,
                        nonEmptySnapshot("t63/mods"),
                        history(entry("instance-a", "old.jar"))));

        assertSame(injected, failure);
        assertArrayEquals(before, readSettings(dataDirectory));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
        assertNull(loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertNull(loadStrict(dataDirectory)
                .getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
    }

    @Test
    void t64StrictTemporaryWriteFailureKeepsBackupAndOriginal() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings(dataDirectory);
        AtomicInteger writeCalls = new AtomicInteger();
        IOException injected = new IOException("strict-write-failure");
        SettingsStore store = customStore(
                (file, content) -> {
                    if (writeCalls.getAndIncrement() == 0) {
                        Files.write(file, content);
                    } else {
                        throw injected;
                    }
                },
                REAL_PUBLISHER,
                ModStateMigrationPersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        StateInputs expected = repository.readStateInputs();

        IOException failure = assertThrows(IOException.class,
                () -> repository.commitMigrationIfUnchanged(
                        expected,
                        nonEmptySnapshot("t64/mods"),
                        history(entry("instance-a", "old.jar"))));

        assertSame(injected, failure);
        assertArrayEquals(before, readSettings(dataDirectory));
        assertEquals(1, backupFiles(dataDirectory).size());
        assertArrayEquals(before,
                Files.readAllBytes(backupFiles(dataDirectory).get(0)));
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t65PublishIoFailureKeepsOldSnapshotAndHistory() throws IOException {
        ModStateSnapshot oldSnapshot = nonEmptySnapshot("t65/old/mods");
        ModStateMigrationHistory oldHistory = history(
                entry("old-instance", "old.jar"));
        assertPublishFailureKeepsOldState(
                "t65",
                oldSnapshot,
                oldHistory,
                new IOException("publish-failure"),
                IOException.class);
    }

    @Test
    void t66AtomicMoveNotSupportedPropagatesWithoutFallback() throws IOException {
        ModStateSnapshot oldSnapshot = nonEmptySnapshot("t66/old/mods");
        ModStateMigrationHistory oldHistory = history(
                entry("old-instance", "old.jar"));
        assertPublishFailureKeepsOldState(
                "t66",
                oldSnapshot,
                oldHistory,
                new AtomicMoveNotSupportedException("source", "target", "no-atomic"),
                AtomicMoveNotSupportedException.class);
    }

    @Test
    void t67AssertionErrorDuringPublishPreservesOldStateAndCleansTemp()
            throws IOException {
        ModStateSnapshot oldSnapshot = nonEmptySnapshot("t67/old/mods");
        ModStateMigrationHistory oldHistory = history(
                entry("old-instance", "old.jar"));
        assertPublishFailureKeepsOldState(
                "t67",
                oldSnapshot,
                oldHistory,
                new AssertionError("publish-error"),
                AssertionError.class);
    }

    @Test
    void t68RetryAfterPublishFailureSucceeds() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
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
                ModStateMigrationPersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        ModStateSnapshot next = nonEmptySnapshot("t68/mods");
        ModStateMigrationHistory additions = history(
                entry("instance-a", "old.jar"));

        assertSame(injected, assertThrows(IOException.class,
                () -> repository.commitMigrationIfUnchanged(
                        repository.readStateInputs(), next, additions)));
        assertArrayEquals(before, readSettings(dataDirectory));

        assertEquals(CommitResult.WRITTEN,
                repository.commitMigrationIfUnchanged(
                        repository.readStateInputs(), next, additions));
        assertEquals(next, currentOrDefault(dataDirectory));
        assertEquals(additions, historyOrDefault(dataDirectory));
        assertEquals(2, backupFiles(dataDirectory).size());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t69LossySnapshotEncodingPreventsHistoryOnlyWrite() throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings(dataDirectory);
        StateInputs expected = repository().readStateInputs();
        Path lossyDirectory = lossyDirectory(dataDirectory.resolve("t69-lossy-base"));
        ModStateSnapshot lossySnapshot = snapshot(
                ModStateKey.of(lossyDirectory, "old.jar"),
                ModEnabledState.ENABLED);
        ModStateMigrationHistory additions = history(
                entry("instance-a", "old.jar"));

        IOException failure = assertThrows(IOException.class,
                () -> repository().commitMigrationIfUnchanged(
                        expected, lossySnapshot, additions));

        assertInstanceOf(IllegalArgumentException.class, failure.getCause());
        assertArrayEquals(before, readSettings(dataDirectory));
        Properties loaded = loadStrict(dataDirectory);
        assertNull(loaded.getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertNull(loaded.getProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertTrue(backupFiles(dataDirectory).isEmpty());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    @Test
    void t70ConcurrentJointCommitsHaveSingleWinnerCombination()
            throws Exception {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        SettingsStore store = storeAt(dataDirectory);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        StateInputs expected = repository.readStateInputs();
        ModStateSnapshot firstSnapshot = nonEmptySnapshot("t70/a/mods");
        ModStateSnapshot secondSnapshot = nonEmptySnapshot("t70/b/mods");
        ModStateMigrationHistory firstHistory = history(
                entry("instance-a", "a.jar"));
        ModStateMigrationHistory secondHistory = history(
                entry("instance-b", "b.jar"));
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<CommitResult> first = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return repository.commitMigrationIfUnchanged(
                        expected, firstSnapshot, firstHistory);
            });
            Future<CommitResult> second = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return repository.commitMigrationIfUnchanged(
                        expected, secondSnapshot, secondHistory);
            });
            CommitResult firstResult = first.get(10, TimeUnit.SECONDS);
            CommitResult secondResult = second.get(10, TimeUnit.SECONDS);
            assertEquals(1, List.of(firstResult, secondResult).stream()
                    .filter(CommitResult.WRITTEN::equals).count());
            assertEquals(1, List.of(firstResult, secondResult).stream()
                    .filter(CommitResult.STALE::equals).count());
            boolean firstWon = firstResult == CommitResult.WRITTEN;
            ModStateSnapshot winnerSnapshot = firstWon
                    ? firstSnapshot : secondSnapshot;
            ModStateMigrationHistory winnerHistory = firstWon
                    ? firstHistory : secondHistory;
            assertEquals(winnerSnapshot, currentOrDefault(dataDirectory));
            assertEquals(winnerHistory, historyOrDefault(dataDirectory));
            assertEquals(1, backupFiles(dataDirectory).size());
            assertTrue(temporaryFiles(dataDirectory).isEmpty());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void t71TwoRepositoriesSharingStoreSerializeJointCommits()
            throws Exception {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        SettingsStore shared = storeAt(dataDirectory);
        ModStateSettingsRepository firstRepository =
                new ModStateSettingsRepository(shared);
        ModStateSettingsRepository secondRepository =
                new ModStateSettingsRepository(shared);
        StateInputs expected = firstRepository.readStateInputs();
        ModStateSnapshot firstSnapshot = nonEmptySnapshot("t71/a/mods");
        ModStateSnapshot secondSnapshot = nonEmptySnapshot("t71/b/mods");
        ModStateMigrationHistory firstHistory = history(
                entry("instance-a", "a.jar"));
        ModStateMigrationHistory secondHistory = history(
                entry("instance-b", "b.jar"));
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<CommitResult> first = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return firstRepository.commitMigrationIfUnchanged(
                        expected, firstSnapshot, firstHistory);
            });
            Future<CommitResult> second = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return secondRepository.commitMigrationIfUnchanged(
                        expected, secondSnapshot, secondHistory);
            });
            CommitResult firstResult = first.get(10, TimeUnit.SECONDS);
            CommitResult secondResult = second.get(10, TimeUnit.SECONDS);
            assertEquals(1, List.of(firstResult, secondResult).stream()
                    .filter(CommitResult.WRITTEN::equals).count());
            assertEquals(1, List.of(firstResult, secondResult).stream()
                    .filter(CommitResult.STALE::equals).count());
            boolean firstWon = firstResult == CommitResult.WRITTEN;
            ModStateSnapshot winnerSnapshot = firstWon
                    ? firstSnapshot : secondSnapshot;
            ModStateMigrationHistory winnerHistory = firstWon
                    ? firstHistory : secondHistory;
            assertEquals(winnerSnapshot, currentOrDefault(dataDirectory));
            assertEquals(winnerHistory, historyOrDefault(dataDirectory));
            assertEquals(1, backupFiles(dataDirectory).size());
            assertTrue(temporaryFiles(dataDirectory).isEmpty());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void t72JointCommitAndUnrelatedUpdatePreserveBoth() throws Exception {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        SettingsStore store = storeAt(dataDirectory);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        StateInputs expected = repository.readStateInputs();
        ModStateSnapshot next = nonEmptySnapshot("t72/mods");
        ModStateMigrationHistory additions = history(
                entry("instance-a", "old.jar"));
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<CommitResult> commit = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return repository.commitMigrationIfUnchanged(
                        expected, next, additions);
            });
            Future<?> update = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                store.update(properties -> properties.setProperty(
                        SettingsSchema.MAX_MEMORY_KEY, "8192"));
                return null;
            });
            CommitResult result = commit.get(10, TimeUnit.SECONDS);
            update.get(10, TimeUnit.SECONDS);
            assertEquals(CommitResult.WRITTEN, result);
            assertEquals("8192", store.loadStrict()
                    .getProperty(SettingsSchema.MAX_MEMORY_KEY));
            assertEquals(next, currentOrDefault(dataDirectory));
            assertEquals(additions, historyOrDefault(dataDirectory));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void t73HistoryUpdateAndOldSnapshotCommitRaceHaveSingleWinner()
            throws Exception {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        SettingsStore store = storeAt(dataDirectory);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        StateInputs expected = repository.readStateInputs();
        ModStateSnapshot nextSnapshot = nonEmptySnapshot("t73/mods");
        ModStateMigrationHistory nextHistory = history(
                entry("instance-a", "old.jar"));
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<CommitResult> snapshotCommit = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return repository.commitSnapshotIfUnchanged(expected, nextSnapshot);
            });
            Future<CommitResult> historyCommit = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return repository.commitMigrationIfUnchanged(
                        expected, ModStateSnapshot.empty(), nextHistory);
            });
            CommitResult snapshotResult = snapshotCommit.get(10, TimeUnit.SECONDS);
            CommitResult historyResult = historyCommit.get(10, TimeUnit.SECONDS);
            assertEquals(1, List.of(snapshotResult, historyResult).stream()
                    .filter(CommitResult.WRITTEN::equals).count());
            assertEquals(1, List.of(snapshotResult, historyResult).stream()
                    .filter(CommitResult.STALE::equals).count());
            Properties loaded = loadStrict(dataDirectory);
            if (snapshotResult == CommitResult.WRITTEN) {
                assertEquals(nextSnapshot, currentOrDefault(dataDirectory));
                assertNull(loaded.getProperty(
                        SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
            } else {
                assertEquals(nextHistory, historyOrDefault(dataDirectory));
                assertNull(loaded.getProperty(
                        SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
            }
            assertEquals(1, backupFiles(dataDirectory).size());
            assertTrue(temporaryFiles(dataDirectory).isEmpty());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void t74LegacyUpdatesLeaveSnapshotAndHistoryRawStringsUnchanged()
            throws IOException {
        Path game = dataDirectory.resolve("t74/game");
        ModStateSnapshot snapshot = nonEmptySnapshot("t74/mods");
        ModStateMigrationHistory history = history(
                entry("instance-a", "old.jar"));
        String snapshotRaw = encodeSnapshot(snapshot);
        String historyRaw = encodeHistory(history);
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096",
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, snapshotRaw,
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, historyRaw));
        ModStateSettingsRepository repository = repository();

        repository.setModDisabled(game, "A", "old.jar", true);
        repository.replaceModState(game, "A", "old.jar", "new.jar", true);

        StateInputs inputs = repository.readStateInputs();
        assertEquals(snapshotRaw, inputs.currentRaw());
        assertEquals(historyRaw, inputs.historyRaw());
        assertEquals(LegacyModStateCodec.Status.VALID, inputs.legacy().status());
        assertTrue(repository.disabledMods(game, "A").contains("new.jar"));
        assertFalse(repository.disabledMods(game, "A").contains("old.jar"));
    }

    @Test
    void t75UnrelatedSettingsAccountsAndInstanceKeysArePreserved()
            throws IOException {
        Path game = dataDirectory.resolve("t75/game");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        String accountsJson = GSON.toJson(Map.of(instanceKey, "account-1"));
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096",
                "unknownKey", "keep-me",
                SettingsSchema.INSTANCE_ACCOUNTS_KEY, accountsJson));
        StateInputs expected = repository().readStateInputs();
        ModStateSnapshot next = nonEmptySnapshot("t75/mods");
        ModStateMigrationHistory additions = history(
                entry("instance-a", "old.jar"));

        assertEquals(CommitResult.WRITTEN,
                repository().commitMigrationIfUnchanged(expected, next, additions));

        Properties loaded = loadStrict(dataDirectory);
        assertEquals("4096", loaded.getProperty(SettingsSchema.MAX_MEMORY_KEY));
        assertEquals("keep-me", loaded.getProperty("unknownKey"));
        assertEquals(accountsJson,
                loaded.getProperty(SettingsSchema.INSTANCE_ACCOUNTS_KEY));
        assertEquals("account-1", SettingsCodec.parseInstanceAccounts(
                loaded.getProperty(SettingsSchema.INSTANCE_ACCOUNTS_KEY))
                .get(instanceKey));
        assertEquals(instanceKey, SettingsCodec.instanceKey(game, "A"));
        Set<String> names = loaded.stringPropertyNames();
        assertEquals(Set.of(
                SettingsSchema.MAX_MEMORY_KEY,
                "unknownKey",
                SettingsSchema.INSTANCE_ACCOUNTS_KEY,
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY), names);
        assertFalse(names.contains("migrationComplete"));
        assertFalse(names.contains("migrationDone"));
        assertFalse(names.contains("migrationTimestamp"));
        assertEquals(next, currentOrDefault(dataDirectory));
        assertEquals(additions, historyOrDefault(dataDirectory));
    }

    @Test
    void t76FreshStoreAndRepositoryReadBackAndDuplicateAppendIsUnchanged()
            throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        ModStateSettingsRepository repository = repository();
        StateInputs expected = repository.readStateInputs();
        ModStateSnapshot next = nonEmptySnapshot("t76/mods");
        ModStateMigrationHistory additions = history(
                entry("instance-a", "old.jar"));

        assertEquals(CommitResult.WRITTEN,
                repository.commitMigrationIfUnchanged(expected, next, additions));
        assertEquals(1, backupFiles(dataDirectory).size());

        ModStateSettingsRepository fresh = new ModStateSettingsRepository(
                new SettingsStore(dataDirectory));
        StateInputs reloaded = fresh.readStateInputs();
        assertEquals(next, reloaded.current().snapshot().orElseThrow());
        assertEquals(additions, reloaded.history().history().orElseThrow());
        assertEquals(CommitResult.UNCHANGED,
                fresh.commitMigrationIfUnchanged(reloaded, next, additions));
        assertEquals(1, backupFiles(dataDirectory).size());
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    private Path settingsFile(Path directory) {
        return directory.resolve("settings.properties");
    }

    private SettingsStore storeAt(Path directory) {
        return new SettingsStore(directory);
    }

    private ModStateSettingsRepository repository() {
        return repositoryAt(dataDirectory);
    }

    private ModStateSettingsRepository repositoryAt(Path directory) {
        return new ModStateSettingsRepository(storeAt(directory));
    }

    private SettingsStore customStore(
            SettingsStore.TemporaryFileWriter writer,
            SettingsStore.StrictPublisher publisher,
            SettingsStore.BackupTargetProvider backupTargetProvider
    ) {
        return new SettingsStore(
                dataDirectory, writer, publisher, backupTargetProvider);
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
        try (var output = Files.newOutputStream(settingsFile(directory))) {
            properties.store(output, null);
        }
        Properties loaded = new Properties();
        try (var input = Files.newInputStream(settingsFile(directory))) {
            loaded.load(input);
        }
        assertEquals(properties, loaded);
    }

    private void writeRaw(Path directory, String content) throws IOException {
        Files.createDirectories(directory);
        Files.write(
                settingsFile(directory),
                content.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static byte[] readSettings(Path directory) throws IOException {
        return Files.readAllBytes(directory.resolve("settings.properties"));
    }

    private static Properties loadStrict(Path directory) throws IOException {
        return new SettingsStore(directory).loadStrict();
    }

    private StateInputs readInputs(Path directory) throws IOException {
        return repositoryAt(directory).readStateInputs();
    }

    private ModStateKey key(String relativeModsDirectory, String fileName) {
        return ModStateKey.of(
                dataDirectory.resolve(relativeModsDirectory)
                        .toAbsolutePath().normalize(),
                fileName);
    }

    private ModStateSnapshot nonEmptySnapshot(String relativeModsDirectory) {
        return snapshot(
                key(relativeModsDirectory, "mod.jar"), ModEnabledState.ENABLED);
    }

    private static ModStateSnapshot snapshot(
            ModStateKey key,
            ModEnabledState state
    ) {
        return ModStateSnapshot.empty().with(key, state);
    }

    private static LegacyModEntryKey entry(String instanceKey, String fileName) {
        return new LegacyModEntryKey(instanceKey, fileName);
    }

    private static ModStateMigrationHistory history(LegacyModEntryKey... entries) {
        return ModStateMigrationHistory.empty().withAll(List.of(entries));
    }

    private static String encodeSnapshot(ModStateSnapshot snapshot) {
        return ModStateSnapshotCodec.encode(snapshot);
    }

    private static String encodeHistory(ModStateMigrationHistory history) {
        return ModStateMigrationHistoryCodec.encode(history);
    }

    private static String legacyEntry(
            Path game,
            String instanceId,
            String... files
    ) {
        Map<String, List<String>> states = new LinkedHashMap<>();
        states.put(SettingsCodec.instanceKey(game, instanceId), List.of(files));
        return GSON.toJson(states);
    }

    private static String historyEntryJson(LegacyModEntryKey entry) {
        return "{\"legacyInstanceKey\":" + GSON.toJson(entry.legacyInstanceKey())
                + ",\"legacyFileName\":" + GSON.toJson(entry.legacyFileName()) + "}";
    }

    private static String historyDocument(String... rawEntries) {
        return "{\"version\":1,\"processed\":["
                + String.join(",", rawEntries) + "]}";
    }

    private static ModStateSnapshot currentOrDefault(Path directory)
            throws IOException {
        ModStateSnapshotCodec.Decoded decoded =
                new ModStateSettingsRepository(new SettingsStore(directory))
                        .readStateInputs().current();
        return switch (decoded.status()) {
            case ABSENT -> ModStateSnapshot.empty();
            case VALID -> decoded.snapshot().orElseThrow();
            default -> throw new AssertionError(
                    "新 Mod 状态配置不可用: " + decoded.status());
        };
    }

    private static ModStateMigrationHistory historyOrDefault(Path directory)
            throws IOException {
        ModStateMigrationHistoryCodec.Decoded decoded =
                new ModStateSettingsRepository(new SettingsStore(directory))
                        .readStateInputs().history();
        return switch (decoded.status()) {
            case ABSENT -> ModStateMigrationHistory.empty();
            case VALID -> decoded.history().orElseThrow();
            default -> throw new AssertionError(
                    "Mod 迁移历史配置不可用: " + decoded.status());
        };
    }

    private void assertStaleWithoutWrite(
            StateInputs expected,
            ModStateSnapshot next,
            ModStateMigrationHistory additions
    ) throws IOException {
        List<String> entriesBefore = directoryEntries(dataDirectory);
        byte[] before = readSettings(dataDirectory);
        CommitResult result = repository().commitMigrationIfUnchanged(
                expected, next, additions);
        assertEquals(CommitResult.STALE, result);
        assertArrayEquals(before, readSettings(dataDirectory));
        assertEquals(entriesBefore, directoryEntries(dataDirectory));
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    private void assertRejectedWithoutSideEffects(
            byte[] before,
            StateInputs expected,
            ModStateSnapshot next,
            ModStateMigrationHistory additions,
            String messagePart
    ) throws IOException {
        List<String> entriesBefore = directoryEntries(dataDirectory);
        IOException failure = assertThrows(IOException.class,
                () -> repository().commitMigrationIfUnchanged(
                        expected, next, additions));
        assertTrue(failure.getMessage().contains(messagePart),
                failure.getMessage());
        assertArrayEquals(before, readSettings(dataDirectory));
        assertEquals(entriesBefore, directoryEntries(dataDirectory));
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
    }

    private void assertPublishFailureKeepsOldState(
            String prefix,
            ModStateSnapshot oldSnapshot,
            ModStateMigrationHistory oldHistory,
            Throwable injected,
            Class<? extends Throwable> expectedType
    ) throws IOException {
        writeProperties(dataDirectory, Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096",
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, encodeSnapshot(oldSnapshot),
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                encodeHistory(oldHistory)));
        byte[] before = readSettings(dataDirectory);
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    if (injected instanceof IOException io) {
                        throw io;
                    }
                    if (injected instanceof RuntimeException runtime) {
                        throw runtime;
                    }
                    if (injected instanceof Error error) {
                        throw error;
                    }
                    throw new IllegalStateException("不支持的注入异常类型");
                },
                ModStateMigrationPersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);
        StateInputs expected = repository.readStateInputs();
        ModStateSnapshot next = nonEmptySnapshot(prefix + "/new/mods");
        ModStateMigrationHistory additions = history(
                entry("new-instance", "new.jar"));

        Throwable thrown = assertThrows(expectedType,
                () -> repository.commitMigrationIfUnchanged(
                        expected, next, additions));

        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings(dataDirectory));
        assertEquals(1, backupFiles(dataDirectory).size());
        assertArrayEquals(before,
                Files.readAllBytes(backupFiles(dataDirectory).get(0)));
        assertTrue(temporaryFiles(dataDirectory).isEmpty());
        Properties loaded = loadStrict(dataDirectory);
        ModStateSnapshotCodec.Decoded decodedSnapshot =
                ModStateSnapshotCodec.decode(loaded.getProperty(
                        SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertEquals(ModStateSnapshotCodec.Status.VALID, decodedSnapshot.status());
        assertEquals(oldSnapshot, decodedSnapshot.snapshot().orElseThrow());
        ModStateMigrationHistoryCodec.Decoded decodedHistory =
                ModStateMigrationHistoryCodec.decode(loaded.getProperty(
                        SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertEquals(ModStateMigrationHistoryCodec.Status.VALID,
                decodedHistory.status());
        assertEquals(oldHistory, decodedHistory.history().orElseThrow());
    }

    private List<String> directoryEntries(Path directory) throws IOException {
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

    private List<Path> backupFiles(Path directory) throws IOException {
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

    private List<Path> temporaryFiles(Path directory) throws IOException {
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

    private static Path lossyDirectory(Path base) throws IOException {
        Files.createDirectories(base);
        Path lossy;
        try {
            lossy = Path.of(URI.create(base.toUri().toASCIIString() + "bad-%FF"));
        } catch (IllegalArgumentException | FileSystemNotFoundException
                 | SecurityException e) {
            Assumptions.assumeTrue(false,
                    "当前平台无法构造不可无损表示的路径: " + e.getMessage());
            return null;
        }
        Path name = lossy.getFileName();
        if (name.equals(Path.of(name.toString()))) {
            Assumptions.assumeTrue(false,
                    "当前平台将路径无损表示为字符串，无法复现编码失败");
            return null;
        }
        return lossy;
    }
}
