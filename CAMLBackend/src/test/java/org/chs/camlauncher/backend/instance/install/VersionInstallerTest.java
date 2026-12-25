package org.chs.camlauncher.backend.instance.install;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.plan.AssetDownloadPlanner;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.plan.DownloadPlanner;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.source.OfficialDownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.rule.RuleEvaluator;
import org.chs.camlauncher.backend.metadata.VersionManifestService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionInstallerTest {
    @TempDir
    Path gameDirectory;

    @ParameterizedTest
    @CsvSource(value = {
            "1.21.5|1.21.5",
            "1.21.5|我的 1.21.5"
    }, delimiter = '|')
    void installsVanillaVersionFromRemoteMetadataAndFiles(String officialVersionId, String instanceId)
            throws Exception {
        byte[] content = "hello".getBytes(StandardCharsets.UTF_8);
        String contentSha1 = sha1(content);
        String assetIndexJson = """
                {
                  "objects": {
                    "test": {
                      "hash": "%s",
                      "size": %d
                    }
                  }
                }
                """.formatted(contentSha1, content.length);
        byte[] assetIndexBytes = assetIndexJson.getBytes(StandardCharsets.UTF_8);
        String assetIndexSha1 = sha1(assetIndexBytes);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();

        String versionJson = """
                {
                  "id": "1.21.5",
                  "downloads": {
                    "client": {
                      "sha1": "%s",
                      "size": %d,
                      "url": "http://127.0.0.1:%d/client.jar"
                    }
                  },
                  "assetIndex": {
                    "id": "5",
                    "sha1": "%s",
                    "size": %d,
                    "totalSize": %d,
                    "url": "http://127.0.0.1:%d/assets.json"
                  },
                  "libraries": [
                    {
                      "name": "com.example:lib:1.0",
                      "downloads": {
                        "artifact": {
                          "path": "com/example/lib/1.0/lib-1.0.jar",
                          "sha1": "%s",
                          "size": %d,
                          "url": "http://127.0.0.1:%d/lib.jar"
                        }
                      }
                    }
                  ]
                }
                """.formatted(
                contentSha1, content.length, port,
                assetIndexSha1, assetIndexBytes.length, assetIndexBytes.length, port,
                contentSha1, content.length, port
        );

        String manifestJson = """
                {
                  "latest": {
                    "release": "1.21.5",
                    "snapshot": "1.21.5"
                  },
                  "versions": [
                    {
                      "id": "1.21.5",
                      "type": "release",
                      "sha1": "%s",
                      "url": "http://127.0.0.1:%d/1.21.5.json"
                    }
                  ]
                }
                """.formatted(sha1(versionJson.getBytes(StandardCharsets.UTF_8)), port);

        server.createContext("/version_manifest_v2.json",
                exchange -> respond(exchange, manifestJson.getBytes(StandardCharsets.UTF_8)));
        server.createContext("/1.21.5.json",
                exchange -> respond(exchange, versionJson.getBytes(StandardCharsets.UTF_8)));
        server.createContext("/client.jar", exchange -> respond(exchange, content));
        server.createContext("/lib.jar", exchange -> respond(exchange, content));
        server.createContext("/assets.json", exchange -> respond(exchange, assetIndexBytes));
        server.createContext("/assets/aa/" + contentSha1, exchange -> respond(exchange, content));
        server.start();

        try {
            VersionInstaller installer = new VersionInstaller(
                    new MetadataService(),
                    new VersionManifestService(),
                    new DownloadPlanner(
                            List.of(OfficialDownloadSource.INSTANCE),
                            new RuleEvaluator("linux", "x86_64", "6.0", Map.of()),
                            "linux",
                            64
                    ),
                    new AssetDownloadPlanner(
                            List.of(OfficialDownloadSource.INSTANCE),
                            "http://127.0.0.1:" + port + "/assets/"
                    ),
                    new FileDownloader()
            );

            Path finalVersionDirectory = gameDirectory.resolve("versions").resolve(instanceId);
            DownloadListener listener = progress -> {
                if (("client " + instanceId).equals(progress.label())) {
                    assertFalse(Files.exists(finalVersionDirectory),
                            "client jar 必须先在 staging 中下载");
                }
            };
            InstalledVersion installed = installer.install(
                    officialVersionId,
                    instanceId,
                    gameDirectory,
                    URI.create("http://127.0.0.1:" + port + "/version_manifest_v2.json"),
                    gameDirectory.resolve("cache/version_manifest_v2.json"),
                    listener
            );

            assertEquals(instanceId, installed.id());
            assertEquals(instanceId, installed.manifest().id());
            assertEquals(
                    gameDirectory.resolve("versions").resolve(instanceId).resolve(instanceId + ".json"),
                    installed.versionJson()
            );
            assertTrue(Files.isRegularFile(installed.versionJson()));
            assertArrayEquals(content, Files.readAllBytes(installed.clientJar()));
            assertArrayEquals(content, Files.readAllBytes(
                    gameDirectory.resolve("libraries/com/example/lib/1.0/lib-1.0.jar")));
            assertArrayEquals(assetIndexBytes, Files.readAllBytes(installed.assetIndexFile()));
            assertArrayEquals(content, Files.readAllBytes(
                    gameDirectory.resolve("assets/objects/aa/" + contentSha1)));
            assertNoVersionStaging(gameDirectory.resolve("versions"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void localLoaderVersionUsesJarFieldForClientJarPath() throws Exception {
        Path parentDirectory = gameDirectory.resolve("versions/1.20.1");
        Files.createDirectories(parentDirectory);
        Files.writeString(parentDirectory.resolve("1.20.1.json"), """
                {
                  "id": "1.20.1",
                  "mainClass": "parent.Main"
                }
                """);

        Path loaderDirectory = gameDirectory.resolve("versions/forge-instance");
        Files.createDirectories(loaderDirectory);
        Files.writeString(loaderDirectory.resolve("forge-instance.json"), """
                {
                  "id": "forge-instance",
                  "inheritsFrom": "1.20.1",
                  "jar": "1.20.1",
                  "mainClass": "loader.Main"
                }
                """);

        InstalledVersion installed = new VersionInstaller().install(
                "forge-instance",
                gameDirectory,
                URI.create("https://example.invalid/version_manifest_v2.json"),
                gameDirectory.resolve("cache/version_manifest_v2.json"),
                DownloadListener.NONE
        );

        assertEquals("forge-instance", installed.id());
        assertEquals("1.20.1", installed.manifest().clientJarId());
        assertEquals(
                gameDirectory.resolve("versions/1.20.1/1.20.1.jar").toAbsolutePath().normalize(),
                installed.clientJar().toAbsolutePath().normalize()
        );
    }

    @Test
    void localLoaderProfileWithoutJarUsesParentClientJarPath() throws Exception {
        Path parentDirectory = gameDirectory.resolve("versions/1.20.1");
        Files.createDirectories(parentDirectory);
        Files.writeString(parentDirectory.resolve("1.20.1.json"), """
                {
                  "id": "1.20.1",
                  "mainClass": "parent.Main"
                }
                """);
        Files.write(parentDirectory.resolve("1.20.1.jar"), new byte[]{1});

        Path loaderDirectory = gameDirectory.resolve("versions/fabric-instance");
        Files.createDirectories(loaderDirectory);
        Files.writeString(loaderDirectory.resolve("fabric-instance.json"), """
                {
                  "id": "fabric-loader-test-1.20.1",
                  "inheritsFrom": "1.20.1",
                  "mainClass": "net.fabricmc.loader.impl.launch.knot.KnotClient"
                }
                """);

        InstalledVersion installed = new VersionInstaller().install(
                "fabric-instance",
                gameDirectory,
                URI.create("https://example.invalid/version_manifest_v2.json"),
                gameDirectory.resolve("cache/version_manifest_v2.json"),
                DownloadListener.NONE
        );

        assertEquals("1.20.1", installed.manifest().clientJarId());
        assertEquals(
                gameDirectory.resolve("versions/1.20.1/1.20.1.jar").toAbsolutePath().normalize(),
                installed.clientJar().toAbsolutePath().normalize()
        );
    }

    @Test
    void removesNewInstanceDirectoryWhenInstallationFails() throws Exception {
        String versionJson = """
                {
                  "id": "failed-instance",
                  "mainClass": "example.Main",
                  "downloads": {
                    "client": {
                      "sha1": "bad-sha1",
                      "size": 1,
                      "url": "http://127.0.0.1:1/client.jar"
                    }
                  }
                }
                """;
        VersionInstaller installer = new VersionInstaller(
                new MetadataService(),
                new VersionManifestService(),
                new DownloadPlanner(),
                new AssetDownloadPlanner(),
                new FileDownloader(HttpClient.newHttpClient(), 1)
        );

        assertThrows(IOException.class, () -> installer.installProfile(
                "failed-instance", gameDirectory, versionJson, DownloadListener.NONE));
        assertFalse(Files.exists(gameDirectory.resolve("versions/failed-instance")));
        assertNoVersionStaging(gameDirectory.resolve("versions"));
    }

    @Test
    void reusesLibraryStagedByEarlierProfileInSameTransaction() throws Exception {
        byte[] content = "shared-library".getBytes(StandardCharsets.UTF_8);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = startServer(Map.of("/demo.jar", content), requests);
        try {
            String json = profileJson("org/example/demo/1.0/demo-1.0.jar",
                    serverUrl(server, "/demo.jar"), sha1(content), content.length);
            VersionInstaller installer = installer();
            Path target = gameDirectory.resolve(
                    "libraries/org/example/demo/1.0/demo-1.0.jar");

            InstallationCoordinator.withInstallLocks(gameDirectory, "two-profiles", transaction -> {
                try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                        gameDirectory, "two-profiles")) {
                    installer.installProfileInto("two-profiles", gameDirectory,
                            stage.directory(), json, DownloadListener.NONE,
                            new DownloadCancellationToken(), transaction);
                    InstalledVersion installed = installer.installProfileInto(
                            "two-profiles", gameDirectory, stage.directory(), json,
                            DownloadListener.NONE, new DownloadCancellationToken(), transaction);
                    assertEquals(1, requests.get(), "第二次 profile 安装不得重复下载暂存库");
                    assertFalse(Files.exists(target), "materialize 前不得写正式 libraries");
                    transaction.materialize();
                    assertArrayEquals(content, Files.readAllBytes(target));
                    transaction.commit();
                    return stage.commit(installed);
                }
            });
            assertEquals(1, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stagedLibrariesMergeOnlyVerifiedPlannedFiles() throws Exception {
        byte[] planned = "planned-library".getBytes(StandardCharsets.UTF_8);
        byte[] unrelated = "existing-unrelated".getBytes(StandardCharsets.UTF_8);
        byte[] stagedUnrelated = "staged-unrelated".getBytes(StandardCharsets.UTF_8);
        Path formalUnrelated = gameDirectory.resolve(
                "libraries/org/example/unrelated/1.0/unrelated-1.0.jar");
        writeFile(formalUnrelated, unrelated);
        FileTime fixedTime = FileTime.fromMillis(1_000_000_000_000L);
        Files.setLastModifiedTime(formalUnrelated, fixedTime);
        Object fileKey = Files.readAttributes(formalUnrelated,
                java.nio.file.attribute.BasicFileAttributes.class).fileKey();

        Path staged = gameDirectory.resolve("staged-libraries");
        writeFile(staged.resolve("org/example/planned/1.0/planned-1.0.jar"), planned);
        writeFile(staged.resolve("org/example/unrelated/1.0/unrelated-1.0.jar"),
                stagedUnrelated);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = startServer(Map.of(), requests);
        try {
            String json = profileJson("org/example/planned/1.0/planned-1.0.jar",
                    serverUrl(server, "/planned.jar"), sha1(planned), planned.length);
            VersionInstaller installer = installer();

            InstallationCoordinator.withInstallLocks(gameDirectory, "precise-merge", transaction -> {
                try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                        gameDirectory, "precise-merge")) {
                    InstalledVersion installed = installer.installProfileIntoWithStagedLibraries(
                            "precise-merge", gameDirectory, stage.directory(), json, staged,
                            DownloadListener.NONE, new DownloadCancellationToken(), transaction);
                    transaction.materialize();
                    assertArrayEquals(planned, Files.readAllBytes(gameDirectory.resolve(
                            "libraries/org/example/planned/1.0/planned-1.0.jar")));
                    transaction.commit();
                    return stage.commit(installed);
                }
            });

            assertArrayEquals(unrelated, Files.readAllBytes(formalUnrelated));
            assertEquals(fixedTime, Files.getLastModifiedTime(formalUnrelated));
            if (fileKey != null) {
                assertEquals(fileKey, Files.readAttributes(formalUnrelated,
                        java.nio.file.attribute.BasicFileAttributes.class).fileKey());
            }
            assertEquals(0, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stagedLibrariesRegisterAllVerifiedPlannedFiles() throws Exception {
        byte[] first = "first-library".getBytes(StandardCharsets.UTF_8);
        byte[] second = "second-library".getBytes(StandardCharsets.UTF_8);
        Path staged = gameDirectory.resolve("staged-libraries");
        writeFile(staged.resolve("org/example/first/1.0/first-1.0.jar"), first);
        writeFile(staged.resolve("org/example/second/1.0/second-1.0.jar"), second);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = startServer(Map.of(), requests);
        try {
            String json = """
                    {
                      "id": "two-staged",
                      "mainClass": "test.Main",
                      "libraries": [
                        {"name": "org.example:first:1.0", "downloads": {"artifact": {
                          "path": "org/example/first/1.0/first-1.0.jar",
                          "sha1": "%s", "size": %d, "url": "%s"}}},
                        {"name": "org.example:second:1.0", "downloads": {"artifact": {
                          "path": "org/example/second/1.0/second-1.0.jar",
                          "sha1": "%s", "size": %d, "url": "%s"}}}
                      ]
                    }
                    """.formatted(sha1(first), first.length, serverUrl(server, "/first.jar"),
                    sha1(second), second.length, serverUrl(server, "/second.jar"));
            VersionInstaller installer = installer();

            InstallationCoordinator.withInstallLocks(gameDirectory, "two-staged", transaction -> {
                try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                        gameDirectory, "two-staged")) {
                    InstalledVersion installed = installer.installProfileIntoWithStagedLibraries(
                            "two-staged", gameDirectory, stage.directory(), json, staged,
                            DownloadListener.NONE, new DownloadCancellationToken(), transaction);
                    transaction.materialize();
                    assertArrayEquals(first, Files.readAllBytes(gameDirectory.resolve(
                            "libraries/org/example/first/1.0/first-1.0.jar")));
                    assertArrayEquals(second, Files.readAllBytes(gameDirectory.resolve(
                            "libraries/org/example/second/1.0/second-1.0.jar")));
                    transaction.commit();
                    return stage.commit(installed);
                }
            });
            assertEquals(0, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stagedLibraryWithWrongSha1IsNotReused() throws Exception {
        byte[] expected = "expected-library".getBytes(StandardCharsets.UTF_8);
        byte[] wrong = "wrong-library".getBytes(StandardCharsets.UTF_8);
        Path staged = gameDirectory.resolve("staged-libraries");
        writeFile(staged.resolve("org/example/demo/1.0/demo-1.0.jar"), wrong);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = startServer(Map.of("/demo.jar", expected), requests);
        try {
            String json = profileJson("org/example/demo/1.0/demo-1.0.jar",
                    serverUrl(server, "/demo.jar"), sha1(expected), expected.length);
            VersionInstaller installer = installer();

            InstallationCoordinator.withInstallLocks(gameDirectory, "wrong-sha1", transaction -> {
                try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                        gameDirectory, "wrong-sha1")) {
                    InstalledVersion installed = installer.installProfileIntoWithStagedLibraries(
                            "wrong-sha1", gameDirectory, stage.directory(), json, staged,
                            DownloadListener.NONE, new DownloadCancellationToken(), transaction);
                    transaction.materialize();
                    assertArrayEquals(expected, Files.readAllBytes(gameDirectory.resolve(
                            "libraries/org/example/demo/1.0/demo-1.0.jar")));
                    transaction.commit();
                    return stage.commit(installed);
                }
            });
            assertEquals(1, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stagedLibraryWithWrongSizeIsNotReusedWhenSha1IsAbsent() throws Exception {
        byte[] expected = "size-checked".getBytes(StandardCharsets.UTF_8);
        Path staged = gameDirectory.resolve("staged-libraries");
        writeFile(staged.resolve("org/example/demo/1.0/demo-1.0.jar"), new byte[]{1, 2});
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = startServer(Map.of("/demo.jar", expected), requests);
        try {
            String json = profileJson("org/example/demo/1.0/demo-1.0.jar",
                    serverUrl(server, "/demo.jar"), null, expected.length);
            VersionInstaller installer = installer();

            InstallationCoordinator.withInstallLocks(gameDirectory, "wrong-size", transaction -> {
                try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                        gameDirectory, "wrong-size")) {
                    InstalledVersion installed = installer.installProfileIntoWithStagedLibraries(
                            "wrong-size", gameDirectory, stage.directory(), json, staged,
                            DownloadListener.NONE, new DownloadCancellationToken(), transaction);
                    transaction.materialize();
                    assertArrayEquals(expected, Files.readAllBytes(gameDirectory.resolve(
                            "libraries/org/example/demo/1.0/demo-1.0.jar")));
                    transaction.commit();
                    return stage.commit(installed);
                }
            });
            assertEquals(1, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stagedLibraryWithoutSha1IsReusedWhenSizeMatches() throws Exception {
        byte[] content = "size-only-library".getBytes(StandardCharsets.UTF_8);
        Path staged = gameDirectory.resolve("staged-libraries");
        writeFile(staged.resolve("org/example/demo/1.0/demo-1.0.jar"), content);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = startServer(Map.of(), requests);
        try {
            String json = profileJson("org/example/demo/1.0/demo-1.0.jar",
                    serverUrl(server, "/demo.jar"), null, content.length);
            VersionInstaller installer = installer();

            InstallationCoordinator.withInstallLocks(gameDirectory, "size-only", transaction -> {
                try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                        gameDirectory, "size-only")) {
                    InstalledVersion installed = installer.installProfileIntoWithStagedLibraries(
                            "size-only", gameDirectory, stage.directory(), json, staged,
                            DownloadListener.NONE, new DownloadCancellationToken(), transaction);
                    transaction.materialize();
                    assertArrayEquals(content, Files.readAllBytes(gameDirectory.resolve(
                            "libraries/org/example/demo/1.0/demo-1.0.jar")));
                    transaction.commit();
                    return stage.commit(installed);
                }
            });
            assertEquals(0, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stagedLibraryReplacedDuringDependencyDownloadFailsBeforeRegistration() throws Exception {
        byte[] stagedContent = "staged-good".getBytes(StandardCharsets.UTF_8);
        byte[] replacedContent = "staged-evil".getBytes(StandardCharsets.UTF_8);
        assertEquals(stagedContent.length, replacedContent.length);
        byte[] originalFormal = "old-formal".getBytes(StandardCharsets.UTF_8);
        byte[] dependency = "dependency".getBytes(StandardCharsets.UTF_8);
        Path stagedFirstRelative = Path.of("org/example/first/1.0/first-1.0.jar");
        Path dependencyRelative = Path.of(
                "org/example/dependency/1.0/dependency-1.0.jar");
        Path staged = gameDirectory.resolve("staged-libraries");
        Path stagedFirst = staged.resolve(stagedFirstRelative);
        writeFile(stagedFirst, stagedContent);
        Path formalFirst = gameDirectory.resolve("libraries").resolve(stagedFirstRelative);
        Path formalDependency = gameDirectory.resolve("libraries").resolve(dependencyRelative);
        writeFile(formalFirst, originalFormal);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            if ("/dependency.jar".equals(exchange.getRequestURI().getPath())) {
                Files.write(stagedFirst, replacedContent);
                respond(exchange, dependency);
                return;
            }
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        try {
            String json = """
                    {
                      "id": "replaced-staged",
                      "mainClass": "test.Main",
                      "libraries": [
                        {"name": "org.example:first:1.0", "downloads": {"artifact": {
                          "path": "org/example/first/1.0/first-1.0.jar",
                          "sha1": "%s", "size": %d, "url": "%s"}}},
                        {"name": "org.example:dependency:1.0", "downloads": {"artifact": {
                          "path": "org/example/dependency/1.0/dependency-1.0.jar",
                          "sha1": "%s", "size": %d, "url": "%s"}}}
                      ]
                    }
                    """.formatted(
                    sha1(stagedContent), stagedContent.length,
                    serverUrl(server, "/first.jar"),
                    sha1(dependency), dependency.length,
                    serverUrl(server, "/dependency.jar"));
            VersionInstaller installer = installer();
            Set<String> tempBefore = libraryTempDirectories();

            InstallationCoordinator.withInstallLocks(gameDirectory, "replaced-staged",
                    transaction -> {
                        try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                                gameDirectory, "replaced-staged")) {
                            assertThrows(IOException.class, () ->
                                    installer.installProfileIntoWithStagedLibraries(
                                            "replaced-staged", gameDirectory, stage.directory(),
                                            json, staged, DownloadListener.NONE,
                                            new DownloadCancellationToken(), transaction));
                            assertNull(transaction.pendingLibraryFile(formalFirst));
                            assertNull(transaction.pendingLibraryFile(formalDependency));
                        }
                        return null;
                    });

            assertEquals(1, requests.get());
            assertArrayEquals(originalFormal, Files.readAllBytes(formalFirst));
            assertFalse(Files.exists(formalDependency));
            assertTrue(libraryTempDirectories().stream()
                            .filter(name -> !tempBefore.contains(name)).toList().isEmpty(),
                    "校验失败不得遗留本批暂存目录");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stagedLibraryBatchFailsWithoutPartialRegistrationWhenLaterFileChanges()
            throws Exception {
        byte[] first = "first-good".getBytes(StandardCharsets.UTF_8);
        byte[] second = "second-goo".getBytes(StandardCharsets.UTF_8);
        byte[] replacedSecond = "second-evi".getBytes(StandardCharsets.UTF_8);
        assertEquals(second.length, replacedSecond.length);
        byte[] dependency = "dependency".getBytes(StandardCharsets.UTF_8);
        Path firstRelative = Path.of("org/example/first/1.0/first-1.0.jar");
        Path secondRelative = Path.of("org/example/second/1.0/second-1.0.jar");
        Path dependencyRelative = Path.of(
                "org/example/dependency/1.0/dependency-1.0.jar");
        Path staged = gameDirectory.resolve("staged-libraries");
        Path stagedSecond = staged.resolve(secondRelative);
        writeFile(staged.resolve(firstRelative), first);
        writeFile(stagedSecond, second);
        Path formalFirst = gameDirectory.resolve("libraries").resolve(firstRelative);
        Path formalSecond = gameDirectory.resolve("libraries").resolve(secondRelative);
        Path formalDependency = gameDirectory.resolve("libraries").resolve(dependencyRelative);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            if ("/dependency.jar".equals(exchange.getRequestURI().getPath())) {
                Files.write(stagedSecond, replacedSecond);
                respond(exchange, dependency);
                return;
            }
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        try {
            String json = """
                    {
                      "id": "partial-staged",
                      "mainClass": "test.Main",
                      "libraries": [
                        {"name": "org.example:first:1.0", "downloads": {"artifact": {
                          "path": "org/example/first/1.0/first-1.0.jar",
                          "sha1": "%s", "size": %d, "url": "%s"}}},
                        {"name": "org.example:second:1.0", "downloads": {"artifact": {
                          "path": "org/example/second/1.0/second-1.0.jar",
                          "sha1": "%s", "size": %d, "url": "%s"}}},
                        {"name": "org.example:dependency:1.0", "downloads": {"artifact": {
                          "path": "org/example/dependency/1.0/dependency-1.0.jar",
                          "sha1": "%s", "size": %d, "url": "%s"}}}
                      ]
                    }
                    """.formatted(
                    sha1(first), first.length, serverUrl(server, "/first.jar"),
                    sha1(second), second.length, serverUrl(server, "/second.jar"),
                    sha1(dependency), dependency.length,
                    serverUrl(server, "/dependency.jar"));
            VersionInstaller installer = installer();
            Set<String> tempBefore = libraryTempDirectories();

            InstallationCoordinator.withInstallLocks(gameDirectory, "partial-staged",
                    transaction -> {
                        try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                                gameDirectory, "partial-staged")) {
                            assertThrows(IOException.class, () ->
                                    installer.installProfileIntoWithStagedLibraries(
                                            "partial-staged", gameDirectory, stage.directory(),
                                            json, staged, DownloadListener.NONE,
                                            new DownloadCancellationToken(), transaction));
                            assertNull(transaction.pendingLibraryFile(formalFirst));
                            assertNull(transaction.pendingLibraryFile(formalSecond));
                        }
                        return null;
                    });

            assertEquals(1, requests.get());
            assertFalse(Files.exists(formalFirst));
            assertFalse(Files.exists(formalSecond));
            assertFalse(Files.exists(formalDependency));
            assertTrue(libraryTempDirectories().stream()
                            .filter(name -> !tempBefore.contains(name)).toList().isEmpty(),
                    "校验失败不得遗留本批暂存目录");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void usesValidPendingLibraryInsteadOfRequestingOldFormalLibrary() throws Exception {
        byte[] expected = "pending-library".getBytes(StandardCharsets.UTF_8);
        Path target = gameDirectory.resolve("libraries/org/example/demo/1.0/demo-1.0.jar");
        writeFile(target, "old-formal-library".getBytes(StandardCharsets.UTF_8));
        Path pending = gameDirectory.resolve("pending-libraries");
        writeFile(pending.resolve("org/example/demo/1.0/demo-1.0.jar"), expected);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = startServer(Map.of(), requests);
        try {
            String json = profileJson("org/example/demo/1.0/demo-1.0.jar",
                    serverUrl(server, "/demo.jar"), sha1(expected), expected.length);
            VersionInstaller installer = installer();

            InstallationCoordinator.withInstallLocks(gameDirectory, "pending-conflict", transaction -> {
                transaction.merge(pending);
                try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                        gameDirectory, "pending-conflict")) {
                    InstalledVersion installed = installer.installProfileInto(
                            "pending-conflict", gameDirectory, stage.directory(), json,
                            DownloadListener.NONE, new DownloadCancellationToken(), transaction);
                    assertEquals("old-formal-library", Files.readString(target));
                    transaction.materialize();
                    assertArrayEquals(expected, Files.readAllBytes(target));
                    transaction.commit();
                    return stage.commit(installed);
                }
            });
            assertEquals(0, requests.get(), "有效待合并库不得触发远程 universal 下载");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void invalidNewerPendingLibrarySupersedesValidFormalLibrary() throws Exception {
        byte[] expected = "expected-library".getBytes(StandardCharsets.UTF_8);
        byte[] invalidPending = "invalid-pending".getBytes(StandardCharsets.UTF_8);
        Path target = gameDirectory.resolve("libraries/org/example/demo/1.0/demo-1.0.jar");
        writeFile(target, expected);
        Path pending = gameDirectory.resolve("pending-libraries");
        writeFile(pending.resolve("org/example/demo/1.0/demo-1.0.jar"), invalidPending);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = startServer(Map.of("/demo.jar", expected), requests);
        try {
            String json = profileJson("org/example/demo/1.0/demo-1.0.jar",
                    serverUrl(server, "/demo.jar"), sha1(expected), expected.length);
            VersionInstaller installer = installer();

            InstallationCoordinator.withInstallLocks(gameDirectory, "pending-override", transaction -> {
                transaction.merge(pending);
                try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                        gameDirectory, "pending-override")) {
                    InstalledVersion installed = installer.installProfileInto(
                            "pending-override", gameDirectory, stage.directory(), json,
                            DownloadListener.NONE, new DownloadCancellationToken(), transaction);
                    transaction.materialize();
                    assertArrayEquals(expected, Files.readAllBytes(target));
                    transaction.commit();
                    return stage.commit(installed);
                }
            });
            assertEquals(1, requests.get(), "失效的新待合并版本必须由当前计划重新下载覆盖");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void invalidNewerPendingLibraryDoesNotFallBackToEarlierPendingVersion() throws Exception {
        byte[] expected = "expected-pending".getBytes(StandardCharsets.UTF_8);
        byte[] invalid = "invalid-newer-pending".getBytes(StandardCharsets.UTF_8);
        Path firstPending = gameDirectory.resolve("pending-first");
        writeFile(firstPending.resolve("org/example/demo/1.0/demo-1.0.jar"), expected);
        Path secondPending = gameDirectory.resolve("pending-second");
        writeFile(secondPending.resolve("org/example/demo/1.0/demo-1.0.jar"), invalid);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = startServer(Map.of("/demo.jar", expected), requests);
        try {
            String json = profileJson("org/example/demo/1.0/demo-1.0.jar",
                    serverUrl(server, "/demo.jar"), sha1(expected), expected.length);
            VersionInstaller installer = installer();
            Path target = gameDirectory.resolve("libraries/org/example/demo/1.0/demo-1.0.jar");

            InstallationCoordinator.withInstallLocks(gameDirectory, "pending-order", transaction -> {
                transaction.merge(firstPending);
                transaction.merge(secondPending);
                try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                        gameDirectory, "pending-order")) {
                    InstalledVersion installed = installer.installProfileInto(
                            "pending-order", gameDirectory, stage.directory(), json,
                            DownloadListener.NONE, new DownloadCancellationToken(), transaction);
                    assertFalse(Files.exists(target));
                    transaction.materialize();
                    assertArrayEquals(expected, Files.readAllBytes(target));
                    transaction.commit();
                    return stage.commit(installed);
                }
            });
            assertEquals(1, requests.get(), "较新的失效暂存版本不得回退复用更早版本");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void cancelledTransactionStagingIsNotReusedByNextTransaction() throws Exception {
        byte[] content = "transaction-scoped".getBytes(StandardCharsets.UTF_8);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = startServer(Map.of("/demo.jar", content), requests);
        try {
            String json = profileJson("org/example/demo/1.0/demo-1.0.jar",
                    serverUrl(server, "/demo.jar"), sha1(content), content.length);
            VersionInstaller installer = installer();
            Path target = gameDirectory.resolve("libraries/org/example/demo/1.0/demo-1.0.jar");

            assertThrows(IOException.class, () -> InstallationCoordinator.withInstallLocks(
                    gameDirectory, "first-cancelled", transaction -> {
                        try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                                gameDirectory, "first-cancelled")) {
                            installer.installProfileInto("first-cancelled", gameDirectory,
                                    stage.directory(), json, DownloadListener.NONE,
                                    new DownloadCancellationToken(), transaction);
                            assertFalse(Files.exists(target));
                            throw new IOException("cancel transaction");
                        }
                    }));
            assertFalse(Files.exists(target));
            assertEquals(1, requests.get());

            InstallationCoordinator.withInstallLocks(gameDirectory, "second-transaction",
                    transaction -> {
                        try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                                gameDirectory, "second-transaction")) {
                            InstalledVersion installed = installer.installProfileInto(
                                    "second-transaction", gameDirectory, stage.directory(), json,
                                    DownloadListener.NONE, new DownloadCancellationToken(),
                                    transaction);
                            transaction.materialize();
                            transaction.commit();
                            return stage.commit(installed);
                        }
                    });
            assertEquals(2, requests.get(), "新事务不得复用已取消事务的暂存内容");
            assertArrayEquals(content, Files.readAllBytes(target));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void secondProfileFailureCleansEarlierStagedLibrary() throws Exception {
        byte[] first = "first-profile-library".getBytes(StandardCharsets.UTF_8);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = startServer(Map.of("/first.jar", first), requests);
        try {
            String firstJson = profileJson("org/example/first/1.0/first-1.0.jar",
                    serverUrl(server, "/first.jar"), sha1(first), first.length);
            String secondJson = """
                    {
                      "id": "second-profile",
                      "mainClass": "test.Main",
                      "libraries": [
                        {"name": "org.example:first:1.0", "downloads": {"artifact": {
                          "path": "org/example/first/1.0/first-1.0.jar",
                          "sha1": "%s", "size": %d, "url": "%s"}}},
                        {"name": "org.example:missing:1.0", "downloads": {"artifact": {
                          "path": "org/example/missing/1.0/missing-1.0.jar",
                          "sha1": "0000000000000000000000000000000000000000",
                          "size": 10, "url": "%s"}}}
                      ]
                    }
                    """.formatted(sha1(first), first.length, serverUrl(server, "/first.jar"),
                    serverUrl(server, "/missing.jar"));
            Set<String> tempBefore = libraryTempDirectories();
            VersionInstaller installer = installer();

            assertThrows(IOException.class, () -> InstallationCoordinator.withInstallLocks(
                    gameDirectory, "second-fails", transaction -> {
                        try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                                gameDirectory, "second-fails")) {
                            installer.installProfileInto("second-fails", gameDirectory,
                                    stage.directory(), firstJson, DownloadListener.NONE,
                                    new DownloadCancellationToken(), transaction);
                            return installer.installProfileInto("second-fails", gameDirectory,
                                    stage.directory(), secondJson, DownloadListener.NONE,
                                    new DownloadCancellationToken(), transaction);
                        }
                    }));

            assertFalse(Files.exists(gameDirectory.resolve(
                    "libraries/org/example/first/1.0/first-1.0.jar")));
            assertFalse(Files.exists(gameDirectory.resolve(
                    "libraries/org/example/missing/1.0/missing-1.0.jar")));
            assertTrue(libraryTempDirectories().stream().filter(name -> !tempBefore.contains(name))
                    .toList().isEmpty(), "失败事务不得遗留临时库目录");
        } finally {
            server.stop(0);
        }
    }

    private static void respond(HttpExchange exchange, byte[] content) throws IOException {
        exchange.sendResponseHeaders(200, content.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(content);
        }
    }

    private static String sha1(byte[] content) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-1");
        return HexFormat.of().formatHex(digest.digest(content));
    }

    private static void assertNoVersionStaging(Path versionsDirectory) throws IOException {
        try (var entries = Files.list(versionsDirectory)) {
            assertTrue(entries.noneMatch(path -> path.getFileName().toString()
                    .startsWith(".caml-version-install-")));
        }
    }

    private VersionInstaller installer() {
        DownloadSourceProvider sources = DownloadSourceProvider.defaults();
        return new VersionInstaller(
                new MetadataService(),
                new VersionManifestService(sources),
                new DownloadPlanner(sources),
                new AssetDownloadPlanner(sources),
                new FileDownloader(HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1).build(), 1)
        );
    }

    private static HttpServer startServer(Map<String, byte[]> files, AtomicInteger requests)
            throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ConcurrentHashMap<String, AtomicInteger> counts = new ConcurrentHashMap<>();
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            counts.computeIfAbsent(path, key -> new AtomicInteger()).incrementAndGet();
            requests.incrementAndGet();
            byte[] body = files.get(path);
            if (body == null) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            respond(exchange, body);
        });
        server.start();
        return server;
    }

    private static String serverUrl(HttpServer server, String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    private static String profileJson(String libraryPath, String url, String sha1, long size) {
        String checksum = sha1 == null ? "" : "\"sha1\": \"" + sha1 + "\",";
        return """
                {
                  "id": "profile-test",
                  "mainClass": "test.Main",
                  "libraries": [{
                    "name": "org.example:demo:1.0",
                    "downloads": {"artifact": {
                      "path": "%s",
                      %s
                      "size": %d,
                      "url": "%s"
                    }}
                  }]
                }
                """.formatted(libraryPath, checksum, size, url);
    }

    private static void writeFile(Path path, byte[] content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.write(path, content);
    }

    private static Set<String> libraryTempDirectories() throws IOException {
        Path temp = Path.of(System.getProperty("java.io.tmpdir"));
        if (!Files.isDirectory(temp)) {
            return Set.of();
        }
        try (var paths = Files.list(temp)) {
            return paths.map(path -> path.getFileName().toString())
                    .filter(name -> name.startsWith("caml-library-download-")
                            || name.startsWith(".caml-library-pending-"))
                    .collect(Collectors.toSet());
        }
    }
}
