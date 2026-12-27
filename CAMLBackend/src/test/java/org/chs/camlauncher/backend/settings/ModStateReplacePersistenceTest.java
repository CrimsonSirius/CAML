package org.chs.camlauncher.backend.settings;

import com.google.gson.Gson;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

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
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModStateReplacePersistenceTest {
    private static final Gson GSON = new Gson();
    private static final SettingsStore.TemporaryFileWriter REAL_WRITER =
            (file, content) -> Files.write(file, content);
    private static final SettingsStore.StrictPublisher REAL_PUBLISHER =
            (source, target) -> Files.move(
                    source,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
    private static final ModStateSettingsRepository.CommitResult WRITTEN =
            ModStateSettingsRepository.CommitResult.WRITTEN;
    private static final ModStateSettingsRepository.CommitResult UNCHANGED =
            ModStateSettingsRepository.CommitResult.UNCHANGED;

    @TempDir
    Path dataDirectory;

    @Test
    void t01SameNameEnableWithoutSnapshotWritesExplicitEnabled() throws IOException {
        Path mods = mods("t01");

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(mods, "demo.jar", "demo.jar", false));

        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "demo.jar"));
        assertNotNull(readStateInputs().currentRaw());
        assertTrue(backupFiles().isEmpty());
        assertTrue(Files.notExists(mods));
    }

    @Test
    void t02SameNameDisableWithoutSnapshotWritesExplicitDisabled() throws IOException {
        Path mods = mods("t02");

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(mods, "demo.jar", "demo.jar", true));

        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "demo.jar"));
        assertNotNull(readStateInputs().currentRaw());
        assertTrue(backupFiles().isEmpty());
    }

    @Test
    void t03SameNameEnabledToEnabledIsUnchanged() throws IOException {
        Path mods = mods("t03");
        seedState(mods, "demo.jar", ModEnabledState.ENABLED);
        byte[] before = readSettings();

        assertEquals(UNCHANGED,
                repository().replaceModStateForDirectory(mods, "demo.jar", "demo.jar", false));

        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "demo.jar"));
        assertArrayEquals(before, readSettings());
    }

    @Test
    void t04SameNameEnabledToDisabledWrites() throws IOException {
        Path mods = mods("t04");
        seedState(mods, "demo.jar", ModEnabledState.ENABLED);

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(mods, "demo.jar", "demo.jar", true));

        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "demo.jar"));
    }

    @Test
    void t05SameNameDisabledToEnabledWrites() throws IOException {
        Path mods = mods("t05");
        seedState(mods, "demo.jar", ModEnabledState.DISABLED);

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(mods, "demo.jar", "demo.jar", false));

        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "demo.jar"));
    }

    @Test
    void t06SameNameDisabledToDisabledIsUnchanged() throws IOException {
        Path mods = mods("t06");
        seedState(mods, "demo.jar", ModEnabledState.DISABLED);
        byte[] before = readSettings();

        assertEquals(UNCHANGED,
                repository().replaceModStateForDirectory(mods, "demo.jar", "demo.jar", true));

        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "demo.jar"));
        assertArrayEquals(before, readSettings());
    }

    @Test
    void t07NonCanonicalEquivalentSnapshotIsUnchangedWithoutReformatting() throws IOException {
        Path mods = mods("t07");
        ModStateSnapshot expected = snapshot(mods, "demo.jar", ModEnabledState.DISABLED);
        String nonCanonical = nonCanonicalSnapshotJson(expected);
        writeProperties(Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096",
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, nonCanonical));
        byte[] before = readSettings();

        assertEquals(UNCHANGED,
                repository().replaceModStateForDirectory(mods, "demo.jar", "demo.jar", true));

        assertArrayEquals(before, readSettings());
        assertEquals(nonCanonical,
                loadStrict().getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
    }

    @Test
    void t08SameNameReplacementPreservesOtherFiles() throws IOException {
        Path mods = mods("t08");
        seedState(mods, "demo.jar", ModEnabledState.ENABLED);
        seedState(mods, "other.jar", ModEnabledState.DISABLED);

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(mods, "demo.jar", "demo.jar", true));

        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "demo.jar"));
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "other.jar"));
        assertEquals(2, currentSnapshot().size());
    }

    @Test
    void t09DifferentNameEnableWhenOldMissing() throws IOException {
        Path mods = mods("t09");

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(mods, "old.jar", "new.jar", false));

        assertNull(explicitState(mods, "old.jar"));
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "new.jar"));
    }

    @Test
    void t10DifferentNameDisableWhenOldMissing() throws IOException {
        Path mods = mods("t10");

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(mods, "old.jar", "new.jar", true));

        assertNull(explicitState(mods, "old.jar"));
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "new.jar"));
    }

    @Test
    void t11DifferentNameEnabledToEnabled() throws IOException {
        assertDifferentNameState(ModEnabledState.ENABLED, false, ModEnabledState.ENABLED);
    }

    @Test
    void t12DifferentNameEnabledToDisabled() throws IOException {
        assertDifferentNameState(ModEnabledState.ENABLED, true, ModEnabledState.DISABLED);
    }

    @Test
    void t13DifferentNameDisabledToEnabled() throws IOException {
        assertDifferentNameState(ModEnabledState.DISABLED, false, ModEnabledState.ENABLED);
    }

    @Test
    void t14DifferentNameDisabledToDisabled() throws IOException {
        assertDifferentNameState(ModEnabledState.DISABLED, true, ModEnabledState.DISABLED);
    }

    @Test
    void t15DifferentNameSuccessRemovesOldKey() throws IOException {
        Path mods = mods("t15");
        seedState(mods, "old.jar", ModEnabledState.DISABLED);
        seedState(mods, "other.jar", ModEnabledState.ENABLED);

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(mods, "old.jar", "new.jar", false));

        assertFalse(currentSnapshot().contains(ModStateKey.of(mods, "old.jar")));
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "new.jar"));
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "other.jar"));
        assertEquals(2, currentSnapshot().size());
    }

    @Test
    void t16ChainAtoBtoC() throws IOException {
        Path mods = mods("t16");
        seedState(mods, "A.jar", ModEnabledState.ENABLED);

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(mods, "A.jar", "B.jar", true));
        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(mods, "B.jar", "C.jar", false));

        assertNull(explicitState(mods, "A.jar"));
        assertNull(explicitState(mods, "B.jar"));
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "C.jar"));
        assertEquals(1, currentSnapshot().size());
    }

    @Test
    void t17ReverseAtoBtoA() throws IOException {
        Path mods = mods("t17");
        seedState(mods, "A.jar", ModEnabledState.DISABLED);

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(mods, "A.jar", "B.jar", false));
        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(mods, "B.jar", "A.jar", true));

        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "A.jar"));
        assertNull(explicitState(mods, "B.jar"));
        assertEquals(1, currentSnapshot().size());
    }

    @Test
    void t18RepeatedAtoBRejectsExistingTarget() throws IOException {
        Path mods = mods("t18");
        seedState(mods, "A.jar", ModEnabledState.DISABLED);
        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(mods, "A.jar", "B.jar", false));

        IOException thrown = assertThrows(IOException.class,
                () -> repository().replaceModStateForDirectory(
                        mods, "A.jar", "B.jar", true));

        assertInstanceOf(IllegalStateException.class, thrown.getCause());
        assertNull(explicitState(mods, "A.jar"));
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "B.jar"));
    }

    @Test
    void t19ConflictTargetEnabledDesiredEnabled() throws IOException {
        assertTargetConflict(mods("t19"), true, ModEnabledState.ENABLED, false);
    }

    @Test
    void t20ConflictTargetEnabledDesiredDisabled() throws IOException {
        assertTargetConflict(mods("t20"), true, ModEnabledState.ENABLED, true);
    }

    @Test
    void t21ConflictTargetDisabledDesiredEnabled() throws IOException {
        assertTargetConflict(mods("t21"), true, ModEnabledState.DISABLED, false);
    }

    @Test
    void t22ConflictTargetDisabledDesiredDisabled() throws IOException {
        assertTargetConflict(mods("t22"), true, ModEnabledState.DISABLED, true);
    }

    @Test
    void t23ConflictOldMissingTargetExists() throws IOException {
        assertTargetConflict(mods("t23"), false, ModEnabledState.DISABLED, false);
    }

    @Test
    void t24ConflictKeepsBytesBackupsAndNoTempFiles() throws IOException {
        Path mods = mods("t24");
        seedState(mods, "old.jar", ModEnabledState.ENABLED);
        seedState(mods, "new.jar", ModEnabledState.DISABLED);
        byte[] before = readSettings();
        List<Path> backupsBefore = backupFiles();

        IOException thrown = assertThrows(IOException.class,
                () -> repository().replaceModStateForDirectory(
                        mods, "old.jar", "new.jar", false));

        assertInstanceOf(IllegalStateException.class, thrown.getCause());
        assertArrayEquals(before, readSettings());
        assertEquals(backupsBefore, backupFiles());
        assertTrue(temporaryFiles().isEmpty());
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "old.jar"));
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "new.jar"));
    }

    @Test
    void t25ConflictExceptionPreservesIllegalStateCauseAndMessage() throws IOException {
        Path mods = mods("t25");
        seedState(mods, "old.jar", ModEnabledState.ENABLED);
        seedState(mods, "new.jar", ModEnabledState.ENABLED);

        IOException thrown = assertThrows(IOException.class,
                () -> repository().replaceModStateForDirectory(
                        mods, "old.jar", "new.jar", false));

        IllegalStateException cause = assertInstanceOf(IllegalStateException.class,
                thrown.getCause());
        assertTrue(thrown.getMessage().contains("new.jar"));
        assertTrue(cause.getMessage().contains("new.jar"));
        assertTrue(cause.getMessage().contains("已存在"));
    }

    @Test
    void t26LegalReplacementSucceedsAfterConflict() throws IOException {
        Path mods = mods("t26");
        assertTargetConflict(mods, true, ModEnabledState.ENABLED, false);

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(
                        mods, "other.jar", "final.jar", false));

        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "old.jar"));
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "new.jar"));
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "final.jar"));
    }

    @Test
    void t27SameFileNameInDifferentModsDirectories() throws IOException {
        Path first = mods("t27a");
        Path second = mods("t27b");

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(first, "same.jar", "same.jar", false));
        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(second, "same.jar", "same.jar", true));

        assertEquals(ModEnabledState.ENABLED, explicitState(first, "same.jar"));
        assertEquals(ModEnabledState.DISABLED, explicitState(second, "same.jar"));
        assertEquals(2, currentSnapshot().size());
    }

    @Test
    void t28RootModsAndVersionModsAreIndependent() throws IOException {
        Path game = dataDirectory.resolve("t28/game");
        Path rootMods = game.resolve("mods");
        Path versionMods = game.resolve("versions/A/mods");

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(
                        rootMods, "old.jar", "new.jar", false));
        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(
                        versionMods, "old.jar", "new.jar", true));

        assertEquals(ModEnabledState.ENABLED, explicitState(rootMods, "new.jar"));
        assertEquals(ModEnabledState.DISABLED, explicitState(versionMods, "new.jar"));
    }

    @Test
    void t29VersionAAndVersionBModsAreIndependent() throws IOException {
        Path game = dataDirectory.resolve("t29/game");
        Path versionA = game.resolve("versions/A/mods");
        Path versionB = game.resolve("versions/B/mods");

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(
                        versionA, "old.jar", "new.jar", true));
        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(
                        versionB, "old.jar", "new.jar", false));

        assertEquals(ModEnabledState.DISABLED, explicitState(versionA, "new.jar"));
        assertEquals(ModEnabledState.ENABLED, explicitState(versionB, "new.jar"));
    }

    @Test
    void t30TwoCallersUsingSameActualDirectoryShareState() throws IOException {
        Path game = dataDirectory.resolve("t30/game").toAbsolutePath().normalize();
        Path mods = game.resolve("mods");
        SettingsService first = new SettingsService(dataDirectory);
        SettingsService second = new SettingsService(dataDirectory);

        first.replaceModStateForDirectory(mods, "old.jar", "new.jar", true);

        assertTrue(second.configuredDisabledModsForDirectory(game, "A", mods)
                .contains("new.jar"));
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "new.jar"));
    }

    @Test
    void t31EquivalentNormalizedPathsShareSameState() throws IOException {
        Path mods = dataDirectory.resolve("t31/game/mods");
        Path equivalent = dataDirectory.resolve("t31/game/sub/../mods");
        assertEquals(ModStateKey.of(mods, "new.jar"), ModStateKey.of(equivalent, "new.jar"));

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(
                        mods, "old.jar", "new.jar", false));

        assertEquals(ModEnabledState.ENABLED, explicitState(equivalent, "new.jar"));
        assertEquals(1, currentSnapshot().size());
    }

    @Test
    void t32CaseVariantNamesRemainDistinctKeys() throws IOException {
        Path mods = mods("t32");
        seedState(mods, "Demo.jar", ModEnabledState.ENABLED);
        seedState(mods, "demo.jar", ModEnabledState.DISABLED);

        assertEquals(2, currentSnapshot().size());
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "Demo.jar"));
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "demo.jar"));
        IOException conflict = assertThrows(IOException.class,
                () -> repository().replaceModStateForDirectory(
                        mods, "Demo.jar", "demo.jar", false));
        assertInstanceOf(IllegalStateException.class, conflict.getCause());
    }

    @Test
    void t33UnicodeEmojiFileNamesRoundTrip() throws IOException {
        Path game = dataDirectory.resolve("t33/game").toAbsolutePath().normalize();
        Path mods = game.resolve("mods");
        String oldName = "中文 模组😀.jar";
        String newName = "新模组😀.jar";
        SettingsService service = new SettingsService(dataDirectory);

        service.replaceModStateForDirectory(mods, oldName, newName, true);

        assertEquals(ModEnabledState.DISABLED, explicitState(mods, newName));
        assertNull(explicitState(mods, oldName));
        assertTrue(service.configuredDisabledModsForDirectory(game, "A", mods)
                .contains(newName));
    }

    @Test
    void t34UnicodeGameDirectoryAndBackslashPathRoundTrip() throws IOException {
        Path game = dataDirectory.resolve("t34/游戏-😀").toAbsolutePath().normalize();
        Path mods = dataDirectory.resolve("t34/游戏-😀\\反斜杠\\mods")
                .toAbsolutePath().normalize();
        String newName = "模组😀.jar";
        SettingsService service = new SettingsService(dataDirectory);

        service.replaceModStateForDirectory(mods, "old.jar", newName, true);

        ModStateSettingsRepository fresh =
                new ModStateSettingsRepository(new SettingsStore(dataDirectory));
        assertEquals(ModEnabledState.DISABLED,
                fresh.readStateInputs().current().snapshot().orElseThrow()
                        .find(ModStateKey.of(mods, newName)).orElseThrow());
        assertEquals(Set.of(newName),
                fresh.configuredDisabledModsForDirectory(game, "A", mods));
    }

    @Test
    void t35OtherDirectorySameTargetDoesNotBlockCurrentReplacement() throws IOException {
        Path first = mods("t35a");
        Path second = mods("t35b");
        seedState(second, "new.jar", ModEnabledState.DISABLED);

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(first, "old.jar", "new.jar", false));

        assertEquals(ModEnabledState.ENABLED, explicitState(first, "new.jar"));
        assertEquals(ModEnabledState.DISABLED, explicitState(second, "new.jar"));
    }

    @Test
    void t36NullModsDirectoryRejected() throws IOException {
        assertParameterRejected(null, "old.jar", "new.jar", NullPointerException.class);
    }

    @Test
    void t37NullOldBaseFileNameRejected() throws IOException {
        assertParameterRejected(mods("t37"), null, "new.jar", NullPointerException.class);
    }

    @Test
    void t38NullNewBaseFileNameRejected() throws IOException {
        assertParameterRejected(mods("t38"), "old.jar", null, NullPointerException.class);
    }

    @Test
    void t39EmptyAndBlankNamesRejected() throws IOException {
        for (String name : List.of("", " ", "\t", "\u3000", "\u2003", "\u00A0")) {
            assertParameterRejected(mods("t39a"), name, "new.jar", IllegalArgumentException.class);
            assertParameterRejected(mods("t39b"), "old.jar", name, IllegalArgumentException.class);
        }
    }

    @Test
    void t40LeadingAndTrailingWhitespaceRejected() throws IOException {
        List<String> invalid = List.of(
                " old.jar", "old.jar ", "\told.jar", "old.jar\t",
                "\u3000old.jar", "old.jar\u3000", "\u2003old.jar", "old.jar\u2003",
                "\u00A0old.jar", "old.jar\u00A0");
        for (String name : invalid) {
            assertParameterRejected(mods("t40a"), name, "new.jar", IllegalArgumentException.class);
            assertParameterRejected(mods("t40b"), "old.jar", name, IllegalArgumentException.class);
        }
    }

    @Test
    void t41NulAtBeginningMiddleOrEndRejected() throws IOException {
        for (String name : List.of("\0old.jar", "old\0.jar", "old.jar\0")) {
            assertParameterRejected(mods("t41a"), name, "new.jar", IllegalArgumentException.class);
            assertParameterRejected(mods("t41b"), "old.jar", name, IllegalArgumentException.class);
        }
    }

    @Test
    void t42PathSeparatorsAndRelativePathsRejected() throws IOException {
        List<String> invalid = List.of(
                "a/b.jar", "a\\b.jar", "../demo.jar", "./demo.jar", "dir/child.jar");
        for (String name : invalid) {
            assertParameterRejected(mods("t42a"), name, "new.jar", IllegalArgumentException.class);
            assertParameterRejected(mods("t42b"), "old.jar", name, IllegalArgumentException.class);
        }
    }

    @Test
    void t43AllAsciiWindowsDrivePrefixesRejected() throws IOException {
        for (char letter = 'A'; letter <= 'Z'; letter++) {
            String name = letter + ":demo.jar";
            assertParameterRejected(mods("t43u"), name, "new.jar", IllegalArgumentException.class);
        }
        for (char letter = 'a'; letter <= 'z'; letter++) {
            String name = letter + ":demo.jar";
            assertParameterRejected(mods("t43l"), "old.jar", name, IllegalArgumentException.class);
        }
    }

    @Test
    void t44DisabledSuffixVariantsRejected() throws IOException {
        for (String name : List.of(
                "demo.jar.disabled", "demo.jar.DISABLED", "demo.jar.DiSaBlEd")) {
            assertParameterRejected(mods("t44a"), name, "new.jar", IllegalArgumentException.class);
            assertParameterRejected(mods("t44b"), "old.jar", name, IllegalArgumentException.class);
        }
    }

    @Test
    void t45NonJarFileNamesRejected() throws IOException {
        for (String name : List.of("demo.zip", "demo.jar.txt", "demo", "demo.ja")) {
            assertParameterRejected(mods("t45a"), name, "new.jar", IllegalArgumentException.class);
            assertParameterRejected(mods("t45b"), "old.jar", name, IllegalArgumentException.class);
        }
    }

    @Test
    void t46OneInvalidNameLeavesNoDiskSideEffects() throws IOException {
        assertParameterRejected(mods("t46a"), "old.jar", "bad", IllegalArgumentException.class);
        assertParameterRejected(mods("t46b"), "bad", "new.jar", IllegalArgumentException.class);
    }

    @Test
    void t47InvalidParametersPrecedeCorruptConfigRead() throws IOException {
        writeProperties(Map.of(SettingsSchema.MOD_STATE_SNAPSHOT_KEY, "{bad"));
        byte[] before = readSettings();
        Path mods = mods("t47");

        assertThrows(IllegalArgumentException.class,
                () -> repository().replaceModStateForDirectory(mods, " old.jar", "new.jar", true));
        assertThrows(NullPointerException.class,
                () -> repository().replaceModStateForDirectory(mods, "old.jar", null, true));

        assertArrayEquals(before, readSettings());
        assertTrue(backupFiles().isEmpty());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t48UppercaseJarPreservesOriginalString() throws IOException {
        Path mods = mods("t48");

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(mods, "Old.JAR", "New.JAR", false));

        assertEquals(Set.of("New.JAR"), currentSnapshot().statesForDirectory(mods).keySet());
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "New.JAR"));
    }

    @Test
    void t49LegacyDisabledModsRawStringRemainsUnchanged() throws IOException {
        Path game = dataDirectory.resolve("t49/game").toAbsolutePath().normalize();
        Path mods = game.resolve("mods");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        String legacyRaw = nonCanonicalLegacyJson(instanceKey, "old.jar");
        writeProperties(Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyRaw,
                SettingsSchema.MAX_MEMORY_KEY, "4096"));

        repository().replaceModStateForDirectory(mods, "old.jar", "new.jar", false);

        assertEquals(legacyRaw, loadStrict().getProperty(SettingsSchema.DISABLED_MODS_KEY));
    }

    @Test
    void t50ExplicitEnabledOverridesLegacyDisabledForNewName() throws IOException {
        Path game = dataDirectory.resolve("t50/game").toAbsolutePath().normalize();
        Path mods = game.resolve("mods");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        writeProperties(Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyJson(instanceKey, "new.jar")));
        SettingsService service = new SettingsService(dataDirectory);

        service.replaceModStateForDirectory(mods, "old.jar", "new.jar", false);

        assertFalse(service.configuredDisabledModsForDirectory(game, "A", mods)
                .contains("new.jar"));
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "new.jar"));
        assertTrue(service.disabledMods(game, "A").contains("new.jar"));
    }

    @Test
    void t51ExplicitDisabledWorksWithLegacyDisabledForNewName() throws IOException {
        Path game = dataDirectory.resolve("t51/game").toAbsolutePath().normalize();
        Path mods = game.resolve("mods");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        writeProperties(Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyJson(instanceKey, "new.jar")));
        SettingsService service = new SettingsService(dataDirectory);

        service.replaceModStateForDirectory(mods, "old.jar", "new.jar", true);

        assertTrue(service.configuredDisabledModsForDirectory(game, "A", mods)
                .contains("new.jar"));
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "new.jar"));
    }

    @Test
    void t52UnprocessedLegacyRecordCanReappearAfterOldKeyRemoved() throws IOException {
        Path game = dataDirectory.resolve("t52/game").toAbsolutePath().normalize();
        Path mods = game.resolve("mods");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        writeProperties(Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyJson(instanceKey, "old.jar")));
        SettingsService service = new SettingsService(dataDirectory);

        assertEquals(WRITTEN, seedState(mods, "old.jar", ModEnabledState.ENABLED));
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "old.jar"));
        assertTrue(service.configuredDisabledModsForDirectory(game, "A", mods).isEmpty());
        String legacyBefore = readStateInputs().legacyRaw();
        String historyBefore = readStateInputs().historyRaw();

        service.replaceModStateForDirectory(mods, "old.jar", "new.jar", false);

        assertEquals(Set.of("old.jar"),
                service.configuredDisabledModsForDirectory(game, "A", mods));
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "new.jar"));
        assertNull(explicitState(mods, "old.jar"));
        assertEquals(Set.of("new.jar"),
                currentSnapshot().statesForDirectory(mods).keySet());
        assertEquals(legacyBefore, readStateInputs().legacyRaw());
        assertNull(historyBefore);
        assertNull(readStateInputs().historyRaw());
    }

    @Test
    void t53ProcessedLegacyRecordDoesNotReappear() throws IOException {
        Path game = dataDirectory.resolve("t53/game").toAbsolutePath().normalize();
        Path mods = game.resolve("mods");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        ModStateMigrationHistory history = history(entry(instanceKey, "old.jar"));
        writeProperties(Map.of(
                SettingsSchema.DISABLED_MODS_KEY, legacyJson(instanceKey, "old.jar"),
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, encodeHistory(history)));
        SettingsService service = new SettingsService(dataDirectory);

        assertEquals(WRITTEN, seedState(mods, "old.jar", ModEnabledState.ENABLED));
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "old.jar"));
        assertTrue(service.configuredDisabledModsForDirectory(game, "A", mods).isEmpty());
        String legacyBefore = readStateInputs().legacyRaw();
        String historyBefore = readStateInputs().historyRaw();

        service.replaceModStateForDirectory(mods, "old.jar", "new.jar", false);

        assertNull(explicitState(mods, "old.jar"));
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "new.jar"));
        assertEquals(Set.of("new.jar"),
                currentSnapshot().statesForDirectory(mods).keySet());
        assertTrue(service.configuredDisabledModsForDirectory(game, "A", mods).isEmpty());
        assertEquals(legacyBefore, readStateInputs().legacyRaw());
        String historyAfter = readStateInputs().historyRaw();
        assertEquals(historyBefore, historyAfter);
        assertEquals(history, ModStateMigrationHistoryCodec.decode(historyAfter)
                .history().orElseThrow());
    }

    @Test
    void t54UnrelatedHistoryIdentitiesRemainUnchanged() throws IOException {
        Path game = dataDirectory.resolve("t54/game").toAbsolutePath().normalize();
        Path mods = game.resolve("mods");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        ModStateMigrationHistory history = history(
                entry(instanceKey, "other.jar"),
                entry(SettingsCodec.instanceKey(dataDirectory.resolve("t54/other"), "B"), "x.jar"));
        String historyRaw = encodeHistory(history);
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, historyRaw));

        repository().replaceModStateForDirectory(mods, "old.jar", "new.jar", false);

        String afterRaw = loadStrict().getProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY);
        assertEquals(historyRaw, afterRaw);
        assertEquals(history, ModStateMigrationHistoryCodec.decode(afterRaw)
                .history().orElseThrow());
    }

    @Test
    void t55NonCanonicalMigrationHistoryRawStringRemainsUnchanged() throws IOException {
        Path game = dataDirectory.resolve("t55/game").toAbsolutePath().normalize();
        Path mods = game.resolve("mods");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        String historyRaw = nonCanonicalHistoryJson(history(entry(instanceKey, "other.jar")));
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, historyRaw,
                SettingsSchema.DISABLED_MODS_KEY, legacyJson(instanceKey, "old.jar")));

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(mods, "old.jar", "new.jar", false));

        assertEquals(historyRaw, loadStrict().getProperty(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
    }

    @Test
    void t56UnknownPropertiesAndAccountsRawStringsRemainUnchanged() throws IOException {
        Path mods = mods("t56");
        String accounts = "{\"account-key\":\"account-1\"}";
        writeProperties(Map.of(
                SettingsSchema.INSTANCE_ACCOUNTS_KEY, accounts,
                SettingsSchema.DEFAULT_ACCOUNT_KEY, "account-1",
                "unknownKey", "keep-this-value"));

        repository().replaceModStateForDirectory(mods, "old.jar", "new.jar", false);

        Properties loaded = loadStrict();
        assertEquals(accounts, loaded.getProperty(SettingsSchema.INSTANCE_ACCOUNTS_KEY));
        assertEquals("account-1", loaded.getProperty(SettingsSchema.DEFAULT_ACCOUNT_KEY));
        assertEquals("keep-this-value", loaded.getProperty("unknownKey"));
    }

    @Test
    void t57NoNewMigrationHistoryOrCompletionMarkerIsCreated() throws IOException {
        Path mods = mods("t57");
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));

        repository().replaceModStateForDirectory(mods, "old.jar", "new.jar", true);

        Properties loaded = loadStrict();
        assertNull(loaded.getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
        assertEquals(Set.of(SettingsSchema.MAX_MEMORY_KEY, SettingsSchema.MOD_STATE_SNAPSHOT_KEY),
                loaded.stringPropertyNames());
    }

    @Test
    void t58LegacyReplaceModStateOnlyTouchesLegacyState() throws IOException {
        Path game = dataDirectory.resolve("t58/game").toAbsolutePath().normalize();
        Path mods = game.resolve("mods");
        String snapshotRaw = encodeSnapshot(snapshot(mods, "snapshot.jar", ModEnabledState.ENABLED));
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, snapshotRaw,
                SettingsSchema.MAX_MEMORY_KEY, "4096"));
        SettingsService service = new SettingsService(dataDirectory);

        service.replaceModState(game, "A", "old.jar", "new.jar", true);

        assertTrue(service.disabledMods(game, "A").contains("new.jar"));
        assertFalse(service.disabledMods(game, "A").contains("old.jar"));
        assertEquals(snapshotRaw,
                loadStrict().getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
        assertNull(loadStrict().getProperty(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY));
    }

    @Test
    void t59NewEntryDoesNotInvokeLegacyReplaceModState() throws IOException {
        Path game = dataDirectory.resolve("t59/game").toAbsolutePath().normalize();
        Path mods = game.resolve("mods");
        String instanceKey = SettingsCodec.instanceKey(game, "A");
        String legacyRaw = legacyJson(instanceKey, "old.jar");
        writeProperties(Map.of(SettingsSchema.DISABLED_MODS_KEY, legacyRaw));

        new SettingsService(dataDirectory).replaceModStateForDirectory(
                mods, "old.jar", "new.jar", false);

        Properties loaded = loadStrict();
        assertEquals(legacyRaw, loaded.getProperty(SettingsSchema.DISABLED_MODS_KEY));
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "new.jar"));
    }

    @Test
    void t60FreshStoreAndRepositoryReadSamePersistedResult() throws IOException {
        Path game = dataDirectory.resolve("t60/game").toAbsolutePath().normalize();
        Path mods = game.resolve("mods");
        new SettingsService(dataDirectory).replaceModStateForDirectory(
                mods, "old.jar", "new.jar", true);

        ModStateSettingsRepository fresh =
                new ModStateSettingsRepository(new SettingsStore(dataDirectory));
        assertEquals(ModEnabledState.DISABLED,
                fresh.readStateInputs().current().snapshot().orElseThrow()
                        .find(ModStateKey.of(mods, "new.jar")).orElseThrow());
        assertTrue(fresh.configuredDisabledModsForDirectory(game, "A", mods)
                .contains("new.jar"));
    }

    @Test
    void t61FirstWriteWithMissingConfigDoesNotCreateBackup() throws IOException {
        Path mods = mods("t61");
        assertTrue(Files.notExists(settingsFile()));

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(mods, "old.jar", "new.jar", false));

        assertTrue(Files.exists(settingsFile()));
        assertTrue(backupFiles().isEmpty());
    }

    @Test
    void t62ExistingConfigWithoutSnapshotCreatesExactRawBackup() throws IOException {
        Path mods = mods("t62");
        writeRaw("# keep comment\r\nmaxMemoryMb=4096\r\nunknownKey=keep\\u4e2d\n");
        byte[] before = readSettings();

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(mods, "old.jar", "new.jar", true));

        assertEquals(1, backupFiles().size());
        assertArrayEquals(before, Files.readAllBytes(backupFiles().get(0)));
    }

    @Test
    void t63ExistingSnapshotUpdateDoesNotCreateFirstBackupAgain() throws IOException {
        Path mods = mods("t63");
        writeProperties(Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096",
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                encodeSnapshot(snapshot(mods, "old.jar", ModEnabledState.ENABLED))));

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(mods, "old.jar", "new.jar", true));

        assertTrue(backupFiles().isEmpty());
    }

    @Test
    void t64UnchangedDoesNotCreateBackupOrRewriteFile() throws IOException {
        Path mods = mods("t64");
        writeProperties(Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096",
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                encodeSnapshot(snapshot(mods, "old.jar", ModEnabledState.DISABLED))));
        byte[] before = readSettings();

        assertEquals(UNCHANGED,
                repository().replaceModStateForDirectory(mods, "old.jar", "old.jar", true));

        assertArrayEquals(before, readSettings());
        assertTrue(backupFiles().isEmpty());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t65LegacyPartialRejectsReplacement() throws IOException {
        writeProperties(Map.of(SettingsSchema.DISABLED_MODS_KEY, "{\"k\":[1]}"));
        assertRejectedWithoutSideEffects(() -> repository()
                .replaceModStateForDirectory(mods("t65"), "old.jar", "new.jar", false));
    }

    @Test
    void t66LegacyInvalidRejectsReplacement() throws IOException {
        writeProperties(Map.of(SettingsSchema.DISABLED_MODS_KEY, "{bad"));
        assertRejectedWithoutSideEffects(() -> repository()
                .replaceModStateForDirectory(mods("t66"), "old.jar", "new.jar", false));
    }

    @Test
    void t67SnapshotInvalidRejectsReplacement() throws IOException {
        writeProperties(Map.of(SettingsSchema.MOD_STATE_SNAPSHOT_KEY, "{bad"));
        assertRejectedWithoutSideEffects(() -> repository()
                .replaceModStateForDirectory(mods("t67"), "old.jar", "new.jar", false));
    }

    @Test
    void t68SnapshotUnsupportedVersionRejectsReplacement() throws IOException {
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, "{\"version\":2,\"entries\":[]}"));
        assertRejectedWithoutSideEffects(() -> repository()
                .replaceModStateForDirectory(mods("t68"), "old.jar", "new.jar", false));
    }

    @Test
    void t69HistoryInvalidRejectsReplacement() throws IOException {
        writeProperties(Map.of(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, "{bad"));
        assertRejectedWithoutSideEffects(() -> repository()
                .replaceModStateForDirectory(mods("t69"), "old.jar", "new.jar", false));
    }

    @Test
    void t70HistoryUnsupportedVersionRejectsReplacement() throws IOException {
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY,
                "{\"version\":2,\"processed\":[]}"));
        assertRejectedWithoutSideEffects(() -> repository()
                .replaceModStateForDirectory(mods("t70"), "old.jar", "new.jar", false));
    }

    @Test
    void t71DuplicateSnapshotBusinessKeyRejected() throws IOException {
        Path mods = mods("t71a");
        String duplicate = duplicateSnapshotJson(snapshot(mods, "old.jar", ModEnabledState.DISABLED));
        assertEquals(ModStateSnapshotCodec.Status.INVALID,
                ModStateSnapshotCodec.decode(duplicate).status());
        writeProperties(Map.of(SettingsSchema.MOD_STATE_SNAPSHOT_KEY, duplicate));
        assertRejectedWithoutSideEffects(() -> repository()
                .replaceModStateForDirectory(mods, "old.jar", "new.jar", false));
    }

    @Test
    void t71DuplicateHistoryBusinessKeyRejected() throws IOException {
        String duplicate = duplicateHistoryJson(history(entry("instance-key", "old.jar")));
        assertEquals(ModStateMigrationHistoryCodec.Status.INVALID,
                ModStateMigrationHistoryCodec.decode(duplicate).status());
        writeProperties(Map.of(SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, duplicate));
        assertRejectedWithoutSideEffects(() -> repository()
                .replaceModStateForDirectory(mods("t71b"), "old.jar", "new.jar", false));
    }

    @Test
    void t71DuplicatePropertiesKeyRejected() throws IOException {
        writeRaw(SettingsSchema.MOD_STATE_SNAPSHOT_KEY + "={}\n"
                + SettingsSchema.MOD_STATE_SNAPSHOT_KEY + "={}\n");
        assertRejectedWithoutSideEffects(() -> repository()
                .replaceModStateForDirectory(mods("t71c"), "old.jar", "new.jar", false));
    }

    @Test
    void t72IllegalPropertiesUnicodeEscapeRejected() throws IOException {
        writeRaw(SettingsSchema.MAX_MEMORY_KEY + "=\\u12G4\n");
        assertRejectedWithoutSideEffects(() -> repository()
                .replaceModStateForDirectory(mods("t72"), "old.jar", "new.jar", false));
    }

    @Test
    void t73DamagedConfigCannotBypassUnchangedPath() throws IOException {
        Path mods = mods("t73");
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                encodeSnapshot(snapshot(mods, "old.jar", ModEnabledState.DISABLED)),
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, "{bad"));
        assertRejectedWithoutSideEffects(() -> repository()
                .replaceModStateForDirectory(mods, "old.jar", "old.jar", true));
    }

    @Test
    void t74DamagedConfigCannotBypassConflictPath() throws IOException {
        Path legacyMods = mods("t74a");
        writeProperties(Map.of(
                SettingsSchema.DISABLED_MODS_KEY, "{\"k\":[1]}",
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                encodeSnapshot(snapshot(legacyMods, "new.jar", ModEnabledState.ENABLED))));
        byte[] legacyBefore = readSettings();
        IOException legacyFailure = assertThrows(IOException.class,
                () -> repository().replaceModStateForDirectory(
                        legacyMods, "old.jar", "new.jar", false));
        assertFalse(legacyFailure.getCause() instanceof IllegalStateException);
        assertTrue(legacyFailure.getMessage().contains("损坏"));
        assertArrayEquals(legacyBefore, readSettings());
        assertTrue(backupFiles().isEmpty());
        assertTrue(temporaryFiles().isEmpty());

        Path historyMods = mods("t74b");
        writeProperties(Map.of(
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, "{bad",
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY,
                encodeSnapshot(snapshot(historyMods, "new.jar", ModEnabledState.ENABLED))));
        byte[] historyBefore = readSettings();
        IOException historyFailure = assertThrows(IOException.class,
                () -> repository().replaceModStateForDirectory(
                        historyMods, "old.jar", "new.jar", false));
        assertFalse(historyFailure.getCause() instanceof IllegalStateException);
        assertTrue(historyFailure.getMessage().contains("损坏"));
        assertArrayEquals(historyBefore, readSettings());
        assertTrue(backupFiles().isEmpty());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t75BackupTargetCollisionFailsWithoutPublishing() throws IOException {
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        Path existingBackup = dataDirectory.resolve(
                "settings.properties.pre-update-existing.bak");
        Files.writeString(existingBackup, "existing-backup");
        byte[] backupBefore = Files.readAllBytes(existingBackup);
        byte[] before = readSettings();
        SettingsStore store = customStore(
                REAL_WRITER, REAL_PUBLISHER, settingsFile -> existingBackup);

        assertThrows(IOException.class, () -> new ModStateSettingsRepository(store)
                .replaceModStateForDirectory(mods("t75"), "old.jar", "new.jar", true));

        assertArrayEquals(before, readSettings());
        assertArrayEquals(backupBefore, Files.readAllBytes(existingBackup));
        assertEquals(1, backupFiles().size());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t76BackupTemporaryWriteFailureKeepsOriginal() throws IOException {
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings();
        IOException injected = new IOException("backup temp write failed");
        SettingsStore store = customStore(
                (file, content) -> {
                    if (file.getFileName().toString().startsWith(".caml-settings-backup-")) {
                        throw injected;
                    }
                    Files.write(file, content);
                },
                REAL_PUBLISHER,
                ModStateReplacePersistenceTest::uuidBackupTarget);

        IOException thrown = assertThrows(IOException.class,
                () -> new ModStateSettingsRepository(store)
                        .replaceModStateForDirectory(mods("t76"), "old.jar", "new.jar", true));

        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings());
        assertTrue(backupFiles().isEmpty());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t77SnapshotTemporaryWriteFailureKeepsOriginalAndCompletedBackup() throws IOException {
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
                ModStateReplacePersistenceTest::uuidBackupTarget);

        IOException thrown = assertThrows(IOException.class,
                () -> new ModStateSettingsRepository(store)
                        .replaceModStateForDirectory(mods("t77"), "old.jar", "new.jar", true));

        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings());
        assertEquals(1, backupFiles().size());
        assertArrayEquals(before, Files.readAllBytes(backupFiles().get(0)));
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t78AtomicPublishIOExceptionKeepsOriginalAndBackup() throws IOException {
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings();
        IOException injected = new IOException("publish failed");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    throw injected;
                },
                ModStateReplacePersistenceTest::uuidBackupTarget);

        IOException thrown = assertThrows(IOException.class,
                () -> new ModStateSettingsRepository(store)
                        .replaceModStateForDirectory(mods("t78"), "old.jar", "new.jar", true));

        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings());
        assertEquals(1, backupFiles().size());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t79AtomicMoveNotSupportedPropagatesWithoutFallback() throws IOException {
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings();
        AtomicMoveNotSupportedException injected =
                new AtomicMoveNotSupportedException("source", "target", "no atomic move");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    throw injected;
                },
                ModStateReplacePersistenceTest::uuidBackupTarget);

        AtomicMoveNotSupportedException thrown = assertThrows(
                AtomicMoveNotSupportedException.class,
                () -> new ModStateSettingsRepository(store)
                        .replaceModStateForDirectory(mods("t79"), "old.jar", "new.jar", true));

        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t80AssertionErrorPropagatesUnchangedAndCleansTemporaryFiles() throws IOException {
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings();
        AssertionError injected = new AssertionError("publish assertion failure");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    throw injected;
                },
                ModStateReplacePersistenceTest::uuidBackupTarget);

        AssertionError thrown = assertThrows(AssertionError.class,
                () -> new ModStateSettingsRepository(store)
                        .replaceModStateForDirectory(mods("t80"), "old.jar", "new.jar", true));

        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t81SameRepositoryRetrySucceedsAfterFailure() throws IOException {
        Path mods = mods("t81");
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings();
        IOException injected = new IOException("first publish failed");
        AtomicBoolean failFirst = new AtomicBoolean(true);
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    if (failFirst.compareAndSet(true, false)) {
                        throw injected;
                    }
                    REAL_PUBLISHER.publish(source, target);
                },
                ModStateReplacePersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);

        IOException first = assertThrows(IOException.class,
                () -> repository.replaceModStateForDirectory(
                        mods, "old.jar", "new.jar", true));
        assertSame(injected, first);
        assertArrayEquals(before, readSettings());

        assertEquals(WRITTEN,
                repository.replaceModStateForDirectory(mods, "old.jar", "new.jar", true));
        assertNull(explicitState(mods, "old.jar"));
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "new.jar"));
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t82OrdinaryFailurePathsLeaveNoTemporaryFiles() throws IOException {
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        IOException injected = new IOException("publish failed");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    throw injected;
                },
                ModStateReplacePersistenceTest::uuidBackupTarget);

        assertThrows(IOException.class, () -> new ModStateSettingsRepository(store)
                .replaceModStateForDirectory(mods("t82"), "old.jar", "new.jar", true));

        assertTrue(temporaryFiles().isEmpty());
        assertTrue(directoryEntries().stream().noneMatch(name -> name.startsWith(".caml-")));
    }

    @Test
    void t83LossyPathEncodingFailsWithCausedIOException() throws IOException {
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));
        byte[] before = readSettings();
        Path base = dataDirectory.resolve("t83-lossy-base");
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

        IOException failure = assertThrows(IOException.class,
                () -> repository().replaceModStateForDirectory(
                        lossyDirectory, "old.jar", "new.jar", false));

        assertInstanceOf(IllegalArgumentException.class, failure.getCause());
        assertArrayEquals(before, readSettings());
        assertTrue(backupFiles().isEmpty());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t84FailedUpdateKeepsOldSnapshotReadable() throws IOException {
        Path mods = mods("t84");
        ModStateSnapshot oldSnapshot = snapshot(mods, "old.jar", ModEnabledState.DISABLED);
        writeProperties(Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "4096",
                SettingsSchema.MOD_STATE_SNAPSHOT_KEY, encodeSnapshot(oldSnapshot)));
        byte[] before = readSettings();
        IOException injected = new IOException("publish failed");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    throw injected;
                },
                ModStateReplacePersistenceTest::uuidBackupTarget);

        assertSame(injected, assertThrows(IOException.class,
                () -> new ModStateSettingsRepository(store)
                        .replaceModStateForDirectory(mods, "old.jar", "new.jar", false)));

        assertArrayEquals(before, readSettings());
        assertEquals(oldSnapshot, currentSnapshot());
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "old.jar"));
        assertNull(explicitState(mods, "new.jar"));
    }

    @Test
    void t85ConcurrentDifferentModsInSameDirectoryBothRemain() throws Exception {
        Path mods = mods("t85");
        SettingsStore shared = store();
        ModStateSettingsRepository first = new ModStateSettingsRepository(shared);
        ModStateSettingsRepository second = new ModStateSettingsRepository(shared);

        List<ModStateSettingsRepository.CommitResult> results = runConcurrently(
                () -> first.replaceModStateForDirectory(mods, "a.jar", "a2.jar", false),
                () -> second.replaceModStateForDirectory(mods, "b.jar", "b2.jar", true));

        assertEquals(List.of(WRITTEN, WRITTEN), results);
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "a2.jar"));
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "b2.jar"));
        assertEquals(2, currentSnapshot().size());
    }

    @Test
    void t86ConcurrentSameModDifferentDirectoriesBothRemain() throws Exception {
        Path firstMods = mods("t86a");
        Path secondMods = mods("t86b");
        SettingsStore shared = store();
        ModStateSettingsRepository first = new ModStateSettingsRepository(shared);
        ModStateSettingsRepository second = new ModStateSettingsRepository(shared);

        List<ModStateSettingsRepository.CommitResult> results = runConcurrently(
                () -> first.replaceModStateForDirectory(firstMods, "old.jar", "new.jar", false),
                () -> second.replaceModStateForDirectory(secondMods, "old.jar", "new.jar", true));

        assertEquals(List.of(WRITTEN, WRITTEN), results);
        assertEquals(ModEnabledState.ENABLED, explicitState(firstMods, "new.jar"));
        assertEquals(ModEnabledState.DISABLED, explicitState(secondMods, "new.jar"));
        assertEquals(2, currentSnapshot().size());
    }

    @Test
    void t87ConcurrentReplacementAndUnrelatedSettingBothSurvive() throws Exception {
        Path mods = mods("t87");
        SettingsStore shared = store();
        ModStateSettingsRepository repository = new ModStateSettingsRepository(shared);

        List<ModStateSettingsRepository.CommitResult> results = runConcurrently(
                () -> repository.replaceModStateForDirectory(mods, "a.jar", "b.jar", true),
                () -> {
                    shared.update(properties -> properties.setProperty(
                            SettingsSchema.MAX_MEMORY_KEY, "6144"));
                    return WRITTEN;
                });

        assertEquals(List.of(WRITTEN, WRITTEN), results);
        Properties loaded = loadStrict();
        assertEquals("6144", loaded.getProperty(SettingsSchema.MAX_MEMORY_KEY));
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "b.jar"));
    }

    @Test
    void t88TwoRepositoriesSharingStoreConcurrentlyPersistBoth() throws Exception {
        Path mods = mods("t88");
        SettingsStore shared = store();
        ModStateSettingsRepository first = new ModStateSettingsRepository(shared);
        ModStateSettingsRepository second = new ModStateSettingsRepository(shared);

        List<ModStateSettingsRepository.CommitResult> results = runConcurrently(
                () -> first.replaceModStateForDirectory(mods, "a.jar", "b.jar", false),
                () -> second.replaceModStateForDirectory(mods, "c.jar", "d.jar", true));

        assertEquals(List.of(WRITTEN, WRITTEN), results);
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "b.jar"));
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "d.jar"));
        assertEquals(2, currentSnapshot().size());
    }

    @Test
    void t89ConcurrentTwoSourcesSameTargetExactlyOneWins() throws Exception {
        Path mods = mods("t89");
        SettingsStore shared = store();
        ModStateSettingsRepository repository = new ModStateSettingsRepository(shared);
        repository.setModDisabledForDirectory(mods, "A.jar", true);
        repository.setModDisabledForDirectory(mods, "B.jar", false);

        List<ConcurrentResult<ModStateSettingsRepository.CommitResult>> outcomes =
                runConcurrentlyWithErrors(
                        () -> repository.replaceModStateForDirectory(
                                mods, "A.jar", "C.jar", true),
                        () -> repository.replaceModStateForDirectory(
                                mods, "B.jar", "C.jar", false));

        assertEquals(1, outcomes.stream().filter(outcome -> outcome.error() == null).count());
        ConcurrentResult<ModStateSettingsRepository.CommitResult> winner =
                outcomes.stream().filter(outcome -> outcome.error() == null).findFirst().orElseThrow();
        ConcurrentResult<ModStateSettingsRepository.CommitResult> loser =
                outcomes.stream().filter(outcome -> outcome.error() != null).findFirst().orElseThrow();
        assertEquals(WRITTEN, winner.value());
        assertInstanceOf(IOException.class, loser.error());
        assertInstanceOf(IllegalStateException.class, loser.error().getCause());

        ModStateSnapshot snapshot = currentSnapshot();
        assertEquals(1, snapshot.statesForDirectory(mods).entrySet().stream()
                .filter(entry -> entry.getKey().equals("C.jar")).count());
        assertEquals(2, snapshot.size());
        boolean firstWon = snapshot.find(ModStateKey.of(mods, "A.jar")).isEmpty()
                && snapshot.find(ModStateKey.of(mods, "B.jar")).isPresent();
        boolean secondWon = snapshot.find(ModStateKey.of(mods, "B.jar")).isEmpty()
                && snapshot.find(ModStateKey.of(mods, "A.jar")).isPresent();
        assertTrue(firstWon || secondWon);
        assertEquals(firstWon, outcomes.get(0).value() == WRITTEN);
        assertEquals(secondWon, outcomes.get(1).value() == WRITTEN);
        if (firstWon) {
            assertEquals(WRITTEN, outcomes.get(0).value());
            assertNull(outcomes.get(0).error());
            assertNull(outcomes.get(1).value());
            IOException secondError =
                    assertInstanceOf(IOException.class, outcomes.get(1).error());
            assertInstanceOf(IllegalStateException.class, secondError.getCause());
            assertNull(explicitState(mods, "A.jar"));
            assertEquals(ModEnabledState.DISABLED, explicitState(mods, "C.jar"));
            assertEquals(ModEnabledState.ENABLED, explicitState(mods, "B.jar"));
        } else {
            assertEquals(WRITTEN, outcomes.get(1).value());
            assertNull(outcomes.get(1).error());
            assertNull(outcomes.get(0).value());
            IOException firstError =
                    assertInstanceOf(IOException.class, outcomes.get(0).error());
            assertInstanceOf(IllegalStateException.class, firstError.getCause());
            assertNull(explicitState(mods, "B.jar"));
            assertEquals(ModEnabledState.ENABLED, explicitState(mods, "C.jar"));
            assertEquals(ModEnabledState.DISABLED, explicitState(mods, "A.jar"));
        }
    }

    @Test
    void t90WaitingThreadSucceedsAfterOtherThreadFailure() throws Exception {
        Path mods = mods("t90");
        CountDownLatch firstInPublish = new CountDownLatch(1);
        CountDownLatch releaseFailure = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        AtomicBoolean firstPublisher = new AtomicBoolean(true);
        IOException injected = new IOException("first publish fails");
        SettingsStore shared = customStore(
                REAL_WRITER,
                (source, target) -> {
                    if (firstPublisher.compareAndSet(true, false)) {
                        firstInPublish.countDown();
                        try {
                            if (!releaseFailure.await(5, TimeUnit.SECONDS)) {
                                throw new IOException("等待失败注入超时");
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IOException("等待失败注入被中断", e);
                        }
                        throw injected;
                    }
                    REAL_PUBLISHER.publish(source, target);
                },
                ModStateReplacePersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository first = new ModStateSettingsRepository(shared);
        ModStateSettingsRepository second = new ModStateSettingsRepository(shared);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<ConcurrentResult<ModStateSettingsRepository.CommitResult>> firstFuture =
                    executor.submit(() -> callOutcome(
                            () -> first.replaceModStateForDirectory(
                                    mods, "a.jar", "b.jar", false)));
            assertTrue(firstInPublish.await(5, TimeUnit.SECONDS));
            Future<ConcurrentResult<ModStateSettingsRepository.CommitResult>> secondFuture =
                    executor.submit(() -> {
                        secondStarted.countDown();
                        return callOutcome(
                                () -> second.replaceModStateForDirectory(
                                        mods, "c.jar", "d.jar", true));
                    });
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
            releaseFailure.countDown();
            ConcurrentResult<ModStateSettingsRepository.CommitResult> firstOutcome =
                    firstFuture.get(10, TimeUnit.SECONDS);
            ConcurrentResult<ModStateSettingsRepository.CommitResult> secondOutcome =
                    secondFuture.get(10, TimeUnit.SECONDS);
            assertSame(injected, firstOutcome.error());
            assertEquals(WRITTEN, secondOutcome.value());
        } finally {
            releaseFailure.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "d.jar"));
        assertNull(explicitState(mods, "b.jar"));
    }

    @Test
    void t91ConcurrentReplacementAndSetDisabledDifferentKeys() throws Exception {
        Path mods = mods("t91");
        SettingsStore shared = store();
        ModStateSettingsRepository repository = new ModStateSettingsRepository(shared);

        List<ModStateSettingsRepository.CommitResult> results = runConcurrently(
                () -> repository.replaceModStateForDirectory(
                        mods, "a.jar", "b.jar", false),
                () -> repository.setModDisabledForDirectory(mods, "c.jar", true));

        assertEquals(List.of(WRITTEN, WRITTEN), results);
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "b.jar"));
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "c.jar"));
        assertEquals(2, currentSnapshot().size());
    }

    @Test
    void t92NestedStrictWriteIsRejectedAndNotConvertedToConflict() throws IOException {
        Path mods = mods("t92");
        SettingsStore shared = store();
        ModStateSettingsRepository repository = new ModStateSettingsRepository(shared);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> shared.computeStrict(properties -> {
                    repository.replaceModStateForDirectory(
                            mods, "old.jar", "new.jar", false);
                    return new SettingsStore.StrictComputed<>(UNCHANGED, false, false);
                }));

        assertTrue(thrown.getMessage().contains("嵌套"));
        assertTrue(Files.notExists(settingsFile()));
    }

    @Test
    void t93ServiceReplacementEnableDisableAndRename() throws IOException {
        Path game = dataDirectory.resolve("t93/game").toAbsolutePath().normalize();
        Path mods = game.resolve("mods");
        SettingsService service = new SettingsService(dataDirectory);

        service.replaceModStateForDirectory(mods, "old.jar", "middle.jar", false);
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "middle.jar"));
        assertFalse(service.configuredDisabledModsForDirectory(game, "A", mods)
                .contains("middle.jar"));

        service.replaceModStateForDirectory(mods, "middle.jar", "middle.jar", true);
        assertEquals(ModEnabledState.DISABLED, explicitState(mods, "middle.jar"));
        assertTrue(service.configuredDisabledModsForDirectory(game, "A", mods)
                .contains("middle.jar"));

        service.replaceModStateForDirectory(mods, "middle.jar", "final.jar", false);
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "final.jar"));
        assertTrue(service.configuredDisabledModsForDirectory(game, "A", mods).isEmpty());
    }

    @Test
    void t94ServicePropagatesConfigurationException() throws IOException {
        writeProperties(Map.of(SettingsSchema.MOD_STATE_SNAPSHOT_KEY, "{bad"));
        byte[] before = readSettings();

        assertThrows(IOException.class, () -> new SettingsService(dataDirectory)
                .replaceModStateForDirectory(
                        mods("t94"), "old.jar", "new.jar", false));

        assertArrayEquals(before, readSettings());
    }

    @Test
    void t95LegacyReplaceModStateSignatureAndBehaviorRemain() throws IOException {
        Path game = dataDirectory.resolve("t95/game").toAbsolutePath().normalize();
        SettingsService service = new SettingsService(dataDirectory);

        service.replaceModState(game, "A", "old.jar", "new.jar", true);

        assertTrue(service.disabledMods(game, "A").contains("new.jar"));
        assertFalse(service.disabledMods(game, "A").contains("old.jar"));
        assertNull(loadStrict().getProperty(SettingsSchema.MOD_STATE_SNAPSHOT_KEY));
    }

    @Test
    void t96ReplacementDoesNotCreateModsDirectory() throws IOException {
        Path mods = mods("t96");
        assertTrue(Files.notExists(mods));

        new SettingsService(dataDirectory).replaceModStateForDirectory(
                mods, "old.jar", "new.jar", true);

        assertTrue(Files.notExists(mods));
        assertTrue(Files.notExists(mods.getParent()));
    }

    @Test
    void t97RealJarFilesRemainUntouched() throws IOException {
        Path mods = mods("t97");
        writeFile(mods.resolve("old.jar"), "old-bytes");
        writeFile(mods.resolve("other.jar"), "other-bytes");
        Map<String, byte[]> before = fileContents(mods);

        repository().replaceModStateForDirectory(mods, "old.jar", "new.jar", true);

        Map<String, byte[]> after = fileContents(mods);
        assertEquals(before.keySet(), after.keySet());
        before.forEach((name, bytes) -> assertArrayEquals(bytes, after.get(name), name));
        assertTrue(Files.exists(mods.resolve("old.jar")));
        assertTrue(Files.notExists(mods.resolve("new.jar")));
        assertTrue(Files.notExists(mods.resolve("old.jar.disabled")));
    }

    @Test
    void t98OnlyExpectedConfigurationPropertyChangesLogically() throws IOException {
        Path mods = mods("t98");
        String legacy = legacyJson(SettingsCodec.instanceKey(dataDirectory.resolve("t98/game"), "A"),
                "legacy.jar");
        String history = encodeHistory(history(entry("some-instance", "done.jar")));
        writeProperties(Map.of(
                SettingsSchema.MAX_MEMORY_KEY, "6144",
                SettingsSchema.JVM_ARGUMENTS_KEY, "-Xmx4G -Dfoo=bar",
                SettingsSchema.DISABLED_MODS_KEY, legacy,
                SettingsSchema.MOD_STATE_MIGRATION_HISTORY_KEY, history,
                SettingsSchema.INSTANCE_ACCOUNTS_KEY, "{\"k\":\"v\"}",
                "unknownKey", "keep-me"));
        Map<String, String> before = propertyMap(loadStrict());

        repository().replaceModStateForDirectory(mods, "old.jar", "new.jar", false);

        Map<String, String> after = propertyMap(loadStrict());
        assertEquals(Set.of(SettingsSchema.MOD_STATE_SNAPSHOT_KEY),
                difference(after.keySet(), before.keySet()));
        for (String key : before.keySet()) {
            assertEquals(before.get(key), after.get(key), key);
        }
    }

    @Test
    void t99RepeatedSameStateDoesNotProduceAdditionalWrite() throws IOException {
        Path mods = mods("t99");
        AtomicInteger publishCount = new AtomicInteger();
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    publishCount.incrementAndGet();
                    REAL_PUBLISHER.publish(source, target);
                },
                ModStateReplacePersistenceTest::uuidBackupTarget);
        ModStateSettingsRepository repository = new ModStateSettingsRepository(store);

        assertEquals(WRITTEN,
                repository.replaceModStateForDirectory(mods, "a.jar", "a.jar", false));
        assertEquals(UNCHANGED,
                repository.replaceModStateForDirectory(mods, "a.jar", "a.jar", false));

        assertEquals(1, publishCount.get());
        assertEquals(ModEnabledState.ENABLED, explicitState(mods, "a.jar"));
    }

    @Test
    void t100BackendInstancesIsNotWiredToReplaceModStateForDirectory() throws IOException {
        Path sourceFile = findSourceFile(
                "src/main/java/org/chs/camlauncher/backend/api/BackendInstances.java",
                "CAMLBackend/src/main/java/org/chs/camlauncher/backend/api/BackendInstances.java");
        String source = Files.readString(sourceFile, StandardCharsets.UTF_8);

        assertFalse(source.contains("replaceModStateForDirectory"));
        assertTrue(source.contains("settingsService.replaceModState("));
    }

    @Test
    void fixtureDirectoryUsesConfiguredJavaIoTmpdir() {
        Path configured = Path.of(System.getProperty("java.io.tmpdir"))
                .toAbsolutePath()
                .normalize();
        Path fixture = dataDirectory.toAbsolutePath().normalize();

        assertTrue(fixture.startsWith(configured),
                "临时测试目录必须位于 java.io.tmpdir 下: " + fixture + " / " + configured);
        assertTrue(Files.isDirectory(fixture));
    }

    private void assertDifferentNameState(
            ModEnabledState oldState,
            boolean disabled,
            ModEnabledState expectedNewState
    ) throws IOException {
        Path mods = mods("diff-" + oldState + "-" + disabled);
        seedState(mods, "old.jar", oldState);

        assertEquals(WRITTEN,
                repository().replaceModStateForDirectory(
                        mods, "old.jar", "new.jar", disabled));

        assertNull(explicitState(mods, "old.jar"));
        assertEquals(expectedNewState, explicitState(mods, "new.jar"));
    }

    private IOException assertTargetConflict(
            Path mods,
            boolean oldExists,
            ModEnabledState targetState,
            boolean desiredDisabled
    ) throws IOException {
        if (oldExists) {
            seedState(mods, "old.jar", ModEnabledState.ENABLED);
        }
        seedState(mods, "new.jar", targetState);
        byte[] before = readSettings();
        List<Path> backupsBefore = backupFiles();

        IOException thrown = assertThrows(IOException.class,
                () -> repository().replaceModStateForDirectory(
                        mods, "old.jar", "new.jar", desiredDisabled));

        assertInstanceOf(IllegalStateException.class, thrown.getCause());
        assertArrayEquals(before, readSettings());
        assertEquals(backupsBefore, backupFiles());
        assertTrue(temporaryFiles().isEmpty());
        assertEquals(targetState, explicitState(mods, "new.jar"));
        if (oldExists) {
            assertEquals(ModEnabledState.ENABLED, explicitState(mods, "old.jar"));
        } else {
            assertNull(explicitState(mods, "old.jar"));
        }
        return thrown;
    }

    private ModStateSettingsRepository.CommitResult seedState(
            Path mods,
            String fileName,
            ModEnabledState state
    )
            throws IOException {
        return repository().setModDisabledForDirectory(mods, fileName, state.isDisabled());
    }

    private void assertRejectedWithoutSideEffects(Executable action) throws IOException {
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
            String oldFileName,
            String newFileName,
            Class<? extends Throwable> expectedType
    ) throws IOException {
        boolean settingsExisted = Files.exists(settingsFile());
        byte[] before = settingsExisted ? readSettings() : null;

        Throwable thrown = assertThrows(expectedType,
                () -> repository().replaceModStateForDirectory(
                        modsDirectory, oldFileName, newFileName, true));

        assertNotNull(thrown);
        if (settingsExisted) {
            assertArrayEquals(before, readSettings());
        } else {
            assertTrue(Files.notExists(settingsFile()));
        }
        assertTrue(backupFiles().isEmpty());
        assertTrue(temporaryFiles().isEmpty());
        if (modsDirectory != null) {
            assertTrue(Files.notExists(modsDirectory));
        }
    }

    private Path mods(String caseName) {
        return dataDirectory.resolve(caseName).resolve("game").resolve("mods")
                .toAbsolutePath().normalize();
    }

    private Path settingsFile() {
        return dataDirectory.resolve("settings.properties");
    }

    private SettingsStore store() {
        return new SettingsStore(dataDirectory);
    }

    private SettingsStore customStore(
            SettingsStore.TemporaryFileWriter writer,
            SettingsStore.StrictPublisher publisher,
            SettingsStore.BackupTargetProvider backupTargetProvider
    ) {
        return new SettingsStore(dataDirectory, writer, publisher, backupTargetProvider);
    }

    private ModStateSettingsRepository repository() {
        return new ModStateSettingsRepository(store());
    }

    private ModStateSettingsRepository.StateInputs readStateInputs() throws IOException {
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
        return currentSnapshot().find(ModStateKey.of(modsDirectory, fileName)).orElse(null);
    }

    private static ModStateSnapshot snapshot(
            Path modsDirectory,
            String fileName,
            ModEnabledState state
    ) {
        return ModStateSnapshot.empty().with(
                ModStateKey.of(modsDirectory, fileName), state);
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
        LegacyModStateCodec.Decoded decoded = LegacyModStateCodec.decode(nonCanonical);
        assertEquals(LegacyModStateCodec.Status.VALID, decoded.status());
        assertEquals(LegacyModStateCodec.decode(canonical).states(), decoded.states());
        return nonCanonical;
    }

    private static String nonCanonicalSnapshotJson(ModStateSnapshot snapshot) {
        String canonical = ModStateSnapshotCodec.encode(snapshot);
        String entries = canonical.substring(
                canonical.indexOf('['), canonical.lastIndexOf(']') + 1);
        String nonCanonical = "{ \"entries\" : " + entries + ", \"version\" : 1 }";
        assertFalse(canonical.equals(nonCanonical));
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
        assertFalse(canonical.equals(nonCanonical));
        ModStateMigrationHistoryCodec.Decoded decoded =
                ModStateMigrationHistoryCodec.decode(nonCanonical);
        assertEquals(ModStateMigrationHistoryCodec.Status.VALID, decoded.status());
        assertEquals(history, decoded.history().orElseThrow());
        return nonCanonical;
    }

    private static String duplicateSnapshotJson(ModStateSnapshot snapshot) {
        String canonical = ModStateSnapshotCodec.encode(snapshot);
        String entries = canonical.substring(
                canonical.indexOf('[') + 1, canonical.lastIndexOf(']'));
        String duplicate = "{\"version\":1,\"entries\":[" + entries + "," + entries + "]}";
        assertEquals(ModStateSnapshotCodec.Status.INVALID,
                ModStateSnapshotCodec.decode(duplicate).status());
        return duplicate;
    }

    private static String duplicateHistoryJson(ModStateMigrationHistory history) {
        String canonical = ModStateMigrationHistoryCodec.encode(history);
        String entries = canonical.substring(
                canonical.indexOf('[') + 1, canonical.lastIndexOf(']'));
        String duplicate = "{\"version\":1,\"processed\":[" + entries + "," + entries + "]}";
        assertEquals(ModStateMigrationHistoryCodec.Status.INVALID,
                ModStateMigrationHistoryCodec.decode(duplicate).status());
        return duplicate;
    }

    private static Map<String, String> propertyMap(Properties properties) {
        Map<String, String> result = new TreeMap<>();
        for (String name : properties.stringPropertyNames()) {
            result.put(name, properties.getProperty(name));
        }
        return result;
    }

    private static Set<String> difference(Set<String> left, Set<String> right) {
        Map<String, Boolean> result = new LinkedHashMap<>();
        for (String value : left) {
            if (!right.contains(value)) {
                result.put(value, Boolean.TRUE);
            }
        }
        return result.keySet();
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
            return entries.map(path -> path.getFileName().toString()).sorted().toList();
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

    private static void writeFile(Path path, String content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content, StandardCharsets.UTF_8);
    }

    private static Map<String, byte[]> fileContents(Path root) throws IOException {
        Map<String, byte[]> result = new LinkedHashMap<>();
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
                result.put(root.relativize(path).toString(), Files.readAllBytes(path));
            }
        }
        return result;
    }

    private static Path findSourceFile(String relativeToProject, String relativeToRoot)
            throws IOException {
        Path current = Path.of("").toAbsolutePath().normalize();
        while (current != null) {
            Path first = current.resolve(relativeToProject);
            if (Files.isRegularFile(first)) {
                return first;
            }
            Path second = current.resolve(relativeToRoot);
            if (Files.isRegularFile(second)) {
                return second;
            }
            current = current.getParent();
        }
        throw new IOException("找不到源文件: " + relativeToRoot);
    }

    private <T> List<T> runConcurrently(Callable<T> first, Callable<T> second)
            throws Exception {
        List<ConcurrentResult<T>> outcomes = runConcurrentlyWithErrors(first, second);
        List<T> values = new ArrayList<>();
        for (ConcurrentResult<T> outcome : outcomes) {
            if (outcome.error() != null) {
                throw new AssertionError("并发任务意外失败", outcome.error());
            }
            values.add(outcome.value());
        }
        return List.copyOf(values);
    }

    private <T> List<ConcurrentResult<T>> runConcurrentlyWithErrors(
            Callable<T> first,
            Callable<T> second
    ) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<ConcurrentResult<T>> firstFuture = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return callOutcome(first);
            });
            Future<ConcurrentResult<T>> secondFuture = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return callOutcome(second);
            });
            return List.of(
                    firstFuture.get(10, TimeUnit.SECONDS),
                    secondFuture.get(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private static <T> ConcurrentResult<T> callOutcome(Callable<T> callable) {
        try {
            return new ConcurrentResult<>(callable.call(), null);
        } catch (Throwable error) {
            return new ConcurrentResult<>(null, error);
        }
    }

    private record ConcurrentResult<T>(T value, Throwable error) {
    }
}
