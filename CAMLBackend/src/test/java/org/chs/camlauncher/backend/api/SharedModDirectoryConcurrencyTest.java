package org.chs.camlauncher.backend.api;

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
import org.chs.camlauncher.backend.instance.install.InstallationLockTimeoutException;
import org.chs.camlauncher.backend.instance.install.InstanceInstallLock;
import org.chs.camlauncher.backend.instance.install.ModDirectoryLock;
import org.chs.camlauncher.backend.instance.layout.GameDataLayout;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.mod.model.ModDownloadResult;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SharedModDirectoryConcurrencyTest {
    private static final byte[] OLD_CONTENT = utf8("old-mod");
    private static final byte[] NEW_CONTENT = utf8("new-mod");
    private static final byte[] OTHER_CONTENT = utf8("other-mod");
    private static final String SNAPSHOT_KEY = "modStateSnapshot";

    @TempDir
    Path root;

    @Test
    void s01SerialEnableThenUpdateProducesEnabledNewMod() throws Exception {
        Fixture fixture = fixture("s01");
        try (ControlledServer server = new ControlledServer(NEW_CONTENT, "/new.jar")) {
            server.releaseResponse.countDown();
            ModFile latest = latestFile(server, "new.jar", NEW_CONTENT);
            try (CAMLBackend backend = new CAMLBackend(
                    new BackendConfig(fixture.data(), fixture.game()))) {
                backend.instances().setModDisabled(
                        fixture.game(), "B", "old.jar", false, VersionIsolationMode.NONE);
                assertTrue(Files.isRegularFile(fixture.mods().resolve("old.jar")));
                assertArrayEquals(OLD_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("old.jar")));
                assertEquals("ENABLED", explicitState(
                        fixture.data(), fixture.mods(), "old.jar"));

                backend.instances().updateInstanceMod(
                        fixture.game(), "A", "old.jar", latest,
                        VersionIsolationMode.NONE, DownloadListener.NONE,
                        new DownloadCancellationToken());
                assertTrue(server.awaitCompleted(1, 10, TimeUnit.SECONDS));
                assertNull(server.handlerFailure.get());
                assertFalse(Files.exists(fixture.mods().resolve("old.jar")));
                assertFalse(Files.exists(fixture.mods().resolve("old.jar.disabled")));
                assertArrayEquals(NEW_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("new.jar")));
                assertFalse(Files.exists(fixture.mods().resolve("new.jar.disabled")));
                assertEquals("ENABLED", explicitState(
                        fixture.data(), fixture.mods(), "new.jar"));
                assertNull(explicitState(fixture.data(), fixture.mods(), "old.jar"));
                assertEquals(List.of("new.jar"), entryNames(fixture.mods()));
                assertSharedScans(backend, fixture, "new.jar", true);
                assertNoUpdateStaging(fixture.mods());
            }
            assertEquals(1, server.requests.get());
        }
    }

    @Test
    void s02UpdateThenOperationOnOldNameFailsAndKeepsDisabledNewMod() throws Exception {
        Fixture fixture = fixture("s02");
        try (ControlledServer server = new ControlledServer(NEW_CONTENT, "/new.jar")) {
            server.releaseResponse.countDown();
            ModFile latest = latestFile(server, "new.jar", NEW_CONTENT);
            try (CAMLBackend backend = new CAMLBackend(
                    new BackendConfig(fixture.data(), fixture.game()))) {
                backend.instances().updateInstanceMod(
                        fixture.game(), "A", "old.jar", latest,
                        VersionIsolationMode.NONE, DownloadListener.NONE,
                        new DownloadCancellationToken());
                assertTrue(server.awaitCompleted(1, 10, TimeUnit.SECONDS));
                assertNull(server.handlerFailure.get());
                assertArrayEquals(NEW_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("new.jar.disabled")));
                assertEquals("DISABLED", explicitState(
                        fixture.data(), fixture.mods(), "new.jar"));
                assertNull(explicitState(fixture.data(), fixture.mods(), "old.jar"));

                assertThrows(IOException.class, () ->
                        backend.instances().setModDisabled(
                                fixture.game(), "B", "old.jar", false,
                                VersionIsolationMode.NONE));

                assertEquals(List.of("new.jar.disabled"), entryNames(fixture.mods()));
                assertArrayEquals(NEW_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("new.jar.disabled")));
                assertEquals("DISABLED", explicitState(
                        fixture.data(), fixture.mods(), "new.jar"));
                assertSharedScans(backend, fixture, "new.jar", false);
                assertNoUpdateStaging(fixture.mods());
            }
            assertEquals(1, server.requests.get());
        }
    }

    @Test
    void s03SharedNoneUpdateRejectsWhenOtherInstanceEnablesDuringDownload() throws Exception {
        runT15cConflict("s03", false);
    }

    @Test
    void s04RejectedUpdateCanBeRetriedSuccessfully() throws Exception {
        runT15cConflict("s04", true);
    }

    @Test
    void s05EnableDuringDownloadDoesNotRenameAndDownloadHoldsNoDirectoryLock() throws Exception {
        Fixture fixture = fixture("s05");
        try (ControlledServer server = new ControlledServer(NEW_CONTENT, "/new.jar")) {
            ModFile latest = latestFile(server, "new.jar", NEW_CONTENT);
            ExecutorService workers = Executors.newFixedThreadPool(2);
            try (CAMLBackend backend = new CAMLBackend(
                    new BackendConfig(fixture.data(), fixture.game()))) {
                Future<ModDownloadResult> updateFuture = workers.submit(() ->
                        backend.instances().updateInstanceMod(
                                fixture.game(), "A", "old.jar", latest,
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(server.requestArrived.await(10, TimeUnit.SECONDS));

                Future<?> enableFuture = workers.submit(() -> {
                    backend.instances().setModDisabled(
                            fixture.game(), "B", "old.jar", false,
                            VersionIsolationMode.NONE);
                    return null;
                });
                enableFuture.get(10, TimeUnit.SECONDS);
                assertFalse(updateFuture.isDone());
                assertArrayEquals(OLD_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("old.jar")));
                assertFalse(Files.exists(fixture.mods().resolve("old.jar.disabled")));
                assertEquals("ENABLED", explicitState(
                        fixture.data(), fixture.mods(), "old.jar"));
                assertDirectoryLockFree(fixture.mods());

                server.releaseResponse.countDown();
                assertUpdateFailure(updateFuture);
                assertTrue(server.awaitCompleted(1, 10, TimeUnit.SECONDS));
                assertNull(server.handlerFailure.get());
                assertEquals(List.of("old.jar"), entryNames(fixture.mods()));
                assertEquals("ENABLED", explicitState(
                        fixture.data(), fixture.mods(), "old.jar"));
                assertNull(explicitState(fixture.data(), fixture.mods(), "new.jar"));
            } finally {
                server.releaseResponse.countDown();
                shutdown(workers);
            }
        }
    }

    @Test
    void s06DisableRenamesSourceDuringDownloadAndUpdateRejects() throws Exception {
        Fixture fixture = noneFixtureWithMod("s06", "old.jar", OLD_CONTENT);
        try (ControlledServer server = new ControlledServer(NEW_CONTENT, "/new.jar")) {
            ModFile latest = latestFile(server, "new.jar", NEW_CONTENT);
            ExecutorService workers = Executors.newFixedThreadPool(2);
            try (CAMLBackend backend = new CAMLBackend(
                    new BackendConfig(fixture.data(), fixture.game()))) {
                Future<ModDownloadResult> updateFuture = workers.submit(() ->
                        backend.instances().updateInstanceMod(
                                fixture.game(), "A", "old.jar", latest,
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(server.requestArrived.await(10, TimeUnit.SECONDS));

                Future<?> disableFuture = workers.submit(() -> {
                    backend.instances().setModDisabled(
                            fixture.game(), "B", "old.jar", true,
                            VersionIsolationMode.NONE);
                    return null;
                });
                disableFuture.get(10, TimeUnit.SECONDS);
                assertFalse(updateFuture.isDone());
                assertFalse(Files.exists(fixture.mods().resolve("old.jar")));
                assertArrayEquals(OLD_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("old.jar.disabled")));
                assertEquals("DISABLED", explicitState(
                        fixture.data(), fixture.mods(), "old.jar"));

                server.releaseResponse.countDown();
                assertUpdateFailure(updateFuture);
                assertTrue(server.awaitCompleted(1, 10, TimeUnit.SECONDS));
                assertNull(server.handlerFailure.get());
                assertEquals(List.of("old.jar.disabled"), entryNames(fixture.mods()));
                assertArrayEquals(OLD_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("old.jar.disabled")));
                assertEquals("DISABLED", explicitState(
                        fixture.data(), fixture.mods(), "old.jar"));
                assertSharedScans(backend, fixture, "old.jar", false);
                assertNoUpdateStaging(fixture.mods());
            } finally {
                server.releaseResponse.countDown();
                shutdown(workers);
            }
        }
    }

    @Test
    void s07SameInstanceUpdateAndToggleRemainSerializedByInstanceLock() throws Exception {
        Fixture fixture = noneFixtureWithMod("s07", "old.jar", OLD_CONTENT);
        try (ControlledServer server = new ControlledServer(NEW_CONTENT, "/new.jar")) {
            ModFile latest = latestFile(server, "new.jar", NEW_CONTENT);
            ExecutorService updateExecutor = Executors.newSingleThreadExecutor();
            ExecutorService toggleExecutor = Executors.newSingleThreadExecutor();
            try (CAMLBackend backend = new CAMLBackend(
                    new BackendConfig(fixture.data(), fixture.game()))) {
                Future<ModDownloadResult> updateFuture = updateExecutor.submit(() ->
                        backend.instances().updateInstanceMod(
                                fixture.game(), "A", "old.jar", latest,
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(server.requestArrived.await(10, TimeUnit.SECONDS));
                assertInstanceLockHeldByAnotherThread(fixture.game(), "A");

                Future<?> toggleFuture = toggleExecutor.submit(() -> {
                    backend.instances().setModDisabled(
                            fixture.game(), "A", "old.jar", true,
                            VersionIsolationMode.NONE);
                    return null;
                });
                assertThrows(TimeoutException.class,
                        () -> toggleFuture.get(200, TimeUnit.MILLISECONDS),
                        "同一实例启停必须等待实例锁");

                server.releaseResponse.countDown();
                assertUpdateSuccess(updateFuture);
                ExecutionException toggleFailure = assertThrows(
                        ExecutionException.class,
                        () -> toggleFuture.get(10, TimeUnit.SECONDS));
                assertInstanceOf(IOException.class, toggleFailure.getCause());
                assertTrue(server.awaitCompleted(1, 10, TimeUnit.SECONDS));
                assertEquals(List.of("new.jar"), entryNames(fixture.mods()));
                assertArrayEquals(NEW_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("new.jar")));
                assertNoUpdateStaging(fixture.mods());
            } finally {
                server.releaseResponse.countDown();
                shutdown(updateExecutor);
                shutdown(toggleExecutor);
            }
        }
    }

    @Test
    void s08SameSourceDifferentTargetsOnlyOneCommitDeletesNothingWrong() throws Exception {
        runSameSourceRace("s08-a-first", true);
        runSameSourceRace("s08-b-first", false);
    }

    @Test
    void s09DifferentSourcesSameTargetOnlyOneCommitsAndLoserSourceSurvives() throws Exception {
        runSameTargetRace("s09-a-first", true);
        runSameTargetRace("s09-b-first", false);
    }

    @Test
    void s10DifferentSourcesDifferentTargetsBothEnterDownloadAndCommit() throws Exception {
        byte[] contentA = utf8("new-a");
        byte[] contentB = utf8("new-b");
        Fixture fixture = noneFixture("s10", files(
                "a.jar", OLD_CONTENT,
                "b.jar", OTHER_CONTENT));
        try (ControlledServer serverA = new ControlledServer(contentA, "/a-new.jar");
             ControlledServer serverB = new ControlledServer(contentB, "/b-new.jar")) {
            ModFile latestA = latestFile(serverA, "a-new.jar", contentA);
            ModFile latestB = latestFile(serverB, "b-new.jar", contentB);
            ExecutorService workers = Executors.newFixedThreadPool(2);
            try (CAMLBackend backend = new CAMLBackend(
                    new BackendConfig(fixture.data(), fixture.game()))) {
                Future<ModDownloadResult> futureA = workers.submit(() ->
                        backend.instances().updateInstanceMod(
                                fixture.game(), "A", "a.jar", latestA,
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(serverA.requestArrived.await(10, TimeUnit.SECONDS));
                Future<ModDownloadResult> futureB = workers.submit(() ->
                        backend.instances().updateInstanceMod(
                                fixture.game(), "B", "b.jar", latestB,
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(serverB.requestArrived.await(10, TimeUnit.SECONDS));
                assertFalse(futureA.isDone());
                assertFalse(futureB.isDone());
                assertDirectoryLockFree(fixture.mods());

                serverA.releaseResponse.countDown();
                serverB.releaseResponse.countDown();
                assertUpdateSuccess(futureA);
                assertUpdateSuccess(futureB);
                assertTrue(serverA.awaitCompleted(1, 10, TimeUnit.SECONDS));
                assertTrue(serverB.awaitCompleted(1, 10, TimeUnit.SECONDS));
                assertNull(serverA.handlerFailure.get());
                assertNull(serverB.handlerFailure.get());

                assertEquals(List.of("a-new.jar", "b-new.jar"),
                        entryNames(fixture.mods()));
                assertArrayEquals(contentA,
                        Files.readAllBytes(fixture.mods().resolve("a-new.jar")));
                assertArrayEquals(contentB,
                        Files.readAllBytes(fixture.mods().resolve("b-new.jar")));
                assertEquals("ENABLED", explicitState(
                        fixture.data(), fixture.mods(), "a-new.jar"));
                assertEquals("ENABLED", explicitState(
                        fixture.data(), fixture.mods(), "b-new.jar"));
                assertNull(explicitState(fixture.data(), fixture.mods(), "a.jar"));
                assertNull(explicitState(fixture.data(), fixture.mods(), "b.jar"));
                assertModStates(backend, fixture, Map.of(
                        "a-new.jar", true,
                        "b-new.jar", true));
                assertNoUpdateStaging(fixture.mods());
            } finally {
                serverA.releaseResponse.countDown();
                serverB.releaseResponse.countDown();
                shutdown(workers);
            }
        }
    }

    @Test
    void s11TwoFullInstancesUseIndependentDirectoryLocks() throws Exception {
        Base base = base("s11", VersionIsolationMode.FULL);
        Path modsA = createFullInstance(base.game(), "A", Map.of("old.jar", OLD_CONTENT));
        Path modsB = createFullInstance(base.game(), "B", Map.of("old.jar", OLD_CONTENT));
        try (ModDirectoryLock heldA = ModDirectoryLock.acquire(modsA);
             ControlledServer server = new ControlledServer(NEW_CONTENT, "/new.jar")) {
            server.releaseResponse.countDown();
            ModFile latest = latestFile(server, "new.jar", NEW_CONTENT);
            try (CAMLBackend backend = new CAMLBackend(
                    new BackendConfig(base.data(), base.game()))) {
                ModDownloadResult resultB = backend.instances().updateInstanceMod(
                        base.game(), "B", "old.jar", latest,
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken());
                assertEquals(modsB.resolve("new.jar"), resultB.path());
                assertTrue(server.awaitCompleted(1, 10, TimeUnit.SECONDS));
                assertNull(server.handlerFailure.get());
                assertArrayEquals(OLD_CONTENT, Files.readAllBytes(modsA.resolve("old.jar")));
                assertFalse(Files.exists(modsA.resolve("new.jar")));
                assertArrayEquals(NEW_CONTENT, Files.readAllBytes(modsB.resolve("new.jar")));
                assertNoUpdateStaging(modsB);
            }
            ModFile latestA = latestFile(server, "new.jar", NEW_CONTENT);
            try (CAMLBackend backend = new CAMLBackend(
                    new BackendConfig(base.data(), base.game()))) {
                backend.instances().updateInstanceMod(
                        base.game(), "A", "old.jar", latestA,
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken());
            }
            assertTrue(server.awaitCompleted(2, 10, TimeUnit.SECONDS));
            assertNull(server.handlerFailure.get());
            assertArrayEquals(NEW_CONTENT, Files.readAllBytes(modsA.resolve("new.jar")));
            assertArrayEquals(NEW_CONTENT, Files.readAllBytes(modsB.resolve("new.jar")));
        }
    }

    @Test
    void s12NoneAndForcedFullModpackDoNotBlockEachOther() throws Exception {
        Base base = base("s12", VersionIsolationMode.NONE);
        Path rootMods = Files.createDirectories(base.game().resolve("mods"));
        Files.write(rootMods.resolve("old.jar"), OLD_CONTENT);
        Path version = Files.createDirectories(base.game().resolve("versions").resolve("A"));
        Files.writeString(version.resolve(GameDataLayout.MODPACK_MARKER_FILE), "{}");
        Path modpackMods = Files.createDirectories(version.resolve("mods"));
        Files.write(modpackMods.resolve("old.jar"), OLD_CONTENT);

        try (ModDirectoryLock heldRoot = ModDirectoryLock.acquire(rootMods);
             ControlledServer server = new ControlledServer(NEW_CONTENT, "/new.jar")) {
            server.releaseResponse.countDown();
            ModFile latest = latestFile(server, "new.jar", NEW_CONTENT);
            try (CAMLBackend backend = new CAMLBackend(
                    new BackendConfig(base.data(), base.game()))) {
                ModDownloadResult result = backend.instances().updateInstanceMod(
                        base.game(), "A", "old.jar", latest,
                        VersionIsolationMode.NONE, DownloadListener.NONE,
                        new DownloadCancellationToken());
                assertEquals(modpackMods.resolve("new.jar"), result.path());
                assertTrue(server.awaitCompleted(1, 10, TimeUnit.SECONDS));
                assertArrayEquals(OLD_CONTENT, Files.readAllBytes(rootMods.resolve("old.jar")));
                assertFalse(Files.exists(rootMods.resolve("new.jar")));
                assertArrayEquals(NEW_CONTENT,
                        Files.readAllBytes(modpackMods.resolve("new.jar")));
                assertNoUpdateStaging(modpackMods);
            }
        }
    }

    @Test
    void s13TwoNoneInstancesDisableSameFileConcurrently() throws Exception {
        Fixture fixture = noneFixtureWithMod("s13", "demo.jar", OLD_CONTENT);
        try (CAMLBackend backend = new CAMLBackend(
                new BackendConfig(fixture.data(), fixture.game()))) {
            runConcurrently(
                    () -> backend.instances().setModDisabled(
                            fixture.game(), "A", "demo.jar", true,
                            VersionIsolationMode.NONE),
                    () -> backend.instances().setModDisabled(
                            fixture.game(), "B", "demo.jar", true,
                            VersionIsolationMode.NONE));

            assertEquals(List.of("demo.jar.disabled"), entryNames(fixture.mods()));
            assertArrayEquals(OLD_CONTENT,
                    Files.readAllBytes(fixture.mods().resolve("demo.jar.disabled")));
            assertEquals("DISABLED", explicitState(
                    fixture.data(), fixture.mods(), "demo.jar"));
            assertModStates(backend, fixture, Map.of("demo.jar", false));
            assertNoUpdateStaging(fixture.mods());
        }
    }

    @Test
    void s14TwoNoneInstancesEnableSameFileConcurrently() throws Exception {
        Fixture fixture = noneFixtureWithMod("s14", "demo.jar.disabled", OLD_CONTENT);
        new SettingsService(fixture.data()).setModDisabledForDirectory(
                fixture.mods(), "demo.jar", true);
        try (CAMLBackend backend = new CAMLBackend(
                new BackendConfig(fixture.data(), fixture.game()))) {
            runConcurrently(
                    () -> backend.instances().setModDisabled(
                            fixture.game(), "A", "demo.jar", false,
                            VersionIsolationMode.NONE),
                    () -> backend.instances().setModDisabled(
                            fixture.game(), "B", "demo.jar", false,
                            VersionIsolationMode.NONE));

            assertEquals(List.of("demo.jar"), entryNames(fixture.mods()));
            assertArrayEquals(OLD_CONTENT,
                    Files.readAllBytes(fixture.mods().resolve("demo.jar")));
            assertEquals("ENABLED", explicitState(
                    fixture.data(), fixture.mods(), "demo.jar"));
            assertModStates(backend, fixture, Map.of("demo.jar", true));
            assertNoUpdateStaging(fixture.mods());
        }
    }

    @Test
    void s15TwoNoneInstancesToggleSameFileToOppositeStates() throws Exception {
        Set<String> outcomes = new java.util.LinkedHashSet<>();
        for (int round = 0; round < 5; round++) {
            Fixture fixture = noneFixtureWithMod(
                    "s15-" + round, "demo.jar", OLD_CONTENT);
            try (CAMLBackend backend = new CAMLBackend(
                    new BackendConfig(fixture.data(), fixture.game()))) {
                runConcurrently(
                        () -> backend.instances().setModDisabled(
                                fixture.game(), "A", "demo.jar", true,
                                VersionIsolationMode.NONE),
                        () -> backend.instances().setModDisabled(
                                fixture.game(), "B", "demo.jar", false,
                                VersionIsolationMode.NONE));

                List<String> entries = entryNames(fixture.mods());
                assertEquals(1, entries.size());
                String fileName = entries.getFirst();
                if (fileName.equals("demo.jar")) {
                    outcomes.add("ENABLED");
                    assertArrayEquals(OLD_CONTENT,
                            Files.readAllBytes(fixture.mods().resolve("demo.jar")));
                    assertEquals("ENABLED", explicitState(
                            fixture.data(), fixture.mods(), "demo.jar"));
                    assertModStates(backend, fixture, Map.of("demo.jar", true));
                } else {
                    assertEquals("demo.jar.disabled", fileName);
                    outcomes.add("DISABLED");
                    assertArrayEquals(OLD_CONTENT, Files.readAllBytes(
                            fixture.mods().resolve("demo.jar.disabled")));
                    assertEquals("DISABLED", explicitState(
                            fixture.data(), fixture.mods(), "demo.jar"));
                    assertModStates(backend, fixture, Map.of("demo.jar", false));
                }
                assertNoUpdateStaging(fixture.mods());
            }
        }
        assertFalse(outcomes.isEmpty());
    }

    @Test
    void s16NoMoveToggleWaitsForDirectoryLock() throws Exception {
        Fixture fixture = noneFixtureWithMod("s16", "demo.jar", OLD_CONTENT);
        ModDirectoryLock held = ModDirectoryLock.acquire(fixture.mods());
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicInteger persistCalls = new AtomicInteger();
        CountDownLatch persistEntered = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            try {
                executeToggleLocked(
                        fixture.game(), "A", "demo.jar", false,
                        VersionIsolationMode.NONE,
                        (mods, name, disabled) -> {
                            persistCalls.incrementAndGet();
                            persistEntered.countDown();
                        });
            } catch (Throwable thrown) {
                failure.set(thrown);
            }
        }, "s16-toggle");
        worker.start();
        try {
            assertInstanceLockHeldByAnotherThread(fixture.game(), "A");
            assertTrue(awaitLockReferenceCount(
                    fixture.mods(), 2, 5, TimeUnit.SECONDS));
            assertFalse(persistEntered.await(200, TimeUnit.MILLISECONDS),
                    "无移动启停分支必须等待目录锁");
            assertEquals(0, persistCalls.get());
            assertTrue(Files.exists(fixture.mods().resolve("demo.jar")));
            assertFalse(Files.exists(fixture.mods().resolve("demo.jar.disabled")));
        } finally {
            held.close();
            worker.join(5000);
            if (worker.isAlive()) {
                worker.interrupt();
            }
        }
        assertFalse(worker.isAlive());
        assertNull(failure.get());
        assertEquals(1, persistCalls.get());
        assertDirectoryLockFree(fixture.mods());
    }

    @Test
    void s17PhysicalMoveToggleWaitsForDirectoryLock() throws Exception {
        Fixture fixture = noneFixtureWithMod("s17", "demo.jar", OLD_CONTENT);
        ModDirectoryLock held = ModDirectoryLock.acquire(fixture.mods());
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicInteger persistCalls = new AtomicInteger();
        Thread worker = new Thread(() -> {
            try {
                executeToggleLocked(
                        fixture.game(), "A", "demo.jar", true,
                        VersionIsolationMode.NONE,
                        (mods, name, disabled) -> persistCalls.incrementAndGet());
            } catch (Throwable thrown) {
                failure.set(thrown);
            }
        }, "s17-toggle");
        worker.start();
        try {
            assertInstanceLockHeldByAnotherThread(fixture.game(), "A");
            assertTrue(awaitLockReferenceCount(
                    fixture.mods(), 2, 5, TimeUnit.SECONDS));
            assertTrue(Files.exists(fixture.mods().resolve("demo.jar")));
            assertFalse(Files.exists(fixture.mods().resolve("demo.jar.disabled")));
        } finally {
            held.close();
            worker.join(5000);
            if (worker.isAlive()) {
                worker.interrupt();
            }
        }
        assertFalse(worker.isAlive());
        assertNull(failure.get());
        assertEquals(1, persistCalls.get());
        assertFalse(Files.exists(fixture.mods().resolve("demo.jar")));
        assertArrayEquals(OLD_CONTENT,
                Files.readAllBytes(fixture.mods().resolve("demo.jar.disabled")));
        assertDirectoryLockFree(fixture.mods());
    }

    @Test
    void s18NoMovePersistBlocksOtherInstanceOnSharedDirectory() throws Exception {
        Fixture fixture = noneFixtureWithMod("s18", "demo.jar", OLD_CONTENT);
        CountDownLatch aPersistEntered = new CountDownLatch(1);
        CountDownLatch releaseAPersist = new CountDownLatch(1);
        CountDownLatch bPersistEntered = new CountDownLatch(1);
        AtomicInteger aCalls = new AtomicInteger();
        AtomicInteger bCalls = new AtomicInteger();
        AtomicReference<Throwable> failureA = new AtomicReference<>();
        AtomicReference<Throwable> failureB = new AtomicReference<>();
        Thread threadA = new Thread(() -> {
            try {
                executeToggleLocked(
                        fixture.game(), "A", "demo.jar", false,
                        VersionIsolationMode.NONE,
                        (mods, name, disabled) -> {
                            aCalls.incrementAndGet();
                            aPersistEntered.countDown();
                            awaitPersistRelease(releaseAPersist);
                        });
            } catch (Throwable thrown) {
                failureA.set(thrown);
            }
        }, "s18-a");
        Thread threadB = new Thread(() -> {
            try {
                executeToggleLocked(
                        fixture.game(), "B", "demo.jar", false,
                        VersionIsolationMode.NONE,
                        (mods, name, disabled) -> {
                            bCalls.incrementAndGet();
                            bPersistEntered.countDown();
                        });
            } catch (Throwable thrown) {
                failureB.set(thrown);
            }
        }, "s18-b");
        try {
            threadA.start();
            assertTrue(aPersistEntered.await(10, TimeUnit.SECONDS));
            threadB.start();
            assertInstanceLockHeldByAnotherThread(fixture.game(), "B");
            assertTrue(awaitLockReferenceCount(
                    fixture.mods(), 2, 5, TimeUnit.SECONDS));
            assertFalse(bPersistEntered.await(200, TimeUnit.MILLISECONDS),
                    "A 配置持久化期间 B 不得越过目录锁");
            assertEquals(0, bCalls.get());
        } finally {
            releaseAPersist.countDown();
            threadA.join(5000);
            threadB.join(5000);
            if (threadA.isAlive()) {
                threadA.interrupt();
            }
            if (threadB.isAlive()) {
                threadB.interrupt();
            }
        }
        assertNull(failureA.get());
        assertNull(failureB.get());
        assertEquals(1, aCalls.get());
        assertEquals(1, bCalls.get());
        assertDirectoryLockFree(fixture.mods());
    }

    @Test
    void s19UpdatePersistBlocksOtherInstanceOnSharedDirectory() throws Exception {
        byte[] newA = utf8("new-a");
        byte[] newB = utf8("new-b");
        Fixture fixture = noneFixture("s19", files(
                "a.jar", OLD_CONTENT,
                "b.jar", OTHER_CONTENT));
        CountDownLatch aPersistEntered = new CountDownLatch(1);
        CountDownLatch releaseAPersist = new CountDownLatch(1);
        CountDownLatch bReadEntered = new CountDownLatch(1);
        CountDownLatch bDownloaded = new CountDownLatch(1);
        CountDownLatch bPersisted = new CountDownLatch(1);
        AtomicReference<Throwable> failureA = new AtomicReference<>();
        AtomicReference<Throwable> failureB = new AtomicReference<>();
        Thread threadA = new Thread(() -> {
            try {
                ModUpdateTransaction.execute(
                        fixture.mods(), "a.jar", "a-new.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> Files.write(destination, newA),
                        disabled -> {
                            aPersistEntered.countDown();
                            awaitPersistRelease(releaseAPersist);
                        });
            } catch (Throwable thrown) {
                failureA.set(thrown);
            }
        }, "s19-a");
        Thread threadB = new Thread(() -> {
            try {
                ModUpdateTransaction.execute(
                        fixture.mods(), "b.jar", "b-new.jar",
                        new DownloadCancellationToken(),
                        () -> {
                            bReadEntered.countDown();
                            return false;
                        },
                        destination -> {
                            Files.write(destination, newB);
                            bDownloaded.countDown();
                        },
                        disabled -> bPersisted.countDown());
            } catch (Throwable thrown) {
                failureB.set(thrown);
            }
        }, "s19-b");
        try {
            threadA.start();
            assertTrue(aPersistEntered.await(10, TimeUnit.SECONDS));
            threadB.start();
            assertTrue(awaitLockReferenceCount(
                    fixture.mods(), 2, 5, TimeUnit.SECONDS));
            assertFalse(bReadEntered.await(200, TimeUnit.MILLISECONDS),
                    "A 更新持久化期间 B 不得进入同目录提交临界区");
            assertFalse(bDownloaded.await(10, TimeUnit.MILLISECONDS));
        } finally {
            releaseAPersist.countDown();
            threadA.join(5000);
            threadB.join(5000);
            if (threadA.isAlive()) {
                threadA.interrupt();
            }
            if (threadB.isAlive()) {
                threadB.interrupt();
            }
        }
        assertNull(failureA.get());
        assertNull(failureB.get());
        assertEquals(List.of("a-new.jar", "b-new.jar"), entryNames(fixture.mods()));
        assertDirectoryLockFree(fixture.mods());
    }

    @Test
    void s20UpdateRollbackDoesNotLetOtherInstanceEnterCommitSection() throws Exception {
        IOException expectedFailure = new IOException("persist failure s20");
        byte[] newA = utf8("new-a");
        byte[] newB = utf8("new-b");
        Fixture fixture = noneFixture("s20", files(
                "a.jar", OLD_CONTENT,
                "b.jar", OTHER_CONTENT));
        CountDownLatch aPersistEntered = new CountDownLatch(1);
        CountDownLatch releaseAPersist = new CountDownLatch(1);
        CountDownLatch bReadEntered = new CountDownLatch(1);
        CountDownLatch probeAttempted = new CountDownLatch(1);
        AtomicBoolean aPersistReleased = new AtomicBoolean();
        AtomicBoolean bObservedIntermediate = new AtomicBoolean();
        AtomicBoolean probeStopped = new AtomicBoolean();
        AtomicReference<Throwable> failureA = new AtomicReference<>();
        AtomicReference<Throwable> failureB = new AtomicReference<>();
        AtomicReference<Throwable> failureProbe = new AtomicReference<>();
        Thread threadA = new Thread(() -> {
            try {
                ModUpdateTransaction.execute(
                        fixture.mods(), "a.jar", "a-new.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> Files.write(destination, newA),
                        disabled -> {
                            aPersistEntered.countDown();
                            awaitPersistRelease(releaseAPersist);
                            throw expectedFailure;
                        });
            } catch (Throwable thrown) {
                failureA.set(thrown);
            }
        }, "s20-a");
        Thread threadB = new Thread(() -> {
            try {
                ModUpdateTransaction.execute(
                        fixture.mods(), "b.jar", "b-new.jar",
                        new DownloadCancellationToken(),
                        () -> {
                            bReadEntered.countDown();
                            if (Files.exists(fixture.mods().resolve("a-new.jar"))
                                    || !Files.exists(fixture.mods().resolve("a.jar"))) {
                                bObservedIntermediate.set(true);
                            }
                            return false;
                        },
                        destination -> Files.write(destination, newB),
                        disabled -> {
                        });
            } catch (Throwable thrown) {
                failureB.set(thrown);
            }
        }, "s20-b");
        Thread probe = new Thread(() -> {
            while (!probeStopped.get()) {
                try (ModDirectoryLock ignored = ModDirectoryLock.acquire(
                        fixture.mods(), Duration.ZERO)) {
                    if (!aPersistReleased.get()) {
                        failureProbe.compareAndSet(null, new AssertionError(
                                "A 的持久化回调尚未释放，probe 却取得目录锁"));
                    }
                    probeAttempted.countDown();
                    if (Files.exists(fixture.mods().resolve("a-new.jar"))
                            || !Files.exists(fixture.mods().resolve("a.jar"))) {
                        bObservedIntermediate.set(true);
                    }
                } catch (InstallationLockTimeoutException expected) {
                    probeAttempted.countDown();
                    Thread.onSpinWait();
                } catch (Throwable thrown) {
                    failureProbe.set(thrown);
                    probeAttempted.countDown();
                    return;
                }
            }
        }, "s20-probe");
        try {
            threadA.start();
            assertTrue(aPersistEntered.await(10, TimeUnit.SECONDS),
                    "A 未进入更新持久化回调");
            assertEquals(1, lockReferenceCount(fixture.mods()),
                    "A 应已持有目录锁");
            threadB.start();
            assertTrue(awaitLockReferenceCount(
                            fixture.mods(), 2, 5, TimeUnit.SECONDS),
                    "B 应在 probe 启动前登记为目录锁等待者");
            assertEquals(1L, bReadEntered.getCount(),
                    "B 不得越过 A 持有的目录锁");
            probe.start();
            assertTrue(probeAttempted.await(10, TimeUnit.SECONDS),
                    "probe 未实际尝试获取目录锁");
            assertNull(failureProbe.get(),
                    "probe 在 A 释放持久化回调前取得目录锁或发生异常");
            aPersistReleased.set(true);
            releaseAPersist.countDown();
            awaitThreadTermination(threadA, "s20-a");
            awaitThreadTermination(threadB, "s20-b");
            probeStopped.set(true);
            awaitThreadTermination(probe, "s20-probe");
        } finally {
            probeStopped.set(true);
            aPersistReleased.set(true);
            releaseAPersist.countDown();
            awaitThreadTermination(threadA, "s20-a");
            awaitThreadTermination(threadB, "s20-b");
            awaitThreadTermination(probe, "s20-probe");
        }
        assertSame(expectedFailure, failureA.get());
        assertEquals(0, expectedFailure.getSuppressed().length);
        assertNull(failureB.get());
        assertNull(failureProbe.get());
        assertFalse(bObservedIntermediate.get(),
                "回滚完成前另一实例不得观察到半完成状态");
        assertEquals(List.of("a.jar", "b-new.jar"), entryNames(fixture.mods()));
        assertFalse(Files.exists(fixture.mods().resolve("a-new.jar")));
        assertFalse(Files.exists(fixture.mods().resolve("b.jar")));
        assertArrayEquals(OLD_CONTENT,
                Files.readAllBytes(fixture.mods().resolve("a.jar")));
        assertArrayEquals(newB,
                Files.readAllBytes(fixture.mods().resolve("b-new.jar")));
        assertNoUpdateStaging(fixture.mods());
        assertDirectoryLockFree(fixture.mods());
        assertEquals(0, lockReferenceCount(fixture.mods()));
    }

    @Test
    void s21ToggleRollbackDoesNotLetOtherInstanceEnterCommitSection() throws Exception {
        IOException expectedFailure = new IOException("persist failure s21");
        Fixture fixture = noneFixture("s21", files(
                "demo.jar", OLD_CONTENT,
                "other.jar", OTHER_CONTENT));
        SettingsService settings = new SettingsService(fixture.data());
        String initialDemoState = explicitState(
                fixture.data(), fixture.mods(), "demo.jar");
        CountDownLatch aPersistEntered = new CountDownLatch(1);
        CountDownLatch releaseAPersist = new CountDownLatch(1);
        CountDownLatch bPersistEntered = new CountDownLatch(1);
        AtomicBoolean bObservedIntermediate = new AtomicBoolean();
        AtomicReference<String> bIntermediateDetail = new AtomicReference<>();
        AtomicReference<Throwable> failureA = new AtomicReference<>();
        AtomicReference<Throwable> failureB = new AtomicReference<>();
        Thread threadA = new Thread(() -> {
            try {
                executeToggleLocked(
                        fixture.game(), "A", "demo.jar", true,
                        VersionIsolationMode.NONE,
                        (mods, name, disabled) -> {
                            aPersistEntered.countDown();
                            awaitPersistRelease(releaseAPersist);
                            throw expectedFailure;
                        });
            } catch (Throwable thrown) {
                failureA.set(thrown);
            }
        }, "s21-a");
        Thread threadB = new Thread(() -> {
            try {
                executeToggleLocked(
                        fixture.game(), "B", "other.jar", false,
                        VersionIsolationMode.NONE,
                        (mods, name, disabled) -> {
                            bPersistEntered.countDown();
                            String intermediate = s21IntermediateState(fixture.mods());
                            if (intermediate != null) {
                                bObservedIntermediate.set(true);
                                bIntermediateDetail.compareAndSet(null, intermediate);
                            }
                            settings.setModDisabledForDirectory(mods, name, disabled);
                        });
            } catch (Throwable thrown) {
                failureB.set(thrown);
            }
        }, "s21-b");
        try {
            threadA.start();
            assertTrue(aPersistEntered.await(10, TimeUnit.SECONDS),
                    "A 未进入启停持久化回调");
            assertEquals(1, lockReferenceCount(fixture.mods()),
                    "A 应已持有目录锁");
            threadB.start();
            assertTrue(awaitLockReferenceCount(
                            fixture.mods(), 2, 5, TimeUnit.SECONDS),
                    "B 应登记为目录锁等待者");
            assertEquals(1L, bPersistEntered.getCount(),
                    "B 不得越过 A 持有的目录锁");
            releaseAPersist.countDown();
            awaitThreadTermination(threadA, "s21-a");
            awaitThreadTermination(threadB, "s21-b");
        } finally {
            releaseAPersist.countDown();
            awaitThreadTermination(threadA, "s21-a");
            awaitThreadTermination(threadB, "s21-b");
        }
        assertSame(expectedFailure, failureA.get());
        assertEquals(0, expectedFailure.getSuppressed().length);
        assertNull(failureB.get());
        assertFalse(bObservedIntermediate.get(),
                "启停回滚完成前另一实例不得观察到半完成状态"
                        + (bIntermediateDetail.get() == null
                        ? ""
                        : ": " + bIntermediateDetail.get()));
        assertEquals(List.of("demo.jar", "other.jar"), entryNames(fixture.mods()));
        assertFalse(Files.exists(fixture.mods().resolve("demo.jar.disabled")));
        assertFalse(Files.exists(fixture.mods().resolve("other.jar.disabled")));
        assertArrayEquals(OLD_CONTENT,
                Files.readAllBytes(fixture.mods().resolve("demo.jar")));
        assertArrayEquals(OTHER_CONTENT,
                Files.readAllBytes(fixture.mods().resolve("other.jar")));
        String finalDemoState = explicitState(
                fixture.data(), fixture.mods(), "demo.jar");
        assertEquals(initialDemoState, finalDemoState,
                "A 的失败操作不得改变 demo.jar 的显式状态");
        assertFalse("DISABLED".equals(finalDemoState),
                "A 的失败操作不得持久化 DISABLED");
        assertEquals("ENABLED", explicitState(
                fixture.data(), fixture.mods(), "other.jar"));
        assertNoUpdateStaging(fixture.mods());
        assertDirectoryLockFree(fixture.mods());
        assertEquals(0, lockReferenceCount(fixture.mods()));
    }

    @Test
    void s22UnrelatedSettingsChangeDuringDownloadSucceedsAndPreservesFields() throws Exception {
        Fixture fixture = noneFixtureWithMod("s22", "old.jar", OLD_CONTENT);
        try (ControlledServer server = new ControlledServer(NEW_CONTENT, "/new.jar")) {
            ModFile latest = latestFile(server, "new.jar", NEW_CONTENT);
            ExecutorService workers = Executors.newSingleThreadExecutor();
            try {
                try (CAMLBackend backend = new CAMLBackend(
                        new BackendConfig(fixture.data(), fixture.game()))) {
                    Future<ModDownloadResult> update = workers.submit(() ->
                            backend.instances().updateInstanceMod(
                                    fixture.game(), "A", "old.jar", latest,
                                    VersionIsolationMode.NONE, DownloadListener.NONE,
                                    new DownloadCancellationToken()));
                    assertTrue(server.requestArrived.await(10, TimeUnit.SECONDS));
                    backend.settings().setMaxMemoryMb(3072);
                    backend.settings().setJvmArguments("-Dkeep=yes");
                    assertFalse(update.isDone());

                    server.releaseResponse.countDown();
                    assertUpdateSuccess(update);
                    assertTrue(server.awaitCompleted(1, 10, TimeUnit.SECONDS));
                    assertNull(server.handlerFailure.get());
                    assertEquals(3072, backend.settings().maxMemoryMb());
                    assertEquals("-Dkeep=yes", backend.settings().jvmArguments());
                    assertEquals(List.of("new.jar"), entryNames(fixture.mods()));
                    assertArrayEquals(NEW_CONTENT,
                            Files.readAllBytes(fixture.mods().resolve("new.jar")));
                    assertEquals("ENABLED", explicitState(
                            fixture.data(), fixture.mods(), "new.jar"));
                    assertModStates(backend, fixture, Map.of("new.jar", true));
                    assertNoUpdateStaging(fixture.mods());
                }
            } finally {
                server.releaseResponse.countDown();
                shutdown(workers);
            }
        }
    }

    @Test
    void s23OtherModStateChangeDuringDownloadIsPreserved() throws Exception {
        Fixture fixture = noneFixture("s23", files(
                "old.jar", OLD_CONTENT,
                "other.jar", OTHER_CONTENT));
        try (ControlledServer server = new ControlledServer(NEW_CONTENT, "/new.jar")) {
            ModFile latest = latestFile(server, "new.jar", NEW_CONTENT);
            ExecutorService workers = Executors.newSingleThreadExecutor();
            try {
                try (CAMLBackend backend = new CAMLBackend(
                        new BackendConfig(fixture.data(), fixture.game()))) {
                    Future<ModDownloadResult> update = workers.submit(() ->
                            backend.instances().updateInstanceMod(
                                    fixture.game(), "A", "old.jar", latest,
                                    VersionIsolationMode.NONE, DownloadListener.NONE,
                                    new DownloadCancellationToken()));
                    assertTrue(server.requestArrived.await(10, TimeUnit.SECONDS));

                    backend.instances().setModDisabled(
                            fixture.game(), "B", "other.jar", true,
                            VersionIsolationMode.NONE);
                    assertFalse(update.isDone());
                    assertTrue(Files.exists(fixture.mods().resolve("other.jar.disabled")));
                    assertFalse(Files.exists(fixture.mods().resolve("other.jar")));
                    assertEquals("DISABLED", explicitState(
                            fixture.data(), fixture.mods(), "other.jar"));

                    server.releaseResponse.countDown();
                    assertUpdateSuccess(update);
                    assertTrue(server.awaitCompleted(1, 10, TimeUnit.SECONDS));
                    assertNull(server.handlerFailure.get());
                    assertEquals(List.of("new.jar", "other.jar.disabled"),
                            entryNames(fixture.mods()));
                    assertArrayEquals(NEW_CONTENT,
                            Files.readAllBytes(fixture.mods().resolve("new.jar")));
                    assertArrayEquals(OTHER_CONTENT,
                            Files.readAllBytes(fixture.mods().resolve("other.jar.disabled")));
                    assertEquals("ENABLED", explicitState(
                            fixture.data(), fixture.mods(), "new.jar"));
                    assertEquals("DISABLED", explicitState(
                            fixture.data(), fixture.mods(), "other.jar"));
                    assertNull(explicitState(fixture.data(), fixture.mods(), "old.jar"));
                    Map<String, Boolean> expected = new TreeMap<>();
                    expected.put("new.jar", true);
                    expected.put("other.jar", false);
                    assertModStates(backend, fixture, expected);
                    assertNoUpdateStaging(fixture.mods());
                }
            } finally {
                server.releaseResponse.countDown();
                shutdown(workers);
            }
        }
    }

    @Test
    void s24UnchangedEffectiveStateAcceptsUpdateDespiteUnrelatedWrite() throws Exception {
        Fixture fixture = noneFixtureWithMod("s24", "old.jar", OLD_CONTENT);
        try (ControlledServer server = new ControlledServer(NEW_CONTENT, "/new.jar")) {
            ModFile latest = latestFile(server, "new.jar", NEW_CONTENT);
            ExecutorService workers = Executors.newSingleThreadExecutor();
            try {
                try (CAMLBackend backend = new CAMLBackend(
                        new BackendConfig(fixture.data(), fixture.game()))) {
                    Future<ModDownloadResult> update = workers.submit(() ->
                            backend.instances().updateInstanceMod(
                                    fixture.game(), "A", "old.jar", latest,
                                    VersionIsolationMode.NONE, DownloadListener.NONE,
                                    new DownloadCancellationToken()));
                    assertTrue(server.requestArrived.await(10, TimeUnit.SECONDS));
                    backend.settings().setMaxMemoryMb(2048);
                    assertFalse(update.isDone());

                    server.releaseResponse.countDown();
                    assertUpdateSuccess(update);
                    assertTrue(server.awaitCompleted(1, 10, TimeUnit.SECONDS));
                    assertNull(server.handlerFailure.get());
                    assertEquals(2048, backend.settings().maxMemoryMb());
                    assertEquals(List.of("new.jar"), entryNames(fixture.mods()));
                    assertArrayEquals(NEW_CONTENT,
                            Files.readAllBytes(fixture.mods().resolve("new.jar")));
                    assertNoUpdateStaging(fixture.mods());
                }
            } finally {
                server.releaseResponse.countDown();
                shutdown(workers);
            }
        }
    }

    @Test
    void s25PhysicalDisabledConfigChangeStillRejectsEvenWhenWasDisabledUnchanged()
            throws Exception {
        Fixture fixture = noneFixtureWithMod("s25", "old.jar.disabled", OLD_CONTENT);
        SettingsService settings = new SettingsService(fixture.data());
        settings.setModDisabledForDirectory(fixture.mods(), "old.jar", false);
        assertFalse(settings.configuredDisabledModsForDirectory(
                fixture.game(), "A", fixture.mods()).contains("old.jar"));

        try (ControlledServer server = new ControlledServer(NEW_CONTENT, "/new.jar")) {
            ModFile latest = latestFile(server, "new.jar", NEW_CONTENT);
            ExecutorService workers = Executors.newSingleThreadExecutor();
            try {
                try (CAMLBackend backend = new CAMLBackend(
                        new BackendConfig(fixture.data(), fixture.game()))) {
                    Future<ModDownloadResult> update = workers.submit(() ->
                            backend.instances().updateInstanceMod(
                                    fixture.game(), "A", "old.jar", latest,
                                    VersionIsolationMode.NONE, DownloadListener.NONE,
                                    new DownloadCancellationToken()));
                    assertTrue(server.requestArrived.await(10, TimeUnit.SECONDS));

                    backend.instances().setModDisabled(
                            fixture.game(), "B", "old.jar", true,
                            VersionIsolationMode.NONE);
                    assertFalse(update.isDone());
                    assertTrue(Files.exists(fixture.mods().resolve("old.jar.disabled")));
                    assertFalse(Files.exists(fixture.mods().resolve("old.jar")));
                    assertEquals("DISABLED", explicitState(
                            fixture.data(), fixture.mods(), "old.jar"));

                    server.releaseResponse.countDown();
                    IOException failure = assertUpdateFailure(update);
                    assertTrue(failure.getMessage() != null
                            && !failure.getMessage().isBlank());
                    assertTrue(server.awaitCompleted(1, 10, TimeUnit.SECONDS));
                    assertNull(server.handlerFailure.get());
                    assertEquals(List.of("old.jar.disabled"), entryNames(fixture.mods()));
                    assertArrayEquals(OLD_CONTENT,
                            Files.readAllBytes(fixture.mods().resolve("old.jar.disabled")));
                    assertFalse(Files.exists(fixture.mods().resolve("new.jar")));
                    assertFalse(Files.exists(fixture.mods().resolve("new.jar.disabled")));
                    assertEquals("DISABLED", explicitState(
                            fixture.data(), fixture.mods(), "old.jar"));
                    assertNull(explicitState(fixture.data(), fixture.mods(), "new.jar"));
                    assertSharedScans(backend, fixture, "old.jar", false);
                    assertNoUpdateStaging(fixture.mods());
                }
            } finally {
                server.releaseResponse.countDown();
                shutdown(workers);
            }
        }
    }

    @Test
    void s26CorruptSettingsDuringDownloadFailBeforeCommitAndCleanStaging() throws Exception {
        Fixture fixture = noneFixtureWithMod("s26", "old.jar", OLD_CONTENT);
        Path settingsFile = fixture.data().resolve("settings.properties");
        byte[] originalSettings = Files.readAllBytes(settingsFile);
        try (ControlledServer server = new ControlledServer(NEW_CONTENT, "/new.jar")) {
            ModFile latest = latestFile(server, "new.jar", NEW_CONTENT);
            ExecutorService workers = Executors.newSingleThreadExecutor();
            try {
                try (CAMLBackend backend = new CAMLBackend(
                        new BackendConfig(fixture.data(), fixture.game()))) {
                    Future<ModDownloadResult> update = workers.submit(() ->
                            backend.instances().updateInstanceMod(
                                    fixture.game(), "A", "old.jar", latest,
                                    VersionIsolationMode.NONE, DownloadListener.NONE,
                                    new DownloadCancellationToken()));
                    assertTrue(server.requestArrived.await(10, TimeUnit.SECONDS));
                    byte[] corrupted = corruptSnapshot(fixture.data());
                    assertFalse(update.isDone());

                    server.releaseResponse.countDown();
                    IOException failure = assertUpdateFailure(update);
                    assertTrue(failure.getMessage() != null
                            && !failure.getMessage().isBlank());
                    assertTrue(server.awaitCompleted(1, 10, TimeUnit.SECONDS));
                    assertNull(server.handlerFailure.get());
                    assertArrayEquals(corrupted, Files.readAllBytes(settingsFile),
                            "配置读取失败后不得覆盖或修复原配置");
                    assertEquals(List.of("old.jar"), entryNames(fixture.mods()));
                    assertArrayEquals(OLD_CONTENT,
                            Files.readAllBytes(fixture.mods().resolve("old.jar")));
                    assertFalse(Files.exists(fixture.mods().resolve("new.jar")));
                    assertFalse(Files.exists(fixture.mods().resolve("new.jar.disabled")));
                    assertNoUpdateStaging(fixture.mods());

                    restoreSettings(fixture.data(), originalSettings);
                    backend.instances().updateInstanceMod(
                            fixture.game(), "A", "old.jar", latest,
                            VersionIsolationMode.NONE, DownloadListener.NONE,
                            new DownloadCancellationToken());
                    assertTrue(server.awaitCompleted(2, 10, TimeUnit.SECONDS));
                    assertNull(server.handlerFailure.get());
                    assertEquals(List.of("new.jar"), entryNames(fixture.mods()));
                    assertArrayEquals(NEW_CONTENT,
                            Files.readAllBytes(fixture.mods().resolve("new.jar")));
                    assertNoUpdateStaging(fixture.mods());
                }
            } finally {
                server.releaseResponse.countDown();
                shutdown(workers);
            }
        }
    }

    @Test
    void s27TokenCancelWhileWaitingForCommitLockExitsAndCleansStaging() throws Exception {
        Fixture fixture = noneFixtureWithMod("s27", "old.jar", OLD_CONTENT);
        CountDownLatch downloadStarted = new CountDownLatch(1);
        CountDownLatch releaseDownload = new CountDownLatch(1);
        CountDownLatch downloadFinished = new CountDownLatch(1);
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger downloads = new AtomicInteger();
        DownloadCancellationToken token = new DownloadCancellationToken();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try {
            Future<Path> update = executor.submit(() -> ModUpdateTransaction.execute(
                    fixture.mods(), "old.jar", "new.jar", token,
                    () -> {
                        reads.incrementAndGet();
                        return false;
                    },
                    destination -> {
                        downloads.incrementAndGet();
                        downloadStarted.countDown();
                        awaitPersistRelease(releaseDownload);
                        Files.write(destination, NEW_CONTENT);
                        downloadFinished.countDown();
                    },
                    disabled -> {
                        throw new IOException("持久化不得执行");
                    }));
            assertTrue(downloadStarted.await(10, TimeUnit.SECONDS));
            held = ModDirectoryLock.acquire(fixture.mods());
            releaseDownload.countDown();
            assertTrue(downloadFinished.await(10, TimeUnit.SECONDS));
            assertTrue(awaitLockReferenceCount(
                    fixture.mods(), 2, 5, TimeUnit.SECONDS),
                    "下载完成后必须登记等待提交目录锁");
            assertFalse(update.isDone());
            assertEquals(1, reads.get());

            token.cancel();
            ExecutionException failure = assertThrows(
                    ExecutionException.class,
                    () -> update.get(5, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, failure.getCause());
            assertEquals(1, reads.get());
            assertEquals(1, downloads.get());
            assertEquals(List.of("old.jar"), entryNames(fixture.mods()));
            assertArrayEquals(OLD_CONTENT,
                    Files.readAllBytes(fixture.mods().resolve("old.jar")));
            assertFalse(Files.exists(fixture.mods().resolve("new.jar")));
            assertTrue(stagingDirectories(fixture.mods()).isEmpty());
        } finally {
            releaseDownload.countDown();
            if (held != null) {
                held.close();
            }
            shutdown(executor);
        }
        assertDirectoryLockFree(fixture.mods());
    }

    @Test
    void s28PhysicalInterruptWhileWaitingForCommitLockExitsAndCleansStaging() throws Exception {
        Fixture fixture = noneFixtureWithMod("s28", "old.jar", OLD_CONTENT);
        CountDownLatch downloadStarted = new CountDownLatch(1);
        CountDownLatch releaseDownload = new CountDownLatch(1);
        CountDownLatch downloadFinished = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean interruptedAfterCatch = new AtomicBoolean();
        Thread worker = new Thread(() -> {
            try {
                ModUpdateTransaction.execute(
                        fixture.mods(), "old.jar", "new.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> {
                            downloadStarted.countDown();
                            awaitPersistRelease(releaseDownload);
                            Files.write(destination, NEW_CONTENT);
                            downloadFinished.countDown();
                        },
                        disabled -> {
                            throw new IOException("持久化不得执行");
                        });
            } catch (InterruptedException e) {
                failure.set(e);
                interruptedAfterCatch.set(Thread.currentThread().isInterrupted());
            } catch (Throwable thrown) {
                failure.set(thrown);
            }
        }, "s28-update");
        ModDirectoryLock held = null;
        try {
            worker.start();
            assertTrue(downloadStarted.await(10, TimeUnit.SECONDS));
            held = ModDirectoryLock.acquire(fixture.mods());
            releaseDownload.countDown();
            assertTrue(downloadFinished.await(10, TimeUnit.SECONDS));
            assertTrue(awaitLockReferenceCount(
                    fixture.mods(), 2, 5, TimeUnit.SECONDS));
            worker.interrupt();
            worker.join(5000);
            assertFalse(worker.isAlive(), "等待提交目录锁的线程必须被物理中断退出");
        } finally {
            releaseDownload.countDown();
            if (held != null) {
                held.close();
            }
            if (worker.isAlive()) {
                worker.interrupt();
            }
        }
        assertInstanceOf(InterruptedException.class, failure.get());
        assertTrue(interruptedAfterCatch.get());
        assertEquals(List.of("old.jar"), entryNames(fixture.mods()));
        assertArrayEquals(OLD_CONTENT,
                Files.readAllBytes(fixture.mods().resolve("old.jar")));
        assertTrue(stagingDirectories(fixture.mods()).isEmpty());
        assertDirectoryLockFree(fixture.mods());
    }

    @Test
    void s29TokenCancelWhileWaitingForPrecheckLockMakesNoHttpRequest() throws Exception {
        Fixture fixture = noneFixtureWithMod("s29", "old.jar", OLD_CONTENT);
        try (ControlledServer server = new ControlledServer(NEW_CONTENT, "/new.jar")) {
            ModDirectoryLock held = ModDirectoryLock.acquire(fixture.mods());
            ExecutorService workers = Executors.newSingleThreadExecutor();
            try {
                try (CAMLBackend backend = new CAMLBackend(
                        new BackendConfig(fixture.data(), fixture.game()))) {
                    ModFile latest = latestFile(server, "new.jar", NEW_CONTENT);
                    DownloadCancellationToken token = new DownloadCancellationToken();
                    Future<ModDownloadResult> update = workers.submit(() ->
                            backend.instances().updateInstanceMod(
                                    fixture.game(), "A", "old.jar", latest,
                                    VersionIsolationMode.NONE, DownloadListener.NONE, token));
                    assertTrue(awaitLockReferenceCount(
                            fixture.mods(), 2, 5, TimeUnit.SECONDS),
                            "更新必须在预检目录锁处等待");
                    assertInstanceLockHeldByAnotherThread(fixture.game(), "A");
                    assertEquals(0, server.requests.get());
                    assertFalse(update.isDone());

                    token.cancel();
                    ExecutionException failure = assertThrows(
                            ExecutionException.class,
                            () -> update.get(5, TimeUnit.SECONDS));
                    assertInstanceOf(InterruptedException.class, failure.getCause());
                    assertEquals(0, server.requests.get());
                    assertEquals(List.of("old.jar"), entryNames(fixture.mods()));
                    assertArrayEquals(OLD_CONTENT,
                            Files.readAllBytes(fixture.mods().resolve("old.jar")));
                    assertFalse(Files.exists(fixture.mods().resolve("new.jar")));
                    assertTrue(stagingDirectories(fixture.mods()).isEmpty());
                }
            } finally {
                held.close();
                shutdown(workers);
                server.releaseResponse.countDown();
            }
        }
        assertDirectoryLockFree(fixture.mods());
    }

    @Test
    void s30PersistFailureRollsBackAndLaterToggleAndUpdateSucceed() throws Exception {
        Fixture fixture = noneFixtureWithMod("s30", "old.jar", OLD_CONTENT);
        IOException rolledBack = assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        fixture.mods(), "old.jar", "new.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> Files.write(destination, NEW_CONTENT),
                        disabled -> {
                            throw new IOException("persist failure s30");
                        }));
        assertEquals("persist failure s30", rolledBack.getMessage());
        assertEquals(List.of("old.jar"), entryNames(fixture.mods()));
        assertArrayEquals(OLD_CONTENT,
                Files.readAllBytes(fixture.mods().resolve("old.jar")));
        assertFalse(Files.exists(fixture.mods().resolve("new.jar")));
        assertNoUpdateStaging(fixture.mods());

        try (ControlledServer server = new ControlledServer(NEW_CONTENT, "/new.jar")) {
            server.releaseResponse.countDown();
            ModFile latest = latestFile(server, "new.jar", NEW_CONTENT);
            try (CAMLBackend backend = new CAMLBackend(
                    new BackendConfig(fixture.data(), fixture.game()))) {
                backend.instances().setModDisabled(
                        fixture.game(), "A", "old.jar", true,
                        VersionIsolationMode.NONE);
                assertTrue(Files.exists(fixture.mods().resolve("old.jar.disabled")));
                assertFalse(Files.exists(fixture.mods().resolve("old.jar")));

                backend.instances().updateInstanceMod(
                        fixture.game(), "A", "old.jar", latest,
                        VersionIsolationMode.NONE, DownloadListener.NONE,
                        new DownloadCancellationToken());
                assertTrue(server.awaitCompleted(1, 10, TimeUnit.SECONDS));
                assertNull(server.handlerFailure.get());
                assertEquals(List.of("new.jar.disabled"), entryNames(fixture.mods()));
                assertArrayEquals(NEW_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("new.jar.disabled")));
                assertEquals("DISABLED", explicitState(
                        fixture.data(), fixture.mods(), "new.jar"));
                assertSharedScans(backend, fixture, "new.jar", false);
            }
        }
    }

    @Test
    void s31IncompleteRollbackKeepsRecoveryStaging() throws Exception {
        Fixture fixture = noneFixtureWithMod("s31", "old.jar", OLD_CONTENT);
        IOException failure = assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        fixture.mods(), "old.jar", "old.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> Files.write(destination, NEW_CONTENT),
                        disabled -> {
                            Path target = fixture.mods().resolve("old.jar");
                            assertArrayEquals(NEW_CONTENT, Files.readAllBytes(target));
                            Files.delete(target);
                            Files.createDirectory(target);
                            throw new IOException("persist failure s31");
                        }));
        assertTrue(failure.getSuppressed().length > 0);
        assertTrue(Files.isDirectory(fixture.mods().resolve("old.jar")));
        List<Path> staging = stagingDirectories(fixture.mods());
        assertEquals(1, staging.size());
        Path backup = staging.getFirst().resolve("backup").resolve("old.jar");
        assertTrue(Files.isRegularFile(backup));
        assertArrayEquals(OLD_CONTENT, Files.readAllBytes(backup));
    }

    @Test
    void s32UppercaseDisabledSuffixRestoredVerbatimOnRollback() throws Exception {
        Fixture fixture = noneFixtureWithMod("s32", "demo.jar.DISABLED", OLD_CONTENT);
        IOException failure = assertThrows(IOException.class, () ->
                executeToggleLocked(
                        fixture.game(), "A", "demo.jar", false,
                        VersionIsolationMode.NONE,
                        (mods, name, disabled) -> {
                            throw new IOException("persist failure s32");
                        }));
        assertEquals("persist failure s32", failure.getMessage());
        assertFalse(Files.exists(fixture.mods().resolve("demo.jar")));
        assertEquals(List.of("demo.jar.DISABLED"), entryNames(fixture.mods()));
        assertTrue(Files.isRegularFile(fixture.mods().resolve("demo.jar.DISABLED")));
        assertArrayEquals(OLD_CONTENT,
                Files.readAllBytes(fixture.mods().resolve("demo.jar.DISABLED")));
        assertNoUpdateStaging(fixture.mods());
    }

    @Test
    void s33RepeatedOperationsLeaveNoDirectoryLockRegistryLeak() throws Exception {
        Fixture fixture = noneFixtureWithMod("s33", "old.jar", OLD_CONTENT);
        int entriesBefore = lockEntryCount();
        try (ControlledServer server = new ControlledServer(NEW_CONTENT, "/new.jar")) {
            server.releaseResponse.countDown();
            ModFile latest = latestFile(server, "new.jar", NEW_CONTENT);
            try (CAMLBackend backend = new CAMLBackend(
                    new BackendConfig(fixture.data(), fixture.game()))) {
                backend.instances().updateInstanceMod(
                        fixture.game(), "A", "old.jar", latest,
                        VersionIsolationMode.NONE, DownloadListener.NONE,
                        new DownloadCancellationToken());
                assertTrue(server.awaitCompleted(1, 10, TimeUnit.SECONDS));

                assertThrows(IOException.class, () ->
                        backend.instances().updateInstanceMod(
                                fixture.game(), "A", "missing.jar", latest,
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                DownloadCancellationToken cancelled = new DownloadCancellationToken();
                cancelled.cancel();
                assertThrows(InterruptedException.class, () ->
                        backend.instances().updateInstanceMod(
                                fixture.game(), "A", "new.jar", latest,
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                cancelled));
                assertEquals(1, server.requests.get());

                IOException rollback = assertThrows(IOException.class, () ->
                        executeToggleLocked(
                                fixture.game(), "A", "new.jar", true,
                                VersionIsolationMode.NONE,
                                (mods, name, disabled) -> {
                                    throw new IOException("persist failure s33");
                                }));
                assertEquals("persist failure s33", rollback.getMessage());
                assertEquals(List.of("new.jar"), entryNames(fixture.mods()));
                assertArrayEquals(NEW_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("new.jar")));
                assertEquals("ENABLED", explicitState(
                        fixture.data(), fixture.mods(), "new.jar"));
                assertNoUpdateStaging(fixture.mods());
                assertDirectoryLockFree(fixture.mods());
            }
        }
        assertEquals(entriesBefore, lockEntryCount());
    }

    @Test
    void s34EquivalentGamePathThroughBackendUsesSameDirectoryLock() throws Exception {
        Fixture fixture = noneFixtureWithMod("s34", "old.jar", OLD_CONTENT);
        Path equivalentGame = Path.of(fixture.game().toString(), "branch", "..");
        try (CAMLBackend backend = new CAMLBackend(
                new BackendConfig(fixture.data(), fixture.game()))) {
            ModDirectoryLock held = ModDirectoryLock.acquire(fixture.mods());
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try {
                    backend.instances().setModDisabled(
                            equivalentGame, "A", "old.jar", true,
                            VersionIsolationMode.NONE);
                } catch (Throwable thrown) {
                    failure.set(thrown);
                }
            }, "s34-toggle");
            worker.start();
            try {
                assertTrue(awaitLockReferenceCount(
                        fixture.mods(), 2, 5, TimeUnit.SECONDS),
                        "等价游戏路径必须共享同一目录锁");
                assertInstanceLockHeldByAnotherThread(fixture.game(), "A");
                assertTrue(Files.exists(fixture.mods().resolve("old.jar")));
                assertFalse(Files.exists(fixture.mods().resolve("old.jar.disabled")));
            } finally {
                held.close();
                worker.join(5000);
                if (worker.isAlive()) {
                    worker.interrupt();
                }
            }
            assertFalse(worker.isAlive());
            assertNull(failure.get());
            assertEquals(List.of("old.jar.disabled"), entryNames(fixture.mods()));
            assertArrayEquals(OLD_CONTENT,
                    Files.readAllBytes(fixture.mods().resolve("old.jar.disabled")));
            assertEquals("DISABLED", explicitState(
                    fixture.data(), fixture.mods(), "old.jar"));
            assertDirectoryLockFree(fixture.mods());
        }
    }

    @Test
    void s35TwoIndependentBackendsShareDirectoryLock() throws Exception {
        Fixture fixture = noneFixtureWithMod("s35", "old.jar", OLD_CONTENT);
        try (CAMLBackend first = new CAMLBackend(
                new BackendConfig(fixture.data(), fixture.game()));
             CAMLBackend second = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            ModDirectoryLock held = ModDirectoryLock.acquire(fixture.mods());
            AtomicReference<Throwable> failureFirst = new AtomicReference<>();
            AtomicReference<Throwable> failureSecond = new AtomicReference<>();
            Thread firstWorker = new Thread(() -> {
                try {
                    first.instances().setModDisabled(
                            fixture.game(), "A", "old.jar", true,
                            VersionIsolationMode.NONE);
                } catch (Throwable thrown) {
                    failureFirst.set(thrown);
                }
            }, "s35-first");
            Thread secondWorker = new Thread(() -> {
                try {
                    second.instances().setModDisabled(
                            fixture.game(), "B", "old.jar", true,
                            VersionIsolationMode.NONE);
                } catch (Throwable thrown) {
                    failureSecond.set(thrown);
                }
            }, "s35-second");
            firstWorker.start();
            secondWorker.start();
            try {
                assertTrue(awaitLockReferenceCount(
                        fixture.mods(), 3, 5, TimeUnit.SECONDS),
                        "两个独立 Backend 必须共享同一目录锁");
                assertTrue(Files.exists(fixture.mods().resolve("old.jar")));
                assertFalse(Files.exists(fixture.mods().resolve("old.jar.disabled")));
            } finally {
                held.close();
                firstWorker.join(5000);
                secondWorker.join(5000);
                if (firstWorker.isAlive()) {
                    firstWorker.interrupt();
                }
                if (secondWorker.isAlive()) {
                    secondWorker.interrupt();
                }
            }
            assertFalse(firstWorker.isAlive());
            assertFalse(secondWorker.isAlive());
            assertNull(failureFirst.get());
            assertNull(failureSecond.get());
            assertEquals(List.of("old.jar.disabled"), entryNames(fixture.mods()));
            assertArrayEquals(OLD_CONTENT,
                    Files.readAllBytes(fixture.mods().resolve("old.jar.disabled")));
            assertEquals("DISABLED", explicitState(
                    fixture.data(), fixture.mods(), "old.jar"));
            assertModStates(first, fixture, Map.of("old.jar", false));
            assertDirectoryLockFree(fixture.mods());
        }
    }

    @Test
    void s36InspectDuringUpdateSeesOnlyOldModAndDoesNotBlockDownload() throws Exception {
        Fixture fixture = noneFixtureWithMod("s36", "old.jar", OLD_CONTENT);
        try (ControlledServer server = new ControlledServer(NEW_CONTENT, "/new.jar")) {
            ModFile latest = latestFile(server, "new.jar", NEW_CONTENT);
            ExecutorService updateWorker = Executors.newSingleThreadExecutor();
            ExecutorService inspectWorker = Executors.newSingleThreadExecutor();
            try (CAMLBackend backend = new CAMLBackend(
                    new BackendConfig(fixture.data(), fixture.game()))) {
                Future<ModDownloadResult> updateFuture = updateWorker.submit(() ->
                        backend.instances().updateInstanceMod(
                                fixture.game(), "A", "old.jar", latest,
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(server.requestArrived.await(10, TimeUnit.SECONDS));
                assertFalse(updateFuture.isDone());
                assertEquals(1, stagingDirectories(fixture.mods()).size());
                assertEquals(0, lockReferenceCount(fixture.mods()),
                        "更新网络阶段不得持有目录锁");

                InstanceDetails details = inspectWorker.submit(() ->
                        backend.instances().inspectInstance(fixture.game(), "A"))
                        .get(5, TimeUnit.SECONDS);
                assertEquals(fixture.mods(), details.modsDirectory());
                assertEquals(List.of("old.jar"),
                        details.mods().stream().map(InstanceMod::fileName).toList());
                assertTrue(details.mods().getFirst().enabled());
                assertTrue(entryNames(fixture.mods()).stream()
                        .anyMatch(name -> name.startsWith(".caml-mod-update-")),
                        "原始目录应可见更新 staging，但扫描结果不得将其当作 Mod");

                server.releaseResponse.countDown();
                ModDownloadResult result = assertUpdateSuccess(updateFuture);
                assertEquals(fixture.mods().resolve("new.jar"), result.path());
                assertTrue(server.awaitCompleted(1, 10, TimeUnit.SECONDS));
                assertNull(server.handlerFailure.get());
                assertEquals(List.of("new.jar"), entryNames(fixture.mods()));
                assertArrayEquals(NEW_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("new.jar")));
                assertNoUpdateStaging(fixture.mods());
                assertDirectoryLockFree(fixture.mods());
            } finally {
                server.releaseResponse.countDown();
                shutdown(updateWorker);
                shutdown(inspectWorker);
            }
        }
    }

    private void runT15cConflict(String name, boolean retryAfterRejection) throws Exception {
        Fixture fixture = fixture(name);
        try (ControlledServer server = new ControlledServer(NEW_CONTENT, "/new.jar")) {
            ExecutorService workers = Executors.newFixedThreadPool(2);
            try {
                ModFile latest = latestFile(server, "new.jar", NEW_CONTENT);
                try (CAMLBackend backend = new CAMLBackend(
                        new BackendConfig(fixture.data(), fixture.game()))) {
                    SettingsService settings = new SettingsService(fixture.data());
                    assertInitialSharedState(backend, fixture, settings);

                    DownloadCancellationToken token = new DownloadCancellationToken();
                    Future<ModDownloadResult> updateFuture = workers.submit(() ->
                            backend.instances().updateInstanceMod(
                                    fixture.game(), "A", "old.jar", latest,
                                    VersionIsolationMode.NONE, DownloadListener.NONE, token));
                    assertTrue(server.requestArrived.await(10, TimeUnit.SECONDS),
                            "A 必须已经发起 HTTP 请求");

                    Future<?> enableFuture = workers.submit(() -> {
                        backend.instances().setModDisabled(
                                fixture.game(), "B", "old.jar", false,
                                VersionIsolationMode.NONE);
                        return null;
                    });
                    enableFuture.get(10, TimeUnit.SECONDS);
                    assertFalse(updateFuture.isDone(),
                            "B 必须在 A 的 HTTP 响应释放前完成，A 仍应停留在下载阶段");
                    assertArrayEquals(OLD_CONTENT,
                            Files.readAllBytes(fixture.mods().resolve("old.jar")));
                    assertFalse(Files.exists(fixture.mods().resolve("old.jar.disabled")));
                    assertEquals("ENABLED", explicitState(
                            fixture.data(), fixture.mods(), "old.jar"));
                    assertDirectoryLockFree(fixture.mods());

                    server.releaseResponse.countDown();
                    IOException updateFailure = assertUpdateFailure(updateFuture);
                    assertTrue(updateFailure.getMessage() != null
                            && !updateFailure.getMessage().isBlank());
                    assertTrue(server.awaitCompleted(1, 10, TimeUnit.SECONDS));
                    assertNull(server.handlerFailure.get());

                    assertArrayEquals(OLD_CONTENT,
                            Files.readAllBytes(fixture.mods().resolve("old.jar")));
                    assertFalse(Files.exists(fixture.mods().resolve("old.jar.disabled")));
                    assertFalse(Files.exists(fixture.mods().resolve("new.jar")));
                    assertFalse(Files.exists(fixture.mods().resolve("new.jar.disabled")));
                    assertEquals("ENABLED", explicitState(
                            fixture.data(), fixture.mods(), "old.jar"));
                    assertNull(explicitState(fixture.data(), fixture.mods(), "new.jar"));
                    assertEquals(List.of("old.jar"), entryNames(fixture.mods()));
                    assertEquals(1, server.requests.get());
                    assertSharedScans(backend, fixture, "old.jar", true);
                    assertNoUpdateStaging(fixture.mods());
                    assertDirectoryLockFree(fixture.mods());

                    if (retryAfterRejection) {
                        backend.instances().updateInstanceMod(
                                fixture.game(), "A", "old.jar", latest,
                                VersionIsolationMode.NONE, DownloadListener.NONE, token);
                        assertTrue(server.awaitCompleted(2, 10, TimeUnit.SECONDS));
                        assertNull(server.handlerFailure.get());
                        assertFalse(Files.exists(fixture.mods().resolve("old.jar")));
                        assertFalse(Files.exists(fixture.mods().resolve("old.jar.disabled")));
                        assertArrayEquals(NEW_CONTENT,
                                Files.readAllBytes(fixture.mods().resolve("new.jar")));
                        assertFalse(Files.exists(fixture.mods().resolve("new.jar.disabled")));
                        assertEquals("ENABLED", explicitState(
                                fixture.data(), fixture.mods(), "new.jar"));
                        assertNull(explicitState(fixture.data(), fixture.mods(), "old.jar"));
                        assertEquals(List.of("new.jar"), entryNames(fixture.mods()));
                        assertEquals(2, server.requests.get());
                        assertSharedScans(backend, fixture, "new.jar", true);
                        assertNoUpdateStaging(fixture.mods());
                        assertDirectoryLockFree(fixture.mods());
                    }
                }

                try (CAMLBackend restarted = new CAMLBackend(
                        new BackendConfig(fixture.data(), fixture.game()))) {
                    if (retryAfterRejection) {
                        assertSharedScans(restarted, fixture, "new.jar", true);
                        assertArrayEquals(NEW_CONTENT,
                                Files.readAllBytes(fixture.mods().resolve("new.jar")));
                        assertEquals("ENABLED", explicitState(
                                fixture.data(), fixture.mods(), "new.jar"));
                    } else {
                        assertSharedScans(restarted, fixture, "old.jar", true);
                        assertArrayEquals(OLD_CONTENT,
                                Files.readAllBytes(fixture.mods().resolve("old.jar")));
                        assertEquals("ENABLED", explicitState(
                                fixture.data(), fixture.mods(), "old.jar"));
                    }
                }
            } finally {
                server.releaseResponse.countDown();
                shutdown(workers);
            }
        }
    }

    private void runSameSourceRace(String name, boolean updateAFirst) throws Exception {
        byte[] contentA = utf8("new-a");
        byte[] contentB = utf8("new-b");
        Fixture fixture = noneFixture(name, Map.of("old.jar", OLD_CONTENT));
        try (ControlledServer serverA = new ControlledServer(contentA, "/a-new.jar");
             ControlledServer serverB = new ControlledServer(contentB, "/b-new.jar")) {
            ModFile latestA = latestFile(serverA, "a-new.jar", contentA);
            ModFile latestB = latestFile(serverB, "b-new.jar", contentB);
            ExecutorService workers = Executors.newFixedThreadPool(2);
            try (CAMLBackend backend = new CAMLBackend(
                    new BackendConfig(fixture.data(), fixture.game()))) {
                Future<ModDownloadResult> futureA = workers.submit(() ->
                        backend.instances().updateInstanceMod(
                                fixture.game(), "A", "old.jar", latestA,
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(serverA.requestArrived.await(10, TimeUnit.SECONDS));
                Future<ModDownloadResult> futureB = workers.submit(() ->
                        backend.instances().updateInstanceMod(
                                fixture.game(), "B", "old.jar", latestB,
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(serverB.requestArrived.await(10, TimeUnit.SECONDS));
                assertDirectoryLockFree(fixture.mods());

                Future<ModDownloadResult> winner = updateAFirst ? futureA : futureB;
                Future<ModDownloadResult> loser = updateAFirst ? futureB : futureA;
                ControlledServer winnerServer = updateAFirst ? serverA : serverB;
                ControlledServer loserServer = updateAFirst ? serverB : serverA;
                winnerServer.releaseResponse.countDown();
                ModDownloadResult winnerResult = assertUpdateSuccess(winner);
                assertTrue(winnerServer.awaitCompleted(1, 10, TimeUnit.SECONDS));
                loserServer.releaseResponse.countDown();
                assertUpdateFailure(loser);
                assertTrue(loserServer.awaitCompleted(1, 10, TimeUnit.SECONDS));
                assertNull(serverA.handlerFailure.get());
                assertNull(serverB.handlerFailure.get());

                String winnerName = updateAFirst ? "a-new.jar" : "b-new.jar";
                String loserName = updateAFirst ? "b-new.jar" : "a-new.jar";
                byte[] winnerContent = updateAFirst ? contentA : contentB;
                assertEquals(fixture.mods().resolve(winnerName), winnerResult.path());
                assertEquals(winnerName, winnerResult.file().fileName());
                assertEquals(List.of(winnerName), entryNames(fixture.mods()));
                assertArrayEquals(winnerContent,
                        Files.readAllBytes(fixture.mods().resolve(winnerName)));
                assertEquals("ENABLED", explicitState(
                        fixture.data(), fixture.mods(), winnerName));
                assertNull(explicitState(fixture.data(), fixture.mods(), loserName));
                assertNull(explicitState(fixture.data(), fixture.mods(), "old.jar"));
                assertSharedScans(backend, fixture, winnerName, true);
                assertNoUpdateStaging(fixture.mods());
            } finally {
                serverA.releaseResponse.countDown();
                serverB.releaseResponse.countDown();
                shutdown(workers);
            }
        }
    }

    private void runSameTargetRace(String name, boolean updateAFirst) throws Exception {
        byte[] contentA = utf8("new-a");
        byte[] contentB = utf8("new-b");
        Fixture fixture = noneFixture(name, files(
                "a.jar", OLD_CONTENT,
                "b.jar", OTHER_CONTENT));
        try (ControlledServer serverA = new ControlledServer(contentA, "/a-new.jar");
             ControlledServer serverB = new ControlledServer(contentB, "/b-new.jar")) {
            ModFile latestA = latestFile(serverA, "target.jar", contentA);
            ModFile latestB = latestFile(serverB, "target.jar", contentB);
            ExecutorService workers = Executors.newFixedThreadPool(2);
            try (CAMLBackend backend = new CAMLBackend(
                    new BackendConfig(fixture.data(), fixture.game()))) {
                Future<ModDownloadResult> futureA = workers.submit(() ->
                        backend.instances().updateInstanceMod(
                                fixture.game(), "A", "a.jar", latestA,
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(serverA.requestArrived.await(10, TimeUnit.SECONDS));
                Future<ModDownloadResult> futureB = workers.submit(() ->
                        backend.instances().updateInstanceMod(
                                fixture.game(), "B", "b.jar", latestB,
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(serverB.requestArrived.await(10, TimeUnit.SECONDS));
                assertDirectoryLockFree(fixture.mods());

                Future<ModDownloadResult> winner = updateAFirst ? futureA : futureB;
                Future<ModDownloadResult> loser = updateAFirst ? futureB : futureA;
                ControlledServer winnerServer = updateAFirst ? serverA : serverB;
                ControlledServer loserServer = updateAFirst ? serverB : serverA;
                winnerServer.releaseResponse.countDown();
                ModDownloadResult winnerResult = assertUpdateSuccess(winner);
                assertTrue(winnerServer.awaitCompleted(1, 10, TimeUnit.SECONDS));
                loserServer.releaseResponse.countDown();
                assertUpdateFailure(loser);
                assertTrue(loserServer.awaitCompleted(1, 10, TimeUnit.SECONDS));
                assertNull(serverA.handlerFailure.get());
                assertNull(serverB.handlerFailure.get());

                String winnerSource = updateAFirst ? "a.jar" : "b.jar";
                String loserSource = updateAFirst ? "b.jar" : "a.jar";
                byte[] loserSourceContent = updateAFirst ? OTHER_CONTENT : OLD_CONTENT;
                byte[] winnerContent = updateAFirst ? contentA : contentB;
                assertEquals(fixture.mods().resolve("target.jar"), winnerResult.path());
                assertEquals("target.jar", winnerResult.file().fileName());
                assertEquals(List.of(loserSource, "target.jar"),
                        entryNames(fixture.mods()));
                assertArrayEquals(loserSourceContent,
                        Files.readAllBytes(fixture.mods().resolve(loserSource)));
                assertFalse(Files.exists(fixture.mods().resolve(winnerSource)));
                assertArrayEquals(winnerContent,
                        Files.readAllBytes(fixture.mods().resolve("target.jar")));
                assertEquals("ENABLED", explicitState(
                        fixture.data(), fixture.mods(), "target.jar"));
                assertNull(explicitState(fixture.data(), fixture.mods(), "a.jar"));
                assertNull(explicitState(fixture.data(), fixture.mods(), "b.jar"));
                Map<String, Boolean> expected = new TreeMap<>();
                expected.put(loserSource, true);
                expected.put("target.jar", true);
                assertModStates(backend, fixture, expected);
                assertNoUpdateStaging(fixture.mods());
            } finally {
                serverA.releaseResponse.countDown();
                serverB.releaseResponse.countDown();
                shutdown(workers);
            }
        }
    }

    private Base base(String name, VersionIsolationMode mode) throws IOException {
        Path base = root.resolve(name);
        Path game = Files.createDirectories(base.resolve("game"));
        Path data = Files.createDirectories(base.resolve("data"));
        for (String instance : List.of("A", "B")) {
            Path version = Files.createDirectories(
                    game.resolve("versions").resolve(instance));
            Files.writeString(version.resolve(instance + ".json"), "{}",
                    StandardCharsets.UTF_8);
        }
        new SettingsService(data).setVersionIsolationMode(mode);
        return new Base(game, data);
    }

    private Fixture noneFixture(String name, Map<String, byte[]> files) throws IOException {
        Base base = base(name, VersionIsolationMode.NONE);
        Path mods = Files.createDirectories(base.game().resolve("mods"));
        writeFiles(mods, files);
        return new Fixture(base.game(), base.data(), mods);
    }

    private Fixture noneFixtureWithMod(String name, String fileName, byte[] content)
            throws IOException {
        return noneFixture(name, Map.of(fileName, content));
    }

    private Fixture fixture(String name) throws IOException {
        Fixture fixture = noneFixtureWithMod(name, "old.jar", OLD_CONTENT);
        new SettingsService(fixture.data()).setModDisabledForDirectory(
                fixture.mods(), "old.jar", true);
        return fixture;
    }

    private static Path createFullInstance(Path game, String instance,
                                           Map<String, byte[]> files) throws IOException {
        Path version = Files.createDirectories(
                game.resolve("versions").resolve(instance));
        Files.writeString(version.resolve(instance + ".json"), "{}",
                StandardCharsets.UTF_8);
        Path mods = Files.createDirectories(version.resolve("mods"));
        writeFiles(mods, files);
        return mods;
    }

    private static void writeFiles(Path directory, Map<String, byte[]> files) throws IOException {
        for (Map.Entry<String, byte[]> entry : files.entrySet()) {
            Path target = directory.resolve(entry.getKey());
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            Files.write(target, entry.getValue());
        }
    }

    private static Map<String, byte[]> files(String firstKey, byte[] firstValue,
                                             Object... remaining) {
        Map<String, byte[]> result = new LinkedHashMap<>();
        result.put(firstKey, firstValue);
        for (int index = 0; index < remaining.length; index += 2) {
            result.put((String) remaining[index], (byte[]) remaining[index + 1]);
        }
        return result;
    }

    private static ModDownloadResult assertUpdateSuccess(Future<ModDownloadResult> future)
            throws Exception {
        ModDownloadResult result = future.get(10, TimeUnit.SECONDS);
        assertTrue(result != null);
        return result;
    }

    private static IOException assertUpdateFailure(Future<ModDownloadResult> future)
            throws Exception {
        ExecutionException failure = assertThrows(
                ExecutionException.class, () -> future.get(10, TimeUnit.SECONDS));
        assertInstanceOf(IOException.class, failure.getCause());
        return (IOException) failure.getCause();
    }

    private static void assertDirectoryLockFree(Path modsDirectory) throws Exception {
        try (ModDirectoryLock ignored = ModDirectoryLock.acquire(
                modsDirectory, Duration.ZERO)) {
            // 能够立即获取说明当前没有持有者。
        }
    }

    private static void assertModStates(CAMLBackend backend, Fixture fixture,
                                        Map<String, Boolean> expected) throws IOException {
        for (String instance : List.of("A", "B")) {
            InstanceDetails details = backend.instances().inspectInstance(
                    fixture.game(), instance);
            assertEquals(fixture.mods(), details.modsDirectory());
            Map<String, Boolean> actual = new TreeMap<>();
            for (InstanceMod mod : details.mods()) {
                actual.put(mod.fileName(), mod.enabled());
            }
            assertEquals(new TreeMap<>(expected), actual, "instance=" + instance);
        }
    }

    private static void assertInstanceLockHeldByAnotherThread(Path game, String instance)
            throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() - deadline < 0) {
            try (InstanceInstallLock ignored = InstanceInstallLock.acquire(
                    game, instance, Duration.ofMillis(100))) {
                // 目标线程尚未持有实例锁，短暂释放后重试。
            } catch (InstallationLockTimeoutException expected) {
                return;
            }
            Thread.onSpinWait();
        }
        throw new AssertionError("实例锁未被目标线程持有: " + instance);
    }

    private static int lockReferenceCount(Path modsDirectory) {
        try {
            Method method = ModDirectoryLock.class.getDeclaredMethod(
                    "referenceCount", Path.class);
            method.setAccessible(true);
            return (Integer) method.invoke(null, modsDirectory);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("无法查询 ModDirectoryLock 引用计数", failure);
        }
    }

    private static int lockEntryCount() {
        try {
            Method method = ModDirectoryLock.class.getDeclaredMethod("entryCount");
            method.setAccessible(true);
            return (Integer) method.invoke(null);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("无法查询 ModDirectoryLock 登记数量", failure);
        }
    }

    private static boolean awaitLockReferenceCount(Path modsDirectory, int expected,
                                                   long timeout, TimeUnit unit) {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (lockReferenceCount(modsDirectory) < expected) {
            if (System.nanoTime() - deadline >= 0) {
                return false;
            }
            Thread.onSpinWait();
        }
        return true;
    }

    private static void executeToggleLocked(
            Path game,
            String instance,
            String baseFileName,
            boolean disabled,
            VersionIsolationMode isolationMode,
            ModToggleTransaction.PersistState persistState
    ) throws IOException, InterruptedException {
        try (InstanceInstallLock ignored = InstanceInstallLock.acquire(game, instance)) {
            ModToggleTransaction.execute(
                    game, instance, baseFileName, disabled, isolationMode, persistState);
        }
    }

    private static List<Path> stagingDirectories(Path modsDirectory) throws IOException {
        try (Stream<Path> entries = Files.list(modsDirectory)) {
            return entries
                    .filter(Files::isDirectory)
                    .filter(path -> path.getFileName().toString()
                            .startsWith(".caml-mod-update-"))
                    .sorted()
                    .toList();
        }
    }

    private static byte[] corruptSnapshot(Path data) throws IOException {
        Path settingsFile = data.resolve("settings.properties");
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(settingsFile)) {
            properties.load(input);
        }
        properties.setProperty(SNAPSHOT_KEY, "{broken");
        try (OutputStream output = Files.newOutputStream(settingsFile)) {
            properties.store(output, "corrupted");
        }
        return Files.readAllBytes(settingsFile);
    }

    private static void restoreSettings(Path data, byte[] originalBytes) throws IOException {
        Files.write(data.resolve("settings.properties"), originalBytes);
    }

    private static void awaitPersistRelease(CountDownLatch release) throws IOException {
        try {
            if (!release.await(10, TimeUnit.SECONDS)) {
                throw new IOException("等待释放持久化回调超时");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("等待释放持久化回调被中断", e);
        }
    }

    private static void awaitThreadTermination(Thread thread, String name)
            throws InterruptedException {
        thread.join(TimeUnit.SECONDS.toMillis(10));
        if (thread.isAlive()) {
            thread.interrupt();
            thread.join(TimeUnit.SECONDS.toMillis(5));
        }
        assertFalse(thread.isAlive(), name + " 线程未在超时内退出");
    }

    private static String s21IntermediateState(Path modsDirectory) throws IOException {
        Path enabled = modsDirectory.resolve("demo.jar");
        Path disabled = modsDirectory.resolve("demo.jar.disabled");
        Path other = modsDirectory.resolve("other.jar");
        if (Files.exists(disabled)) {
            return "demo.jar.disabled 存在";
        }
        if (!Files.isRegularFile(enabled)) {
            return "demo.jar 不存在";
        }
        if (!Arrays.equals(OLD_CONTENT, Files.readAllBytes(enabled))) {
            return "demo.jar 内容发生变化";
        }
        if (!Files.isRegularFile(other)) {
            return "other.jar 不存在";
        }
        if (!Arrays.equals(OTHER_CONTENT, Files.readAllBytes(other))) {
            return "other.jar 内容发生变化";
        }
        return null;
    }

    private static void shutdown(ExecutorService executor) throws InterruptedException {
        executor.shutdownNow();
        assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS),
                "测试执行器未在超时内结束");
    }

    private void runConcurrently(ThrowingRunnable first, ThrowingRunnable second)
            throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CyclicBarrier barrier = new CyclicBarrier(2);
        try {
            Future<Void> firstFuture = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                first.run();
                return null;
            });
            Future<Void> secondFuture = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                second.run();
                return null;
            });
            firstFuture.get(20, TimeUnit.SECONDS);
            secondFuture.get(20, TimeUnit.SECONDS);
        } finally {
            shutdown(executor);
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static void assertInitialSharedState(CAMLBackend backend, Fixture fixture,
                                                 SettingsService settings) throws IOException {
        InstanceDetails a = backend.instances().inspectInstance(fixture.game(), "A");
        InstanceDetails b = backend.instances().inspectInstance(fixture.game(), "B");
        assertEquals(fixture.mods(), a.modsDirectory());
        assertEquals(fixture.mods(), b.modsDirectory());
        assertTrue(settings.configuredDisabledModsForDirectory(
                fixture.game(), "A", fixture.mods()).contains("old.jar"));
        InstanceMod mod = singleMod(a);
        assertEquals("old.jar", mod.fileName());
        assertFalse(mod.enabled());
        assertArrayEquals(OLD_CONTENT, Files.readAllBytes(fixture.mods().resolve("old.jar")));
        assertFalse(Files.exists(fixture.mods().resolve("old.jar.disabled")));
    }

    private static void assertSharedScans(CAMLBackend backend, Fixture fixture,
                                          String expectedFile, boolean enabled) throws IOException {
        for (String instance : List.of("A", "B")) {
            InstanceDetails details = backend.instances().inspectInstance(
                    fixture.game(), instance);
            assertEquals(fixture.mods(), details.modsDirectory());
            InstanceMod mod = singleMod(details);
            assertEquals(expectedFile, mod.fileName());
            assertEquals(enabled, mod.enabled());
        }
    }

    private static InstanceMod singleMod(InstanceDetails details) {
        assertEquals(1, details.mods().size(), "必须恰好扫描到一个 Mod");
        return details.mods().getFirst();
    }

    private static ModFile latestFile(ControlledServer server, String fileName, byte[] content) {
        return new ModFile(
                ModSource.MODRINTH,
                "project",
                "version",
                "New",
                "2.0",
                fileName,
                List.of(URI.create("http://127.0.0.1:" + server.port() + server.path())),
                HashVerifier.sha1(content),
                null,
                content.length,
                List.of("1.21.4"),
                List.of("fabric"),
                List.of(),
                "",
                1);
    }

    private static String explicitState(Path data, Path modsDirectory, String baseFileName)
            throws IOException {
        Properties properties = new Properties();
        Path settingsFile = data.resolve("settings.properties");
        if (!Files.exists(settingsFile)) {
            return null;
        }
        try (InputStream input = Files.newInputStream(settingsFile)) {
            properties.load(input);
        }
        String raw = properties.getProperty(SNAPSHOT_KEY);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
        JsonArray entries = root.getAsJsonArray("entries");
        String normalizedMods = modsDirectory.toAbsolutePath().normalize().toString();
        for (JsonElement element : entries) {
            JsonObject entry = element.getAsJsonObject();
            if (normalizedMods.equals(entry.get("modsDirectory").getAsString())
                    && baseFileName.equals(entry.get("baseFileName").getAsString())) {
                return entry.get("state").getAsString();
            }
        }
        return null;
    }

    private static List<String> entryNames(Path directory) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            return entries
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    private static void assertNoUpdateStaging(Path modsDirectory) throws IOException {
        for (String name : entryNames(modsDirectory)) {
            assertFalse(name.startsWith(".caml-mod-update-"),
                    "不得残留 Mod 更新 staging: " + name);
            assertFalse(name.startsWith(".caml-atomic-"),
                    "不得残留原子临时文件: " + name);
            assertFalse(name.startsWith(".caml-mod-toggle-"),
                    "不得残留启停事务凭据: " + name);
        }
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private record Fixture(Path game, Path data, Path mods) {
    }

    private record Base(Path game, Path data) {
    }

    private static final class ControlledServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newSingleThreadExecutor();
        private final String path;
        private final AtomicInteger requests = new AtomicInteger();
        private final AtomicInteger completedRequests = new AtomicInteger();
        private final CountDownLatch requestArrived = new CountDownLatch(1);
        private final CountDownLatch releaseResponse = new CountDownLatch(1);
        private final AtomicReference<Throwable> handlerFailure = new AtomicReference<>();
        private final Object completionMonitor = new Object();

        ControlledServer(byte[] body, String path) throws IOException {
            this.path = path;
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.server.setExecutor(executor);
            this.server.createContext(path, exchange -> {
                try {
                    requests.incrementAndGet();
                    requestArrived.countDown();
                    if (!releaseResponse.await(10, TimeUnit.SECONDS)) {
                        throw new IOException("等待释放 HTTP 响应超时");
                    }
                    exchange.sendResponseHeaders(200, body.length);
                    try (OutputStream output = exchange.getResponseBody()) {
                        output.write(body);
                    }
                    completedRequests.incrementAndGet();
                    synchronized (completionMonitor) {
                        completionMonitor.notifyAll();
                    }
                } catch (Throwable failure) {
                    handlerFailure.compareAndSet(null, failure);
                    synchronized (completionMonitor) {
                        completionMonitor.notifyAll();
                    }
                } finally {
                    exchange.close();
                }
            });
            this.server.start();
        }

        int port() {
            return server.getAddress().getPort();
        }

        String path() {
            return path;
        }

        boolean awaitCompleted(int count, long timeout, TimeUnit unit)
                throws InterruptedException {
            long deadline = System.nanoTime() + unit.toNanos(timeout);
            synchronized (completionMonitor) {
                while (completedRequests.get() < count && handlerFailure.get() == null) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) {
                        return false;
                    }
                    long millis = remaining / 1_000_000L;
                    int nanos = (int) (remaining % 1_000_000L);
                    completionMonitor.wait(millis, nanos);
                }
                if (completedRequests.get() < count) {
                    return false;
                }
                return handlerFailure.get() == null;
            }
        }

        @Override
        public void close() throws IOException {
            releaseResponse.countDown();
            server.stop(0);
            executor.shutdownNow();
            try {
                if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                    throw new IOException("HTTP 执行器未在超时内结束");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("等待 HTTP 执行器结束被中断", e);
            }
        }
    }
}
