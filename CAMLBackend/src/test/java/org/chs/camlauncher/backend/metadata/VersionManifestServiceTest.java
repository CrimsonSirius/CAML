package org.chs.camlauncher.backend.metadata;

import com.sun.net.httpserver.HttpServer;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.download.source.MirrorDownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.metadata.model.VersionInfo;
import org.chs.camlauncher.backend.metadata.model.VersionManifest;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionManifestServiceTest {
    @TempDir
    Path tempDirectory;

    @Test
    void fetchesManifestAndVersionInfo() throws Exception {
        String manifestJson = """
                {
                  "latest": {"release": "1.21.5", "snapshot": "25w14a"},
                  "versions": [
                    {
                      "id": "1.21.5",
                      "type": "release",
                      "url": "http://127.0.0.1:PORT/1.21.5.json",
                      "time": "2026-01-01T00:00:00+00:00",
                      "releaseTime": "2026-01-01T00:00:00+00:00",
                      "sha1": "SHA1",
                      "complianceLevel": 1
                    }
                  ]
                }
                """;
        String versionJson = """
                {
                  "id": "1.21.5",
                  "type": "release",
                  "mainClass": "net.minecraft.client.main.Main"
                }
                """;

        try (TestHttpServer server = new TestHttpServer()) {
            String versionSha1 = HashVerifier.sha1(versionJson.getBytes(StandardCharsets.UTF_8));
            server.handle("/version_manifest_v2.json", manifestJson
                    .replace("PORT", Integer.toString(server.port()))
                    .replace("SHA1", versionSha1));
            server.handle("/1.21.5.json", versionJson);

            VersionManifestService service = new VersionManifestService();
            VersionManifest manifest = service.fetchManifest(server.uri("/version_manifest_v2.json"));
            VersionInfo version = service.fetchVersionInfo(manifest.versions().getFirst());

            assertEquals("1.21.5", manifest.latest().release());
            assertEquals("1.21.5", version.id());
            assertEquals(1, manifest.versions().size());
        }
    }

    @Test
    void rejectsVersionJsonWithMismatchedSha1() throws Exception {
        String manifestJson = """
                {
                  "latest": {"release": "1.21.5", "snapshot": "25w14a"},
                  "versions": [{
                    "id": "1.21.5",
                    "type": "release",
                    "url": "http://127.0.0.1:PORT/1.21.5.json",
                    "releaseTime": "2026-01-01T00:00:00+00:00",
                    "sha1": "0000000000000000000000000000000000000000"
                  }]
                }
                """;
        String versionJson = """
                {
                  "id": "1.21.5",
                  "type": "release",
                  "mainClass": "net.minecraft.client.main.Main"
                }
                """;

        try (TestHttpServer server = new TestHttpServer()) {
            server.handle("/version_manifest_v2.json", manifestJson.replace(
                    "PORT", Integer.toString(server.port())));
            server.handle("/1.21.5.json", versionJson);

            VersionManifestService service = new VersionManifestService();
            VersionManifest manifest = service.fetchManifest(
                    server.uri("/version_manifest_v2.json"));

            BackendException exception = assertThrows(BackendException.class,
                    () -> service.fetchVersionInfo(manifest.versions().getFirst()));
            assertEquals("metadata.versionJsonHashMismatch", exception.error().code());
        }
    }

    @Test
    void fallsBackToCachedManifestWhenFetchFails() throws Exception {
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
        Path cacheFile = tempDirectory.resolve("cache/version_manifest_v2.json");

        try (TestHttpServer server = new TestHttpServer()) {
            server.handle("/version_manifest_v2.json", manifestJson);
            VersionManifestService service = new VersionManifestService(
                    HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                    new MetadataService()
            );

            service.fetchManifestOrCache(server.uri("/version_manifest_v2.json"), cacheFile);
            assertTrue(Files.isRegularFile(cacheFile));

            VersionManifest cached = service.fetchManifestOrCache(
                    URI.create("http://127.0.0.1:1/version_manifest_v2.json"),
                    cacheFile
            );
            assertEquals("1.21.5", cached.latest().release());
        }
    }

    @Test
    void usesConfiguredMirrorForManifest() throws Exception {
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
        Path cacheFile = tempDirectory.resolve("cache/version_manifest_v2.json");

        try (TestHttpServer server = new TestHttpServer()) {
            server.handle("/mc/game/version_manifest_v2.json", manifestJson);
            VersionManifestService service = new VersionManifestService();
            service.setSources(List.of(new MirrorDownloadSource(
                    "http://127.0.0.1:" + server.port())));

            VersionManifest manifest = service.fetchManifestOrCache(
                    VersionManifestService.DEFAULT_MANIFEST_URI,
                    cacheFile
            );

            assertEquals("1.21.5", manifest.latest().release());
            assertTrue(Files.isRegularFile(cacheFile));
        }
    }

    @Test
    void explicitSnapshotIgnoresProviderAndServesAllMetadataMethods() throws Exception {
        String manifestJson = """
                {
                  "latest": {"release": "1.21.5", "snapshot": "25w14a"},
                  "versions": [{
                    "id": "1.21.5",
                    "type": "release",
                    "url": "https://piston-meta.mojang.com/version.json",
                    "time": "2026-01-01T00:00:00+00:00",
                    "releaseTime": "2026-01-01T00:00:00+00:00",
                    "sha1": "SHA1"
                  }]
                }
                """;
        String versionJson = """
                {"id":"1.21.5","type":"release","mainClass":"net.minecraft.client.main.Main"}
                """;
        byte[] versionBytes = versionJson.getBytes(StandardCharsets.UTF_8);

        try (TestHttpServer server = new TestHttpServer()) {
            String versionSha1 = HashVerifier.sha1(versionBytes);
            server.handle("/a/mc/game/version_manifest_v2.json",
                    manifestJson.replace("SHA1", versionSha1));
            server.handleBytes("/a/version.json", versionBytes);
            server.handle("/b/mc/game/version_manifest_v2.json", "<html>bad</html>");
            server.handleBytes("/b/version.json",
                    "<html>bad</html>".getBytes(StandardCharsets.UTF_8));

            DownloadSourceProvider provider = DownloadSourceProvider.ofSources(List.of(
                    new MirrorDownloadSource("http://127.0.0.1:" + server.port() + "/b")));
            DownloadSourceSnapshot snapshotA = DownloadSourceSnapshot.of(
                    DownloadSourceMode.OFFICIAL,
                    "",
                    List.of(new MirrorDownloadSource(
                            "http://127.0.0.1:" + server.port() + "/a"))
            );
            VersionManifestService service = new VersionManifestService(provider);

            VersionManifest manifest = service.fetchManifest(
                    VersionManifestService.DEFAULT_MANIFEST_URI, snapshotA);
            VersionManifest.Version version = manifest.versions().getFirst();
            String raw = service.fetchVersionJson(version, snapshotA);
            VersionInfo byVersion = service.fetchVersionInfo(version, snapshotA);
            VersionInfo byUri = service.fetchVersionInfo(
                    URI.create("https://piston-meta.mojang.com/version.json"), snapshotA);
            Path cacheFile = tempDirectory.resolve("cache/explicit/version_manifest_v2.json");
            VersionManifest cached = service.fetchManifestOrCache(
                    VersionManifestService.DEFAULT_MANIFEST_URI, cacheFile, snapshotA);

            assertEquals("1.21.5", manifest.latest().release());
            assertEquals("1.21.5", byVersion.id());
            assertEquals("1.21.5", byUri.id());
            assertTrue(raw.contains("\"id\":\"1.21.5\""));
            assertEquals("1.21.5", cached.latest().release());
            assertTrue(Files.isRegularFile(ManifestCachePaths.forSource(cacheFile, snapshotA)));
            assertFalse(Files.exists(cacheFile));
        }
    }

    @Test
    void switchesToNextSourceWhenFirstSourceReturnsInvalidJson() throws Exception {
        String goodManifest = """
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
        Path cacheFile = tempDirectory.resolve("cache/version_manifest_v2.json");

        try (TestHttpServer server = new TestHttpServer()) {
            server.handle("/bad.json", "<html>not json</html>");
            server.handle("/good.json", goodManifest);
            VersionManifestService service = new VersionManifestService();
            service.setSources(List.of(
                    fixedSource(server.uri("/bad.json")),
                    fixedSource(server.uri("/good.json"))
            ));

            VersionManifest manifest = service.fetchManifestOrCache(
                    server.uri("/manifest.json"), cacheFile);

            assertEquals("1.21.5", manifest.latest().release());
            assertTrue(Files.readString(cacheFile).contains("1.21.5"));
        }
    }

    @Test
    void doesNotOverwriteCacheWhenAllResponsesAreInvalid() throws Exception {
        String cachedManifest = """
                {
                  "latest": {"release": "cached", "snapshot": "cached"},
                  "versions": [{
                    "id": "cached",
                    "type": "release",
                    "url": "http://127.0.0.1:1/cached.json",
                    "releaseTime": "2020-01-01T00:00:00+00:00"
                  }]
                }
                """;
        Path cacheFile = tempDirectory.resolve("cache/version_manifest_v2.json");
        Files.createDirectories(cacheFile.getParent());
        Files.writeString(cacheFile, cachedManifest);

        try (TestHttpServer server = new TestHttpServer()) {
            server.handle("/bad.json", "<html>bad</html>");
            VersionManifestService service = new VersionManifestService();
            service.setSources(List.of(fixedSource(server.uri("/bad.json"))));

            VersionManifest manifest = service.fetchManifestOrCache(
                    server.uri("/bad.json"), cacheFile);

            assertEquals("cached", manifest.latest().release());
            assertEquals(cachedManifest, Files.readString(cacheFile));
        }
    }

    @Test
    void retriesWhenRequestTimesOut() throws Exception {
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
        Path cacheFile = tempDirectory.resolve("cache/version_manifest_v2.json");

        try (TestHttpServer server = new TestHttpServer()) {
            server.server.createContext("/slow", exchange -> {
                if (requests.incrementAndGet() == 1) {
                    try {
                        Thread.sleep(1200);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                try {
                    exchange.sendResponseHeaders(200, body.length);
                    try (OutputStream output = exchange.getResponseBody()) {
                        output.write(body);
                    }
                } catch (IOException ignored) {
                    // 第一次请求可能已被客户端取消。
                }
            });

            VersionManifestService service = new VersionManifestService(
                    HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build(),
                    new MetadataService(),
                    Duration.ofMillis(200),
                    2
            );
            VersionManifest manifest = service.fetchManifestOrCache(
                    server.uri("/slow"), cacheFile);

            assertEquals("1.21.5", manifest.latest().release());
            assertTrue(requests.get() >= 2);
        }
    }

    @Test
    void followsRedirectsManually() throws Exception {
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
        Path cacheFile = tempDirectory.resolve("cache/version_manifest_v2.json");

        try (TestHttpServer server = new TestHttpServer()) {
            server.redirect("/redirect", "/manifest.json");
            server.handle("/manifest.json", manifestJson);

            VersionManifest manifest = new VersionManifestService().fetchManifestOrCache(
                    server.uri("/redirect"), cacheFile);

            assertEquals("1.21.5", manifest.latest().release());
        }
    }

    /**
     * SHA-1 必须覆盖服务器发回的原始字节。
     *
     * <p>历史实现先按 UTF-8 解码再重新编码求哈希：只要响应里有非法 UTF-8 序列
     * （被替换成 U+FFFD），重编码结果就与原始字节不同，于是产生假的
     * {@code metadata.versionJsonHashMismatch}，把所有下载源都判死。</p>
     */
    @Test
    void verifiesVersionJsonHashOverRawBytes() throws Exception {
        String manifestTemplate = """
                {
                  "latest": {"release": "1.21.5", "snapshot": "25w14a"},
                  "versions": [{
                    "id": "1.21.5",
                    "type": "release",
                    "url": "http://127.0.0.1:PORT/1.21.5.json",
                    "releaseTime": "2026-01-01T00:00:00+00:00",
                    "sha1": "SHA1"
                  }]
                }
                """;
        String versionJson = """
                {"id":"1.21.5","type":"release","mainClass":"net.minecraft.client.main.Main"}
                """;
        byte[] body = versionJson.getBytes(StandardCharsets.UTF_8);
        // 把一个 ASCII 字符换成 0xFF：这是非法的 UTF-8 起始字节，解码后变成 U+FFFD，
        // 于是“解码再编码”的字节流和原始字节流不再相同。
        body[versionJson.indexOf("Main")] = (byte) 0xFF;

        try (TestHttpServer server = new TestHttpServer()) {
            String sha1 = HashVerifier.sha1(body);
            server.handle("/version_manifest_v2.json", manifestTemplate
                    .replace("PORT", Integer.toString(server.port()))
                    .replace("SHA1", sha1));
            server.handleBytes("/1.21.5.json", body);

            VersionManifestService service = new VersionManifestService();
            VersionManifest manifest = service.fetchManifest(
                    server.uri("/version_manifest_v2.json"));

            try {
                service.fetchVersionJson(manifest.versions().getFirst());
            } catch (BackendException e) {
                assertNotEquals("metadata.versionJsonHashMismatch", e.error().code(),
                        "非法 UTF-8 字节不应导致 hash mismatch");
            }
        }
    }

    @Test
    void errorArgumentsHideQueryParametersWhileRequestKeepsThem() throws Exception {
        AtomicReference<String> rawQuery = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/manifest", exchange -> {
            rawQuery.set(exchange.getRequestURI().getRawQuery());
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            URI uri = URI.create("http://127.0.0.1:" + port
                    + "/manifest?token=TEST_MARKER");
            DownloadSourceSnapshot sources = DownloadSourceSnapshot.create(
                    DownloadSourceMode.OFFICIAL, "");
            VersionManifestService service = new VersionManifestService();

            BackendException error = assertThrows(BackendException.class,
                    () -> service.fetchManifestOrCache(uri,
                            tempDirectory.resolve("cache/query.json"), sources));

            assertEquals("network.httpError", error.error().code());
            assertFalse(error.error().args().stream()
                    .anyMatch(value -> value.contains("TEST_MARKER")));
            assertTrue(error.error().args().contains(
                    "http://127.0.0.1:" + port + "/manifest"));
            assertEquals("token=TEST_MARKER", rawQuery.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void invalidRedirectLocationDoesNotLeakQueryParameterIntoLogs() throws Exception {
        try (TestHttpServer server = new TestHttpServer()) {
            server.redirect("/redirect", "/bad link?token=REDIRECT_MARKER");
            server.redirect("/network-redirect",
                    "//user:USER_MARKER@127.0.0.1/bad link?token=REDIRECT_MARKER");
            LoggerContext context = LoggerContext.getContext(false);
            Configuration configuration = context.getConfiguration();
            PatternLayout layout = PatternLayout.newBuilder()
                    .setPattern("%level %logger{36} %msg%n%throwable")
                    .setConfiguration(configuration)
                    .build();
            String appenderName = "redirect-log-capture";
            StringBuilder captured = new StringBuilder();
            AbstractAppender appender = new AbstractAppender(
                    appenderName, null, layout, false, Property.EMPTY_ARRAY) {
                @Override
                public void append(LogEvent event) {
                    captured.append(layout.toSerializable(event));
                }
            };
            appender.start();
            String loggerName = VersionManifestService.class.getName();
            LoggerConfig previous = configuration.getLoggers().get(loggerName);
            LoggerConfig loggerConfig = new LoggerConfig(loggerName, Level.WARN, false);
            loggerConfig.addAppender(appender, Level.WARN, null);
            configuration.addLogger(loggerName, loggerConfig);
            context.updateLoggers();
            try {
                DownloadSourceSnapshot official = DownloadSourceSnapshot.create(
                        DownloadSourceMode.OFFICIAL, "");
                VersionManifestService service = new VersionManifestService();

                IOException failure = assertThrows(IOException.class,
                        () -> service.fetchManifestResult(
                                server.uri("/redirect"),
                                tempDirectory.resolve("cache/redirect.json"),
                                official));
                IOException networkPathFailure = assertThrows(IOException.class,
                        () -> service.fetchManifestResult(
                                server.uri("/network-redirect"),
                                tempDirectory.resolve("cache/network-redirect.json"),
                                official));

                assertTrue(failure.getMessage().contains("Invalid version manifest"));
                assertTrue(networkPathFailure.getMessage().contains("Invalid version manifest"));
                String logs = captured.toString();
                assertTrue(logs.contains("Invalid version manifest from http://127.0.0.1:"
                        + server.port() + "/redirect"));
                assertTrue(logs.contains("Invalid redirect location /bad link"));
                assertTrue(logs.contains("Invalid redirect location //127.0.0.1/bad link"));
                assertTrue(logs.contains("IllegalArgumentException"));
                assertTrue(logs.contains("URISyntaxException"));
                assertTrue(logs.contains(
                        "at org.chs.camlauncher.backend.metadata.VersionManifestService"));
                assertFalse(logs.contains("REDIRECT_MARKER"));
                assertFalse(logs.contains("USER_MARKER"));
            } finally {
                configuration.removeLogger(loggerName);
                if (previous != null) {
                    configuration.addLogger(loggerName, previous);
                }
                appender.stop();
                context.updateLoggers();
            }
        }
    }

    private static final class TestHttpServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "version-manifest-test-http");
            thread.setDaemon(true);
            return thread;
        });

        private TestHttpServer() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
            server.start();
        }

        private void handle(String path, String body) {
            handleBytes(path, body.getBytes(StandardCharsets.UTF_8));
        }

        private void handleBytes(String path, byte[] bytes) {
            server.createContext(path, exchange -> {
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(bytes);
                }
            });
        }

        private void redirect(String path, String location) {
            server.createContext(path, exchange -> {
                exchange.getResponseHeaders().add("Location", location);
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
            });
        }

        private int port() {
            return server.getAddress().getPort();
        }

        private URI uri(String path) {
            return URI.create("http://127.0.0.1:" + port() + path);
        }

        @Override
        public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }

    private static DownloadSource fixedSource(URI uri) {
        return new DownloadSource() {
            @Override
            public String name() {
                return "fixed";
            }

            @Override
            public List<URI> candidates(URI original) {
                return List.of(uri);
            }
        };
    }
}
