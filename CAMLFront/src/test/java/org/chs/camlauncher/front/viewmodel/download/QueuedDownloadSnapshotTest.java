package org.chs.camlauncher.front.viewmodel.download;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.mod.model.ModContentType;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QueuedDownloadSnapshotTest {
    private static final String MANIFEST_PATH = "/mc/game/version_manifest_v2.json";
    private static final String CLIENT_PATH = "/test.jar";
    private static final String LIBRARY_PATH = "/libraries/com/example/lib/1.0/lib-1.0.jar";
    private static final String ASSET_INDEX_PATH = "/assets.json";

    @TempDir
    Path tempDirectory;

    private UiTextTestScope uiText;

    @BeforeAll
    static void startToolkit() throws Exception {
        FxTestSupport.ensureStarted();
    }

    @BeforeEach
    void initializeUiText() throws Exception {
        uiText = UiTextTestScope.initialize(tempDirectory.resolve("ui"));
    }

    @AfterEach
    void restoreUiText() {
        if (uiText != null) {
            uiText.close();
        }
    }

    @Test
    void queuedTasksKeepSourceAtSubmissionAndNewTaskUsesCurrentSource() throws Exception {
        Fixture fixture = fixture();
        byte[] pack = modpackZip();
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data"), tempDirectory.resolve("game")));
             TestServer server = new TestServer()) {
            backend.start();
            serveFixture(server, "/a", fixture);
            serveFixture(server, "/b", fixture);
            server.serve("/pack.zip", pack);
            server.start();
            backend.downloads().setDownloadSource(
                    DownloadSourceMode.CUSTOM, server.base() + "/a");

            FrontendServices services = new FrontendServices(backend);
            try {
                DownloadsViewModel viewModel = new DownloadsViewModel(services);
                LaunchSettings settings = new LaunchSettings(
                        2048, tempDirectory.resolve("game"), true, "old-vanilla",
                        JavaSelectionMode.AUTO, null, false, "");
                viewModel.bindLaunchSettings(settings);

                CountDownLatch blockerEntered = new CountDownLatch(1);
                CountDownLatch releaseBlocker = new CountDownLatch(1);
                services.runDownload("blocked-download", () -> {
                    blockerEntered.countDown();
                    if (!releaseBlocker.await(15, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting to release blocker");
                    }
                    return null;
                }, null, null);
                assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

                AtomicReference<DownloadTask> oldVersionTask = new AtomicReference<>();
                AtomicReference<DownloadTask> oldPackTask = new AtomicReference<>();
                CountDownLatch oldTasksDone = new CountDownLatch(2);
                onFxThread(() -> {
                    viewModel.startVersionInstallNow(vanillaRequest("old-vanilla"), task -> {
                        oldVersionTask.set(task);
                        task.addListener(() -> {
                            if (task.snapshot().finished() || task.snapshot().failed()
                                    || task.snapshot().cancelled()) {
                                oldTasksDone.countDown();
                            }
                        });
                    });
                    oldPackTask.set(viewModel.startContentInstall(
                            ModContentType.MODPACK,
                            modpackFile(server.base() + "/pack.zip", pack),
                            "old-pack",
                            result -> oldTasksDone.countDown(),
                            message -> oldTasksDone.countDown()));
                    return null;
                });
                assertNotNull(oldVersionTask.get());
                assertNotNull(oldPackTask.get());
                assertTrue(oldVersionTask.get().isQueued());
                assertTrue(oldVersionTask.get().isActive());
                assertFalse(oldVersionTask.get().isRunning());
                assertTrue(oldPackTask.get().isQueued());
                assertTrue(oldPackTask.get().isActive());
                assertFalse(oldPackTask.get().isRunning());

                backend.downloads().setDownloadSource(
                        DownloadSourceMode.CUSTOM, server.base() + "/b");
                releaseBlocker.countDown();
                assertTrue(oldTasksDone.await(30, TimeUnit.SECONDS),
                        "queued tasks did not finish: " + server.requests());

                assertTrue(oldVersionTask.get().snapshot().finished(),
                        oldVersionTask.get().snapshot().failureMessage());
                assertTrue(oldPackTask.get().snapshot().finished(),
                        oldPackTask.get().snapshot().failureMessage());

                List<String> requestsAfterOld = server.requests();
                assertTrue(requestsAfterOld.stream()
                                .allMatch(path -> path.startsWith("/a/") || "/pack.zip".equals(path)),
                        requestsAfterOld.toString());
                assertTrue(requestsAfterOld.contains("/a" + MANIFEST_PATH),
                        requestsAfterOld.toString());
                assertFalse(requestsAfterOld.stream().anyMatch(path -> path.startsWith("/b/")),
                        requestsAfterOld.toString());

                CountDownLatch newTaskDone = new CountDownLatch(1);
                AtomicReference<DownloadTask> newTask = new AtomicReference<>();
                onFxThread(() -> {
                    viewModel.startVersionInstallNow(vanillaRequest("new-vanilla"), task -> {
                        newTask.set(task);
                        task.addListener(() -> {
                            if (task.snapshot().finished() || task.snapshot().failed()
                                    || task.snapshot().cancelled()) {
                                newTaskDone.countDown();
                            }
                        });
                    });
                    return null;
                });
                assertTrue(newTaskDone.await(30, TimeUnit.SECONDS),
                        "new task did not finish: " + server.requests());
                assertTrue(newTask.get().snapshot().finished(),
                        newTask.get().snapshot().failureMessage());

                List<String> allRequests = server.requests();
                List<String> newRequests = allRequests.subList(
                        requestsAfterOld.size(), allRequests.size());
                assertFalse(newRequests.isEmpty());
                assertTrue(newRequests.stream().allMatch(path -> path.startsWith("/b/")),
                        newRequests.toString());
                assertTrue(newRequests.contains("/b" + MANIFEST_PATH), newRequests.toString());
            } finally {
                services.shutdown();
            }
        }
    }

    @Test
    void queuedExplicitTargetKeepsDirectoryWhileNewTaskUsesCurrentSettings() throws Exception {
        byte[] firstBytes = "r7-queued-target-a".getBytes(StandardCharsets.UTF_8);
        byte[] secondBytes = "r7-queued-target-b".getBytes(StandardCharsets.UTF_8);
        Path gameA = Files.createDirectories(tempDirectory.resolve("r7-queued-game-a"));
        Path gameB = Files.createDirectories(tempDirectory.resolve("r7-queued-game-b"));
        try (TestServer server = new TestServer()) {
            server.serve("/frozen-a.jar", firstBytes);
            server.serve("/frozen-b.jar", secondBytes);
            server.start();
            CAMLBackend backend = new CAMLBackend(new BackendConfig(
                    tempDirectory.resolve("data-r7-queued"),
                    tempDirectory.resolve("backend-game-r7-queued")));
            backend.start();
            FrontendServices services = new FrontendServices(backend);
            try {
                DownloadsViewModel viewModel = new DownloadsViewModel(services);
                LaunchSettings settings = new LaunchSettings(
                        2048, gameA, false, "1.20.1",
                        JavaSelectionMode.AUTO, null, false, "");
                viewModel.bindLaunchSettings(settings);
                try (LaneBlocker blocker = LaneBlocker.block(services)) {
                    ContentInstallTarget targetA = new ContentInstallTarget(
                            gameA, "1.20.1", VersionIsolationMode.NONE);
                    ModFile firstFile = queuedModFile(
                            server.base() + "/frozen-a.jar", "frozen-a.jar", firstBytes);
                    CountDownLatch firstDone = new CountDownLatch(1);
                    AtomicReference<DownloadTask> firstTask = new AtomicReference<>();
                    AtomicReference<String> firstError = new AtomicReference<>();
                    onFxThread(() -> {
                        firstTask.set(viewModel.startContentInstallAtTarget(
                                ModContentType.MOD, firstFile, targetA,
                                result -> firstDone.countDown(),
                                message -> {
                                    firstError.set(message);
                                    firstDone.countDown();
                                }));
                        return null;
                    });
                    assertNotNull(firstTask.get());
                    assertTrue(firstTask.get().isQueued());

                    ModFile secondFile = queuedModFile(
                            server.base() + "/frozen-b.jar", "frozen-b.jar", secondBytes);
                    CountDownLatch secondDone = new CountDownLatch(1);
                    AtomicReference<DownloadTask> secondTask = new AtomicReference<>();
                    AtomicReference<String> secondError = new AtomicReference<>();
                    onFxThread(() -> {
                        settings.setGameDirectory(gameB);
                        settings.setFullVersionIsolation(true);
                        secondTask.set(viewModel.startContentInstall(
                                ModContentType.MOD, secondFile, "1.20.1",
                                result -> secondDone.countDown(),
                                message -> {
                                    secondError.set(message);
                                    secondDone.countDown();
                                }));
                        return null;
                    });
                    assertNotNull(secondTask.get());
                    assertTrue(secondTask.get().isQueued());

                    blocker.release();
                    assertTrue(firstDone.await(30, TimeUnit.SECONDS));
                    assertTrue(secondDone.await(30, TimeUnit.SECONDS));
                    onFxThread(() -> null);

                    assertTrue(firstTask.get().snapshot().finished(), firstError.get());
                    assertTrue(secondTask.get().snapshot().finished(), secondError.get());
                    Path firstInstalled = gameA.resolve("mods/frozen-a.jar");
                    assertTrue(Files.isRegularFile(firstInstalled));
                    assertEquals("r7-queued-target-a",
                            Files.readString(firstInstalled, StandardCharsets.UTF_8));
                    assertFalse(Files.exists(gameB.resolve("mods/frozen-a.jar")));

                    Path secondInstalled =
                            gameB.resolve("versions/1.20.1/mods/frozen-b.jar");
                    assertTrue(Files.isRegularFile(secondInstalled));
                    assertEquals("r7-queued-target-b",
                            Files.readString(secondInstalled, StandardCharsets.UTF_8));
                    assertFalse(Files.exists(gameA.resolve(
                            "versions/1.20.1/mods/frozen-b.jar")));
                }
            } finally {
                services.shutdown();
                backend.close();
            }
        }
    }

    @Test
    void cancelledQueuedTaskDoesNotRunStaleSuccessCallback() throws Exception {
        Fixture fixture = fixture();
        byte[] pack = modpackZip();
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-cancel"), tempDirectory.resolve("game-cancel")));
             TestServer server = new TestServer()) {
            backend.start();
            serveFixture(server, "/a", fixture);
            server.serve("/pack.zip", pack);
            server.start();
            backend.downloads().setDownloadSource(
                    DownloadSourceMode.CUSTOM, server.base() + "/a");
            FrontendServices services = new FrontendServices(backend);
            try {
                DownloadsViewModel viewModel = new DownloadsViewModel(services);
                LaunchSettings settings = new LaunchSettings(
                        2048, tempDirectory.resolve("game-cancel"), true, "cancelled-pack",
                        JavaSelectionMode.AUTO, null, false, "");
                viewModel.bindLaunchSettings(settings);

                CountDownLatch blockerEntered = new CountDownLatch(1);
                CountDownLatch releaseBlocker = new CountDownLatch(1);
                services.runDownload("blocked-download", () -> {
                    blockerEntered.countDown();
                    if (!releaseBlocker.await(15, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting to release blocker");
                    }
                    return null;
                }, null, null);
                assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

                List<String> callbacks = new CopyOnWriteArrayList<>();
                AtomicReference<DownloadTask> taskRef = new AtomicReference<>();
                onFxThread(() -> {
                    taskRef.set(viewModel.startContentInstall(
                            ModContentType.MODPACK,
                            modpackFile(server.base() + "/pack.zip", pack),
                            "cancelled-pack",
                            result -> callbacks.add("success"),
                            message -> callbacks.add("error:" + message)));
                    assertNotNull(taskRef.get());
                    assertTrue(taskRef.get().isQueued());
                    assertTrue(taskRef.get().isActive());
                    assertFalse(taskRef.get().isRunning());
                    assertTrue(taskRef.get().cancel());
                    return null;
                });

                CountDownLatch sentinel = new CountDownLatch(1);
                services.runDownload("sentinel", () -> {
                    sentinel.countDown();
                    return null;
                }, null, null);
                releaseBlocker.countDown();
                assertTrue(sentinel.await(15, TimeUnit.SECONDS));

                assertTrue(taskRef.get().snapshot().cancelled());
                assertFalse(taskRef.get().snapshot().finished());
                assertFalse(taskRef.get().isActive());
                assertTrue(taskRef.get().isTerminal());
                assertTrue(callbacks.isEmpty(), callbacks.toString());
                assertTrue(server.requests().isEmpty(), server.requests().toString());
            } finally {
                services.shutdown();
            }
        }
    }

    @Test
    void modpackSuccessSelectsNewInstanceWhenCurrentDirectoryStillMatches() throws Exception {
        Fixture fixture = fixture();
        byte[] pack = modpackZip();
        Path gameDirectory = tempDirectory.resolve("game-select-same");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv(server, fixture, gameDirectory, "selected-in-a",
                     "select-same", "/pack.zip", pack)) {
            AtomicReference<String> error = new AtomicReference<>();
            CountDownLatch completed = new CountDownLatch(1);
            DownloadTask task = startModpack(env.viewModel,
                    modpackFile(server.base() + "/pack.zip", pack), "new-pack",
                    completed, error);

            assertTrue(completed.await(30, TimeUnit.SECONDS),
                    () -> "整合包安装超时: " + task.snapshot());
            assertNull(error.get());
            assertEquals("new-pack", onFxThread(env.settings::selectedInstanceId));
            assertTrue(Files.isDirectory(gameDirectory.resolve("versions/new-pack")));
        }
    }

    @Test
    void modpackSuccessPreservesSelectionAfterDirectorySwitch() throws Exception {
        Fixture fixture = fixture();
        byte[] pack = modpackZip();
        Path gameDirectoryA = tempDirectory.resolve("game-select-switch-a");
        Path gameDirectoryB = tempDirectory.resolve("game-select-switch-b");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv(server, fixture, gameDirectoryA, "selected-in-a",
                     "select-switch", "/pack.zip", pack);
             LaneBlocker blocker = LaneBlocker.block(env.services)) {
            AtomicReference<String> error = new AtomicReference<>();
            CountDownLatch completed = new CountDownLatch(1);
            DownloadTask task = startModpack(env.viewModel,
                    modpackFile(server.base() + "/pack.zip", pack), "old-pack",
                    completed, error);
            onFxThread(() -> {
                env.settings.setGameDirectory(gameDirectoryB);
                env.settings.setSelectedInstanceId("selected-in-b");
                return null;
            });
            blocker.release();

            assertTrue(completed.await(30, TimeUnit.SECONDS),
                    () -> "整合包安装超时: " + task.snapshot());
            assertNull(error.get());
            assertEquals(gameDirectoryB, onFxThread(env.settings::gameDirectory));
            assertEquals("selected-in-b", onFxThread(env.settings::selectedInstanceId));
            assertTrue(Files.isDirectory(gameDirectoryA.resolve("versions/old-pack")));
            assertFalse(Files.exists(gameDirectoryB.resolve("versions/old-pack")));
        }
    }

    @Test
    void modpackSuccessDoesNotModifySelectionWhenCurrentDirectoryIsNull() throws Exception {
        Fixture fixture = fixture();
        byte[] pack = modpackZip();
        Path gameDirectory = tempDirectory.resolve("game-select-null");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv(server, fixture, gameDirectory, "selected-in-a",
                     "select-null", "/pack.zip", pack);
             LaneBlocker blocker = LaneBlocker.block(env.services)) {
            AtomicReference<String> error = new AtomicReference<>();
            CountDownLatch completed = new CountDownLatch(1);
            DownloadTask task = startModpack(env.viewModel,
                    modpackFile(server.base() + "/pack.zip", pack), "null-pack",
                    completed, error);
            onFxThread(() -> {
                env.settings.setGameDirectory(null);
                env.settings.setSelectedInstanceId("selected-before-null");
                return null;
            });
            blocker.release();

            assertTrue(completed.await(30, TimeUnit.SECONDS),
                    () -> "整合包安装超时: " + task.snapshot());
            assertNull(error.get());
            assertNull(onFxThread(env.settings::gameDirectory));
            assertEquals("selected-before-null",
                    onFxThread(env.settings::selectedInstanceId));
        }
    }

    @Test
    void modpackSuccessSelectsNewInstanceForNormalizedEquivalentDirectory() throws Exception {
        Fixture fixture = fixture();
        byte[] pack = modpackZip();
        Path gameDirectory = tempDirectory.resolve("game-select-normalized");
        Path equivalentDirectory = gameDirectory.resolve("nested").resolve("..");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv(server, fixture, gameDirectory, "selected-in-a",
                     "select-normalized", "/pack.zip", pack);
             LaneBlocker blocker = LaneBlocker.block(env.services)) {
            AtomicReference<String> error = new AtomicReference<>();
            CountDownLatch completed = new CountDownLatch(1);
            DownloadTask task = startModpack(env.viewModel,
                    modpackFile(server.base() + "/pack.zip", pack), "normalized-pack",
                    completed, error);
            onFxThread(() -> {
                env.settings.setGameDirectory(equivalentDirectory);
                env.settings.setSelectedInstanceId("selected-before-normalize");
                return null;
            });
            blocker.release();

            assertTrue(completed.await(30, TimeUnit.SECONDS),
                    () -> "整合包安装超时: " + task.snapshot());
            assertNull(error.get());
            assertEquals(equivalentDirectory, onFxThread(env.settings::gameDirectory));
            assertEquals("normalized-pack", onFxThread(env.settings::selectedInstanceId));
        }
    }

    @Test
    void modpackFailureDoesNotModifySelection() throws Exception {
        Fixture fixture = fixture();
        byte[] brokenPack = "not-a-modpack".getBytes(StandardCharsets.UTF_8);
        Path gameDirectory = tempDirectory.resolve("game-select-failure");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv(server, fixture, gameDirectory, "selected-in-a",
                     "select-failure", "/bad.zip", brokenPack)) {
            AtomicReference<String> error = new AtomicReference<>();
            CountDownLatch completed = new CountDownLatch(1);
            DownloadTask task = startModpack(env.viewModel,
                    modpackFile(server.base() + "/bad.zip", brokenPack), "broken-pack",
                    completed, error);

            assertTrue(completed.await(30, TimeUnit.SECONDS),
                    () -> "整合包安装超时: " + task.snapshot());
            assertNotNull(error.get());
            assertTrue(task.snapshot().failed());
            assertEquals("selected-in-a", onFxThread(env.settings::selectedInstanceId));
            assertFalse(Files.exists(gameDirectory.resolve("versions/broken-pack")));
        }
    }

    @Test
    void modpackCancellationDoesNotModifySelection() throws Exception {
        Fixture fixture = fixture();
        byte[] pack = modpackZip();
        Path gameDirectory = tempDirectory.resolve("game-select-cancel");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv(server, fixture, gameDirectory, "selected-in-a",
                     "select-cancel", "/pack.zip", pack);
             LaneBlocker blocker = LaneBlocker.block(env.services)) {
            AtomicReference<String> error = new AtomicReference<>();
            CountDownLatch completed = new CountDownLatch(1);
            DownloadTask task = startModpack(env.viewModel,
                    modpackFile(server.base() + "/pack.zip", pack), "cancelled-pack",
                    completed, error);
            assertTrue(onFxThread(task::cancel));
            blocker.release();

            assertTrue(task.snapshot().cancelled());
            assertNull(error.get());
            assertEquals(1, completed.getCount());
            assertEquals("selected-in-a", onFxThread(env.settings::selectedInstanceId));
            assertFalse(Files.exists(gameDirectory.resolve("versions/cancelled-pack")));
        }
    }

    private TestEnv openEnv(TestServer server, Fixture fixture, Path gameDirectory,
                            String selectedInstanceId, String dataName,
                            String downloadPath, byte[] downloadContent) throws Exception {
        serveFixture(server, "/a", fixture);
        server.serve(downloadPath, downloadContent);
        server.start();
        CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-" + dataName), gameDirectory));
        backend.start();
        backend.downloads().setDownloadSource(
                DownloadSourceMode.CUSTOM, server.base() + "/a");
        FrontendServices services = new FrontendServices(backend);
        DownloadsViewModel viewModel = new DownloadsViewModel(services);
        LaunchSettings settings = new LaunchSettings(
                2048, gameDirectory, true, selectedInstanceId,
                JavaSelectionMode.AUTO, null, false, "");
        viewModel.bindLaunchSettings(settings);
        return new TestEnv(backend, services, viewModel, settings);
    }

    private static DownloadTask startModpack(DownloadsViewModel viewModel, ModFile file,
                                             String instanceId, CountDownLatch completed,
                                             AtomicReference<String> error) throws Exception {
        AtomicReference<DownloadTask> task = new AtomicReference<>();
        onFxThread(() -> {
            task.set(viewModel.startContentInstall(ModContentType.MODPACK, file, instanceId,
                    result -> completed.countDown(),
                    message -> {
                        error.set(message);
                        completed.countDown();
                    }));
            return null;
        });
        assertNotNull(task.get());
        return task.get();
    }

    private InstallRequest vanillaRequest(String instanceId) {
        return new InstallRequest("1.21.5", InstanceId.of(instanceId),
                tempDirectory.resolve("game"), new LoaderSpec.Vanilla());
    }

    private static ModFile modpackFile(String downloadUrl, byte[] pack) {
        return new ModFile(
                ModSource.CURSEFORGE,
                "1",
                "1",
                "Test Pack",
                "1.0",
                "pack.zip",
                List.of(URI.create(downloadUrl)),
                sha1(pack),
                "",
                pack.length,
                List.of("1.21.5"),
                List.of(),
                List.of(),
                "2026-01-01T00:00:00Z",
                0);
    }

    private static ModFile queuedModFile(String downloadUrl, String fileName, byte[] content) {
        return new ModFile(
                ModSource.MODRINTH,
                "project",
                "version",
                "Test Mod",
                "1.0",
                fileName,
                List.of(URI.create(downloadUrl)),
                sha1(content),
                "",
                content.length,
                List.of("1.21.5"),
                List.of("fabric"),
                List.of(),
                "2026-01-01T00:00:00Z",
                0L);
    }

    private static byte[] modpackZip() throws IOException {
        byte[] manifest = """
                {
                  "manifestType": "minecraftModpack",
                  "name": "Test Pack",
                  "version": "1.0",
                  "minecraft": {"version": "1.21.5"},
                  "files": [],
                  "overrides": "overrides"
                }
                """.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write(manifest);
            zip.closeEntry();
        }
        return output.toByteArray();
    }

    private static void serveFixture(TestServer server, String prefix, Fixture fixture) {
        server.serve(prefix + MANIFEST_PATH, fixture.manifest());
        server.serve(prefix + "/version.json", fixture.versionJson());
        server.serve(prefix + CLIENT_PATH, fixture.client());
        server.serve(prefix + LIBRARY_PATH, fixture.library());
        server.serve(prefix + ASSET_INDEX_PATH, fixture.assetIndex());
        server.servePrefix(prefix + "/assets/", exchange -> respond(
                exchange, fixture.asset()));
    }

    private static Fixture fixture() {
        byte[] client = "client".getBytes(StandardCharsets.UTF_8);
        byte[] library = "library".getBytes(StandardCharsets.UTF_8);
        byte[] asset = "asset-1".getBytes(StandardCharsets.UTF_8);
        String assetIndexJson = "{\"objects\": {\"test/1\": {\"hash\": \"%s\", \"size\": %d}}}"
                .formatted(sha1(asset), asset.length);
        byte[] assetIndex = assetIndexJson.getBytes(StandardCharsets.UTF_8);
        String versionJson = """
                {
                  "id": "1.21.5",
                  "type": "release",
                  "mainClass": "net.minecraft.client.main.Main",
                  "downloads": {
                    "client": {
                      "sha1": "%s",
                      "size": %d,
                      "url": "https://piston-data.mojang.com/test.jar"
                    }
                  },
                  "assetIndex": {
                    "id": "5",
                    "sha1": "%s",
                    "size": %d,
                    "totalSize": %d,
                    "url": "https://piston-meta.mojang.com/assets.json"
                  },
                  "libraries": [{
                    "name": "com.example:lib:1.0",
                    "downloads": {
                      "artifact": {
                        "path": "com/example/lib/1.0/lib-1.0.jar",
                        "sha1": "%s",
                        "size": %d,
                        "url": "https://libraries.minecraft.net/com/example/lib/1.0/lib-1.0.jar"
                      }
                    }
                  }]
                }
                """.formatted(
                sha1(client), client.length,
                sha1(assetIndex), assetIndex.length, assetIndex.length,
                sha1(library), library.length);
        byte[] versionBytes = versionJson.getBytes(StandardCharsets.UTF_8);
        String manifestJson = """
                {
                  "latest": {"release": "1.21.5", "snapshot": "1.21.5"},
                  "versions": [{
                    "id": "1.21.5",
                    "type": "release",
                    "url": "https://piston-meta.mojang.com/version.json",
                    "time": "2026-01-01T00:00:00+00:00",
                    "releaseTime": "2026-01-01T00:00:00+00:00",
                    "sha1": "%s"
                  }]
                }
                """.formatted(sha1(versionBytes));
        return new Fixture(client, library, asset, assetIndex, versionBytes,
                manifestJson.getBytes(StandardCharsets.UTF_8));
    }

    @FunctionalInterface
    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private static void respond(HttpExchange exchange, byte[] body) throws IOException {
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    private static String sha1(byte[] content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            return HexFormat.of().formatHex(digest.digest(content));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private record Fixture(
            byte[] client,
            byte[] library,
            byte[] asset,
            byte[] assetIndex,
            byte[] versionJson,
            byte[] manifest
    ) {
    }

    private static final class TestEnv implements AutoCloseable {
        private final CAMLBackend backend;
        private final FrontendServices services;
        private final DownloadsViewModel viewModel;
        private final LaunchSettings settings;

        private TestEnv(CAMLBackend backend, FrontendServices services,
                        DownloadsViewModel viewModel, LaunchSettings settings) {
            this.backend = backend;
            this.services = services;
            this.viewModel = viewModel;
            this.settings = settings;
        }

        @Override
        public void close() {
            services.shutdown();
            backend.close();
        }
    }

    private static final class LaneBlocker implements AutoCloseable {
        private final CountDownLatch releaseLatch = new CountDownLatch(1);
        private final CountDownLatch finishedLatch = new CountDownLatch(1);

        private static LaneBlocker block(FrontendServices services) throws Exception {
            LaneBlocker blocker = new LaneBlocker();
            CountDownLatch entered = new CountDownLatch(1);
            services.runDownload("blocked-download", () -> {
                entered.countDown();
                try {
                    if (!blocker.releaseLatch.await(15, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting to release blocker");
                    }
                    return null;
                } finally {
                    blocker.finishedLatch.countDown();
                }
            }, null, null);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            return blocker;
        }

        private void release() throws InterruptedException {
            releaseLatch.countDown();
            assertTrue(finishedLatch.await(5, TimeUnit.SECONDS));
        }

        @Override
        public void close() {
            releaseLatch.countDown();
        }
    }

    private static final class TestServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "queued-download-snapshot-http");
            thread.setDaemon(true);
            return thread;
        });
        private final List<String> requests = new CopyOnWriteArrayList<>();
        private boolean started;

        private TestServer() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
        }

        private void serve(String path, byte[] body) {
            serve(path, exchange -> respond(exchange, body));
        }

        private void serve(String path, Handler handler) {
            server.createContext(path, exchange -> {
                requests.add(exchange.getRequestURI().getPath());
                handler.handle(exchange);
            });
        }

        private void servePrefix(String prefix, Handler handler) {
            serve(prefix, handler);
        }

        private void start() {
            server.start();
            started = true;
        }

        private String base() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private List<String> requests() {
            return List.copyOf(requests);
        }

        @Override
        public void close() {
            if (started) {
                server.stop(0);
            }
            executor.shutdownNow();
        }
    }
}
