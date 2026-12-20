package org.chs.camlauncher.front.viewmodel;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.instance.layout.GameDirectoryInfo;
import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.mod.model.ModContentType;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.text.AccountChoice;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstanceInstallRefreshTest {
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
    void modpackInstallRefreshesMissingDirectoryAndLaunchPreflight() throws Exception {
        Fixture fixture = fixture();
        byte[] pack = modpackZip();
        byte[] blockerBytes = "blocker-mod".getBytes(StandardCharsets.UTF_8);
        Path targetDirectory = tempDirectory.resolve("target-missing");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("missing", targetDirectory, "initial")) {
            serveFixture(server, "/a", fixture);
            server.serve("/pack.zip", pack);
            CountDownLatch blockerEntered = new CountDownLatch(1);
            CountDownLatch releaseBlocker = new CountDownLatch(1);
            server.serve("/blocker.jar", exchange -> {
                blockerEntered.countDown();
                await(releaseBlocker, exchange);
                respond(exchange, blockerBytes);
            });
            server.start();
            env.backend.downloads().setDownloadSource(
                    DownloadSourceMode.CUSTOM, server.base() + "/a");

            AtomicInteger selectionChanges = new AtomicInteger();
            onFxThread(() -> {
                env.settings.selectedInstanceIdProperty().addListener(
                        (observable, oldValue, newValue) -> selectionChanges.incrementAndGet());
                env.main.showPage(AppPage.DOWNLOADS);
                env.settings.setSelectedAccountChoice(AccountChoice.OFFLINE);
                return null;
            });
            AtomicReference<GameDirectoryInfo> installedInfo = new AtomicReference<>();
            AtomicInteger installedScans = new AtomicInteger();
            CountDownLatch installedScan = new CountDownLatch(1);
            env.main.homeViewModel().setOnGameDirectoryInspected(info -> {
                if (info.directoryExists() && info.installedVersions().contains("new-pack")) {
                    installedScans.incrementAndGet();
                    installedInfo.set(info);
                    installedScan.countDown();
                }
            });

            CountDownLatch blockerDone = new CountDownLatch(1);
            onFxThread(() -> {
                env.main.downloadsViewModel().downloadMod(
                        blockerFile(server.base() + "/blocker.jar", blockerBytes),
                        tempDirectory.resolve("blocker-game"),
                        "blocker",
                        true,
                        DownloadListener.NONE,
                        new DownloadCancellationToken(),
                        ignored -> blockerDone.countDown(),
                        message -> blockerDone.countDown());
                return null;
            });
            try {
                assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

                CountDownLatch packSuccess = new CountDownLatch(1);
                AtomicReference<String> packError = new AtomicReference<>();
                onFxThread(() -> {
                    env.main.downloadsViewModel().startContentInstall(
                            ModContentType.MODPACK,
                            modpackFile(server.base() + "/pack.zip", pack),
                            "new-pack",
                            result -> packSuccess.countDown(),
                            message -> {
                                packError.set(message);
                                packSuccess.countDown();
                            });
                    return null;
                });

                CountDownLatch initialScan = new CountDownLatch(1);
                AtomicReference<GameDirectoryInfo> initialInfo = new AtomicReference<>();
                onFxThread(() -> {
                    env.main.homeViewModel().inspectHomeDirectory(targetDirectory,
                            info -> {
                                initialInfo.set(info);
                                initialScan.countDown();
                            },
                            message -> initialScan.countDown());
                    return null;
                });
                assertTrue(initialScan.await(5, TimeUnit.SECONDS));
                assertFalse(initialInfo.get().directoryExists());
                assertEquals(1, packSuccess.getCount(), "下载 B 不应在 A 释放前完成");
                assertFalse(Files.exists(targetDirectory));

                releaseBlocker.countDown();
                assertTrue(blockerDone.await(10, TimeUnit.SECONDS));
                assertTrue(packSuccess.await(30, TimeUnit.SECONDS));
                assertNull(packError.get());
                assertTrue(installedScan.await(30, TimeUnit.SECONDS),
                        "安装成功后未自动刷新目录");
                onFxThread(() -> null);

                assertTrue(Files.isDirectory(targetDirectory));
                assertTrue(Files.isDirectory(targetDirectory.resolve("versions/new-pack")));
                assertEquals("new-pack", onFxThread(env.settings::selectedInstanceId));
                assertEquals(1, selectionChanges.get());
                assertEquals(1, installedScans.get());
                GameDirectoryInfo latest = env.main.homeViewModel()
                        .gameDirectoryInfoProperty().get();
                assertNotNull(latest);
                assertTrue(latest.directoryExists());
                assertTrue(latest.installedVersions().contains("new-pack"));
                assertEquals(targetDirectory.toAbsolutePath().normalize(), latest.directory());

                onFxThread(() -> {
                    env.main.homeViewModel().launchGame("");
                    return null;
                });
                assertEquals(UiText.tr("home.error.noUsername"),
                        env.main.homeViewModel().currentStatusProperty().get().message());
            } finally {
                releaseBlocker.countDown();
            }
        }
    }

    @Test
    void normalVersionInstallRefreshesCurrentDirectory() throws Exception {
        Fixture fixture = fixture();
        Path targetDirectory = tempDirectory.resolve("target-version");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("version", targetDirectory, "initial")) {
            serveFixture(server, "/a", fixture);
            server.start();
            env.backend.downloads().setDownloadSource(
                    DownloadSourceMode.CUSTOM, server.base() + "/a");

            AtomicReference<GameDirectoryInfo> installedInfo = new AtomicReference<>();
            AtomicInteger installedScans = new AtomicInteger();
            AtomicInteger selectionChanges = new AtomicInteger();
            CountDownLatch installedScan = new CountDownLatch(1);
            env.main.homeViewModel().setOnGameDirectoryInspected(info -> {
                if (info.directoryExists() && info.installedVersions().contains("new-vanilla")) {
                    installedScans.incrementAndGet();
                    installedInfo.set(info);
                    installedScan.countDown();
                }
            });
            InstallRequest request = new InstallRequest(
                    "1.21.5",
                    InstanceId.of("new-vanilla"),
                    targetDirectory,
                    new LoaderSpec.Vanilla());
            onFxThread(() -> {
                env.settings.selectedInstanceIdProperty().addListener(
                        (observable, oldValue, newValue) -> selectionChanges.incrementAndGet());
                env.main.downloadsViewModel().startVersionInstallNow(request, task -> {
                });
                return null;
            });

            assertTrue(installedScan.await(30, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals("new-vanilla", onFxThread(env.settings::selectedInstanceId));
            assertEquals(1, selectionChanges.get());
            assertEquals(1, installedScans.get());
            assertTrue(Files.isDirectory(targetDirectory.resolve("versions/new-vanilla")));
            assertNotNull(installedInfo.get());
            assertTrue(installedInfo.get().installedVersions().contains("new-vanilla"));
        }
    }

    @Test
    void crossDirectoryModpackInstallDoesNotModifyNewDirectory() throws Exception {
        Fixture fixture = fixture();
        byte[] pack = modpackZip();
        byte[] blockerBytes = "blocker-mod".getBytes(StandardCharsets.UTF_8);
        Path directoryA = tempDirectory.resolve("cross-a");
        Path directoryB = tempDirectory.resolve("cross-b");
        Files.createDirectories(directoryB.resolve("versions/selected-b"));
        Files.writeString(directoryB.resolve("versions/selected-b/selected-b.json"), "{}");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("cross", directoryA, "initial")) {
            serveFixture(server, "/a", fixture);
            server.serve("/pack.zip", pack);
            CountDownLatch blockerEntered = new CountDownLatch(1);
            CountDownLatch releaseBlocker = new CountDownLatch(1);
            server.serve("/blocker.jar", exchange -> {
                blockerEntered.countDown();
                await(releaseBlocker, exchange);
                respond(exchange, blockerBytes);
            });
            server.start();
            env.backend.downloads().setDownloadSource(
                    DownloadSourceMode.CUSTOM, server.base() + "/a");

            AtomicInteger inspected = new AtomicInteger();
            env.main.homeViewModel().setOnGameDirectoryInspected(info -> inspected.incrementAndGet());
            onFxThread(() -> {
                env.main.downloadsViewModel().downloadMod(
                        blockerFile(server.base() + "/blocker.jar", blockerBytes),
                        tempDirectory.resolve("blocker-cross-game"),
                        "blocker",
                        true,
                        DownloadListener.NONE,
                        new DownloadCancellationToken(),
                        ignored -> {
                        },
                        message -> {
                        });
                return null;
            });
            try {
                assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));
                CountDownLatch packSuccess = new CountDownLatch(1);
                AtomicReference<String> packError = new AtomicReference<>();
                onFxThread(() -> {
                    env.main.downloadsViewModel().startContentInstall(
                            ModContentType.MODPACK,
                            modpackFile(server.base() + "/pack.zip", pack),
                            "new-pack",
                            result -> packSuccess.countDown(),
                            message -> {
                                packError.set(message);
                                packSuccess.countDown();
                            });
                    env.settings.setGameDirectory(directoryB);
                    env.settings.setSelectedInstanceId("selected-b");
                    return null;
                });

                CountDownLatch scanB = new CountDownLatch(1);
                AtomicReference<GameDirectoryInfo> infoB = new AtomicReference<>();
                onFxThread(() -> {
                    env.main.homeViewModel().inspectHomeDirectory(directoryB,
                            info -> {
                                infoB.set(info);
                                scanB.countDown();
                            },
                            message -> scanB.countDown());
                    return null;
                });
                assertTrue(scanB.await(5, TimeUnit.SECONDS));
                assertTrue(infoB.get().installedVersions().contains("selected-b"));
                int inspectedBeforeInstall = inspected.get();

                releaseBlocker.countDown();
                assertTrue(packSuccess.await(30, TimeUnit.SECONDS));
                assertNull(packError.get());

                assertTrue(Files.isDirectory(directoryA.resolve("versions/new-pack")));
                assertEquals(directoryB, onFxThread(env.settings::gameDirectory));
                assertEquals("selected-b", onFxThread(env.settings::selectedInstanceId));
                assertEquals(inspectedBeforeInstall, inspected.get(),
                        "跨目录安装不得刷新当前目录 B");
                assertEquals(directoryB.toAbsolutePath().normalize(),
                        env.main.homeViewModel().gameDirectoryInfoProperty().get().directory());
            } finally {
                releaseBlocker.countDown();
            }
        }
    }

    @Test
    void failedModpackInstallDoesNotRefreshDirectory() throws Exception {
        Fixture fixture = fixture();
        byte[] broken = "not-a-modpack".getBytes(StandardCharsets.UTF_8);
        Path targetDirectory = tempDirectory.resolve("target-failure");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("failure", targetDirectory, "initial")) {
            serveFixture(server, "/a", fixture);
            server.serve("/bad.zip", broken);
            server.start();
            env.backend.downloads().setDownloadSource(
                    DownloadSourceMode.CUSTOM, server.base() + "/a");
            AtomicInteger inspected = new AtomicInteger();
            AtomicInteger selectionChanges = new AtomicInteger();
            env.main.homeViewModel().setOnGameDirectoryInspected(info -> inspected.incrementAndGet());
            CountDownLatch failed = new CountDownLatch(1);
            AtomicReference<String> error = new AtomicReference<>();
            onFxThread(() -> {
                env.settings.selectedInstanceIdProperty().addListener(
                        (observable, oldValue, newValue) -> selectionChanges.incrementAndGet());
                env.main.downloadsViewModel().startContentInstall(
                        ModContentType.MODPACK,
                        modpackFile(server.base() + "/bad.zip", broken),
                        "broken-pack",
                        result -> failed.countDown(),
                        message -> {
                            error.set(message);
                            failed.countDown();
                        });
                return null;
            });
            assertTrue(failed.await(30, TimeUnit.SECONDS));
            assertNotNull(error.get());
            assertEquals("initial", onFxThread(env.settings::selectedInstanceId));
            assertEquals(0, selectionChanges.get());
            assertEquals(0, inspected.get());
            assertNull(env.main.homeViewModel().gameDirectoryInfoProperty().get());
            assertFalse(Files.exists(targetDirectory.resolve("versions/broken-pack")));
        }
    }

    @Test
    void cancelledModpackInstallDoesNotRefreshDirectory() throws Exception {
        Fixture fixture = fixture();
        byte[] pack = modpackZip();
        byte[] blockerBytes = "blocker-mod".getBytes(StandardCharsets.UTF_8);
        Path targetDirectory = tempDirectory.resolve("target-cancel");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("cancel", targetDirectory, "initial")) {
            serveFixture(server, "/a", fixture);
            server.serve("/pack.zip", pack);
            CountDownLatch blockerEntered = new CountDownLatch(1);
            CountDownLatch releaseBlocker = new CountDownLatch(1);
            CountDownLatch blockerDone = new CountDownLatch(1);
            server.serve("/blocker.jar", exchange -> {
                blockerEntered.countDown();
                await(releaseBlocker, exchange);
                respond(exchange, blockerBytes);
            });
            server.start();
            env.backend.downloads().setDownloadSource(
                    DownloadSourceMode.CUSTOM, server.base() + "/a");
            AtomicInteger inspected = new AtomicInteger();
            AtomicInteger selectionChanges = new AtomicInteger();
            env.main.homeViewModel().setOnGameDirectoryInspected(info -> inspected.incrementAndGet());
            onFxThread(() -> {
                env.settings.selectedInstanceIdProperty().addListener(
                        (observable, oldValue, newValue) -> selectionChanges.incrementAndGet());
                env.main.downloadsViewModel().downloadMod(
                        blockerFile(server.base() + "/blocker.jar", blockerBytes),
                        tempDirectory.resolve("blocker-cancel-game"),
                        "blocker",
                        true,
                        DownloadListener.NONE,
                        new DownloadCancellationToken(),
                        ignored -> blockerDone.countDown(),
                        message -> blockerDone.countDown());
                return null;
            });
            try {
                assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));
                AtomicReference<DownloadTask> taskRef = new AtomicReference<>();
                AtomicBoolean callback = new AtomicBoolean();
                onFxThread(() -> {
                    taskRef.set(env.main.downloadsViewModel().startContentInstall(
                            ModContentType.MODPACK,
                            modpackFile(server.base() + "/pack.zip", pack),
                            "cancelled-pack",
                            result -> callback.set(true),
                            message -> callback.set(true)));
                    assertTrue(taskRef.get().cancel());
                    return null;
                });
                releaseBlocker.countDown();
                assertTrue(blockerDone.await(10, TimeUnit.SECONDS));
                assertTrue(taskRef.get().snapshot().cancelled());
                assertFalse(callback.get());
                assertEquals("initial", onFxThread(env.settings::selectedInstanceId));
                assertEquals(0, selectionChanges.get());
                assertEquals(0, inspected.get());
                assertFalse(Files.exists(targetDirectory));
            } finally {
                releaseBlocker.countDown();
            }
        }
    }

    private TestEnv openEnv(String name, Path gameDirectory, String selectedInstanceId)
            throws Exception {
        CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-" + name), tempDirectory.resolve("backend-" + name)));
        backend.start();
        LaunchSettings settings = new LaunchSettings(
                2048, gameDirectory, true, selectedInstanceId,
                JavaSelectionMode.AUTO, null, false, "");
        settings.setSelectedAccountChoice(AccountChoice.OFFLINE);
        MainViewModel main = new MainViewModel(backend, settings, List.of());
        return new TestEnv(backend, main, settings);
    }

    private static final class TestEnv implements AutoCloseable {
        private final CAMLBackend backend;
        private final MainViewModel main;
        private final LaunchSettings settings;

        private TestEnv(CAMLBackend backend, MainViewModel main, LaunchSettings settings) {
            this.backend = backend;
            this.main = main;
            this.settings = settings;
        }

        @Override
        public void close() {
            main.shutdown();
            backend.close();
        }
    }

    private static ModFile blockerFile(String downloadUrl, byte[] content) {
        return new ModFile(
                ModSource.MODRINTH,
                "1",
                "2",
                "Blocker",
                "1.0",
                "blocker.jar",
                List.of(URI.create(downloadUrl)),
                sha1(content),
                null,
                content.length,
                List.of("1.21.5"),
                List.of(),
                List.of(),
                "",
                0);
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
        server.serve(prefix + "/assets/", exchange -> respond(exchange, fixture.asset()));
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

    private static void await(CountDownLatch latch, HttpExchange exchange) throws IOException {
        try {
            if (!latch.await(15, TimeUnit.SECONDS)) {
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        }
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

    private static final class TestServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "instance-install-refresh-http");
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

        private void start() {
            server.start();
            started = true;
        }

        private String base() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        @Override
        public void close() {
            if (started) {
                server.stop(0);
            }
            executor.shutdownNow();
        }
    }

    @FunctionalInterface
    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }
}
