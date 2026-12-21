package org.chs.camlauncher.backend.api;

import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.instance.content.InstanceDetails;
import org.chs.camlauncher.backend.instance.content.InstanceMod;
import org.chs.camlauncher.backend.instance.content.InstanceModUpdate;
import org.chs.camlauncher.backend.instance.layout.GameDataLayout;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstanceModUpdateTest {
    @TempDir
    Path root;

    @Test
    void replacesModAndKeepsDisabledState() throws Exception {
        byte[] content = "new-mod".getBytes(StandardCharsets.UTF_8);
        HttpServer server = server(content);

        try {
            Path game = root.resolve("game");
            Path mods = game.resolve("versions").resolve("1.21.4").resolve("mods");
            Files.createDirectories(mods);
            Files.writeString(mods.resolve("old.jar"), "old-mod");
            CAMLBackend backend = new CAMLBackend(new BackendConfig(root.resolve("data"), game));
            try (backend) {
                backend.instances().setModDisabled(game, "1.21.4", "old.jar", true);
                ModFile latest = latestFile(server, "new.jar", content);

                backend.instances().updateInstanceMod(
                        game, "1.21.4", "old.jar", latest, DownloadListener.NONE);

                assertFalse(Files.exists(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("old.jar.disabled")));
                assertTrue(Files.isRegularFile(mods.resolve("new.jar.disabled")));
                assertTrue(new SettingsService(root.resolve("data"))
                        .disabledMods(game, "1.21.4").contains("new.jar"));
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void restoresOldModWhenSettingsWriteFails() throws Exception {
        byte[] content = "new-mod".getBytes(StandardCharsets.UTF_8);
        HttpServer server = server(content);

        try {
            Path game = root.resolve("game");
            Path mods = game.resolve("versions").resolve("1.21.4").resolve("mods");
            Files.createDirectories(mods);
            Files.writeString(mods.resolve("old.jar"), "old-mod");
            Path data = root.resolve("data");
            Files.createDirectories(data.resolve("settings.properties"));
            CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game));
            try (backend) {
                ModFile latest = latestFile(server, "new.jar", content);

                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "1.21.4", "old.jar", latest, DownloadListener.NONE));

                assertEquals("old-mod", Files.readString(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar.disabled")));
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void restoresSameNamedModWhenSettingsWriteFails() throws Exception {
        byte[] content = "new-mod".getBytes(StandardCharsets.UTF_8);
        HttpServer server = server(content);

        try {
            Path game = root.resolve("game");
            Path mods = game.resolve("versions").resolve("1.21.4").resolve("mods");
            Files.createDirectories(mods);
            Files.writeString(mods.resolve("same.jar"), "old-mod");
            Path data = root.resolve("data");
            Files.createDirectories(data.resolve("settings.properties"));
            CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game));
            try (backend) {
                ModFile latest = latestFile(server, "same.jar", content);

                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "1.21.4", "same.jar", latest, DownloadListener.NONE));

                assertEquals("old-mod", Files.readString(mods.resolve("same.jar")));
                assertFalse(Files.exists(mods.resolve("same.jar.disabled")));
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void explicitNoneUpdatesRootModsWhenConfiguredIsolationIsFull() throws Exception {
        byte[] content = "new-mod".getBytes(StandardCharsets.UTF_8);
        HttpServer server = server(content);

        try {
            Path game = root.resolve("game-none");
            Path rootMods = Files.createDirectories(game.resolve("mods"));
            Path versionMods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            Files.writeString(rootMods.resolve("old.jar"), "root-old");
            Files.writeString(versionMods.resolve("old.jar"), "version-old");
            Path data = root.resolve("data-none");
            new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.FULL);
            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                ModFile latest = latestFile(server, "new.jar", content);

                var result = backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latest, VersionIsolationMode.NONE,
                        DownloadListener.NONE, new DownloadCancellationToken());

                assertEquals(rootMods.resolve("new.jar"), result.path());
                assertFalse(Files.exists(rootMods.resolve("old.jar")));
                assertEquals("new-mod", Files.readString(rootMods.resolve("new.jar")));
                assertEquals("version-old", Files.readString(versionMods.resolve("old.jar")));
                assertFalse(Files.exists(versionMods.resolve("new.jar")));
                assertEquals(List.of("new.jar"), entryNames(rootMods));
                assertEquals(List.of("old.jar"), entryNames(versionMods));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void explicitFullUpdatesVersionModsWhenConfiguredIsolationIsNone() throws Exception {
        byte[] content = "new-mod".getBytes(StandardCharsets.UTF_8);
        HttpServer server = server(content);

        try {
            Path game = root.resolve("game-full");
            Path rootMods = Files.createDirectories(game.resolve("mods"));
            Path versionMods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            Files.writeString(rootMods.resolve("old.jar"), "root-old");
            Files.writeString(versionMods.resolve("old.jar"), "version-old");
            Path data = root.resolve("data-full");
            new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);
            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                ModFile latest = latestFile(server, "new.jar", content);

                var result = backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latest, VersionIsolationMode.FULL,
                        DownloadListener.NONE, new DownloadCancellationToken());

                assertEquals(versionMods.resolve("new.jar"), result.path());
                assertFalse(Files.exists(versionMods.resolve("old.jar")));
                assertEquals("new-mod", Files.readString(versionMods.resolve("new.jar")));
                assertEquals("root-old", Files.readString(rootMods.resolve("old.jar")));
                assertFalse(Files.exists(rootMods.resolve("new.jar")));
                assertEquals(List.of("old.jar"), entryNames(rootMods));
                assertEquals(List.of("new.jar"), entryNames(versionMods));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void modpackMarkerForcesFullWhenExplicitIsolationIsNone() throws Exception {
        byte[] content = "new-mod".getBytes(StandardCharsets.UTF_8);
        HttpServer server = server(content);

        try {
            Path game = root.resolve("game-modpack");
            Path versionDirectory = Files.createDirectories(
                    game.resolve("versions").resolve("A"));
            Files.writeString(versionDirectory.resolve(GameDataLayout.MODPACK_MARKER_FILE), "{}");
            Path rootMods = Files.createDirectories(game.resolve("mods"));
            Path versionMods = Files.createDirectories(versionDirectory.resolve("mods"));
            Files.writeString(rootMods.resolve("old.jar"), "root-old");
            Files.writeString(versionMods.resolve("old.jar"), "version-old");
            Path data = root.resolve("data-modpack");
            new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);
            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                ModFile latest = latestFile(server, "new.jar", content);

                var result = backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latest, VersionIsolationMode.NONE,
                        DownloadListener.NONE, new DownloadCancellationToken());

                assertEquals(versionMods.resolve("new.jar"), result.path());
                assertFalse(Files.exists(versionMods.resolve("old.jar")));
                assertEquals("new-mod", Files.readString(versionMods.resolve("new.jar")));
                assertEquals("root-old", Files.readString(rootMods.resolve("old.jar")));
                assertFalse(Files.exists(rootMods.resolve("new.jar")));
                assertEquals(List.of("old.jar"), entryNames(rootMods));
                assertEquals(List.of("new.jar"), entryNames(versionMods));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void preCancelledExplicitUpdateMakesNoRequestAndLeavesNoResidue() throws Exception {
        byte[] content = "new-mod".getBytes(StandardCharsets.UTF_8);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);

        try {
            Path game = root.resolve("game-precancel");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            Files.writeString(mods.resolve("old.jar.disabled"), "old-mod");
            Path data = root.resolve("data-precancel");
            new SettingsService(data).setModDisabled(game, "A", "old.jar", true);
            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                ModFile latest = latestFile(server, "new.jar", content);
                DownloadCancellationToken token = new DownloadCancellationToken();
                token.cancel();

                assertThrows(InterruptedException.class, () ->
                        backend.instances().updateInstanceMod(
                                game, "A", "old.jar", latest, VersionIsolationMode.FULL,
                                DownloadListener.NONE, token));

                assertEquals(0, requests.get());
                assertEquals("old-mod", Files.readString(mods.resolve("old.jar.disabled")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar.disabled")));
                assertTrue(new SettingsService(data).disabledMods(game, "A").contains("old.jar"));
                assertEquals(List.of("old.jar.disabled"), entryNames(mods));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void cancelDuringTransferStopsDownloadAndLeavesNoResidue() throws Exception {
        byte[] content = new byte[8192];
        Arrays.fill(content, (byte) 'x');
        byte[] firstHalf = Arrays.copyOfRange(content, 0, content.length / 2);
        byte[] secondHalf = Arrays.copyOfRange(content, content.length / 2, content.length);
        CountDownLatch releaseResponse = new CountDownLatch(1);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/new.jar", exchange -> {
            requests.incrementAndGet();
            try {
                exchange.sendResponseHeaders(200, content.length);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(firstHalf);
                    output.flush();
                    if (!releaseResponse.await(5, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting to release response");
                    }
                    output.write(secondHalf);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException ignored) {
            }
        });
        server.start();
        ExecutorService executor = Executors.newSingleThreadExecutor();

        try {
            Path game = root.resolve("game-transfer-cancel");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            Files.writeString(mods.resolve("old.jar.disabled"), "old-mod");
            Path data = root.resolve("data-transfer-cancel");
            new SettingsService(data).setModDisabled(game, "A", "old.jar", true);
            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                ModFile latest = latestFile(server, "new.jar", content);
                DownloadCancellationToken token = new DownloadCancellationToken();
                CountDownLatch firstProgress = new CountDownLatch(1);
                AtomicInteger maxDownloaded = new AtomicInteger();
                DownloadListener listener = progress -> {
                    maxDownloaded.accumulateAndGet(
                            Math.toIntExact(progress.downloaded()),
                            Math::max
                    );
                    if (progress.downloaded() > 0) {
                        firstProgress.countDown();
                    }
                };
                Future<?> future = executor.submit(() -> {
                    backend.instances().updateInstanceMod(
                            game, "A", "old.jar", latest, VersionIsolationMode.FULL,
                            listener, token);
                    return null;
                });

                assertTrue(firstProgress.await(5, TimeUnit.SECONDS),
                        "未观察到传输中的有效进度");
                token.cancel();
                releaseResponse.countDown();
                ExecutionException failure = assertThrows(ExecutionException.class,
                        () -> future.get(10, TimeUnit.SECONDS));

                assertInstanceOf(InterruptedException.class, failure.getCause());
                assertTrue(
                        maxDownloaded.get() > 0
                                && maxDownloaded.get() <= firstHalf.length,
                        "取消后下载层仍然处理了第二段响应，实际字节数："
                                + maxDownloaded.get()
                );
                assertEquals(1, requests.get());
                assertEquals("old-mod", Files.readString(mods.resolve("old.jar.disabled")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar.disabled")));
                assertTrue(new SettingsService(data).disabledMods(game, "A").contains("old.jar"));
                assertEquals(List.of("old.jar.disabled"), entryNames(mods));
            }
        } finally {
            releaseResponse.countDown();
            executor.shutdownNow();
            server.stop(0);
        }
    }

    @Test
    void cancellingOnFinalProgressPreventsBackupAndCommit() throws Exception {
        byte[] content = "final-progress-mod".getBytes(StandardCharsets.UTF_8);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);

        try {
            Path game = root.resolve("game-final-cancel");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            Files.writeString(mods.resolve("old.jar"), "old-mod");
            Path data = root.resolve("data-final-cancel");
            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                ModFile latest = latestFile(server, "new.jar", content);
                DownloadCancellationToken token = new DownloadCancellationToken();
                AtomicBoolean cancelledAtFinalProgress = new AtomicBoolean();
                AtomicBoolean backupAbsentAtCancel = new AtomicBoolean();
                DownloadListener listener = progress -> {
                    if (progress.downloaded() == content.length
                            && cancelledAtFinalProgress.compareAndSet(false, true)) {
                        backupAbsentAtCancel.set(!stagingBackupExists(mods));
                        token.cancel();
                    }
                };

                assertThrows(InterruptedException.class, () ->
                        backend.instances().updateInstanceMod(
                                game, "A", "old.jar", latest, VersionIsolationMode.FULL,
                                listener, token));

                assertTrue(cancelledAtFinalProgress.get());
                assertTrue(backupAbsentAtCancel.get());
                assertEquals(1, requests.get());
                assertEquals("old-mod", Files.readString(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertEquals(List.of("old.jar"), entryNames(mods));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void updatesSameNamedEnabledModWithExplicitToken() throws Exception {
        byte[] content = "new-mod".getBytes(StandardCharsets.UTF_8);
        HttpServer server = server(content);

        try {
            Path game = root.resolve("game-same-enabled");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            Files.writeString(mods.resolve("same.jar"), "old-mod");
            Path data = root.resolve("data-same-enabled");
            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                ModFile latest = latestFile(server, "same.jar", content);

                var result = backend.instances().updateInstanceMod(
                        game, "A", "same.jar", latest, VersionIsolationMode.FULL,
                        DownloadListener.NONE, new DownloadCancellationToken());

                assertEquals(mods.resolve("same.jar"), result.path());
                assertArrayEquals(content, Files.readAllBytes(mods.resolve("same.jar")));
                assertFalse(Files.exists(mods.resolve("same.jar.disabled")));
                assertTrue(new SettingsService(data).disabledMods(game, "A").isEmpty());
                assertEquals(List.of("same.jar"), entryNames(mods));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void updatesDifferentNamedEnabledModWithExplicitToken() throws Exception {
        byte[] content = "new-mod".getBytes(StandardCharsets.UTF_8);
        HttpServer server = server(content);

        try {
            Path game = root.resolve("game-different-enabled");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            Files.writeString(mods.resolve("old.jar"), "old-mod");
            Path data = root.resolve("data-different-enabled");
            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                ModFile latest = latestFile(server, "new.jar", content);

                var result = backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latest, VersionIsolationMode.FULL,
                        DownloadListener.NONE, new DownloadCancellationToken());

                assertEquals(mods.resolve("new.jar"), result.path());
                assertFalse(Files.exists(mods.resolve("old.jar")));
                assertArrayEquals(content, Files.readAllBytes(mods.resolve("new.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar.disabled")));
                assertTrue(new SettingsService(data).disabledMods(game, "A").isEmpty());
                assertEquals(List.of("new.jar"), entryNames(mods));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void updatesSameNamedDisabledModWithExplicitToken() throws Exception {
        byte[] content = "new-mod".getBytes(StandardCharsets.UTF_8);
        HttpServer server = server(content);

        try {
            Path game = root.resolve("game-same-disabled");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            Files.writeString(mods.resolve("same.jar.disabled"), "old-mod");
            Path data = root.resolve("data-same-disabled");
            new SettingsService(data).setModDisabled(game, "A", "same.jar", true);
            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                ModFile latest = latestFile(server, "same.jar", content);

                var result = backend.instances().updateInstanceMod(
                        game, "A", "same.jar", latest, VersionIsolationMode.FULL,
                        DownloadListener.NONE, new DownloadCancellationToken());

                assertEquals(mods.resolve("same.jar.disabled"), result.path());
                assertFalse(Files.exists(mods.resolve("same.jar")));
                assertArrayEquals(content, Files.readAllBytes(mods.resolve("same.jar.disabled")));
                assertTrue(new SettingsService(data).disabledMods(game, "A").contains("same.jar"));
                assertEquals(List.of("same.jar.disabled"), entryNames(mods));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void wrongHashLeavesOldModAndNoStaging() throws Exception {
        byte[] expectedContent = "good-mod".getBytes(StandardCharsets.UTF_8);
        byte[] servedContent = "evil-mod".getBytes(StandardCharsets.UTF_8);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", servedContent, requests);

        try {
            Path game = root.resolve("game-wrong-hash");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            Files.writeString(mods.resolve("old.jar"), "old-mod");
            Path data = root.resolve("data-wrong-hash");
            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                ModFile latest = latestFile(
                        server, "new.jar", "/new.jar", servedContent,
                        HashVerifier.sha1(expectedContent));

                assertThrows(IOException.class, () ->
                        backend.instances().updateInstanceMod(
                                game, "A", "old.jar", latest, VersionIsolationMode.FULL,
                                DownloadListener.NONE, new DownloadCancellationToken()));

                assertTrue(requests.get() >= 1);
                assertEquals("old-mod", Files.readString(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertTrue(new SettingsService(data).disabledMods(game, "A").isEmpty());
                assertNoUpdateStaging(mods);
                assertEquals(List.of("old.jar"), entryNames(mods));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void settingsFailureAfterDownloadRestoresDifferentNamedMod() throws Exception {
        assertSettingsFailureAfterDownloadRestoresOldMod("new.jar");
    }

    @Test
    void settingsFailureAfterDownloadRestoresSameNamedMod() throws Exception {
        assertSettingsFailureAfterDownloadRestoresOldMod("old.jar");
    }

    @Test
    void explicitUpdateRejectsNullIsolationModeAndToken() throws Exception {
        Path game = root.resolve("game-null-check");
        Path data = root.resolve("data-null-check");
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
            ModFile latest = new ModFile(
                    ModSource.MODRINTH, "project", "version", "New", "2.0", "new.jar",
                    List.of(URI.create("http://127.0.0.1:1/new.jar")),
                    "0000000000000000000000000000000000000000", null, 1,
                    List.of("1.21.4"), List.of("fabric"), List.of(), "", 1);

            assertThrows(NullPointerException.class, () ->
                    backend.instances().updateInstanceMod(
                            game, "A", "old.jar", latest, null,
                            DownloadListener.NONE, new DownloadCancellationToken()));
            assertThrows(NullPointerException.class, () ->
                    backend.instances().updateInstanceMod(
                            game, "A", "old.jar", latest, VersionIsolationMode.FULL,
                            DownloadListener.NONE, null));
        }
    }

    @Test
    void legacyQueryFollowsConfiguredIsolationAfterDisplayedNone() throws Exception {
        Path game = root.resolve("game-query-legacy");
        writeModJar(modsDirectory(game, "A", VersionIsolationMode.NONE)
                .resolve("only-root.jar"), "1.0-root", null);
        writeModJar(modsDirectory(game, "A", VersionIsolationMode.FULL)
                .resolve("only-version.jar"), "1.0-version", null);
        Path data = root.resolve("data-query-legacy");
        SettingsService settings = new SettingsService(data);
        settings.setVersionIsolationMode(VersionIsolationMode.NONE);

        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
            InstanceDetails displayed = backend.instances().inspectInstance(game, "A");
            assertEquals(List.of("only-root.jar"),
                    displayed.mods().stream().map(InstanceMod::fileName).toList());

            settings.setVersionIsolationMode(VersionIsolationMode.FULL);
            List<InstanceModUpdate> query =
                    backend.instances().checkInstanceModUpdates(game, "A");

            assertEquals(List.of("only-version.jar"),
                    query.stream().map(InstanceModUpdate::fileName).toList());
        }
    }

    @Test
    void explicitNoneQueryReadsRootModWhenConfiguredIsolationIsFull() throws Exception {
        Path game = root.resolve("game-query-none");
        writeModJar(modsDirectory(game, "A", VersionIsolationMode.NONE)
                .resolve("root.jar"), "1.0-root", null);
        writeModJar(modsDirectory(game, "A", VersionIsolationMode.FULL)
                .resolve("version.jar"), "2.0-version", null);
        Path data = root.resolve("data-query-none");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.FULL);

        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
            List<InstanceModUpdate> updates = backend.instances().checkInstanceModUpdates(
                    game, "A", VersionIsolationMode.NONE);

            assertEquals(List.of("root.jar"),
                    updates.stream().map(InstanceModUpdate::fileName).toList());
            assertEquals("1.0-root", updates.getFirst().currentVersion());
        }
    }

    @Test
    void explicitFullQueryReadsVersionModWhenConfiguredIsolationIsNone() throws Exception {
        Path game = root.resolve("game-query-full");
        writeModJar(modsDirectory(game, "A", VersionIsolationMode.NONE)
                .resolve("root.jar"), "1.0-root", null);
        writeModJar(modsDirectory(game, "A", VersionIsolationMode.FULL)
                .resolve("version.jar"), "2.0-version", null);
        Path data = root.resolve("data-query-full");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);

        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
            List<InstanceModUpdate> updates = backend.instances().checkInstanceModUpdates(
                    game, "A", VersionIsolationMode.FULL);

            assertEquals(List.of("version.jar"),
                    updates.stream().map(InstanceModUpdate::fileName).toList());
            assertEquals("2.0-version", updates.getFirst().currentVersion());
        }
    }

    @Test
    void explicitNoneQueryRespectsModpackForcedFull() throws Exception {
        Path game = root.resolve("game-query-modpack");
        Path versionDirectory = Files.createDirectories(game.resolve("versions").resolve("A"));
        Files.writeString(versionDirectory.resolve(GameDataLayout.MODPACK_MARKER_FILE), "{}");
        writeModJar(modsDirectory(game, "A", VersionIsolationMode.NONE)
                .resolve("root.jar"), "1.0-root", null);
        writeModJar(modsDirectory(game, "A", VersionIsolationMode.FULL)
                .resolve("version.jar"), "2.0-version", null);
        Path data = root.resolve("data-query-modpack");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);

        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
            List<InstanceModUpdate> updates = backend.instances().checkInstanceModUpdates(
                    game, "A", VersionIsolationMode.NONE);

            assertEquals(List.of("version.jar"),
                    updates.stream().map(InstanceModUpdate::fileName).toList());
            assertEquals("2.0-version", updates.getFirst().currentVersion());
        }
    }

    @Test
    void explicitQueryUsesActualDirectoryForSameNamedMods() throws Exception {
        Path game = root.resolve("game-query-same-name");
        writeModJar(modsDirectory(game, "A", VersionIsolationMode.NONE)
                .resolve("same.jar"), "1.0-root", null);
        writeModJar(modsDirectory(game, "A", VersionIsolationMode.FULL)
                .resolve("same.jar"), "2.0-version", null);
        Path data = root.resolve("data-query-same-name");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.FULL);

        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
            List<InstanceModUpdate> rootUpdates = backend.instances().checkInstanceModUpdates(
                    game, "A", VersionIsolationMode.NONE);
            List<InstanceModUpdate> versionUpdates = backend.instances().checkInstanceModUpdates(
                    game, "A", VersionIsolationMode.FULL);

            assertEquals("1.0-root", rootUpdates.getFirst().currentVersion());
            assertEquals("2.0-version", versionUpdates.getFirst().currentVersion());
        }
    }

    @Test
    void explicitQueryRejectsNullIsolationMode() throws Exception {
        Path game = root.resolve("game-query-null");
        Path data = root.resolve("data-query-null");
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
            assertThrows(NullPointerException.class, () ->
                    backend.instances().checkInstanceModUpdates(game, "A", null));
        }
    }

    @Test
    void explicitSetModDisabledUsesRequestedIsolation() throws Exception {
        Path game = root.resolve("game-disable-explicit");
        Path rootMods = modsDirectory(game, "A", VersionIsolationMode.NONE);
        Path versionMods = modsDirectory(game, "A", VersionIsolationMode.FULL);
        Files.writeString(rootMods.resolve("old.jar"), "root-old");
        Files.writeString(versionMods.resolve("old.jar"), "version-old");
        Files.writeString(rootMods.resolve("legacy.jar"), "root-legacy");
        Files.writeString(versionMods.resolve("legacy.jar"), "version-legacy");
        Path data = root.resolve("data-disable-explicit");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.FULL);

        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
            backend.instances().setModDisabled(
                    game, "A", "old.jar", true, VersionIsolationMode.NONE);

            assertFalse(Files.exists(rootMods.resolve("old.jar")));
            assertTrue(Files.isRegularFile(rootMods.resolve("old.jar.disabled")));
            assertEquals("version-old", Files.readString(versionMods.resolve("old.jar")));

            backend.instances().setModDisabled(
                    game, "A", "old.jar", true, VersionIsolationMode.FULL);

            assertFalse(Files.exists(versionMods.resolve("old.jar")));
            assertTrue(Files.isRegularFile(versionMods.resolve("old.jar.disabled")));
            assertEquals("root-old", Files.readString(rootMods.resolve("old.jar.disabled")));

            backend.instances().setModDisabled(game, "A", "legacy.jar", true);

            assertTrue(Files.isRegularFile(rootMods.resolve("legacy.jar")));
            assertFalse(Files.exists(versionMods.resolve("legacy.jar")));
            assertTrue(Files.isRegularFile(versionMods.resolve("legacy.jar.disabled")));
        }
    }

    @Test
    void explicitIconLoadUsesRequestedIsolation() throws Exception {
        Path game = root.resolve("game-icon-explicit");
        byte[] rootIcon = {1, 2, 3};
        byte[] versionIcon = {4, 5, 6};
        writeModJar(modsDirectory(game, "A", VersionIsolationMode.NONE)
                .resolve("same.jar"), "1.0-root", rootIcon);
        writeModJar(modsDirectory(game, "A", VersionIsolationMode.FULL)
                .resolve("same.jar"), "2.0-version", versionIcon);
        Path data = root.resolve("data-icon-explicit");
        SettingsService settings = new SettingsService(data);
        settings.setVersionIsolationMode(VersionIsolationMode.FULL);

        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
            assertArrayEquals(rootIcon, backend.instances().loadInstanceModIcon(
                    game, "A", "same.jar", VersionIsolationMode.NONE));
            assertArrayEquals(versionIcon, backend.instances().loadInstanceModIcon(
                    game, "A", "same.jar", VersionIsolationMode.FULL));
            assertArrayEquals(versionIcon, backend.instances().loadInstanceModIcon(
                    game, "A", "same.jar"));
        }
    }

    private void assertSettingsFailureAfterDownloadRestoresOldMod(String replacementFileName)
            throws Exception {
        byte[] content = "new-mod".getBytes(StandardCharsets.UTF_8);
        Path game = root.resolve("game-settings-" + replacementFileName.replace('.', '-'));
        Path mods = Files.createDirectories(
                game.resolve("versions").resolve("A").resolve("mods"));
        Files.writeString(mods.resolve("old.jar"), "old-mod");
        Path data = root.resolve("data-settings-" + replacementFileName.replace('.', '-'));
        Files.createDirectories(data);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/download.jar", exchange -> {
            requests.incrementAndGet();
            try {
                Files.createDirectory(data.resolve("settings.properties"));
                exchange.sendResponseHeaders(200, content.length);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(content);
                }
            } catch (IOException ignored) {
                exchange.close();
            }
        });
        server.start();

        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
            ModFile latest = latestFile(
                    server, replacementFileName, "/download.jar", content,
                    HashVerifier.sha1(content));

            assertThrows(IOException.class, () ->
                    backend.instances().updateInstanceMod(
                            game, "A", "old.jar", latest, VersionIsolationMode.FULL,
                            DownloadListener.NONE, new DownloadCancellationToken()));

            assertEquals(1, requests.get());
            assertEquals("old-mod", Files.readString(mods.resolve("old.jar")));
            if (!replacementFileName.equals("old.jar")) {
                assertFalse(Files.exists(mods.resolve(replacementFileName)));
            }
            assertTrue(Files.isDirectory(data.resolve("settings.properties")));
            assertNoUpdateStaging(mods);
            assertEquals(List.of("old.jar"), entryNames(mods));
        } finally {
            server.stop(0);
        }
    }

    private static HttpServer server(byte[] content) throws IOException {
        return server("/new.jar", content, new AtomicInteger());
    }

    private static HttpServer server(String path, byte[] content, AtomicInteger requests)
            throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(path, exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, content.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(content);
            }
        });
        server.start();
        return server;
    }

    private static ModFile latestFile(HttpServer server, String fileName, byte[] content) {
        return latestFile(server, fileName, "/new.jar", content, HashVerifier.sha1(content));
    }

    private static ModFile latestFile(HttpServer server, String fileName, String path,
                                      byte[] content, String sha1) {
        return new ModFile(
                ModSource.MODRINTH, "project", "version", "New", "2.0", fileName,
                List.of(URI.create("http://127.0.0.1:" + server.getAddress().getPort()
                        + path)),
                sha1, null, content.length,
                List.of("1.21.4"), List.of("fabric"), List.of(), "", 1);
    }

    private static boolean stagingBackupExists(Path mods) {
        try (var entries = Files.list(mods)) {
            return entries.filter(Files::isDirectory)
                    .filter(path -> path.getFileName().toString().startsWith(".caml-mod-update-"))
                    .anyMatch(path -> Files.exists(path.resolve("backup")));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<String> entryNames(Path directory) throws IOException {
        try (var entries = Files.list(directory)) {
            return entries
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    private static void assertNoUpdateStaging(Path mods) throws IOException {
        try (var entries = Files.list(mods)) {
            assertTrue(entries.noneMatch(path ->
                    path.getFileName().toString().startsWith(".caml-mod-update-")));
        }
    }

    private static Path modsDirectory(Path game, String instance, VersionIsolationMode mode)
            throws IOException {
        Path data = mode == VersionIsolationMode.FULL
                ? game.resolve("versions").resolve(instance)
                : game;
        return Files.createDirectories(data.resolve("mods"));
    }

    private static void writeModJar(Path file, String version, byte[] icon) throws IOException {
        Files.createDirectories(file.getParent());
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("fabric.mod.json"));
            zip.write(("{\"schemaVersion\":1,\"id\":\"probe\",\"version\":\"" + version + "\"}")
                    .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            if (icon != null) {
                zip.putNextEntry(new ZipEntry("icon.png"));
                zip.write(icon);
                zip.closeEntry();
            }
        }
    }
}
