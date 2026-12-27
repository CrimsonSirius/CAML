package org.chs.camlauncher.backend.settings;import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;


import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.backend.language.contract.LanguageSelectionMode;
import org.chs.camlauncher.backend.language.contract.LanguageFallbackMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SettingsServiceTest {
    private static final String DEFAULT_LOCATION_NAME = "默认文件夹";

    @TempDir
    Path dataDirectory;

    @Test
    void returnsDefaultWhenFileIsMissing() throws Exception {
        SettingsService service = new SettingsService(dataDirectory);

        assertEquals(SettingsService.DEFAULT_MAX_MEMORY_MB, service.maxMemoryMb());
    }

    @Test
    void persistsMaxMemoryAcrossInstances() throws Exception {
        new SettingsService(dataDirectory).setMaxMemoryMb(8192);

        assertEquals(8192, new SettingsService(dataDirectory).maxMemoryMb());
    }

    @Test
    void fallsBackToDefaultForInvalidValue() throws Exception {
        Files.writeString(dataDirectory.resolve("settings.properties"), "maxMemoryMb=oops\n");

        assertEquals(SettingsService.DEFAULT_MAX_MEMORY_MB,
                new SettingsService(dataDirectory).maxMemoryMb());
    }

    @Test
    void rejectsMemoryBelowMinimum() {
        SettingsService service = new SettingsService(dataDirectory);

        assertThrows(IllegalArgumentException.class, () -> service.setMaxMemoryMb(511));
    }

    @Test
    void jvmArgumentsDefaultToEmptyAndPersist() throws Exception {
        SettingsService service = new SettingsService(dataDirectory);

        assertEquals(SettingsService.DEFAULT_JVM_ARGUMENTS, service.jvmArguments());

        service.setJvmArguments("  -XX:+UseG1GC -Dname=\"hello world\"  ");

        assertEquals(
                "-XX:+UseG1GC -Dname=\"hello world\"",
                new SettingsService(dataDirectory).jvmArguments()
        );
    }

    @Test
    void clearingJvmArgumentsRemovesSetting() throws Exception {
        SettingsService service = new SettingsService(dataDirectory);
        service.setJvmArguments("-XX:+UseG1GC");
        service.setJvmArguments("  ");

        assertEquals(SettingsService.DEFAULT_JVM_ARGUMENTS,
                new SettingsService(dataDirectory).jvmArguments());
    }

    @Test
    void persistsDisabledJavaPathsAndCanReenableThem() throws Exception {
        Path executable = dataDirectory.resolve("jdk").resolve("bin").resolve("java");
        SettingsService service = new SettingsService(dataDirectory);

        service.setJavaDisabled(executable, true);
        assertEquals(List.of(executable.toAbsolutePath().normalize()),
                new SettingsService(dataDirectory).disabledJavaPaths());

        service.setJavaDisabled(executable, false);
        assertTrue(new SettingsService(dataDirectory).disabledJavaPaths().isEmpty());
    }

    @Test
    void persistsGameDirectoryAcrossInstances() throws Exception {
        Path gameDirectory = dataDirectory.resolve("games").resolve(".minecraft");
        new SettingsService(dataDirectory).setGameDirectory(gameDirectory);

        assertEquals(
                gameDirectory.toAbsolutePath().normalize(),
                new SettingsService(dataDirectory).gameDirectory().orElseThrow()
        );
    }

    @Test
    void missingGameDirectoryReturnsEmpty() throws Exception {
        SettingsService service = new SettingsService(dataDirectory);

        assertTrue(service.gameDirectory().isEmpty());
    }

    @Test
    void gameLocationsAlwaysContainDefaultAndCurrentDirectory() throws Exception {
        Path defaultDirectory = dataDirectory.resolve("default");
        Path currentDirectory = dataDirectory.resolve("current");
        SettingsService service = new SettingsService(dataDirectory);
        service.setGameDirectory(currentDirectory);

        List<GameLocation> locations = service.gameLocations(
                defaultDirectory, DEFAULT_LOCATION_NAME);

        assertEquals(2, locations.size());
        assertEquals(defaultDirectory.toAbsolutePath().normalize(), locations.get(0).path());
        assertEquals(DEFAULT_LOCATION_NAME,
                locations.get(0).displayName());
        assertEquals(currentDirectory.toAbsolutePath().normalize(), locations.get(1).path());
        assertEquals("current", locations.get(1).displayName());
    }

    @Test
    void addGameLocationSelectsItAndPersistsDisplayName() throws Exception {
        Path defaultDirectory = dataDirectory.resolve("default");
        Path addedDirectory = dataDirectory.resolve("added");
        Files.createDirectories(addedDirectory);
        SettingsService service = new SettingsService(dataDirectory);

        GameLocation added = service.addGameLocation(addedDirectory, "我的游戏目录");

        assertEquals(addedDirectory.toAbsolutePath().normalize(), added.path());
        assertEquals("我的游戏目录", added.displayName());
        assertEquals(addedDirectory.toAbsolutePath().normalize(),
                service.gameDirectory().orElseThrow());
        assertTrue(new SettingsService(dataDirectory)
                .gameLocations(defaultDirectory, DEFAULT_LOCATION_NAME).stream()
                .anyMatch(location -> location.path().equals(added.path())
                        && location.displayName().equals("我的游戏目录")));
    }

    @Test
    void addGameLocationUsesFolderNameWhenDisplayNameIsBlank() throws Exception {
        Path addedDirectory = dataDirectory.resolve("my-world");
        Files.createDirectories(addedDirectory);

        GameLocation added = new SettingsService(dataDirectory)
                .addGameLocation(addedDirectory, "   ");

        assertEquals("my-world", added.displayName());
    }

    @Test
    void gameLocationNamesPersistAcrossInstances() throws Exception {
        Path defaultDirectory = dataDirectory.resolve("default");
        Path currentDirectory = dataDirectory.resolve("current");
        SettingsService service = new SettingsService(dataDirectory);
        service.setGameDirectory(currentDirectory);
        service.setGameLocationDisplayName(currentDirectory, "主游戏目录");

        List<GameLocation> locations = new SettingsService(dataDirectory)
                .gameLocations(defaultDirectory, DEFAULT_LOCATION_NAME);

        assertTrue(locations.stream().anyMatch(location ->
                location.path().equals(currentDirectory.toAbsolutePath().normalize())
                        && location.displayName().equals("主游戏目录")));
    }

    @Test
    void legacyDefaultLocationNameIsReplacedWithLocalizedName() throws Exception {
        Path defaultDirectory = dataDirectory.resolve(".minecraft");
        String path = defaultDirectory.toAbsolutePath().normalize().toString()
                .replace("\\", "\\\\");
        Files.writeString(dataDirectory.resolve("settings.properties"),
                "gameLocations=[{\"name\":\".minecraft\",\"path\":\"" + path + "\"}]\n");

        List<GameLocation> locations = new SettingsService(dataDirectory)
                .gameLocations(defaultDirectory, DEFAULT_LOCATION_NAME);

        assertEquals(DEFAULT_LOCATION_NAME,
                locations.getFirst().displayName());
    }

    @Test
    void defaultLocationUsesProvidedLocalizedName() throws Exception {
        Path defaultDirectory = dataDirectory.resolve("default");
        SettingsService service = new SettingsService(dataDirectory);

        List<GameLocation> zhLocations = service.gameLocations(defaultDirectory, "默认文件夹");
        List<GameLocation> enLocations = service.gameLocations(defaultDirectory, "Default folder");

        assertEquals("默认文件夹", zhLocations.getFirst().displayName());
        assertEquals("Default folder", enLocations.getFirst().displayName());
    }

    @Test
    void customDefaultLocationNameSurvivesLanguageSwitch() throws Exception {
        Path defaultDirectory = dataDirectory.resolve("default");
        SettingsService service = new SettingsService(dataDirectory);

        service.setGameLocationDisplayName(defaultDirectory, "我的游戏目录");

        List<GameLocation> zhLocations = service.gameLocations(defaultDirectory, "默认文件夹");
        List<GameLocation> enLocations = service.gameLocations(defaultDirectory, "Default folder");

        assertEquals("我的游戏目录", zhLocations.getFirst().displayName());
        assertEquals("我的游戏目录", enLocations.getFirst().displayName());
    }

    @Test
    void defaultsToFullVersionIsolation() throws Exception {
        assertEquals(
                VersionIsolationMode.FULL,
                new SettingsService(dataDirectory).versionIsolationMode()
        );
    }

    @Test
    void persistsVersionIsolationAcrossInstances() throws Exception {
        new SettingsService(dataDirectory).setVersionIsolationMode(VersionIsolationMode.NONE);

        assertEquals(
                VersionIsolationMode.NONE,
                new SettingsService(dataDirectory).versionIsolationMode()
        );
    }

    @Test
    void invalidVersionIsolationFallsBackToFull() throws Exception {
        Files.writeString(dataDirectory.resolve("settings.properties"), "versionIsolation=oops\n");

        assertEquals(
                VersionIsolationMode.FULL,
                new SettingsService(dataDirectory).versionIsolationMode()
        );
    }

    @Test
    void strictVersionIsolationMatchesNormalParsingSemantics() throws Exception {
        SettingsService service = new SettingsService(dataDirectory);

        assertEquals(VersionIsolationMode.FULL, service.versionIsolationModeStrict());

        service.setVersionIsolationMode(VersionIsolationMode.NONE);
        assertEquals(VersionIsolationMode.NONE, service.versionIsolationModeStrict());

        Files.writeString(dataDirectory.resolve("settings.properties"),
                "versionIsolation=unknown\n", StandardCharsets.UTF_8);
        assertEquals(VersionIsolationMode.FULL, service.versionIsolationMode());
        assertEquals(VersionIsolationMode.FULL, service.versionIsolationModeStrict());
    }

    @Test
    void strictVersionIsolationRejectsCorruptPropertiesWithoutQuarantine() throws Exception {
        Path settingsFile = dataDirectory.resolve("settings.properties");
        byte[] corrupt = "versionIsolation=none\njvmArguments=\\uZZZZ\n"
                .getBytes(StandardCharsets.UTF_8);
        Files.write(settingsFile, corrupt);
        SettingsService service = new SettingsService(dataDirectory);

        IOException failure = assertThrows(
                IOException.class, service::versionIsolationModeStrict);

        assertEquals("设置文件格式损坏", failure.getMessage());
        assertArrayEquals(corrupt, Files.readAllBytes(settingsFile));
        try (var entries = Files.list(dataDirectory)) {
            assertTrue(entries.noneMatch(path -> {
                String name = path.getFileName().toString();
                return name.startsWith("settings.properties.corrupt-")
                        || name.startsWith("settings.properties.pre-update-")
                        || name.startsWith(".caml-settings-");
            }));
        }
    }

    @Test
    void recoversCorruptSettingsAndKeepsBackup() throws Exception {
        Files.writeString(dataDirectory.resolve("settings.properties"),
                "jvmArguments=\\uZZZZ\n");
        SettingsService service = new SettingsService(dataDirectory);

        assertEquals(SettingsService.DEFAULT_JVM_ARGUMENTS, service.jvmArguments());
        try (var files = Files.list(dataDirectory)) {
            assertTrue(files.anyMatch(path -> path.getFileName().toString()
                    .startsWith("settings.properties.corrupt-")));
        }

        service.setMaxMemoryMb(8192);
        assertEquals(8192, new SettingsService(dataDirectory).maxMemoryMb());
    }

    @Test
    void defaultsToDefaultDownloadConcurrency() throws Exception {
        assertEquals(
                SettingsService.DEFAULT_DOWNLOAD_CONCURRENCY,
                new SettingsService(dataDirectory).downloadConcurrency()
        );
    }

    @Test
    void archiveExtractionLimitsDefaultAndPersist() throws Exception {
        SettingsService service = new SettingsService(dataDirectory);

        assertEquals(SettingsService.DEFAULT_ARCHIVE_MAX_ENTRIES, service.archiveMaxEntries());
        assertEquals(SettingsService.DEFAULT_ARCHIVE_MAX_ENTRY_MIB, service.archiveMaxEntryMiB());
        assertEquals(SettingsService.DEFAULT_ARCHIVE_MAX_TOTAL_MIB, service.archiveMaxTotalMiB());

        service.setArchiveExtractionLimits(1234, 64, 512);

        SettingsService loaded = new SettingsService(dataDirectory);
        assertEquals(1234, loaded.archiveMaxEntries());
        assertEquals(64, loaded.archiveMaxEntryMiB());
        assertEquals(512, loaded.archiveMaxTotalMiB());
    }

    @Test
    void rejectsInvalidArchiveExtractionLimits() {
        SettingsService service = new SettingsService(dataDirectory);

        assertThrows(IllegalArgumentException.class,
                () -> service.setArchiveExtractionLimits(0, 64, 512));
        assertThrows(IllegalArgumentException.class,
                () -> service.setArchiveExtractionLimits(100, 512, 64));
    }

    @Test
    void persistsDownloadConcurrencyAcrossInstances() throws Exception {
        new SettingsService(dataDirectory).setDownloadConcurrency(64);

        assertEquals(64, new SettingsService(dataDirectory).downloadConcurrency());
    }

    @Test
    void invalidDownloadConcurrencyFallsBackToDefault() throws Exception {
        Files.writeString(dataDirectory.resolve("settings.properties"), "downloadConcurrency=oops\n");

        assertEquals(
                SettingsService.DEFAULT_DOWNLOAD_CONCURRENCY,
                new SettingsService(dataDirectory).downloadConcurrency()
        );
    }

    @Test
    void rejectsDownloadConcurrencyOutsideRange() {
        SettingsService service = new SettingsService(dataDirectory);

        assertThrows(
                IllegalArgumentException.class,
                () -> service.setDownloadConcurrency(SettingsService.MIN_DOWNLOAD_CONCURRENCY - 1)
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> service.setDownloadConcurrency(SettingsService.MAX_DOWNLOAD_CONCURRENCY + 1)
        );
    }

    @Test
    void defaultsToOfficialDownloadSource() throws Exception {
        assertEquals(
                DownloadSourceMode.OFFICIAL,
                new SettingsService(dataDirectory).downloadSourceMode()
        );
        assertEquals("", new SettingsService(dataDirectory).customDownloadApi());
    }

    @Test
    void persistsDownloadSourceAndCustomApiAcrossInstances() throws Exception {
        new SettingsService(dataDirectory).setDownloadSource(
                DownloadSourceMode.CUSTOM, "https://mirror.example/api/");
        new SettingsService(dataDirectory).setDownloadSource(
                DownloadSourceMode.OFFICIAL, "https://mirror.example/api/");

        SettingsService loaded = new SettingsService(dataDirectory);
        assertEquals(DownloadSourceMode.OFFICIAL, loaded.downloadSourceMode());
        assertEquals("https://mirror.example/api/", loaded.customDownloadApi());
    }

    @Test
    void missingLastLaunchedInstanceReturnsEmpty() throws Exception {
        assertTrue(new SettingsService(dataDirectory).lastLaunchedInstanceId().isEmpty());
    }

    @Test
    void persistsLastLaunchedInstanceAcrossInstances() throws Exception {
        new SettingsService(dataDirectory).setLastLaunchedInstanceId("我的 1.21.4");

        assertEquals(
                "我的 1.21.4",
                new SettingsService(dataDirectory).lastLaunchedInstanceId().orElseThrow()
        );
    }

    @Test
    void serializesConcurrentWritesWithoutLosingUpdates() throws Exception {
        SettingsService service = new SettingsService(dataDirectory);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<?> memory = executor.submit(() -> {
                start.await();
                for (int index = 0; index < 100; index++) {
                    service.setMaxMemoryMb(8192);
                }
                return null;
            });
            Future<?> lastInstance = executor.submit(() -> {
                start.await();
                for (int index = 0; index < 100; index++) {
                    service.setLastLaunchedInstanceId("并发实例");
                }
                return null;
            });

            start.countDown();
            memory.get(10, TimeUnit.SECONDS);
            lastInstance.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        SettingsService loaded = new SettingsService(dataDirectory);
        assertEquals(8192, loaded.maxMemoryMb());
        assertEquals("并发实例", loaded.lastLaunchedInstanceId().orElseThrow());
    }

    @Test
    void rejectsBlankLastLaunchedInstance() {
        SettingsService service = new SettingsService(dataDirectory);

        assertThrows(
                IllegalArgumentException.class,
                () -> service.setLastLaunchedInstanceId("  ")
        );
    }

    @Test
    void defaultsToAutomaticJavaSelection() throws Exception {
        SettingsService service = new SettingsService(dataDirectory);

        assertEquals(JavaSelectionMode.AUTO, service.javaSelectionMode());
        assertTrue(service.selectedJavaPath().isEmpty());
        assertTrue(service.manualJavaPaths().isEmpty());
    }

    @Test
    void persistsJavaSelectionAndDeduplicatesManualPaths() throws Exception {
        Path first = dataDirectory.resolve("java-a/bin/java").toAbsolutePath().normalize();
        Path second = dataDirectory.resolve("java-b/bin/java").toAbsolutePath().normalize();
        SettingsService service = new SettingsService(dataDirectory);
        service.addManualJavaPath(first);
        service.addManualJavaPath(second);
        service.addManualJavaPath(first);
        service.setJavaSelection(JavaSelectionMode.MANUAL, second);

        SettingsService loaded = new SettingsService(dataDirectory);
        assertEquals(JavaSelectionMode.MANUAL, loaded.javaSelectionMode());
        assertEquals(second, loaded.selectedJavaPath().orElseThrow());
        assertEquals(List.of(first, second), loaded.manualJavaPaths());
    }

    @Test
    void defaultsToAutomaticLanguageSelection() throws Exception {
        SettingsService service = new SettingsService(dataDirectory);

        assertEquals(LanguageSelectionMode.AUTO, service.languageSelectionMode());
        assertTrue(service.language().isEmpty());
    }

    @Test
    void persistsLanguageSelectionAndNormalizesLocale() throws Exception {
        new SettingsService(dataDirectory).setLanguage(LanguageSelectionMode.MANUAL, "EN-US");

        SettingsService loaded = new SettingsService(dataDirectory);
        assertEquals(LanguageSelectionMode.MANUAL, loaded.languageSelectionMode());
        assertEquals("en_us", loaded.language().orElseThrow());
    }

    @Test
    void persistsLanguageFallbackSelection() throws Exception {
        SettingsService service = new SettingsService(dataDirectory);

        assertEquals(LanguageFallbackMode.KEY, service.languageFallbackMode());
        assertTrue(service.languageFallbackLocale().isEmpty());

        service.setLanguageFallback(LanguageFallbackMode.CUSTOM, "ZH-CN");

        SettingsService loaded = new SettingsService(dataDirectory);
        assertEquals(LanguageFallbackMode.CUSTOM, loaded.languageFallbackMode());
        assertEquals("zh_cn", loaded.languageFallbackLocale().orElseThrow());
    }

    @Test
    void readsLegacyAutoFallbackModeAsSystem() throws Exception {
        Files.writeString(dataDirectory.resolve("settings.properties"),
                "languageFallbackMode=auto\n");

        assertEquals(LanguageFallbackMode.SYSTEM,
                new SettingsService(dataDirectory).languageFallbackMode());
    }

    @Test
    void autoGameLanguageDefaultsTrueAndPersists() throws Exception {
        SettingsService service = new SettingsService(dataDirectory);

        assertTrue(service.autoGameLanguage());
        service.setAutoGameLanguage(false);
        assertFalse(new SettingsService(dataDirectory).autoGameLanguage());
    }

    @Test
    void updateCheckModeDefaultsAutoAndPersists() throws Exception {
        SettingsService service = new SettingsService(dataDirectory);

        assertEquals(UpdateCheckMode.AUTO, service.updateCheckMode());
        service.setUpdateCheckMode(UpdateCheckMode.MANUAL);
        assertEquals(UpdateCheckMode.MANUAL,
                new SettingsService(dataDirectory).updateCheckMode());
    }

    @Test
    void persistsWindowState() throws Exception {
        SettingsService service = new SettingsService(dataDirectory);

        service.setWindowState(new WindowState(120, 80, 1280, 720, true));

        WindowState loaded = new SettingsService(dataDirectory).windowState().orElseThrow();
        assertEquals(120, loaded.x());
        assertEquals(80, loaded.y());
        assertEquals(1280, loaded.width());
        assertEquals(720, loaded.height());
        assertTrue(loaded.maximized());
    }

    @Test
    void ignoresInvalidWindowState() throws Exception {
        Files.writeString(dataDirectory.resolve("settings.properties"),
                "windowX=bad\nwindowY=80\nwindowWidth=1280\nwindowHeight=720\n");

        assertTrue(new SettingsService(dataDirectory).windowState().isEmpty());
    }

    @Test
    void quarantinesCorruptSettingsInsteadOfReusingPartialContent() throws Exception {
        Path settings = dataDirectory.resolve("settings.properties");
        // 前两行合法、第三行是非法 Unicode 转义：Properties.load 会抛 IllegalArgumentException，
        // 且此时前两个键已经写进 Properties 实例。
        Files.writeString(settings,
                "maxMemoryMb=8192\njvmArguments=-Xmx2G\nbroken=\\u12\n");

        SettingsService service = new SettingsService(dataDirectory);

        // 必须整体回退为默认值：不得复用解析到一半的 maxMemoryMb/jvmArguments。
        assertEquals(SettingsService.DEFAULT_MAX_MEMORY_MB, service.maxMemoryMb());
        assertEquals(SettingsService.DEFAULT_JVM_ARGUMENTS, service.jvmArguments());

        assertFalse(Files.exists(settings), "损坏文件应被移走");
        try (var files = Files.list(dataDirectory)) {
            assertTrue(files.anyMatch(path ->
                            path.getFileName().toString().startsWith("settings.properties.corrupt-")),
                    "应生成 settings.properties.corrupt-* 备份");
        }
    }

    @Test
    void doesNotQuarantineWhenSettingsPathCannotBeRead() throws Exception {
        Path settings = dataDirectory.resolve("settings.properties");
        // 把 settings.properties 建成非空目录：读取会失败，但内容并非“损坏”，不能隔离也不能覆盖。
        Files.createDirectory(settings);
        Path marker = Files.writeString(settings.resolve("keep.txt"), "keep");

        SettingsService service = new SettingsService(dataDirectory);

        assertThrows(IOException.class, () -> service.setMaxMemoryMb(8192));
        assertTrue(Files.isDirectory(settings), "读取失败时不得移走原路径");
        assertEquals("keep", Files.readString(marker), "读取失败不得触碰原有内容");
        try (var files = Files.list(dataDirectory)) {
            assertFalse(files.anyMatch(path ->
                            path.getFileName().toString().startsWith("settings.properties.corrupt-")),
                    "读取失败不应产生隔离文件");
        }
    }

    @Test
    void persistsDisabledModsPerInstanceAndGameDirectory() throws Exception {
        Path game = dataDirectory.resolve("game");
        SettingsService service = new SettingsService(dataDirectory);
        service.setModDisabled(game, "cuteJKpww", "sodium.jar", true);

        SettingsService loaded = new SettingsService(dataDirectory);
        assertTrue(loaded.disabledMods(game, "cuteJKpww").contains("sodium.jar"));
        assertTrue(loaded.disabledMods(game, "other").isEmpty());
        assertTrue(loaded.disabledMods(dataDirectory.resolve("other-game"), "cuteJKpww").isEmpty());

        loaded.setModDisabled(game, "cuteJKpww", "sodium.jar", false);
        assertTrue(new SettingsService(dataDirectory)
                .disabledMods(game, "cuteJKpww").isEmpty());
    }

    @Test
    void invalidDisabledModsJsonRejectsSetModDisabledWithoutChangingFile() throws Exception {
        Path game = dataDirectory.resolve("game-corrupt-set");
        writeRawDisabledMods("{not-json");
        byte[] before = Files.readAllBytes(settingsFile());
        SettingsService service = new SettingsService(dataDirectory);

        assertTrue(service.disabledMods(game, "A").isEmpty());
        IOException failure = assertThrows(IOException.class, () ->
                service.setModDisabled(game, "A", "probe.jar", true));
        assertInstanceOf(LegacyModStateCodec.InvalidStateException.class, failure.getCause());

        assertArrayEquals(before, Files.readAllBytes(settingsFile()));
        assertEquals("{not-json", rawDisabledMods());
    }

    @Test
    void invalidDisabledModsJsonRejectsReplaceModStateWithoutChangingFile() throws Exception {
        Path game = dataDirectory.resolve("game-corrupt-replace");
        writeRawDisabledMods("{not-json");
        byte[] before = Files.readAllBytes(settingsFile());
        SettingsService service = new SettingsService(dataDirectory);

        IOException failure = assertThrows(IOException.class, () ->
                service.replaceModState(game, "A", "old.jar", "new.jar", true));
        assertInstanceOf(LegacyModStateCodec.InvalidStateException.class, failure.getCause());

        assertArrayEquals(before, Files.readAllBytes(settingsFile()));
        assertEquals("{not-json", rawDisabledMods());
    }

    @Test
    void nullInstanceStateDoesNotThrowOnReadAndRejectsWrite() throws Exception {
        Path game = dataDirectory.resolve("game-null-value");
        String key = SettingsCodec.instanceKey(game, "A");
        String raw = "{\"" + key + "\":null}";
        writeRawDisabledMods(raw);
        byte[] before = Files.readAllBytes(settingsFile());
        SettingsService service = new SettingsService(dataDirectory);

        assertTrue(service.disabledMods(game, "A").isEmpty());
        IOException failure = assertThrows(IOException.class, () ->
                service.setModDisabled(game, "A", "probe.jar", true));
        assertInstanceOf(LegacyModStateCodec.InvalidStateException.class, failure.getCause());

        assertArrayEquals(before, Files.readAllBytes(settingsFile()));
        assertEquals(raw, rawDisabledMods());
    }

    @Test
    void nullArrayElementIsReadableButRejectsWrite() throws Exception {
        Path game = dataDirectory.resolve("game-null-element");
        String key = SettingsCodec.instanceKey(game, "A");
        String raw = "{\"" + key + "\":[\"old.jar\",null]}";
        writeRawDisabledMods(raw);
        byte[] before = Files.readAllBytes(settingsFile());
        SettingsService service = new SettingsService(dataDirectory);

        assertTrue(service.disabledMods(game, "A").contains("old.jar"));
        IOException failure = assertThrows(IOException.class, () ->
                service.setModDisabled(game, "A", "probe.jar", true));
        assertInstanceOf(LegacyModStateCodec.InvalidStateException.class, failure.getCause());

        assertArrayEquals(before, Files.readAllBytes(settingsFile()));
        assertEquals(raw, rawDisabledMods());
    }

    @Test
    void corruptOtherInstanceRecordIsNotSilentlyDeleted() throws Exception {
        Path game = dataDirectory.resolve("game-other-corrupt");
        String keyA = SettingsCodec.instanceKey(game, "A");
        String keyB = SettingsCodec.instanceKey(game, "B");
        String raw = "{\"" + keyA + "\":[\"keep-sentinel.jar\"],\""
                + keyB + "\":null}";
        writeRawDisabledMods(raw);
        byte[] before = Files.readAllBytes(settingsFile());
        SettingsService service = new SettingsService(dataDirectory);

        assertEquals(Set.of("keep-sentinel.jar"), service.disabledMods(game, "A"));
        IOException failure = assertThrows(IOException.class, () ->
                service.setModDisabled(game, "A", "probe.jar", true));
        assertInstanceOf(LegacyModStateCodec.InvalidStateException.class, failure.getCause());

        assertArrayEquals(before, Files.readAllBytes(settingsFile()));
        assertEquals(raw, rawDisabledMods());
    }

    @Test
    void unknownValidInstanceKeyIsPreservedOnWrite() throws Exception {
        Path game = dataDirectory.resolve("game-unknown-key");
        String key = SettingsCodec.instanceKey(game, "A");
        String raw = "{\"unknown-key\":[\"foo.jar\"],\"" + key + "\":[\"old.jar\"]}";
        writeRawDisabledMods(raw);
        SettingsService service = new SettingsService(dataDirectory);

        service.setModDisabled(game, "A", "probe.jar", true);

        assertEquals(Set.of("old.jar", "probe.jar"), service.disabledMods(game, "A"));
        assertEquals("{\"unknown-key\":[\"foo.jar\"],\"" + key
                + "\":[\"old.jar\",\"probe.jar\"]}", rawDisabledMods());
    }

    @Test
    void deletingLastRecordRemovesDisabledModsProperty() throws Exception {
        Path game = dataDirectory.resolve("game-remove-property");
        SettingsService service = new SettingsService(dataDirectory);
        service.setModDisabled(game, "A", "probe.jar", true);
        assertEquals(Set.of("probe.jar"), service.disabledMods(game, "A"));
        assertNotNull(rawDisabledMods());

        service.setModDisabled(game, "A", "probe.jar", false);

        assertTrue(service.disabledMods(game, "A").isEmpty());
        assertNull(rawDisabledMods());
        assertFalse(Files.readString(settingsFile()).contains("disabledMods"));
    }

    @Test
    void modStateWritesKeepAccountBindingCompatible() throws Exception {
        Path game = dataDirectory.resolve("game-account-compat");
        SettingsService service = new SettingsService(dataDirectory);
        service.setInstanceAccountId(game, "A", "account-123");
        String accountsBefore = rawProperty("instanceAccounts");
        assertEquals("account-123", service.instanceAccountId(game, "A").orElseThrow());

        service.setModDisabled(game, "A", "old.jar", true);
        assertEquals(Set.of("old.jar"), service.disabledMods(game, "A"));
        assertEquals(accountsBefore, rawProperty("instanceAccounts"));
        assertEquals("account-123", service.instanceAccountId(game, "A").orElseThrow());

        writeRawDisabledMods("{not-json");
        assertTrue(service.disabledMods(game, "A").isEmpty());
        byte[] before = Files.readAllBytes(settingsFile());
        IOException failure = assertThrows(IOException.class, () ->
                service.setModDisabled(game, "A", "probe.jar", true));
        assertInstanceOf(LegacyModStateCodec.InvalidStateException.class, failure.getCause());

        assertArrayEquals(before, Files.readAllBytes(settingsFile()));
        assertEquals(accountsBefore, rawProperty("instanceAccounts"));
        assertEquals("account-123", service.instanceAccountId(game, "A").orElseThrow());
        assertTrue(service.instanceAccountBindings().stream().anyMatch(binding ->
                binding.gameDirectory().equals(game.toAbsolutePath().normalize())
                        && binding.instanceId().equals("A")
                        && binding.accountId().equals("account-123")));
    }

    @Test
    void readingCorruptDisabledModsHasNoSideEffects() throws Exception {
        Path game = dataDirectory.resolve("game-read-only");
        String key = SettingsCodec.instanceKey(game, "A");
        writeRawDisabledMods("{\"" + key + "\":[\"old.jar\",null]}");
        byte[] before = Files.readAllBytes(settingsFile());
        List<String> entriesBefore = directoryEntryNames();
        SettingsService service = new SettingsService(dataDirectory);

        for (int index = 0; index < 3; index++) {
            assertTrue(service.disabledMods(game, "A").contains("old.jar"));
        }
        assertTrue(new SettingsService(dataDirectory)
                .disabledMods(game, "A").contains("old.jar"));

        assertArrayEquals(before, Files.readAllBytes(settingsFile()));
        assertEquals(entriesBefore, directoryEntryNames());
    }

    @Test
    void generatesOneClientTokenWhenManyThreadsUseItConcurrently() throws Exception {
        SettingsService service = new SettingsService(dataDirectory);
        int threads = 16;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<String>> results = new ArrayList<>();
            for (int index = 0; index < threads; index++) {
                results.add(executor.submit(() -> {
                    start.await();
                    return service.clientToken();
                }));
            }

            start.countDown();
            Set<String> tokens = new HashSet<>();
            for (Future<String> result : results) {
                tokens.add(result.get(10, TimeUnit.SECONDS));
            }

            // 并发首次调用若各自“先读再写”，会生成多个 token 并互相覆盖。
            assertEquals(1, tokens.size(), "并发首次使用只能产生一个 clientToken");
            String token = tokens.iterator().next();
            assertEquals(token, new SettingsService(dataDirectory).clientToken(),
                    "返回的 token 必须已落盘");
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void keepsExistingClientTokenAcrossCallsAndInstances() throws Exception {
        SettingsService service = new SettingsService(dataDirectory);

        String token = service.clientToken();

        assertFalse(token.isBlank());
        assertEquals(token, service.clientToken(), "同一实例重复调用必须返回同一 token");
        assertEquals(token, new SettingsService(dataDirectory).clientToken(),
                "新实例必须读到已持久化的 token");
    }

    private Path settingsFile() {
        return dataDirectory.resolve("settings.properties");
    }

    private void writeRawDisabledMods(String raw) throws IOException {
        Path settings = settingsFile();
        List<String> lines = Files.exists(settings)
                ? Files.readAllLines(settings, StandardCharsets.UTF_8)
                : List.of();
        List<String> updated = new ArrayList<>();
        boolean replaced = false;
        for (String line : lines) {
            if (line.startsWith("disabledMods=")) {
                if (!replaced) {
                    updated.add("disabledMods=" + raw);
                    replaced = true;
                }
            } else {
                updated.add(line);
            }
        }
        if (!replaced) {
            updated.add("disabledMods=" + raw);
        }
        Files.write(settings, updated, StandardCharsets.UTF_8);
    }

    private String rawDisabledMods() throws IOException {
        return rawProperty("disabledMods");
    }

    private String rawProperty(String key) throws IOException {
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(settingsFile())) {
            properties.load(input);
        }
        return properties.getProperty(key);
    }

    private List<String> directoryEntryNames() throws IOException {
        try (var files = Files.list(dataDirectory)) {
            return files.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }
}
