package org.chs.camlauncher.front.viewmodel.download;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
                assertTrue(callbacks.isEmpty(), callbacks.toString());
                assertTrue(server.requests().isEmpty(), server.requests().toString());
            } finally {
                services.shutdown();
            }
        }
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
