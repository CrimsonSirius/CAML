package org.chs.camlauncher.backend.loader.fabric;

import com.google.gson.Gson;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.auth.AuthSession;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadPolicy;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.plan.AssetDownloadPlanner;
import org.chs.camlauncher.backend.download.plan.DownloadPlanner;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.install.VersionInstaller;
import org.chs.camlauncher.backend.loader.ProfileLoaderInstaller;
import org.chs.camlauncher.backend.launch.LaunchOptions;
import org.chs.camlauncher.backend.launch.LaunchPlan;
import org.chs.camlauncher.backend.launch.LaunchPlanner;
import org.chs.camlauncher.backend.launch.classpath.ClasspathBuilder;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.VersionManifestService;
import org.chs.camlauncher.backend.metadata.rule.RuleEvaluator;
import org.chs.camlauncher.backend.runtime.model.JavaRuntime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FabricInstallerTest {
    @TempDir
    Path gameDirectory;

    @Test
    void installsFabricProfileAndApiIntoIsolatedInstance() throws Exception {
        byte[] libraryContent = "fabric-library".getBytes(StandardCharsets.UTF_8);
        byte[] apiContent = "fabric-api".getBytes(StandardCharsets.UTF_8);
        String librarySha1 = sha1(libraryContent);
        String apiSha1 = sha1(apiContent);

        Path baseDirectory = gameDirectory.resolve("versions/1.21.4");
        Files.createDirectories(baseDirectory);
        Files.writeString(baseDirectory.resolve("1.21.4.json"), """
                {"id":"1.21.4","mainClass":"net.minecraft.client.main.Main",
                 "javaVersion":{"component":"java-runtime-gamma","majorVersion":21}}
                """);
        Files.write(baseDirectory.resolve("1.21.4.jar"), new byte[]{1});

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        String baseUrl = "http://127.0.0.1:" + port;
        String profileJson = """
                {
                  "id": "fabric-loader-test-1.21.4",
                  "inheritsFrom": "1.21.4",
                  "mainClass": "net.fabricmc.loader.impl.launch.knot.KnotClient",
                  "arguments": {"game": [], "jvm": ["-DFabricMcEmu= net.minecraft.client.main.Main "]},
                  "libraries": [{
                    "name": "org.example:fabric-lib:1.0",
                    "url": "%s/maven/",
                    "sha1": "%s",
                    "size": %d
                  }]
                }
                """.formatted(baseUrl, librarySha1, libraryContent.length);

        server.createContext("/v2/versions/loader/1.21.4/test-loader/profile/json",
                exchange -> respond(exchange, profileJson.getBytes(StandardCharsets.UTF_8)));
        server.createContext("/maven/org/example/fabric-lib/1.0/fabric-lib-1.0.jar",
                exchange -> respond(exchange, libraryContent));
        server.createContext("/fabric-api.jar",
                exchange -> respond(exchange, apiContent));
        server.start();

        try {
            URI serverBase = URI.create(baseUrl + "/");
            FabricService fabricService = new FabricService(
                    HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build(),
                    new Gson(),
                    serverBase,
                    serverBase
            );
            VersionInstaller versionInstaller = new VersionInstaller(
                    new MetadataService(),
                    new VersionManifestService(),
                    new DownloadPlanner(),
                    new AssetDownloadPlanner(),
                    new FileDownloader()
            );
            FabricInstaller installer = new FabricInstaller(
                    versionInstaller,
                    fabricService,
                    new FileDownloader(),
                    URI.create(baseUrl + "/version_manifest_v2.json"),
                    gameDirectory.resolve("cache/version_manifest_v2.json")
            );
            FabricApiVersion api = new FabricApiVersion(
                    "1.0.0",
                    "Fabric API",
                    "fabric-api.jar",
                    URI.create(baseUrl + "/fabric-api.jar"),
                    apiSha1,
                    apiContent.length,
                    "2025-01-01T00:00:00Z"
            );

            InstalledVersion installed = installer.install(
                    "1.21.4",
                    "fabric-test",
                    "test-loader",
                    api,
                    gameDirectory,
                    DownloadListener.NONE
            );

            assertEquals("fabric-test", installed.id());
            assertEquals("1.21.4", installed.manifest().clientJarId());
            assertTrue(Files.isRegularFile(
                    gameDirectory.resolve("versions/fabric-test/fabric-test.json")));
            assertArrayEquals(libraryContent, Files.readAllBytes(
                    gameDirectory.resolve(
                            "libraries/org/example/fabric-lib/1.0/fabric-lib-1.0.jar")));
            assertArrayEquals(apiContent, Files.readAllBytes(
                    gameDirectory.resolve("versions/fabric-test/mods/fabric-api.jar")));
            assertArrayEquals(apiContent, Files.readAllBytes(
                    gameDirectory.resolve("mods/fabric-api.jar")));

            LaunchPlan plan = new LaunchPlanner().create(
                    installed,
                    new AuthSession("Steve", UUID.randomUUID(), "token", "legacy", "{}"),
                    new JavaRuntime(Path.of("/tmp/java"), "21.0", 21, "test", "x86_64", 64, true),
                    LaunchOptions.defaults(),
                    gameDirectory
            );
            var classpath = new ClasspathBuilder(
                    new RuleEvaluator("linux", "x86_64", "6.0", Map.of())
            ).build(plan);

            assertEquals(
                    "net.fabricmc.loader.impl.launch.knot.KnotClient",
                    plan.manifest().mainClass()
            );
            assertTrue(classpath.contains(
                    gameDirectory.resolve(
                            "libraries/org/example/fabric-lib/1.0/fabric-lib-1.0.jar")
                            .toAbsolutePath().normalize()));
            assertTrue(classpath.contains(
                    gameDirectory.resolve("versions/1.21.4/1.21.4.jar")
                            .toAbsolutePath().normalize()));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rollsBackProfileLibrariesAndVersionStageWhenApiDownloadFails() throws Exception {
        byte[] libraryContent = "fabric-library".getBytes(StandardCharsets.UTF_8);
        String librarySha1 = sha1(libraryContent);

        Path baseDirectory = gameDirectory.resolve("versions/1.21.4");
        Files.createDirectories(baseDirectory);
        Files.writeString(baseDirectory.resolve("1.21.4.json"), """
                {"id":"1.21.4","mainClass":"net.minecraft.client.main.Main",
                 "javaVersion":{"component":"java-runtime-gamma","majorVersion":21}}
                """);
        Files.write(baseDirectory.resolve("1.21.4.jar"), new byte[]{1});
        Path existingLibrary = gameDirectory.resolve(
                "libraries/org/example/fabric-lib/1.0/fabric-lib-1.0.jar");
        Files.createDirectories(existingLibrary.getParent());
        Files.writeString(existingLibrary, "old", StandardCharsets.UTF_8);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        String baseUrl = "http://127.0.0.1:" + port;
        String profileJson = """
                {
                  "id": "fabric-loader-test-1.21.4",
                  "inheritsFrom": "1.21.4",
                  "mainClass": "net.fabricmc.loader.impl.launch.knot.KnotClient",
                  "libraries": [{
                    "name": "org.example:fabric-lib:1.0",
                    "url": "%s/maven/",
                    "sha1": "%s",
                    "size": %d
                  }]
                }
                """.formatted(baseUrl, librarySha1, libraryContent.length);

        server.createContext("/v2/versions/loader/1.21.4/test-loader/profile/json",
                exchange -> respond(exchange, profileJson.getBytes(StandardCharsets.UTF_8)));
        server.createContext("/maven/org/example/fabric-lib/1.0/fabric-lib-1.0.jar",
                exchange -> respond(exchange, libraryContent));
        server.createContext("/fabric-api.jar", exchange -> {
            byte[] invalid = "invalid-fabric-api".getBytes(StandardCharsets.UTF_8);
            respond(exchange, invalid);
        });
        server.start();

        try {
            URI serverBase = URI.create(baseUrl + "/");
            FabricService fabricService = new FabricService(
                    HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build(),
                    new Gson(),
                    serverBase,
                    serverBase
            );
            VersionInstaller versionInstaller = new VersionInstaller(
                    new MetadataService(),
                    new VersionManifestService(),
                    new DownloadPlanner(),
                    new AssetDownloadPlanner(),
                    new FileDownloader()
            );
            FabricInstaller installer = new FabricInstaller(
                    versionInstaller,
                    fabricService,
                    new FileDownloader(),
                    URI.create(baseUrl + "/version_manifest_v2.json"),
                    gameDirectory.resolve("cache/version_manifest_v2.json")
            );
            FabricApiVersion api = new FabricApiVersion(
                    "1.0.0",
                    "Fabric API",
                    "fabric-api.jar",
                    URI.create(baseUrl + "/fabric-api.jar"),
                    "0000000000000000000000000000000000000000",
                    18,
                    "2025-01-01T00:00:00Z"
            );

            assertThrows(IOException.class, () -> installer.install(
                    "1.21.4",
                    "fabric-test",
                    "test-loader",
                    api,
                    gameDirectory,
                    DownloadListener.NONE
            ));

            assertFalse(Files.exists(gameDirectory.resolve("versions/fabric-test")));
            assertEquals("old", Files.readString(existingLibrary));
            assertFalse(Files.exists(gameDirectory.resolve("mods/fabric-api.jar")));
            try (var versions = Files.list(gameDirectory.resolve("versions"))) {
                assertFalse(versions.anyMatch(path -> path.getFileName().toString()
                        .startsWith(".caml-version-install-")));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void explicitSnapshotInstallsProfileAndApiFromChosenSource() throws Exception {
        Path baseDirectory = Files.createDirectories(
                gameDirectory.resolve("versions/1.21.4"));
        Files.writeString(baseDirectory.resolve("1.21.4.json"), """
                {
                  "id": "1.21.4",
                  "mainClass": "net.minecraft.client.main.Main",
                  "libraries": []
                }
                """, StandardCharsets.UTF_8);
        Files.write(baseDirectory.resolve("1.21.4.jar"), new byte[]{1});

        byte[] fabricLibrary = "fabric-library".getBytes(StandardCharsets.UTF_8);
        byte[] apiBytes = "fabric-api".getBytes(StandardCharsets.UTF_8);
        String profileJson = """
                {
                  "id": "fabric-loader-0.20.1-1.21.4",
                  "inheritsFrom": "1.21.4",
                  "mainClass": "net.fabricmc.loader.impl.launch.knot.KnotClient",
                  "libraries": [{
                    "name": "org.example:fabric-lib:1.0",
                    "downloads": {"artifact": {
                      "path": "org/example/fabric-lib/1.0/fabric-lib-1.0.jar",
                      "sha1": "%s",
                      "size": %d,
                      "url": "https://libraries.minecraft.net/fabric-lib.jar"
                    }}
                  }]
                }
                """.formatted(sha1(fabricLibrary), fabricLibrary.length);

        AtomicInteger chosenCalls = new AtomicInteger();
        AtomicInteger wrongCalls = new AtomicInteger();
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chosen/meta.fabricmc.net/v2/versions/loader/1.21.4/0.20.1/profile/json",
                exchange -> {
                    requests.add(exchange.getRequestURI().getPath());
                    respond(exchange, profileJson.getBytes(StandardCharsets.UTF_8));
                });
        server.createContext("/chosen/libraries.minecraft.net/fabric-lib.jar", exchange -> {
            requests.add(exchange.getRequestURI().getPath());
            respond(exchange, fabricLibrary);
        });
        server.createContext("/chosen/cdn.example/fabric-api.jar", exchange -> {
            requests.add(exchange.getRequestURI().getPath());
            respond(exchange, apiBytes);
        });
        server.createContext("/wrong/", exchange -> {
            requests.add(exchange.getRequestURI().getPath());
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            DownloadSourceProvider wrongProvider = DownloadSourceProvider.ofSources(List.of(
                    rewriteSource("wrong", base + "/wrong", wrongCalls)));
            DownloadSourceSnapshot chosenSources = DownloadSourceSnapshot.of(
                    DownloadSourceMode.OFFICIAL,
                    "",
                    List.of(rewriteSource("chosen", base + "/chosen", chosenCalls))
            );
            DownloadTaskSnapshot snapshot = DownloadTaskSnapshot.of(
                    DownloadPolicy.defaults().withConcurrency(4), chosenSources, 0);
            FileDownloader fileDownloader = new FileDownloader();
            VersionInstaller versionInstaller = new VersionInstaller(
                    new MetadataService(),
                    new VersionManifestService(wrongProvider),
                    new DownloadPlanner(wrongProvider),
                    new AssetDownloadPlanner(wrongProvider),
                    fileDownloader
            );
            FabricService fabricService = new FabricService(
                    HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build(),
                    new Gson(),
                    URI.create("https://meta.fabricmc.net/"),
                    URI.create("https://api.modrinth.com/"),
                    wrongProvider
            );
            FabricInstaller installer = new FabricInstaller(
                    versionInstaller,
                    fabricService,
                    fileDownloader,
                    URI.create("https://example.invalid/version_manifest_v2.json"),
                    gameDirectory.resolve("cache/version_manifest_v2.json"),
                    wrongProvider
            );
            FabricApiVersion api = new FabricApiVersion(
                    "0.100.0+1.21.4",
                    "Fabric API",
                    "fabric-api.jar",
                    URI.create("https://cdn.example/fabric-api.jar"),
                    sha1(apiBytes),
                    apiBytes.length,
                    "2025-01-01T00:00:00Z"
            );

            InstalledVersion installed = installer.install(
                    "1.21.4",
                    "fabric-instance",
                    "0.20.1",
                    api,
                    gameDirectory,
                    snapshot,
                    DownloadListener.NONE,
                    new DownloadCancellationToken()
            );

            assertEquals("fabric-instance", installed.id());
            assertArrayEquals(fabricLibrary, Files.readAllBytes(gameDirectory.resolve(
                    "libraries/org/example/fabric-lib/1.0/fabric-lib-1.0.jar")));
            assertArrayEquals(apiBytes, Files.readAllBytes(
                    gameDirectory.resolve("mods/fabric-api.jar")));
            assertEquals(0, wrongCalls.get());
            assertTrue(chosenCalls.get() > 0);
            assertTrue(requests.stream().allMatch(path -> path.startsWith("/chosen/")));
            assertTrue(requests.contains(
                    "/chosen/meta.fabricmc.net/v2/versions/loader/1.21.4/0.20.1/profile/json"));
            assertTrue(requests.contains("/chosen/libraries.minecraft.net/fabric-lib.jar"));
            assertTrue(requests.contains("/chosen/cdn.example/fabric-api.jar"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void legacyLoaderProfileSourceMethodReferenceRemainsUnambiguous() {
        FabricService service = new FabricService();
        ProfileLoaderInstaller installer = new ProfileLoaderInstaller(
                new VersionInstaller(),
                new FileDownloader(),
                URI.create("https://example.invalid/version_manifest_v2.json"),
                gameDirectory.resolve("cache/version_manifest_v2.json"),
                DownloadSourceProvider.defaults(),
                "Fabric",
                "fabric",
                "Fabric API",
                service::fetchLoaderProfile
        );

        assertNotNull(installer);
    }

    private static DownloadSource rewriteSource(
            String name, String root, AtomicInteger calls) {
        String base = root.endsWith("/") ? root.substring(0, root.length() - 1) : root;
        return new DownloadSource() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public List<URI> candidates(URI original) {
                calls.incrementAndGet();
                String host = original.getHost() == null ? "" : original.getHost();
                String path = original.getRawPath() == null ? "" : original.getRawPath();
                return List.of(URI.create(base + "/" + host + path));
            }
        };
    }

    private static void respond(HttpExchange exchange, byte[] content)
            throws IOException {
        exchange.sendResponseHeaders(200, content.length);
        try (var output = exchange.getResponseBody()) {
            output.write(content);
        }
    }

    private static String sha1(byte[] content) throws Exception {
        return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-1").digest(content));
    }
}
