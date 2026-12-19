package org.chs.camlauncher.backend.modpack;import org.chs.camlauncher.backend.instance.install.VersionInstaller;


import com.google.gson.Gson;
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
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.io.ArchiveExtractionGuard;
import org.chs.camlauncher.backend.loader.FakeForgeInstallerMain;
import org.chs.camlauncher.backend.loader.ExternalLoaderInstaller;
import org.chs.camlauncher.backend.loader.InstallerApprovalService;
import org.chs.camlauncher.backend.loader.fabric.FabricInstaller;
import org.chs.camlauncher.backend.loader.fabric.FabricService;
import org.chs.camlauncher.backend.loader.quilt.QuiltInstaller;
import org.chs.camlauncher.backend.loader.quilt.QuiltService;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.VersionManifestService;
import org.chs.camlauncher.backend.mod.model.ModDownloadResult;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.mod.source.CurseForgeClient;
import org.chs.camlauncher.backend.runtime.locator.JavaLocator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModpackInstallerTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void rejectsInvalidArchiveAndCleansTemporaryInstance() throws Exception {
        byte[] content = "not a zip".getBytes(StandardCharsets.UTF_8);
        HttpServer server = serve(content);
        try {
            Path gameDirectory = temporaryDirectory.resolve("game");
            ModFile file = modFile(server, "bad.mrpack", content);

            BackendException error = assertThrows(BackendException.class,
                    () -> installer().install(file, gameDirectory, "Bad Pack",
                            DownloadListener.NONE, new DownloadCancellationToken()));

            assertEquals("modpack.error.invalidArchive", error.error().code());
            assertFalse(Files.exists(gameDirectory.resolve("versions/Bad Pack")));
            try (var files = Files.list(gameDirectory)) {
                assertFalse(files.anyMatch(path -> path.getFileName().toString()
                        .startsWith(".caml-modpack-")));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void finalizesStagedVersionIdJsonAndJarNames() throws Exception {
        Path versionDirectory = temporaryDirectory.resolve("versions/.caml-modpack-stage-demo");
        Files.createDirectories(versionDirectory);
        Files.writeString(versionDirectory.resolve(".caml-modpack-stage-demo.json"), """
                {
                  "id": ".caml-modpack-stage-demo",
                  "jar": ".caml-modpack-stage-demo",
                  "inheritsFrom": "1.20.1",
                  "mainClass": "test.Main"
                }
                """);
        Files.write(versionDirectory.resolve(".caml-modpack-stage-demo.jar"), new byte[]{1});

        ModpackInstaller.finalizeStagedVersion(
                versionDirectory, ".caml-modpack-stage-demo", "Final Pack");

        Path finalJson = versionDirectory.resolve("Final Pack.json");
        assertTrue(Files.isRegularFile(finalJson));
        assertTrue(Files.isRegularFile(versionDirectory.resolve("Final Pack.jar")));
        assertFalse(Files.exists(versionDirectory.resolve(".caml-modpack-stage-demo.json")));
        assertFalse(Files.exists(versionDirectory.resolve(".caml-modpack-stage-demo.jar")));
        var json = JsonParser.parseString(Files.readString(finalJson)).getAsJsonObject();
        assertEquals("Final Pack", json.get("id").getAsString());
        assertEquals("Final Pack", json.get("jar").getAsString());
        assertEquals("1.20.1", json.get("inheritsFrom").getAsString());
    }

    @Test
    void publishesModpackOnlyAfterLoaderAndContentComplete() throws Exception {
        Path gameDirectory = temporaryDirectory.resolve("game-modpack-success");
        Path baseDirectory = gameDirectory.resolve("versions/1.20.1");
        Files.createDirectories(baseDirectory);
        Files.writeString(baseDirectory.resolve("1.20.1.json"), """
                {
                  "id": "1.20.1",
                  "mainClass": "base.Main",
                  "javaVersion": {"component": "test", "majorVersion": 25}
                }
                """, StandardCharsets.UTF_8);

        Path installerJar = temporaryDirectory.resolve("success-forge-installer.jar");
        createFakeInstallerJar(installerJar);
        byte[] installerSha1 = HashVerifier.sha1(installerJar)
                .getBytes(StandardCharsets.UTF_8);
        byte[] contentJar = "content".getBytes(StandardCharsets.UTF_8);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String root = serverRoot(server);
        byte[] modpack = zipEntries(ordered(
                "modrinth.index.json", """
                        {
                          "name":"Final Pack",
                          "versionId":"1",
                          "dependencies":{"minecraft":"1.20.1","forge":"47.2.0"},
                          "files":[{
                            "path":"mods/example.jar",
                            "downloads":["%scontent.jar"],
                            "hashes":{"sha1":"%s"},
                            "fileSize":%d,
                            "env":{"client":"required"}
                          }]
                        }
                        """.formatted(root, HashVerifier.sha1(contentJar), contentJar.length)
                        .getBytes(StandardCharsets.UTF_8),
                "overrides/config/example.txt", "configured".getBytes(StandardCharsets.UTF_8)
        ));
        server.createContext("/installer.jar", exchange -> respond(exchange,
                Files.readAllBytes(installerJar)));
        server.createContext("/installer.jar.sha1", exchange -> respond(exchange, installerSha1));
        server.createContext("/success.mrpack", exchange -> respond(exchange, modpack));
        server.createContext("/content.jar", exchange -> respond(exchange, contentJar));
        server.start();

        try {
            VersionInstaller versionInstaller = new VersionInstaller(
                    new MetadataService(), new VersionManifestService(),
                    new DownloadPlanner(), new AssetDownloadPlanner(), new FileDownloader());
            FileDownloader downloader = new FileDownloader();
            URI manifest = URI.create("https://example.invalid/version_manifest_v2.json");
            Path cache = temporaryDirectory.resolve("success-manifest.json");
            ExternalLoaderInstaller external = new ExternalLoaderInstaller(
                    versionInstaller, new JavaLocator(), downloader,
                    new MetadataService(), manifest, cache, autoApprove());
            String forgeInstaller = "https://maven.minecraftforge.net/net/minecraftforge/forge/"
                    + "1.20.1-47.2.0/forge-1.20.1-47.2.0-installer.jar";
            String localInstaller = root + "installer.jar";
            external.setSources(List.of(new DownloadSource() {
                @Override
                public String name() {
                    return "test";
                }

                @Override
                public List<URI> candidates(URI original) {
                    String value = original.toString();
                    if (value.equals(forgeInstaller) || value.equals(forgeInstaller + ".sha1")) {
                        return List.of(URI.create(localInstaller + (value.endsWith(".sha1")
                                ? ".sha1" : "")));
                    }
                    return List.of();
                }
            }));

            ModpackInstaller modpackInstaller = new ModpackInstaller(
                    versionInstaller,
                    new FabricInstaller(versionInstaller, new FabricService(), downloader, manifest, cache),
                    new QuiltInstaller(versionInstaller, new QuiltService(), downloader, manifest, cache),
                    external, downloader, manifest, cache);
            ModFile file = modFile(server, "success.mrpack", modpack);
            Path finalDirectory = gameDirectory.resolve("versions/Final Pack");
            DownloadListener listener = progress -> {
                if ("mods/example.jar".equals(progress.label())) {
                    assertFalse(Files.exists(finalDirectory));
                }
            };

            ModDownloadResult result = modpackInstaller.install(
                    file, gameDirectory, "Final Pack", listener, new DownloadCancellationToken());

            assertEquals(finalDirectory.toAbsolutePath().normalize(),
                    result.path().toAbsolutePath().normalize());
            assertTrue(Files.isRegularFile(finalDirectory.resolve("Final Pack.json")));
            assertTrue(Files.isRegularFile(finalDirectory.resolve("mods/example.jar")));
            assertTrue(Files.isRegularFile(finalDirectory.resolve("config/example.txt")));
            assertTrue(ModpackLayout.isModpack(finalDirectory));
            var json = JsonParser.parseString(Files.readString(
                    finalDirectory.resolve("Final Pack.json"))).getAsJsonObject();
            assertEquals("Final Pack", json.get("id").getAsString());
            assertNoModpackStaging(gameDirectory.resolve("versions"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void installsCurseForgeManifestWithBulkContentResolution() throws Exception {
        Path gameDirectory = temporaryDirectory.resolve("game-curseforge");
        Path baseDirectory = gameDirectory.resolve("versions/1.20.1");
        Files.createDirectories(baseDirectory);
        Files.writeString(baseDirectory.resolve("1.20.1.json"), """
                {
                  "id": "1.20.1",
                  "mainClass": "base.Main",
                  "javaVersion": {"component": "test", "majorVersion": 25}
                }
                """, StandardCharsets.UTF_8);

        Path installerJar = temporaryDirectory.resolve("curse-forge-installer.jar");
        createFakeInstallerJar(installerJar);
        byte[] installerSha1 = HashVerifier.sha1(installerJar)
                .getBytes(StandardCharsets.UTF_8);
        byte[] contentJar = "content".getBytes(StandardCharsets.UTF_8);
        byte[] resourcePack = "pack".getBytes(StandardCharsets.UTF_8);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String root = serverRoot(server);
        byte[] modpack = zipEntries(ordered(
                "manifest.json", """
                        {
                          "manifestType": "minecraftModpack",
                          "name": "Curse Pack",
                          "version": "1.0",
                          "minecraft": {
                            "version": "1.20.1",
                            "modLoaders": [{"id": "forge-47.2.0", "primary": true}]
                          },
                          "files": [
                            {"projectID": 123, "fileID": 456, "required": true},
                            {"projectID": 124, "fileID": 457, "required": true},
                            {"projectID": 125, "fileID": 458, "required": false}
                          ],
                          "overrides": "overrides"
                        }
                        """.getBytes(StandardCharsets.UTF_8),
                "overrides/config/example.txt", "configured".getBytes(StandardCharsets.UTF_8)
        ));
        server.createContext("/curse-pack.zip", exchange -> respond(exchange, modpack));
        server.createContext("/installer.jar", exchange -> respond(exchange,
                Files.readAllBytes(installerJar)));
        server.createContext("/installer.jar.sha1", exchange -> respond(exchange, installerSha1));
        server.createContext("/content.jar", exchange -> respond(exchange, contentJar));
        server.createContext("/resourcepack.zip", exchange -> respond(exchange, resourcePack));
        server.createContext("/v1/mods/files", exchange -> respond(exchange, """
                {"data":[
                  {"id":456,"modId":123,"displayName":"Example Mod","fileName":"example.jar",
                   "gameVersions":["1.20.1","Forge"],"fileLength":%d,
                   "fileDate":"2026-01-01T00:00:00Z","downloadCount":1,
                   "downloadUrl":"%scontent.jar","hashes":[{"algo":1,"value":"%s"}]},
                  {"id":457,"modId":124,"displayName":"Example Pack","fileName":"pack.zip",
                   "gameVersions":["1.20.1"],"fileLength":%d,
                   "fileDate":"2026-01-01T00:00:00Z","downloadCount":1,
                   "downloadUrl":"%sresourcepack.zip","hashes":[{"algo":1,"value":"%s"}]}
                ]}
                """.formatted(contentJar.length, root, HashVerifier.sha1(contentJar),
                resourcePack.length, root, HashVerifier.sha1(resourcePack))));
        server.createContext("/v1/mods", exchange -> respond(exchange, """
                {"data":[{"id":123,"classId":6},{"id":124,"classId":12}]}
                """));
        server.start();

        try {
            VersionInstaller versionInstaller = new VersionInstaller(
                    new MetadataService(), new VersionManifestService(),
                    new DownloadPlanner(), new AssetDownloadPlanner(), new FileDownloader());
            FileDownloader downloader = new FileDownloader();
            URI manifest = URI.create("https://example.invalid/version_manifest_v2.json");
            Path cache = temporaryDirectory.resolve("curse-manifest.json");
            ExternalLoaderInstaller external = new ExternalLoaderInstaller(
                    versionInstaller, new JavaLocator(), downloader,
                    new MetadataService(), manifest, cache, autoApprove());
            String forgeInstaller = "https://maven.minecraftforge.net/net/minecraftforge/forge/"
                    + "1.20.1-47.2.0/forge-1.20.1-47.2.0-installer.jar";
            String localInstaller = root + "installer.jar";
            external.setSources(List.of(new DownloadSource() {
                @Override
                public String name() {
                    return "test";
                }

                @Override
                public List<URI> candidates(URI original) {
                    String value = original.toString();
                    if (value.equals(forgeInstaller) || value.equals(forgeInstaller + ".sha1")) {
                        return List.of(URI.create(localInstaller + (value.endsWith(".sha1")
                                ? ".sha1" : "")));
                    }
                    return List.of();
                }
            }));

            CurseForgeClient curseForge = new CurseForgeClient(
                    HttpClient.newHttpClient(), URI.create(root + "v1/"), "test-key");
            ModpackInstaller modpackInstaller = new ModpackInstaller(
                    versionInstaller,
                    new FabricInstaller(versionInstaller, new FabricService(), downloader, manifest, cache),
                    new QuiltInstaller(versionInstaller, new QuiltService(), downloader, manifest, cache),
                    external, downloader, curseForge, manifest, cache);
            ModFile file = new ModFile(
                    ModSource.CURSEFORGE, "999", "1000", "Curse Pack", "1.0",
                    "curse-pack.zip", List.of(URI.create(root + "curse-pack.zip")),
                    HashVerifier.sha1(modpack), null, modpack.length,
                    List.of("1.20.1"), List.of("forge"), List.of(), "", 0);

            ModDownloadResult result = modpackInstaller.install(
                    file, gameDirectory, "Curse Pack",
                    DownloadListener.NONE, new DownloadCancellationToken());

            Path finalDirectory = gameDirectory.resolve("versions/Curse Pack");
            assertEquals(finalDirectory, result.path());
            assertEquals("content", Files.readString(finalDirectory.resolve("mods/example.jar")));
            assertEquals("pack", Files.readString(
                    finalDirectory.resolve("resourcepacks/pack.zip")));
            assertEquals("configured", Files.readString(
                    finalDirectory.resolve("config/example.txt")));
            assertTrue(ModpackLayout.isModpack(finalDirectory));
            assertTrue(Files.readString(finalDirectory.resolve(ModpackLayout.MARKER_FILE))
                    .contains("\"source\":\"curseforge\""));
            assertNoModpackStaging(gameDirectory.resolve("versions"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsModpackWithoutMinecraftDependency() throws Exception {
        byte[] content = zip("""
                {"name":"Missing MC","versionId":"1","dependencies":{},"files":[]}
                """);
        HttpServer server = serve(content);
        try {
            Path gameDirectory = temporaryDirectory.resolve("game-missing-minecraft");
            ModFile file = modFile(server, "missing.mrpack", content);

            BackendException error = assertThrows(BackendException.class,
                    () -> installer().install(file, gameDirectory, "Missing MC",
                            DownloadListener.NONE, new DownloadCancellationToken()));

            assertEquals("modpack.error.missingMinecraft", error.error().code());
            assertFalse(Files.exists(gameDirectory.resolve("versions/Missing MC")));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rollsBackLoaderLibrariesWhenModpackContentFails() throws Exception {
        Path gameDirectory = temporaryDirectory.resolve("game-forge-rollback");
        Path baseDirectory = gameDirectory.resolve("versions/1.20.1");
        Files.createDirectories(baseDirectory);
        Files.writeString(baseDirectory.resolve("1.20.1.json"), """
                {
                  "id": "1.20.1",
                  "mainClass": "base.Main",
                  "javaVersion": {"component": "test", "majorVersion": 25}
                }
                """, StandardCharsets.UTF_8);

        Path installerJar = temporaryDirectory.resolve("fake-forge-installer.jar");
        createFakeInstallerJar(installerJar);
        byte[] installerSha1 = HashVerifier.sha1(installerJar)
                .getBytes(StandardCharsets.UTF_8);

        byte[] modpack = zip("""
                {
                  "name":"Rollback Pack",
                  "versionId":"1",
                  "dependencies":{"minecraft":"1.20.1","forge":"47.2.0"},
                  "files":[{
                    "path":"../evil.jar",
                    "downloads":["http://127.0.0.1/evil.jar"],
                    "hashes":{"sha1":"abc"},
                    "fileSize":1,
                    "env":{"client":"required"}
                  }]
                }
                """);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/installer.jar", exchange -> respond(exchange,
                Files.readAllBytes(installerJar)));
        server.createContext("/installer.jar.sha1", exchange -> respond(exchange, installerSha1));
        server.createContext("/rollback.mrpack", exchange -> respond(exchange, modpack));
        server.start();

        try {
            VersionInstaller versionInstaller = new VersionInstaller(
                    new MetadataService(),
                    new VersionManifestService(),
                    new DownloadPlanner(),
                    new AssetDownloadPlanner(),
                    new FileDownloader()
            );
            FileDownloader downloader = new FileDownloader();
            URI manifest = URI.create("https://example.invalid/version_manifest_v2.json");
            Path cache = temporaryDirectory.resolve("rollback-manifest.json");
            ExternalLoaderInstaller external = new ExternalLoaderInstaller(
                    versionInstaller, new JavaLocator(), downloader,
                    new MetadataService(), manifest, cache, autoApprove());
            String forgeInstaller = "https://maven.minecraftforge.net/net/minecraftforge/forge/"
                    + "1.20.1-47.2.0/forge-1.20.1-47.2.0-installer.jar";
            String localInstaller = "http://127.0.0.1:"
                    + server.getAddress().getPort() + "/installer.jar";
            DownloadSource localSource = new DownloadSource() {
                @Override
                public String name() {
                    return "test";
                }

                @Override
                public List<URI> candidates(URI original) {
                    String value = original.toString();
                    if (value.equals(forgeInstaller) || value.equals(forgeInstaller + ".sha1")) {
                        return List.of(URI.create(localInstaller + (value.endsWith(".sha1")
                                ? ".sha1" : "")));
                    }
                    return List.of();
                }
            };
            external.setSources(List.of(localSource));

            ModpackInstaller modpackInstaller = new ModpackInstaller(
                    versionInstaller,
                    new FabricInstaller(versionInstaller, new FabricService(), downloader, manifest, cache),
                    new QuiltInstaller(versionInstaller, new QuiltService(), downloader, manifest, cache),
                    external,
                    downloader,
                    manifest,
                    cache
            );
            ModFile file = modFile(server, "rollback.mrpack", modpack);

            assertThrows(BackendException.class, () -> modpackInstaller.install(
                    file, gameDirectory, "Rollback Pack",
                    DownloadListener.NONE, new DownloadCancellationToken()));

            assertFalse(Files.exists(gameDirectory.resolve(
                    "libraries/org/example/loader-lib/1.0/loader-lib-1.0.jar")));
            assertFalse(Files.exists(gameDirectory.resolve("versions/Rollback Pack")));
            assertNoModpackStaging(gameDirectory.resolve("versions"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsModpackFileWithoutSha1OrSize() throws Exception {
        ModrinthModpackIndex index = new ModrinthModpackIndex(
                "Invalid", "1", "", Map.of("minecraft", "1.20.1"),
                List.of(new ModrinthModpackIndex.File(
                        "mods/example.jar",
                        List.of(URI.create("http://127.0.0.1/example.jar")),
                        "", 0, "required")));

        assertThrows(BackendException.class, () -> installer().downloadFiles(
                index, temporaryDirectory.resolve("content"), "Invalid",
                DownloadListener.NONE, new DownloadCancellationToken()));
    }

    @Test
    void rejectsModpackArchiveWithoutContentHash() throws Exception {
        byte[] content = zip("""
                {"name":"No Hash","versionId":"1","dependencies":{"minecraft":"1.20.1"},"files":[]}
                """);
        HttpServer server = serve(content);
        try {
            Path gameDirectory = temporaryDirectory.resolve("game-no-hash");
            ModFile file = new ModFile(
                    ModSource.MODRINTH, "project", "version", "No Hash Pack", "1.0",
                    "no-hash.mrpack", List.of(URI.create(serverRoot(server) + "no-hash.mrpack")),
                    null, null, content.length,
                    List.of("1.20.1"), List.of(), List.of(), "", 0);

            BackendException error = assertThrows(BackendException.class,
                    () -> installer().install(file, gameDirectory, "No Hash Pack",
                            DownloadListener.NONE, new DownloadCancellationToken()));

            assertEquals("mod.error.hashMissing", error.error().code());
            assertFalse(Files.exists(gameDirectory.resolve("versions/No Hash Pack")));
            try (var files = Files.list(gameDirectory)) {
                assertFalse(files.anyMatch(path -> path.getFileName().toString()
                        .startsWith(".caml-modpack-")));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void acceptsModpackArchiveWithMd5Fallback() throws Exception {
        byte[] content = zip("""
                {"name":"MD5","versionId":"1","dependencies":{},"files":[]}
                """);
        String md5 = HashVerifier.md5(content);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/md5.mrpack", exchange -> respond(exchange, content));
        server.start();
        try {
            Path gameDirectory = temporaryDirectory.resolve("game-md5");
            ModFile file = new ModFile(
                    ModSource.CURSEFORGE, "project", "version", "MD5 Pack", "1.0",
                    "md5.mrpack", List.of(URI.create(serverRoot(server) + "md5.mrpack")),
                    null, md5, content.length,
                    List.of("1.20.1"), List.of(), List.of(), "", 0);

            BackendException error = assertThrows(BackendException.class,
                    () -> installer().install(file, gameDirectory, "MD5 Pack",
                            DownloadListener.NONE, new DownloadCancellationToken()));

            assertEquals("modpack.error.missingMinecraft", error.error().code());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsDuplicateModpackFilePaths() throws Exception {
        ModrinthModpackIndex.File file = new ModrinthModpackIndex.File(
                "mods/example.jar",
                List.of(URI.create("http://127.0.0.1/example.jar")),
                "abc", 1, "required");
        ModrinthModpackIndex index = new ModrinthModpackIndex(
                "Duplicate", "1", "", Map.of("minecraft", "1.20.1"),
                List.of(file, file));

        assertThrows(BackendException.class, () -> installer().downloadFiles(
                index, temporaryDirectory.resolve("content-duplicate"), "Duplicate",
                DownloadListener.NONE, new DownloadCancellationToken()));
    }

    @Test
    void rejectsModpackFileThatConflictsWithOverride() throws Exception {
        Path archive = writeZip("override-conflict.mrpack", zipEntries(ordered(
                "modrinth.index.json", "{}".getBytes(StandardCharsets.UTF_8),
                "overrides/mods/example.jar", "override".getBytes(StandardCharsets.UTF_8)
        )));
        Path instance = temporaryDirectory.resolve("content-override");
        ModpackInstaller installer = installer();
        installer.extractOverrides(archive, instance, "Conflict.mrpack",
                new ArchiveExtractionGuard(), new DownloadCancellationToken());
        ModrinthModpackIndex index = new ModrinthModpackIndex(
                "Conflict", "1", "", Map.of("minecraft", "1.20.1"),
                List.of(new ModrinthModpackIndex.File(
                        "mods/example.jar",
                        List.of(URI.create("http://127.0.0.1/example.jar")),
                        "abc", 1, "required")));

        assertThrows(BackendException.class, () -> installer.downloadFiles(
                index, instance, "Conflict.mrpack",
                DownloadListener.NONE, new DownloadCancellationToken()));
    }

    @Test
    void rejectsDuplicateOverridePaths() throws Exception {
        Path archive = writeZip("duplicate-override.mrpack", zipEntriesWithDuplicates(
                "overrides/config/value.txt", "one".getBytes(StandardCharsets.UTF_8),
                "client-overrides/config/value.txt", "two".getBytes(StandardCharsets.UTF_8)));

        assertThrows(BackendException.class, () -> installer().extractOverrides(
                archive, temporaryDirectory.resolve("duplicate-override"), "Duplicate.mrpack",
                new ArchiveExtractionGuard(), new DownloadCancellationToken()));
    }

    @Test
    void rejectsModpackArchiveEntryCountOverLimit() throws Exception {
        Path archive = writeZip("many-overrides.mrpack", zipEntries(ordered(
                "overrides/mods/a.jar", "a".getBytes(StandardCharsets.UTF_8),
                "overrides/mods/b.jar", "b".getBytes(StandardCharsets.UTF_8)
        )));

        assertThrows(BackendException.class, () -> installer().extractOverrides(
                archive, temporaryDirectory.resolve("many"), "Many.mrpack",
                new ArchiveExtractionGuard(1, 1024, 1024), new DownloadCancellationToken()));
    }

    @Test
    void rejectsModpackOverrideOverSingleEntryLimit() throws Exception {
        Path archive = writeZip("large-override.mrpack", zipEntries(Map.of(
                "overrides/config/value.txt", "toolarge".getBytes(StandardCharsets.UTF_8)
        )));

        assertThrows(BackendException.class, () -> installer().extractOverrides(
                archive, temporaryDirectory.resolve("large"), "Large.mrpack",
                new ArchiveExtractionGuard(10, 4, 1024), new DownloadCancellationToken()));
    }

    @Test
    void cancellationStopsOverrideExtraction() throws Exception {
        Path archive = writeZip("cancelled-overrides.mrpack", zipEntries(ordered(
                "overrides/mods/example.jar", "override".getBytes(StandardCharsets.UTF_8)
        )));
        Path instance = temporaryDirectory.resolve("cancelled-overrides");
        DownloadCancellationToken token = new DownloadCancellationToken();
        token.cancel();

        assertThrows(InterruptedException.class, () -> installer().extractOverrides(
                archive, instance, "Cancelled.mrpack",
                new ArchiveExtractionGuard(), token));

        assertFalse(Files.exists(instance.resolve("mods/example.jar")));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 5})
    void modrinthExplicitSnapshotFreezesLoaderSourceArchiveLimitAndConcurrency(
            int updatedConcurrency) throws Exception {
        Path gameDirectory = temporaryDirectory.resolve("game-modrinth-snapshot");
        Map<String, byte[]> contents = new LinkedHashMap<>();
        for (int index = 0; index < 6; index++) {
            contents.put("/content/mod-" + index + ".jar",
                    ("mod-content-" + index).getBytes(StandardCharsets.UTF_8));
        }

        try (TestServer server = new TestServer()) {
            serveFabricLoader(server);
            ContentGate gate = new ContentGate(contents);
            server.serve("/content/", gate::handle);
            server.start();

            StringBuilder files = new StringBuilder();
            int index = 0;
            for (Map.Entry<String, byte[]> entry : contents.entrySet()) {
                if (index++ > 0) {
                    files.append(',');
                }
                String name = entry.getKey().substring("/content/".length());
                files.append("""
                        {"path":"mods/%s","downloads":["%s%s"],
                         "hashes":{"sha1":"%s"},"fileSize":%d,"env":{"client":"required"}}
                        """.formatted(name, server.base(), entry.getKey(),
                        HashVerifier.sha1(entry.getValue()), entry.getValue().length));
            }
            byte[] modpack = zipEntries(ordered(
                    "modrinth.index.json", ("""
                            {
                              "name": "Modrinth Snapshot Pack",
                              "versionId": "1",
                              "dependencies": {"minecraft": "1.21.4", "fabric-loader": "0.20.1"},
                              "files": [%s]
                            }
                            """.formatted(files)).getBytes(StandardCharsets.UTF_8),
                    "overrides/config/example.txt", "configured".getBytes(StandardCharsets.UTF_8)
            ));

            ModpackInstaller installer = snapshotInstaller(
                    wrongProvider(server),
                    null,
                    VersionManifestService.DEFAULT_MANIFEST_URI,
                    temporaryDirectory.resolve("modrinth-snapshot-manifest.json"));
            installer.setDownloadConcurrency(1);
            installer.setArchiveExtractionLimits(1,
                    ArchiveExtractionGuard.DEFAULT_MAX_ENTRY_BYTES,
                    ArchiveExtractionGuard.DEFAULT_MAX_TOTAL_BYTES);
            AtomicBoolean defaultsChanged = new AtomicBoolean();
            server.serve("/pack.mrpack", exchange -> {
                if (defaultsChanged.compareAndSet(false, true)) {
                    installer.setDownloadConcurrency(updatedConcurrency);
                    installer.setArchiveExtractionLimits(1, 1, 1);
                }
                respond(exchange, modpack);
            });
            DownloadTaskSnapshot snapshot = explicitSnapshot(2, 20, chosenSources(server));
            ModFile file = modFileAt(server.base(), "pack.mrpack", modpack);

            ModDownloadResult result = installer.install(file, gameDirectory,
                    "Modrinth Snapshot Pack", snapshot, DownloadListener.NONE,
                    new DownloadCancellationToken());

            Path finalDirectory = gameDirectory.resolve("versions/Modrinth Snapshot Pack");
            assertEquals(finalDirectory.toAbsolutePath().normalize(),
                    result.path().toAbsolutePath().normalize());
            assertEquals("configured", Files.readString(finalDirectory.resolve("config/example.txt")));
            for (Map.Entry<String, byte[]> entry : contents.entrySet()) {
                String name = entry.getKey().substring("/content/".length());
                assertEquals(new String(entry.getValue(), StandardCharsets.UTF_8),
                        Files.readString(finalDirectory.resolve("mods").resolve(name)));
            }
            assertEquals(2, gate.maxActive.get(), "内容下载应使用显式快照并发度");
            assertEquals(0, gate.twoArrived.getCount());
            assertFalse(gate.gateTimedOut.get(), "内容下载并发未达到快照并发度");
            assertTrue(defaultsChanged.get());
            assertTrue(server.requests().contains(
                    "/chosen/meta.fabricmc.net/v2/versions/loader/1.21.4/0.20.1/profile/json"));
            assertTrue(server.requests().contains(
                    "/chosen/piston-meta.mojang.com/mc/game/version_manifest_v2.json"));
            assertTrue(server.requests().contains("/chosen/piston-meta.mojang.com/version.json"));
            assertTrue(server.requests().stream().noneMatch(path -> path.startsWith("/wrong/")));
            assertNoModpackStaging(gameDirectory.resolve("versions"));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 5})
    void curseForgeExplicitSnapshotFreezesLoaderSourceArchiveLimitAndConcurrency(
            int updatedConcurrency) throws Exception {
        Path gameDirectory = temporaryDirectory.resolve("game-curseforge-snapshot");
        Map<String, byte[]> contents = new LinkedHashMap<>();
        for (int index = 0; index < 6; index++) {
            contents.put("/content/cf-" + index + ".jar",
                    ("cf-content-" + index).getBytes(StandardCharsets.UTF_8));
        }
        List<String> apiKeys = new CopyOnWriteArrayList<>();

        try (TestServer server = new TestServer()) {
            serveFabricLoader(server);
            ContentGate gate = new ContentGate(contents);
            server.serve("/content/", exchange -> {
                apiKeys.add(exchange.getRequestHeaders().getFirst("x-api-key"));
                gate.handle(exchange);
            });
            server.start();

            StringBuilder cfFiles = new StringBuilder();
            StringBuilder cfRefs = new StringBuilder();
            int index = 0;
            for (Map.Entry<String, byte[]> entry : contents.entrySet()) {
                if (index > 0) {
                    cfFiles.append(',');
                    cfRefs.append(',');
                }
                long fileId = 201L + index;
                String name = entry.getKey().substring("/content/".length());
                cfFiles.append("""
                        {"id":%d,"modId":101,"displayName":"CF Mod %d","fileName":"%s",
                         "gameVersions":["1.21.4","Fabric"],"fileLength":%d,
                         "fileDate":"2026-01-01T00:00:00Z","downloadCount":1,
                         "downloadUrl":"%s%s","hashes":[{"algo":1,"value":"%s"}]}
                        """.formatted(fileId, index, name, entry.getValue().length,
                        server.base(), entry.getKey(), HashVerifier.sha1(entry.getValue())));
                cfRefs.append("{\"projectID\":101,\"fileID\":%d,\"required\":true}"
                        .formatted(fileId));
                index++;
            }
            String cfFilesJson = cfFiles.toString();
            server.serve("/v1/mods/files", exchange -> respond(exchange,
                    "{\"data\":[" + cfFilesJson + "]}"));
            server.serve("/v1/mods", exchange -> respond(exchange,
                    "{\"data\":[{\"id\":101,\"classId\":6}]}"));
            byte[] modpack = zipEntries(ordered(
                    "manifest.json", ("""
                            {
                              "manifestType": "minecraftModpack",
                              "name": "Curse Snapshot Pack",
                              "version": "1.0",
                              "minecraft": {
                                "version": "1.21.4",
                                "modLoaders": [{"id": "fabric-0.20.1", "primary": true}]
                              },
                              "files": [%s],
                              "overrides": "overrides"
                            }
                            """.formatted(cfRefs)).getBytes(StandardCharsets.UTF_8),
                    "overrides/config/example.txt", "configured".getBytes(StandardCharsets.UTF_8)
            ));

            CurseForgeClient curseForge = new CurseForgeClient(
                    HttpClient.newHttpClient(), URI.create(server.base() + "/v1/"), "test-key");
            ModpackInstaller installer = snapshotInstaller(
                    wrongProvider(server),
                    curseForge,
                    VersionManifestService.DEFAULT_MANIFEST_URI,
                    temporaryDirectory.resolve("curse-snapshot-manifest.json"));
            installer.setDownloadConcurrency(1);
            installer.setArchiveExtractionLimits(1,
                    ArchiveExtractionGuard.DEFAULT_MAX_ENTRY_BYTES,
                    ArchiveExtractionGuard.DEFAULT_MAX_TOTAL_BYTES);
            AtomicBoolean defaultsChanged = new AtomicBoolean();
            server.serve("/curse-pack.zip", exchange -> {
                if (defaultsChanged.compareAndSet(false, true)) {
                    installer.setDownloadConcurrency(updatedConcurrency);
                    installer.setArchiveExtractionLimits(1, 1, 1);
                }
                respond(exchange, modpack);
            });
            DownloadTaskSnapshot snapshot = explicitSnapshot(2, 20, chosenSources(server));
            ModFile file = new ModFile(
                    ModSource.CURSEFORGE, "999", "1000", "Curse Snapshot Pack", "1.0",
                    "curse-pack.zip", List.of(URI.create(server.base() + "/curse-pack.zip")),
                    HashVerifier.sha1(modpack), null, modpack.length,
                    List.of("1.21.4"), List.of("fabric"), List.of(), "", 0);

            ModDownloadResult result = installer.install(file, gameDirectory,
                    "Curse Snapshot Pack", snapshot, DownloadListener.NONE,
                    new DownloadCancellationToken());

            Path finalDirectory = gameDirectory.resolve("versions/Curse Snapshot Pack");
            assertEquals(finalDirectory.toAbsolutePath().normalize(),
                    result.path().toAbsolutePath().normalize());
            assertEquals("configured", Files.readString(finalDirectory.resolve("config/example.txt")));
            for (Map.Entry<String, byte[]> entry : contents.entrySet()) {
                String name = entry.getKey().substring("/content/".length());
                assertEquals(new String(entry.getValue(), StandardCharsets.UTF_8),
                        Files.readString(finalDirectory.resolve("mods").resolve(name)));
            }
            assertEquals(2, gate.maxActive.get(), "内容下载应使用显式快照并发度");
            assertEquals(0, gate.twoArrived.getCount());
            assertFalse(gate.gateTimedOut.get(), "内容下载并发未达到快照并发度");
            assertTrue(defaultsChanged.get());
            assertFalse(apiKeys.isEmpty());
            assertTrue(apiKeys.stream().allMatch("test-key"::equals),
                    "CurseForge 内容下载应保留认证头");
            assertTrue(server.requests().contains(
                    "/chosen/meta.fabricmc.net/v2/versions/loader/1.21.4/0.20.1/profile/json"));
            assertTrue(server.requests().contains(
                    "/chosen/piston-meta.mojang.com/mc/game/version_manifest_v2.json"));
            assertTrue(server.requests().contains("/chosen/piston-meta.mojang.com/version.json"));
            assertTrue(server.requests().stream().noneMatch(path -> path.startsWith("/wrong/")));
            assertNoModpackStaging(gameDirectory.resolve("versions"));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 5})
    void modrinthLegacyEntryFreezesDefaultsBeforeArchiveResponse(int updatedConcurrency)
            throws Exception {
        Path gameDirectory = temporaryDirectory.resolve("game-modrinth-legacy");
        Map<String, byte[]> contents = new LinkedHashMap<>();
        for (int index = 0; index < 4; index++) {
            contents.put("/content/legacy-" + index + ".jar",
                    ("legacy-content-" + index).getBytes(StandardCharsets.UTF_8));
        }

        try (TestServer server = new TestServer()) {
            serveVanillaFixture(server);
            ContentGate gate = new ContentGate(contents);
            server.serve("/content/", gate::handle);
            server.start();

            StringBuilder files = new StringBuilder();
            int index = 0;
            for (Map.Entry<String, byte[]> entry : contents.entrySet()) {
                if (index++ > 0) {
                    files.append(',');
                }
                String name = entry.getKey().substring("/content/".length());
                files.append("""
                        {"path":"mods/%s","downloads":["%s%s"],
                         "hashes":{"sha1":"%s"},"fileSize":%d,"env":{"client":"required"}}
                        """.formatted(name, server.base(), entry.getKey(),
                        HashVerifier.sha1(entry.getValue()), entry.getValue().length));
            }
            byte[] modpack = zipEntries(ordered(
                    "modrinth.index.json", ("""
                            {"name":"Legacy Modrinth","versionId":"1",
                             "dependencies":{"minecraft":"1.21.4"},"files":[%s]}
                            """.formatted(files)).getBytes(StandardCharsets.UTF_8),
                    "overrides/config/legacy.txt", "legacy".getBytes(StandardCharsets.UTF_8)
            ));
            ModpackInstaller installer = snapshotInstaller(
                    chosenProvider(server), null,
                    VersionManifestService.DEFAULT_MANIFEST_URI,
                    temporaryDirectory.resolve("modrinth-legacy-manifest.json"));
            installer.setDownloadConcurrency(2);
            installer.setArchiveExtractionLimits(20,
                    ArchiveExtractionGuard.DEFAULT_MAX_ENTRY_BYTES,
                    ArchiveExtractionGuard.DEFAULT_MAX_TOTAL_BYTES);
            AtomicBoolean defaultsChanged = new AtomicBoolean();
            server.serve("/legacy.mrpack", exchange -> {
                if (defaultsChanged.compareAndSet(false, true)) {
                    installer.setDownloadConcurrency(updatedConcurrency);
                    installer.setArchiveExtractionLimits(1, 1, 1);
                }
                respond(exchange, modpack);
            });
            ModFile file = modFileAt(server.base(), "legacy.mrpack", modpack);

            ModDownloadResult result = installer.install(file, gameDirectory, "Legacy Modrinth",
                    DownloadListener.NONE, new DownloadCancellationToken());

            Path finalDirectory = gameDirectory.resolve("versions/Legacy Modrinth");
            assertEquals(finalDirectory.toAbsolutePath().normalize(),
                    result.path().toAbsolutePath().normalize());
            assertEquals("legacy", Files.readString(finalDirectory.resolve("config/legacy.txt")));
            for (Map.Entry<String, byte[]> entry : contents.entrySet()) {
                String name = entry.getKey().substring("/content/".length());
                assertEquals(new String(entry.getValue(), StandardCharsets.UTF_8),
                        Files.readString(finalDirectory.resolve("mods").resolve(name)));
            }
            assertEquals(2, gate.maxActive.get(), "旧入口应使用开始时冻结的并发度");
            assertEquals(0, gate.twoArrived.getCount());
            assertFalse(gate.gateTimedOut.get(), "内容下载并发未达到初始默认并发度");
            assertTrue(defaultsChanged.get());
            assertTrue(server.requests().stream().noneMatch(path -> path.startsWith("/wrong/")));
            assertNoModpackStaging(gameDirectory.resolve("versions"));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 5})
    void curseForgeLegacyEntryFreezesDefaultsBeforeArchiveResponse(int updatedConcurrency)
            throws Exception {
        Path gameDirectory = temporaryDirectory.resolve("game-curseforge-legacy");
        Map<String, byte[]> contents = new LinkedHashMap<>();
        for (int index = 0; index < 4; index++) {
            contents.put("/content/cf-legacy-" + index + ".jar",
                    ("cf-legacy-content-" + index).getBytes(StandardCharsets.UTF_8));
        }

        try (TestServer server = new TestServer()) {
            serveVanillaFixture(server);
            ContentGate gate = new ContentGate(contents);
            server.serve("/content/", gate::handle);
            server.start();

            StringBuilder cfFiles = new StringBuilder();
            StringBuilder cfRefs = new StringBuilder();
            int index = 0;
            for (Map.Entry<String, byte[]> entry : contents.entrySet()) {
                if (index > 0) {
                    cfFiles.append(',');
                    cfRefs.append(',');
                }
                long fileId = 301L + index;
                String name = entry.getKey().substring("/content/".length());
                cfFiles.append("""
                        {"id":%d,"modId":301,"displayName":"CF Legacy %d","fileName":"%s",
                         "gameVersions":["1.21.4"],"fileLength":%d,
                         "fileDate":"2026-01-01T00:00:00Z","downloadCount":1,
                         "downloadUrl":"%s%s","hashes":[{"algo":1,"value":"%s"}]}
                        """.formatted(fileId, index, name, entry.getValue().length,
                        server.base(), entry.getKey(), HashVerifier.sha1(entry.getValue())));
                cfRefs.append("{\"projectID\":301,\"fileID\":%d,\"required\":true}"
                        .formatted(fileId));
                index++;
            }
            String cfFilesJson = cfFiles.toString();
            server.serve("/v1/mods/files", exchange -> respond(exchange,
                    "{\"data\":[" + cfFilesJson + "]}"));
            server.serve("/v1/mods", exchange -> respond(exchange,
                    "{\"data\":[{\"id\":301,\"classId\":6}]}"));
            byte[] modpack = zipEntries(ordered(
                    "manifest.json", ("""
                            {
                              "manifestType": "minecraftModpack",
                              "name": "Curse Legacy",
                              "version": "1.0",
                              "minecraft": {"version": "1.21.4"},
                              "files": [%s],
                              "overrides": "overrides"
                            }
                            """.formatted(cfRefs)).getBytes(StandardCharsets.UTF_8),
                    "overrides/config/legacy.txt", "legacy".getBytes(StandardCharsets.UTF_8)
            ));
            CurseForgeClient curseForge = new CurseForgeClient(
                    HttpClient.newHttpClient(), URI.create(server.base() + "/v1/"), "test-key");
            ModpackInstaller installer = snapshotInstaller(
                    chosenProvider(server), curseForge,
                    VersionManifestService.DEFAULT_MANIFEST_URI,
                    temporaryDirectory.resolve("curse-legacy-manifest.json"));
            installer.setDownloadConcurrency(2);
            installer.setArchiveExtractionLimits(20,
                    ArchiveExtractionGuard.DEFAULT_MAX_ENTRY_BYTES,
                    ArchiveExtractionGuard.DEFAULT_MAX_TOTAL_BYTES);
            AtomicBoolean defaultsChanged = new AtomicBoolean();
            server.serve("/curse-legacy.zip", exchange -> {
                if (defaultsChanged.compareAndSet(false, true)) {
                    installer.setDownloadConcurrency(updatedConcurrency);
                    installer.setArchiveExtractionLimits(1, 1, 1);
                }
                respond(exchange, modpack);
            });
            ModFile file = new ModFile(
                    ModSource.CURSEFORGE, "999", "1000", "Curse Legacy", "1.0",
                    "curse-legacy.zip",
                    List.of(URI.create(server.base() + "/curse-legacy.zip")),
                    HashVerifier.sha1(modpack), null, modpack.length,
                    List.of("1.21.4"), List.of(), List.of(), "", 0);

            ModDownloadResult result = installer.install(file, gameDirectory, "Curse Legacy",
                    DownloadListener.NONE, new DownloadCancellationToken());

            Path finalDirectory = gameDirectory.resolve("versions/Curse Legacy");
            assertEquals(finalDirectory.toAbsolutePath().normalize(),
                    result.path().toAbsolutePath().normalize());
            assertEquals("legacy", Files.readString(finalDirectory.resolve("config/legacy.txt")));
            for (Map.Entry<String, byte[]> entry : contents.entrySet()) {
                String name = entry.getKey().substring("/content/".length());
                assertEquals(new String(entry.getValue(), StandardCharsets.UTF_8),
                        Files.readString(finalDirectory.resolve("mods").resolve(name)));
            }
            assertEquals(2, gate.maxActive.get(), "旧入口应使用开始时冻结的并发度");
            assertEquals(0, gate.twoArrived.getCount());
            assertFalse(gate.gateTimedOut.get(), "内容下载并发未达到初始默认并发度");
            assertTrue(defaultsChanged.get());
            assertTrue(server.requests().stream().noneMatch(path -> path.startsWith("/wrong/")));
            assertNoModpackStaging(gameDirectory.resolve("versions"));
        }
    }

    @Test
    void modrinthArchiveGuardAccumulatesManifestAndOverrides() throws Exception {
        Path gameDirectory = temporaryDirectory.resolve("game-modrinth-accumulate");
        byte[] modpack = zipEntries(ordered(
                "modrinth.index.json", ("""
                        {"name":"Accumulate","versionId":"1",
                         "dependencies":{"minecraft":"1.21.4"},"files":[]}
                        """).getBytes(StandardCharsets.UTF_8),
                "overrides/a.txt", "a".getBytes(StandardCharsets.UTF_8),
                "overrides/b.txt", "b".getBytes(StandardCharsets.UTF_8)
        ));

        try (TestServer server = new TestServer()) {
            serveVanillaFixture(server);
            server.start();
            server.serve("/accumulate.mrpack", modpack);
            ModpackInstaller installer = snapshotInstaller(
                    wrongProvider(server), null,
                    VersionManifestService.DEFAULT_MANIFEST_URI,
                    temporaryDirectory.resolve("modrinth-accumulate-manifest.json"));
            ModFile file = modFileAt(server.base(), "accumulate.mrpack", modpack);
            DownloadTaskSnapshot snapshot = explicitSnapshot(1, 2, chosenSources(server));

            BackendException error = assertThrows(BackendException.class, () -> installer.install(
                    file, gameDirectory, "Accumulate", snapshot, DownloadListener.NONE,
                    new DownloadCancellationToken()));

            assertEquals("modpack.error.invalidArchive", error.error().code());
            assertTrue(hasMessage(error, "压缩包条目数量超过限制: 2"),
                    () -> "unexpected cause: " + error.getCause());
            assertFalse(Files.exists(gameDirectory.resolve("versions/Accumulate")));
            assertNoModpackStaging(gameDirectory.resolve("versions"));
        }
    }

    @Test
    void curseForgeArchiveGuardAccumulatesManifestAndOverrides() throws Exception {
        Path gameDirectory = temporaryDirectory.resolve("game-curseforge-accumulate");
        byte[] modpack = zipEntries(ordered(
                "manifest.json", ("""
                        {"manifestType":"minecraftModpack","name":"Curse Accumulate",
                         "version":"1.0","minecraft":{"version":"1.21.4"},
                         "files":[],"overrides":"overrides"}
                        """).getBytes(StandardCharsets.UTF_8),
                "overrides/a.txt", "a".getBytes(StandardCharsets.UTF_8),
                "overrides/b.txt", "b".getBytes(StandardCharsets.UTF_8)
        ));

        try (TestServer server = new TestServer()) {
            serveVanillaFixture(server);
            server.start();
            server.serve("/accumulate.zip", modpack);
            ModpackInstaller installer = snapshotInstaller(
                    wrongProvider(server), null,
                    VersionManifestService.DEFAULT_MANIFEST_URI,
                    temporaryDirectory.resolve("curse-accumulate-manifest.json"));
            ModFile file = new ModFile(
                    ModSource.CURSEFORGE, "999", "1000", "Curse Accumulate", "1.0",
                    "accumulate.zip", List.of(URI.create(server.base() + "/accumulate.zip")),
                    HashVerifier.sha1(modpack), null, modpack.length,
                    List.of("1.21.4"), List.of(), List.of(), "", 0);
            DownloadTaskSnapshot snapshot = explicitSnapshot(1, 2, chosenSources(server));

            BackendException error = assertThrows(BackendException.class, () -> installer.install(
                    file, gameDirectory, "Curse Accumulate", snapshot, DownloadListener.NONE,
                    new DownloadCancellationToken()));

            assertEquals("modpack.error.invalidArchive", error.error().code());
            assertTrue(hasMessage(error, "压缩包条目数量超过限制: 2"),
                    () -> "unexpected cause: " + error.getCause());
            assertFalse(Files.exists(gameDirectory.resolve("versions/Curse Accumulate")));
            assertNoModpackStaging(gameDirectory.resolve("versions"));
        }
    }

    @Test
    void concurrentModpackInstallsUseIndependentArchiveGuards() throws Exception {
        Path firstGame = temporaryDirectory.resolve("game-concurrent-a");
        Path secondGame = temporaryDirectory.resolve("game-concurrent-b");
        byte[] firstPack = zipEntries(ordered(
                "modrinth.index.json", ("""
                        {"name":"Concurrent A","versionId":"1",
                         "dependencies":{"minecraft":"1.21.4"},"files":[]}
                        """).getBytes(StandardCharsets.UTF_8),
                "overrides/a.txt", "a".getBytes(StandardCharsets.UTF_8),
                "overrides/b.txt", "b".getBytes(StandardCharsets.UTF_8)
        ));
        byte[] secondPack = zipEntries(ordered(
                "modrinth.index.json", ("""
                        {"name":"Concurrent B","versionId":"1",
                         "dependencies":{"minecraft":"1.21.4"},"files":[]}
                        """).getBytes(StandardCharsets.UTF_8),
                "overrides/c.txt", "c".getBytes(StandardCharsets.UTF_8),
                "overrides/d.txt", "d".getBytes(StandardCharsets.UTF_8)
        ));

        try (TestServer server = new TestServer()) {
            serveVanillaFixture(server);
            server.start();
            server.serve("/first.mrpack", firstPack);
            server.serve("/second.mrpack", secondPack);
            ModpackInstaller installer = snapshotInstaller(
                    wrongProvider(server), null,
                    VersionManifestService.DEFAULT_MANIFEST_URI,
                    temporaryDirectory.resolve("concurrent-manifest.json"));
            DownloadTaskSnapshot snapshot = explicitSnapshot(1, 3, chosenSources(server));
            ModFile firstFile = modFileAt(server.base(), "first.mrpack", firstPack);
            ModFile secondFile = modFileAt(server.base(), "second.mrpack", secondPack);
            ExecutorService executor = Executors.newFixedThreadPool(2);
            CountDownLatch start = new CountDownLatch(1);
            try {
                Future<ModDownloadResult> first = executor.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return installer.install(firstFile, firstGame, "Concurrent A", snapshot,
                            DownloadListener.NONE, new DownloadCancellationToken());
                });
                Future<ModDownloadResult> second = executor.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return installer.install(secondFile, secondGame, "Concurrent B", snapshot,
                            DownloadListener.NONE, new DownloadCancellationToken());
                });
                start.countDown();

                assertEquals(firstGame.resolve("versions/Concurrent A").toAbsolutePath().normalize(),
                        first.get(20, TimeUnit.SECONDS).path().toAbsolutePath().normalize());
                assertEquals(secondGame.resolve("versions/Concurrent B").toAbsolutePath().normalize(),
                        second.get(20, TimeUnit.SECONDS).path().toAbsolutePath().normalize());
                assertTrue(Files.isRegularFile(firstGame.resolve(
                        "versions/Concurrent A/a.txt")));
                assertTrue(Files.isRegularFile(secondGame.resolve(
                        "versions/Concurrent B/c.txt")));
            } finally {
                start.countDown();
                executor.shutdownNow();
            }
        }
    }

    @Test
    void failedModpackContentKeepsExistingInstanceIntact() throws Exception {
        Path gameDirectory = temporaryDirectory.resolve("game-content-failure");
        byte[] goodPack = zipEntries(ordered(
                "modrinth.index.json", ("""
                        {"name":"Existing Pack","versionId":"1",
                         "dependencies":{"minecraft":"1.21.4"},"files":[]}
                        """).getBytes(StandardCharsets.UTF_8),
                "overrides/config/keep.txt", "old".getBytes(StandardCharsets.UTF_8)
        ));
        byte[] brokenPack = zipEntries(ordered(
                "modrinth.index.json", ("""
                        {"name":"Broken Pack","versionId":"1",
                         "dependencies":{"minecraft":"1.21.4"},
                         "files":[{"path":"../evil.jar",
                           "downloads":["http://127.0.0.1/evil.jar"],
                           "hashes":{"sha1":"abc"},"fileSize":1,
                           "env":{"client":"required"}}]}
                        """).getBytes(StandardCharsets.UTF_8),
                "overrides/config/keep.txt", "new".getBytes(StandardCharsets.UTF_8)
        ));

        try (TestServer server = new TestServer()) {
            serveVanillaFixture(server);
            server.start();
            server.serve("/good.mrpack", goodPack);
            server.serve("/broken.mrpack", brokenPack);
            ModpackInstaller installer = snapshotInstaller(
                    wrongProvider(server), null,
                    VersionManifestService.DEFAULT_MANIFEST_URI,
                    temporaryDirectory.resolve("content-failure-manifest.json"));
            DownloadTaskSnapshot snapshot = explicitSnapshot(1, 10, chosenSources(server));
            ModFile goodFile = modFileAt(server.base(), "good.mrpack", goodPack);
            ModFile brokenFile = modFileAt(server.base(), "broken.mrpack", brokenPack);

            ModDownloadResult existing = installer.install(goodFile, gameDirectory,
                    "Existing Pack", snapshot, DownloadListener.NONE,
                    new DownloadCancellationToken());
            Path existingDirectory = existing.path();
            String existingJson = Files.readString(
                    existingDirectory.resolve("Existing Pack.json"));
            String existingKeep = Files.readString(
                    existingDirectory.resolve("config/keep.txt"));

            BackendException error = assertThrows(BackendException.class, () -> installer.install(
                    brokenFile, gameDirectory, "Broken Pack", snapshot, DownloadListener.NONE,
                    new DownloadCancellationToken()));

            assertEquals("modpack.error.invalidFile", error.error().code());
            assertEquals(existingJson, Files.readString(
                    existingDirectory.resolve("Existing Pack.json")));
            assertEquals(existingKeep, Files.readString(
                    existingDirectory.resolve("config/keep.txt")));
            assertEquals("old", existingKeep);
            assertTrue(ModpackLayout.isModpack(existingDirectory));
            assertFalse(Files.exists(gameDirectory.resolve("versions/Broken Pack")));
            assertNoModpackStaging(gameDirectory.resolve("versions"));
            try (var entries = Files.list(gameDirectory)) {
                assertFalse(entries.anyMatch(path -> path.getFileName().toString()
                        .startsWith(".caml-modpack-")));
            }
        }
    }

    @Test
    void failedContentHashVerificationRollsBackStagedModpack() throws Exception {
        Path gameDirectory = temporaryDirectory.resolve("game-content-hash-failure");
        byte[] goodPack = zipEntries(ordered(
                "modrinth.index.json", ("""
                        {"name":"Existing Pack","versionId":"1",
                         "dependencies":{"minecraft":"1.21.4"},"files":[]}
                        """).getBytes(StandardCharsets.UTF_8),
                "overrides/config/keep.txt", "old".getBytes(StandardCharsets.UTF_8)
        ));
        byte[] badContent = "bad-content".getBytes(StandardCharsets.UTF_8);
        AtomicInteger badRequests = new AtomicInteger();

        try (TestServer server = new TestServer()) {
            serveVanillaFixture(server);
            server.start();
            server.serve("/good.mrpack", goodPack);
            server.serve("/bad-content.jar", exchange -> {
                badRequests.incrementAndGet();
                respond(exchange, badContent);
            });
            byte[] brokenPack = zipEntries(ordered(
                    "modrinth.index.json", ("""
                            {"name":"Broken Pack","versionId":"1",
                             "dependencies":{"minecraft":"1.21.4"},
                             "files":[{"path":"mods/bad.jar",
                               "downloads":["%s/bad-content.jar"],
                               "hashes":{"sha1":"%s"},"fileSize":%d,
                               "env":{"client":"required"}}]}
                            """.formatted(server.base(), "0".repeat(40), badContent.length))
                            .getBytes(StandardCharsets.UTF_8),
                    "overrides/config/keep.txt", "new".getBytes(StandardCharsets.UTF_8)
            ));
            server.serve("/broken.mrpack", brokenPack);
            FileDownloader singleAttempt = new FileDownloader(HttpClient.newHttpClient(), 1);
            ModpackInstaller installer = snapshotInstaller(
                    wrongProvider(server), null,
                    VersionManifestService.DEFAULT_MANIFEST_URI,
                    temporaryDirectory.resolve("content-hash-failure-manifest.json"),
                    singleAttempt);
            DownloadTaskSnapshot snapshot = explicitSnapshot(1, 10, chosenSources(server));
            ModFile goodFile = modFileAt(server.base(), "good.mrpack", goodPack);
            ModFile brokenFile = modFileAt(server.base(), "broken.mrpack", brokenPack);

            ModDownloadResult existing = installer.install(goodFile, gameDirectory,
                    "Existing Pack", snapshot, DownloadListener.NONE,
                    new DownloadCancellationToken());
            Path existingDirectory = existing.path();
            String existingJson = Files.readString(
                    existingDirectory.resolve("Existing Pack.json"));
            String existingKeep = Files.readString(
                    existingDirectory.resolve("config/keep.txt"));

            BackendException error = assertThrows(BackendException.class, () -> installer.install(
                    brokenFile, gameDirectory, "Broken Pack", snapshot, DownloadListener.NONE,
                    new DownloadCancellationToken()));

            assertEquals("download.error.failed", error.error().code());
            assertTrue(hasMessage(error, "SHA-1 mismatch for mods/bad.jar"),
                    () -> "unexpected cause: " + error.getCause());
            assertTrue(badRequests.get() > 0, "内容下载请求应实际发生");
            assertTrue(server.requests().contains("/bad-content.jar"));
            assertEquals(existingJson, Files.readString(
                    existingDirectory.resolve("Existing Pack.json")));
            assertEquals(existingKeep, Files.readString(
                    existingDirectory.resolve("config/keep.txt")));
            assertEquals("old", existingKeep);
            assertTrue(ModpackLayout.isModpack(existingDirectory));
            assertFalse(Files.exists(gameDirectory.resolve("versions/Broken Pack")));
            assertNoModpackStaging(gameDirectory.resolve("versions"));
            try (var entries = Files.list(gameDirectory)) {
                assertFalse(entries.anyMatch(path -> path.getFileName().toString()
                        .startsWith(".caml-modpack-")));
            }
        }
    }

    private ModpackInstaller installer() {
        VersionInstaller versionInstaller = new VersionInstaller();
        FileDownloader downloader = new FileDownloader();
        URI manifest = URI.create("https://example.invalid/version_manifest_v2.json");
        Path cache = temporaryDirectory.resolve("manifest.json");
        return new ModpackInstaller(
                versionInstaller,
                new FabricInstaller(versionInstaller, new FabricService(), downloader, manifest, cache),
                new QuiltInstaller(versionInstaller, new QuiltService(), downloader, manifest, cache),
                new ExternalLoaderInstaller(versionInstaller, new JavaLocator(), downloader,
                        new MetadataService(), manifest, cache, autoApprove()),
                downloader,
                manifest,
                cache
        );
    }

    private static InstallerApprovalService autoApprove() {
        InstallerApprovalService service = new InstallerApprovalService();
        service.setApproval(installer -> CompletableFuture.completedFuture(true));
        return service;
    }

    private static ModFile modFile(HttpServer server, String name, byte[] content) {
        return new ModFile(
                ModSource.MODRINTH, "project", "version", "Test Pack", "1.0",
                name, List.of(URI.create(serverRoot(server) + name)),
                HashVerifier.sha1(content), null, content.length,
                List.of("1.20.1"), List.of(), List.of(), "", 0
        );
    }

    private static HttpServer serve(byte[] content) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/bad.mrpack", exchange -> respond(exchange, content));
        server.createContext("/missing.mrpack", exchange -> respond(exchange, content));
        server.start();
        return server;
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, byte[] content)
            throws java.io.IOException {
        exchange.sendResponseHeaders(200, content.length);
        try (var output = exchange.getResponseBody()) {
            output.write(content);
        }
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, String content)
            throws java.io.IOException {
        respond(exchange, content.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] zip(String index) throws Exception {
        return zipEntries(Map.of(
                "modrinth.index.json", index.getBytes(StandardCharsets.UTF_8)));
    }

    private static byte[] zipEntries(Map<String, byte[]> entries) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }

    private static Map<String, byte[]> ordered(Object... values) {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        for (int index = 0; index < values.length; index += 2) {
            entries.put((String) values[index], (byte[]) values[index + 1]);
        }
        return entries;
    }

    private static byte[] zipEntriesWithDuplicates(Object... values) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            for (int index = 0; index < values.length; index += 2) {
                zip.putNextEntry(new ZipEntry((String) values[index]));
                zip.write((byte[]) values[index + 1]);
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }

    private Path writeZip(String name, byte[] content) throws Exception {
        Path archive = temporaryDirectory.resolve(name);
        Files.write(archive, content);
        return archive;
    }

    private static void createFakeInstallerJar(Path jar) throws Exception {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS,
                FakeForgeInstallerMain.class.getName());
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
            String classPath = FakeForgeInstallerMain.class.getName().replace('.', '/') + ".class";
            output.putNextEntry(new JarEntry(classPath));
            try (InputStream input = FakeForgeInstallerMain.class.getClassLoader()
                    .getResourceAsStream(classPath)) {
                if (input == null) {
                    throw new IllegalStateException("Missing " + classPath);
                }
                input.transferTo(output);
            }
            output.closeEntry();
            output.putNextEntry(new JarEntry("version.json"));
            output.write("""
                    {
                      "id":"test-forge-id",
                      "inheritsFrom":"1.20.1",
                      "mainClass":"test.ForgeMain",
                      "type":"release"
                    }
                    """.getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
    }

    private static String serverRoot(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    private static void assertNoModpackStaging(Path versionsDirectory) throws Exception {
        if (!Files.isDirectory(versionsDirectory)) {
            return;
        }
        try (var entries = Files.list(versionsDirectory)) {
            assertFalse(entries.anyMatch(path -> path.getFileName().toString()
                    .startsWith(".caml-modpack-stage-")));
        }
    }

    private static ModFile modFileAt(String base, String name, byte[] content) {
        return new ModFile(
                ModSource.MODRINTH, "project", "version", "Test Pack", "1.0",
                name, List.of(URI.create(base + "/" + name)),
                HashVerifier.sha1(content), null, content.length,
                List.of("1.21.4"), List.of(), List.of(), "", 0);
    }

    private static ModpackInstaller snapshotInstaller(
            DownloadSourceProvider defaultProvider,
            CurseForgeClient curseForge,
            URI manifestUri,
            Path cacheFile) {
        return snapshotInstaller(defaultProvider, curseForge, manifestUri, cacheFile,
                new FileDownloader());
    }

    private static ModpackInstaller snapshotInstaller(
            DownloadSourceProvider defaultProvider,
            CurseForgeClient curseForge,
            URI manifestUri,
            Path cacheFile,
            FileDownloader downloader) {
        VersionInstaller versionInstaller = new VersionInstaller(
                new MetadataService(),
                new VersionManifestService(defaultProvider),
                new DownloadPlanner(defaultProvider),
                new AssetDownloadPlanner(defaultProvider),
                downloader);
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        FabricService fabricService = new FabricService(client, new Gson(),
                URI.create("https://meta.fabricmc.net/"),
                URI.create("https://api.modrinth.com/"),
                defaultProvider);
        FabricInstaller fabricInstaller = new FabricInstaller(
                versionInstaller, fabricService, downloader, manifestUri, cacheFile,
                defaultProvider);
        QuiltInstaller quiltInstaller = new QuiltInstaller(
                versionInstaller, new QuiltService(defaultProvider), downloader,
                manifestUri, cacheFile, defaultProvider);
        ExternalLoaderInstaller external = new ExternalLoaderInstaller(
                versionInstaller, new JavaLocator(), downloader, new MetadataService(),
                manifestUri, cacheFile, autoApprove(), defaultProvider);
        if (curseForge == null) {
            return new ModpackInstaller(versionInstaller, fabricInstaller, quiltInstaller,
                    external, downloader, manifestUri, cacheFile);
        }
        return new ModpackInstaller(versionInstaller, fabricInstaller, quiltInstaller,
                external, downloader, curseForge, manifestUri, cacheFile);
    }

    private static DownloadSourceProvider wrongProvider(TestServer server) {
        return DownloadSourceProvider.ofSources(List.of(
                rewriteSource("wrong", server.base() + "/wrong")));
    }

    private static DownloadSourceProvider chosenProvider(TestServer server) {
        return DownloadSourceProvider.ofSources(List.of(
                rewriteSource("chosen", server.base() + "/chosen")));
    }

    private static DownloadSourceSnapshot chosenSources(TestServer server) {
        return DownloadSourceSnapshot.of(DownloadSourceMode.OFFICIAL, "",
                List.of(rewriteSource("chosen", server.base() + "/chosen")));
    }

    private static DownloadTaskSnapshot explicitSnapshot(int concurrency, int maxEntries,
                                                         DownloadSourceSnapshot sources) {
        DownloadPolicy policy = new DownloadPolicy(concurrency, maxEntries, 512, 2048,
                DownloadSourceMode.OFFICIAL, "");
        return DownloadTaskSnapshot.of(policy, sources, 0);
    }

    private static DownloadSource rewriteSource(String name, String root) {
        String base = root.endsWith("/") ? root.substring(0, root.length() - 1) : root;
        return new DownloadSource() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public List<URI> candidates(URI original) {
                String host = original.getHost() == null ? "" : original.getHost();
                String path = original.getRawPath() == null ? "" : original.getRawPath();
                String query = original.getRawQuery() == null
                        ? ""
                        : "?" + original.getRawQuery();
                return List.of(URI.create(base + "/" + host + path + query));
            }
        };
    }

    private static void serveFabricLoader(TestServer server) {
        byte[] client = "base-client".getBytes(StandardCharsets.UTF_8);
        byte[] baseLibrary = "base-library".getBytes(StandardCharsets.UTF_8);
        byte[] fabricLibrary = "fabric-library".getBytes(StandardCharsets.UTF_8);
        String versionJson = """
                {
                  "id": "1.21.4",
                  "type": "release",
                  "mainClass": "net.minecraft.client.main.Main",
                  "downloads": {
                    "client": {
                      "sha1": "%s",
                      "size": %d,
                      "url": "https://piston-data.mojang.com/test.jar"
                    }
                  },
                  "libraries": [{
                    "name": "org.example:base-lib:1.0",
                    "downloads": {"artifact": {
                      "path": "org/example/base-lib/1.0/base-lib-1.0.jar",
                      "sha1": "%s",
                      "size": %d,
                      "url": "https://libraries.minecraft.net/base-lib.jar"
                    }}
                  }]
                }
                """.formatted(HashVerifier.sha1(client), client.length,
                HashVerifier.sha1(baseLibrary), baseLibrary.length);
        byte[] versionBytes = versionJson.getBytes(StandardCharsets.UTF_8);
        String manifestJson = """
                {
                  "latest": {"release": "1.21.4", "snapshot": "1.21.4"},
                  "versions": [{
                    "id": "1.21.4",
                    "type": "release",
                    "url": "https://piston-meta.mojang.com/version.json",
                    "time": "2026-01-01T00:00:00+00:00",
                    "releaseTime": "2026-01-01T00:00:00+00:00",
                    "sha1": "%s"
                  }]
                }
                """.formatted(HashVerifier.sha1(versionBytes));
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
                """.formatted(HashVerifier.sha1(fabricLibrary), fabricLibrary.length);
        server.serve("/chosen/piston-meta.mojang.com/mc/game/version_manifest_v2.json",
                manifestJson);
        server.serve("/chosen/piston-meta.mojang.com/version.json", versionBytes);
        server.serve("/chosen/piston-data.mojang.com/test.jar", client);
        server.serve("/chosen/libraries.minecraft.net/base-lib.jar", baseLibrary);
        server.serve("/chosen/libraries.minecraft.net/fabric-lib.jar", fabricLibrary);
        server.serve("/chosen/meta.fabricmc.net/v2/versions/loader/1.21.4/0.20.1/profile/json",
                profileJson);
        server.recordNotFound("/wrong/");
    }

    private static void serveVanillaFixture(TestServer server) {
        byte[] client = "base-client".getBytes(StandardCharsets.UTF_8);
        String versionJson = """
                {
                  "id": "1.21.4",
                  "type": "release",
                  "mainClass": "net.minecraft.client.main.Main",
                  "downloads": {
                    "client": {
                      "sha1": "%s",
                      "size": %d,
                      "url": "https://piston-data.mojang.com/test.jar"
                    }
                  },
                  "libraries": []
                }
                """.formatted(HashVerifier.sha1(client), client.length);
        byte[] versionBytes = versionJson.getBytes(StandardCharsets.UTF_8);
        String manifestJson = """
                {
                  "latest": {"release": "1.21.4", "snapshot": "1.21.4"},
                  "versions": [{
                    "id": "1.21.4",
                    "type": "release",
                    "url": "https://piston-meta.mojang.com/version.json",
                    "time": "2026-01-01T00:00:00+00:00",
                    "releaseTime": "2026-01-01T00:00:00+00:00",
                    "sha1": "%s"
                  }]
                }
                """.formatted(HashVerifier.sha1(versionBytes));
        server.serve("/chosen/piston-meta.mojang.com/mc/game/version_manifest_v2.json",
                manifestJson);
        server.serve("/chosen/piston-meta.mojang.com/version.json", versionBytes);
        server.serve("/chosen/piston-data.mojang.com/test.jar", client);
        server.recordNotFound("/wrong/");
    }

    private static boolean hasMessage(Throwable throwable, String expected) {
        for (Throwable current = throwable; current != null; current = current.getCause()) {
            if (current.getMessage() != null && current.getMessage().contains(expected)) {
                return true;
            }
        }
        return false;
    }

    @FunctionalInterface
    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private static final class TestServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "modpack-snapshot-http");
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

        private void serve(String path, String body) {
            serve(path, body.getBytes(StandardCharsets.UTF_8));
        }

        private void serve(String path, Handler handler) {
            server.createContext(path, exchange -> {
                requests.add(exchange.getRequestURI().getPath());
                handler.handle(exchange);
            });
        }

        private void recordNotFound(String prefix) {
            serve(prefix, exchange -> {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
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

    private static final class ContentGate {
        private final Map<String, byte[]> contents;
        private final AtomicInteger active = new AtomicInteger();
        private final AtomicInteger maxActive = new AtomicInteger();
        private final AtomicInteger arrivals = new AtomicInteger();
        private final CountDownLatch twoArrived = new CountDownLatch(2);
        private final AtomicBoolean gateTimedOut = new AtomicBoolean();

        private ContentGate(Map<String, byte[]> contents) {
            this.contents = Map.copyOf(contents);
        }

        private void handle(HttpExchange exchange) throws IOException {
            byte[] content = contents.get(exchange.getRequestURI().getPath());
            if (content == null) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            int current = active.incrementAndGet();
            maxActive.accumulateAndGet(current, Math::max);
            try {
                if (arrivals.incrementAndGet() <= 2) {
                    twoArrived.countDown();
                    try {
                        if (!twoArrived.await(4, TimeUnit.SECONDS)) {
                            gateTimedOut.set(true);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        gateTimedOut.set(true);
                    }
                }
                exchange.sendResponseHeaders(200, content.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(content);
                }
            } finally {
                active.decrementAndGet();
            }
        }
    }
}
