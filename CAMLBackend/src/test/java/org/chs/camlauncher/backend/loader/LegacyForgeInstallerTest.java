package org.chs.camlauncher.backend.loader;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.download.plan.AssetDownloadPlanner;
import org.chs.camlauncher.backend.download.plan.DownloadPlanner;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.install.VersionInstaller;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.VersionManifestService;
import org.chs.camlauncher.backend.runtime.locator.JavaLocator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        MetadataService metadata = new MetadataService();
        FileDownloader fileDownloader = new FileDownloader();
        DownloadSourceProvider sourceProvider = DownloadSourceProvider.defaults();
        VersionInstaller versionInstaller = new VersionInstaller(
                metadata,
                new VersionManifestService(sourceProvider),
                new DownloadPlanner(sourceProvider),
                new AssetDownloadPlanner(sourceProvider),
                fileDownloader
        );
        InstallerApprovalService approval = new InstallerApprovalService();
        approval.setApproval(request -> CompletableFuture.completedFuture(true));
        return new ExternalLoaderInstaller(
                versionInstaller,
                new JavaLocator(),
                fileDownloader,
                metadata,
                VersionManifestService.DEFAULT_MANIFEST_URI,
                gameDirectory.resolve("cache/version_manifest_v2.json"),
                approval,
                sourceProvider
        );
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
