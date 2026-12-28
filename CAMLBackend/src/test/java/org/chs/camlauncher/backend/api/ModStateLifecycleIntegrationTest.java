package org.chs.camlauncher.backend.api;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.instance.content.InstanceDetails;
import org.chs.camlauncher.backend.instance.content.InstanceMod;
import org.chs.camlauncher.backend.instance.layout.GameDataLayout;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModStateLifecycleIntegrationTest {
    private static final Gson GSON = new Gson();
    private static final String SNAPSHOT_KEY = "modStateSnapshot";
    private static final String LEGACY_KEY = "disabledMods";
    private static final String HISTORY_KEY = "modStateMigrationHistory";
    private static final String ISOLATION_KEY = "versionIsolation";
    private static final String ACCOUNTS_KEY = "instanceAccounts";
    private static final String MAX_MEMORY_KEY = "maxMemoryMb";

    @TempDir
    Path root;

    @Test
    void environmentUsesInheritedTempDirectory() {
        Path actual = Path.of(System.getProperty("java.io.tmpdir"))
                .toAbsolutePath()
                .normalize();
        System.out.println("java.io.tmpdir=" + actual);
        assertTrue(root.toAbsolutePath().normalize().startsWith(actual),
                "测试临时目录应位于 java.io.tmpdir 下: root=" + root + ", tmpdir=" + actual);
    }

    @Test
    void t01EnableDisableRenameEnableRestartLifecycle() throws Exception {
        Path game = game("t01");
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("old.jar"), "version-1");
        Path data = data("t01");
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                assertScannedEnabled(backend, game, "A", "old.jar", true);

                backend.instances().setModDisabled(game, "A", "old.jar", true);
                assertDirectoryEntries(mods, "old.jar.disabled");
                assertEquals("version-1", readMod(mods.resolve("old.jar.disabled")));
                assertSnapshotState(data, mods, "old.jar", "DISABLED");
                assertScannedEnabled(backend, game, "A", "old.jar", false);

                backend.instances().updateInstanceMod(
                        game, "A", "old.jar",
                        latestFile(server, "new.jar", version2), DownloadListener.NONE);
                assertEquals(1, server.requests());
                assertDirectoryEntries(mods, "new.jar.disabled");
                assertEquals("version-2", readMod(mods.resolve("new.jar.disabled")));
                assertSnapshotState(data, mods, "new.jar", "DISABLED");
                assertNoSnapshotState(data, mods, "old.jar");
                assertScannedEnabled(backend, game, "A", "new.jar", false);

                backend.instances().setModDisabled(game, "A", "new.jar", false);
                assertDirectoryEntries(mods, "new.jar");
                assertEquals("version-2", readMod(mods.resolve("new.jar")));
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
                assertTrue(new SettingsService(data)
                        .configuredDisabledModsForDirectory(game, "A", mods).isEmpty());
                assertScannedEnabled(backend, game, "A", "new.jar", true);
                assertNoTransactionResidue(mods);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertDirectoryEntries(mods, "new.jar");
                assertEquals("version-2", readMod(mods.resolve("new.jar")));
                assertFalse(Files.exists(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("old.jar.disabled")));
                assertFalse(Files.exists(mods.resolve("new.jar.disabled")));
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
                assertNoSnapshotState(data, mods, "old.jar");
                assertTrue(new SettingsService(data)
                        .configuredDisabledModsForDirectory(game, "A", mods).isEmpty());
                assertScannedEnabled(restarted, game, "A", "new.jar", true);
                assertEquals(1, server.requests());
                assertTrue(backupFiles(data).isEmpty());
                assertNoTempArtifacts(data);
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t02DisableEnableSameNameUpdateDisableRestartLifecycle() throws Exception {
        Path game = game("t02");
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("demo.jar.disabled"), "version-1");
        Path data = data("t02");
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                assertScannedEnabled(backend, game, "A", "demo.jar", false);

                backend.instances().setModDisabled(game, "A", "demo.jar", false);
                assertDirectoryEntries(mods, "demo.jar");
                assertEquals("version-1", readMod(mods.resolve("demo.jar")));
                assertSnapshotState(data, mods, "demo.jar", "ENABLED");

                backend.instances().updateInstanceMod(
                        game, "A", "demo.jar",
                        latestFile(server, "demo.jar", version2), DownloadListener.NONE);
                assertEquals(1, server.requests());
                assertDirectoryEntries(mods, "demo.jar");
                assertEquals("version-2", readMod(mods.resolve("demo.jar")));
                assertSnapshotState(data, mods, "demo.jar", "ENABLED");

                backend.instances().setModDisabled(game, "A", "demo.jar", true);
                assertDirectoryEntries(mods, "demo.jar.disabled");
                assertEquals("version-2", readMod(mods.resolve("demo.jar.disabled")));
                assertSnapshotState(data, mods, "demo.jar", "DISABLED");
                assertScannedEnabled(backend, game, "A", "demo.jar", false);
                assertNoTransactionResidue(mods);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertDirectoryEntries(mods, "demo.jar.disabled");
                assertEquals("version-2", readMod(mods.resolve("demo.jar.disabled")));
                assertEquals(Set.of(snapshotEntry(mods, "demo.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertScannedEnabled(restarted, game, "A", "demo.jar", false);
                assertEquals(1, server.requests());
                assertTrue(backupFiles(data).isEmpty());
                assertNoTempArtifacts(data);
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t03TwoConsecutiveRenamesKeepOnlyFinalState() throws Exception {
        Path game = game("t03");
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("a.jar"), "version-1");
        Path data = data("t03");
        byte[] version2 = utf8("version-2");
        byte[] version3 = utf8("version-3");
        try (TestServer bServer = new TestServer("/b.jar", version2);
             TestServer cServer = new TestServer("/c.jar", version3)) {
            try (CAMLBackend backend = backend(data, game)) {
                assertScannedEnabled(backend, game, "A", "a.jar", true);

                backend.instances().updateInstanceMod(
                        game, "A", "a.jar",
                        latestFile(bServer, "/b.jar", "b.jar", version2,
                                HashVerifier.sha1(version2)),
                        DownloadListener.NONE);
                assertEquals(1, bServer.requests());
                assertDirectoryEntries(mods, "b.jar");
                assertEquals("version-2", readMod(mods.resolve("b.jar")));
                assertSnapshotState(data, mods, "b.jar", "ENABLED");
                assertNoSnapshotState(data, mods, "a.jar");

                backend.instances().updateInstanceMod(
                        game, "A", "b.jar",
                        latestFile(cServer, "/c.jar", "c.jar", version3,
                                HashVerifier.sha1(version3)),
                        DownloadListener.NONE);
                assertEquals(1, cServer.requests());
                assertDirectoryEntries(mods, "c.jar");
                assertEquals("version-3", readMod(mods.resolve("c.jar")));
                assertEquals(Set.of(snapshotEntry(mods, "c.jar", "ENABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertNoSnapshotState(data, mods, "a.jar");
                assertNoSnapshotState(data, mods, "b.jar");
                assertNoTransactionResidue(mods);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertDirectoryEntries(mods, "c.jar");
                assertEquals("version-3", readMod(mods.resolve("c.jar")));
                assertEquals(1, bServer.requests());
                assertEquals(1, cServer.requests());
                assertEquals(Set.of(snapshotEntry(mods, "c.jar", "ENABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertScannedEnabled(restarted, game, "A", "c.jar", true);
                assertTrue(backupFiles(data).isEmpty());
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t04TwoConsecutiveDisabledRenamesKeepOnlyFinalDisabledState() throws Exception {
        Path game = game("t04");
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("a.jar.disabled"), "version-1");
        Path data = data("t04");
        byte[] version2 = utf8("version-2");
        byte[] version3 = utf8("version-3");
        try (TestServer bServer = new TestServer("/b.jar", version2);
             TestServer cServer = new TestServer("/c.jar", version3)) {
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().updateInstanceMod(
                        game, "A", "a.jar",
                        latestFile(bServer, "/b.jar", "b.jar", version2,
                                HashVerifier.sha1(version2)),
                        DownloadListener.NONE);
                assertDirectoryEntries(mods, "b.jar.disabled");
                assertEquals("version-2", readMod(mods.resolve("b.jar.disabled")));
                assertEquals(Set.of(snapshotEntry(mods, "b.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));

                backend.instances().updateInstanceMod(
                        game, "A", "b.jar",
                        latestFile(cServer, "/c.jar", "c.jar", version3,
                                HashVerifier.sha1(version3)),
                        DownloadListener.NONE);
                assertDirectoryEntries(mods, "c.jar.disabled");
                assertEquals("version-3", readMod(mods.resolve("c.jar.disabled")));
                assertEquals(Set.of(snapshotEntry(mods, "c.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertNoSnapshotState(data, mods, "a.jar");
                assertNoSnapshotState(data, mods, "b.jar");
                assertNoTransactionResidue(mods);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertDirectoryEntries(mods, "c.jar.disabled");
                assertEquals("version-3", readMod(mods.resolve("c.jar.disabled")));
                assertScannedEnabled(restarted, game, "A", "c.jar", false);
                assertEquals(Set.of(snapshotEntry(mods, "c.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertEquals(1, bServer.requests());
                assertEquals(1, cServer.requests());
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t05SameNameUpdateThenRenameUpdate() throws Exception {
        Path game = game("t05");
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("a.jar"), "version-1");
        Path data = data("t05");
        byte[] version2 = utf8("version-2");
        byte[] version3 = utf8("version-3");
        try (TestServer sameServer = new TestServer("/same.jar", version2);
             TestServer renameServer = new TestServer("/rename.jar", version3)) {
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().updateInstanceMod(
                        game, "A", "a.jar",
                        latestFile(sameServer, "/same.jar", "a.jar", version2,
                                HashVerifier.sha1(version2)),
                        DownloadListener.NONE);
                assertEquals(1, sameServer.requests());
                assertEquals("version-2", readMod(mods.resolve("a.jar")));
                assertEquals(Set.of(snapshotEntry(mods, "a.jar", "ENABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertNoTransactionResidue(mods);

                backend.instances().updateInstanceMod(
                        game, "A", "a.jar",
                        latestFile(renameServer, "/rename.jar", "b.jar", version3,
                                HashVerifier.sha1(version3)),
                        DownloadListener.NONE);
                assertEquals(1, renameServer.requests());
                assertDirectoryEntries(mods, "b.jar");
                assertEquals("version-3", readMod(mods.resolve("b.jar")));
                assertEquals(Set.of(snapshotEntry(mods, "b.jar", "ENABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertScannedEnabled(backend, game, "A", "b.jar", true);
                assertNoTransactionResidue(mods);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertDirectoryEntries(mods, "b.jar");
                assertEquals("version-3", readMod(mods.resolve("b.jar")));
                assertScannedEnabled(restarted, game, "A", "b.jar", true);
                assertEquals(1, sameServer.requests());
                assertEquals(1, renameServer.requests());
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t06UppercaseDisabledSuffixAcrossLifecycle() throws Exception {
        Path game = game("t06");
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("demo.jar.DISABLED"), "version-1");
        Path data = data("t06");
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                InstanceDetails details = backend.instances().inspectInstance(game, "A");
                assertEquals("demo.jar", findMod(details, "demo.jar").fileName());
                assertFalse(findMod(details, "demo.jar").enabled());
                assertDirectoryEntries(mods, "demo.jar.DISABLED");

                backend.instances().setModDisabled(game, "A", "demo.jar", false);
                assertDirectoryEntries(mods, "demo.jar");
                assertEquals("version-1", readMod(mods.resolve("demo.jar")));
                assertSnapshotState(data, mods, "demo.jar", "ENABLED");
                assertScannedEnabled(backend, game, "A", "demo.jar", true);

                backend.instances().setModDisabled(game, "A", "demo.jar", true);
                assertDirectoryEntries(mods, "demo.jar.disabled");
                assertSnapshotState(data, mods, "demo.jar", "DISABLED");

                backend.instances().updateInstanceMod(
                        game, "A", "demo.jar",
                        latestFile(server, "new.jar", version2), DownloadListener.NONE);
                assertEquals(1, server.requests());
                assertDirectoryEntries(mods, "new.jar.disabled");
                assertEquals("version-2", readMod(mods.resolve("new.jar.disabled")));
                assertEquals(Set.of(snapshotEntry(mods, "new.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertNoTransactionResidue(mods);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertDirectoryEntries(mods, "new.jar.disabled");
                assertEquals("version-2", readMod(mods.resolve("new.jar.disabled")));
                assertScannedEnabled(restarted, game, "A", "new.jar", false);
                assertEquals(Set.of(snapshotEntry(mods, "new.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t07TwoNoneInstancesShareDirectoryStateAcrossRestarts() throws Exception {
        Path game = game("t07");
        createInstanceDir(game, "A", false);
        createInstanceDir(game, "B", false);
        Path sharedMods = rootMods(game);
        writeMod(sharedMods.resolve("shared.jar"), "version-1");
        Path data = data("t07");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);

        try (CAMLBackend backend = backend(data, game)) {
            assertArrayEquals(utf8("version-1"),
                    Files.readAllBytes(sharedMods.resolve("shared.jar")));
            backend.instances().setModDisabled(game, "A", "shared.jar", true);
            assertDirectoryEntries(sharedMods, "shared.jar.disabled");
            assertArrayEquals(utf8("version-1"),
                    Files.readAllBytes(sharedMods.resolve("shared.jar.disabled")));
            assertSnapshotState(data, sharedMods, "shared.jar", "DISABLED");
        }

        try (CAMLBackend backend = backend(data, game)) {
            assertArrayEquals(utf8("version-1"),
                    Files.readAllBytes(sharedMods.resolve("shared.jar.disabled")));
            InstanceDetails details = backend.instances().inspectInstance(game, "B");
            assertEquals(sharedMods, details.modsDirectory());
            assertFalse(findMod(details, "shared.jar").enabled());

            backend.instances().setModDisabled(game, "B", "shared.jar", false);
            assertDirectoryEntries(sharedMods, "shared.jar");
            assertArrayEquals(utf8("version-1"),
                    Files.readAllBytes(sharedMods.resolve("shared.jar")));
            assertSnapshotState(data, sharedMods, "shared.jar", "ENABLED");
            assertTrue(new SettingsService(data)
                    .configuredDisabledModsForDirectory(game, "B", sharedMods).isEmpty());
        }

        try (CAMLBackend restarted = backend(data, game)) {
            assertScannedEnabled(restarted, game, "A", "shared.jar", true);
            assertScannedEnabled(restarted, game, "B", "shared.jar", true);
            assertDirectoryEntries(sharedMods, "shared.jar");
            assertArrayEquals(utf8("version-1"),
                    Files.readAllBytes(sharedMods.resolve("shared.jar")));
            assertEquals(Set.of(snapshotEntry(sharedMods, "shared.jar", "ENABLED")),
                    Set.copyOf(snapshotEntries(data)));
            assertNull(rawProperty(data, LEGACY_KEY));
            assertEquals(1, backupFiles(data).size());
            assertNoTempArtifacts(data);
            assertNoTransactionResidue(sharedMods);
        }
    }

    @Test
    void t08TwoNoneInstancesAlternateRenameUpdate() throws Exception {
        Path game = game("t08");
        createInstanceDir(game, "A", false);
        createInstanceDir(game, "B", false);
        Path sharedMods = rootMods(game);
        writeMod(sharedMods.resolve("old.jar"), "version-1");
        Path data = data("t08");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().setModDisabled(game, "A", "old.jar", true);
                assertDirectoryEntries(sharedMods, "old.jar.disabled");
                assertSnapshotState(data, sharedMods, "old.jar", "DISABLED");
            }

            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().updateInstanceMod(
                        game, "B", "old.jar",
                        latestFile(server, "new.jar", version2), DownloadListener.NONE);
                assertEquals(1, server.requests());
                assertDirectoryEntries(sharedMods, "new.jar.disabled");
                assertEquals("version-2", readMod(sharedMods.resolve("new.jar.disabled")));
                assertEquals(Set.of(snapshotEntry(sharedMods, "new.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));
            }

            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().setModDisabled(game, "A", "new.jar", false);
                assertDirectoryEntries(sharedMods, "new.jar");
                assertEquals("version-2", readMod(sharedMods.resolve("new.jar")));
                assertSnapshotState(data, sharedMods, "new.jar", "ENABLED");
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertScannedEnabled(restarted, game, "A", "new.jar", true);
                assertScannedEnabled(restarted, game, "B", "new.jar", true);
                assertDirectoryEntries(sharedMods, "new.jar");
                assertEquals(Set.of(snapshotEntry(sharedMods, "new.jar", "ENABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertEquals(1, server.requests());
                assertNull(rawProperty(data, LEGACY_KEY));
                assertNoTransactionResidue(sharedMods);
            }
        }
    }

    @Test
    void t09TwoFullInstancesKeepSameNamedModsIndependent() throws Exception {
        Path game = game("t09");
        createInstanceDir(game, "A", false);
        createInstanceDir(game, "B", false);
        Path modsA = versionMods(game, "A");
        Path modsB = versionMods(game, "B");
        writeMod(modsA.resolve("demo.jar"), "A-v1");
        writeMod(modsB.resolve("demo.jar"), "B-v1");
        Path data = data("t09");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.FULL);
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().setModDisabled(game, "A", "demo.jar", true);
                assertDirectoryEntries(modsA, "demo.jar.disabled");
                assertEquals("A-v1", readMod(modsA.resolve("demo.jar.disabled")));
                assertSnapshotState(data, modsA, "demo.jar", "DISABLED");
                assertDirectoryEntries(modsB, "demo.jar");
                assertEquals("B-v1", readMod(modsB.resolve("demo.jar")));
                assertNoSnapshotState(data, modsB, "demo.jar");

                backend.instances().updateInstanceMod(
                        game, "A", "demo.jar",
                        latestFile(server, "new.jar", version2), DownloadListener.NONE);
                assertEquals(1, server.requests());
                assertDirectoryEntries(modsA, "new.jar.disabled");
                assertEquals("version-2", readMod(modsA.resolve("new.jar.disabled")));
                assertEquals(Set.of(snapshotEntry(modsA, "new.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));

                assertScannedEnabled(backend, game, "B", "demo.jar", true);
                assertDirectoryEntries(modsB, "demo.jar");
                assertEquals("B-v1", readMod(modsB.resolve("demo.jar")));
                assertNoTransactionResidue(modsA);
                assertNoTransactionResidue(modsB);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertScannedEnabled(restarted, game, "A", "new.jar", false);
                assertScannedEnabled(restarted, game, "B", "demo.jar", true);
                assertEquals("version-2", readMod(modsA.resolve("new.jar.disabled")));
                assertEquals("B-v1", readMod(modsB.resolve("demo.jar")));
                assertEquals(Set.of(snapshotEntry(modsA, "new.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertEquals(1, server.requests());
            }
        }
    }

    @Test
    void t10FullInstancesToggleCrosswiseKeepingTwoDirectoryIdentities() throws Exception {
        Path game = game("t10");
        createInstanceDir(game, "A", false);
        createInstanceDir(game, "B", false);
        Path modsA = versionMods(game, "A");
        Path modsB = versionMods(game, "B");
        writeMod(modsA.resolve("demo.jar"), "A-v1");
        writeMod(modsB.resolve("demo.jar"), "B-v1");
        Path data = data("t10");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.FULL);

        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().setModDisabled(game, "A", "demo.jar", true);
            backend.instances().setModDisabled(game, "B", "demo.jar", true);
            backend.instances().setModDisabled(game, "A", "demo.jar", false);

            assertDirectoryEntries(modsA, "demo.jar");
            assertDirectoryEntries(modsB, "demo.jar.disabled");
            assertEquals("A-v1", readMod(modsA.resolve("demo.jar")));
            assertEquals("B-v1", readMod(modsB.resolve("demo.jar.disabled")));
            assertScannedEnabled(backend, game, "A", "demo.jar", true);
            assertScannedEnabled(backend, game, "B", "demo.jar", false);
            assertEquals(Set.of(
                            snapshotEntry(modsA, "demo.jar", "ENABLED"),
                            snapshotEntry(modsB, "demo.jar", "DISABLED")),
                    Set.copyOf(snapshotEntries(data)));
        }

        try (CAMLBackend restarted = backend(data, game)) {
            assertScannedEnabled(restarted, game, "A", "demo.jar", true);
            assertScannedEnabled(restarted, game, "B", "demo.jar", false);
            assertDirectoryEntries(modsA, "demo.jar");
            assertDirectoryEntries(modsB, "demo.jar.disabled");
            assertEquals(Set.of(
                            snapshotEntry(modsA, "demo.jar", "ENABLED"),
                            snapshotEntry(modsB, "demo.jar", "DISABLED")),
                    Set.copyOf(snapshotEntries(data)));
            assertNoTransactionResidue(modsA);
            assertNoTransactionResidue(modsB);
        }
    }

    @Test
    void t11SameInstanceNoneToFullToNoneKeepsBothDirectoryStates() throws Exception {
        Path game = game("t11");
        createInstanceDir(game, "A", false);
        Path rootDirectory = rootMods(game);
        Path fullDirectory = versionMods(game, "A");
        writeMod(rootDirectory.resolve("demo.jar"), "root-v1");
        writeMod(fullDirectory.resolve("demo.jar"), "full-v1");
        Path data = data("t11");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                InstanceDetails details = backend.instances().inspectInstance(game, "A");
                assertEquals(rootDirectory, details.modsDirectory());
                assertScannedEnabled(backend, game, "A", "demo.jar", true);

                backend.instances().setModDisabled(game, "A", "demo.jar", true);
                assertDirectoryEntries(rootDirectory, "demo.jar.disabled");
                assertDirectoryEntries(fullDirectory, "demo.jar");
                assertSnapshotState(data, rootDirectory, "demo.jar", "DISABLED");
                assertNoSnapshotState(data, fullDirectory, "demo.jar");
            }

            new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.FULL);
            try (CAMLBackend backend = backend(data, game)) {
                InstanceDetails details = backend.instances().inspectInstance(game, "A");
                assertEquals(fullDirectory, details.modsDirectory());
                assertScannedEnabled(backend, game, "A", "demo.jar", true);

                backend.instances().updateInstanceMod(
                        game, "A", "demo.jar",
                        latestFile(server, "full-new.jar", version2), DownloadListener.NONE);
                assertEquals(1, server.requests());
                assertDirectoryEntries(rootDirectory, "demo.jar.disabled");
                assertDirectoryEntries(fullDirectory, "full-new.jar");
                assertEquals("version-2", readMod(fullDirectory.resolve("full-new.jar")));
                assertEquals(Set.of(
                                snapshotEntry(rootDirectory, "demo.jar", "DISABLED"),
                                snapshotEntry(fullDirectory, "full-new.jar", "ENABLED")),
                        Set.copyOf(snapshotEntries(data)));
            }

            new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);
            try (CAMLBackend backend = backend(data, game)) {
                InstanceDetails details = backend.instances().inspectInstance(game, "A");
                assertEquals(rootDirectory, details.modsDirectory());
                assertScannedEnabled(backend, game, "A", "demo.jar", false);
                assertEquals("root-v1", readMod(rootDirectory.resolve("demo.jar.disabled")));
                assertEquals("version-2", readMod(fullDirectory.resolve("full-new.jar")));
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertScannedEnabled(restarted, game, "A", "demo.jar", false);
                assertEquals(Set.of(
                                snapshotEntry(rootDirectory, "demo.jar", "DISABLED"),
                                snapshotEntry(fullDirectory, "full-new.jar", "ENABLED")),
                        Set.copyOf(snapshotEntries(data)));

                new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.FULL);
                assertScannedEnabled(restarted, game, "A", "full-new.jar", true);
                assertFalse(Files.exists(fullDirectory.resolve("demo.jar")));
                assertFalse(Files.exists(fullDirectory.resolve("demo.jar.disabled")));
                assertEquals("root-v1", readMod(rootDirectory.resolve("demo.jar.disabled")));
                assertEquals("version-2", readMod(fullDirectory.resolve("full-new.jar")));
                assertEquals(1, server.requests());
            }
        }
    }

    @Test
    void t12SameInstanceFullToNoneToFullKeepsBothDirectoryStates() throws Exception {
        Path game = game("t12");
        createInstanceDir(game, "A", false);
        Path rootDirectory = rootMods(game);
        Path fullDirectory = versionMods(game, "A");
        writeMod(rootDirectory.resolve("demo.jar"), "root-v1");
        writeMod(fullDirectory.resolve("demo.jar"), "full-v1");
        Path data = data("t12");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.FULL);
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                InstanceDetails details = backend.instances().inspectInstance(game, "A");
                assertEquals(fullDirectory, details.modsDirectory());
                backend.instances().setModDisabled(game, "A", "demo.jar", true);
                assertDirectoryEntries(fullDirectory, "demo.jar.disabled");
                assertDirectoryEntries(rootDirectory, "demo.jar");
                assertSnapshotState(data, fullDirectory, "demo.jar", "DISABLED");
                assertNoSnapshotState(data, rootDirectory, "demo.jar");
            }

            new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);
            try (CAMLBackend backend = backend(data, game)) {
                InstanceDetails details = backend.instances().inspectInstance(game, "A");
                assertEquals(rootDirectory, details.modsDirectory());
                assertScannedEnabled(backend, game, "A", "demo.jar", true);

                backend.instances().updateInstanceMod(
                        game, "A", "demo.jar",
                        latestFile(server, "root-new.jar", version2), DownloadListener.NONE);
                assertEquals(1, server.requests());
                assertDirectoryEntries(rootDirectory, "root-new.jar");
                assertDirectoryEntries(fullDirectory, "demo.jar.disabled");
                assertEquals("version-2", readMod(rootDirectory.resolve("root-new.jar")));
                assertEquals(Set.of(
                                snapshotEntry(rootDirectory, "root-new.jar", "ENABLED"),
                                snapshotEntry(fullDirectory, "demo.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));
            }

            new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.FULL);
            try (CAMLBackend backend = backend(data, game)) {
                assertScannedEnabled(backend, game, "A", "demo.jar", false);
                assertEquals("full-v1", readMod(fullDirectory.resolve("demo.jar.disabled")));
                assertEquals("version-2", readMod(rootDirectory.resolve("root-new.jar")));
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertScannedEnabled(restarted, game, "A", "demo.jar", false);
                assertEquals(Set.of(
                                snapshotEntry(rootDirectory, "root-new.jar", "ENABLED"),
                                snapshotEntry(fullDirectory, "demo.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));
                new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);
                assertScannedEnabled(restarted, game, "A", "root-new.jar", true);
                assertFalse(Files.exists(rootDirectory.resolve("demo.jar")));
                assertEquals(1, server.requests());
            }
        }
    }

    @Test
    void t13ModpackForcesFullEvenThroughExplicitNoneEntry() throws Exception {
        Path game = game("t13");
        createInstanceDir(game, "A", false);
        createInstanceDir(game, "P", true);
        Path rootDirectory = rootMods(game);
        Path packDirectory = versionMods(game, "P");
        writeMod(rootDirectory.resolve("demo.jar"), "root-v1");
        writeMod(packDirectory.resolve("demo.jar"), "pack-v1");
        Path data = data("t13");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                InstanceDetails details = backend.instances().inspectInstance(game, "P");
                assertEquals(packDirectory, details.modsDirectory());
                assertScannedEnabled(backend, game, "P", "demo.jar", true);

                backend.instances().setModDisabled(
                        game, "P", "demo.jar", true, VersionIsolationMode.NONE);
                assertDirectoryEntries(packDirectory, "demo.jar.disabled");
                assertDirectoryEntries(rootDirectory, "demo.jar");
                assertEquals("pack-v1", readMod(packDirectory.resolve("demo.jar.disabled")));
                assertEquals("root-v1", readMod(rootDirectory.resolve("demo.jar")));
                assertSnapshotState(data, packDirectory, "demo.jar", "DISABLED");
                assertNoSnapshotState(data, rootDirectory, "demo.jar");

                backend.instances().updateInstanceMod(
                        game, "P", "demo.jar",
                        latestFile(server, "new.jar", version2),
                        VersionIsolationMode.NONE, DownloadListener.NONE,
                        new DownloadCancellationToken());
                assertEquals(1, server.requests());
                assertDirectoryEntries(packDirectory, "new.jar.disabled");
                assertEquals("version-2", readMod(packDirectory.resolve("new.jar.disabled")));
                assertEquals("root-v1", readMod(rootDirectory.resolve("demo.jar")));
                assertEquals(Set.of(snapshotEntry(packDirectory, "new.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));

                backend.instances().setModDisabled(
                        game, "P", "new.jar", false, VersionIsolationMode.NONE);
                assertDirectoryEntries(packDirectory, "new.jar");
                assertSnapshotState(data, packDirectory, "new.jar", "ENABLED");
            }

            try (CAMLBackend restarted = backend(data, game)) {
                InstanceDetails details = restarted.instances().inspectInstance(game, "P");
                assertEquals(packDirectory, details.modsDirectory());
                assertScannedEnabled(restarted, game, "P", "new.jar", true);
                assertDirectoryEntries(packDirectory, "new.jar");
                assertDirectoryEntries(rootDirectory, "demo.jar");
                assertEquals("root-v1", readMod(rootDirectory.resolve("demo.jar")));
                assertEquals("version-2", readMod(packDirectory.resolve("new.jar")));
                assertEquals(Set.of(snapshotEntry(packDirectory, "new.jar", "ENABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertEquals(1, server.requests());
                assertNoTransactionResidue(rootDirectory);
                assertNoTransactionResidue(packDirectory);
            }
        }
    }

    @Test
    void t14TwoGameDirectoriesWithSameInstanceNameStayIsolated() throws Exception {
        Path gameA = root.resolve("t14").resolve("gameA").toAbsolutePath().normalize();
        Path gameB = root.resolve("t14").resolve("gameB").toAbsolutePath().normalize();
        createInstanceDir(gameA, "A", false);
        createInstanceDir(gameB, "A", false);
        Path modsA = versionMods(gameA, "A");
        Path modsB = versionMods(gameB, "A");
        writeMod(modsA.resolve("demo.jar"), "A-v1");
        writeMod(modsB.resolve("demo.jar"), "B-v1");
        Path data = data("t14");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.FULL);
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, gameA)) {
                backend.instances().setModDisabled(gameA, "A", "demo.jar", true);
                backend.instances().updateInstanceMod(
                        gameA, "A", "demo.jar",
                        latestFile(server, "new.jar", version2), DownloadListener.NONE);
                assertEquals(1, server.requests());
                assertDirectoryEntries(modsA, "new.jar.disabled");
                assertEquals("version-2", readMod(modsA.resolve("new.jar.disabled")));
                assertEquals(Set.of(snapshotEntry(modsA, "new.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));

                assertScannedEnabled(backend, gameB, "A", "demo.jar", true);
                assertDirectoryEntries(modsB, "demo.jar");
                assertEquals("B-v1", readMod(modsB.resolve("demo.jar")));
                assertNoSnapshotState(data, modsB, "demo.jar");
            }

            try (CAMLBackend restarted = backend(data, gameA)) {
                assertScannedEnabled(restarted, gameA, "A", "new.jar", false);
                assertScannedEnabled(restarted, gameB, "A", "demo.jar", true);
                assertEquals("version-2", readMod(modsA.resolve("new.jar.disabled")));
                assertEquals("B-v1", readMod(modsB.resolve("demo.jar")));
                assertEquals(Set.of(snapshotEntry(modsA, "new.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertEquals(1, server.requests());
                assertNoTransactionResidue(modsA);
                assertNoTransactionResidue(modsB);
            }
        }
    }

    @Test
    void t15UnprocessedLegacyRecordLifecycleAcrossRenameAndReaddedFile() throws Exception {
        Path game = game("t15");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("old.jar"), "version-1");
        Path data = data("t15");
        writeProperties(data, Map.of(
                LEGACY_KEY, legacyJson(game, "A", "old.jar"),
                ISOLATION_KEY, "full"));
        String legacyBefore = rawProperty(data, LEGACY_KEY);
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                assertConfiguredDisabled(data, game, "A", mods, "old.jar", true);
                assertScannedEnabled(backend, game, "A", "old.jar", false);

                backend.instances().setModDisabled(game, "A", "old.jar", false);
                assertDirectoryEntries(mods, "old.jar");
                assertSnapshotState(data, mods, "old.jar", "ENABLED");
                assertConfiguredDisabled(data, game, "A", mods, "old.jar", false);
                assertScannedEnabled(backend, game, "A", "old.jar", true);
                assertEquals(legacyBefore, rawProperty(data, LEGACY_KEY));
                assertNull(rawProperty(data, HISTORY_KEY));
                assertEquals(1, backupFiles(data).size());

                backend.instances().updateInstanceMod(
                        game, "A", "old.jar",
                        latestFile(server, "new.jar", version2), DownloadListener.NONE);
                assertEquals(1, server.requests());
                assertDirectoryEntries(mods, "new.jar");
                assertEquals("version-2", readMod(mods.resolve("new.jar")));
                assertEquals(Set.of(snapshotEntry(mods, "new.jar", "ENABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertEquals(legacyBefore, rawProperty(data, LEGACY_KEY));
                assertNull(rawProperty(data, HISTORY_KEY));
                assertEquals(1, backupFiles(data).size());
            }

            writeMod(mods.resolve("old.jar"), "re-added");
            try (CAMLBackend restarted = backend(data, game)) {
                assertDirectoryEntries(mods, "new.jar", "old.jar");
                assertScannedEnabled(restarted, game, "A", "new.jar", true);
                assertScannedEnabled(restarted, game, "A", "old.jar", false);
                assertConfiguredDisabled(data, game, "A", mods, "new.jar", false);
                assertConfiguredDisabled(data, game, "A", mods, "old.jar", true);
                assertEquals(Set.of(snapshotEntry(mods, "new.jar", "ENABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertNoSnapshotState(data, mods, "old.jar");
                assertEquals(legacyBefore, rawProperty(data, LEGACY_KEY));
                assertNull(rawProperty(data, HISTORY_KEY));
                assertEquals(1, backupFiles(data).size());
                assertNoTempArtifacts(data);
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t16ProcessedLegacyRecordLifecycleDoesNotReappear() throws Exception {
        Path game = game("t16");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("old.jar"), "version-1");
        Path data = data("t16");
        String historyBefore = nonCanonicalHistoryJson(game, "A", "old.jar");
        writePropertiesVerified(data, Map.of(
                LEGACY_KEY, nonCanonicalLegacyJson(game, "A", "old.jar"),
                HISTORY_KEY, historyBefore,
                ISOLATION_KEY, "full"));
        String legacyBefore = rawProperty(data, LEGACY_KEY);
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                assertArrayEquals(utf8("version-1"),
                        Files.readAllBytes(mods.resolve("old.jar")));
                assertTrue(historyContains(data, game, "A", "old.jar"));
                assertConfiguredDisabled(data, game, "A", mods, "old.jar", false);
                assertScannedEnabled(backend, game, "A", "old.jar", true);

                backend.instances().setModDisabled(game, "A", "old.jar", false);
                assertDirectoryEntries(mods, "old.jar");
                assertArrayEquals(utf8("version-1"),
                        Files.readAllBytes(mods.resolve("old.jar")));
                assertSnapshotState(data, mods, "old.jar", "ENABLED");
                assertEquals(1, backupFiles(data).size());

                backend.instances().updateInstanceMod(
                        game, "A", "old.jar",
                        latestFile(server, "new.jar", version2), DownloadListener.NONE);
                assertEquals(1, server.requests());
                assertDirectoryEntries(mods, "new.jar");
                assertArrayEquals(version2, Files.readAllBytes(mods.resolve("new.jar")));
                assertEquals(Set.of(snapshotEntry(mods, "new.jar", "ENABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertEquals(legacyBefore, rawProperty(data, LEGACY_KEY));
                assertEquals(historyBefore, rawProperty(data, HISTORY_KEY));
                assertEquals(1, backupFiles(data).size());
            }

            writeMod(mods.resolve("old.jar"), "re-added");
            assertArrayEquals(utf8("re-added"), Files.readAllBytes(mods.resolve("old.jar")));
            try (CAMLBackend restarted = backend(data, game)) {
                assertDirectoryEntries(mods, "new.jar", "old.jar");
                assertArrayEquals(version2, Files.readAllBytes(mods.resolve("new.jar")));
                assertArrayEquals(utf8("re-added"), Files.readAllBytes(mods.resolve("old.jar")));
                assertScannedEnabled(restarted, game, "A", "new.jar", true);
                assertScannedEnabled(restarted, game, "A", "old.jar", true);
                assertConfiguredDisabled(data, game, "A", mods, "old.jar", false);
                assertEquals(Set.of(snapshotEntry(mods, "new.jar", "ENABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertNoSnapshotState(data, mods, "old.jar");
                assertEquals(legacyBefore, rawProperty(data, LEGACY_KEY));
                assertEquals(historyBefore, rawProperty(data, HISTORY_KEY));
                assertTrue(historyContains(data, game, "A", "old.jar"));
                assertEquals(1, backupFiles(data).size());
                assertNoTempArtifacts(data);
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t17RepeatedToggleWithLegacyRecordEndsExplicitlyEnabled() throws Exception {
        Path game = game("t17");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("demo.jar"), "version-1");
        Path data = data("t17");
        writeProperties(data, Map.of(
                LEGACY_KEY, legacyJson(game, "A", "demo.jar"),
                ISOLATION_KEY, "full"));
        String legacyBefore = rawProperty(data, LEGACY_KEY);

        try (CAMLBackend backend = backend(data, game)) {
            assertArrayEquals(utf8("version-1"), Files.readAllBytes(mods.resolve("demo.jar")));
            assertScannedEnabled(backend, game, "A", "demo.jar", false);
            assertConfiguredDisabled(data, game, "A", mods, "demo.jar", true);

            backend.instances().setModDisabled(game, "A", "demo.jar", false);
            assertDirectoryEntries(mods, "demo.jar");
            assertArrayEquals(utf8("version-1"), Files.readAllBytes(mods.resolve("demo.jar")));
            assertSnapshotState(data, mods, "demo.jar", "ENABLED");
            assertScannedEnabled(backend, game, "A", "demo.jar", true);
            assertConfiguredDisabled(data, game, "A", mods, "demo.jar", false);

            backend.instances().setModDisabled(game, "A", "demo.jar", true);
            assertDirectoryEntries(mods, "demo.jar.disabled");
            assertArrayEquals(utf8("version-1"),
                    Files.readAllBytes(mods.resolve("demo.jar.disabled")));
            assertSnapshotState(data, mods, "demo.jar", "DISABLED");
            assertScannedEnabled(backend, game, "A", "demo.jar", false);

            backend.instances().setModDisabled(game, "A", "demo.jar", false);
            assertDirectoryEntries(mods, "demo.jar");
            assertArrayEquals(utf8("version-1"), Files.readAllBytes(mods.resolve("demo.jar")));
            assertSnapshotState(data, mods, "demo.jar", "ENABLED");
            assertScannedEnabled(backend, game, "A", "demo.jar", true);
            assertEquals(legacyBefore, rawProperty(data, LEGACY_KEY));
            assertNull(rawProperty(data, HISTORY_KEY));
            assertEquals(1, backupFiles(data).size());
        }

        try (CAMLBackend restarted = backend(data, game)) {
            assertDirectoryEntries(mods, "demo.jar");
            assertArrayEquals(utf8("version-1"), Files.readAllBytes(mods.resolve("demo.jar")));
            assertEquals(Set.of(snapshotEntry(mods, "demo.jar", "ENABLED")),
                    Set.copyOf(snapshotEntries(data)));
            assertConfiguredDisabled(data, game, "A", mods, "demo.jar", false);
            assertScannedEnabled(restarted, game, "A", "demo.jar", true);
            assertEquals(legacyBefore, rawProperty(data, LEGACY_KEY));
            assertNull(rawProperty(data, HISTORY_KEY));
            assertNoTempArtifacts(data);
            assertNoTransactionResidue(mods);
        }
    }

    @Test
    void t18LegacyRecordForTargetNameIsOverriddenByExplicitEnabled() throws Exception {
        Path game = game("t18");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("old.jar"), "version-1");
        Path data = data("t18");
        writeProperties(data, Map.of(
                LEGACY_KEY, legacyJson(game, "A", "new.jar"),
                ISOLATION_KEY, "full"));
        String legacyBefore = rawProperty(data, LEGACY_KEY);
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                assertScannedEnabled(backend, game, "A", "old.jar", true);
                assertConfiguredDisabled(data, game, "A", mods, "new.jar", true);
                assertConfiguredDisabled(data, game, "A", mods, "old.jar", false);

                backend.instances().updateInstanceMod(
                        game, "A", "old.jar",
                        latestFile(server, "new.jar", version2), DownloadListener.NONE);
                assertEquals(1, server.requests());
                assertDirectoryEntries(mods, "new.jar");
                assertEquals("version-2", readMod(mods.resolve("new.jar")));
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
                assertConfiguredDisabled(data, game, "A", mods, "new.jar", false);
                assertScannedEnabled(backend, game, "A", "new.jar", true);
                assertEquals(legacyBefore, rawProperty(data, LEGACY_KEY));
                assertNull(rawProperty(data, HISTORY_KEY));
                assertEquals(1, backupFiles(data).size());
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertDirectoryEntries(mods, "new.jar");
                assertEquals(Set.of(snapshotEntry(mods, "new.jar", "ENABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertConfiguredDisabled(data, game, "A", mods, "new.jar", false);
                assertScannedEnabled(restarted, game, "A", "new.jar", true);
                assertEquals(legacyBefore, rawProperty(data, LEGACY_KEY));
                assertNull(rawProperty(data, HISTORY_KEY));
                assertEquals(1, backupFiles(data).size());
                assertNoTempArtifacts(data);
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t19NonCanonicalSnapshotAndHistoryRemainStableForIdempotentWrite() throws Exception {
        Path game = game("t19");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("demo.jar.disabled"), "version-1");
        Path data = data("t19");
        String nonCanonicalSnapshot = nonCanonicalSnapshotJson(mods, "demo.jar", "DISABLED");
        String nonCanonicalHistory = nonCanonicalHistoryJson(game, "A", "legacy.jar");
        writePropertiesVerified(data, Map.of(
                ISOLATION_KEY, "full",
                SNAPSHOT_KEY, nonCanonicalSnapshot,
                HISTORY_KEY, nonCanonicalHistory,
                MAX_MEMORY_KEY, "4096",
                "customSentinel", "keep"));
        assertEquals(nonCanonicalSnapshot, rawProperty(data, SNAPSHOT_KEY));
        assertEquals(nonCanonicalHistory, rawProperty(data, HISTORY_KEY));
        byte[] configBefore = Files.readAllBytes(settingsFile(data));
        int backupsBefore = backupFiles(data).size();

        try (CAMLBackend backend = backend(data, game)) {
            assertScannedEnabled(backend, game, "A", "demo.jar", false);
            assertSnapshotState(data, mods, "demo.jar", "DISABLED");

            backend.instances().setModDisabled(game, "A", "demo.jar", true);
            assertArrayEquals(configBefore, Files.readAllBytes(settingsFile(data)));
            assertEquals(backupsBefore, backupFiles(data).size());
            assertEquals(nonCanonicalSnapshot, rawProperty(data, SNAPSHOT_KEY));
            assertEquals(nonCanonicalHistory, rawProperty(data, HISTORY_KEY));
            assertEquals("version-1", readMod(mods.resolve("demo.jar.disabled")));

            backend.instances().setModDisabled(game, "A", "demo.jar", false);
            assertDirectoryEntries(mods, "demo.jar");
            assertEquals("version-1", readMod(mods.resolve("demo.jar")));
            assertSnapshotState(data, mods, "demo.jar", "ENABLED");
            assertEquals(nonCanonicalHistory, rawProperty(data, HISTORY_KEY));
            assertEquals(backupsBefore, backupFiles(data).size());
            assertEquals("4096", rawProperty(data, MAX_MEMORY_KEY));
            assertEquals("keep", rawProperty(data, "customSentinel"));
            assertNull(rawProperty(data, LEGACY_KEY));
        }

        try (CAMLBackend restarted = backend(data, game)) {
            assertScannedEnabled(restarted, game, "A", "demo.jar", true);
            assertSnapshotState(data, mods, "demo.jar", "ENABLED");
            assertEquals(nonCanonicalHistory, rawProperty(data, HISTORY_KEY));
            assertEquals(backupsBefore, backupFiles(data).size());
            assertNoTempArtifacts(data);
            assertNoTransactionResidue(mods);
        }
    }

    @Test
    void t20AccountsUnknownAndDownloadSettingsRemainUnchanged() throws Exception {
        Path game = game("t20");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("old.jar"), "version-1");
        Path data = data("t20");
        String accounts = "{\"account-key\":\"account-1\"}";
        String history = historyJson(game, "A", "legacy-processed.jar");
        String legacy = legacyJson(game, "A", "legacy.jar");
        writeProperties(data, Map.of(
                LEGACY_KEY, legacy,
                HISTORY_KEY, history,
                ACCOUNTS_KEY, accounts,
                MAX_MEMORY_KEY, "4096",
                "customSentinel", "keep-value",
                "downloadConcurrency", "3",
                ISOLATION_KEY, "full"));
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().setModDisabled(game, "A", "old.jar", true);
                assertDirectoryEntries(mods, "old.jar.disabled");
                assertSnapshotState(data, mods, "old.jar", "DISABLED");

                backend.instances().updateInstanceMod(
                        game, "A", "old.jar",
                        latestFile(server, "new.jar", version2), DownloadListener.NONE);
                assertEquals(1, server.requests());
                assertDirectoryEntries(mods, "new.jar.disabled");
                assertEquals("version-2", readMod(mods.resolve("new.jar.disabled")));
                assertSnapshotState(data, mods, "new.jar", "DISABLED");

                backend.instances().setModDisabled(game, "A", "new.jar", false);
                assertDirectoryEntries(mods, "new.jar");
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertDirectoryEntries(mods, "new.jar");
                assertEquals("version-2", readMod(mods.resolve("new.jar")));
                assertScannedEnabled(restarted, game, "A", "new.jar", true);
                assertEquals(legacy, rawProperty(data, LEGACY_KEY));
                assertEquals(history, rawProperty(data, HISTORY_KEY));
                assertEquals(accounts, rawProperty(data, ACCOUNTS_KEY));
                assertEquals("4096", rawProperty(data, MAX_MEMORY_KEY));
                assertEquals("keep-value", rawProperty(data, "customSentinel"));
                assertEquals("3", rawProperty(data, "downloadConcurrency"));
                assertEquals("full", rawProperty(data, ISOLATION_KEY));
                assertEquals(1, backupFiles(data).size());
                assertNoTempArtifacts(data);
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t21WrongHashThenSameBackendSuccessfulUpdate() throws Exception {
        Path game = game("t21");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("old.jar"), "version-1");
        Path data = data("t21");
        writeProperties(data, Map.of(
                MAX_MEMORY_KEY, "4096",
                ISOLATION_KEY, "full"));
        byte[] configBefore = Files.readAllBytes(settingsFile(data));
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                ModFile wrongHash = latestFile(server, "/new.jar", "new.jar", version2,
                        HashVerifier.sha1(utf8("wrong-hash")));

                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", wrongHash, DownloadListener.NONE));
                assertTrue(server.requests() > 0);
                assertEquals("version-1", readMod(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertArrayEquals(configBefore, Files.readAllBytes(settingsFile(data)));
                assertTrue(backupFiles(data).isEmpty());
                assertNoTempArtifacts(data);
                assertNoTransactionResidue(mods);

                server.resetRequests();
                backend.instances().updateInstanceMod(
                        game, "A", "old.jar",
                        latestFile(server, "new.jar", version2), DownloadListener.NONE);
                assertEquals(1, server.requests());
                assertDirectoryEntries(mods, "new.jar");
                assertEquals("version-2", readMod(mods.resolve("new.jar")));
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
                assertEquals(1, backupFiles(data).size());
                assertArrayEquals(configBefore, Files.readAllBytes(backupFiles(data).getFirst()));
                assertNoTransactionResidue(mods);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertDirectoryEntries(mods, "new.jar");
                assertEquals("version-2", readMod(mods.resolve("new.jar")));
                assertScannedEnabled(restarted, game, "A", "new.jar", true);
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
                assertEquals("4096", rawProperty(data, MAX_MEMORY_KEY));
                assertEquals(1, backupFiles(data).size());
                assertNoTempArtifacts(data);
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t22PreCancelledThenFreshTokenSucceeds() throws Exception {
        Path game = game("t22");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("old.jar"), "version-1");
        Path data = data("t22");
        writeProperties(data, Map.of(
                MAX_MEMORY_KEY, "4096",
                ISOLATION_KEY, "full"));
        byte[] configBefore = Files.readAllBytes(settingsFile(data));
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                DownloadCancellationToken cancelled = new DownloadCancellationToken();
                cancelled.cancel();
                assertThrows(InterruptedException.class, () ->
                        backend.instances().updateInstanceMod(
                                game, "A", "old.jar",
                                latestFile(server, "new.jar", version2),
                                VersionIsolationMode.FULL, DownloadListener.NONE, cancelled));

                assertEquals(0, server.requests());
                assertEquals("version-1", readMod(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertArrayEquals(configBefore, Files.readAllBytes(settingsFile(data)));
                assertTrue(backupFiles(data).isEmpty());
                assertNoTransactionResidue(mods);

                backend.instances().updateInstanceMod(
                        game, "A", "old.jar",
                        latestFile(server, "new.jar", version2),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken());
                assertEquals(1, server.requests());
                assertDirectoryEntries(mods, "new.jar");
                assertEquals("version-2", readMod(mods.resolve("new.jar")));
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
                assertEquals(1, backupFiles(data).size());
                assertNoTransactionResidue(mods);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertScannedEnabled(restarted, game, "A", "new.jar", true);
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
                assertEquals(1, server.requests());
                assertNoTempArtifacts(data);
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t23CancelDuringTransferThenRestartAndUpdate() throws Exception {
        Path game = game("t23");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("old.jar"), "version-1");
        Path data = data("t23");
        byte[] partialContent = new byte[8192];
        Arrays.fill(partialContent, (byte) 'x');
        byte[] firstHalf = Arrays.copyOfRange(partialContent, 0, partialContent.length / 2);
        byte[] secondHalf = Arrays.copyOfRange(
                partialContent, partialContent.length / 2, partialContent.length);
        CountDownLatch releaseResponse = new CountDownLatch(1);
        CountDownLatch handlerFinished = new CountDownLatch(1);
        AtomicInteger partialRequests = new AtomicInteger();
        AtomicReference<Throwable> partialFailure = new AtomicReference<>();
        HttpServer partialServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        partialServer.createContext("/partial.jar", exchange -> {
            partialRequests.incrementAndGet();
            try {
                try {
                    exchange.sendResponseHeaders(200, partialContent.length);
                    try (OutputStream output = exchange.getResponseBody()) {
                        output.write(firstHalf);
                        output.flush();
                        if (!releaseResponse.await(5, TimeUnit.SECONDS)) {
                            throw new IOException("timed out waiting to release response");
                        }
                        output.write(secondHalf);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    partialFailure.compareAndSet(null, e);
                } catch (IOException | RuntimeException e) {
                    partialFailure.compareAndSet(null, e);
                    exchange.close();
                } catch (Error e) {
                    partialFailure.compareAndSet(null, e);
                    throw e;
                }
            } finally {
                handlerFinished.countDown();
            }
        });
        partialServer.start();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        byte[] version2 = utf8("version-2");
        try (TestServer fullServer = new TestServer("/full.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                DownloadCancellationToken token = new DownloadCancellationToken();
                CountDownLatch firstProgress = new CountDownLatch(1);
                AtomicInteger maxDownloaded = new AtomicInteger();
                DownloadListener listener = progress -> {
                    maxDownloaded.accumulateAndGet(
                            Math.toIntExact(progress.downloaded()), Math::max);
                    if (progress.downloaded() > 0) {
                        firstProgress.countDown();
                    }
                };
                ModFile partial = latestFile(
                        partialServer.getAddress().getPort(), "/partial.jar", "new.jar",
                        partialContent, HashVerifier.sha1(partialContent));
                Future<?> future = executor.submit(() -> {
                    backend.instances().updateInstanceMod(
                            game, "A", "old.jar", partial, VersionIsolationMode.FULL,
                            listener, token);
                    return null;
                });

                assertTrue(firstProgress.await(5, TimeUnit.SECONDS),
                        "未观察到传输中的有效进度");
                token.cancel();
                releaseResponse.countDown();
                ExecutionException failure = assertThrows(ExecutionException.class,
                        () -> future.get(10, TimeUnit.SECONDS));
                assertTrue(handlerFinished.await(5, TimeUnit.SECONDS),
                        "HTTP Handler 未在超时内结束");
                assertInstanceOf(InterruptedException.class, failure.getCause());
                assertTrue(maxDownloaded.get() > 0
                                && maxDownloaded.get() <= firstHalf.length,
                        "取消后下载层仍处理了第二段响应，实际字节数: " + maxDownloaded.get());
                assertEquals(1, partialRequests.get());
                assertNull(partialFailure.get(), "HTTP Handler 异常: " + partialFailure.get());
                assertEquals("version-1", readMod(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar.disabled")));
                assertFalse(Files.exists(settingsFile(data)));
                assertNoTransactionResidue(mods);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                restarted.instances().updateInstanceMod(
                        game, "A", "old.jar",
                        latestFile(fullServer, "/full.jar", "new.jar", version2,
                                HashVerifier.sha1(version2)),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken());
                assertEquals(1, fullServer.requests());
                assertDirectoryEntries(mods, "new.jar");
                assertEquals("version-2", readMod(mods.resolve("new.jar")));
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
                assertTrue(backupFiles(data).isEmpty());
                assertNoTransactionResidue(mods);
            }
        } finally {
            releaseResponse.countDown();
            executor.shutdownNow();
            try {
                handlerFinished.await(5, TimeUnit.SECONDS);
                if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                    executor.shutdownNow();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                partialServer.stop(0);
            }
        }
    }

    @Test
    void t24CancelOnFinalProgressThenContinueWithToggleAndUpdate() throws Exception {
        Path game = game("t24");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("old.jar"), "version-1");
        Path data = data("t24");
        byte[] version2 = utf8("version-2");
        byte[] version3 = utf8("version-3");
        try (CAMLBackend backend = backend(data, game);
             TestServer cancelServer = new TestServer("/cancel.jar", version2);
             TestServer updateServer = new TestServer("/update.jar", version3)) {
            DownloadCancellationToken token = new DownloadCancellationToken();
            AtomicBoolean cancelledAtFinalProgress = new AtomicBoolean();
            DownloadListener listener = progress -> {
                if (progress.downloaded() == version2.length
                        && cancelledAtFinalProgress.compareAndSet(false, true)) {
                    token.cancel();
                }
            };

            assertThrows(InterruptedException.class, () ->
                    backend.instances().updateInstanceMod(
                            game, "A", "old.jar",
                            latestFile(cancelServer, "/cancel.jar", "new.jar", version2,
                                    HashVerifier.sha1(version2)),
                            VersionIsolationMode.FULL, listener, token));
            assertTrue(cancelledAtFinalProgress.get());
            assertEquals(1, cancelServer.requests());
            assertEquals("version-1", readMod(mods.resolve("old.jar")));
            assertFalse(Files.exists(mods.resolve("new.jar")));
            assertFalse(Files.exists(settingsFile(data)));
            assertNoTransactionResidue(mods);

            backend.instances().setModDisabled(game, "A", "old.jar", true);
            assertDirectoryEntries(mods, "old.jar.disabled");
            assertSnapshotState(data, mods, "old.jar", "DISABLED");

            backend.instances().updateInstanceMod(
                    game, "A", "old.jar",
                    latestFile(updateServer, "/update.jar", "new.jar", version3,
                            HashVerifier.sha1(version3)),
                    VersionIsolationMode.FULL, DownloadListener.NONE,
                    new DownloadCancellationToken());
            assertEquals(1, updateServer.requests());
            assertDirectoryEntries(mods, "new.jar.disabled");
            assertEquals("version-3", readMod(mods.resolve("new.jar.disabled")));
            assertSnapshotState(data, mods, "new.jar", "DISABLED");
            assertNoSnapshotState(data, mods, "old.jar");

            backend.instances().setModDisabled(game, "A", "new.jar", false);
            assertDirectoryEntries(mods, "new.jar");
            assertEquals("version-3", readMod(mods.resolve("new.jar")));
            assertSnapshotState(data, mods, "new.jar", "ENABLED");
            assertNoTransactionResidue(mods);
        }

        try (CAMLBackend restarted = backend(data, game)) {
            assertDirectoryEntries(mods, "new.jar");
            assertEquals("version-3", readMod(mods.resolve("new.jar")));
            assertScannedEnabled(restarted, game, "A", "new.jar", true);
            assertEquals(Set.of(snapshotEntry(mods, "new.jar", "ENABLED")),
                    Set.copyOf(snapshotEntries(data)));
            assertTrue(backupFiles(data).isEmpty());
            assertNoTempArtifacts(data);
            assertNoTransactionResidue(mods);
        }
    }

    @Test
    void t25PhysicalTargetConflictRemovedThenRetrySucceeds() throws Exception {
        Path game = game("t25");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("old.jar"), "version-1");
        writeMod(mods.resolve("new.jar"), "existing-target");
        Path data = data("t25");
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                assertThrows(IOException.class, () ->
                        backend.instances().updateInstanceMod(
                                game, "A", "old.jar",
                                latestFile(server, "new.jar", version2), DownloadListener.NONE));
                assertEquals(0, server.requests());
                assertDirectoryEntries(mods, "new.jar", "old.jar");
                assertEquals("version-1", readMod(mods.resolve("old.jar")));
                assertEquals("existing-target", readMod(mods.resolve("new.jar")));
                assertFalse(Files.exists(settingsFile(data)));
                assertNoTransactionResidue(mods);

                Files.delete(mods.resolve("new.jar"));
                backend.instances().updateInstanceMod(
                        game, "A", "old.jar",
                        latestFile(server, "new.jar", version2), DownloadListener.NONE);
                assertEquals(1, server.requests());
                assertDirectoryEntries(mods, "new.jar");
                assertEquals("version-2", readMod(mods.resolve("new.jar")));
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
                assertNoTransactionResidue(mods);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertScannedEnabled(restarted, game, "A", "new.jar", true);
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
                assertTrue(backupFiles(data).isEmpty());
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t26ExplicitTargetStateConflictRollsBackThenFreshRetrySucceeds() throws Exception {
        Path game = game("t26");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("old.jar"), "version-1");
        Path data = data("t26");
        new SettingsService(data).setModDisabledForDirectory(mods, "new.jar", true);
        byte[] configBefore = Files.readAllBytes(settingsFile(data));
        byte[] version2 = utf8("version-2");
        byte[] version3 = utf8("version-3");
        try (TestServer conflictServer = new TestServer("/new.jar", version2);
             TestServer freshServer = new TestServer("/fresh.jar", version3)) {
            try (CAMLBackend backend = backend(data, game)) {
                IOException failure = assertThrows(IOException.class, () ->
                        backend.instances().updateInstanceMod(
                                game, "A", "old.jar",
                                latestFile(conflictServer, "/new.jar", "new.jar", version2,
                                        HashVerifier.sha1(version2)),
                                DownloadListener.NONE));
                assertInstanceOf(IllegalStateException.class, failure.getCause());
                assertEquals(1, conflictServer.requests());
                assertDirectoryEntries(mods, "old.jar");
                assertEquals("version-1", readMod(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertArrayEquals(configBefore, Files.readAllBytes(settingsFile(data)));
                assertEquals(Set.of(snapshotEntry(mods, "new.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertConfiguredDisabled(data, game, "A", mods, "new.jar", true);
                assertNoTransactionResidue(mods);

                backend.instances().updateInstanceMod(
                        game, "A", "old.jar",
                        latestFile(freshServer, "/fresh.jar", "fresh.jar", version3,
                                HashVerifier.sha1(version3)),
                        DownloadListener.NONE);
                assertEquals(1, freshServer.requests());
                assertDirectoryEntries(mods, "fresh.jar");
                assertEquals("version-3", readMod(mods.resolve("fresh.jar")));
                assertEquals(Set.of(
                                snapshotEntry(mods, "fresh.jar", "ENABLED"),
                                snapshotEntry(mods, "new.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertNoSnapshotState(data, mods, "old.jar");
                assertNoTransactionResidue(mods);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertDirectoryEntries(mods, "fresh.jar");
                assertEquals("version-3", readMod(mods.resolve("fresh.jar")));
                assertScannedEnabled(restarted, game, "A", "fresh.jar", true);
                assertEquals(Set.of(
                                snapshotEntry(mods, "fresh.jar", "ENABLED"),
                                snapshotEntry(mods, "new.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertConfiguredDisabled(data, game, "A", mods, "new.jar", true);
                assertConfiguredDisabled(data, game, "A", mods, "fresh.jar", false);
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t27CorruptionDuringDownloadRestoredThenRetrySucceeds() throws Exception {
        Path game = game("t27");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("old.jar"), "version-1");
        Path data = data("t27");
        writeProperties(data, Map.of(
                MAX_MEMORY_KEY, "4096",
                ISOLATION_KEY, "full"));
        byte[] legalBytes = Files.readAllBytes(settingsFile(data));
        byte[] corruptBytes = utf8("jvmArguments=\\uZZZZ\n");
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                AtomicBoolean injected = new AtomicBoolean();
                AtomicReference<IOException> injectionFailure = new AtomicReference<>();
                DownloadListener listener = progress -> {
                    if (progress.downloaded() > 0 && injected.compareAndSet(false, true)) {
                        try {
                            Files.write(settingsFile(data), corruptBytes);
                        } catch (IOException e) {
                            injectionFailure.set(e);
                        }
                    }
                };

                assertThrows(IOException.class, () ->
                        backend.instances().updateInstanceMod(
                                game, "A", "old.jar",
                                latestFile(server, "new.jar", version2),
                                VersionIsolationMode.FULL, listener,
                                new DownloadCancellationToken()));
                assertTrue(injected.get());
                assertNull(injectionFailure.get());
                assertEquals(1, server.requests());
                assertDirectoryEntries(mods, "old.jar");
                assertEquals("version-1", readMod(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertArrayEquals(corruptBytes, Files.readAllBytes(settingsFile(data)));
                assertTrue(backupFiles(data).isEmpty());
                assertNoTempArtifacts(data);
                assertNoTransactionResidue(mods);

                Files.write(settingsFile(data), legalBytes);
                assertArrayEquals(legalBytes, Files.readAllBytes(settingsFile(data)));
                backend.instances().updateInstanceMod(
                        game, "A", "old.jar",
                        latestFile(server, "new.jar", version2),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken());
                assertEquals(2, server.requests());
                assertDirectoryEntries(mods, "new.jar");
                assertEquals("version-2", readMod(mods.resolve("new.jar")));
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
                assertEquals("4096", rawProperty(data, MAX_MEMORY_KEY));
                assertEquals(1, backupFiles(data).size());
                assertArrayEquals(legalBytes, Files.readAllBytes(backupFiles(data).getFirst()));
                assertNoTempArtifacts(data);
                assertNoTransactionResidue(mods);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertScannedEnabled(restarted, game, "A", "new.jar", true);
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
                assertEquals("4096", rawProperty(data, MAX_MEMORY_KEY));
                assertEquals(1, backupFiles(data).size());
                assertNoTempArtifacts(data);
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t28DoubleFileConflictScanAndFixtureRepairThenUpdate() throws Exception {
        Path game = game("t28");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("demo.jar"), "enabled-v1");
        writeMod(mods.resolve("demo.jar.disabled"), "disabled-v1");
        Path data = data("t28");
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                InstanceDetails details = backend.instances().inspectInstance(game, "A");
                assertFalse(details.mods().isEmpty());
                assertTrue(details.mods().stream()
                        .allMatch(mod -> mod.fileName().equals("demo.jar")));
                assertDirectoryEntries(mods, "demo.jar", "demo.jar.disabled");
                assertEquals("enabled-v1", readMod(mods.resolve("demo.jar")));
                assertEquals("disabled-v1", readMod(mods.resolve("demo.jar.disabled")));
                assertFalse(Files.exists(settingsFile(data)));
                assertNoTransactionResidue(mods);

                assertThrows(IOException.class, () ->
                        backend.instances().setModDisabled(game, "A", "demo.jar", true));
                assertDirectoryEntries(mods, "demo.jar", "demo.jar.disabled");
                assertEquals("enabled-v1", readMod(mods.resolve("demo.jar")));
                assertEquals("disabled-v1", readMod(mods.resolve("demo.jar.disabled")));
                assertFalse(Files.exists(settingsFile(data)));
                assertNoTransactionResidue(mods);

                assertThrows(IOException.class, () ->
                        backend.instances().updateInstanceMod(
                                game, "A", "demo.jar",
                                latestFile(server, "new.jar", version2), DownloadListener.NONE));
                assertEquals(0, server.requests());
                assertDirectoryEntries(mods, "demo.jar", "demo.jar.disabled");
                assertEquals("enabled-v1", readMod(mods.resolve("demo.jar")));
                assertEquals("disabled-v1", readMod(mods.resolve("demo.jar.disabled")));
                assertFalse(Files.exists(settingsFile(data)));
                assertNoTransactionResidue(mods);

                Files.delete(mods.resolve("demo.jar.disabled"));
                backend.instances().updateInstanceMod(
                        game, "A", "demo.jar",
                        latestFile(server, "new.jar", version2), DownloadListener.NONE);
                assertEquals(1, server.requests());
                assertDirectoryEntries(mods, "new.jar");
                assertEquals("version-2", readMod(mods.resolve("new.jar")));
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
                assertNoTransactionResidue(mods);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertDirectoryEntries(mods, "new.jar");
                assertScannedEnabled(restarted, game, "A", "new.jar", true);
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t29RepeatedExplicitEnabledSubmissionsAreByteIdempotent() throws Exception {
        Path game = game("t29");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("demo.jar"), "version-1");
        Path data = data("t29");

        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().setModDisabled(game, "A", "demo.jar", true);
            backend.instances().setModDisabled(game, "A", "demo.jar", false);
            byte[] configBefore = Files.readAllBytes(settingsFile(data));
            byte[] fileBefore = Files.readAllBytes(mods.resolve("demo.jar"));
            int backupsBefore = backupFiles(data).size();

            for (int attempt = 0; attempt < 3; attempt++) {
                backend.instances().setModDisabled(game, "A", "demo.jar", false);
                assertArrayEquals(configBefore, Files.readAllBytes(settingsFile(data)));
                assertEquals(backupsBefore, backupFiles(data).size());
                assertArrayEquals(fileBefore, Files.readAllBytes(mods.resolve("demo.jar")));
                assertSnapshotState(data, mods, "demo.jar", "ENABLED");
            }
        }

        try (CAMLBackend restarted = backend(data, game)) {
            assertDirectoryEntries(mods, "demo.jar");
            assertEquals("version-1", readMod(mods.resolve("demo.jar")));
            assertScannedEnabled(restarted, game, "A", "demo.jar", true);
            assertSnapshotState(data, mods, "demo.jar", "ENABLED");
            assertTrue(backupFiles(data).isEmpty());
            assertNoTempArtifacts(data);
            assertNoTransactionResidue(mods);
        }
    }

    @Test
    void t30RepeatedExplicitDisabledSubmissionsAreByteIdempotent() throws Exception {
        Path game = game("t30");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("demo.jar.disabled"), "version-1");
        Path data = data("t30");

        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().setModDisabled(game, "A", "demo.jar", true);
            byte[] configBefore = Files.readAllBytes(settingsFile(data));
            byte[] fileBefore = Files.readAllBytes(mods.resolve("demo.jar.disabled"));
            int backupsBefore = backupFiles(data).size();

            for (int attempt = 0; attempt < 3; attempt++) {
                backend.instances().setModDisabled(game, "A", "demo.jar", true);
                assertArrayEquals(configBefore, Files.readAllBytes(settingsFile(data)));
                assertEquals(backupsBefore, backupFiles(data).size());
                assertArrayEquals(fileBefore, Files.readAllBytes(mods.resolve("demo.jar.disabled")));
                assertSnapshotState(data, mods, "demo.jar", "DISABLED");
            }
        }

        try (CAMLBackend restarted = backend(data, game)) {
            assertDirectoryEntries(mods, "demo.jar.disabled");
            assertEquals("version-1", readMod(mods.resolve("demo.jar.disabled")));
            assertScannedEnabled(restarted, game, "A", "demo.jar", false);
            assertSnapshotState(data, mods, "demo.jar", "DISABLED");
            assertTrue(backupFiles(data).isEmpty());
            assertNoTempArtifacts(data);
            assertNoTransactionResidue(mods);
        }
    }

    @Test
    void t31FirstSnapshotBackupCreatedExactlyOnceAcrossLifecycle() throws Exception {
        Path game = game("t31");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("old.jar"), "version-1");
        Path data = data("t31");
        writeProperties(data, Map.of(
                MAX_MEMORY_KEY, "4096",
                "customSentinel", "keep"));
        byte[] originalConfig = Files.readAllBytes(settingsFile(data));
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().setModDisabled(game, "A", "old.jar", true);
                assertDirectoryEntries(mods, "old.jar.disabled");
                assertSnapshotState(data, mods, "old.jar", "DISABLED");
                assertEquals(1, backupFiles(data).size());
                assertArrayEquals(originalConfig,
                        Files.readAllBytes(backupFiles(data).getFirst()));

                backend.instances().setModDisabled(game, "A", "old.jar", false);
                assertSnapshotState(data, mods, "old.jar", "ENABLED");
                assertEquals(1, backupFiles(data).size());

                backend.instances().updateInstanceMod(
                        game, "A", "old.jar",
                        latestFile(server, "new.jar", version2), DownloadListener.NONE);
                assertEquals(1, server.requests());
                assertDirectoryEntries(mods, "new.jar");
                assertEquals("version-2", readMod(mods.resolve("new.jar")));
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
                assertEquals(1, backupFiles(data).size());
                assertNoTransactionResidue(mods);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                restarted.instances().setModDisabled(game, "A", "new.jar", true);
                assertDirectoryEntries(mods, "new.jar.disabled");
                assertEquals("version-2", readMod(mods.resolve("new.jar.disabled")));
                assertSnapshotState(data, mods, "new.jar", "DISABLED");
                assertEquals(1, backupFiles(data).size());
                assertArrayEquals(originalConfig,
                        Files.readAllBytes(backupFiles(data).getFirst()));
                assertNoTransactionResidue(mods);
            }

            try (CAMLBackend finalBackend = backend(data, game)) {
                assertDirectoryEntries(mods, "new.jar.disabled");
                assertEquals("version-2", readMod(mods.resolve("new.jar.disabled")));
                assertScannedEnabled(finalBackend, game, "A", "new.jar", false);
                assertEquals(1, backupFiles(data).size());
                assertArrayEquals(originalConfig,
                        Files.readAllBytes(backupFiles(data).getFirst()));
                assertEquals("4096", rawProperty(data, MAX_MEMORY_KEY));
                assertEquals("keep", rawProperty(data, "customSentinel"));
                assertEquals(1, server.requests());
                assertNoTempArtifacts(data);
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t32CompleteLifecycleWithoutInitialConfigurationCreatesNoSpuriousBackup()
            throws Exception {
        Path game = game("t32");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("old.jar"), "version-1");
        Path data = data("t32");
        assertFalse(Files.exists(settingsFile(data)));
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                InstanceDetails details = backend.instances().inspectInstance(game, "A");
                assertTrue(findMod(details, "old.jar").enabled());
                assertFalse(Files.exists(settingsFile(data)));

                backend.instances().setModDisabled(game, "A", "old.jar", true);
                assertTrue(Files.exists(settingsFile(data)));
                assertDirectoryEntries(mods, "old.jar.disabled");
                assertSnapshotState(data, mods, "old.jar", "DISABLED");
                assertTrue(backupFiles(data).isEmpty());

                backend.instances().updateInstanceMod(
                        game, "A", "old.jar",
                        latestFile(server, "new.jar", version2), DownloadListener.NONE);
                assertEquals(1, server.requests());
                assertDirectoryEntries(mods, "new.jar.disabled");
                assertEquals("version-2", readMod(mods.resolve("new.jar.disabled")));
                assertSnapshotState(data, mods, "new.jar", "DISABLED");
                assertTrue(backupFiles(data).isEmpty());

                backend.instances().setModDisabled(game, "A", "new.jar", false);
                assertDirectoryEntries(mods, "new.jar");
                assertEquals("version-2", readMod(mods.resolve("new.jar")));
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
                assertTrue(backupFiles(data).isEmpty());
                assertNoTransactionResidue(mods);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertDirectoryEntries(mods, "new.jar");
                assertEquals("version-2", readMod(mods.resolve("new.jar")));
                assertScannedEnabled(restarted, game, "A", "new.jar", true);
                assertEquals(Set.of(snapshotEntry(mods, "new.jar", "ENABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertTrue(backupFiles(data).isEmpty());
                assertNoTempArtifacts(data);
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t33FiveConsecutiveBackendRecreations() throws Exception {
        Path game = game("t33");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("old.jar"), "version-1");
        Path data = data("t33");
        byte[] version2 = utf8("version-2");
        byte[] version3 = utf8("version-3");
        try (TestServer server1 = new TestServer("/v2.jar", version2);
             TestServer server2 = new TestServer("/v3.jar", version3)) {
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().setModDisabled(game, "A", "old.jar", true);
                assertDirectoryEntries(mods, "old.jar.disabled");
                assertSnapshotState(data, mods, "old.jar", "DISABLED");
            }

            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().updateInstanceMod(
                        game, "A", "old.jar",
                        latestFile(server1, "/v2.jar", "new.jar", version2,
                                HashVerifier.sha1(version2)),
                        DownloadListener.NONE);
                assertEquals(1, server1.requests());
                assertDirectoryEntries(mods, "new.jar.disabled");
                assertEquals("version-2", readMod(mods.resolve("new.jar.disabled")));
                assertSnapshotState(data, mods, "new.jar", "DISABLED");
            }

            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().setModDisabled(game, "A", "new.jar", false);
                assertDirectoryEntries(mods, "new.jar");
                assertEquals("version-2", readMod(mods.resolve("new.jar")));
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
            }

            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().updateInstanceMod(
                        game, "A", "new.jar",
                        latestFile(server2, "/v3.jar", "final.jar", version3,
                                HashVerifier.sha1(version3)),
                        DownloadListener.NONE);
                assertEquals(1, server2.requests());
                assertDirectoryEntries(mods, "final.jar");
                assertEquals("version-3", readMod(mods.resolve("final.jar")));
                assertSnapshotState(data, mods, "final.jar", "ENABLED");
                assertNoSnapshotState(data, mods, "new.jar");
            }

            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().setModDisabled(game, "A", "final.jar", true);
                assertDirectoryEntries(mods, "final.jar.disabled");
                assertEquals("version-3", readMod(mods.resolve("final.jar.disabled")));
                assertSnapshotState(data, mods, "final.jar", "DISABLED");
                assertNoSnapshotState(data, mods, "old.jar");
                assertNoSnapshotState(data, mods, "new.jar");
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertDirectoryEntries(mods, "final.jar.disabled");
                assertEquals("version-3", readMod(mods.resolve("final.jar.disabled")));
                assertScannedEnabled(restarted, game, "A", "final.jar", false);
                assertEquals(Set.of(snapshotEntry(mods, "final.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertEquals(1, server1.requests());
                assertEquals(1, server2.requests());
                assertTrue(backupFiles(data).isEmpty());
                assertNoTempArtifacts(data);
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t34UnicodeAndInternalSpaceLifecycleWithoutPlatformSkip() throws Exception {
        Path game = game("t34");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        String cjkName = "中文 Mod.jar";
        String emojiName = "测试😀 Mod.jar";
        String replacementName = "demo-\uFFFD.jar";
        writeMod(mods.resolve(cjkName), "version-1");
        Path data = data("t34");
        byte[] version2 = utf8("version-2");
        byte[] version3 = utf8("version-3");
        try (TestServer server1 = new TestServer("/v2.jar", version2);
             TestServer server2 = new TestServer("/v3.jar", version3)) {
            try (CAMLBackend backend = backend(data, game)) {
                assertScannedEnabled(backend, game, "A", cjkName, true);
                backend.instances().setModDisabled(game, "A", cjkName, true);
                assertDirectoryEntries(mods, cjkName + ".disabled");
                assertSnapshotState(data, mods, cjkName, "DISABLED");

                backend.instances().updateInstanceMod(
                        game, "A", cjkName,
                        latestFile(server1, "/v2.jar", emojiName, version2,
                                HashVerifier.sha1(version2)),
                        DownloadListener.NONE);
                assertEquals(1, server1.requests());
                assertDirectoryEntries(mods, emojiName + ".disabled");
                assertEquals("version-2", readMod(mods.resolve(emojiName + ".disabled")));
                assertEquals(Set.of(snapshotEntry(mods, emojiName, "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));

                backend.instances().setModDisabled(game, "A", emojiName, false);
                assertDirectoryEntries(mods, emojiName);
                assertEquals("version-2", readMod(mods.resolve(emojiName)));
                assertSnapshotState(data, mods, emojiName, "ENABLED");

                backend.instances().updateInstanceMod(
                        game, "A", emojiName,
                        latestFile(server2, "/v3.jar", replacementName, version3,
                                HashVerifier.sha1(version3)),
                        DownloadListener.NONE);
                assertEquals(1, server2.requests());
                assertDirectoryEntries(mods, replacementName);
                assertEquals("version-3", readMod(mods.resolve(replacementName)));
                assertEquals(Set.of(snapshotEntry(mods, replacementName, "ENABLED")),
                        Set.copyOf(snapshotEntries(data)));

                backend.instances().setModDisabled(game, "A", replacementName, true);
                assertDirectoryEntries(mods, replacementName + ".disabled");
                assertEquals("version-3", readMod(mods.resolve(replacementName + ".disabled")));
                assertSnapshotState(data, mods, replacementName, "DISABLED");
                assertNoTransactionResidue(mods);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertDirectoryEntries(mods, replacementName + ".disabled");
                assertEquals("version-3", readMod(mods.resolve(replacementName + ".disabled")));
                assertScannedEnabled(restarted, game, "A", replacementName, false);
                assertEquals(Set.of(snapshotEntry(mods, replacementName, "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertEquals(1, server1.requests());
                assertEquals(1, server2.requests());
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t35RepeatedFailuresToSameTargetDoNotPolluteLaterUpdate() throws Exception {
        Path game = game("t35");
        createInstanceDir(game, "A", false);
        Path mods = versionMods(game, "A");
        writeMod(mods.resolve("old.jar"), "version-1");
        Path data = data("t35");
        byte[] version2 = utf8("version-2");
        try (TestServer server = new TestServer("/new.jar", version2)) {
            try (CAMLBackend backend = backend(data, game)) {
                DownloadCancellationToken cancelled = new DownloadCancellationToken();
                cancelled.cancel();
                assertThrows(InterruptedException.class, () ->
                        backend.instances().updateInstanceMod(
                                game, "A", "old.jar",
                                latestFile(server, "new.jar", version2),
                                VersionIsolationMode.FULL, DownloadListener.NONE, cancelled));
                assertEquals(0, server.requests());
                assertEquals("version-1", readMod(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertFalse(Files.exists(settingsFile(data)));
                assertNoTransactionResidue(mods);

                ModFile wrongHash = latestFile(server, "/new.jar", "new.jar", version2,
                        HashVerifier.sha1(utf8("wrong-hash")));
                assertThrows(IOException.class, () ->
                        backend.instances().updateInstanceMod(
                                game, "A", "old.jar", wrongHash,
                                VersionIsolationMode.FULL, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(server.requests() > 0);
                assertEquals("version-1", readMod(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertFalse(Files.exists(settingsFile(data)));
                assertNoTransactionResidue(mods);

                server.resetRequests();
                writeMod(mods.resolve("new.jar"), "blocking-target");
                assertThrows(IOException.class, () ->
                        backend.instances().updateInstanceMod(
                                game, "A", "old.jar",
                                latestFile(server, "new.jar", version2),
                                VersionIsolationMode.FULL, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertEquals(0, server.requests());
                assertDirectoryEntries(mods, "new.jar", "old.jar");
                assertEquals("version-1", readMod(mods.resolve("old.jar")));
                assertEquals("blocking-target", readMod(mods.resolve("new.jar")));
                assertFalse(Files.exists(settingsFile(data)));
                assertNoTransactionResidue(mods);

                Files.delete(mods.resolve("new.jar"));
                backend.instances().updateInstanceMod(
                        game, "A", "old.jar",
                        latestFile(server, "new.jar", version2),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken());
                assertEquals(1, server.requests());
                assertDirectoryEntries(mods, "new.jar");
                assertEquals("version-2", readMod(mods.resolve("new.jar")));
                assertSnapshotState(data, mods, "new.jar", "ENABLED");
                assertNoTransactionResidue(mods);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                assertDirectoryEntries(mods, "new.jar");
                assertEquals("version-2", readMod(mods.resolve("new.jar")));
                assertScannedEnabled(restarted, game, "A", "new.jar", true);
                assertEquals(Set.of(snapshotEntry(mods, "new.jar", "ENABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertTrue(backupFiles(data).isEmpty());
                assertNoTempArtifacts(data);
                assertNoTransactionResidue(mods);
            }
        }
    }

    @Test
    void t36FullCombinedMultiInstanceIsolationAndLegacyScenario() throws Exception {
        Path game = game("t36");
        createInstanceDir(game, "A", false);
        createInstanceDir(game, "B", false);
        createInstanceDir(game, "P", true);
        Path rootDirectory = rootMods(game);
        Path modsA = versionMods(game, "A");
        Path modsP = versionMods(game, "P");
        writeMod(rootDirectory.resolve("shared.jar"), "shared-v1");
        writeMod(modsA.resolve("demo.jar"), "demo-v1");
        writeMod(modsP.resolve("pack.jar"), "pack-v1");
        Path data = data("t36");
        String legacy = nonCanonicalLegacyJson(game, "A", "legacy.jar");
        String history = nonCanonicalHistoryJson(game, "A", "legacy-processed.jar");
        String accounts = "{\"account-key\":\"account-1\"}";
        writeProperties(data, Map.of(
                ISOLATION_KEY, "none",
                LEGACY_KEY, legacy,
                HISTORY_KEY, history,
                ACCOUNTS_KEY, accounts,
                MAX_MEMORY_KEY, "4096",
                "customSentinel", "keep-value",
                "downloadConcurrency", "3"));
        byte[] initialConfig = Files.readAllBytes(settingsFile(data));
        byte[] sharedV2 = utf8("shared-v2");
        byte[] demoV2 = utf8("demo-v2");
        byte[] packV2 = utf8("pack-v2");
        try (TestServer sharedServer = new TestServer("/shared-new.jar", sharedV2);
             TestServer demoServer = new TestServer("/demo-new.jar", demoV2);
             TestServer packServer = new TestServer("/pack-new.jar", packV2)) {
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().setModDisabled(game, "A", "shared.jar", true);
                assertDirectoryEntries(rootDirectory, "shared.jar.disabled");
                assertSnapshotState(data, rootDirectory, "shared.jar", "DISABLED");

                InstanceDetails detailsB = backend.instances().inspectInstance(game, "B");
                assertEquals(rootDirectory, detailsB.modsDirectory());
                assertFalse(findMod(detailsB, "shared.jar").enabled());

                backend.instances().updateInstanceMod(
                        game, "B", "shared.jar",
                        latestFile(sharedServer, "/shared-new.jar", "shared-new.jar",
                                sharedV2, HashVerifier.sha1(sharedV2)),
                        DownloadListener.NONE);
                assertEquals(1, sharedServer.requests());
                assertDirectoryEntries(rootDirectory, "shared-new.jar.disabled");
                assertEquals("shared-v2", readMod(rootDirectory.resolve("shared-new.jar.disabled")));
                assertSnapshotState(data, rootDirectory, "shared-new.jar", "DISABLED");

                backend.instances().setModDisabled(game, "A", "shared-new.jar", false);
                assertDirectoryEntries(rootDirectory, "shared-new.jar");
                assertEquals("shared-v2", readMod(rootDirectory.resolve("shared-new.jar")));
                assertSnapshotState(data, rootDirectory, "shared-new.jar", "ENABLED");

                new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.FULL);
                assertEquals("full", rawProperty(data, ISOLATION_KEY));
                backend.instances().setModDisabled(game, "A", "demo.jar", true);
                assertDirectoryEntries(modsA, "demo.jar.disabled");
                assertEquals("demo-v1", readMod(modsA.resolve("demo.jar.disabled")));
                assertSnapshotState(data, modsA, "demo.jar", "DISABLED");

                backend.instances().updateInstanceMod(
                        game, "A", "demo.jar",
                        latestFile(demoServer, "/demo-new.jar", "demo-new.jar",
                                demoV2, HashVerifier.sha1(demoV2)),
                        DownloadListener.NONE);
                assertEquals(1, demoServer.requests());
                assertDirectoryEntries(modsA, "demo-new.jar.disabled");
                assertEquals("demo-v2", readMod(modsA.resolve("demo-new.jar.disabled")));
                assertSnapshotState(data, modsA, "demo-new.jar", "DISABLED");

                new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);
                assertEquals("none", rawProperty(data, ISOLATION_KEY));
                InstanceDetails detailsP = backend.instances().inspectInstance(game, "P");
                assertEquals(modsP, detailsP.modsDirectory());

                backend.instances().setModDisabled(game, "P", "pack.jar", true);
                assertDirectoryEntries(modsP, "pack.jar.disabled");
                assertEquals("pack-v1", readMod(modsP.resolve("pack.jar.disabled")));
                assertSnapshotState(data, modsP, "pack.jar", "DISABLED");

                backend.instances().updateInstanceMod(
                        game, "P", "pack.jar",
                        latestFile(packServer, "/pack-new.jar", "pack-new.jar",
                                packV2, HashVerifier.sha1(packV2)),
                        DownloadListener.NONE);
                assertEquals(1, packServer.requests());
                assertDirectoryEntries(modsP, "pack-new.jar.disabled");
                assertEquals("pack-v2", readMod(modsP.resolve("pack-new.jar.disabled")));
                assertSnapshotState(data, modsP, "pack-new.jar", "DISABLED");
                assertNoTransactionResidue(rootDirectory);
                assertNoTransactionResidue(modsA);
                assertNoTransactionResidue(modsP);
            }

            try (CAMLBackend restarted = backend(data, game)) {
                InstanceDetails detailsA = restarted.instances().inspectInstance(game, "A");
                InstanceDetails detailsB = restarted.instances().inspectInstance(game, "B");
                InstanceDetails detailsP = restarted.instances().inspectInstance(game, "P");
                assertEquals(rootDirectory, detailsA.modsDirectory());
                assertEquals(rootDirectory, detailsB.modsDirectory());
                assertEquals(modsP, detailsP.modsDirectory());
                assertTrue(findMod(detailsA, "shared-new.jar").enabled());
                assertTrue(findMod(detailsB, "shared-new.jar").enabled());
                assertFalse(findMod(detailsP, "pack-new.jar").enabled());

                assertDirectoryEntries(rootDirectory, "shared-new.jar");
                assertDirectoryEntries(modsA, "demo-new.jar.disabled");
                assertDirectoryEntries(modsP, "pack-new.jar.disabled");
                assertEquals("shared-v2", readMod(rootDirectory.resolve("shared-new.jar")));
                assertEquals("demo-v2", readMod(modsA.resolve("demo-new.jar.disabled")));
                assertEquals("pack-v2", readMod(modsP.resolve("pack-new.jar.disabled")));
                assertFalse(Files.exists(rootDirectory.resolve("shared.jar")));
                assertFalse(Files.exists(modsA.resolve("demo.jar")));
                assertFalse(Files.exists(modsP.resolve("pack.jar")));

                assertEquals(Set.of(
                                snapshotEntry(rootDirectory, "shared-new.jar", "ENABLED"),
                                snapshotEntry(modsA, "demo-new.jar", "DISABLED"),
                                snapshotEntry(modsP, "pack-new.jar", "DISABLED")),
                        Set.copyOf(snapshotEntries(data)));
                assertNoSnapshotState(data, rootDirectory, "shared.jar");
                assertNoSnapshotState(data, modsA, "demo.jar");
                assertNoSnapshotState(data, modsP, "pack.jar");

                assertEquals(3, sharedServer.requests() + demoServer.requests()
                        + packServer.requests());
                assertEquals(legacy, rawProperty(data, LEGACY_KEY));
                assertEquals(history, rawProperty(data, HISTORY_KEY));
                assertTrue(historyContains(data, game, "A", "legacy-processed.jar"));
                assertEquals(accounts, rawProperty(data, ACCOUNTS_KEY));
                assertEquals("4096", rawProperty(data, MAX_MEMORY_KEY));
                assertEquals("keep-value", rawProperty(data, "customSentinel"));
                assertEquals("3", rawProperty(data, "downloadConcurrency"));
                assertEquals("none", rawProperty(data, ISOLATION_KEY));
                assertEquals(1, backupFiles(data).size());
                assertArrayEquals(initialConfig,
                        Files.readAllBytes(backupFiles(data).getFirst()));
                assertNoTempArtifacts(data);
                assertNoTransactionResidue(rootDirectory);
                assertNoTransactionResidue(modsA);
                assertNoTransactionResidue(modsP);
            }
        }
    }

    @Test
    void t37SnapshotRejectsNonCanonicalAbsoluteDirectory() throws Exception {
        Path game = game("t37");
        Path mods = rootMods(game);
        Files.createDirectories(mods);
        String rawDirectory = mods.resolve("branch").resolve("..").toString();
        Path rawPath = Path.of(rawDirectory);
        assertFalse(rawDirectory.equals(mods.toString()));
        assertEquals(mods, rawPath.toAbsolutePath().normalize());
        String snapshotJson = snapshotJson(rawDirectory, "demo.jar", "DISABLED");
        Path data = data("t37");
        writePropertiesVerified(data, Map.of(SNAPSHOT_KEY, snapshotJson));
        String persistedSnapshot = rawProperty(data, SNAPSHOT_KEY);
        assertEquals(snapshotJson, persistedSnapshot);
        assertEquals(rawDirectory, JsonParser.parseString(persistedSnapshot).getAsJsonObject()
                .getAsJsonArray("entries").get(0).getAsJsonObject()
                .get("modsDirectory").getAsString());
        byte[] configBefore = Files.readAllBytes(settingsFile(data));

        assertThrows(AssertionError.class, () -> snapshotEntries(data));
        assertThrows(IOException.class, () -> new SettingsService(data)
                .configuredDisabledModsForDirectory(game, "A", mods));

        assertArrayEquals(configBefore, Files.readAllBytes(settingsFile(data)));
        assertNoTempArtifacts(data);
    }

    @Test
    void t38SnapshotRejectsRelativeDirectory() throws Exception {
        Path game = game("t38");
        Path mods = rootMods(game);
        Files.createDirectories(mods);
        String rawDirectory = "relative/mods";
        assertFalse(Path.of(rawDirectory).isAbsolute());
        String snapshotJson = snapshotJson(rawDirectory, "demo.jar", "DISABLED");
        Path data = data("t38");
        writePropertiesVerified(data, Map.of(SNAPSHOT_KEY, snapshotJson));
        String persistedSnapshot = rawProperty(data, SNAPSHOT_KEY);
        assertEquals(snapshotJson, persistedSnapshot);
        assertEquals(rawDirectory, JsonParser.parseString(persistedSnapshot).getAsJsonObject()
                .getAsJsonArray("entries").get(0).getAsJsonObject()
                .get("modsDirectory").getAsString());
        byte[] configBefore = Files.readAllBytes(settingsFile(data));

        assertThrows(AssertionError.class, () -> snapshotEntries(data));
        assertThrows(IOException.class, () -> new SettingsService(data)
                .configuredDisabledModsForDirectory(game, "A", mods));

        assertArrayEquals(configBefore, Files.readAllBytes(settingsFile(data)));
        assertNoTempArtifacts(data);
    }

    @Test
    void t39SnapshotAcceptsCanonicalUnicodeAbsoluteDirectory() throws Exception {
        Path game = root.resolve("t39 中文 😀 目录").resolve("game")
                .toAbsolutePath().normalize();
        Path mods = versionMods(game, "A");
        Files.createDirectories(mods);
        String rawDirectory = mods.toString();
        String baseName = "测试😀 Mod.jar";
        String snapshotJson = snapshotJson(rawDirectory, baseName, "ENABLED");
        Path data = data("t39");
        writePropertiesVerified(data, Map.of(
                SNAPSHOT_KEY, snapshotJson,
                ISOLATION_KEY, "full"));
        String persistedSnapshot = rawProperty(data, SNAPSHOT_KEY);
        assertEquals(snapshotJson, persistedSnapshot);
        assertEquals(rawDirectory, JsonParser.parseString(persistedSnapshot).getAsJsonObject()
                .getAsJsonArray("entries").get(0).getAsJsonObject()
                .get("modsDirectory").getAsString());

        List<SnapshotEntry> entries = snapshotEntries(data);
        assertEquals(List.of(new SnapshotEntry(mods, baseName, "ENABLED")), entries);
        assertTrue(new SettingsService(data)
                .configuredDisabledModsForDirectory(game, "A", mods).isEmpty());
        assertNoTempArtifacts(data);
    }

    @Test
    void t40SnapshotAcceptsCanonicalBackslashCompatibleDirectory() throws Exception {
        Path game = File.separatorChar == '\\'
                ? root.resolve("t40").resolve("反斜杠").resolve("game")
                : root.resolve("t40\\反斜杠").resolve("game");
        game = game.toAbsolutePath().normalize();
        Path mods = versionMods(game, "A");
        Files.createDirectories(mods);
        String rawDirectory = mods.toString();
        String snapshotJson = snapshotJson(rawDirectory, "demo.jar", "DISABLED");
        assertTrue(snapshotJson.contains(GSON.toJson(rawDirectory)),
                "JSON 应保留并转义目录字符串: " + snapshotJson);
        Path data = data("t40");
        writePropertiesVerified(data, Map.of(
                SNAPSHOT_KEY, snapshotJson,
                ISOLATION_KEY, "full"));
        assertEquals(snapshotJson, rawProperty(data, SNAPSHOT_KEY));

        List<SnapshotEntry> entries = snapshotEntries(data);
        assertEquals(1, entries.size());
        assertEquals(rawDirectory, entries.getFirst().modsDirectory().toString());
        assertEquals("demo.jar", entries.getFirst().baseFileName());
        assertEquals("DISABLED", entries.getFirst().state());
        assertEquals(Set.of("demo.jar"), new SettingsService(data)
                .configuredDisabledModsForDirectory(game, "A", mods));
        assertNoTempArtifacts(data);
    }

    private record SnapshotEntry(Path modsDirectory, String baseFileName, String state) {
    }

    private static final class TestServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService handlerExecutor;
        private final AtomicInteger requests = new AtomicInteger();
        private final AtomicReference<Throwable> handlerFailure = new AtomicReference<>();

        TestServer(String path, byte[] content) throws IOException {
            this(Map.of(path, content));
        }

        TestServer(Map<String, byte[]> responses) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            handlerExecutor = Executors.newCachedThreadPool();
            server.setExecutor(handlerExecutor);
            for (Map.Entry<String, byte[]> response : responses.entrySet()) {
                byte[] content = response.getValue();
                server.createContext(response.getKey(), exchange -> {
                    requests.incrementAndGet();
                    try {
                        exchange.sendResponseHeaders(200, content.length);
                        try (OutputStream output = exchange.getResponseBody()) {
                            output.write(content);
                        }
                    } catch (IOException e) {
                        handlerFailure.compareAndSet(null, e);
                        exchange.close();
                    } catch (RuntimeException | Error e) {
                        handlerFailure.compareAndSet(null, e);
                        throw e;
                    }
                });
            }
            server.start();
        }

        int requests() {
            return requests.get();
        }

        void resetRequests() {
            requests.set(0);
        }

        int port() {
            return server.getAddress().getPort();
        }

        @Override
        public void close() {
            handlerExecutor.shutdown();
            boolean terminated;
            try {
                terminated = handlerExecutor.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                handlerExecutor.shutdownNow();
                server.stop(0);
                throw new AssertionError("等待 HTTP Handler 结束时被中断", e);
            }
            if (!terminated) {
                handlerExecutor.shutdownNow();
            }
            server.stop(0);
            assertTrue(terminated, "HTTP Handler 未在超时内结束");
            assertNull(handlerFailure.get(), "HTTP Handler 异常: " + handlerFailure.get());
        }
    }

    private Path game(String scenario) {
        return root.resolve(scenario).resolve("game").toAbsolutePath().normalize();
    }

    private Path data(String scenario) {
        return root.resolve(scenario).resolve("data").toAbsolutePath().normalize();
    }

    private static Path versionDir(Path game, String instance) {
        return game.resolve("versions").resolve(instance);
    }

    private static Path versionMods(Path game, String instance) {
        return versionDir(game, instance).resolve("mods");
    }

    private static Path rootMods(Path game) {
        return game.resolve("mods");
    }

    private static void createInstanceDir(Path game, String instance, boolean modpack)
            throws IOException {
        Path version = versionDir(game, instance);
        Files.createDirectories(version);
        if (modpack) {
            Files.writeString(version.resolve(GameDataLayout.MODPACK_MARKER_FILE), "{}",
                    StandardCharsets.UTF_8);
        }
    }

    private static CAMLBackend backend(Path data, Path game) {
        return new CAMLBackend(new BackendConfig(data, game));
    }

    private static Path settingsFile(Path data) {
        return data.resolve("settings.properties");
    }

    private static void writeMod(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static void writeModBytes(Path file, byte[] content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, content);
    }

    private static String readMod(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static List<String> directoryEntries(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (var entries = Files.list(directory)) {
            return entries
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    private static void assertDirectoryEntries(Path directory, String... expected)
            throws IOException {
        assertEquals(Arrays.stream(expected).sorted().toList(), directoryEntries(directory));
    }

    private static void assertNoTransactionResidue(Path mods) throws IOException {
        if (!Files.isDirectory(mods)) {
            return;
        }
        try (var entries = Files.list(mods)) {
            assertTrue(entries.noneMatch(path -> {
                String name = path.getFileName().toString();
                return name.startsWith(".caml-mod-update-")
                        || name.startsWith(".caml-mod-toggle-")
                        || name.startsWith(".caml-atomic-");
            }), "Mod 目录残留事务临时文件: " + mods);
        }
    }

    private static List<Path> backupFiles(Path data) throws IOException {
        if (!Files.isDirectory(data)) {
            return List.of();
        }
        try (var entries = Files.list(data)) {
            return entries
                    .filter(path -> path.getFileName().toString()
                            .startsWith("settings.properties.pre-update-"))
                    .sorted()
                    .toList();
        }
    }

    private static void assertNoTempArtifacts(Path data) throws IOException {
        if (!Files.isDirectory(data)) {
            return;
        }
        try (var entries = Files.list(data)) {
            assertTrue(entries.noneMatch(path -> {
                String name = path.getFileName().toString();
                return name.startsWith("settings.properties.corrupt-")
                        || name.startsWith(".caml-settings-")
                        || name.startsWith(".caml-atomic-");
            }), "配置目录残留临时文件: " + data);
        }
    }

    private static void writeProperties(Path data, Map<String, String> values) throws IOException {
        Files.createDirectories(data);
        Properties properties = new Properties();
        values.forEach(properties::setProperty);
        try (OutputStream output = Files.newOutputStream(settingsFile(data))) {
            properties.store(output, null);
        }
    }

    private static void writePropertiesVerified(Path data, Map<String, String> values)
            throws IOException {
        writeProperties(data, values);
        Properties loaded = loadProperties(data);
        for (Map.Entry<String, String> entry : values.entrySet()) {
            assertEquals(entry.getValue(), loaded.getProperty(entry.getKey()),
                    "Properties 往返后属性应保持一致: " + entry.getKey());
        }
    }

    private static Properties loadProperties(Path data) throws IOException {
        Properties properties = new Properties();
        Path file = settingsFile(data);
        if (Files.notExists(file)) {
            return properties;
        }
        try (InputStream input = Files.newInputStream(file)) {
            properties.load(input);
        }
        return properties;
    }

    private static String rawProperty(Path data, String key) throws IOException {
        return loadProperties(data).getProperty(key);
    }

    private static String instanceKey(Path game, String instance) {
        String value = game.toAbsolutePath().normalize() + "\n" + instance;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                value.getBytes(StandardCharsets.UTF_8));
    }

    private static String legacyJson(Path game, String instance, String... files) {
        return GSON.toJson(Map.of(instanceKey(game, instance), List.of(files)));
    }

    private static String nonCanonicalLegacyJson(Path game, String instance, String... files) {
        String canonical = legacyJson(game, instance, files);
        String nonCanonical = canonical.replace("\":", "\" : ").replace(",\"", ", \"");
        assertFalse(canonical.equals(nonCanonical));
        return nonCanonical;
    }

    private static String historyJson(Path game, String instance, String... files) {
        List<Map<String, String>> processed = Arrays.stream(files)
                .map(file -> Map.of(
                        "legacyInstanceKey", instanceKey(game, instance),
                        "legacyFileName", file))
                .toList();
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("version", 1);
        document.put("processed", processed);
        return GSON.toJson(document);
    }

    private static String nonCanonicalHistoryJson(Path game, String instance, String... files) {
        String canonical = historyJson(game, instance, files);
        String processed = canonical.substring(
                canonical.indexOf('['), canonical.lastIndexOf(']') + 1);
        String nonCanonical = "{ \"processed\" : " + processed + ", \"version\" : 1 }";
        assertFalse(canonical.equals(nonCanonical));
        return nonCanonical;
    }

    private static String nonCanonicalSnapshotJson(
            Path modsDirectory, String baseFileName, String state) {
        String directory = GSON.toJson(modsDirectory.toAbsolutePath().normalize().toString());
        String name = GSON.toJson(baseFileName);
        String canonical = "{\"version\":1,\"entries\":[{\"modsDirectory\":" + directory
                + ",\"baseFileName\":" + name + ",\"state\":\"" + state + "\"}]}";
        String nonCanonical = "{ \"entries\" : [ { \"modsDirectory\" : " + directory
                + ", \"baseFileName\" : " + name + ", \"state\" : \"" + state
                + "\" } ], \"version\" : 1 }";
        assertFalse(canonical.equals(nonCanonical));
        return nonCanonical;
    }

    private static String snapshotJson(String rawDirectory, String baseFileName, String state) {
        JsonObject root = new JsonObject();
        root.addProperty("version", 1);
        JsonArray entries = new JsonArray();
        JsonObject entry = new JsonObject();
        entry.addProperty("modsDirectory", rawDirectory);
        entry.addProperty("baseFileName", baseFileName);
        entry.addProperty("state", state);
        entries.add(entry);
        root.add("entries", entries);
        return GSON.toJson(root);
    }

    private static List<String> legacyFiles(Path data, Path game, String instance)
            throws IOException {
        String raw = rawProperty(data, LEGACY_KEY);
        if (raw == null) {
            return List.of();
        }
        JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
        JsonElement element = root.get(instanceKey(game, instance));
        if (element == null || element.isJsonNull()) {
            return List.of();
        }
        List<String> files = new ArrayList<>();
        for (JsonElement item : element.getAsJsonArray()) {
            files.add(item.getAsString());
        }
        return List.copyOf(files);
    }

    private static boolean historyContains(
            Path data, Path game, String instance, String fileName) throws IOException {
        String raw = rawProperty(data, HISTORY_KEY);
        if (raw == null) {
            return false;
        }
        JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
        String key = instanceKey(game, instance);
        for (JsonElement element : root.getAsJsonArray("processed")) {
            JsonObject entry = element.getAsJsonObject();
            if (key.equals(entry.get("legacyInstanceKey").getAsString())
                    && fileName.equals(entry.get("legacyFileName").getAsString())) {
                return true;
            }
        }
        return false;
    }

    private static List<SnapshotEntry> snapshotEntries(Path data) throws IOException {
        String raw = rawProperty(data, SNAPSHOT_KEY);
        assertNotNull(raw, "settings.properties 应包含 modStateSnapshot");
        JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
        assertEquals(1, root.get("version").getAsInt(), "快照 version 应为 1");
        JsonArray entries = root.getAsJsonArray("entries");
        List<SnapshotEntry> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (JsonElement element : entries) {
            JsonObject item = element.getAsJsonObject();
            Path directory = requireCanonicalSnapshotDirectory(item);
            String baseName = item.get("baseFileName").getAsString();
            String state = item.get("state").getAsString();
            assertTrue("ENABLED".equals(state) || "DISABLED".equals(state),
                    "快照状态非法: " + state);
            String identity = directory + "\n" + baseName;
            assertTrue(seen.add(identity), "快照存在重复身份: " + identity);
            result.add(new SnapshotEntry(directory, baseName, state));
        }
        return List.copyOf(result);
    }

    private static Path requireCanonicalSnapshotDirectory(JsonObject item) {
        JsonElement rawElement = item.get("modsDirectory");
        assertNotNull(rawElement, "快照条目缺少 modsDirectory");
        assertTrue(rawElement.isJsonPrimitive() && rawElement.getAsJsonPrimitive().isString(),
                "快照 modsDirectory 必须是 JSON 字符串");
        String rawDirectory = rawElement.getAsString();
        assertFalse(rawDirectory.isEmpty() || rawDirectory.isBlank(),
                "快照 modsDirectory 不能为空或空白");
        assertFalse(rawDirectory.indexOf('\0') >= 0,
                "快照 modsDirectory 不能包含 NUL");
        Path directory;
        try {
            directory = Path.of(rawDirectory);
        } catch (InvalidPathException e) {
            throw new AssertionError("快照 modsDirectory 无法构造 Path: " + rawDirectory, e);
        }
        assertTrue(directory.isAbsolute(),
                "快照 modsDirectory 必须是绝对路径: " + rawDirectory);
        Path normalized = directory.toAbsolutePath().normalize();
        assertEquals(rawDirectory, normalized.toString(),
                "持久化快照目录必须已经规范化: " + rawDirectory);
        return normalized;
    }

    private static SnapshotEntry snapshotEntry(Path modsDirectory, String baseFileName,
                                               String state) {
        return new SnapshotEntry(
                modsDirectory.toAbsolutePath().normalize(), baseFileName, state);
    }

    private static String snapshotState(Path data, Path modsDirectory, String baseFileName)
            throws IOException {
        Path normalized = modsDirectory.toAbsolutePath().normalize();
        String found = null;
        for (SnapshotEntry entry : snapshotEntries(data)) {
            if (entry.modsDirectory().equals(normalized)
                    && entry.baseFileName().equals(baseFileName)) {
                assertNull(found, "快照存在重复身份: " + normalized + " / " + baseFileName);
                found = entry.state();
            }
        }
        return found;
    }

    private static void assertSnapshotState(
            Path data, Path modsDirectory, String baseFileName, String expected)
            throws IOException {
        assertEquals(expected, snapshotState(data, modsDirectory, baseFileName));
    }

    private static void assertNoSnapshotState(
            Path data, Path modsDirectory, String baseFileName) throws IOException {
        assertNull(snapshotState(data, modsDirectory, baseFileName));
    }

    private static void assertConfiguredDisabled(
            Path data, Path game, String instance, Path modsDirectory,
            String baseFileName, boolean disabled) throws IOException {
        Set<String> configured = new SettingsService(data)
                .configuredDisabledModsForDirectory(game, instance, modsDirectory);
        assertEquals(disabled, configured.contains(baseFileName),
                "配置层禁用状态不符: " + modsDirectory + " / " + baseFileName
                        + " -> " + configured);
    }

    private static InstanceMod findMod(InstanceDetails details, String fileName) {
        return details.mods().stream()
                .filter(mod -> mod.fileName().equals(fileName))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未找到 Mod: " + fileName));
    }

    private static void assertScannedEnabled(
            CAMLBackend backend, Path game, String instance, String fileName, boolean enabled)
            throws IOException {
        InstanceDetails details = backend.instances().inspectInstance(game, instance);
        assertEquals(enabled, findMod(details, fileName).enabled(),
                "扫描启用状态不符: " + instance + " / " + fileName);
    }

    private static ModFile latestFile(TestServer server, String fileName, byte[] content) {
        return latestFile(server.port(), "/new.jar", fileName, content,
                HashVerifier.sha1(content));
    }

    private static ModFile latestFile(TestServer server, String path, String fileName,
                                      byte[] content, String sha1) {
        return latestFile(server.port(), path, fileName, content, sha1);
    }

    private static ModFile latestFile(int port, String path, String fileName,
                                      byte[] content, String sha1) {
        return new ModFile(
                ModSource.MODRINTH, "project", "version", "New", "2.0", fileName,
                List.of(URI.create("http://127.0.0.1:" + port + path)),
                sha1, null, content.length,
                List.of("1.21.4"), List.of("fabric"), List.of(), "", 1);
    }
}
