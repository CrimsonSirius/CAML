package org.chs.camlauncher.backend.api;

import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.metadata.ManifestCachePaths;
import org.chs.camlauncher.backend.metadata.ManifestFetchResult;
import org.chs.camlauncher.backend.metadata.VersionManifestService;
import org.chs.camlauncher.backend.metadata.model.VersionManifest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionManifestCacheTest {
    @TempDir
    Path tempDirectory;

    @Test
    void reusesOneManifestForAllVersionCategories() throws Exception {
        String manifestJson = """
                {
                  "latest": {"release": "1.21.5", "snapshot": "25w14a"},
                  "versions": [{
                    "id": "1.21.5",
                    "type": "release",
                    "url": "http://127.0.0.1:1/1.21.5.json",
                    "releaseTime": "2026-01-01T00:00:00+00:00"
                  }]
                }
                """;
        byte[] body = manifestJson.getBytes(StandardCharsets.UTF_8);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mc/game/version_manifest_v2.json", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();

        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data"), tempDirectory.resolve("game")))) {
            backend.start();
            backend.downloads().setDownloadSource(
                    DownloadSourceMode.CUSTOM,
                    "http://127.0.0.1:" + server.getAddress().getPort()
            );

            VersionManifest first = backend.downloads().fetchVersionManifest();
            VersionManifest second = backend.downloads().fetchVersionManifest();

            assertEquals("1.21.5", first.latest().release());
            assertEquals("1.21.5", second.latest().release());
            assertEquals(1, requests.get(), "分类列表应复用同一次 manifest 请求");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void cachePathsPartitionOfficialMirrorAndCustomSources() throws Exception {
        Path legacy = tempDirectory.resolve("cache/version_manifest_v2.json");
        Path cacheRoot = legacy.getParent();
        Path official = ManifestCachePaths.forSource(legacy,
                DownloadSourceSnapshot.create(DownloadSourceMode.OFFICIAL, ""));
        Path mirror = ManifestCachePaths.forSource(legacy,
                DownloadSourceSnapshot.create(DownloadSourceMode.MIRROR, ""));
        DownloadSourceSnapshot customA = DownloadSourceSnapshot.create(
                DownloadSourceMode.CUSTOM, "https://mirror.example/root/");
        DownloadSourceSnapshot customASame = DownloadSourceSnapshot.create(
                DownloadSourceMode.CUSTOM, "https://mirror.example/root");
        DownloadSourceSnapshot customB = DownloadSourceSnapshot.create(
                DownloadSourceMode.CUSTOM, "https://mirror.example/other?token=secret");
        Path pathA = ManifestCachePaths.forSource(legacy, customA);
        Path pathASame = ManifestCachePaths.forSource(legacy, customASame);
        Path pathB = ManifestCachePaths.forSource(legacy, customB);
        Path invalidCustom = ManifestCachePaths.forSource(legacy,
                DownloadSourceSnapshot.create(DownloadSourceMode.CUSTOM, "not a url"));

        assertEquals(cacheRoot.resolve("manifests/official/version_manifest_v2.json"), official);
        assertEquals(cacheRoot.resolve("manifests/mirror/version_manifest_v2.json"), mirror);
        assertEquals(pathA, pathASame);
        assertNotEquals(pathA, pathB);
        assertEquals(official, invalidCustom);
        String hash = sha256("https://mirror.example/root");
        assertEquals(cacheRoot.resolve(
                "manifests/custom-" + hash + "/version_manifest_v2.json"), pathA);
        assertFalse(pathB.toString().contains("secret"));
    }

    @Test
    void differentCustomSourcesKeepSeparateOfflineCaches() throws Exception {
        byte[] bodyA = manifest("1.21.5").getBytes(StandardCharsets.UTF_8);
        byte[] bodyB = manifest("1.21.6").getBytes(StandardCharsets.UTF_8);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/a/mc/game/version_manifest_v2.json",
                exchange -> respond(exchange, bodyA));
        server.createContext("/b/mc/game/version_manifest_v2.json",
                exchange -> respond(exchange, bodyB));
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            Path legacyCache = tempDirectory.resolve("cache/version_manifest_v2.json");
            DownloadSourceSnapshot snapshotA = DownloadSourceSnapshot.create(
                    DownloadSourceMode.CUSTOM, base + "/a");
            DownloadSourceSnapshot snapshotB = DownloadSourceSnapshot.create(
                    DownloadSourceMode.CUSTOM, base + "/b");
            VersionManifestService service = new VersionManifestService();
            service.fetchManifestOrCache(
                    VersionManifestService.DEFAULT_MANIFEST_URI, legacyCache, snapshotA);
            service.fetchManifestOrCache(
                    VersionManifestService.DEFAULT_MANIFEST_URI, legacyCache, snapshotB);

            Path cacheA = ManifestCachePaths.forSource(legacyCache, snapshotA);
            Path cacheB = ManifestCachePaths.forSource(legacyCache, snapshotB);
            assertTrue(Files.isRegularFile(cacheA));
            assertTrue(Files.isRegularFile(cacheB));
            assertNotEquals(cacheA, cacheB);
            assertTrue(Files.readString(cacheA).contains("1.21.5"));
            assertTrue(Files.readString(cacheB).contains("1.21.6"));
            assertFalse(Files.exists(legacyCache));

            URI unreachable = URI.create(
                    "http://127.0.0.1:1/mc/game/version_manifest_v2.json");
            DownloadSourceSnapshot offlineA = DownloadSourceSnapshot.of(
                    DownloadSourceMode.CUSTOM, base + "/a", List.of());
            DownloadSourceSnapshot offlineB = DownloadSourceSnapshot.of(
                    DownloadSourceMode.CUSTOM, base + "/b", List.of());
            assertEquals("1.21.5", service.fetchManifestOrCache(
                    unreachable, legacyCache, offlineA).latest().release());
            assertEquals("1.21.6", service.fetchManifestOrCache(
                    unreachable, legacyCache, offlineB).latest().release());

            Path legacyDir = tempDirectory.resolve("legacy/cache/version_manifest_v2.json");
            Files.createDirectories(legacyDir.getParent());
            String legacyText = manifest("legacy");
            Files.writeString(legacyDir, legacyText);
            DownloadSourceSnapshot officialOffline = DownloadSourceSnapshot.of(
                    DownloadSourceMode.OFFICIAL, "", List.of());
            assertEquals("legacy", service.fetchManifestOrCache(
                    unreachable, legacyDir, officialOffline).latest().release());
            assertEquals(legacyText, Files.readString(legacyDir));

            DownloadSourceSnapshot customOffline = DownloadSourceSnapshot.of(
                    DownloadSourceMode.CUSTOM, "https://custom.example/x", List.of());
            assertThrows(IOException.class, () -> service.fetchManifestOrCache(
                    unreachable, legacyDir, customOffline));
            DownloadSourceSnapshot mirrorOffline = DownloadSourceSnapshot.of(
                    DownloadSourceMode.MIRROR, "", List.of());
            assertThrows(IOException.class, () -> service.fetchManifestOrCache(
                    unreachable, legacyDir, mirrorOffline));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void manifestResultDistinguishesNetworkSourceCacheAndLegacyCache() throws Exception {
        byte[] body = manifest("network").getBytes(StandardCharsets.UTF_8);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/network", exchange -> respond(exchange, body));
        server.createContext("/fail", exchange -> {
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            DownloadSourceSnapshot official = DownloadSourceSnapshot.create(
                    DownloadSourceMode.OFFICIAL, "");
            VersionManifestService service = new VersionManifestService();

            ManifestFetchResult network = service.fetchManifestResult(
                    URI.create(base + "/network"),
                    tempDirectory.resolve("cache/network/version_manifest_v2.json"),
                    official);
            assertEquals(ManifestFetchResult.Origin.NETWORK, network.origin());
            assertEquals("network", network.manifest().latest().release());

            Path sourceCacheFile = tempDirectory.resolve(
                    "cache/source/version_manifest_v2.json");
            Path sourceCache = ManifestCachePaths.forSource(sourceCacheFile, official);
            Files.createDirectories(sourceCache.getParent());
            Files.writeString(sourceCache, manifest("source-cache"));
            ManifestFetchResult sourceFallback = service.fetchManifestResult(
                    URI.create(base + "/fail"), sourceCacheFile, official);
            assertEquals(ManifestFetchResult.Origin.SOURCE_CACHE, sourceFallback.origin());
            assertEquals("source-cache", sourceFallback.manifest().latest().release());

            Path legacyCacheFile = tempDirectory.resolve(
                    "cache/legacy/version_manifest_v2.json");
            Files.createDirectories(legacyCacheFile.getParent());
            Files.writeString(legacyCacheFile, manifest("legacy-cache"));
            ManifestFetchResult legacyFallback = service.fetchManifestResult(
                    URI.create(base + "/fail"), legacyCacheFile, official);
            assertEquals(ManifestFetchResult.Origin.LEGACY_CACHE, legacyFallback.origin());
            assertEquals("legacy-cache", legacyFallback.manifest().latest().release());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void offlineFallbackDoesNotAdvanceNetworkManifestSequence() {
        VersionManifest cached = new VersionManifest(
                new VersionManifest.Latest("cached", "cached"), List.of());
        VersionManifest valid = new VersionManifest(
                new VersionManifest.Latest("valid", "valid"), List.of());
        ManifestFetchResult fallback = new ManifestFetchResult(
                cached, ManifestFetchResult.Origin.SOURCE_CACHE);
        ManifestFetchResult legacyFallback = new ManifestFetchResult(
                cached, ManifestFetchResult.Origin.LEGACY_CACHE);
        ManifestFetchResult network = new ManifestFetchResult(
                valid, ManifestFetchResult.Origin.NETWORK);

        assertFalse(BackendDownloads.shouldPublishManifest(fallback, 2, 0, true));
        assertFalse(BackendDownloads.shouldPublishManifest(legacyFallback, 2, 0, true));
        assertTrue(BackendDownloads.shouldPublishManifest(network, 1, 0, true));
        assertFalse(BackendDownloads.shouldPublishManifest(network, 2, 2, true));
        assertFalse(BackendDownloads.shouldPublishManifest(network, 3, 0, false));
    }

    @Test
    void lateOldSourceResponseCannotOverwriteNewSameSourceCache() throws Exception {
        byte[] oldA = manifest("old-a").getBytes(StandardCharsets.UTF_8);
        byte[] newA = manifest("new-a").getBytes(StandardCharsets.UTF_8);
        byte[] bodyB = manifest("b").getBytes(StandardCharsets.UTF_8);
        AtomicInteger aCalls = new AtomicInteger();
        CountDownLatch firstAArrived = new CountDownLatch(1);
        CountDownLatch releaseFirstA = new CountDownLatch(1);
        ExecutorService serverExecutor = Executors.newCachedThreadPool();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(serverExecutor);
        server.createContext("/a/mc/game/version_manifest_v2.json", exchange -> {
            if (aCalls.incrementAndGet() == 1) {
                firstAArrived.countDown();
                try {
                    releaseFirstA.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                respond(exchange, oldA);
            } else {
                respond(exchange, newA);
            }
        });
        server.createContext("/b/mc/game/version_manifest_v2.json",
                exchange -> respond(exchange, bodyB));
        server.start();
        ExecutorService callers = Executors.newSingleThreadExecutor();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            Path legacyCache = tempDirectory.resolve("cache/version_manifest_v2.json");
            DownloadSourceSnapshot snapshotA = DownloadSourceSnapshot.create(
                    DownloadSourceMode.CUSTOM, base + "/a");
            DownloadSourceSnapshot snapshotB = DownloadSourceSnapshot.create(
                    DownloadSourceMode.CUSTOM, base + "/b");
            VersionManifestService service = new VersionManifestService();

            Future<VersionManifest> oldRequest = callers.submit(() ->
                    service.fetchManifestOrCache(
                            VersionManifestService.DEFAULT_MANIFEST_URI,
                            legacyCache, snapshotA));
            assertTrue(firstAArrived.await(5, TimeUnit.SECONDS), "旧 A 请求未到达服务端");
            assertEquals("b", service.fetchManifestOrCache(
                    VersionManifestService.DEFAULT_MANIFEST_URI, legacyCache, snapshotB)
                    .latest().release());
            assertEquals("new-a", service.fetchManifestOrCache(
                    VersionManifestService.DEFAULT_MANIFEST_URI, legacyCache, snapshotA)
                    .latest().release());

            releaseFirstA.countDown();
            assertEquals("old-a", oldRequest.get(10, TimeUnit.SECONDS).latest().release());
            Path cacheA = ManifestCachePaths.forSource(legacyCache, snapshotA);
            assertTrue(Files.readString(cacheA).contains("new-a"));
            assertFalse(Files.readString(cacheA).contains("old-a"));
            assertTrue(Files.readString(ManifestCachePaths.forSource(legacyCache, snapshotB))
                    .contains("\"b\""));
        } finally {
            releaseFirstA.countDown();
            callers.shutdownNow();
            server.stop(0);
            serverExecutor.shutdownNow();
        }
    }

    @Test
    void backendManifestCacheUsesSourceRevisionAndIgnoresLateOldFetch() throws Exception {
        byte[] bodyA = manifest("source-a").getBytes(StandardCharsets.UTF_8);
        byte[] bodyB = manifest("source-b").getBytes(StandardCharsets.UTF_8);
        CountDownLatch aArrived = new CountDownLatch(1);
        CountDownLatch releaseA = new CountDownLatch(1);
        AtomicInteger bRequests = new AtomicInteger();
        ExecutorService serverExecutor = Executors.newCachedThreadPool();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(serverExecutor);
        server.createContext("/a/mc/game/version_manifest_v2.json", exchange -> {
            aArrived.countDown();
            try {
                releaseA.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, bodyA);
        });
        server.createContext("/b/mc/game/version_manifest_v2.json", exchange -> {
            bRequests.incrementAndGet();
            respond(exchange, bodyB);
        });
        server.start();
        ExecutorService callers = Executors.newSingleThreadExecutor();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                    tempDirectory.resolve("data-revision"), tempDirectory.resolve("game-revision")))) {
                backend.start();
                BackendDownloads downloads = backend.downloads();
                downloads.setDownloadSource(DownloadSourceMode.CUSTOM, base + "/a");
                DownloadTaskSnapshot snapshotA = downloads.captureTaskSnapshot();
                Future<VersionManifest> oldFetch = callers.submit(() ->
                        downloads.fetchVersionManifest(snapshotA));
                assertTrue(aArrived.await(5, TimeUnit.SECONDS), "来源 A 清单请求未到达");

                downloads.setDownloadSource(DownloadSourceMode.CUSTOM, base + "/b");
                DownloadTaskSnapshot snapshotB = downloads.captureTaskSnapshot();
                assertEquals("source-b", downloads.fetchVersionManifest(snapshotB)
                        .latest().release());
                assertEquals(1, bRequests.get());

                releaseA.countDown();
                assertEquals("source-a", oldFetch.get(10, TimeUnit.SECONDS).latest().release());
                assertEquals("source-b", downloads.fetchVersionManifest(snapshotB)
                        .latest().release());
                assertEquals(1, bRequests.get());

                downloads.setDownloadConcurrency(3);
                downloads.setArchiveExtractionLimits(12, 4, 8);
                DownloadTaskSnapshot siblingUpdate = downloads.captureTaskSnapshot();
                assertEquals(snapshotB.sourceRevision(), siblingUpdate.sourceRevision());
                assertEquals("source-b", downloads.fetchVersionManifest(siblingUpdate)
                        .latest().release());
                assertEquals(1, bRequests.get());
            }
        } finally {
            releaseA.countDown();
            callers.shutdownNow();
            server.stop(0);
            serverExecutor.shutdownNow();
        }
    }

    @Test
    void externalSnapshotWithSameRevisionUsesItsOwnSourceAndDoesNotReplaceCurrentCache()
            throws Exception {
        byte[] bodyA = manifest("source-a").getBytes(StandardCharsets.UTF_8);
        byte[] bodyB = manifest("source-b").getBytes(StandardCharsets.UTF_8);
        AtomicInteger aRequests = new AtomicInteger();
        AtomicInteger bRequests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/a/mc/game/version_manifest_v2.json", exchange -> {
            aRequests.incrementAndGet();
            respond(exchange, bodyA);
        });
        server.createContext("/b/mc/game/version_manifest_v2.json", exchange -> {
            bRequests.incrementAndGet();
            respond(exchange, bodyB);
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            try (CAMLBackend first = new CAMLBackend(new BackendConfig(
                    tempDirectory.resolve("data-cross-a"), tempDirectory.resolve("game-cross-a")));
                 CAMLBackend second = new CAMLBackend(new BackendConfig(
                         tempDirectory.resolve("data-cross-b"),
                         tempDirectory.resolve("game-cross-b")))) {
                first.start();
                second.start();
                BackendDownloads downloadsA = first.downloads();
                BackendDownloads downloadsB = second.downloads();
                downloadsA.setDownloadSource(DownloadSourceMode.CUSTOM, base + "/a");
                downloadsB.setDownloadSource(DownloadSourceMode.CUSTOM, base + "/b");
                DownloadTaskSnapshot snapshotA = downloadsA.captureTaskSnapshot();
                DownloadTaskSnapshot snapshotB = downloadsB.captureTaskSnapshot();
                assertEquals(snapshotA.sourceRevision(), snapshotB.sourceRevision());

                assertEquals("source-a", downloadsA.fetchVersionManifest(snapshotA)
                        .latest().release());
                assertEquals(1, aRequests.get());
                assertEquals("source-b", downloadsA.fetchVersionManifest(snapshotB)
                        .latest().release());
                assertEquals(1, bRequests.get());
                assertEquals("source-a", downloadsA.fetchVersionManifest(snapshotA)
                        .latest().release());
                assertEquals(1, aRequests.get(), "外部快照不得替换当前后端的清单缓存");

                assertEquals("source-b", downloadsB.fetchVersionManifest(snapshotB)
                        .latest().release());
                assertEquals(2, bRequests.get());
                assertEquals("source-a", downloadsB.fetchVersionManifest(snapshotA)
                        .latest().release());
                assertEquals(2, aRequests.get());
                assertEquals("source-b", downloadsB.fetchVersionManifest(snapshotB)
                        .latest().release());
                assertEquals(2, bRequests.get(), "外部快照不得替换当前后端的清单缓存");
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void sameSourceLateManifestCannotOverwriteNewerMemoryCache() throws Exception {
        byte[] bodyOld = manifest("old").getBytes(StandardCharsets.UTF_8);
        byte[] bodyNew = manifest("new").getBytes(StandardCharsets.UTF_8);
        CountDownLatch firstArrived = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger requests = new AtomicInteger();
        ExecutorService serverExecutor = Executors.newCachedThreadPool();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(serverExecutor);
        server.createContext("/a/mc/game/version_manifest_v2.json", exchange -> {
            if (requests.incrementAndGet() == 1) {
                firstArrived.countDown();
                try {
                    releaseFirst.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                respond(exchange, bodyOld);
            } else {
                respond(exchange, bodyNew);
            }
        });
        server.start();
        ExecutorService callers = Executors.newFixedThreadPool(2);
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            Path dataDirectory = tempDirectory.resolve("data-same-source-memory");
            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                    dataDirectory, tempDirectory.resolve("game-same-source-memory")))) {
                backend.start();
                BackendDownloads downloads = backend.downloads();
                downloads.setDownloadSource(DownloadSourceMode.CUSTOM, base + "/a");
                DownloadTaskSnapshot snapshot = downloads.captureTaskSnapshot();

                Future<VersionManifest> slow = callers.submit(() ->
                        downloads.fetchVersionManifest(snapshot));
                assertTrue(firstArrived.await(5, TimeUnit.SECONDS), "旧请求未到达服务端");
                Future<VersionManifest> newer = callers.submit(() ->
                        downloads.fetchVersionManifest(snapshot));

                assertEquals("new", newer.get(10, TimeUnit.SECONDS).latest().release());
                releaseFirst.countDown();
                assertEquals("old", slow.get(10, TimeUnit.SECONDS).latest().release());

                assertEquals("new", downloads.fetchVersionManifest(snapshot)
                        .latest().release());
                assertEquals(2, requests.get(), "内存缓存命中不应重新请求版本清单");
                Path diskCache = ManifestCachePaths.forSource(
                        dataDirectory.resolve("cache/version_manifest_v2.json"),
                        snapshot.sources());
                assertTrue(Files.readString(diskCache).contains("new"));
                assertFalse(Files.readString(diskCache).contains("old"));
            }
        } finally {
            releaseFirst.countDown();
            callers.shutdownNow();
            server.stop(0);
            serverExecutor.shutdownNow();
        }
    }

    @Test
    void failedNewerManifestDoesNotBlockEarlierSuccessFromWritingDiskCache() throws Exception {
        byte[] body = manifest("slow-valid").getBytes(StandardCharsets.UTF_8);
        CountDownLatch firstArrived = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger requests = new AtomicInteger();
        ExecutorService serverExecutor = Executors.newCachedThreadPool();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(serverExecutor);
        server.createContext("/version_manifest_v2.json", exchange -> {
            if (requests.incrementAndGet() == 1) {
                firstArrived.countDown();
                try {
                    releaseFirst.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                respond(exchange, body);
            } else {
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
            }
        });
        server.start();
        ExecutorService callers = Executors.newFixedThreadPool(2);
        try {
            VersionManifestService service = new VersionManifestService();
            URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/version_manifest_v2.json");
            Path cacheFile = tempDirectory.resolve("cache/direct/version_manifest_v2.json");
            DownloadSourceSnapshot official = DownloadSourceSnapshot.create(
                    DownloadSourceMode.OFFICIAL, "");

            Future<VersionManifest> earlier = callers.submit(() ->
                    service.fetchManifestOrCache(uri, cacheFile, official));
            assertTrue(firstArrived.await(5, TimeUnit.SECONDS), "较早请求未到达服务端");
            Future<VersionManifest> failed = callers.submit(() ->
                    service.fetchManifestOrCache(uri, cacheFile, official));

            ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> failed.get(10, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof BackendException);
            assertEquals("network.httpError",
                    ((BackendException) failure.getCause()).error().code());

            releaseFirst.countDown();
            assertEquals("slow-valid", earlier.get(10, TimeUnit.SECONDS).latest().release());
            Path diskCache = ManifestCachePaths.forSource(cacheFile, official);
            assertTrue(Files.isRegularFile(diskCache));
            assertTrue(Files.readString(diskCache).contains("slow-valid"));
        } finally {
            releaseFirst.countDown();
            callers.shutdownNow();
            server.stop(0);
            serverExecutor.shutdownNow();
        }
    }

    private static String manifest(String release) {
        return """
                {
                  "latest": {"release": "%s", "snapshot": "%s"},
                  "versions": [{
                    "id": "%s",
                    "type": "release",
                    "url": "http://127.0.0.1:1/%s.json",
                    "releaseTime": "2026-01-01T00:00:00+00:00"
                  }]
                }
                """.formatted(release, release, release, release);
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, byte[] body)
            throws IOException {
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }
}
