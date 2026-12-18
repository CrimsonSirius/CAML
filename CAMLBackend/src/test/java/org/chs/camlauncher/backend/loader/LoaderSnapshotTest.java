package org.chs.camlauncher.backend.loader;

import com.google.gson.Gson;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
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
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.install.InstallationCoordinator;
import org.chs.camlauncher.backend.instance.install.SharedLibraryTransaction;
import org.chs.camlauncher.backend.instance.install.VersionInstaller;
import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.loader.fabric.FabricApiVersion;
import org.chs.camlauncher.backend.loader.fabric.FabricInstaller;
import org.chs.camlauncher.backend.loader.fabric.FabricService;
import org.chs.camlauncher.backend.loader.forge.ForgeService;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.forge.ForgeVersionFactory;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.install.LoaderInstallDispatcher;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeService;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersion;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersionFactory;
import org.chs.camlauncher.backend.loader.quilt.QuiltInstaller;
import org.chs.camlauncher.backend.loader.quilt.QuiltService;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.VersionManifestService;
import org.chs.camlauncher.backend.runtime.locator.JavaLocator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoaderSnapshotTest {
    @TempDir
    Path tempDirectory;

    @Test
    void fabricChainUsesSameExplicitSnapshotAcrossProfileVanillaAndApi() throws Exception {
        byte[] client = "base-client".getBytes(StandardCharsets.UTF_8);
        byte[] baseLibrary = "base-library".getBytes(StandardCharsets.UTF_8);
        byte[] fabricLibrary = "fabric-library".getBytes(StandardCharsets.UTF_8);
        byte[] apiBytes = "fabric-api".getBytes(StandardCharsets.UTF_8);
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
                """.formatted(
                sha1(client), client.length,
                sha1(baseLibrary), baseLibrary.length
        );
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
                """.formatted(sha1(versionBytes));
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
        String apiJson = """
                [{
                  "name": "Fabric API",
                  "version_number": "0.100.0+1.21.4",
                  "version_type": "release",
                  "date_published": "2025-01-01T00:00:00Z",
                  "status": "listed",
                  "files": [{
                    "url": "https://cdn.example/fabric-api.jar",
                    "filename": "fabric-api.jar",
                    "hashes": {"sha1": "%s"},
                    "size": %d,
                    "primary": true
                  }]
                }]
                """.formatted(sha1(apiBytes), apiBytes.length);

        AtomicInteger chosenCalls = new AtomicInteger();
        AtomicInteger wrongCalls = new AtomicInteger();
        try (TestServer server = new TestServer()) {
            server.serve("/chosen/piston-meta.mojang.com/mc/game/version_manifest_v2.json",
                    manifestJson.getBytes(StandardCharsets.UTF_8));
            server.serve("/chosen/piston-meta.mojang.com/version.json", versionBytes);
            server.serve("/chosen/piston-data.mojang.com/test.jar", client);
            server.serve("/chosen/libraries.minecraft.net/base-lib.jar", baseLibrary);
            server.serve("/chosen/libraries.minecraft.net/fabric-lib.jar", fabricLibrary);
            server.serve("/chosen/cdn.example/fabric-api.jar", apiBytes);
            server.serve("/chosen/meta.fabricmc.net/v2/versions/loader/1.21.4",
                    "[{\"loader\":{\"version\":\"0.20.1\",\"stable\":true}}]"
                            .getBytes(StandardCharsets.UTF_8));
            server.serve("/chosen/meta.fabricmc.net/v2/versions/loader/1.21.4/0.20.1/profile/json",
                    profileJson.getBytes(StandardCharsets.UTF_8));
            server.serve("/chosen/api.modrinth.com/v2/project/fabric-api/version",
                    apiJson.getBytes(StandardCharsets.UTF_8));
            server.recordNotFound("/wrong/");
            server.start();

            DownloadSource chosenSource = rewriteSource(
                    "chosen", server.base() + "/chosen", chosenCalls);
            DownloadSource wrongSource = rewriteSource(
                    "wrong", server.base() + "/wrong", wrongCalls);
            DownloadSourceProvider wrongProvider = DownloadSourceProvider.ofSources(
                    List.of(wrongSource));
            DownloadSourceSnapshot chosenSources = DownloadSourceSnapshot.of(
                    DownloadSourceMode.OFFICIAL, "", List.of(chosenSource));
            DownloadTaskSnapshot snapshot = DownloadTaskSnapshot.of(
                    DownloadPolicy.defaults().withConcurrency(4), chosenSources, 0);

            FabricService fabricService = new FabricService(
                    HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build(),
                    new Gson(),
                    URI.create("https://meta.fabricmc.net/"),
                    URI.create("https://api.modrinth.com/"),
                    wrongProvider
            );
            assertEquals(1, fabricService.fetchLoaderVersions("1.21.4", chosenSources).size());
            List<FabricApiVersion> apis = fabricService.fetchApiVersions("1.21.4", chosenSources);
            assertEquals(1, apis.size());

            Path gameDirectory = tempDirectory.resolve("game-fabric");
            FileDownloader fileDownloader = new FileDownloader();
            VersionInstaller versionInstaller = versionInstaller(wrongProvider, fileDownloader);
            FabricInstaller fabricInstaller = new FabricInstaller(
                    versionInstaller, fabricService, fileDownloader,
                    VersionManifestService.DEFAULT_MANIFEST_URI,
                    gameDirectory.resolve("cache/version_manifest_v2.json"),
                    wrongProvider
            );
            LoaderInstallDispatcher dispatcher = dispatcher(
                    versionInstaller, fabricInstaller, wrongProvider, fileDownloader,
                    gameDirectory);

            InstallRequest request = new InstallRequest(
                    "1.21.4",
                    InstanceId.of("fabric-instance"),
                    gameDirectory,
                    new LoaderSpec.Fabric("0.20.1", Optional.of(apis.getFirst()))
            );
            InstalledVersion installed = dispatcher.installNew(
                    request, snapshot, DownloadListener.NONE, new DownloadCancellationToken());

            assertEquals("fabric-instance", installed.id());
            assertArrayEquals(client, Files.readAllBytes(installed.clientJar()));
            assertArrayEquals(baseLibrary, Files.readAllBytes(gameDirectory.resolve(
                    "libraries/org/example/base-lib/1.0/base-lib-1.0.jar")));
            assertArrayEquals(fabricLibrary, Files.readAllBytes(gameDirectory.resolve(
                    "libraries/org/example/fabric-lib/1.0/fabric-lib-1.0.jar")));
            assertArrayEquals(apiBytes, Files.readAllBytes(
                    gameDirectory.resolve("mods/fabric-api.jar")));
            assertTrue(Files.isRegularFile(
                    installed.versionDirectory().resolve("mods/fabric-api.jar")));
            assertTrue(Files.isRegularFile(installed.versionJson()));
            assertTrue(server.requests().stream().allMatch(path -> path.startsWith("/chosen/")));
            assertTrue(server.requests().stream().noneMatch(path -> path.startsWith("/wrong/")));
            assertEquals(0, wrongCalls.get());
            assertTrue(chosenCalls.get() > 0);
            assertTrue(server.requests().containsAll(List.of(
                    "/chosen/piston-meta.mojang.com/mc/game/version_manifest_v2.json",
                    "/chosen/piston-meta.mojang.com/version.json",
                    "/chosen/piston-data.mojang.com/test.jar",
                    "/chosen/libraries.minecraft.net/base-lib.jar",
                    "/chosen/meta.fabricmc.net/v2/versions/loader/1.21.4",
                    "/chosen/meta.fabricmc.net/v2/versions/loader/1.21.4/0.20.1/profile/json",
                    "/chosen/api.modrinth.com/v2/project/fabric-api/version",
                    "/chosen/libraries.minecraft.net/fabric-lib.jar",
                    "/chosen/cdn.example/fabric-api.jar"
            )));
        }
    }

    @Test
    void forgeChainUsesSameExplicitSnapshotAcrossShaInstallerAndLibraries() throws Exception {
        byte[] libraryBytes = "forge-installer-library".getBytes(StandardCharsets.UTF_8);
        Path installerJar = tempDirectory.resolve("fake-forge-installer.jar");
        createFakeInstallerJar(installerJar, """
                [{
                  "name": "org.example:forge-installer-lib:1.0",
                  "downloads": {"artifact": {
                    "url": "https://maven.example/forge-lib.jar",
                    "path": "org/example/forge-installer-lib/1.0/forge-installer-lib-1.0.jar",
                    "sha1": "%s",
                    "size": %d
                  }}
                }]
                """.formatted(sha1(libraryBytes), libraryBytes.length));
        byte[] installerBytes = Files.readAllBytes(installerJar);
        String installerPath = "/chosen/maven.minecraftforge.net/net/minecraftforge/forge/"
                + "1.20.1-47.4.27/forge-1.20.1-47.4.27-installer.jar";

        AtomicInteger chosenCalls = new AtomicInteger();
        AtomicInteger wrongCalls = new AtomicInteger();
        try (TestServer server = new TestServer()) {
            server.serve("/chosen/forge/minecraft/1.20.1",
                    "[{\"version\":\"47.4.27\",\"files\":[{\"category\":\"installer\","
                            + "\"format\":\"jar\"}]}]");
            server.serve(installerPath + ".sha1",
                    (sha1(installerBytes) + "\n").getBytes(StandardCharsets.UTF_8));
            server.serve(installerPath, installerBytes);
            server.serve("/chosen/maven.example/forge-lib.jar", libraryBytes);
            server.recordNotFound("/wrong/");
            server.start();

            String customRoot = server.base() + "/chosen";
            DownloadSource chosenSource = rewriteSource(
                    "chosen", customRoot, chosenCalls);
            DownloadSource wrongSource = rewriteSource(
                    "wrong", server.base() + "/wrong", wrongCalls);
            DownloadSourceProvider wrongProvider = DownloadSourceProvider.ofSources(
                    List.of(wrongSource));
            DownloadSourceSnapshot forgeSources = DownloadSourceSnapshot.of(
                    DownloadSourceMode.CUSTOM, customRoot, List.of(chosenSource));
            DownloadTaskSnapshot snapshot = DownloadTaskSnapshot.of(
                    DownloadPolicy.defaults()
                            .withConcurrency(4)
                            .withSource(DownloadSourceMode.CUSTOM, customRoot),
                    forgeSources,
                    0
            );

            ForgeService forgeService = new ForgeService(wrongProvider);
            ForgeVersion forge = forgeService.fetchVersions("1.20.1", forgeSources).getFirst();
            assertEquals("47.4.27", forge.version(),
                    () -> "requests=" + server.requests() + ", forge=" + forge);
            assertEquals("1.20.1-forge-47.4.27", forge.versionId());

            Path gameDirectory = tempDirectory.resolve("game-forge");
            installBaseVersion(gameDirectory, "1.20.1");
            FileDownloader fileDownloader = new FileDownloader();
            VersionInstaller versionInstaller = versionInstaller(wrongProvider, fileDownloader);
            ExternalLoaderInstaller external = new ExternalLoaderInstaller(
                    versionInstaller,
                    new JavaLocator(),
                    fileDownloader,
                    new MetadataService(),
                    URI.create("https://example.invalid/version_manifest_v2.json"),
                    gameDirectory.resolve("cache/version_manifest_v2.json"),
                    autoApprove(),
                    wrongProvider
            );
            LoaderInstallDispatcher dispatcher = new LoaderInstallDispatcher(
                    versionInstaller,
                    new FabricInstaller(versionInstaller, new FabricService(wrongProvider),
                            fileDownloader, VersionManifestService.DEFAULT_MANIFEST_URI,
                            gameDirectory.resolve("cache/version_manifest_v2.json"),
                            wrongProvider),
                    new QuiltInstaller(versionInstaller, new QuiltService(wrongProvider),
                            fileDownloader, VersionManifestService.DEFAULT_MANIFEST_URI,
                            gameDirectory.resolve("cache/version_manifest_v2.json"),
                            wrongProvider),
                    external,
                    Optional.empty(),
                    VersionManifestService.DEFAULT_MANIFEST_URI,
                    gameDirectory.resolve("cache/version_manifest_v2.json")
            );

            InstallRequest request = new InstallRequest(
                    "1.20.1",
                    InstanceId.of("forge-instance"),
                    gameDirectory,
                    new LoaderSpec.Forge(forge, Optional.empty())
            );
            InstalledVersion installed = dispatcher.installNew(
                    request, snapshot, DownloadListener.NONE, new DownloadCancellationToken());

            assertEquals("forge-instance", installed.id());
            assertArrayEquals(libraryBytes, Files.readAllBytes(gameDirectory.resolve(
                    "libraries/org/example/forge-installer-lib/1.0/"
                            + "forge-installer-lib-1.0.jar")));
            assertTrue(Files.isRegularFile(installed.versionJson()));
            assertTrue(server.requests().stream().allMatch(path -> path.startsWith("/chosen/")));
            assertTrue(server.requests().stream().noneMatch(path -> path.startsWith("/wrong/")));
            assertEquals(0, wrongCalls.get());
            assertTrue(server.requests().containsAll(List.of(
                    "/chosen/forge/minecraft/1.20.1",
                    installerPath + ".sha1",
                    installerPath,
                    "/chosen/maven.example/forge-lib.jar"
            )));
        }
    }

    @Test
    void stagedFabricUsesExplicitSnapshotAndKeepsOuterTransactionIdentity() throws Exception {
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
        try (TestServer server = new TestServer()) {
            server.serve("/chosen/meta.fabricmc.net/v2/versions/loader/1.21.4/0.20.1/profile/json",
                    profileJson.getBytes(StandardCharsets.UTF_8));
            server.serve("/chosen/libraries.minecraft.net/fabric-lib.jar", fabricLibrary);
            server.serve("/chosen/cdn.example/fabric-api.jar", apiBytes);
            server.recordNotFound("/wrong/");
            server.start();

            DownloadSource chosenSource = rewriteSource(
                    "chosen", server.base() + "/chosen", chosenCalls);
            DownloadSource wrongSource = rewriteSource(
                    "wrong", server.base() + "/wrong", wrongCalls);
            DownloadSourceProvider wrongProvider = DownloadSourceProvider.ofSources(
                    List.of(wrongSource));
            DownloadSourceSnapshot chosenSources = DownloadSourceSnapshot.of(
                    DownloadSourceMode.OFFICIAL, "", List.of(chosenSource));
            DownloadTaskSnapshot snapshot = DownloadTaskSnapshot.of(
                    DownloadPolicy.defaults().withConcurrency(4), chosenSources, 0);

            Path gameDirectory = tempDirectory.resolve("game-staged");
            installBaseVersion(gameDirectory, "1.21.4");
            FileDownloader fileDownloader = new FileDownloader();
            VersionInstaller versionInstaller = versionInstaller(wrongProvider, fileDownloader);
            FabricService fabricService = new FabricService(
                    HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build(),
                    new Gson(),
                    URI.create("https://meta.fabricmc.net/"),
                    URI.create("https://api.modrinth.com/"),
                    wrongProvider
            );
            FabricInstaller fabricInstaller = new FabricInstaller(
                    versionInstaller, fabricService, fileDownloader,
                    VersionManifestService.DEFAULT_MANIFEST_URI,
                    gameDirectory.resolve("cache/version_manifest_v2.json"),
                    wrongProvider
            );
            LoaderInstallDispatcher dispatcher = dispatcher(
                    versionInstaller, fabricInstaller, wrongProvider, fileDownloader,
                    gameDirectory);
            FabricApiVersion api = new FabricApiVersion(
                    "0.100.0+1.21.4",
                    "Fabric API",
                    "fabric-api.jar",
                    URI.create("https://cdn.example/fabric-api.jar"),
                    sha1(apiBytes),
                    apiBytes.length,
                    "2025-01-01T00:00:00Z"
            );
            InstallRequest request = new InstallRequest(
                    "1.21.4",
                    InstanceId.of("fabric-staged"),
                    gameDirectory,
                    new LoaderSpec.Fabric("0.20.1", Optional.of(api))
            );
            Path fabricLibraryFile = gameDirectory.resolve(
                    "libraries/org/example/fabric-lib/1.0/fabric-lib-1.0.jar");
            Path librariesRoot = gameDirectory.resolve("libraries");

            InstallationCoordinator.withInstallLocks(
                    gameDirectory, List.of("fabric-staged", "1.21.4"), transaction -> {
                        LoaderInstallDispatcher.Result result = dispatcher.installStaged(
                                request,
                                snapshot,
                                DownloadListener.NONE,
                                new DownloadCancellationToken(),
                                transaction
                        );
                        assertSame(transaction, SharedLibraryTransaction.current(librariesRoot));
                        assertFalse(transaction.holdsWriteLock());
                        assertFalse(Files.exists(fabricLibraryFile));
                        transaction.materialize();
                        assertArrayEquals(fabricLibrary, Files.readAllBytes(fabricLibraryFile));
                        assertEquals("fabric-staged", result.installed().id());
                        return null;
                    });

            assertFalse(Files.exists(fabricLibraryFile));
            assertNull(SharedLibraryTransaction.current(librariesRoot));
            assertTrue(server.requests().stream().allMatch(path -> path.startsWith("/chosen/")));
            assertTrue(server.requests().stream().noneMatch(path -> path.startsWith("/wrong/")));
            assertEquals(0, wrongCalls.get());
            assertTrue(chosenCalls.get() > 0);
        }
    }

    @Test
    void explicitSnapshotRejectsExistingInstanceBeforeNetwork() throws Exception {
        Path gameDirectory = tempDirectory.resolve("game-existing");
        Path existing = Files.createDirectories(
                gameDirectory.resolve("versions/existing-instance"));
        Path keep = existing.resolve("keep.txt");
        Files.writeString(keep, "keep", StandardCharsets.UTF_8);

        AtomicInteger chosenCalls = new AtomicInteger();
        AtomicInteger wrongCalls = new AtomicInteger();
        DownloadSource chosenSource = rewriteSource(
                "chosen", "http://127.0.0.1:1/chosen", chosenCalls);
        DownloadSource wrongSource = rewriteSource(
                "wrong", "http://127.0.0.1:1/wrong", wrongCalls);
        DownloadSourceProvider wrongProvider = DownloadSourceProvider.ofSources(
                List.of(wrongSource));
        DownloadTaskSnapshot snapshot = DownloadTaskSnapshot.of(
                DownloadPolicy.defaults(),
                DownloadSourceSnapshot.of(DownloadSourceMode.OFFICIAL, "", List.of(chosenSource)),
                0
        );
        FileDownloader fileDownloader = new FileDownloader();
        VersionInstaller versionInstaller = versionInstaller(wrongProvider, fileDownloader);
        FabricInstaller fabricInstaller = new FabricInstaller(
                versionInstaller,
                new FabricService(wrongProvider),
                fileDownloader,
                URI.create("https://example.invalid/version_manifest_v2.json"),
                gameDirectory.resolve("cache/version_manifest_v2.json"),
                wrongProvider
        );

        assertThrows(BackendException.class, () -> fabricInstaller.install(
                "1.21.4",
                "existing-instance",
                "0.20.1",
                null,
                gameDirectory,
                snapshot,
                DownloadListener.NONE,
                new DownloadCancellationToken()
        ));

        assertEquals("keep", Files.readString(keep, StandardCharsets.UTF_8));
        assertEquals(0, chosenCalls.get());
        assertEquals(0, wrongCalls.get());
    }

    @Test
    void oldMavenEntryUsesInjectedMetadataClientSource() throws Exception {
        String forgeXml = """
                <metadata><versioning><versions>
                  <version>1.21.4-52.0.0</version>
                </versions></versioning></metadata>
                """;
        String neoXml = """
                <metadata><versioning><versions>
                  <version>21.1.265</version>
                </versions></versioning></metadata>
                """;
        try (TestServer server = new TestServer()) {
            server.serve("/injected/forge.xml", forgeXml.getBytes(StandardCharsets.UTF_8));
            server.serve("/injected/neo.xml", neoXml.getBytes(StandardCharsets.UTF_8));
            server.recordNotFound("/wrong/");
            server.start();

            String base = server.base();
            MavenMetadataClient forgeClient = new MavenMetadataClient(
                    HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build(),
                    DownloadSourceProvider.ofSources(List.of(fixedSource(
                            "injected", URI.create(base + "/injected/forge.xml"))))
            );
            MavenMetadataClient neoClient = new MavenMetadataClient(
                    HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build(),
                    DownloadSourceProvider.ofSources(List.of(fixedSource(
                            "injected", URI.create(base + "/injected/neo.xml"))))
            );
            ForgeService forgeService = new ForgeService(
                    forgeClient,
                    URI.create("https://maven.minecraftforge.net/net/minecraftforge/forge/"
                            + "maven-metadata.xml"),
                    ForgeVersionFactory.DEFAULT_MAVEN_BASE
            );
            NeoForgeService neoForgeService = new NeoForgeService(
                    neoClient,
                    URI.create("https://maven.neoforged.net/releases/net/neoforged/neoforge/"
                            + "maven-metadata.xml"),
                    NeoForgeVersionFactory.DEFAULT_MAVEN_BASE
            );

            ForgeVersion forge = forgeService.fetchVersions("1.21.4").getFirst();
            NeoForgeVersion neo = neoForgeService.fetchVersions("1.21.1").getFirst();

            assertEquals("52.0.0", forge.version());
            assertEquals("21.1.265", neo.version());
            assertEquals(List.of("/injected/forge.xml", "/injected/neo.xml"),
                    server.requests());
        }
    }

    @Test
    void oldFabricAndQuiltInstallEntriesUseServiceProfileSources() throws Exception {
        try (TestServer server = new TestServer()) {
            server.serve(
                    "/injected/meta.fabricmc.net/v2/versions/loader/1.21.4/test-loader/profile/json",
                    """
                    {"id":"fabric-loader-test-1.21.4","inheritsFrom":"1.21.4",
                     "mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient"}
                    """);
            server.serve(
                    "/injected/meta.quiltmc.org/v3/versions/loader/1.21.4/test-loader/profile/json",
                    """
                    {"id":"quilt-loader-test-1.21.4","inheritsFrom":"1.21.4",
                     "mainClass":"org.quiltmc.loader.impl.launch.knot.KnotClient"}
                    """);
            server.recordNotFound("/wrong/");
            server.start();

            Path gameDirectory = tempDirectory.resolve("game-old-services");
            installBaseVersion(gameDirectory, "1.21.4");
            DownloadSourceProvider serviceProvider = DownloadSourceProvider.ofSources(List.of(
                    rewriteSource("service", server.base() + "/injected", new AtomicInteger())));
            DownloadSourceProvider wrongProvider = DownloadSourceProvider.ofSources(List.of(
                    rewriteSource("wrong", server.base() + "/wrong", new AtomicInteger())));
            FileDownloader fileDownloader = new FileDownloader();
            VersionInstaller versionInstaller = versionInstaller(wrongProvider, fileDownloader);
            FabricService fabricService = new FabricService(
                    HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build(),
                    new Gson(),
                    URI.create("https://meta.fabricmc.net/"),
                    URI.create("https://api.modrinth.com/"),
                    serviceProvider
            );
            FabricInstaller fabricInstaller = new FabricInstaller(
                    versionInstaller,
                    fabricService,
                    fileDownloader,
                    URI.create("https://example.invalid/version_manifest_v2.json"),
                    gameDirectory.resolve("cache/version_manifest_v2.json"),
                    wrongProvider
            );
            QuiltService quiltService = new QuiltService(
                    HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build(),
                    new Gson(),
                    URI.create("https://meta.quiltmc.org/"),
                    URI.create("https://api.modrinth.com/"),
                    serviceProvider
            );
            QuiltInstaller quiltInstaller = new QuiltInstaller(
                    versionInstaller,
                    quiltService,
                    fileDownloader,
                    URI.create("https://example.invalid/version_manifest_v2.json"),
                    gameDirectory.resolve("cache/version_manifest_v2.json"),
                    wrongProvider
            );

            InstalledVersion fabric = fabricInstaller.install(
                    "1.21.4", "fabric-old", "test-loader", null, gameDirectory,
                    DownloadListener.NONE);
            InstalledVersion quilt = quiltInstaller.install(
                    "1.21.4", "quilt-old", "test-loader", null, gameDirectory,
                    DownloadListener.NONE);

            assertEquals("fabric-old", fabric.id());
            assertEquals("quilt-old", quilt.id());
            assertTrue(server.requests().contains(
                    "/injected/meta.fabricmc.net/v2/versions/loader/1.21.4/"
                            + "test-loader/profile/json"));
            assertTrue(server.requests().contains(
                    "/injected/meta.quiltmc.org/v3/versions/loader/1.21.4/"
                            + "test-loader/profile/json"));
            assertTrue(server.requests().stream().noneMatch(path -> path.startsWith("/wrong/")));
        }
    }

    @Test
    void oldExternalLoaderEntryKeepsNestedVersionInstallerSources() throws Exception {
        byte[] clientBytes = "base-client".getBytes(StandardCharsets.UTF_8);
        String versionJson = """
                {
                  "id": "1.20.1",
                  "type": "release",
                  "mainClass": "base.Main",
                  "javaVersion": {"component": "test", "majorVersion": 25},
                  "downloads": {
                    "client": {
                      "sha1": "%s",
                      "size": %d,
                      "url": "https://piston-data.mojang.com/client.jar"
                    }
                  },
                  "libraries": []
                }
                """.formatted(sha1(clientBytes), clientBytes.length);
        byte[] versionBytes = versionJson.getBytes(StandardCharsets.UTF_8);
        String manifestJson = """
                {
                  "latest": {"release": "1.20.1", "snapshot": "1.20.1"},
                  "versions": [{
                    "id": "1.20.1",
                    "type": "release",
                    "url": "https://piston-meta.mojang.com/version.json",
                    "time": "2026-01-01T00:00:00+00:00",
                    "releaseTime": "2026-01-01T00:00:00+00:00",
                    "sha1": "%s"
                  }]
                }
                """.formatted(sha1(versionBytes));
        byte[] libraryBytes = "forge-installer-library".getBytes(StandardCharsets.UTF_8);
        Path installerJar = tempDirectory.resolve("fake-forge-old.jar");
        createFakeInstallerJar(installerJar, """
                [{
                  "name": "org.example:forge-installer-lib:1.0",
                  "downloads": {"artifact": {
                    "url": "https://maven.example/forge-lib.jar",
                    "path": "org/example/forge-installer-lib/1.0/forge-installer-lib-1.0.jar",
                    "sha1": "%s",
                    "size": %d
                  }}
                }]
                """.formatted(sha1(libraryBytes), libraryBytes.length));
        byte[] installerBytes = Files.readAllBytes(installerJar);
        String installerSha1 = sha1(installerBytes);

        try (TestServer server = new TestServer()) {
            server.serve("/injected/piston-meta.mojang.com/mc/game/version_manifest_v2.json",
                    manifestJson.getBytes(StandardCharsets.UTF_8));
            server.serve("/injected/piston-meta.mojang.com/version.json", versionBytes);
            server.serve("/injected/piston-data.mojang.com/client.jar", clientBytes);
            server.serve("/extern/maven.example/forge-installer.jar.sha1",
                    (installerSha1 + "\n").getBytes(StandardCharsets.UTF_8));
            server.serve("/extern/maven.example/forge-installer.jar", installerBytes);
            server.serve("/extern/maven.example/forge-lib.jar", libraryBytes);
            server.recordNotFound("/wrong/");
            server.start();

            DownloadSourceProvider injectedProvider = DownloadSourceProvider.ofSources(List.of(
                    rewriteSource("injected", server.base() + "/injected", new AtomicInteger())));
            DownloadSourceProvider externProvider = DownloadSourceProvider.ofSources(List.of(
                    rewriteSource("extern", server.base() + "/extern", new AtomicInteger())));
            Path gameDirectory = tempDirectory.resolve("game-forge-old");
            FileDownloader fileDownloader = new FileDownloader();
            VersionInstaller versionInstaller = versionInstaller(injectedProvider, fileDownloader);
            ExternalLoaderInstaller external = new ExternalLoaderInstaller(
                    versionInstaller,
                    new JavaLocator(),
                    fileDownloader,
                    new MetadataService(),
                    VersionManifestService.DEFAULT_MANIFEST_URI,
                    gameDirectory.resolve("cache/version_manifest_v2.json"),
                    autoApprove(),
                    externProvider
            );

            InstalledVersion installed = external.install(
                    "Forge",
                    "1.20.1",
                    "forge-old",
                    URI.create("https://maven.example/forge-installer.jar"),
                    gameDirectory,
                    DownloadListener.NONE
            );

            assertEquals("forge-old", installed.id());
            assertArrayEquals(libraryBytes, Files.readAllBytes(gameDirectory.resolve(
                    "libraries/org/example/forge-installer-lib/1.0/"
                            + "forge-installer-lib-1.0.jar")));
            assertTrue(server.requests().contains(
                    "/injected/piston-meta.mojang.com/mc/game/version_manifest_v2.json"));
            assertTrue(server.requests().contains(
                    "/injected/piston-meta.mojang.com/version.json"));
            assertTrue(server.requests().contains(
                    "/injected/piston-data.mojang.com/client.jar"));
            assertTrue(server.requests().contains(
                    "/extern/maven.example/forge-installer.jar.sha1"));
            assertTrue(server.requests().contains(
                    "/extern/maven.example/forge-installer.jar"));
            assertTrue(server.requests().contains(
                    "/extern/maven.example/forge-lib.jar"));
            assertTrue(server.requests().stream().noneMatch(path ->
                    path.contains("piston-") && !path.startsWith("/injected/")));
            assertTrue(server.requests().stream().noneMatch(path -> path.startsWith("/wrong/")));
        }
    }

    private static VersionInstaller versionInstaller(
            DownloadSourceProvider provider, FileDownloader fileDownloader) {
        return new VersionInstaller(
                new MetadataService(),
                new VersionManifestService(provider),
                new DownloadPlanner(provider),
                new AssetDownloadPlanner(provider),
                fileDownloader
        );
    }

    private static LoaderInstallDispatcher dispatcher(
            VersionInstaller versionInstaller,
            FabricInstaller fabricInstaller,
            DownloadSourceProvider provider,
            FileDownloader fileDownloader,
            Path gameDirectory) {
        return new LoaderInstallDispatcher(
                versionInstaller,
                fabricInstaller,
                new QuiltInstaller(versionInstaller, new QuiltService(provider), fileDownloader,
                        VersionManifestService.DEFAULT_MANIFEST_URI,
                        gameDirectory.resolve("cache/version_manifest_v2.json"), provider),
                new ExternalLoaderInstaller(
                        versionInstaller,
                        new JavaLocator(),
                        fileDownloader,
                        new MetadataService(),
                        VersionManifestService.DEFAULT_MANIFEST_URI,
                        gameDirectory.resolve("cache/version_manifest_v2.json"),
                        autoApprove(),
                        provider
                ),
                Optional.empty(),
                VersionManifestService.DEFAULT_MANIFEST_URI,
                gameDirectory.resolve("cache/version_manifest_v2.json")
        );
    }

    private static void installBaseVersion(Path gameDirectory, String version)
            throws IOException {
        Path directory = Files.createDirectories(
                gameDirectory.resolve("versions").resolve(version));
        Files.writeString(directory.resolve(version + ".json"), """
                {
                  "id": "%s",
                  "type": "release",
                  "mainClass": "base.Main",
                  "javaVersion": {"component": "test", "majorVersion": 25},
                  "libraries": []
                }
                """.formatted(version), StandardCharsets.UTF_8);
        Files.write(directory.resolve(version + ".jar"), new byte[]{1});
    }

    private static InstallerApprovalService autoApprove() {
        InstallerApprovalService service = new InstallerApprovalService();
        service.setApproval(installer -> CompletableFuture.completedFuture(true));
        return service;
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

    private static DownloadSource fixedSource(String name, URI candidate) {
        return new DownloadSource() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public List<URI> candidates(URI original) {
                return List.of(candidate);
            }
        };
    }

    private static void createFakeInstallerJar(Path jar, String librariesJson) throws Exception {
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
            output.write(("""
                    {
                      "id": "test-forge-id",
                      "inheritsFrom": "1.20.1",
                      "mainClass": "test.ForgeMain",
                      "type": "release",
                      "libraries": %s
                    }
                    """.formatted(librariesJson)).getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
    }

    private static String sha1(byte[] content) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-1").digest(content));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void respond(HttpExchange exchange, byte[] body) throws IOException {
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    @FunctionalInterface
    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private static final class TestServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "loader-snapshot-test-http");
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
}
