package org.chs.camlauncher.backend.loader;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadPolicy;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.download.plan.AssetDownloadPlanner;
import org.chs.camlauncher.backend.download.plan.DownloadPlanner;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.install.VersionInstaller;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.VersionManifestService;
import org.chs.camlauncher.backend.runtime.locator.JavaLocator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyForgeInstallerTest {
    private static final String FORGE_VERSION = "1.20.1-47.4.26";
    private static final String UNIVERSAL_FILE = "forge-1.20.1-47.4.26-universal.jar";

    @TempDir
    Path gameDirectory;

    @Test
    void installsLegacyForgeProfileWithoutRunningExternalInstaller() throws Exception {
        prepareBaseVersion();
        byte[] universal = "legacy-forge-universal".getBytes(StandardCharsets.UTF_8);
        byte[] library = "legacy-forge-library".getBytes(StandardCharsets.UTF_8);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String serverBase = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        Path installerJar = gameDirectory.resolve("source/legacy-installer.jar");
        createLegacyInstallerJar(installerJar, serverBase, universal);
        byte[] installerBytes = Files.readAllBytes(installerJar);
        String installerSha1 = HashVerifier.sha1(installerBytes);
        server.createContext("/installer.jar.sha1", exchange ->
                respond(exchange, (installerSha1 + "\n").getBytes(StandardCharsets.UTF_8)));
        server.createContext("/installer.jar", exchange -> respond(exchange, installerBytes));
        server.createContext("/" + UNIVERSAL_FILE, exchange -> respond(exchange, universal));
        server.createContext("/org/example/legacy-lib/1.0/legacy-lib-1.0.jar",
                exchange -> respond(exchange, library));
        server.start();

        try {
            ExternalLoaderInstaller installer = newInstaller();
            InstalledVersion installed = installer.install(
                    "Forge",
                    "1.20.1",
                    "legacy-forge",
                    URI.create(serverBase + "installer.jar"),
                    gameDirectory,
                    DownloadListener.NONE
            );

            assertEquals("legacy-forge", installed.id());
            assertEquals("net.minecraft.launchwrapper.Launch", installed.manifest().mainClass());
            assertEquals("1.20.1", installed.manifest().clientJarId());
            assertTrue(Files.isRegularFile(installed.versionJson()));
            assertArrayEquals(universal, Files.readAllBytes(gameDirectory.resolve(
                    "libraries/net/minecraftforge/forge/" + FORGE_VERSION
                            + "/forge-" + FORGE_VERSION + ".jar")));
            assertArrayEquals(library, Files.readAllBytes(gameDirectory.resolve(
                    "libraries/org/example/legacy-lib/1.0/legacy-lib-1.0.jar")));
            assertFalse(Files.exists(gameDirectory.resolve(".fake-installer-attempts")));

            JsonObject profile = JsonParser.parseString(
                    Files.readString(installed.versionJson())).getAsJsonObject();
            JsonObject forgeLibrary = findLibrary(profile, "net.minecraftforge:forge:" + FORGE_VERSION);
            JsonObject artifact = forgeLibrary.getAsJsonObject("downloads")
                    .getAsJsonObject("artifact");
            assertEquals("net/minecraftforge/forge/" + FORGE_VERSION
                            + "/forge-" + FORGE_VERSION + ".jar",
                    artifact.get("path").getAsString());
            assertEquals(serverBase + UNIVERSAL_FILE, artifact.get("url").getAsString());
            assertEquals(HashVerifier.sha1(universal), artifact.get("sha1").getAsString());
            assertEquals(universal.length, artifact.get("size").getAsLong());

            try (var entries = Files.list(gameDirectory)) {
                assertFalse(entries.anyMatch(path -> path.getFileName().toString()
                        .startsWith(".caml-forge-install-")));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void installsLegacyForge164FromEmbeddedUniversalWithoutRemoteFallback() throws Exception {
        String gameVersion = "1.6.4";
        String forgeVersion = "9.11.1.965";
        String embeddedFile = "minecraftforge-universal-1.6.4-9.11.1.965-v164-pregradle.jar";
        String installerPath = "/net/minecraftforge/forge/1.6.4-9.11.1.965/"
                + "forge-1.6.4-9.11.1.965-installer.jar";
        String wrongUniversalPath = "/net/minecraftforge/forge/1.6.4-9.11.1.965/"
                + embeddedFile;
        String actualUniversalPath = "/net/minecraftforge/forge/1.6.4-9.11.1.965/"
                + "forge-1.6.4-9.11.1.965-universal.jar";
        byte[] universal = "legacy-forge-164-universal".getBytes(StandardCharsets.UTF_8);
        byte[] dependency = "legacy-forge-164-library".getBytes(StandardCharsets.UTF_8);
        byte[] unrelated = "unrelated-existing-library".getBytes(StandardCharsets.UTF_8);
        byte[] clientJar = prepareLegacyBaseVersion(gameVersion);
        writeBytes(gameDirectory.resolve(
                "libraries/org/example/unrelated/1.0/unrelated-1.0.jar"), unrelated);

        HttpServer rawServer = allocateServer();
        String serverBase = "http://127.0.0.1:" + rawServer.getAddress().getPort();
        String libraries = """
                [
                  {"name": "net.minecraftforge:minecraftforge:%s", "url": "https://maven.minecraftforge.net/"},
                  {"name": "org.example:legacy-lib:1.0", "url": "%s/repo/"}
                ]
                """.formatted(forgeVersion, serverBase);
        Path installerJar = writeLegacyInstallerJar(
                "forge-1.6.4-installer.jar", gameVersion,
                "net.minecraftforge:minecraftforge:" + forgeVersion,
                embeddedFile, "1.6.4-Forge9.11.1.965", null, null, libraries,
                universal, true);
        Map<String, byte[]> resources = new LinkedHashMap<>();
        resources.put(actualUniversalPath, universal);
        resources.put("/repo/org/example/legacy-lib/1.0/legacy-lib-1.0.jar", dependency);

        try (TestServer server = startServer(rawServer, installerJar, installerPath, resources)) {
            InstalledVersion installed = newInstaller().install(
                    "Forge", gameVersion, "custom-forge", server.uri(installerPath),
                    gameDirectory, DownloadListener.NONE);

            Path finalLibrary = gameDirectory.resolve(
                    "libraries/net/minecraftforge/minecraftforge/9.11.1.965/"
                            + "minecraftforge-9.11.1.965.jar");
            assertArrayEquals(universal, Files.readAllBytes(finalLibrary));
            assertArrayEquals(dependency, Files.readAllBytes(gameDirectory.resolve(
                    "libraries/org/example/legacy-lib/1.0/legacy-lib-1.0.jar")));
            assertEquals(0, server.count(wrongUniversalPath), "不得请求错误的归档同名 URL");
            assertEquals(0, server.count(actualUniversalPath),
                    "内嵌 universal 存在时不应回退网络");
            assertTrue(server.count(installerPath) >= 1);
            assertEquals(1, server.count(
                    "/repo/org/example/legacy-lib/1.0/legacy-lib-1.0.jar"));

            assertEquals(gameVersion, installed.manifest().clientJarId());
            assertEquals(gameDirectory.resolve("versions/1.6.4/1.6.4.jar")
                            .toAbsolutePath().normalize(),
                    installed.clientJar());
            assertTrue(Files.isRegularFile(installed.clientJar()));
            assertArrayEquals(clientJar, Files.readAllBytes(installed.clientJar()));
            assertFalse(Files.exists(
                    gameDirectory.resolve("versions/custom-forge/custom-forge.jar")));
            assertArrayEquals(unrelated, Files.readAllBytes(gameDirectory.resolve(
                    "libraries/org/example/unrelated/1.0/unrelated-1.0.jar")));
            assertArrayEquals("vanilla-library".getBytes(StandardCharsets.UTF_8),
                    Files.readAllBytes(gameDirectory.resolve(
                            "libraries/org/example/vanilla/1.0/vanilla-1.0.jar")));

            JsonObject stored = JsonParser.parseString(
                    Files.readString(installed.versionJson())).getAsJsonObject();
            assertEquals("1.6.4", stored.get("inheritsFrom").getAsString());
            assertEquals("1.6.4", stored.get("jar").getAsString());
            JsonObject forgeLibrary = findLibrary(stored,
                    "net.minecraftforge:minecraftforge:9.11.1.965");
            JsonObject artifact = forgeLibrary.getAsJsonObject("downloads")
                    .getAsJsonObject("artifact");
            assertEquals("net/minecraftforge/minecraftforge/9.11.1.965/"
                            + "minecraftforge-9.11.1.965.jar",
                    artifact.get("path").getAsString());
            assertEquals(server.uri(actualUniversalPath).toString(),
                    artifact.get("url").getAsString());
            assertEquals(HashVerifier.sha1(universal), artifact.get("sha1").getAsString());
            assertEquals(universal.length, artifact.get("size").getAsLong());

            VersionInstaller reloader = newVersionInstaller(new FileDownloader());
            InstalledVersion reloaded = reloader.install(
                    "custom-forge", gameDirectory,
                    URI.create("https://example.invalid/version_manifest_v2.json"),
                    gameDirectory.resolve("cache/version_manifest_v2.json"),
                    DownloadListener.NONE);
            assertEquals(gameVersion, reloaded.manifest().clientJarId());
            assertEquals(installed.clientJar(), reloaded.clientJar());
            assertTrue(Files.isRegularFile(reloaded.clientJar()));
            assertTrue(reloaded.manifest().libraries().stream()
                    .anyMatch(library -> "org.example:vanilla:1.0".equals(library.name())));
            assertTrue(reloaded.manifest().libraries().stream()
                    .anyMatch(library -> "net.minecraftforge:minecraftforge:9.11.1.965"
                            .equals(library.name())));
            assertNotNull(reloaded.manifest().assetIndex());
            assertEquals("legacy-1.6.4", reloaded.manifest().assetIndex().id());
            assertTrue(Files.isRegularFile(reloaded.assetIndexFile()));
            ExternalLoaderInstaller.verifyInstalledLibraries("Forge", reloaded);
            assertNoInstallTemporaryDirectories();
        }
    }

    @Test
    void preservesLegacyForge1710InheritanceAndClientJar() throws Exception {
        String gameVersion = "1.7.10";
        String forgeVersion = "10.13.4.1614-1.7.10";
        String fullForgeVersion = "1.7.10-" + forgeVersion;
        String universalFile = "forge-" + fullForgeVersion + "-universal.jar";
        String installerPath = "/net/minecraftforge/forge/" + fullForgeVersion
                + "/forge-" + fullForgeVersion + "-installer.jar";
        String universalPath = "/net/minecraftforge/forge/" + fullForgeVersion
                + "/" + universalFile;
        byte[] universal = "legacy-forge-1710-universal".getBytes(StandardCharsets.UTF_8);
        byte[] clientJar = prepareLegacyBaseVersion(gameVersion);

        HttpServer rawServer = allocateServer();
        Path installerJar = writeLegacyInstallerJar(
                "forge-1.7.10-installer.jar", gameVersion,
                "net.minecraftforge:forge:" + fullForgeVersion,
                universalFile, "1.7.10-Forge10.13.4.1614-1.7.10",
                gameVersion, gameVersion,
                forgeLibraryJson("net.minecraftforge:forge:" + fullForgeVersion),
                universal, true);

        try (TestServer server = startServer(
                rawServer, installerJar, installerPath, Map.of(universalPath, universal))) {
            InstalledVersion installed = newInstaller().install(
                    "Forge", gameVersion, "forge-1710", server.uri(installerPath),
                    gameDirectory, DownloadListener.NONE);

            Path finalLibrary = gameDirectory.resolve(
                    "libraries/net/minecraftforge/forge/" + fullForgeVersion
                            + "/forge-" + fullForgeVersion + ".jar");
            assertArrayEquals(universal, Files.readAllBytes(finalLibrary));
            assertEquals(0, server.count(universalPath));
            assertEquals(gameVersion, installed.manifest().clientJarId());
            assertEquals(gameDirectory.resolve("versions/1.7.10/1.7.10.jar")
                            .toAbsolutePath().normalize(),
                    installed.clientJar());
            assertArrayEquals(clientJar, Files.readAllBytes(installed.clientJar()));

            JsonObject stored = JsonParser.parseString(
                    Files.readString(installed.versionJson())).getAsJsonObject();
            assertEquals("1.7.10", stored.get("inheritsFrom").getAsString());
            assertEquals("1.7.10", stored.get("jar").getAsString());
            JsonObject artifact = findLibrary(stored,
                    "net.minecraftforge:forge:" + fullForgeVersion)
                    .getAsJsonObject("downloads").getAsJsonObject("artifact");
            assertEquals("net/minecraftforge/forge/" + fullForgeVersion
                            + "/forge-" + fullForgeVersion + ".jar",
                    artifact.get("path").getAsString());
            assertEquals(server.uri(universalPath).toString(),
                    artifact.get("url").getAsString());
            assertNoInstallTemporaryDirectories();
        }
    }

    @Test
    void installsLegacyForge189StyleProfile() throws Exception {
        String gameVersion = "1.8.9";
        String forgeVersion = "11.15.1.2318-1.8.9";
        String fullForgeVersion = "1.8.9-" + forgeVersion;
        String universalFile = "forge-" + fullForgeVersion + "-universal.jar";
        String installerPath = "/net/minecraftforge/forge/" + fullForgeVersion
                + "/forge-" + fullForgeVersion + "-installer.jar";
        byte[] universal = "legacy-forge-189-universal".getBytes(StandardCharsets.UTF_8);
        prepareLegacyBaseVersion(gameVersion);

        HttpServer rawServer = allocateServer();
        Path installerJar = writeLegacyInstallerJar(
                "forge-1.8.9-installer.jar", gameVersion,
                "net.minecraftforge:forge:" + fullForgeVersion,
                universalFile, "1.8.9-Forge11.15.1.2318-1.8.9",
                gameVersion, gameVersion,
                forgeLibraryJson("net.minecraftforge:forge:" + fullForgeVersion),
                universal, true);

        try (TestServer server = startServer(rawServer, installerJar, installerPath, Map.of())) {
            InstalledVersion installed = newInstaller().install(
                    "Forge", gameVersion, "forge-189", server.uri(installerPath),
                    gameDirectory, DownloadListener.NONE);

            assertArrayEquals(universal, Files.readAllBytes(gameDirectory.resolve(
                    "libraries/net/minecraftforge/forge/" + fullForgeVersion
                            + "/forge-" + fullForgeVersion + ".jar")));
            assertEquals(gameVersion, installed.manifest().clientJarId());
            assertTrue(Files.isRegularFile(installed.clientJar()));
            assertNoInstallTemporaryDirectories();
        }
    }

    @Test
    void f04ModernInstallerWithVersionJsonKeepsExternalProfilePath() throws Exception {
        Path installerJar = gameDirectory.resolve("source/modern-installer.jar");
        String legacyProfile = legacyProfileJson(
                "1.20.1", "net.minecraftforge:forge:1.20.1-47.4.26",
                "forge-universal.jar", "1.20.1-Forge47.4.26", null, null, "[]");
        writeInstallerArchive(
                installerJar,
                legacyProfile,
                Map.of("forge-universal.jar", "modern-universal".getBytes(StandardCharsets.UTF_8)),
                "{\"id\":\"modern-forge\",\"inheritsFrom\":\"1.20.1\","
                        + "\"mainClass\":\"test.ModernMain\"}");

        try (InstallerArchive archive = new InstallerArchive(
                installerJar, new MetadataService())) {
            assertFalse(archive.hasLegacyProfile());
            assertEquals("modern-forge", archive.versionId());
        }
    }

    @Test
    void f08RejectsLegacyInstallerWithMissingEmbeddedUniversal() throws Exception {
        prepareLegacyBaseVersion("1.6.4");
        String installerPath = "/missing-universal-installer.jar";
        Path installerJar = writeLegacyInstallerJar(
                "missing-universal-installer.jar", "1.6.4",
                "net.minecraftforge:minecraftforge:9.11.1.965",
                "minecraftforge-universal-missing.jar",
                "1.6.4-Forge9.11.1.965", null, null,
                forgeLibraryJson("net.minecraftforge:minecraftforge:9.11.1.965"),
                new byte[0], false);
        HttpServer rawServer = allocateServer();

        try (TestServer server = startServer(rawServer, installerJar, installerPath, Map.of())) {
            IOException error = assertThrows(IOException.class, () -> newInstaller().install(
                    "Forge", "1.6.4", "missing-universal", server.uri(installerPath),
                    gameDirectory, DownloadListener.NONE));

            assertTrue(error.getMessage().contains("缺少内嵌 universal jar"));
            assertFalse(Files.exists(gameDirectory.resolve("versions/missing-universal")));
            assertFalse(Files.exists(gameDirectory.resolve(
                    "libraries/net/minecraftforge/minecraftforge/9.11.1.965/"
                            + "minecraftforge-9.11.1.965.jar")));
            assertNoInstallTemporaryDirectories();
        }
    }

    @Test
    void f09RejectsLegacyInstallerWithMinecraftVersionConflict() throws Exception {
        prepareLegacyBaseVersion("1.6.4");
        String installerPath = "/version-conflict-installer.jar";
        Path installerJar = writeLegacyInstallerJar(
                "version-conflict-installer.jar", "1.7.10",
                "net.minecraftforge:minecraftforge:9.11.1.965",
                "universal.jar", "1.6.4-Forge9.11.1.965", null, null,
                forgeLibraryJson("net.minecraftforge:minecraftforge:9.11.1.965"),
                "conflict-universal".getBytes(StandardCharsets.UTF_8), true);
        HttpServer rawServer = allocateServer();

        try (TestServer server = startServer(rawServer, installerJar, installerPath, Map.of())) {
            IOException error = assertThrows(IOException.class, () -> newInstaller().install(
                    "Forge", "1.6.4", "version-conflict", server.uri(installerPath),
                    gameDirectory, DownloadListener.NONE));

            assertTrue(error.getMessage().contains("Minecraft 版本不匹配"));
            assertFalse(Files.exists(gameDirectory.resolve("versions/version-conflict")));
            assertFalse(Files.exists(gameDirectory.resolve(
                    "libraries/net/minecraftforge/minecraftforge/9.11.1.965/"
                            + "minecraftforge-9.11.1.965.jar")));
            assertNoInstallTemporaryDirectories();
        }
    }

    @Test
    void rejectsLegacyProfileWithConflictingInheritsFrom() throws Exception {
        prepareLegacyBaseVersion("1.6.4");
        String installerPath = "/inherits-conflict-installer.jar";
        Path installerJar = writeLegacyInstallerJar(
                "inherits-conflict-installer.jar", "1.6.4",
                "net.minecraftforge:minecraftforge:9.11.1.965",
                "universal.jar", "1.6.4-Forge9.11.1.965", "1.7.10", "1.6.4",
                forgeLibraryJson("net.minecraftforge:minecraftforge:9.11.1.965"),
                "inherits-conflict-universal".getBytes(StandardCharsets.UTF_8), true);
        HttpServer rawServer = allocateServer();

        try (TestServer server = startServer(rawServer, installerJar, installerPath, Map.of())) {
            IOException error = assertThrows(IOException.class, () -> newInstaller().install(
                    "Forge", "1.6.4", "inherits-conflict", server.uri(installerPath),
                    gameDirectory, DownloadListener.NONE));

            assertTrue(error.getMessage().contains("继承的 Minecraft 版本不匹配"));
            assertFalse(Files.exists(gameDirectory.resolve("versions/inherits-conflict")));
            assertNoInstallTemporaryDirectories();
        }
    }

    @Test
    void rejectsLegacyInstallerWithInvalidForgeCoordinate() throws Exception {
        prepareLegacyBaseVersion("1.6.4");
        String invalidCoordinate = "net.minecraftforge:../bad:1.0";
        String installerPath = "/invalid-coordinate-installer.jar";
        Path installerJar = writeLegacyInstallerJar(
                "invalid-coordinate-installer.jar", "1.6.4", invalidCoordinate,
                "universal.jar", "1.6.4-ForgeBad", null, null,
                forgeLibraryJson(invalidCoordinate),
                "invalid-coordinate-universal".getBytes(StandardCharsets.UTF_8), true);
        HttpServer rawServer = allocateServer();

        try (TestServer server = startServer(rawServer, installerJar, installerPath, Map.of())) {
            IOException error = assertThrows(IOException.class, () -> newInstaller().install(
                    "Forge", "1.6.4", "invalid-coordinate", server.uri(installerPath),
                    gameDirectory, DownloadListener.NONE));

            assertTrue(error.getMessage().contains("库坐标无效"));
            assertFalse(Files.exists(gameDirectory.resolve("versions/invalid-coordinate")));
            assertNoInstallTemporaryDirectories();
        }
    }

    @Test
    void f10CancellationLeavesNoPublishedFiles() throws Exception {
        prepareLegacyBaseVersion("1.6.4");
        HttpServer rawServer = allocateServer();
        String serverBase = "http://127.0.0.1:" + rawServer.getAddress().getPort();
        String libraries = """
                [
                  {"name": "net.minecraftforge:minecraftforge:9.11.1.965", "url": "https://maven.minecraftforge.net/"},
                  {"name": "org.example:cancel-lib:1.0", "url": "%s/repo/"}
                ]
                """.formatted(serverBase);
        String installerPath = "/cancel-installer.jar";
        Path installerJar = writeLegacyInstallerJar(
                "cancel-installer.jar", "1.6.4",
                "net.minecraftforge:minecraftforge:9.11.1.965", "universal.jar",
                "1.6.4-Forge9.11.1.965", null, null, libraries,
                "cancel-universal".getBytes(StandardCharsets.UTF_8), true);
        Map<String, byte[]> resources = Map.of(
                "/repo/org/example/cancel-lib/1.0/cancel-lib-1.0.jar",
                "cancel-library".getBytes(StandardCharsets.UTF_8));

        try (TestServer server = startServer(rawServer, installerJar, installerPath, resources)) {
            DownloadCancellationToken token = new DownloadCancellationToken();
            AtomicInteger downloadStages = new AtomicInteger();
            DownloadListener listener = new DownloadListener() {
                @Override
                public void onProgress(DownloadListener.DownloadProgress progress) {
                }

                @Override
                public void onStage(String stage) {
                    if ("version.downloadFiles".equals(stage)
                            && downloadStages.incrementAndGet() == 2) {
                        token.cancel();
                    }
                }
            };

            assertThrows(InterruptedException.class, () -> newInstaller().install(
                    "Forge", "1.6.4", "cancel-forge", server.uri(installerPath),
                    gameDirectory, listener, token));

            assertTrue(token.isCancelled());
            assertFalse(Files.exists(gameDirectory.resolve("versions/cancel-forge")));
            assertFalse(Files.exists(gameDirectory.resolve(
                    "libraries/net/minecraftforge/minecraftforge/9.11.1.965/"
                            + "minecraftforge-9.11.1.965.jar")));
            assertFalse(Files.exists(gameDirectory.resolve(
                    "libraries/org/example/cancel-lib/1.0/cancel-lib-1.0.jar")));
            assertNoInstallTemporaryDirectories();
        }
    }

    @Test
    void f11DependencyFailureRollsBackEmbeddedLibrary() throws Exception {
        prepareLegacyBaseVersion("1.6.4");
        byte[] unrelated = "existing-unrelated-library".getBytes(StandardCharsets.UTF_8);
        writeBytes(gameDirectory.resolve(
                "libraries/org/example/unrelated/1.0/unrelated-1.0.jar"), unrelated);
        HttpServer rawServer = allocateServer();
        String serverBase = "http://127.0.0.1:" + rawServer.getAddress().getPort();
        String libraries = """
                [
                  {"name": "net.minecraftforge:minecraftforge:9.11.1.965", "url": "https://maven.minecraftforge.net/"},
                  {"name": "org.example:missing:1.0", "url": "%s/missing/"}
                ]
                """.formatted(serverBase);
        String installerPath = "/missing-dependency-installer.jar";
        Path installerJar = writeLegacyInstallerJar(
                "missing-dependency-installer.jar", "1.6.4",
                "net.minecraftforge:minecraftforge:9.11.1.965", "universal.jar",
                "1.6.4-Forge9.11.1.965", null, null, libraries,
                "missing-dependency-universal".getBytes(StandardCharsets.UTF_8), true);
        FileDownloader downloader = new FileDownloader(
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build(), 1);

        try (TestServer server = startServer(rawServer, installerJar, installerPath, Map.of())) {
            assertThrows(IOException.class, () -> newInstaller(downloader).install(
                    "Forge", "1.6.4", "dependency-failure", server.uri(installerPath),
                    gameDirectory, DownloadListener.NONE));

            assertFalse(Files.exists(gameDirectory.resolve("versions/dependency-failure")));
            assertFalse(Files.exists(gameDirectory.resolve(
                    "libraries/net/minecraftforge/minecraftforge/9.11.1.965/"
                            + "minecraftforge-9.11.1.965.jar")));
            assertFalse(Files.exists(gameDirectory.resolve(
                    "libraries/org/example/missing/1.0/missing-1.0.jar")));
            assertArrayEquals(unrelated, Files.readAllBytes(gameDirectory.resolve(
                    "libraries/org/example/unrelated/1.0/unrelated-1.0.jar")));
            assertNoInstallTemporaryDirectories();
        }
    }

    @Test
    void f12VersionDirectoryCommitFailureKeepsCommittedSharedLibrary() throws Exception {
        prepareLegacyBaseVersion("1.6.4");
        String installerPath = "/commit-failure-installer.jar";
        byte[] universal = "commit-failure-universal".getBytes(StandardCharsets.UTF_8);
        Path installerJar = writeLegacyInstallerJar(
                "commit-failure-installer.jar", "1.6.4",
                "net.minecraftforge:minecraftforge:9.11.1.965", "universal.jar",
                "1.6.4-Forge9.11.1.965", null, null,
                forgeLibraryJson("net.minecraftforge:minecraftforge:9.11.1.965"),
                universal, true);
        HttpServer rawServer = allocateServer();

        try (TestServer server = startServer(rawServer, installerJar, installerPath, Map.of())) {
            DownloadListener listener = new DownloadListener() {
                @Override
                public void onProgress(DownloadListener.DownloadProgress progress) {
                }

                @Override
                public void onStage(String stage) {
                    if (!"loader.verify".equals(stage)) {
                        return;
                    }
                    try {
                        Path target = Files.createDirectories(
                                gameDirectory.resolve("versions/commit-failure"));
                        Files.writeString(target.resolve("keep.txt"), "existing-version",
                                StandardCharsets.UTF_8);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }
            };

            assertThrows(IOException.class, () -> newInstaller().install(
                    "Forge", "1.6.4", "commit-failure", server.uri(installerPath),
                    gameDirectory, listener));

            Path target = gameDirectory.resolve("versions/commit-failure");
            assertEquals("existing-version",
                    Files.readString(target.resolve("keep.txt")));
            assertFalse(Files.exists(target.resolve("commit-failure.json")));
            assertTrue(Files.isRegularFile(gameDirectory.resolve(
                    "libraries/net/minecraftforge/minecraftforge/9.11.1.965/"
                            + "minecraftforge-9.11.1.965.jar")));
            assertNoInstallTemporaryDirectories();
        }
    }

    @Test
    void f14LegacyForgeUsesExplicitDownloadSourceSnapshot() throws Exception {
        prepareLegacyBaseVersion("1.6.4");
        byte[] universal = "snapshot-universal".getBytes(StandardCharsets.UTF_8);
        byte[] dependency = "snapshot-dependency".getBytes(StandardCharsets.UTF_8);
        HttpServer rawServer = allocateServer();
        String serverBase = "http://127.0.0.1:" + rawServer.getAddress().getPort();
        AtomicInteger chosenCalls = new AtomicInteger();
        AtomicInteger wrongCalls = new AtomicInteger();
        DownloadSource chosen = rewriteSource("chosen", serverBase + "/chosen", chosenCalls);
        DownloadSource wrong = rewriteSource("wrong", serverBase + "/wrong", wrongCalls);
        DownloadSourceProvider wrongProvider = DownloadSourceProvider.ofSources(List.of(wrong));
        DownloadTaskSnapshot snapshot = DownloadTaskSnapshot.of(
                DownloadPolicy.defaults().withConcurrency(2),
                DownloadSourceSnapshot.of(
                        DownloadSourceMode.OFFICIAL, "", List.of(chosen)),
                0);

        String installerOriginalPath = "/net/minecraftforge/forge/1.6.4-9.11.1.965/"
                + "forge-1.6.4-9.11.1.965-installer.jar";
        String installerServedPath = "/chosen/maven.example" + installerOriginalPath;
        String dependencyServedPath = "/chosen/maven.example"
                + "/org/example/legacy-lib/1.0/legacy-lib-1.0.jar";
        String libraries = """
                [
                  {"name": "net.minecraftforge:minecraftforge:9.11.1.965", "url": "https://maven.minecraftforge.net/"},
                  {"name": "org.example:legacy-lib:1.0", "url": "https://maven.example/"}
                ]
                """;
        Path installerJar = writeLegacyInstallerJar(
                "snapshot-installer.jar", "1.6.4",
                "net.minecraftforge:minecraftforge:9.11.1.965", "universal.jar",
                "1.6.4-Forge9.11.1.965", null, null, libraries, universal, true);
        Map<String, byte[]> resources = Map.of(dependencyServedPath, dependency);

        try (TestServer server = startServer(
                rawServer, installerJar, installerServedPath, resources)) {
            ExternalLoaderInstaller installer = newInstaller(
                    new FileDownloader(),
                    wrongProvider,
                    URI.create("https://maven.example/version_manifest_v2.json"));
            URI installerUri = URI.create("https://maven.example" + installerOriginalPath);

            InstalledVersion installed = installer.install(
                    "Forge", "1.6.4", "snapshot-forge", installerUri, gameDirectory,
                    snapshot, DownloadListener.NONE, new DownloadCancellationToken());

            assertEquals(0, wrongCalls.get());
            assertTrue(chosenCalls.get() > 0);
            assertTrue(server.requestedPaths().stream()
                    .allMatch(path -> path.startsWith("/chosen/")));
            assertTrue(server.count(installerServedPath) >= 1);
            assertTrue(server.count(installerServedPath + ".sha1") >= 1);
            assertTrue(server.count(dependencyServedPath) >= 1);
            assertArrayEquals(universal, Files.readAllBytes(gameDirectory.resolve(
                    "libraries/net/minecraftforge/minecraftforge/9.11.1.965/"
                            + "minecraftforge-9.11.1.965.jar")));
            assertArrayEquals(dependency, Files.readAllBytes(gameDirectory.resolve(
                    "libraries/org/example/legacy-lib/1.0/legacy-lib-1.0.jar")));
            assertEquals("snapshot-forge", installed.id());
            assertNoInstallTemporaryDirectories();
        }
    }

    private void prepareBaseVersion() throws IOException {
        Path baseDirectory = Files.createDirectories(gameDirectory.resolve("versions/1.20.1"));
        Files.writeString(baseDirectory.resolve("1.20.1.json"), """
                {
                  "id": "1.20.1",
                  "mainClass": "base.Main"
                }
                """, StandardCharsets.UTF_8);
        Files.write(baseDirectory.resolve("1.20.1.jar"), new byte[]{1});
    }

    private ExternalLoaderInstaller newInstaller() {
        return newInstaller(new FileDownloader());
    }

    private ExternalLoaderInstaller newInstaller(FileDownloader fileDownloader) {
        return newInstaller(
                fileDownloader,
                DownloadSourceProvider.defaults(),
                VersionManifestService.DEFAULT_MANIFEST_URI);
    }

    private ExternalLoaderInstaller newInstaller(
            FileDownloader fileDownloader,
            DownloadSourceProvider sourceProvider,
            URI manifestUri
    ) {
        MetadataService metadata = new MetadataService();
        VersionInstaller versionInstaller = new VersionInstaller(
                metadata,
                new VersionManifestService(sourceProvider),
                new DownloadPlanner(sourceProvider),
                new AssetDownloadPlanner(sourceProvider),
                fileDownloader
        );
        return new ExternalLoaderInstaller(
                versionInstaller,
                new JavaLocator(),
                fileDownloader,
                metadata,
                manifestUri,
                gameDirectory.resolve("cache/version_manifest_v2.json"),
                autoApprove(),
                sourceProvider
        );
    }

    private static VersionInstaller newVersionInstaller(FileDownloader fileDownloader) {
        DownloadSourceProvider sourceProvider = DownloadSourceProvider.defaults();
        return new VersionInstaller(
                new MetadataService(),
                new VersionManifestService(sourceProvider),
                new DownloadPlanner(sourceProvider),
                new AssetDownloadPlanner(sourceProvider),
                fileDownloader
        );
    }

    private static InstallerApprovalService autoApprove() {
        InstallerApprovalService approval = new InstallerApprovalService();
        approval.setApproval(request -> CompletableFuture.completedFuture(true));
        return approval;
    }

    private byte[] prepareLegacyBaseVersion(String gameVersion) throws IOException {
        byte[] clientJar = ("client-" + gameVersion).getBytes(StandardCharsets.UTF_8);
        Path baseDirectory = Files.createDirectories(
                gameDirectory.resolve("versions").resolve(gameVersion));
        Files.writeString(baseDirectory.resolve(gameVersion + ".json"), """
                {
                  "id": "%s",
                  "type": "release",
                  "mainClass": "base.Main",
                  "assetIndex": {"id": "legacy-%s"},
                  "libraries": [{
                    "name": "org.example:vanilla:1.0",
                    "downloads": {"artifact": {
                      "path": "org/example/vanilla/1.0/vanilla-1.0.jar"
                    }}
                  }]
                }
                """.formatted(gameVersion, gameVersion), StandardCharsets.UTF_8);
        Files.write(baseDirectory.resolve(gameVersion + ".jar"), clientJar);
        writeBytes(gameDirectory.resolve(
                        "libraries/org/example/vanilla/1.0/vanilla-1.0.jar"),
                "vanilla-library".getBytes(StandardCharsets.UTF_8));
        writeBytes(gameDirectory.resolve(
                        "assets/indexes/legacy-" + gameVersion + ".json"),
                "{\"objects\":{}}".getBytes(StandardCharsets.UTF_8));
        return clientJar;
    }

    private Path writeLegacyInstallerJar(
            String fileName,
            String installMinecraft,
            String installPath,
            String embeddedFile,
            String versionInfoId,
            String inheritsFrom,
            String jarField,
            String librariesJson,
            byte[] universal,
            boolean includeUniversal
    ) throws IOException {
        Path installerJar = gameDirectory.resolve("source").resolve(fileName);
        String profile = legacyProfileJson(
                installMinecraft, installPath, embeddedFile, versionInfoId,
                inheritsFrom, jarField, librariesJson);
        Map<String, byte[]> entries = new LinkedHashMap<>();
        if (includeUniversal) {
            entries.put(embeddedFile, universal);
        }
        writeInstallerArchive(installerJar, profile, entries, null);
        return installerJar;
    }

    private static String legacyProfileJson(
            String installMinecraft,
            String installPath,
            String embeddedFile,
            String versionInfoId,
            String inheritsFrom,
            String jarField,
            String librariesJson
    ) {
        StringBuilder versionInfo = new StringBuilder();
        versionInfo.append("\"id\": \"").append(versionInfoId).append("\",");
        if (inheritsFrom != null) {
            versionInfo.append("\"inheritsFrom\": \"").append(inheritsFrom).append("\",");
        }
        if (jarField != null) {
            versionInfo.append("\"jar\": \"").append(jarField).append("\",");
        }
        versionInfo.append("\"type\": \"release\",")
                .append("\"mainClass\": \"net.minecraft.launchwrapper.Launch\",")
                .append("\"minecraftArguments\": \"--username ${auth_player_name} "
                        + "--session ${auth_session} --version ${version_name} "
                        + "--gameDir ${game_directory} --assetsDir ${game_assets} "
                        + "--tweakClass cpw.mods.fml.common.launcher.FMLTweaker\",")
                .append("\"libraries\": ").append(librariesJson);
        return """
                {
                  "install": {
                    "profileName": "Forge",
                    "target": "%s",
                    "path": "%s",
                    "filePath": "%s",
                    "minecraft": "%s"
                  },
                  "versionInfo": { %s }
                }
                """.formatted(
                versionInfoId, installPath, embeddedFile, installMinecraft, versionInfo);
    }

    private static String forgeLibraryJson(String libraryName) {
        return "[{\"name\": \"" + libraryName
                + "\", \"url\": \"https://maven.minecraftforge.net/\"}]";
    }

    private static void writeInstallerArchive(
            Path installerJar,
            String profileJson,
            Map<String, byte[]> entries,
            String versionJson
    ) throws IOException {
        Files.createDirectories(installerJar.getParent());
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(installerJar))) {
            writeJarEntry(output, "install_profile.json",
                    profileJson.getBytes(StandardCharsets.UTF_8));
            if (versionJson != null) {
                writeJarEntry(output, "version.json",
                        versionJson.getBytes(StandardCharsets.UTF_8));
            }
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                writeJarEntry(output, entry.getKey(), entry.getValue());
            }
        }
    }

    private static void writeJarEntry(JarOutputStream output, String name, byte[] content)
            throws IOException {
        output.putNextEntry(new JarEntry(name));
        output.write(content);
        output.closeEntry();
    }

    private static void writeBytes(Path path, byte[] content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.write(path, content);
    }

    private static HttpServer allocateServer() throws IOException {
        return HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    }

    private static TestServer startServer(
            HttpServer rawServer,
            Path installerJar,
            String installerPath,
            Map<String, byte[]> resources
    ) throws IOException {
        byte[] installerBytes = Files.readAllBytes(installerJar);
        Map<String, byte[]> files = new LinkedHashMap<>(resources);
        files.put(installerPath, installerBytes);
        files.put(installerPath + ".sha1",
                (HashVerifier.sha1(installerBytes) + "\n").getBytes(StandardCharsets.UTF_8));
        Map<String, AtomicInteger> requests = new ConcurrentHashMap<>();
        rawServer.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requests.computeIfAbsent(path, key -> new AtomicInteger()).incrementAndGet();
            byte[] body = files.get(path);
            if (body == null) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        rawServer.start();
        return new TestServer(rawServer, requests);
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
                String query = original.getRawQuery() == null
                        ? ""
                        : "?" + original.getRawQuery();
                return List.of(URI.create(base + "/" + host + path + query));
            }
        };
    }

    private void assertNoInstallTemporaryDirectories() throws IOException {
        try (var entries = Files.list(gameDirectory)) {
            assertTrue(entries.noneMatch(path -> path.getFileName().toString()
                    .startsWith(".caml-forge-install-")));
        }
        Path versions = gameDirectory.resolve("versions");
        if (Files.isDirectory(versions)) {
            try (var entries = Files.list(versions)) {
                assertTrue(entries.noneMatch(path -> path.getFileName().toString()
                        .startsWith(".caml-version-install-")));
            }
        }
        Path libraries = gameDirectory.resolve("libraries");
        if (Files.isDirectory(libraries)) {
            try (var entries = Files.list(libraries)) {
                assertTrue(entries.noneMatch(path -> {
                    String name = path.getFileName().toString();
                    return name.startsWith(".caml-library-backup-")
                            || name.startsWith(".caml-library-pending-");
                }));
            }
        }
    }

    private static final class TestServer implements AutoCloseable {
        private final HttpServer server;
        private final Map<String, AtomicInteger> requests;

        private TestServer(HttpServer server, Map<String, AtomicInteger> requests) {
            this.server = server;
            this.requests = requests;
        }

        URI uri(String path) {
            return URI.create("http://127.0.0.1:"
                    + server.getAddress().getPort() + path);
        }

        int count(String path) {
            AtomicInteger count = requests.get(path);
            return count == null ? 0 : count.get();
        }

        Set<String> requestedPaths() {
            return requests.keySet();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    private static void createLegacyInstallerJar(
            Path installerJar, String libraryBase, byte[] universal) throws IOException {
        String profile = """
                {
                  "install": {
                    "profileName": "Forge",
                    "target": "1.20.1-ForgeLegacy47.4.26",
                    "path": "net.minecraftforge:forge:%s",
                    "version": "Forge %s",
                    "filePath": "%s",
                    "minecraft": "1.20.1"
                  },
                  "versionInfo": {
                    "id": "1.20.1-ForgeLegacy47.4.26",
                    "type": "release",
                    "inheritsFrom": "1.20.1",
                    "jar": "1.20.1",
                    "mainClass": "net.minecraft.launchwrapper.Launch",
                    "libraries": [
                      {"name": "net.minecraftforge:forge:%s", "url": "https://maven.minecraftforge.net/"},
                      {"name": "org.example:legacy-lib:1.0", "url": "%s"}
                    ]
                  }
                }
                """.formatted(FORGE_VERSION, FORGE_VERSION, UNIVERSAL_FILE, FORGE_VERSION,
                libraryBase);
        Files.createDirectories(installerJar.getParent());
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(installerJar))) {
            output.putNextEntry(new JarEntry("install_profile.json"));
            output.write(profile.getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
            output.putNextEntry(new JarEntry(UNIVERSAL_FILE));
            output.write(universal);
            output.closeEntry();
        }
    }

    private static JsonObject findLibrary(JsonObject profile, String name) {
        JsonArray libraries = profile.getAsJsonArray("libraries");
        for (JsonElement element : libraries) {
            JsonObject library = element.getAsJsonObject();
            if (name.equals(library.get("name").getAsString())) {
                return library;
            }
        }
        throw new AssertionError("未找到库: " + name);
    }

    private static void respond(HttpExchange exchange, byte[] body) throws IOException {
        exchange.sendResponseHeaders(200, body.length);
        try (var output = exchange.getResponseBody()) {
            output.write(body);
        }
    }
}
