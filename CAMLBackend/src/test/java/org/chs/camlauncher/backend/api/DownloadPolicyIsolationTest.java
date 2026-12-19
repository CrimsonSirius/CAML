package org.chs.camlauncher.backend.api;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.mod.model.ModContentType;
import org.chs.camlauncher.backend.mod.model.ModDownloadResult;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModSource;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadPolicyIsolationTest {
    @TempDir
    Path tempDirectory;

    @Test
    void firstTaskStaysOnSourceAAndSecondTaskUsesSourceB() throws Exception {
        byte[] clientA = "client-a".getBytes(StandardCharsets.UTF_8);
        byte[] clientB = "client-b".getBytes(StandardCharsets.UTF_8);
        byte[] versionA = versionJson("1.21.5", "a.Main", clientA, "client-a.jar");
        byte[] versionB = versionJson("1.21.6", "b.Main", clientB, "client-b.jar");
        byte[] manifestA = manifestJson("1.21.5", "version-a.json", versionA);
        byte[] manifestB = manifestJson("1.21.6", "version-b.json", versionB);
        CountDownLatch manifestArrived = new CountDownLatch(1);
        CountDownLatch releaseManifest = new CountDownLatch(1);

        try (TestServer server = new TestServer()) {
            server.serve("/a/mc/game/version_manifest_v2.json", exchange -> {
                manifestArrived.countDown();
                await(releaseManifest, exchange);
                respond(exchange, manifestA);
            });
            server.serve("/a/version-a.json", versionA);
            server.serve("/a/client-a.jar", clientA);
            server.serve("/b/mc/game/version_manifest_v2.json", manifestB);
            server.serve("/b/version-b.json", versionB);
            server.serve("/b/client-b.jar", clientB);
            server.start();

            Path gameDirectory = tempDirectory.resolve("game-sources");
            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                    tempDirectory.resolve("data-sources"), gameDirectory))) {
                backend.start();
                BackendDownloads downloads = backend.downloads();
                downloads.setDownloadSource(DownloadSourceMode.CUSTOM, server.base() + "/a");
                DownloadTaskSnapshot snapshotA = downloads.captureTaskSnapshot();

                ExecutorService executor = Executors.newSingleThreadExecutor();
                Future<InstalledVersion> taskA = executor.submit(() -> downloads.installInstance(
                        vanilla("1.21.5", "Task A", gameDirectory),
                        VersionIsolationMode.FULL,
                        snapshotA,
                        DownloadListener.NONE,
                        new DownloadCancellationToken()));
                InstalledVersion installedAResult;
                InstalledVersion installedBResult;
                try {
                    assertTrue(manifestArrived.await(5, TimeUnit.SECONDS),
                            "首个任务未请求来源 A 的版本清单");

                    downloads.setDownloadSource(DownloadSourceMode.CUSTOM,
                            server.base() + "/b");
                    DownloadTaskSnapshot snapshotB = downloads.captureTaskSnapshot();
                    installedBResult = downloads.installInstance(
                            vanilla("1.21.6", "Task B", gameDirectory),
                            VersionIsolationMode.FULL,
                            snapshotB,
                            DownloadListener.NONE,
                            new DownloadCancellationToken());

                    releaseManifest.countDown();
                    installedAResult = taskA.get(15, TimeUnit.SECONDS);
                } finally {
                    releaseManifest.countDown();
                    executor.shutdownNow();
                }

                Path jsonA = gameDirectory.resolve("versions/Task A/Task A.json");
                Path jsonB = gameDirectory.resolve("versions/Task B/Task B.json");
                String installedA = Files.readString(jsonA);
                String installedB = Files.readString(jsonB);
                assertTrue(installedA.contains("a.Main"));
                assertFalse(installedA.contains("b.Main"));
                assertArrayEquals(clientA, Files.readAllBytes(installedAResult.clientJar()));
                assertTrue(installedB.contains("b.Main"));
                assertFalse(installedB.contains("a.Main"));
                assertArrayEquals(clientB, Files.readAllBytes(installedBResult.clientJar()));

                List<String> requests = server.requests();
                assertTrue(requests.contains("/a/mc/game/version_manifest_v2.json"));
                assertTrue(requests.contains("/a/version-a.json"));
                assertTrue(requests.contains("/a/client-a.jar"));
                assertTrue(requests.contains("/b/mc/game/version_manifest_v2.json"));
                assertTrue(requests.contains("/b/version-b.json"));
                assertTrue(requests.contains("/b/client-b.jar"));
            }
        }
    }

    @Test
    void worldArchiveLimitFreezesWhenDefaultDropsFromTenToOneThroughFacade()
            throws Exception {
        assertWorldLimitDirection(10, 1, true);
    }

    @Test
    void worldArchiveLimitFreezesWhenDefaultRisesFromOneToTenThroughFacade()
            throws Exception {
        assertWorldLimitDirection(1, 10, false);
    }

    @Test
    void oldTaskKeepsConcurrencyTwoWhenDefaultChangesToEightBeforeDownloadStarts()
            throws Exception {
        byte[] oldClient = "old-client".getBytes(StandardCharsets.UTF_8);
        byte[] newClient = "new-client".getBytes(StandardCharsets.UTF_8);
        Map<String, byte[]> oldFiles = libraryFiles("old", 11, oldClient);
        Map<String, byte[]> newFiles = libraryFiles("new", 11, newClient);
        byte[] oldVersion = libraryVersionJson("1.21.5", "old", oldFiles);
        byte[] newVersion = libraryVersionJson("1.21.6", "new", newFiles);
        byte[] manifest = manifestJson(
                "1.21.6", "version-new.json", newVersion,
                "1.21.5", "version-old.json", oldVersion);
        CountDownLatch manifestArrived = new CountDownLatch(1);
        CountDownLatch releaseManifest = new CountDownLatch(1);
        AtomicInteger manifestCalls = new AtomicInteger();

        try (TestServer server = new TestServer()) {
            server.serve("/mirror/mc/game/version_manifest_v2.json", exchange -> {
                if (manifestCalls.incrementAndGet() == 1) {
                    manifestArrived.countDown();
                    await(releaseManifest, exchange);
                }
                respond(exchange, manifest);
            });
            server.serve("/mirror/version-old.json", oldVersion);
            server.serve("/mirror/version-new.json", newVersion);
            WaveGate oldGate = new WaveGate(2, oldFiles);
            WaveGate newGate = new WaveGate(8, newFiles);
            server.serve("/mirror/libraries/old/", oldGate::handle);
            server.serve("/mirror/libraries/new/", newGate::handle);
            server.start();

            Path gameDirectory = tempDirectory.resolve("game-concurrency");
            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                    tempDirectory.resolve("data-concurrency"), gameDirectory))) {
                backend.start();
                BackendDownloads downloads = backend.downloads();
                downloads.setDownloadSource(DownloadSourceMode.CUSTOM,
                        server.base() + "/mirror");
                downloads.setDownloadConcurrency(2);
                DownloadTaskSnapshot oldSnapshot = downloads.captureTaskSnapshot();

                ExecutorService executor = Executors.newSingleThreadExecutor();
                Future<InstalledVersion> oldTask = executor.submit(() -> downloads.installInstance(
                        vanilla("1.21.5", "Old Task", gameDirectory),
                        VersionIsolationMode.FULL,
                        oldSnapshot,
                        DownloadListener.NONE,
                        new DownloadCancellationToken()));
                try {
                    assertTrue(manifestArrived.await(5, TimeUnit.SECONDS),
                            "旧任务未到达版本清单请求");
                    downloads.setDownloadConcurrency(8);
                    DownloadTaskSnapshot newSnapshot = downloads.captureTaskSnapshot();
                    assertEquals(2, oldSnapshot.concurrency());
                    assertEquals(8, newSnapshot.concurrency());
                    assertEquals(8, downloads.downloadConcurrency());

                    releaseManifest.countDown();
                    oldTask.get(15, TimeUnit.SECONDS);

                    assertEquals(2, oldGate.maxActive.get(),
                            "旧任务的后续下载阶段仍应使用快照并发度 2");
                    assertFalse(oldGate.timedOut.get());

                    downloads.installInstance(
                            vanilla("1.21.6", "New Task", gameDirectory),
                            VersionIsolationMode.FULL,
                            newSnapshot,
                            DownloadListener.NONE,
                            new DownloadCancellationToken());
                    assertEquals(8, newGate.maxActive.get(),
                            "新任务应使用新快照的并发度 8");
                    assertFalse(newGate.timedOut.get());
                } finally {
                    releaseManifest.countDown();
                    executor.shutdownNow();
                }
            }
        }
    }

    @Test
    void externalSnapshotWithSameRevisionUsesItsOwnSourceForLoaderCache() throws Exception {
        byte[] loaderA = """
                [{"loader":{"version":"0.16.0","stable":true}}]
                """.getBytes(StandardCharsets.UTF_8);
        byte[] loaderB = """
                [{"loader":{"version":"0.17.0","stable":true}}]
                """.getBytes(StandardCharsets.UTF_8);
        String loaderPath = "/fabric-meta/v2/versions/loader/1.21.4";
        try (TestServer server = new TestServer()) {
            server.serve("/a" + loaderPath, loaderA);
            server.serve("/b" + loaderPath, loaderB);
            server.start();

            try (CAMLBackend first = new CAMLBackend(new BackendConfig(
                    tempDirectory.resolve("data-loader-cross-a"),
                    tempDirectory.resolve("game-loader-cross-a")));
                 CAMLBackend second = new CAMLBackend(new BackendConfig(
                         tempDirectory.resolve("data-loader-cross-b"),
                         tempDirectory.resolve("game-loader-cross-b")))) {
                first.start();
                second.start();
                BackendDownloads downloadsA = first.downloads();
                BackendDownloads downloadsB = second.downloads();
                downloadsA.setDownloadSource(DownloadSourceMode.CUSTOM, server.base() + "/a");
                downloadsB.setDownloadSource(DownloadSourceMode.CUSTOM, server.base() + "/b");
                DownloadTaskSnapshot snapshotA = downloadsA.captureTaskSnapshot();
                DownloadTaskSnapshot snapshotB = downloadsB.captureTaskSnapshot();
                assertEquals(snapshotA.sourceRevision(), snapshotB.sourceRevision());

                assertEquals("0.16.0", downloadsA.fetchFabricLoaderVersions(
                        "1.21.4", snapshotA).getFirst().version());
                assertEquals("0.17.0", downloadsA.fetchFabricLoaderVersions(
                        "1.21.4", snapshotB).getFirst().version());
                assertEquals("0.16.0", downloadsA.fetchFabricLoaderVersions(
                        "1.21.4", snapshotA).getFirst().version());

                assertEquals("0.17.0", downloadsB.fetchFabricLoaderVersions(
                        "1.21.4", snapshotB).getFirst().version());
                assertEquals("0.16.0", downloadsB.fetchFabricLoaderVersions(
                        "1.21.4", snapshotA).getFirst().version());
                assertEquals("0.17.0", downloadsB.fetchFabricLoaderVersions(
                        "1.21.4", snapshotB).getFirst().version());

                List<String> requests = server.requests();
                long aRequests = requests.stream()
                        .filter(path -> path.equals("/a" + loaderPath)).count();
                long bRequests = requests.stream()
                        .filter(path -> path.equals("/b" + loaderPath)).count();
                assertEquals(2, aRequests, "当前 A 缓存应复用，外部快照各自查询一次");
                assertEquals(2, bRequests, "当前 B 缓存应复用，外部快照各自查询一次");
            }
        }
    }

    private void assertWorldLimitDirection(int initialEntries, int updatedEntries,
                                           boolean firstTaskSucceeds) throws Exception {
        byte[] archive = worldZip();
        CountDownLatch arrived = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serve("/world.zip", exchange -> {
                arrived.countDown();
                await(release, exchange);
                respond(exchange, archive);
            });
            server.start();

            Path gameDirectory = tempDirectory.resolve("world-" + initialEntries + "-"
                    + updatedEntries);
            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                    tempDirectory.resolve("data-" + initialEntries + "-" + updatedEntries),
                    gameDirectory))) {
                backend.start();
                BackendDownloads downloads = backend.downloads();
                downloads.setArchiveExtractionLimits(initialEntries, 512, 2048);
                DownloadTaskSnapshot snapshot = downloads.captureTaskSnapshot();
                ModFile file = worldFile(server.base(), archive);
                ExecutorService executor = Executors.newSingleThreadExecutor();
                Future<ModDownloadResult> first = executor.submit(() -> downloads.downloadContent(
                        ModContentType.WORLD, file, gameDirectory, "instance",
                        VersionIsolationMode.NONE, snapshot, DownloadListener.NONE,
                        new DownloadCancellationToken()));
                try {
                    assertTrue(arrived.await(5, TimeUnit.SECONDS), "地图下载未到达服务端");
                    downloads.setArchiveExtractionLimits(updatedEntries, 512, 2048);
                    release.countDown();

                    Path saves = gameDirectory.resolve("saves");
                    if (firstTaskSucceeds) {
                        ModDownloadResult result = first.get(10, TimeUnit.SECONDS);
                        assertEquals(saves.resolve("MyWorld"), result.path());
                        BackendException error = assertThrows(BackendException.class,
                                () -> downloads.downloadContent(
                                        ModContentType.WORLD, file, gameDirectory, "instance",
                                        VersionIsolationMode.NONE, DownloadListener.NONE,
                                        new DownloadCancellationToken()));
                        assertWorldLimitFailure(error, updatedEntries);
                    } else {
                        ExecutionException failure = assertThrows(ExecutionException.class,
                                () -> first.get(10, TimeUnit.SECONDS));
                        assertTrue(failure.getCause() instanceof BackendException,
                                () -> "unexpected cause: " + failure.getCause());
                        assertWorldLimitFailure((BackendException) failure.getCause(), initialEntries);
                        ModDownloadResult result = downloads.downloadContent(
                                ModContentType.WORLD, file, gameDirectory, "instance",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken());
                        assertEquals(saves.resolve("MyWorld"), result.path());
                    }
                } finally {
                    release.countDown();
                    executor.shutdownNow();
                }
            }
        }
    }

    private static InstallRequest vanilla(String gameVersion, String instanceId, Path gameDirectory) {
        return new InstallRequest(gameVersion, InstanceId.of(instanceId), gameDirectory,
                new LoaderSpec.Vanilla());
    }

    private static byte[] versionJson(String id, String mainClass, byte[] client, String clientPath) {
        return ("""
                {
                  "id": "%s",
                  "type": "release",
                  "mainClass": "%s",
                  "downloads": {
                    "client": {
                      "sha1": "%s",
                      "size": %d,
                      "url": "https://piston-data.mojang.com/%s"
                    }
                  },
                  "libraries": []
                }
                """.formatted(id, mainClass, HashVerifier.sha1(client), client.length, clientPath))
                .getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] manifestJson(String id, String versionPath, byte[] versionBytes) {
        return manifestJson(id, versionPath, versionBytes, null, null, null);
    }

    private static byte[] manifestJson(String newestId, String newestPath, byte[] newestBytes,
                                       String olderId, String olderPath, byte[] olderBytes) {
        StringBuilder versions = new StringBuilder();
        versions.append(versionEntry(newestId, newestPath, newestBytes));
        if (olderId != null) {
            versions.append(',');
            versions.append(versionEntry(olderId, olderPath, olderBytes));
        }
        return ("""
                {
                  "latest": {"release": "%s", "snapshot": "%s"},
                  "versions": [%s]
                }
                """.formatted(newestId, newestId, versions)).getBytes(StandardCharsets.UTF_8);
    }

    private static String versionEntry(String id, String path, byte[] versionBytes) {
        return """
                {"id":"%s","type":"release","url":"https://piston-meta.mojang.com/%s",
                 "sha1":"%s","releaseTime":"2026-01-01T00:00:00+00:00"}
                """.formatted(id, path, HashVerifier.sha1(versionBytes));
    }

    private static Map<String, byte[]> libraryFiles(String prefix, int libraries, byte[] client) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("/mirror/libraries/" + prefix + "/client.jar", client);
        for (int index = 0; index < libraries; index++) {
            files.put("/mirror/libraries/" + prefix + "/" + prefix + "-lib-" + index + ".jar",
                    (prefix + "-library-" + index).getBytes(StandardCharsets.UTF_8));
        }
        return files;
    }

    private static byte[] libraryVersionJson(String id, String prefix,
                                             Map<String, byte[]> files) {
        StringBuilder libraries = new StringBuilder();
        int index = 0;
        for (Map.Entry<String, byte[]> entry : files.entrySet()) {
            if (entry.getKey().endsWith("/client.jar")) {
                continue;
            }
            if (index++ > 0) {
                libraries.append(',');
            }
            String name = entry.getKey().substring(entry.getKey().lastIndexOf('/') + 1);
            byte[] content = entry.getValue();
            libraries.append("""
                    {"name":"org.example:%s:1.0","downloads":{"artifact":{
                      "path":"org/example/%s/1.0/%s","sha1":"%s","size":%d,
                      "url":"https://libraries.minecraft.net/%s/%s"}}}
                    """.formatted(name.replace(".jar", ""), name.replace(".jar", ""), name,
                    HashVerifier.sha1(content), content.length, prefix, name));
        }
        byte[] client = files.get("/mirror/libraries/" + prefix + "/client.jar");
        return ("""
                {
                  "id": "%s",
                  "type": "release",
                  "mainClass": "base.Main",
                  "downloads": {
                    "client": {
                      "sha1": "%s",
                      "size": %d,
                      "url": "https://libraries.minecraft.net/%s/client.jar"
                    }
                  },
                  "libraries": [%s]
                }
                """.formatted(id, HashVerifier.sha1(client), client.length, prefix, libraries))
                .getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] worldZip() throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("MyWorld/level.dat"));
            zip.write("level".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("MyWorld/icon.png"));
            zip.write("icon".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return output.toByteArray();
    }

    private static ModFile worldFile(String base, byte[] archive) {
        return new ModFile(
                ModSource.MODRINTH, "project", "version", "My World", "1.0",
                "MyWorld.zip", List.of(URI.create(base + "/world.zip")),
                HashVerifier.sha1(archive), null, archive.length,
                List.of("1.21.5"), List.of(), List.of(), "", 0);
    }

    private static void assertWorldLimitFailure(BackendException error, int limit) {
        assertEquals("mod.error.worldArchiveInvalid", error.error().code());
        boolean found = false;
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current.getMessage() != null
                    && current.getMessage().contains("压缩包条目数量超过限制: " + limit)) {
                found = true;
                break;
            }
        }
        assertTrue(found, () -> "unexpected cause: " + error.getCause());
    }

    private static void await(CountDownLatch latch, HttpExchange exchange) throws IOException {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        }
    }

    private static void respond(HttpExchange exchange, byte[] content) throws IOException {
        exchange.sendResponseHeaders(200, content.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(content);
        }
    }

    @FunctionalInterface
    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private static final class TestServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "download-policy-isolation-http");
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

    private static final class WaveGate {
        private final Map<String, byte[]> files;
        private final CountDownLatch enough;
        private final AtomicInteger active = new AtomicInteger();
        private final AtomicInteger maxActive = new AtomicInteger();
        private final AtomicBoolean timedOut = new AtomicBoolean();

        private WaveGate(int expected, Map<String, byte[]> files) {
            this.files = Map.copyOf(files);
            this.enough = new CountDownLatch(expected);
        }

        private void handle(HttpExchange exchange) throws IOException {
            byte[] content = files.get(exchange.getRequestURI().getPath());
            if (content == null) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            int current = active.incrementAndGet();
            maxActive.accumulateAndGet(current, Math::max);
            try {
                enough.countDown();
                try {
                    if (!enough.await(5, TimeUnit.SECONDS)) {
                        timedOut.set(true);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    timedOut.set(true);
                }
                respond(exchange, content);
            } finally {
                active.decrementAndGet();
            }
        }
    }
}
