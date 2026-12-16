package org.chs.camlauncher.backend.launch;import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.instance.install.VersionInstaller;


import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.download.plan.AssetDownloadPlanner;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.plan.DownloadPlanner;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.launch.classpath.ClasspathBuilder;
import org.chs.camlauncher.backend.launch.prepare.NativeExtractor;
import org.chs.camlauncher.backend.launch.prepare.VirtualAssetInstaller;
import org.chs.camlauncher.backend.launch.process.ProcessLauncher;
import org.chs.camlauncher.backend.launch.process.GameExit;
import org.chs.camlauncher.backend.launch.process.GameExitType;
import org.chs.camlauncher.backend.launch.process.ProcessListener;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.VersionManifestService;
import org.chs.camlauncher.backend.runtime.locator.JavaLocator;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameLaunchServiceTest {
    @TempDir
    Path rootDirectory;

    private static Path currentJavaExecutable() {
        String name = System.getProperty("os.name").toLowerCase().contains("win")
                ? "java.exe"
                : "java";
        return Path.of(System.getProperty("java.home"), "bin", name);
    }

    private GameLaunchService newService(URI manifestUri) {
        JavaLocator javaLocator = new JavaLocator();
        javaLocator.setManualPaths(List.of(currentJavaExecutable()));
        return new GameLaunchService(
                manifestUri,
                rootDirectory.resolve("cache/version_manifest_v2.json"),
                new VersionInstaller(
                        new MetadataService(),
                        new VersionManifestService(),
                        new DownloadPlanner(),
                        new AssetDownloadPlanner(),
                        new FileDownloader()
                ),
                javaLocator,
                new LaunchPlanner(),
                new ClasspathBuilder(),
                new NativeExtractor(),
                new VirtualAssetInstaller(),
                new ProcessLauncher()
        );
    }

    @Test
    void rejectsDuplicateBackendLaunchWithoutTouchingExistingSession() {
        GameLaunchService service = newService(URI.create("http://127.0.0.1:1/manifest.json"));
        GameSessionManager.Session existing = service.beginSession(
                "test-version", gameDirectory()).orElseThrow();

        BackendException exception = assertThrows(BackendException.class, () -> service.launch(
                LaunchContext.defaults(),
                "test-version",
                gameDirectory(),
                "Steve",
                LaunchOptions.defaults(),
                VersionIsolationMode.FULL,
                DownloadListener.NONE,
                ProcessListener.NONE
        ));

        assertEquals("launch.sessionAlreadyActive", exception.error().code());
        assertEquals(List.of("test-version"), exception.error().args());
        assertEquals(GameSessionManager.State.STARTING,
                service.activeSession(existing.sessionId()).orElseThrow().state());
    }

    @Test
    void failedBackendLaunchReleasesInstanceForRetry() {
        GameLaunchService service = newService(URI.create("http://127.0.0.1:1/manifest.json"));
        String sessionId = "failed-session";
        LaunchContext context = new LaunchContext(
                sessionId, JavaSelectionMode.AUTO, null, false, "zh_cn");

        assertThrows(IOException.class, () -> service.launch(
                context,
                "test-version",
                gameDirectory(),
                "Steve",
                LaunchOptions.defaults(),
                VersionIsolationMode.FULL,
                DownloadListener.NONE,
                ProcessListener.NONE
        ));

        assertEquals(GameSessionManager.State.FAILED,
                service.session(sessionId).orElseThrow().state());
        assertTrue(service.activeSession(sessionId).isEmpty());
        assertTrue(service.currentSession("test-version", gameDirectory()).isEmpty());
        assertTrue(service.beginSession("test-version", gameDirectory()).isPresent());
    }

    private Path gameDirectory() {
        return rootDirectory.resolve("game");
    }

    @Test
    void installsAndLaunchesFakeClientEndToEnd() throws Exception {
        Path clientJar = rootDirectory.resolve("client.jar");
        createClientJar(clientJar);
        HttpServer server = startFakeServer(clientJar);
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        Path gameDirectory = gameDirectory();
        String sessionId = "test-session";
        StringBuffer output = new StringBuffer();
        CountDownLatch exited = new CountDownLatch(1);
        AtomicReference<Path> exitGameDataDirectory = new AtomicReference<>();
        AtomicReference<String> exitSessionId = new AtomicReference<>();
        ProcessListener listener = new ProcessListener() {
            @Override
            public void onLog(String line, boolean error) {
            }

            @Override
            public void onLog(String callbackSessionId, String line, boolean error) {
                output.append(line).append('\n');
            }

            @Override
            public void onExit(String callbackSessionId, GameExit exit, Path gameDataDirectory) {
                exitSessionId.set(callbackSessionId);
                exitGameDataDirectory.set(gameDataDirectory);
                exited.countDown();
            }
        };

        try {
            GameLaunchService service = newService(URI.create(baseUrl + "/manifest.json"));
            LaunchContext context = new LaunchContext(
                    sessionId, JavaSelectionMode.AUTO, null, true, "fn_cn");

            GameLaunch launch = service.launch(
                    context,
                    "test-version",
                    gameDirectory,
                    "Steve",
                    LaunchOptions.defaults(),
                    VersionIsolationMode.FULL,
                    DownloadListener.NONE,
                    listener
            );

            assertEquals(sessionId, launch.sessionId());
            assertTrue(launch.process().waitFor(15, TimeUnit.SECONDS));
            assertEquals(5, launch.process().exitValue());
            assertEquals(
                    gameDirectory.resolve("versions").resolve("test-version"),
                    launch.plan().gameDirectory()
            );
            assertTrue(output.toString().contains(
                    "fake-game-user-dir=" + gameDirectory.resolve("versions/test-version")));
            assertTrue(exited.await(5, TimeUnit.SECONDS));
            assertEquals(sessionId, exitSessionId.get());
            assertEquals(GameSessionManager.State.EXITED,
                    service.session(sessionId).orElseThrow().state());
            assertTrue(service.activeSession(sessionId).isEmpty());
            assertTrue(service.currentSession("test-version", gameDirectory).isEmpty());
            assertEquals(
                    gameDirectory.resolve("versions").resolve("test-version"),
                    exitGameDataDirectory.get()
            );
            assertTrue(output.toString().contains("fake-game-hello"));
            assertEquals("lang:zh_cn", Files.readString(
                    gameDirectory.resolve("versions/test-version/options.txt")).trim());
            launch.process().close();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stopSessionTerminatesRunningGame() throws Exception {
        Path clientJar = rootDirectory.resolve("client.jar");
        createClientJar(clientJar);
        HttpServer server = startFakeServer(clientJar);
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        CountDownLatch exited = new CountDownLatch(1);
        AtomicReference<GameExit> exitResult = new AtomicReference<>();
        ProcessListener listener = new ProcessListener() {
            @Override
            public void onLog(String line, boolean error) {
            }

            @Override
            public void onExit(String sessionId, GameExit exit, Path gameDataDirectory) {
                exitResult.set(exit);
                exited.countDown();
            }
        };

        try {
            GameLaunchService service = newService(URI.create(baseUrl + "/manifest.json"));
            String sessionId = "stop-session";
            LaunchOptions options = new LaunchOptions(
                    null, null, null, null, false,
                    List.of("-Dcaml.test.sleep=true"), List.of(), Map.of());

            GameLaunch launch = service.launch(
                    new LaunchContext(sessionId, JavaSelectionMode.AUTO, null, false, "zh_cn"),
                    "test-version",
                    gameDirectory(),
                    "Steve",
                    options,
                    VersionIsolationMode.FULL,
                    DownloadListener.NONE,
                    listener
            );

            assertTrue(launch.process().isAlive());
            assertEquals(GameSessionManager.State.RUNNING,
                    service.session(sessionId).orElseThrow().state());

            service.stopSession(sessionId);

            assertTrue(exited.await(5, TimeUnit.SECONDS));
            assertEquals(GameExitType.USER_STOPPED, exitResult.get().type());
            assertEquals(GameSessionManager.State.EXITED,
                    service.session(sessionId).orElseThrow().state());
            launch.process().close();
        } finally {
            server.stop(0);
        }
    }

    private HttpServer startFakeServer(Path clientJar) throws IOException {
        String clientSha1 = HashVerifier.sha1(clientJar);
        long clientSize = Files.size(clientJar);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        String baseUrl = "http://127.0.0.1:" + port;
        // 假客户端用 Java 25 编译，必须显式要求 Java 25，避免 CI 上选中旧 JDK。
        String versionJson = """
                {
                  "id": "test-version",
                  "type": "release",
                  "javaVersion": {"component": "jdk", "majorVersion": 25},
                  "mainClass": "org.chs.camlauncher.backend.launch.FakeGameMain",
                  "downloads": {
                    "client": {
                      "sha1": "%s",
                      "size": %d,
                      "url": "%s/client.jar"
                    }
                  }
                }
                """.formatted(clientSha1, clientSize, baseUrl);
        String manifestJson = """
                {
                  "latest": {"release": "test-version", "snapshot": "test-version"},
                  "versions": [
                    {
                      "id": "test-version",
                      "type": "release",
                      "sha1": "%s",
                      "url": "%s/version.json"
                    }
                  ]
                }
                """.formatted(HashVerifier.sha1(versionJson.getBytes(StandardCharsets.UTF_8)), baseUrl);

        server.createContext("/manifest.json",
                exchange -> respond(exchange, manifestJson.getBytes(StandardCharsets.UTF_8)));
        server.createContext("/version.json",
                exchange -> respond(exchange, versionJson.getBytes(StandardCharsets.UTF_8)));
        server.createContext("/client.jar",
                exchange -> respond(exchange, Files.readAllBytes(clientJar)));
        server.start();
        return server;
    }

    private static void createClientJar(Path jar) throws IOException {
        String entryName = FakeGameMain.class.getName().replace('.', '/') + ".class";
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jar))) {
            output.putNextEntry(new JarEntry(entryName));
            try (InputStream input = FakeGameMain.class.getResourceAsStream("FakeGameMain.class")) {
                if (input == null) {
                    throw new IOException("Missing FakeGameMain.class");
                }
                input.transferTo(output);
            }
            output.closeEntry();
        }
    }

    private static void respond(HttpExchange exchange, byte[] content) throws IOException {
        exchange.sendResponseHeaders(200, content.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(content);
        }
    }
}
