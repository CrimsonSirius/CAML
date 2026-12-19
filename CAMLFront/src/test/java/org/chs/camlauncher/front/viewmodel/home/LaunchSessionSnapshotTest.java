package org.chs.camlauncher.front.viewmodel.home;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.runtime.model.JavaCompatibilityCheck;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.AccountChoice;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LaunchSessionSnapshotTest {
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
    void concurrentPrechecksUseBoundSnapshotsAcrossSourceChange() throws Exception {
        Fixture fixture = fixture(true, false);
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-precheck"),
                tempDirectory.resolve("game-precheck")));
             TestServer server = new TestServer()) {
            backend.start();
            backend.java().setJavaSelection(JavaSelectionMode.MANUAL, currentJavaExecutable());
            serveFixture(server, "/a", fixture);
            serveFixture(server, "/b", fixture);
            server.start();
            backend.downloads().setDownloadSource(
                    DownloadSourceMode.CUSTOM, server.base() + "/a");
            DownloadTaskSnapshot snapshotA = backend.downloads().captureTaskSnapshot();
            Path gameA = Files.createDirectories(tempDirectory.resolve("session-game-a"));
            Path gameB = Files.createDirectories(tempDirectory.resolve("session-game-b"));

            FrontendServices services = new FrontendServices(backend);
            try {
                LaunchSessionViewModel viewModel =
                        new LaunchSessionViewModel(services, () -> null);
                String sessionA = onFxThread(() -> viewModel
                        .beginSession("1.21.5", gameA).orElseThrow().sessionId());

                backend.downloads().setDownloadSource(
                        DownloadSourceMode.CUSTOM, server.base() + "/b");
                DownloadTaskSnapshot snapshotB = backend.downloads().captureTaskSnapshot();
                String sessionB = onFxThread(() -> viewModel
                        .beginSession("1.21.5", gameB).orElseThrow().sessionId());
                assertNotEquals(snapshotA.sourceRevision(), snapshotB.sourceRevision());

                CountDownLatch completed = new CountDownLatch(2);
                AtomicReference<JavaCompatibilityCheck> checkA = new AtomicReference<>();
                AtomicReference<JavaCompatibilityCheck> checkB = new AtomicReference<>();
                onFxThread(() -> {
                    viewModel.checkJavaCompatibility(sessionA, "1.21.5", gameA, check -> {
                        checkA.set(check);
                        completed.countDown();
                    }, message -> completed.countDown());
                    viewModel.checkJavaCompatibility(sessionB, "1.21.5", gameB, check -> {
                        checkB.set(check);
                        completed.countDown();
                    }, message -> completed.countDown());
                    return null;
                });
                assertTrue(completed.await(30, TimeUnit.SECONDS),
                        "prechecks did not finish: " + server.requests());
                assertNotNull(checkA.get());
                assertNotNull(checkB.get());

                List<String> requests = server.requests();
                assertTrue(requests.stream().anyMatch(path -> path.startsWith("/a/")),
                        requests.toString());
                assertTrue(requests.stream().anyMatch(path -> path.startsWith("/b/")),
                        requests.toString());
                assertEquals(snapshotA.sourceRevision(),
                        viewModel.sessionSnapshot(sessionA).sourceRevision());
                assertEquals(snapshotB.sourceRevision(),
                        viewModel.sessionSnapshot(sessionB).sourceRevision());

                onFxThread(() -> {
                    viewModel.cancelSession(sessionA);
                    viewModel.cancelSession(sessionB);
                    return null;
                });
            } finally {
                services.shutdown();
            }
        }
    }

    @Test
    void warningContinueLaunchFailureUsesBoundSnapshotWithoutStartingProcess() throws Exception {
        Fixture fixture = fixture(false, true);
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-launch"),
                tempDirectory.resolve("game-launch")));
             TestServer server = new TestServer()) {
            backend.start();
            serveFixture(server, "/a", fixture);
            serveFixture(server, "/b", fixture);
            server.start();
            backend.downloads().setDownloadSource(
                    DownloadSourceMode.CUSTOM, server.base() + "/a");
            DownloadTaskSnapshot snapshotA = backend.downloads().captureTaskSnapshot();
            Path gameDirectory = Files.createDirectories(tempDirectory.resolve("game-launch"));

            ControlledServices services = new ControlledServices(backend, false);
            try {
                LaunchSessionViewModel viewModel =
                        new LaunchSessionViewModel(services, () -> null);
                LaunchSettings settings = new LaunchSettings(
                        1024, gameDirectory, false, "1.21.5",
                        JavaSelectionMode.AUTO, null, false, "");
                settings.setSelectedAccountChoice(AccountChoice.OFFLINE);
                settings.setOfflineUsername("player");
                viewModel.attachLaunchSettings(settings);
                CountDownLatch launchFailed = new CountDownLatch(1);
                viewModel.setOnLaunchFailed(notice -> launchFailed.countDown());

                onFxThread(() -> {
                    viewModel.launchGame("player");
                    return null;
                });
                String sessionId = onFxThread(() -> viewModel
                        .sessionFor("1.21.5", gameDirectory).orElseThrow().sessionId());
                assertEquals(snapshotA.sourceRevision(),
                        viewModel.sessionSnapshot(sessionId).sourceRevision());

                backend.downloads().setDownloadSource(
                        DownloadSourceMode.CUSTOM, server.base() + "/b");
                onFxThread(() -> {
                    services.completeCheck(0, new JavaCompatibilityCheck(
                            999, 21, currentJavaExecutable(), false, List.of()));
                    return null;
                });
                assertNotNull(viewModel.javaWarningProperty().get());

                onFxThread(() -> {
                    viewModel.forceJavaLaunch("player");
                    return null;
                });
                assertTrue(launchFailed.await(30, TimeUnit.SECONDS),
                        "launch failure was not reported: " + server.requests());

                List<String> requests = server.requests();
                assertTrue(requests.stream().anyMatch(path -> path.startsWith("/a/")),
                        requests.toString());
                assertFalse(requests.stream().anyMatch(path -> path.startsWith("/b/")),
                        requests.toString());
                assertNull(viewModel.sessionSnapshot(sessionId));
                assertFalse(viewModel.isSessionActive(sessionId));
            } finally {
                services.shutdown();
            }
        }
    }

    @Test
    void accountLaunchBranchKeepsBoundSnapshot() throws Exception {
        Fixture fixture = fixture(false, true);
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-account"),
                tempDirectory.resolve("game-account")));
             TestServer server = new TestServer()) {
            backend.start();
            String accountId = backend.accounts().addOfflineAccount("player").id();
            serveFixture(server, "/a", fixture);
            serveFixture(server, "/b", fixture);
            server.start();
            backend.downloads().setDownloadSource(
                    DownloadSourceMode.CUSTOM, server.base() + "/a");
            DownloadTaskSnapshot snapshotA = backend.downloads().captureTaskSnapshot();
            Path gameDirectory = Files.createDirectories(tempDirectory.resolve("game-account"));

            ControlledServices services = new ControlledServices(backend, false);
            try {
                LaunchSessionViewModel viewModel =
                        new LaunchSessionViewModel(services, () -> null);
                LaunchSettings settings = new LaunchSettings(
                        1024, gameDirectory, false, "1.21.5",
                        JavaSelectionMode.AUTO, null, false, "");
                settings.setSelectedAccountChoice(accountId);
                viewModel.attachLaunchSettings(settings);
                CountDownLatch launchFailed = new CountDownLatch(1);
                viewModel.setOnLaunchFailed(notice -> launchFailed.countDown());

                onFxThread(() -> {
                    viewModel.launchGame("player");
                    return null;
                });
                String sessionId = onFxThread(() -> viewModel
                        .sessionFor("1.21.5", gameDirectory).orElseThrow().sessionId());
                assertEquals(snapshotA.sourceRevision(),
                        viewModel.sessionSnapshot(sessionId).sourceRevision());

                backend.downloads().setDownloadSource(
                        DownloadSourceMode.CUSTOM, server.base() + "/b");
                onFxThread(() -> {
                    services.completeCheck(0, new JavaCompatibilityCheck(
                            21, 21, currentJavaExecutable(), true, List.of()));
                    return null;
                });
                assertTrue(launchFailed.await(30, TimeUnit.SECONDS),
                        "launch failure was not reported: " + server.requests());

                List<String> requests = server.requests();
                assertTrue(requests.stream().anyMatch(path -> path.startsWith("/a/")),
                        requests.toString());
                assertFalse(requests.stream().anyMatch(path -> path.startsWith("/b/")),
                        requests.toString());
                assertNull(viewModel.sessionSnapshot(sessionId));
            } finally {
                services.shutdown();
            }
        }
    }

    @Test
    void cancelFailRetryAndDisposeReleaseBindingsWithoutStoppingSessions() throws Exception {
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-sessions"),
                tempDirectory.resolve("game-sessions")))) {
            backend.start();
            ControlledServices services = new ControlledServices(backend, true);
            try {
                LaunchSessionViewModel viewModel =
                        new LaunchSessionViewModel(services, () -> null);
                Path firstGame = Files.createDirectories(tempDirectory.resolve("session-one"));
                Path secondGame = Files.createDirectories(tempDirectory.resolve("session-two"));
                LaunchSettings settings = new LaunchSettings(
                        1024, firstGame, false, "first",
                        JavaSelectionMode.AUTO, null, false, "");
                settings.setOfflineUsername("player");
                viewModel.attachLaunchSettings(settings);

                backend.downloads().setDownloadSource(
                        DownloadSourceMode.CUSTOM, "http://127.0.0.1:9/a");
                DownloadTaskSnapshot snapshotA = backend.downloads().captureTaskSnapshot();
                onFxThread(() -> {
                    viewModel.launchGame("player");
                    return null;
                });
                String firstSession = onFxThread(() -> viewModel
                        .sessionFor("first", firstGame).orElseThrow().sessionId());
                assertEquals(snapshotA.sourceRevision(),
                        viewModel.sessionSnapshot(firstSession).sourceRevision());

                backend.downloads().setDownloadSource(
                        DownloadSourceMode.CUSTOM, "http://127.0.0.1:9/b");
                DownloadTaskSnapshot snapshotB = backend.downloads().captureTaskSnapshot();
                settings.setGameDirectory(secondGame);
                settings.setSelectedInstanceId("second");
                onFxThread(() -> {
                    viewModel.launchGame("player");
                    return null;
                });
                String secondSession = onFxThread(() -> viewModel
                        .sessionFor("second", secondGame).orElseThrow().sessionId());
                assertEquals(snapshotB.sourceRevision(),
                        viewModel.sessionSnapshot(secondSession).sourceRevision());
                assertNotEquals(firstSession, secondSession);

                onFxThread(() -> {
                    viewModel.checkJavaCompatibility(firstSession, "first", firstGame,
                            check -> {
                            }, message -> {
                            });
                    return null;
                });
                assertEquals(snapshotA.sourceRevision(),
                        viewModel.sessionSnapshot(firstSession).sourceRevision());

                onFxThread(() -> {
                    viewModel.cancelSession(firstSession);
                    return null;
                });
                assertNull(viewModel.sessionSnapshot(firstSession));
                assertNotNull(viewModel.sessionSnapshot(secondSession));

                onFxThread(() -> {
                    viewModel.failSession(secondSession, "failed");
                    return null;
                });
                assertNull(viewModel.sessionSnapshot(secondSession));

                onFxThread(() -> {
                    viewModel.launchGame("player");
                    return null;
                });
                String retrySession = onFxThread(() -> viewModel
                        .sessionFor("second", secondGame).orElseThrow().sessionId());
                assertEquals(snapshotB.sourceRevision(),
                        viewModel.sessionSnapshot(retrySession).sourceRevision());

                viewModel.dispose();
                assertNull(viewModel.sessionSnapshot(retrySession));
                assertTrue(viewModel.isSessionActive(retrySession));
                onFxThread(() -> {
                    viewModel.cancelSession(retrySession);
                    return null;
                });
            } finally {
                services.shutdown();
            }
        }
    }

    private static Path currentJavaExecutable() {
        String executable = System.getProperty("os.name", "").toLowerCase(Locale.ROOT)
                .contains("win") ? "java.exe" : "java";
        return Path.of(System.getProperty("java.home"), "bin", executable);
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

    private static Fixture fixture(boolean incompatibleJava, boolean blankMainClass) {
        byte[] client = "client".getBytes(StandardCharsets.UTF_8);
        byte[] library = "library".getBytes(StandardCharsets.UTF_8);
        byte[] asset = "asset-1".getBytes(StandardCharsets.UTF_8);
        String assetIndexJson = "{\"objects\": {\"test/1\": {\"hash\": \"%s\", \"size\": %d}}}"
                .formatted(sha1(asset), asset.length);
        byte[] assetIndex = assetIndexJson.getBytes(StandardCharsets.UTF_8);
        String javaSection = incompatibleJava
                ? ",\n  \"javaVersion\": {\"component\": \"java-runtime-gamma\", \"majorVersion\": 999}"
                : "";
        String versionJson = """
                {
                  "id": "1.21.5",
                  "type": "release",
                  "mainClass": "",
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
                  }]%s
                }
                """.formatted(
                sha1(client), client.length,
                sha1(assetIndex), assetIndex.length, assetIndex.length,
                sha1(library), library.length,
                javaSection);
        if (!blankMainClass) {
            versionJson = versionJson.replace("\"mainClass\": \"\"",
                    "\"mainClass\": \"net.minecraft.client.main.Main\"");
        }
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

    private static String sha1(byte[] content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            return HexFormat.of().formatHex(digest.digest(content));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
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

    private record Fixture(
            byte[] client,
            byte[] library,
            byte[] asset,
            byte[] assetIndex,
            byte[] versionJson,
            byte[] manifest
    ) {
    }

    private static final class ControlledServices extends FrontendServices {
        private final boolean interceptLaunch;
        private final List<CheckCall> checks = new ArrayList<>();
        private final List<LaunchCall> launches = new ArrayList<>();

        private ControlledServices(CAMLBackend backend, boolean interceptLaunch) {
            super(backend);
            this.interceptLaunch = interceptLaunch;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> AsyncTaskHandle<T> runLaunchCheck(String operation, IoSupplier<T> supplier,
                Consumer<T> onSuccess, Consumer<String> onError) {
            CompletableFuture<T> future = new CompletableFuture<>();
            AsyncTaskHandle<T> handle = new AsyncTaskHandle<>(future, future);
            checks.add(new CheckCall((Consumer<JavaCompatibilityCheck>) onSuccess, onError));
            return handle;
        }

        @Override
        public <T> AsyncTaskHandle<T> runLaunch(String operation, IoSupplier<T> supplier,
                Consumer<T> onSuccess, Consumer<String> onError) {
            if (!interceptLaunch) {
                return super.runLaunch(operation, supplier, onSuccess, onError);
            }
            CompletableFuture<T> future = new CompletableFuture<>();
            AsyncTaskHandle<T> handle = new AsyncTaskHandle<>(future, future);
            launches.add(new LaunchCall(operation));
            return handle;
        }

        private void completeCheck(int index, JavaCompatibilityCheck check) {
            CheckCall call = checks.get(index);
            call.onSuccess().accept(check);
        }
    }

    private record CheckCall(
            Consumer<JavaCompatibilityCheck> onSuccess,
            Consumer<String> onError
    ) {
    }

    private record LaunchCall(String operation) {
    }

    private static final class TestServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "launch-session-snapshot-http");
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
