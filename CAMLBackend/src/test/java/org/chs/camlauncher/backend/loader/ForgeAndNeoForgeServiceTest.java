package org.chs.camlauncher.backend.loader;

import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.download.source.MirrorDownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.loader.forge.ForgeService;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.forge.ForgeVersionFactory;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeService;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersion;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForgeAndNeoForgeServiceTest {

    @Test
    void filtersAndOrdersForgeAndNeoForgeVersions() throws Exception {
        String forgeXml = """
                <metadata><versioning><versions>
                  <version>1.20.1-47.3.0</version>
                  <version>1.19.2-43.0.0</version>
                  <version>1.20.1-47.4.0</version>
                </versions></versioning></metadata>
                """;
        String neoForgeXml = """
                <metadata><versioning><versions>
                  <version>20.2.85-beta</version>
                  <version>20.1.0</version>
                  <version>20.2.86</version>
                  <version>20.0.1</version>
                  <version>21.1.0</version>
                </versions></versioning></metadata>
                """;

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        Map<String, byte[]> installerJars = new HashMap<>();
        installerJars.put("20.2.85-beta", installerJar("20.2.85-beta", "1.20.2"));
        installerJars.put("20.2.86", installerJar("20.2.86", "1.20.2"));
        installerJars.put("20.1.0", installerJar("20.1.0", "1.20.1"));
        installerJars.put("20.0.1", installerJar("20.0.1", "1.20"));
        installerJars.put("21.1.0", installerJar("21.1.0", "1.21.1"));

        server.createContext("/forge.xml", exchange -> respond(exchange, forgeXml));
        server.createContext("/neoforge.xml", exchange -> respond(exchange, neoForgeXml));
        server.createContext("/neoforge/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String filename = path.substring(path.lastIndexOf('/') + 1);
            String version = filename.substring("neoforge-".length(),
                    filename.length() - "-installer.jar".length());
            byte[] body = installerJars.get(version);
            if (body == null) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            respondRange(exchange, body);
        });
        server.start();

        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            ForgeService forgeService = new ForgeService(
                    new MavenMetadataClient(),
                    URI.create(base + "forge.xml"),
                    base + "forge/"
            );
            NeoForgeService neoForgeService = new NeoForgeService(
                    new MavenMetadataClient(),
                    URI.create(base + "neoforge.xml"),
                    base + "neoforge/"
            );

            List<ForgeVersion> forge = forgeService.fetchVersions("1.20.1");
            assertEquals(2, forge.size());
            assertEquals("47.4.0", forge.getFirst().version());
            assertEquals("1.20.1-forge-47.4.0", forge.getFirst().versionId());
            assertEquals(
                    base + "forge/1.20.1-47.4.0/forge-1.20.1-47.4.0-installer.jar",
                    forge.getFirst().installerUri().toString()
            );

            List<NeoForgeVersion> neoForge = neoForgeService.fetchVersions("1.20.2");
            assertEquals(2, neoForge.size());
            assertEquals("20.2.86", neoForge.getFirst().version());
            assertEquals("neoforge-20.2.86", neoForge.getFirst().versionId());
            assertEquals(
                    base + "neoforge/20.2.86/neoforge-20.2.86-installer.jar",
                    neoForge.getFirst().installerUri().toString()
            );

            List<NeoForgeVersion> baseVersion = neoForgeService.fetchVersions("1.20");
            assertEquals(1, baseVersion.size());
            assertEquals("20.0.1", baseVersion.getFirst().version());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void fetchesForgeMetadataFromMirror() throws Exception {
        String forgeXml = """
                <metadata><versioning><versions>
                  <version>1.20.1-47.4.0</version>
                </versions></versioning></metadata>
                """;
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/maven/net/minecraftforge/forge/maven-metadata.xml",
                exchange -> respond(exchange, forgeXml));
        server.start();

        try {
            ForgeService service = new ForgeService();
            service.setSources(List.of(new MirrorDownloadSource(
                    "http://127.0.0.1:" + server.getAddress().getPort())));

            List<ForgeVersion> versions = service.fetchVersions("1.20.1");

            assertEquals(1, versions.size());
            assertEquals("47.4.0", versions.getFirst().version());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void fetchesLoaderListsFromBmclJsonApi() throws Exception {
        String forgeJson = """
                [
                  {"version":"52.0.0","files":[{"category":"installer","format":"jar"}]},
                  {"version":"52.1.21","files":[{"category":"installer","format":"jar"}]}
                ]
                """;
        String neoForgeJson = """
                [
                  {"version":"21.1.1","mcversion":"1.21.1"},
                  {"version":"21.1.265","mcversion":"1.21.1"},
                  {"version":"21.2.0","mcversion":"1.21.2"}
                ]
                """;

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/forge/minecraft/1.21.1", exchange -> respond(exchange, forgeJson));
        server.createContext("/neoforge/list/1.21.1", exchange -> respond(exchange, neoForgeJson));
        server.start();

        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            ForgeService forgeService = new ForgeService();
            forgeService.setSourceMode(DownloadSourceMode.CUSTOM, base);
            NeoForgeService neoForgeService = new NeoForgeService();
            neoForgeService.setSourceMode(DownloadSourceMode.CUSTOM, base);

            List<ForgeVersion> forge = forgeService.fetchVersions("1.21.1");
            assertEquals(2, forge.size());
            assertEquals("52.1.21", forge.getFirst().version());

            List<NeoForgeVersion> neoForge = neoForgeService.fetchVersions("1.21.1");
            assertEquals(2, neoForge.size());
            assertEquals("21.1.265", neoForge.getFirst().version());
            assertEquals(
                    "https://maven.neoforged.net/releases/net/neoforged/neoforge/"
                            + "21.1.265/neoforge-21.1.265-installer.jar",
                    neoForge.getFirst().installerUri().toString()
            );
        } finally {
            server.stop(0);
        }
    }

    @Test
    void fallsBackToNextSourceWhenForgeMetadataIsEmpty() throws Exception {
        String emptyXml = """
                <metadata><versioning><versions></versions></versioning></metadata>
                """;
        String forgeXml = """
                <metadata><versioning><versions>
                  <version>1.20.1-47.4.0</version>
                </versions></versioning></metadata>
                """;

        HttpServer emptyServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        emptyServer.createContext("/maven/net/minecraftforge/forge/maven-metadata.xml",
                exchange -> respond(exchange, emptyXml));
        emptyServer.start();
        HttpServer dataServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        dataServer.createContext("/maven/net/minecraftforge/forge/maven-metadata.xml",
                exchange -> respond(exchange, forgeXml));
        dataServer.start();

        try {
            ForgeService service = new ForgeService();
            service.setSources(List.of(
                    new MirrorDownloadSource(serverRoot(emptyServer)),
                    new MirrorDownloadSource(serverRoot(dataServer))
            ));

            List<ForgeVersion> versions = service.fetchVersions("1.20.1");

            assertEquals(1, versions.size());
            assertEquals("47.4.0", versions.getFirst().version());
        } finally {
            emptyServer.stop(0);
            dataServer.stop(0);
        }
    }

    @Test
    void fallsBackToNextSourceWhenNeoForgeMetadataHasNoMatchingVersion() throws Exception {
        String otherVersionXml = """
                <metadata><versioning><versions>
                  <version>21.1.0</version>
                </versions></versioning></metadata>
                """;
        String matchingVersionXml = """
                <metadata><versioning><versions>
                  <version>20.2.85</version>
                </versions></versioning></metadata>
                """;

        HttpServer staleServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        staleServer.createContext("/maven/net/neoforged/neoforge/maven-metadata.xml",
                exchange -> respond(exchange, otherVersionXml));
        staleServer.start();
        HttpServer dataServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        dataServer.createContext("/maven/net/neoforged/neoforge/maven-metadata.xml",
                exchange -> respond(exchange, matchingVersionXml));
        dataServer.start();

        try {
            NeoForgeService service = new NeoForgeService();
            service.setSources(List.of(
                    new MirrorDownloadSource(serverRoot(staleServer)),
                    new MirrorDownloadSource(serverRoot(dataServer))
            ));

            List<NeoForgeVersion> versions = service.fetchVersions("1.20.2");

            assertEquals(1, versions.size());
            assertEquals("20.2.85", versions.getFirst().version());
        } finally {
            staleServer.stop(0);
            dataServer.stop(0);
        }
    }

    @Test
    void queriesLegacyForgeMavenForNeoForge1201() throws Exception {
        String legacyXml = """
                <metadata><versioning><versions>
                  <version>1.20.1-47.1.105</version>
                  <version>1.20.1-forge-47.1.106</version>
                </versions></versioning></metadata>
                """;

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/maven/net/neoforged/forge/maven-metadata.xml",
                exchange -> respond(exchange, legacyXml));
        server.start();

        try {
            NeoForgeService service = new NeoForgeService();
            service.setSources(List.of(new MirrorDownloadSource(serverRoot(server))));

            List<NeoForgeVersion> versions = service.fetchVersions("1.20.1");

            assertEquals(2, versions.size());
            assertEquals("47.1.106", versions.getFirst().version());
            assertEquals("neoforge-47.1.106", versions.getFirst().versionId());
            assertEquals(
                    "https://maven.neoforged.net/releases/net/neoforged/forge/"
                            + "1.20.1-47.1.106/forge-1.20.1-47.1.106-installer.jar",
                    versions.getFirst().installerUri().toString()
            );
        } finally {
            server.stop(0);
        }
    }

    @Test
    void buildsLegacyInstallerUrisFromBmclApiVersions() throws Exception {
        String legacyJson = """
                [
                  {"version":"47.1.5","rawVersion":"1.20.1-47.1.5","mcversion":"1.20.1"},
                  {"version":"1.20.1-47.1.106","rawVersion":"1.20.1-forge-47.1.106","mcversion":"1.20.1"}
                ]
                """;

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/neoforge/list/1.20.1", exchange -> respond(exchange, legacyJson));
        server.start();

        try {
            NeoForgeService service = new NeoForgeService();
            service.setSourceMode(DownloadSourceMode.CUSTOM, serverRoot(server));

            List<NeoForgeVersion> versions = service.fetchVersions("1.20.1");

            assertEquals(2, versions.size());
            assertEquals("47.1.106", versions.getFirst().version());
            assertEquals(
                    "https://maven.neoforged.net/releases/net/neoforged/forge/"
                            + "1.20.1-47.1.106/forge-1.20.1-47.1.106-installer.jar",
                    versions.getFirst().installerUri().toString()
            );
            assertEquals("47.1.5", versions.getLast().version());
            assertEquals(
                    "https://maven.neoforged.net/releases/net/neoforged/forge/"
                            + "1.20.1-47.1.5/forge-1.20.1-47.1.5-installer.jar",
                    versions.getLast().installerUri().toString()
            );
        } finally {
            server.stop(0);
        }
    }

    @Test
    void fallsBackToMavenWhenBmclApiReturnsEmptyList() throws Exception {
        String forgeXml = """
                <metadata><versioning><versions>
                  <version>1.21.1-52.0.0</version>
                </versions></versioning></metadata>
                """;
        String neoForgeXml = """
                <metadata><versioning><versions>
                  <version>21.1.265</version>
                </versions></versioning></metadata>
                """;

        HttpServer apiServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        apiServer.createContext("/forge/minecraft/1.21.1", exchange -> respond(exchange, "[]"));
        apiServer.createContext("/neoforge/list/1.21.1", exchange -> respond(exchange, "[]"));
        apiServer.start();
        HttpServer metadataServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        metadataServer.createContext("/forge.xml", exchange -> respond(exchange, forgeXml));
        metadataServer.createContext("/neoforge.xml", exchange -> respond(exchange, neoForgeXml));
        metadataServer.start();

        try {
            String metadataBase = serverRoot(metadataServer);
            ForgeService forgeService = new ForgeService(
                    new MavenMetadataClient(),
                    URI.create(metadataBase + "forge.xml"),
                    metadataBase + "forge/"
            );
            forgeService.setSourceMode(DownloadSourceMode.CUSTOM, serverRoot(apiServer));
            NeoForgeService neoForgeService = new NeoForgeService(
                    new MavenMetadataClient(),
                    URI.create(metadataBase + "neoforge.xml"),
                    metadataBase + "neoforge/"
            );
            neoForgeService.setSourceMode(DownloadSourceMode.CUSTOM, serverRoot(apiServer));

            List<ForgeVersion> forge = forgeService.fetchVersions("1.21.1");
            assertEquals(1, forge.size());
            assertEquals("52.0.0", forge.getFirst().version());

            List<NeoForgeVersion> neoForge = neoForgeService.fetchVersions("1.21.1");
            assertEquals(1, neoForge.size());
            assertEquals("21.1.265", neoForge.getFirst().version());
        } finally {
            apiServer.stop(0);
            metadataServer.stop(0);
        }
    }

    @Test
    void explicitSnapshotDrivesApiQueriesAndMavenFallbackForForgeAndNeoForge()
            throws Exception {
        String legacyNeoJson = """
                [
                  {"version":"47.1.5","rawVersion":"1.20.1-47.1.5","mcversion":"1.20.1"},
                  {"version":"1.20.1-47.1.106","rawVersion":"1.20.1-forge-47.1.106","mcversion":"1.20.1"}
                ]
                """;
        String modernNeoJson = """
                [{"version":"21.1.265","mcversion":"1.21.1"}]
                """;
        String forgeApiJson = """
                [{"version":"47.4.27","files":[{"category":"installer","format":"jar"}]}]
                """;
        String forgeXml = """
                <metadata><versioning><versions>
                  <version>1.21.1-52.0.0</version>
                </versions></versioning></metadata>
                """;
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chosen/forge/minecraft/1.20.1",
                exchange -> respond(exchange, forgeApiJson));
        server.createContext("/chosen/forge/minecraft/1.21.1",
                exchange -> respond(exchange, "[]"));
        server.createContext("/chosen/neoforge/list/1.20.1",
                exchange -> respond(exchange, legacyNeoJson));
        server.createContext("/chosen/neoforge/list/1.21.1",
                exchange -> respond(exchange, modernNeoJson));
        server.createContext("/maven/net/minecraftforge/forge/maven-metadata.xml",
                exchange -> respond(exchange, forgeXml));
        server.start();
        try {
            String base = serverRoot(server);
            DownloadSourceProvider wrongProvider = new DownloadSourceProvider(
                    DownloadSourceMode.CUSTOM, base + "wrong");
            DownloadSourceSnapshot apiSources = DownloadSourceSnapshot.of(
                    DownloadSourceMode.CUSTOM, base + "chosen", List.of());
            DownloadSourceSnapshot fallbackSources = DownloadSourceSnapshot.of(
                    DownloadSourceMode.CUSTOM, base + "chosen",
                    List.of(new MirrorDownloadSource(base)));
            ForgeService forgeService = new ForgeService(wrongProvider);
            NeoForgeService neoForgeService = new NeoForgeService(wrongProvider);

            ForgeVersion forge = forgeService.fetchVersions("1.20.1", apiSources).getFirst();
            assertEquals("47.4.27", forge.version());
            ForgeVersion fallback = forgeService.fetchVersions("1.21.1", fallbackSources).getFirst();
            assertEquals("52.0.0", fallback.version());

            List<NeoForgeVersion> legacy = neoForgeService.fetchVersions("1.20.1", apiSources);
            assertEquals("47.1.106", legacy.getFirst().version());
            assertEquals(
                    "https://maven.neoforged.net/releases/net/neoforged/forge/"
                            + "1.20.1-47.1.106/forge-1.20.1-47.1.106-installer.jar",
                    legacy.getFirst().installerUri().toString()
            );
            NeoForgeVersion modern = neoForgeService.fetchVersions("1.21.1", apiSources).getFirst();
            assertEquals("21.1.265", modern.version());
            assertEquals(
                    "https://maven.neoforged.net/releases/net/neoforged/neoforge/"
                            + "21.1.265/neoforge-21.1.265-installer.jar",
                    modern.installerUri().toString()
            );

            ForgeVersionFactory factory = new ForgeVersionFactory();
            assertEquals(factory.create("1.20.1", "47.4.27"),
                    factory.create("1.20.1", "1.20.1-47.4.27"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void legacyFetchVersionsKeepsEntrySourceSnapshotAcrossMavenFallback() throws Exception {
        String metadataA = """
                <metadata><versioning><versions>
                  <version>1.20.1-47.4.0</version>
                </versions></versioning></metadata>
                """;
        String metadataB = """
                <metadata><versioning><versions>
                  <version>1.20.1-47.5.0</version>
                </versions></versioning></metadata>
                """;
        CountDownLatch apiArrived = new CountDownLatch(1);
        CountDownLatch releaseApi = new CountDownLatch(1);
        AtomicInteger metadataACalls = new AtomicInteger();
        AtomicInteger metadataBCalls = new AtomicInteger();
        ExecutorService serverExecutor = Executors.newCachedThreadPool();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(serverExecutor);
        server.createContext("/a/forge/minecraft/1.20.1", exchange -> {
            apiArrived.countDown();
            try {
                releaseApi.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, "[]");
        });
        server.createContext("/a/maven/net/minecraftforge/forge/maven-metadata.xml", exchange -> {
            metadataACalls.incrementAndGet();
            respond(exchange, metadataA);
        });
        server.createContext("/b/forge/minecraft/1.20.1", exchange -> respond(exchange, "[]"));
        server.createContext("/b/maven/net/minecraftforge/forge/maven-metadata.xml", exchange -> {
            metadataBCalls.incrementAndGet();
            respond(exchange, metadataB);
        });
        server.start();
        ExecutorService caller = Executors.newSingleThreadExecutor();
        try {
            String base = serverRoot(server);
            DownloadSourceProvider provider = new DownloadSourceProvider(
                    DownloadSourceMode.CUSTOM, base + "a");
            ForgeService service = new ForgeService(provider);
            Future<List<ForgeVersion>> future = caller.submit(
                    () -> service.fetchVersions("1.20.1"));
            assertTrue(apiArrived.await(5, TimeUnit.SECONDS), "旧入口未查询来源 A API");
            provider.update(DownloadSourceMode.CUSTOM, base + "b");
            releaseApi.countDown();

            List<ForgeVersion> versions = future.get(10, TimeUnit.SECONDS);
            assertEquals("47.4.0", versions.getFirst().version());
            assertEquals(1, metadataACalls.get());
            assertEquals(0, metadataBCalls.get());
        } finally {
            releaseApi.countDown();
            caller.shutdownNow();
            server.stop(0);
            serverExecutor.shutdownNow();
        }
    }

    @Test
    void apiErrorsHideQueryParametersWhileRequestsKeepThem() throws Exception {
        AtomicReference<String> lastQuery = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/empty", exchange -> {
            lastQuery.set(exchange.getRequestURI().getRawQuery());
            respond(exchange, "[]");
        });
        server.createContext("/error", exchange -> {
            lastQuery.set(exchange.getRequestURI().getRawQuery());
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.start();
        try {
            String base = serverRoot(server);
            URI metadata = URI.create(base + "metadata.xml");
            MavenLoaderService<ForgeVersion> forge = new ForgeService(
                    new MavenMetadataClient(), metadata, base + "maven/");
            MavenLoaderService<NeoForgeVersion> neoForge = new NeoForgeService(
                    new MavenMetadataClient(), metadata, base + "maven/");
            String emptyRoot = base + "empty?token=TEST_MARKER";

            IOException forgeError = assertThrows(IOException.class,
                    () -> forge.fetchApiVersions(emptyRoot, "1.20.1"));
            assertFalse(forgeError.getMessage().contains("TEST_MARKER"));
            assertTrue(forgeError.getMessage().contains("/empty"));
            assertTrue(lastQuery.get().startsWith("token=TEST_MARKER"));

            IOException neoForgeError = assertThrows(IOException.class,
                    () -> neoForge.fetchApiVersions(emptyRoot, "1.20.1"));
            assertFalse(neoForgeError.getMessage().contains("TEST_MARKER"));
            assertTrue(neoForgeError.getMessage().contains("/empty"));
            assertTrue(lastQuery.get().startsWith("token=TEST_MARKER"));

            IOException httpError = assertThrows(IOException.class,
                    () -> forge.fetchApiJson(URI.create(
                            base + "error?token=TEST_MARKER/forge/minecraft/1.20.1")));
            assertFalse(httpError.getMessage().contains("TEST_MARKER"));
            assertTrue(httpError.getMessage().contains("/error"));
            assertTrue(lastQuery.get().startsWith("token=TEST_MARKER"));
        } finally {
            server.stop(0);
        }
    }

    private static String serverRoot(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, String content)
            throws java.io.IOException {
        respondRange(exchange, content.getBytes(StandardCharsets.UTF_8));
    }

    private static void respondRange(com.sun.net.httpserver.HttpExchange exchange, byte[] content)
            throws java.io.IOException {
        String range = exchange.getRequestHeaders().getFirst("Range");
        if (range == null || !range.startsWith("bytes=")) {
            exchange.sendResponseHeaders(200, content.length);
            try (var output = exchange.getResponseBody()) {
                output.write(content);
            }
            return;
        }

        String[] bounds = range.substring("bytes=".length()).split("-", -1);
        int start = Integer.parseInt(bounds[0]);
        int end = bounds.length < 2 || bounds[1].isBlank()
                ? content.length - 1
                : Integer.parseInt(bounds[1]);
        int length = end - start + 1;
        exchange.getResponseHeaders().add("Content-Range",
                "bytes " + start + "-" + end + "/" + content.length);
        exchange.sendResponseHeaders(206, length);
        try (var output = exchange.getResponseBody()) {
            output.write(content, start, length);
        }
    }

    private static byte[] installerJar(String version, String inheritsFrom) {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("version.json"));
            zip.write(("{\"id\":\"neoforge-" + version
                    + "\",\"inheritsFrom\":\"" + inheritsFrom + "\"}")
                    .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.finish();
            return bytes.toByteArray();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
