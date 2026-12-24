package org.chs.camlauncher.backend.settings;

import com.google.gson.Gson;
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
import java.util.Properties;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModStateReadTest {
    private static final Gson GSON = new Gson();

    @TempDir
    Path temp;

    @Test
    void t01MissingConfigReturnsEmptyWithoutCreatingFile() throws IOException {
        Set<String> result = read(game("t01"), "A", mods(game("t01")));

        assertTrue(result.isEmpty());
        assertFalse(Files.exists(settingsFile()));
    }

    @Test
    void t02ConfigWithoutModPropertiesReturnsEmpty() throws IOException {
        writeProperties(Map.of(SettingsSchema.MAX_MEMORY_KEY, "4096"));

        Set<String> result = read(game("t02"), "A", mods(game("t02")));

        assertTrue(result.isEmpty());
        assertTrue(Files.isRegularFile(settingsFile()));
    }

    @Test
    void t03LegacyOnlyKeepsDisabledRecord() throws IOException {
        Path game = game("t03");
        String instanceKey = key(game, "A");
        writeConfig(
                legacyJson(Map.of(instanceKey, List.of("old.jar"))),
                null,
                null);

        assertEquals(Set.of("old.jar"), read(game, "A", mods(game)));
    }

    @Test
    void t04SnapshotDisabledOnlyAddsDisabledRecord() throws IOException {
        Path game = game("t04");
        Path mods = mods(game);
        writeConfig(null, snapshotJson(
                snapshotFor(mods, "old.jar", ModEnabledState.DISABLED)), null);

        assertEquals(Set.of("old.jar"), read(game, "A", mods));
    }

    @Test
    void t05SnapshotEnabledOnlyReturnsEmpty() throws IOException {
        Path game = game("t05");
        Path mods = mods(game);
        writeConfig(null, snapshotJson(
                snapshotFor(mods, "old.jar", ModEnabledState.ENABLED)), null);

        assertTrue(read(game, "A", mods).isEmpty());
    }

    @Test
    void t06ExplicitEnabledOverridesLegacyDisabled() throws IOException {
        Path game = game("t06");
        Path mods = mods(game);
        String instanceKey = key(game, "A");
        writeConfig(
                legacyJson(Map.of(instanceKey, List.of("old.jar"))),
                snapshotJson(snapshotFor(
                        mods, "old.jar", ModEnabledState.ENABLED)),
                null);

        assertTrue(read(game, "A", mods).isEmpty());
    }

    @Test
    void t07LegacyDisabledAndSnapshotDisabledRemainDisabled() throws IOException {
        Path game = game("t07");
        Path mods = mods(game);
        String instanceKey = key(game, "A");
        writeConfig(
                legacyJson(Map.of(instanceKey, List.of("old.jar"))),
                snapshotJson(snapshotFor(
                        mods, "old.jar", ModEnabledState.DISABLED)),
                null);

        assertEquals(Set.of("old.jar"), read(game, "A", mods));
    }

    @Test
    void t08ProcessedIdentityWithoutSnapshotDoesNotFallBackToLegacy()
            throws IOException {
        Path game = game("t08");
        Path mods = mods(game);
        String instanceKey = key(game, "A");
        writeConfig(
                legacyJson(Map.of(instanceKey, List.of("old.jar"))),
                null,
                historyJson(entry(instanceKey, "old.jar")));

        assertTrue(read(game, "A", mods).isEmpty());
    }

    @Test
    void t09ProcessedIdentityWithExplicitDisabledStaysDisabled()
            throws IOException {
        Path game = game("t09");
        Path mods = mods(game);
        String instanceKey = key(game, "A");
        writeConfig(
                legacyJson(Map.of(instanceKey, List.of("old.jar"))),
                snapshotJson(snapshotFor(
                        mods, "old.jar", ModEnabledState.DISABLED)),
                historyJson(entry(instanceKey, "old.jar")));

        assertEquals(Set.of("old.jar"), read(game, "A", mods));
    }

    @Test
    void t10ProcessedIdentityWithExplicitEnabledIsEnabled() throws IOException {
        Path game = game("t10");
        Path mods = mods(game);
        String instanceKey = key(game, "A");
        writeConfig(
                legacyJson(Map.of(instanceKey, List.of("old.jar"))),
                snapshotJson(snapshotFor(
                        mods, "old.jar", ModEnabledState.ENABLED)),
                historyJson(entry(instanceKey, "old.jar")));

        assertTrue(read(game, "A", mods).isEmpty());
    }

    @Test
    void t11OnlyProcessedLegacyFileIsFilteredInSameInstance() throws IOException {
        Path game = game("t11");
        String instanceKey = key(game, "A");
        writeConfig(
                legacyJson(Map.of(instanceKey,
                        List.of("old.jar", "keep.jar"))),
                null,
                historyJson(entry(instanceKey, "old.jar")));

        assertEquals(Set.of("keep.jar"), read(game, "A", mods(game)));
    }

    @Test
    void t12HistoryForInstanceADoesNotFilterInstanceB() throws IOException {
        Path game = game("t12");
        Path mods = mods(game);
        String keyA = key(game, "A");
        String keyB = key(game, "B");
        Map<String, List<String>> legacy = new LinkedHashMap<>();
        legacy.put(keyA, List.of("old.jar"));
        legacy.put(keyB, List.of("old.jar"));
        writeConfig(
                legacyJson(legacy),
                null,
                historyJson(entry(keyA, "old.jar")));

        assertTrue(read(game, "A", mods).isEmpty());
        assertEquals(Set.of("old.jar"), read(game, "B", mods));
    }

    @Test
    void t13HistoryForGameADoesNotFilterSameInstanceIdInGameB()
            throws IOException {
        Path gameA = game("t13-a");
        Path gameB = game("t13-b");
        String keyA = key(gameA, "A");
        String keyB = key(gameB, "A");
        Map<String, List<String>> legacy = new LinkedHashMap<>();
        legacy.put(keyA, List.of("old.jar"));
        legacy.put(keyB, List.of("old.jar"));
        writeConfig(
                legacyJson(legacy),
                null,
                historyJson(entry(keyA, "old.jar")));

        assertTrue(read(gameA, "A", mods(gameA)).isEmpty());
        assertEquals(Set.of("old.jar"), read(gameB, "A", mods(gameB)));
    }

    @Test
    void t14OppositeStatesInDifferentModsDirectoriesAreIndependent()
            throws IOException {
        Path game = game("t14");
        Path modsA = temp.resolve("t14/a/mods").toAbsolutePath().normalize();
        Path modsB = temp.resolve("t14/b/mods").toAbsolutePath().normalize();
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(ModStateKey.of(modsA, "old.jar"), ModEnabledState.DISABLED)
                .with(ModStateKey.of(modsB, "old.jar"), ModEnabledState.ENABLED);
        writeConfig(null, snapshotJson(snapshot), null);

        assertEquals(Set.of("old.jar"), read(game, "A", modsA));
        assertTrue(read(game, "A", modsB).isEmpty());
    }

    @Test
    void t15EquivalentNormalizedModsPathReadsSameSnapshot() throws IOException {
        Path game = game("t15");
        Path normalized = temp.resolve("t15/mods").toAbsolutePath().normalize();
        Path alias = temp.resolve("t15/sub/../mods");
        writeConfig(null, snapshotJson(snapshotFor(
                normalized, "old.jar", ModEnabledState.DISABLED)), null);

        assertEquals(Set.of("old.jar"), read(game, "A", normalized));
        assertEquals(Set.of("old.jar"), read(game, "A", alias));
    }

    @Test
    void t16CaseDifferentFileNamesRemainDistinct() throws IOException {
        Path game = game("t16");
        Path mods = mods(game);
        String instanceKey = key(game, "A");
        writeConfig(
                legacyJson(Map.of(instanceKey,
                        List.of("old.jar", "OLD.jar"))),
                snapshotJson(snapshotFor(
                        mods, "old.jar", ModEnabledState.ENABLED)),
                null);

        assertEquals(Set.of("OLD.jar"), read(game, "A", mods));
    }

    @Test
    void t17ChineseAndEmojiFileNamesRoundTrip() throws IOException {
        Path game = game("t17");
        Path mods = mods(game);
        String instanceKey = key(game, "A");
        String snapshotName = "中文Mod-😀.jar";
        String legacyName = "另一个-😀.jar";
        writeConfig(
                legacyJson(Map.of(instanceKey, List.of(legacyName))),
                snapshotJson(snapshotFor(
                        mods, snapshotName, ModEnabledState.DISABLED)),
                null);

        assertEquals(Set.of(snapshotName, legacyName), read(game, "A", mods));
    }

    @Test
    void t18OtherDirectorySnapshotDoesNotAffectCurrentDirectory()
            throws IOException {
        Path game = game("t18");
        Path currentMods = temp.resolve("t18/current/mods").toAbsolutePath().normalize();
        Path otherMods = temp.resolve("t18/other/mods").toAbsolutePath().normalize();
        writeConfig(null, snapshotJson(snapshotFor(
                otherMods, "old.jar", ModEnabledState.DISABLED)), null);

        assertTrue(read(game, "A", currentMods).isEmpty());
    }

    @Test
    void t19InvalidDriveLegacyNameDoesNotPolluteOldJar() throws IOException {
        Path game = game("t19");
        Path mods = mods(game);
        String instanceKey = key(game, "A");
        writeConfig(
                legacyJson(Map.of(instanceKey, List.of("C:old.jar"))),
                snapshotJson(snapshotFor(
                        mods, "old.jar", ModEnabledState.ENABLED)),
                null);

        Set<String> result = read(game, "A", mods);
        assertEquals(Set.of("C:old.jar"), result);
        assertFalse(result.contains("old.jar"));
    }

    @Test
    void t20FullWidthSpaceLegacyNameDoesNotPolluteOldJar() throws IOException {
        Path game = game("t20");
        Path mods = mods(game);
        String instanceKey = key(game, "A");
        String invalidName = "\u3000old.jar";
        writeConfig(
                legacyJson(Map.of(instanceKey, List.of(invalidName))),
                snapshotJson(snapshotFor(
                        mods, "old.jar", ModEnabledState.ENABLED)),
                null);

        Set<String> result = read(game, "A", mods);
        assertEquals(Set.of(invalidName), result);
        assertFalse(result.contains("old.jar"));
    }

    @Test
    void t21MixedInvalidAndLegalLegacyRecordsKeepLegalFiltering()
            throws IOException {
        Path game = game("t21");
        String instanceKey = key(game, "A");
        writeConfig(
                legacyJson(Map.of(instanceKey,
                        List.of("C:old.jar", "old.jar"))),
                null,
                historyJson(entry(instanceKey, "old.jar")));

        assertEquals(Set.of("C:old.jar"), read(game, "A", mods(game)));
    }

    @Test
    void t22DuplicateLegacyFileNamesProduceSingleResult() throws IOException {
        Path game = game("t22");
        String instanceKey = key(game, "A");
        writeConfig(
                legacyJson(Map.of(instanceKey,
                        List.of("old.jar", "old.jar"))),
                null,
                null);

        Set<String> result = read(game, "A", mods(game));
        assertEquals(1, result.size());
        assertEquals(Set.of("old.jar"), result);
    }

    @Test
    void t23ReturnedSetIsUnmodifiable() throws IOException {
        Path game = game("t23");
        String instanceKey = key(game, "A");
        writeConfig(
                legacyJson(Map.of(instanceKey, List.of("old.jar"))),
                null,
                null);

        Set<String> result = read(game, "A", mods(game));

        assertThrows(UnsupportedOperationException.class,
                () -> result.add("probe.jar"));
        assertThrows(UnsupportedOperationException.class,
                () -> result.remove("old.jar"));
    }

    @Test
    void t24SecondReadSeesConfigChangedBetweenCalls() throws IOException {
        Path game = game("t24");
        Path mods = mods(game);
        String instanceKey = key(game, "A");
        writeConfig(
                legacyJson(Map.of(instanceKey, List.of("old.jar"))),
                null,
                null);
        SettingsService service = new SettingsService(dataDir());

        assertEquals(Set.of("old.jar"),
                service.configuredDisabledModsForDirectory(game, "A", mods));
        service.setModDisabled(game, "A", "old.jar", false);

        assertTrue(service.configuredDisabledModsForDirectory(
                game, "A", mods).isEmpty());
    }

    @Test
    void t25PartialLegacyConfigIsRejected() throws IOException {
        Path game = game("t25");
        String instanceKey = key(game, "A");
        writeConfig(
                "{\"" + instanceKey + "\":[\"old.jar\",null]}",
                null,
                null);

        assertThrows(IOException.class, () -> read(game, "A", mods(game)));
    }

    @Test
    void t26InvalidLegacyConfigIsRejected() throws IOException {
        Path game = game("t26");
        writeConfig("{not-json", null, null);

        assertThrows(IOException.class, () -> read(game, "A", mods(game)));
    }

    @Test
    void t27InvalidSnapshotConfigIsRejected() throws IOException {
        Path game = game("t27");
        writeConfig(null, "{not-json", null);

        assertThrows(IOException.class, () -> read(game, "A", mods(game)));
    }

    @Test
    void t28UnsupportedSnapshotVersionIsRejected() throws IOException {
        Path game = game("t28");
        writeConfig(null, "{\"version\":2,\"entries\":[]}", null);

        assertThrows(IOException.class, () -> read(game, "A", mods(game)));
    }

    @Test
    void t29InvalidHistoryConfigIsRejected() throws IOException {
        Path game = game("t29");
        writeConfig(null, null, "{not-json");

        assertThrows(IOException.class, () -> read(game, "A", mods(game)));
    }

    @Test
    void t30UnsupportedHistoryVersionIsRejected() throws IOException {
        Path game = game("t30");
        writeConfig(null, null, "{\"version\":2}");

        assertThrows(IOException.class, () -> read(game, "A", mods(game)));
    }

    @Test
    void t31DuplicatePropertiesAreRejected() throws IOException {
        Path game = game("t31");
        writeRaw("disabledMods={}\ndisabledMods={}\n");

        assertThrows(IOException.class, () -> read(game, "A", mods(game)));
    }

    @Test
    void t32InvalidPropertiesUnicodeEscapeIsRejected() throws IOException {
        Path game = game("t32");
        writeRaw("disabledMods={}\nbroken=\\u12\n");

        assertThrows(IOException.class, () -> read(game, "A", mods(game)));
    }

    @Test
    void t33AllStrictReadFailuresCreateNoCorruptFiles() throws IOException {
        Path game = game("t33");
        Path mods = mods(game);
        String instanceKey = key(game, "A");

        for (int fixture = 0; fixture < 8; fixture++) {
            writeStrictFailureFixture(fixture, instanceKey);
            byte[] before = readSettings();

            assertThrows(IOException.class, () -> read(game, "A", mods));

            assertArrayEquals(before, readSettings());
            assertEquals(List.of("settings.properties"), directoryEntryNames());
            assertTrue(directoryEntryNames().stream()
                    .noneMatch(name -> name.contains(".corrupt-")));
        }
    }

    @Test
    void t34SuccessfulReadCreatesNoBackupOrTemporaryFiles() throws IOException {
        Path game = game("t34");
        Path mods = mods(game);
        writeConfig(
                legacyJson(Map.of(key(game, "A"), List.of("old.jar"))),
                null,
                null);
        List<String> before = directoryEntryNames();

        assertEquals(Set.of("old.jar"), read(game, "A", mods));

        assertEquals(before, directoryEntryNames());
        assertTrue(backupFiles().isEmpty());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t35SuccessfulAndFailedReadsLeaveConfigBytesUnchanged()
            throws IOException {
        Path game = game("t35");
        Path mods = mods(game);
        writeConfig(
                legacyJson(Map.of(key(game, "A"), List.of("old.jar"))),
                null,
                null);
        byte[] beforeSuccess = readSettings();

        assertEquals(Set.of("old.jar"), read(game, "A", mods));
        assertArrayEquals(beforeSuccess, readSettings());

        writeConfig("{not-json", null, null);
        byte[] beforeFailure = readSettings();
        assertThrows(IOException.class, () -> read(game, "A", mods));
        assertArrayEquals(beforeFailure, readSettings());
    }

    @Test
    void t36LegacyTwoArgumentReaderKeepsOldSemantics() throws IOException {
        Path game = game("t36");
        Path mods = mods(game);
        String instanceKey = key(game, "A");
        writeConfig(
                legacyJson(Map.of(instanceKey, List.of("old.jar"))),
                snapshotJson(snapshotFor(
                        mods, "old.jar", ModEnabledState.ENABLED)),
                historyJson(entry(instanceKey, "old.jar")));
        SettingsService service = new SettingsService(dataDir());

        assertEquals(Set.of("old.jar"), service.disabledMods(game, "A"));
        assertTrue(service.configuredDisabledModsForDirectory(
                game, "A", mods).isEmpty());

        writeConfig("{not-json", null, null);
        assertTrue(new SettingsService(dataDir())
                .disabledMods(game, "A").isEmpty());
        assertThrows(IOException.class,
                () -> new SettingsService(dataDir())
                        .configuredDisabledModsForDirectory(game, "A", mods));
    }

    @Test
    void t37AccountBindingAndUnrelatedSettingsRemainUnchanged()
            throws IOException {
        Path game = game("t37");
        Path mods = mods(game);
        SettingsService service = new SettingsService(dataDir());
        service.setMaxMemoryMb(8192);
        service.setJvmArguments("-XX:+UseG1GC");
        service.setInstanceAccountId(game, "A", "account-123");
        service.setModDisabled(game, "A", "old.jar", true);
        byte[] before = readSettings();

        assertEquals(Set.of("old.jar"),
                service.configuredDisabledModsForDirectory(game, "A", mods));
        assertArrayEquals(before, readSettings());

        SettingsService reloaded = new SettingsService(dataDir());
        assertEquals(8192, reloaded.maxMemoryMb());
        assertEquals("-XX:+UseG1GC", reloaded.jvmArguments());
        assertEquals("account-123",
                reloaded.instanceAccountId(game, "A").orElseThrow());
    }

    private void writeStrictFailureFixture(int fixture, String instanceKey)
            throws IOException {
        switch (fixture) {
            case 0 -> writeRaw("disabledMods={}\ndisabledMods={}\n");
            case 1 -> writeRaw("disabledMods={}\nbroken=\\u12\n");
            case 2 -> writeConfig(
                    "{\"" + instanceKey + "\":[\"old.jar\",null]}",
                    null,
                    null);
            case 3 -> writeConfig("{not-json", null, null);
            case 4 -> writeConfig(null, "{not-json", null);
            case 5 -> writeConfig(
                    null, "{\"version\":2,\"entries\":[]}", null);
            case 6 -> writeConfig(null, null, "{not-json");
            default -> writeConfig(null, null, "{\"version\":2}");
        }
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

    private static Path mods(Path game) {
        return game.resolve("mods");
    }

    private static String key(Path game, String instanceId) {
        return SettingsCodec.instanceKey(game, instanceId);
    }

    private Set<String> read(Path game, String instanceId, Path modsDirectory)
            throws IOException {
        return new SettingsService(dataDir()).configuredDisabledModsForDirectory(
                game, instanceId, modsDirectory);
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
        writeProperties(values);
    }

    private void writeProperties(Map<String, String> values) throws IOException {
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

    private void writeRaw(String content) throws IOException {
        Files.createDirectories(dataDir());
        Files.writeString(settingsFile(), content, StandardCharsets.ISO_8859_1);
    }

    private byte[] readSettings() throws IOException {
        return Files.readAllBytes(settingsFile());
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

    private static LegacyModEntryKey entry(String instanceKey, String fileName) {
        return new LegacyModEntryKey(instanceKey, fileName);
    }

    private static String historyJson(LegacyModEntryKey... entries) {
        return ModStateMigrationHistoryCodec.encode(
                ModStateMigrationHistory.of(Set.of(entries)));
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
}
