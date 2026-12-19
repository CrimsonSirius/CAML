package org.chs.camlauncher.backend.instance.install;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadPolicy;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.plan.AssetDownloadPlanner;
import org.chs.camlauncher.backend.download.plan.DownloadPlanner;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.download.source.MirrorDownloadSource;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.VersionManifestService;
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
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionInstallSnapshotTest {
    private static final String CLIENT_PATH = "/test.jar";
    private static final String LIBRARY_PATH =
            "/libraries/com/example/lib/1.0/lib-1.0.jar";
    private static final String ASSET_INDEX_PATH = "/assets.json";
    private static final String MANIFEST_PATH =
            "/mc/game/version_manifest_v2.json";

    @TempDir
    Path tempDirectory;

    @Test
    void explicitSnapshotKeepsEveryStageOnSourceAWhenDefaultSwitchesToB() throws Exception {
        Fixture fixture = fixture();
        CountDownLatch aManifestArrived = new CountDownLatch(1);
        CountDownLatch releaseAManifest = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            serveVersionAndNonAssetFiles(server, "/a", fixture);
            server.servePrefix("/a/assets/", exchange -> respondAsset(exchange, fixture));
            server.serve("/a" + MANIFEST_PATH, exchange -> {
                aManifestArrived.countDown();
                try {
                    if (!releaseAManifest.await(5, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting to release A manifest");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted", e);
                }
                respond(exchange, fixture.manifest());
            });
            serveFixture(server, "/b", fixture);
            server.start();

            DownloadSourceProvider provider = DownloadSourceProvider.ofSources(List.of(
                    new MirrorDownloadSource(server.base() + "/a")));
            DownloadTaskSnapshot snapshotA = DownloadTaskSnapshot.of(
                    DownloadPolicy.defaults().withConcurrency(2), provider.snapshot(), 0);
            VersionInstaller installer = installer(provider);

            Path gameDirA = tempDirectory.resolve("game-a");
            CompletableFuture<InstalledVersion> first = CompletableFuture.supplyAsync(() -> {
                try {
                    return installer.install(
                            "1.21.5",
                            "instance-a",
                            gameDirA,
                            VersionManifestService.DEFAULT_MANIFEST_URI,
                            gameDirA.resolve("cache/version_manifest_v2.json"),
                            snapshotA,
                            DownloadListener.NONE,
                            new DownloadCancellationToken()
                    );
                } catch (Exception e) {
                    throw new CompletionException(e);
                }
            });

            InstalledVersion installedA;
            try {
                assertTrue(aManifestArrived.await(5, TimeUnit.SECONDS));
                provider.replaceSources(List.of(
                        new MirrorDownloadSource(server.base() + "/b")));
                releaseAManifest.countDown();
                installedA = first.get(10, TimeUnit.SECONDS);
            } finally {
                releaseAManifest.countDown();
                first.cancel(true);
            }

            List<String> requestsAfterA = server.requests();
            assertEquals(expectedPaths("/a", fixture), Set.copyOf(requestsAfterA));
            assertArrayEquals(fixture.client(), Files.readAllBytes(installedA.clientJar()));
            assertArrayEquals(fixture.library(), Files.readAllBytes(
                    gameDirA.resolve("libraries/com/example/lib/1.0/lib-1.0.jar")));
            for (byte[] asset : fixture.assets()) {
                String hash = sha1(asset);
                assertArrayEquals(asset, Files.readAllBytes(gameDirA.resolve(
                        "assets/objects/" + hash.substring(0, 2) + "/" + hash)));
            }

            DownloadTaskSnapshot snapshotB = DownloadTaskSnapshot.of(
                    DownloadPolicy.defaults().withConcurrency(4), provider.snapshot(), 0);
            Path gameDirB = tempDirectory.resolve("game-b");
            InstalledVersion installedB = installer.install(
                    "1.21.5",
                    "instance-b",
                    gameDirB,
                    VersionManifestService.DEFAULT_MANIFEST_URI,
                    gameDirB.resolve("cache/version_manifest_v2.json"),
                    snapshotB,
                    DownloadListener.NONE,
                    new DownloadCancellationToken()
            );

            List<String> allRequestsAfterB = server.requests();
            List<String> requestsAfterB = allRequestsAfterB.subList(
                    requestsAfterA.size(), allRequestsAfterB.size());
            assertEquals(expectedPaths("/b", fixture), Set.copyOf(requestsAfterB));
            assertTrue(requestsAfterB.stream().allMatch(path -> path.startsWith("/b/")));
            assertArrayEquals(fixture.client(), Files.readAllBytes(installedB.clientJar()));

            Path gameDirC = tempDirectory.resolve("game-c");
            InstalledVersion installedC = installer.install(
                    "1.21.5",
                    "instance-c",
                    gameDirC,
                    VersionManifestService.DEFAULT_MANIFEST_URI,
                    gameDirC.resolve("cache/version_manifest_v2.json"),
                    DownloadListener.NONE
            );

            List<String> allRequestsAfterC = server.requests();
            List<String> requestsAfterC = allRequestsAfterC.subList(
                    allRequestsAfterB.size(), allRequestsAfterC.size());
            assertEquals(expectedPaths("/b", fixture), Set.copyOf(requestsAfterC));
            assertTrue(requestsAfterC.stream().allMatch(path -> path.startsWith("/b/")));
            assertArrayEquals(fixture.client(), Files.readAllBytes(installedC.clientJar()));
        }
    }

    @Test
    void legacyEntryCapturesConcurrencyAtInstallStart() throws Exception {
        Fixture fixture = fixture(12);
        AssetGate oldGate = new AssetGate();
        AssetGate newGate = new AssetGate();
        try (TestServer server = new TestServer()) {
            serveLegacyFixture(server, "/old", fixture, oldGate);
            serveLegacyFixture(server, "/new", fixture, newGate);
            server.start();

            DownloadSourceProvider provider = DownloadSourceProvider.ofSources(List.of(
                    new MirrorDownloadSource(server.base() + "/old")));
            VersionInstaller installer = installer(provider);
            installer.setDownloadConcurrency(2);
            AtomicBoolean newConcurrencyApplied = new AtomicBoolean();

            Path oldGameDirectory = tempDirectory.resolve("game-old");
            CompletableFuture<InstalledVersion> oldInstall = CompletableFuture.supplyAsync(() -> {
                try {
                    return installer.install(
                            "1.21.5",
                            "instance-old",
                            oldGameDirectory,
                            VersionManifestService.DEFAULT_MANIFEST_URI,
                            oldGameDirectory.resolve("cache/version_manifest_v2.json"),
                            changeConcurrencyOnAssetsStage(
                                    installer, 8, newConcurrencyApplied)
                    );
                } catch (Exception e) {
                    throw new CompletionException(e);
                }
            });

            CompletableFuture<InstalledVersion> newInstall = null;
            try {
                try {
                    assertTrue(awaitOrFail(oldGate.twoArrived, oldInstall,
                            5, TimeUnit.SECONDS), () -> "requests=" + server.requests()
                            + ", maxActive=" + oldGate.maxActive.get()
                            + ", done=" + oldInstall.isDone());
                    assertFalse(oldGate.thirdArrived.await(300, TimeUnit.MILLISECONDS));
                } finally {
                    oldGate.release();
                }
                InstalledVersion installedOld = oldInstall.get(10, TimeUnit.SECONDS);
                assertEquals(2, oldGate.maxActive.get());
                assertTrue(newConcurrencyApplied.get());
                assertArrayEquals(fixture.client(),
                        Files.readAllBytes(installedOld.clientJar()));

                provider.replaceSources(List.of(
                        new MirrorDownloadSource(server.base() + "/new")));
                Path newGameDirectory = tempDirectory.resolve("game-new");
                newInstall = CompletableFuture.supplyAsync(() -> {
                    try {
                        return installer.install(
                                "1.21.5",
                                "instance-new",
                                newGameDirectory,
                                VersionManifestService.DEFAULT_MANIFEST_URI,
                                newGameDirectory.resolve("cache/version_manifest_v2.json"),
                                DownloadListener.NONE
                        );
                    } catch (Exception e) {
                        throw new CompletionException(e);
                    }
                });

                try {
                    assertTrue(awaitOrFail(newGate.eightArrived, newInstall,
                            5, TimeUnit.SECONDS), () -> "requests=" + server.requests());
                    assertEquals(8, newGate.maxActive.get());
                } finally {
                    newGate.release();
                }
                InstalledVersion installedNew = newInstall.get(10, TimeUnit.SECONDS);
                assertEquals(8, newGate.maxActive.get());
                assertArrayEquals(fixture.client(),
                        Files.readAllBytes(installedNew.clientJar()));
            } finally {
                oldGate.release();
                newGate.release();
                oldInstall.cancel(true);
                if (newInstall != null) {
                    newInstall.cancel(true);
                }
            }
        }
    }

    @Test
    void explicitSnapshotConcurrencyOverridesSharedField() throws Exception {
        Fixture fixture = fixture(12);
        AssetGate twoGate = new AssetGate();
        AssetGate eightGate = new AssetGate();
        try (TestServer server = new TestServer()) {
            serveLegacyFixture(server, "/snap2", fixture, twoGate);
            serveLegacyFixture(server, "/snap8", fixture, eightGate);
            server.start();

            DownloadSourceProvider provider = DownloadSourceProvider.ofSources(List.of(
                    new MirrorDownloadSource(server.base() + "/snap2")));
            VersionInstaller installer = installer(provider);
            installer.setDownloadConcurrency(6);
            AtomicBoolean sharedConcurrencyChanged = new AtomicBoolean();

            DownloadTaskSnapshot snapshot2 = DownloadTaskSnapshot.of(
                    DownloadPolicy.defaults().withConcurrency(2), provider.snapshot(), 0);
            Path gameDirectory2 = tempDirectory.resolve("game-snap2");
            CompletableFuture<InstalledVersion> first = CompletableFuture.supplyAsync(() -> {
                try {
                    return installer.install(
                            "1.21.5",
                            "instance-snap2",
                            gameDirectory2,
                            VersionManifestService.DEFAULT_MANIFEST_URI,
                            gameDirectory2.resolve("cache/version_manifest_v2.json"),
                            snapshot2,
                            changeConcurrencyOnAssetsStage(
                                    installer, 1, sharedConcurrencyChanged),
                            new DownloadCancellationToken()
                    );
                } catch (Exception e) {
                    throw new CompletionException(e);
                }
            });

            try {
                try {
                    assertTrue(awaitOrFail(twoGate.twoArrived, first,
                            5, TimeUnit.SECONDS), () -> "requests=" + server.requests()
                            + ", maxActive=" + twoGate.maxActive.get());
                    assertFalse(twoGate.thirdArrived.await(300, TimeUnit.MILLISECONDS));
                } finally {
                    twoGate.release();
                }
                InstalledVersion installed2 = first.get(10, TimeUnit.SECONDS);
                assertEquals(2, twoGate.maxActive.get());
                assertTrue(sharedConcurrencyChanged.get());
                assertArrayEquals(fixture.client(),
                        Files.readAllBytes(installed2.clientJar()));
            } finally {
                twoGate.release();
                first.cancel(true);
            }

            provider.replaceSources(List.of(
                    new MirrorDownloadSource(server.base() + "/snap8")));
            DownloadTaskSnapshot snapshot8 = DownloadTaskSnapshot.of(
                    DownloadPolicy.defaults().withConcurrency(8), provider.snapshot(), 0);
            Path gameDirectory8 = tempDirectory.resolve("game-snap8");
            CompletableFuture<InstalledVersion> second = CompletableFuture.supplyAsync(() -> {
                try {
                    return installer.install(
                            "1.21.5",
                            "instance-snap8",
                            gameDirectory8,
                            VersionManifestService.DEFAULT_MANIFEST_URI,
                            gameDirectory8.resolve("cache/version_manifest_v2.json"),
                            snapshot8,
                            DownloadListener.NONE,
                            new DownloadCancellationToken()
                    );
                } catch (Exception e) {
                    throw new CompletionException(e);
                }
            });

            try {
                try {
                    assertTrue(awaitOrFail(eightGate.eightArrived, second,
                            5, TimeUnit.SECONDS), () -> "requests=" + server.requests()
                            + ", maxActive=" + eightGate.maxActive.get());
                    assertEquals(8, eightGate.maxActive.get());
                } finally {
                    eightGate.release();
                }
                InstalledVersion installed8 = second.get(10, TimeUnit.SECONDS);
                assertEquals(8, eightGate.maxActive.get());
                assertArrayEquals(fixture.client(),
                        Files.readAllBytes(installed8.clientJar()));
            } finally {
                eightGate.release();
                second.cancel(true);
            }
        }
    }

    private static boolean awaitOrFail(CountDownLatch latch, CompletableFuture<?> future,
                                       long timeout, TimeUnit unit) throws Exception {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (!latch.await(100, TimeUnit.MILLISECONDS)) {
            if (future.isDone()) {
                future.get(0, TimeUnit.SECONDS);
            }
            if (System.nanoTime() >= deadline) {
                return false;
            }
        }
        return true;
    }

    private static DownloadListener changeConcurrencyOnAssetsStage(
            VersionInstaller installer, int concurrency, AtomicBoolean changed) {
        return new DownloadListener() {
            @Override
            public void onProgress(DownloadListener.DownloadProgress progress) {
            }

            @Override
            public void onStage(String stage) {
                if ("version.downloadAssets".equals(stage)
                        && changed.compareAndSet(false, true)) {
                    installer.setDownloadConcurrency(concurrency);
                }
            }
        };
    }

    @Test
    void explicitSnapshotRepairsExistingLocalInstance() throws Exception {
        Fixture fixture = fixture();
        String localVersionJson = """
                {
                  "id": "local-version",
                  "mainClass": "local.Main",
                  "downloads": {
                    "client": {
                      "sha1": "%s",
                      "size": %d,
                      "url": "https://piston-data.mojang.com/test.jar"
                    }
                  },
                  "libraries": [{
                    "name": "com.example:lib:1.0",
                    "downloads": {
                      "artifact": {
                        "path": "com/example/lib/1.0/lib-1.0.jar",
                        "sha1": "%s",
                        "size": %d,
                        "url": "https://libraries.minecraft.net/com/example/lib/1.0/lib-1.0.jar"
                      }
                    }
                  }]
                }
                """.formatted(
                sha1(fixture.client()), fixture.client().length,
                sha1(fixture.library()), fixture.library().length
        );
        Path gameDirectory = tempDirectory.resolve("game-repair");
        Path versionDirectory = gameDirectory.resolve("versions/local-version");
        Files.createDirectories(versionDirectory);
        Path versionFile = versionDirectory.resolve("local-version.json");
        Files.writeString(versionFile, localVersionJson, StandardCharsets.UTF_8);

        try (TestServer server = new TestServer()) {
            server.serve("/repair" + CLIENT_PATH, fixture.client());
            server.serve("/repair" + LIBRARY_PATH, fixture.library());
            server.start();

            DownloadSourceProvider defaultProvider = DownloadSourceProvider.ofSources(List.of(
                    new MirrorDownloadSource(server.base() + "/wrong")));
            DownloadSourceSnapshot repairSources = DownloadSourceSnapshot.of(
                    DownloadSourceMode.OFFICIAL,
                    "",
                    List.of(new MirrorDownloadSource(server.base() + "/repair"))
            );
            DownloadTaskSnapshot snapshot = DownloadTaskSnapshot.of(
                    DownloadPolicy.defaults(), repairSources, 0);
            VersionInstaller installer = installer(defaultProvider);

            InstalledVersion installed = installer.install(
                    "local-version",
                    "local-version",
                    gameDirectory,
                    URI.create("http://127.0.0.1:1/unused"),
                    gameDirectory.resolve("cache/version_manifest_v2.json"),
                    snapshot,
                    DownloadListener.NONE,
                    new DownloadCancellationToken()
            );

            assertArrayEquals(fixture.client(), Files.readAllBytes(installed.clientJar()));
            assertArrayEquals(fixture.library(), Files.readAllBytes(
                    gameDirectory.resolve("libraries/com/example/lib/1.0/lib-1.0.jar")));
            assertEquals(localVersionJson, Files.readString(versionFile));
            assertEquals(
                    Set.of("/repair" + CLIENT_PATH, "/repair" + LIBRARY_PATH),
                    Set.copyOf(server.requests())
            );
        }
    }

    @Test
    void missingParentVersionFailsAndCleansStaging() throws Exception {
        String orphanJson = """
                {
                  "id": "orphan",
                  "inheritsFrom": "missing-parent",
                  "mainClass": "orphan.Main"
                }
                """;
        Path gameDirectory = tempDirectory.resolve("game-missing-parent");
        VersionInstaller installer = new VersionInstaller();

        assertThrows(IOException.class, () -> installer.installProfile(
                "orphan-instance",
                gameDirectory,
                orphanJson,
                DownloadTaskSnapshot.defaults(),
                DownloadListener.NONE,
                new DownloadCancellationToken(),
                null
        ));

        Path versionsDirectory = gameDirectory.resolve("versions");
        assertFalse(Files.exists(versionsDirectory.resolve("orphan-instance")));
        if (Files.isDirectory(versionsDirectory)) {
            try (var entries = Files.list(versionsDirectory)) {
                assertTrue(entries.noneMatch(path -> path.getFileName().toString()
                        .startsWith(".caml-version-install-")));
            }
        }
    }

    @Test
    void explicitInstallProfileUsesChosenSnapshotSource() throws Exception {
        Fixture fixture = fixture();
        String profileJson = new String(fixture.versionJson(), StandardCharsets.UTF_8);
        try (TestServer server = new TestServer()) {
            serveFixture(server, "/chosen", fixture);
            serveFixture(server, "/wrong", fixture);
            server.start();

            DownloadSourceProvider provider = DownloadSourceProvider.ofSources(List.of(
                    new MirrorDownloadSource(server.base() + "/wrong")));
            DownloadSourceSnapshot chosenSources = DownloadSourceSnapshot.of(
                    DownloadSourceMode.OFFICIAL,
                    "",
                    List.of(new MirrorDownloadSource(server.base() + "/chosen"))
            );
            DownloadTaskSnapshot snapshot = DownloadTaskSnapshot.of(
                    DownloadPolicy.defaults().withConcurrency(4), chosenSources, 0);
            VersionInstaller installer = installer(provider);

            Path gameDirectory = tempDirectory.resolve("game-profile");
            InstalledVersion installed = installer.installProfile(
                    "profile-instance",
                    gameDirectory,
                    profileJson,
                    snapshot,
                    DownloadListener.NONE,
                    new DownloadCancellationToken(),
                    null
            );

            assertEquals("profile-instance", installed.id());
            assertTrue(Files.isRegularFile(installed.versionJson()));
            assertEquals(profileJson, Files.readString(installed.versionJson()));
            assertEquals(
                    gameDirectory.resolve("versions/profile-instance/profile-instance.json")
                            .toAbsolutePath().normalize(),
                    installed.versionJson().toAbsolutePath().normalize());
            assertArrayEquals(fixture.client(), Files.readAllBytes(installed.clientJar()));
            assertArrayEquals(fixture.library(), Files.readAllBytes(
                    gameDirectory.resolve("libraries/com/example/lib/1.0/lib-1.0.jar")));
            for (byte[] asset : fixture.assets()) {
                String hash = sha1(asset);
                assertArrayEquals(asset, Files.readAllBytes(gameDirectory.resolve(
                        "assets/objects/" + hash.substring(0, 2) + "/" + hash)));
            }
            assertEquals(expectedProfilePaths("/chosen", fixture),
                    Set.copyOf(server.requests()));
            assertTrue(server.requests().stream()
                    .noneMatch(path -> path.startsWith("/wrong/")));
        }
    }

    @Test
    void explicitInstallProfileIntoUsesChosenSnapshotAndRollsBackOuterTransaction()
            throws Exception {
        Fixture fixture = fixture();
        String profileJson = new String(fixture.versionJson(), StandardCharsets.UTF_8);
        try (TestServer server = new TestServer()) {
            serveFixture(server, "/chosen", fixture);
            serveFixture(server, "/wrong", fixture);
            server.start();

            DownloadSourceProvider provider = DownloadSourceProvider.ofSources(List.of(
                    new MirrorDownloadSource(server.base() + "/wrong")));
            DownloadSourceSnapshot chosenSources = DownloadSourceSnapshot.of(
                    DownloadSourceMode.OFFICIAL,
                    "",
                    List.of(new MirrorDownloadSource(server.base() + "/chosen"))
            );
            DownloadTaskSnapshot snapshot = DownloadTaskSnapshot.of(
                    DownloadPolicy.defaults().withConcurrency(4), chosenSources, 0);
            VersionInstaller installer = installer(provider);

            Path gameDirectory = tempDirectory.resolve("game-profile-into");
            Path librariesRoot = gameDirectory.resolve("libraries");
            Path libraryFile = librariesRoot.resolve("com/example/lib/1.0/lib-1.0.jar");
            Files.createDirectories(libraryFile.getParent());
            Files.writeString(libraryFile, "old-library", StandardCharsets.UTF_8);
            String instanceId = "profile-into-instance";

            AtomicReference<Path> stagingDirectory = new AtomicReference<>();
            InstallationCoordinator.withInstallLocks(gameDirectory, instanceId, transaction -> {
                try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                        gameDirectory, instanceId)) {
                    stagingDirectory.set(stage.directory());
                    InstalledVersion installed = installer.installProfileInto(
                            instanceId,
                            gameDirectory,
                            stage.directory(),
                            profileJson,
                            snapshot,
                            DownloadListener.NONE,
                            new DownloadCancellationToken(),
                            transaction
                    );

                    assertSame(transaction, SharedLibraryTransaction.current(librariesRoot));
                    assertFalse(transaction.holdsWriteLock());
                    assertEquals("old-library", Files.readString(libraryFile, StandardCharsets.UTF_8));
                    assertTrue(Files.isRegularFile(
                            stage.directory().resolve(instanceId + ".json")));
                    assertFalse(stage.isCommitted());
                    assertFalse(Files.exists(gameDirectory.resolve("versions/" + instanceId)));
                    assertEquals("profile-into-instance", installed.id());

                    transaction.materialize();

                    assertArrayEquals(fixture.library(), Files.readAllBytes(libraryFile));
                    assertTrue(transaction.holdsWriteLock());
                }
                return null;
            });

            Path staged = stagingDirectory.get();
            assertTrue(staged != null);
            assertFalse(Files.exists(staged));
            assertEquals("old-library", Files.readString(libraryFile, StandardCharsets.UTF_8));
            assertFalse(Files.exists(gameDirectory.resolve("versions/" + instanceId)));
            assertNull(SharedLibraryTransaction.current(librariesRoot));
            assertEquals(expectedProfilePaths("/chosen", fixture),
                    Set.copyOf(server.requests()));
            assertTrue(server.requests().stream()
                    .noneMatch(path -> path.startsWith("/wrong/")));
        }
    }

    @Test
    void legacyEntryKeepsSeparatelyInjectedSources() throws Exception {
        Fixture fixture = fixture();
        try (TestServer server = new TestServer()) {
            server.serve("/m" + MANIFEST_PATH, fixture.manifest());
            server.serve("/m/version.json", fixture.versionJson());
            server.serve("/p" + CLIENT_PATH, fixture.client());
            server.serve("/p" + LIBRARY_PATH, fixture.library());
            server.serve("/p" + ASSET_INDEX_PATH, fixture.assetIndex());
            server.servePrefix("/s/assets/", exchange -> respondAsset(exchange, fixture));
            server.start();

            DownloadSourceProvider manifestProvider = DownloadSourceProvider.ofSources(List.of(
                    new MirrorDownloadSource(server.base() + "/m")));
            DownloadSourceProvider plannerProvider = DownloadSourceProvider.ofSources(List.of(
                    new MirrorDownloadSource(server.base() + "/p")));
            DownloadSourceProvider assetProvider = DownloadSourceProvider.ofSources(List.of(
                    new MirrorDownloadSource(server.base() + "/s")));
            VersionInstaller installer = installer(
                    manifestProvider, plannerProvider, assetProvider);

            Path gameDirectory = tempDirectory.resolve("game-separate");
            installer.install(
                    "1.21.5",
                    "instance-separate",
                    gameDirectory,
                    VersionManifestService.DEFAULT_MANIFEST_URI,
                    gameDirectory.resolve("cache/version_manifest_v2.json"),
                    DownloadListener.NONE
            );

            Set<String> expected = new LinkedHashSet<>();
            expected.add("/m" + MANIFEST_PATH);
            expected.add("/m/version.json");
            expected.add("/p" + CLIENT_PATH);
            expected.add("/p" + LIBRARY_PATH);
            expected.add("/p" + ASSET_INDEX_PATH);
            for (String hash : fixture.assetHashes()) {
                expected.add("/s/assets/" + hash.substring(0, 2) + "/" + hash);
            }
            assertEquals(expected, Set.copyOf(server.requests()));
        }
    }

    @Test
    void legacyEntryFreezesSharedSourceAcrossManifestJsonAndDownloads() throws Exception {
        Fixture fixture = fixture();
        CountDownLatch manifestArrived = new CountDownLatch(1);
        CountDownLatch releaseManifest = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serve("/a" + MANIFEST_PATH, exchange -> {
                manifestArrived.countDown();
                try {
                    if (!releaseManifest.await(5, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting to release A manifest");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted", e);
                }
                respond(exchange, fixture.manifest());
            });
            serveVersionAndNonAssetFiles(server, "/a", fixture);
            server.servePrefix("/a/assets/", exchange -> respondAsset(exchange, fixture));
            serveFixture(server, "/b", fixture);
            server.start();

            DownloadSourceProvider provider = DownloadSourceProvider.ofSources(List.of(
                    new MirrorDownloadSource(server.base() + "/a")));
            VersionInstaller installer = installer(provider);
            Path gameDirectory = tempDirectory.resolve("game-legacy-shared-source");
            Path cacheFile = gameDirectory.resolve("cache/version_manifest_v2.json");
            ExecutorService caller = Executors.newSingleThreadExecutor();
            Future<InstalledVersion> future = caller.submit(() -> installer.install(
                    "1.21.5",
                    "instance-legacy-shared-source",
                    gameDirectory,
                    VersionManifestService.DEFAULT_MANIFEST_URI,
                    cacheFile,
                    DownloadListener.NONE
            ));
            try {
                assertTrue(manifestArrived.await(5, TimeUnit.SECONDS),
                        "旧入口未到达来源 A 的版本清单请求");
                provider.replaceSources(List.of(
                        new MirrorDownloadSource(server.base() + "/b")));
                releaseManifest.countDown();
                InstalledVersion installed = future.get(15, TimeUnit.SECONDS);
                assertArrayEquals(fixture.client(), Files.readAllBytes(installed.clientJar()));
            } finally {
                releaseManifest.countDown();
                caller.shutdownNow();
            }

            assertEquals(expectedPaths("/a", fixture), Set.copyOf(server.requests()));
            assertTrue(server.requests().stream().noneMatch(path -> path.startsWith("/b/")));
            assertTrue(Files.isRegularFile(cacheFile),
                    "旧入口应继续写入调用方指定的精确清单缓存路径");
        }
    }

    private static VersionInstaller installer(DownloadSourceProvider provider) {
        return installer(provider, provider, provider);
    }

    private static VersionInstaller installer(
            DownloadSourceProvider manifestProvider,
            DownloadSourceProvider plannerProvider,
            DownloadSourceProvider assetProvider) {
        return new VersionInstaller(
                new MetadataService(),
                new VersionManifestService(manifestProvider),
                new DownloadPlanner(plannerProvider),
                new AssetDownloadPlanner(assetProvider),
                new FileDownloader()
        );
    }

    private static void serveFixture(TestServer server, String prefix, Fixture fixture) {
        server.serve(prefix + MANIFEST_PATH, fixture.manifest());
        serveVersionAndNonAssetFiles(server, prefix, fixture);
        server.servePrefix(prefix + "/assets/", exchange -> respondAsset(exchange, fixture));
    }

    private static void serveLegacyFixture(
            TestServer server, String prefix, Fixture fixture, AssetGate gate) {
        server.serve(prefix + MANIFEST_PATH, fixture.manifest());
        serveVersionAndNonAssetFiles(server, prefix, fixture);
        server.servePrefix(prefix + "/assets/", exchange -> {
            byte[] content = findAsset(fixture, exchange.getRequestURI().getPath());
            if (content == null) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            gate.handle(exchange, content);
        });
    }

    private static void serveVersionAndNonAssetFiles(
            TestServer server, String prefix, Fixture fixture) {
        server.serve(prefix + "/version.json", fixture.versionJson());
        server.serve(prefix + CLIENT_PATH, fixture.client());
        server.serve(prefix + LIBRARY_PATH, fixture.library());
        server.serve(prefix + ASSET_INDEX_PATH, fixture.assetIndex());
    }

    private static Set<String> expectedPaths(String prefix, Fixture fixture) {
        Set<String> paths = new LinkedHashSet<>();
        paths.add(prefix + MANIFEST_PATH);
        paths.add(prefix + "/version.json");
        paths.add(prefix + CLIENT_PATH);
        paths.add(prefix + LIBRARY_PATH);
        paths.add(prefix + ASSET_INDEX_PATH);
        for (String hash : fixture.assetHashes()) {
            paths.add(prefix + "/assets/" + hash.substring(0, 2) + "/" + hash);
        }
        return paths;
    }

    private static Set<String> expectedProfilePaths(String prefix, Fixture fixture) {
        Set<String> paths = new LinkedHashSet<>();
        paths.add(prefix + CLIENT_PATH);
        paths.add(prefix + LIBRARY_PATH);
        paths.add(prefix + ASSET_INDEX_PATH);
        for (String hash : fixture.assetHashes()) {
            paths.add(prefix + "/assets/" + hash.substring(0, 2) + "/" + hash);
        }
        return paths;
    }

    private static void respondAsset(HttpExchange exchange, Fixture fixture)
            throws IOException {
        byte[] content = findAsset(fixture, exchange.getRequestURI().getPath());
        if (content == null) {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
            return;
        }
        respond(exchange, content);
    }

    private static byte[] findAsset(Fixture fixture, String path) {
        String hash = path.substring(path.lastIndexOf('/') + 1);
        for (byte[] asset : fixture.assets()) {
            if (sha1(asset).equals(hash)) {
                return asset;
            }
        }
        return null;
    }

    private static void respond(HttpExchange exchange, byte[] body) throws IOException {
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    private static String sha1(byte[] content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            return HexFormat.of().formatHex(digest.digest(content));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Fixture fixture() {
        return fixture(4);
    }

    private static Fixture fixture(int assetCount) {
        byte[] client = "client".getBytes(StandardCharsets.UTF_8);
        byte[] library = "library".getBytes(StandardCharsets.UTF_8);
        List<byte[]> assets = new ArrayList<>();
        for (int index = 1; index <= assetCount; index++) {
            assets.add(("asset-" + index).getBytes(StandardCharsets.UTF_8));
        }
        StringBuilder objects = new StringBuilder();
        for (int index = 0; index < assets.size(); index++) {
            if (index > 0) {
                objects.append(',');
            }
            byte[] asset = assets.get(index);
            objects.append("""
                    "test/%d": {"hash": "%s", "size": %d}
                    """.formatted(index + 1, sha1(asset), asset.length));
        }
        String assetIndexJson = "{\"objects\": {" + objects + "}}";
        byte[] assetIndex = assetIndexJson.getBytes(StandardCharsets.UTF_8);
        String versionJson = """
                {
                  "id": "1.21.5",
                  "type": "release",
                  "mainClass": "net.minecraft.client.main.Main",
                  "downloads": {
                    "client": {
                      "sha1": "%s",
                      "size": %d,
                      "url": "https://piston-data.mojang.com/test.jar"
                    }
                  },
                  "assetIndex": {
                    "id": "5",
                    "sha1": "%s",
                    "size": %d,
                    "totalSize": %d,
                    "url": "https://piston-meta.mojang.com/assets.json"
                  },
                  "libraries": [{
                    "name": "com.example:lib:1.0",
                    "downloads": {
                      "artifact": {
                        "path": "com/example/lib/1.0/lib-1.0.jar",
                        "sha1": "%s",
                        "size": %d,
                        "url": "https://libraries.minecraft.net/com/example/lib/1.0/lib-1.0.jar"
                      }
                    }
                  }]
                }
                """.formatted(
                sha1(client), client.length,
                sha1(assetIndex), assetIndex.length, assetIndex.length,
                sha1(library), library.length
        );
        byte[] versionBytes = versionJson.getBytes(StandardCharsets.UTF_8);
        String manifestJson = """
                {
                  "latest": {"release": "1.21.5", "snapshot": "1.21.5"},
                  "versions": [{
                    "id": "1.21.5",
                    "type": "release",
                    "url": "https://piston-meta.mojang.com/version.json",
                    "time": "2026-01-01T00:00:00+00:00",
                    "releaseTime": "2026-01-01T00:00:00+00:00",
                    "sha1": "%s"
                  }]
                }
                """.formatted(sha1(versionBytes));
        return new Fixture(
                client,
                library,
                assets,
                assetIndex,
                versionBytes,
                manifestJson.getBytes(StandardCharsets.UTF_8)
        );
    }

    private record Fixture(
            byte[] client,
            byte[] library,
            List<byte[]> assets,
            byte[] assetIndex,
            byte[] versionJson,
            byte[] manifest
    ) {
        private List<String> assetHashes() {
            return assets.stream().map(VersionInstallSnapshotTest::sha1).toList();
        }
    }

    private static final class AssetGate {
        private final CountDownLatch twoArrived = new CountDownLatch(1);
        private final CountDownLatch thirdArrived = new CountDownLatch(1);
        private final CountDownLatch eightArrived = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicInteger active = new AtomicInteger();
        private final AtomicInteger maxActive = new AtomicInteger();

        private void handle(HttpExchange exchange, byte[] body) throws IOException {
            int current = active.incrementAndGet();
            maxActive.accumulateAndGet(current, Math::max);
            if (current >= 2) {
                twoArrived.countDown();
            }
            if (current >= 3) {
                thirdArrived.countDown();
            }
            if (current >= 8) {
                eightArrived.countDown();
            }
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new IOException("timed out waiting to release asset responses");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            } finally {
                active.decrementAndGet();
            }
            respond(exchange, body);
        }

        private void release() {
            release.countDown();
        }
    }

    @FunctionalInterface
    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private static final class TestServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "version-install-snapshot-http");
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

        private void servePrefix(String prefix, Handler handler) {
            serve(prefix, handler);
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
