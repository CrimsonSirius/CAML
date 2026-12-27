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
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstanceModUpdateTest {
    private static final String SENTINEL_MOD = "keep-sentinel.jar";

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
                String legacyBefore = rawDisabledMods(root.resolve("data"));
                ModFile latest = latestFile(server, "new.jar", content);

                backend.instances().updateInstanceMod(
                        game, "1.21.4", "old.jar", latest, DownloadListener.NONE);

                assertFalse(Files.exists(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("old.jar.disabled")));
                assertTrue(Files.isRegularFile(mods.resolve("new.jar.disabled")));
                SettingsService settings = new SettingsService(root.resolve("data"));
                assertTrue(settings.configuredDisabledModsForDirectory(
                        game, "1.21.4", mods).contains("new.jar"));
                assertEquals(legacyBefore, rawDisabledMods(root.resolve("data")));
                assertTrue(settings.disabledMods(game, "1.21.4").isEmpty());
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
            String legacyBefore = rawDisabledMods(data);
            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                ModFile latest = latestFile(server, "same.jar", content);

                var result = backend.instances().updateInstanceMod(
                        game, "A", "same.jar", latest, VersionIsolationMode.FULL,
                        DownloadListener.NONE, new DownloadCancellationToken());

                assertEquals(mods.resolve("same.jar.disabled"), result.path());
                assertFalse(Files.exists(mods.resolve("same.jar")));
                assertArrayEquals(content, Files.readAllBytes(mods.resolve("same.jar.disabled")));
                SettingsService settings = new SettingsService(data);
                assertTrue(settings.configuredDisabledModsForDirectory(
                        game, "A", mods).contains("same.jar"));
                assertEquals(legacyBefore, rawDisabledMods(data));
                assertTrue(settings.disabledMods(game, "A").contains("same.jar"));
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
                assertFalse(Files.exists(data.resolve("settings.properties")));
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

    @Test
    void rejectsUpdateWhenEnabledAndDisabledSourceVariantsCoexist() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-source-dual");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            writeText(mods.resolve("old.jar"), "enabled-original");
            writeText(mods.resolve("old.jar.disabled"), "disabled-original");
            Path data = root.resolve("data-source-dual");
            SettingsService settings = new SettingsService(data);
            settings.setModDisabled(game, "A", SENTINEL_MOD, true);
            String rawBefore = rawDisabledMods(data);
            Set<String> disabledBefore = settings.disabledMods(game, "A");

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken()));
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "old.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken()));

                assertEquals(0, requests.get());
                assertEntryNames(mods, "old.jar", "old.jar.disabled");
                assertEquals("enabled-original", readText(mods.resolve("old.jar")));
                assertEquals("disabled-original", readText(mods.resolve("old.jar.disabled")));
                assertConfigPreserved(data, rawBefore, settings, game, "A", disabledBefore);
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsUpdateWhenUppercaseDisabledSourceVariantCoexists() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-source-upper-disabled");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            writeText(mods.resolve("old.jar"), "enabled-original");
            writeText(mods.resolve("old.jar.DISABLED"), "disabled-upper");
            Path data = root.resolve("data-source-upper-disabled");
            SettingsService settings = new SettingsService(data);
            settings.setModDisabled(game, "A", SENTINEL_MOD, true);
            String rawBefore = rawDisabledMods(data);
            Set<String> disabledBefore = settings.disabledMods(game, "A");

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken()));
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "old.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken()));

                assertEquals(0, requests.get());
                assertEntryNames(mods, "old.jar", "old.jar.DISABLED");
                assertEquals("enabled-original", readText(mods.resolve("old.jar")));
                assertEquals("disabled-upper", readText(mods.resolve("old.jar.DISABLED")));
                assertConfigPreserved(data, rawBefore, settings, game, "A", disabledBefore);
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsUpdateWhenMultipleDisabledSourceVariantsCoexist() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-source-multiple-disabled");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            Path lower = mods.resolve("old.jar.disabled");
            Path upper = mods.resolve("old.jar.DISABLED");
            writeText(lower, "disabled-lower");
            try {
                Files.writeString(upper, "disabled-upper", StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            } catch (IOException e) {
                Assumptions.assumeTrue(false,
                        "文件系统无法创建两个不同大小写的禁用后缀条目: " + e.getMessage());
                return;
            }
            if (Files.isSameFile(lower, upper)) {
                Assumptions.assumeTrue(false, "文件系统不区分禁用后缀大小写");
                return;
            }
            Path data = root.resolve("data-source-multiple-disabled");
            SettingsService settings = new SettingsService(data);
            settings.setModDisabled(game, "A", SENTINEL_MOD, true);
            String rawBefore = rawDisabledMods(data);
            Set<String> disabledBefore = settings.disabledMods(game, "A");

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken()));

                assertEquals(0, requests.get());
                assertEntryNames(mods, "old.jar.disabled", "old.jar.DISABLED");
                assertEquals("disabled-lower", readText(lower));
                assertEquals("disabled-upper", readText(upper));
                assertConfigPreserved(data, rawBefore, settings, game, "A", disabledBefore);
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsUpdateWhenEnabledTargetAlreadyExists() throws Exception {
        assertExistingTargetRejected("enabled-target", "new.jar", "preexisting-target");
    }

    @Test
    void rejectsUpdateWhenDisabledTargetAlreadyExists() throws Exception {
        assertExistingTargetRejected("disabled-target", "new.jar.disabled", "preexisting-target");
    }

    @Test
    void rejectsUpdateWhenUppercaseDisabledTargetAlreadyExists() throws Exception {
        assertExistingTargetRejected(
                "upper-disabled-target", "new.jar.DISABLED", "preexisting-target");
    }

    @Test
    void rejectsUpdateWhenExistingTargetMatchesDownloadedContent() throws Exception {
        assertExistingTargetRejected("same-hash-target", "new.jar", "new-mod");
    }

    @Test
    void rejectsUpdateWhenSourceModsDirectoryIsEmpty() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-source-empty");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            Path data = root.resolve("data-source-empty");
            SettingsService settings = new SettingsService(data);
            settings.setModDisabled(game, "A", SENTINEL_MOD, true);
            String rawBefore = rawDisabledMods(data);
            Set<String> disabledBefore = settings.disabledMods(game, "A");

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken()));

                assertEquals(0, requests.get());
                assertTrue(Files.isDirectory(mods));
                assertEquals(List.of(), entryNames(mods));
                assertConfigPreserved(data, rawBefore, settings, game, "A", disabledBefore);
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsUpdateWhenSourceModsDirectoryIsMissing() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-source-missing-dir");
            Path mods = modsPath(game, "A", VersionIsolationMode.FULL);
            Path data = root.resolve("data-source-missing-dir");
            SettingsService settings = new SettingsService(data);
            settings.setModDisabled(game, "A", SENTINEL_MOD, true);
            String rawBefore = rawDisabledMods(data);
            Set<String> disabledBefore = settings.disabledMods(game, "A");

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken()));

                assertEquals(0, requests.get());
                assertFalse(Files.exists(mods));
                assertConfigPreserved(data, rawBefore, settings, game, "A", disabledBefore);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsUpdateWhenEnabledTargetAppearsDuringDownload() throws Exception {
        assertTargetAppearsDuringDownloadRejected("enabled-during-download", "new.jar");
    }

    @Test
    void rejectsUpdateWhenDisabledTargetAppearsDuringDownload() throws Exception {
        assertTargetAppearsDuringDownloadRejected("disabled-during-download", "new.jar.disabled");
    }

    @Test
    void rejectsUpdateWhenSourceContentChangesDuringDownload() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-source-content-change");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            writeText(mods.resolve("old.jar"), "old-mod");
            Path data = root.resolve("data-source-content-change");
            SettingsService settings = new SettingsService(data);
            settings.setModDisabled(game, "A", SENTINEL_MOD, true);
            String rawBefore = rawDisabledMods(data);
            Set<String> disabledBefore = settings.disabledMods(game, "A");
            AtomicBoolean injected = new AtomicBoolean();
            AtomicReference<IOException> injectionFailure = new AtomicReference<>();
            DownloadListener listener = progress -> {
                if (progress.downloaded() > 0 && injected.compareAndSet(false, true)) {
                    try {
                        Files.writeString(mods.resolve("old.jar"), "bad-mod",
                                StandardCharsets.UTF_8,
                                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
                    } catch (IOException e) {
                        injectionFailure.set(e);
                    }
                }
            };

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, listener, new DownloadCancellationToken()));

                assertTrue(injected.get());
                assertNull(injectionFailure.get());
                assertEquals(1, requests.get());
                assertEntryNames(mods, "old.jar");
                assertEquals("bad-mod", readText(mods.resolve("old.jar")));
                assertConfigPreserved(data, rawBefore, settings, game, "A", disabledBefore);
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsUpdateWhenDisabledSourceVariantAppearsDuringDownload() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-disabled-source-appears");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            writeText(mods.resolve("old.jar"), "old-mod");
            Path data = root.resolve("data-disabled-source-appears");
            SettingsService settings = new SettingsService(data);
            settings.setModDisabled(game, "A", SENTINEL_MOD, true);
            String rawBefore = rawDisabledMods(data);
            Set<String> disabledBefore = settings.disabledMods(game, "A");
            AtomicBoolean injected = new AtomicBoolean();
            AtomicReference<IOException> injectionFailure = new AtomicReference<>();
            DownloadListener listener = progress -> {
                if (progress.downloaded() > 0 && injected.compareAndSet(false, true)) {
                    try {
                        Files.writeString(mods.resolve("old.jar.disabled"), "added-disabled",
                                StandardCharsets.UTF_8,
                                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                    } catch (IOException e) {
                        injectionFailure.set(e);
                    }
                }
            };

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, listener, new DownloadCancellationToken()));

                assertTrue(injected.get());
                assertNull(injectionFailure.get());
                assertEquals(1, requests.get());
                assertEntryNames(mods, "old.jar", "old.jar.disabled");
                assertEquals("old-mod", readText(mods.resolve("old.jar")));
                assertEquals("added-disabled", readText(mods.resolve("old.jar.disabled")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertConfigPreserved(data, rawBefore, settings, game, "A", disabledBefore);
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsUpdateWhenSourceIsMovedDuringDownload() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-source-moved");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            Path source = mods.resolve("old.jar");
            Path moved = mods.resolve("moved-old.jar");
            writeText(source, "old-mod");
            Path data = root.resolve("data-source-moved");
            SettingsService settings = new SettingsService(data);
            settings.setModDisabled(game, "A", SENTINEL_MOD, true);
            String rawBefore = rawDisabledMods(data);
            Set<String> disabledBefore = settings.disabledMods(game, "A");
            AtomicBoolean injected = new AtomicBoolean();
            AtomicReference<IOException> injectionFailure = new AtomicReference<>();
            DownloadListener listener = progress -> {
                if (progress.downloaded() > 0 && injected.compareAndSet(false, true)) {
                    try {
                        Files.move(source, moved);
                    } catch (IOException e) {
                        injectionFailure.set(e);
                    }
                }
            };

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, listener, new DownloadCancellationToken()));

                assertTrue(injected.get());
                assertNull(injectionFailure.get());
                assertEquals(1, requests.get());
                assertEntryNames(mods, "moved-old.jar");
                assertEquals("old-mod", readText(moved));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertConfigPreserved(data, rawBefore, settings, game, "A", disabledBefore);
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void updatesUppercaseDisabledSourceToLowercaseDisabledTarget() throws Exception {
        byte[] content = utf8("new-mod");
        HttpServer server = server(content);
        try {
            Path game = root.resolve("game-upper-disabled-source");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            writeText(mods.resolve("old.jar.DISABLED"), "old-mod");
            Path data = root.resolve("data-upper-disabled-source");

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                var result = backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken());

                assertEquals(mods.resolve("new.jar.disabled"), result.path());
                assertEntryNames(mods, "new.jar.disabled");
                assertArrayEquals(content, Files.readAllBytes(mods.resolve("new.jar.disabled")));
                SettingsService settings = new SettingsService(data);
                Set<String> disabled = settings.configuredDisabledModsForDirectory(
                        game, "A", mods);
                assertTrue(disabled.contains("new.jar"));
                assertFalse(disabled.contains("old.jar"));
                assertNull(rawDisabledMods(data));
                assertTrue(settings.disabledMods(game, "A").isEmpty());
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void updatesDifferentNamedDisabledModWithExplicitToken() throws Exception {
        byte[] content = utf8("new-mod");
        HttpServer server = server(content);
        try {
            Path game = root.resolve("game-different-disabled");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            writeText(mods.resolve("old.jar.disabled"), "old-mod");
            Path data = root.resolve("data-different-disabled");
            SettingsService settings = new SettingsService(data);
            settings.setModDisabled(game, "A", "old.jar", true);
            String legacyBefore = rawDisabledMods(data);

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                var result = backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken());

                assertEquals(mods.resolve("new.jar.disabled"), result.path());
                assertFalse(Files.exists(mods.resolve("old.jar.disabled")));
                assertArrayEquals(content, Files.readAllBytes(mods.resolve("new.jar.disabled")));
                Set<String> configured = settings.configuredDisabledModsForDirectory(
                        game, "A", mods);
                assertTrue(configured.contains("new.jar"));
                assertEquals(Set.of("old.jar", "new.jar"), configured);
                assertEquals(legacyBefore, rawDisabledMods(data));
                assertTrue(settings.disabledMods(game, "A").contains("old.jar"));
                assertFalse(settings.disabledMods(game, "A").contains("new.jar"));
                assertEntryNames(mods, "new.jar.disabled");
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void treatsDifferentCaseBaseNameAsUnrelatedFile() throws Exception {
        byte[] content = utf8("new-mod");
        HttpServer server = server(content);
        try {
            Path game = root.resolve("game-different-case-base");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            writeText(mods.resolve("old.jar"), "old-mod");
            Path upper = mods.resolve("OLD.JAR");
            try {
                writeText(upper, "unrelated-upper");
            } catch (IOException e) {
                Assumptions.assumeTrue(false,
                        "文件系统无法区分基础文件名大小写: " + e.getMessage());
                return;
            }
            if (Files.isSameFile(mods.resolve("old.jar"), upper)) {
                Assumptions.assumeTrue(false, "文件系统不区分基础文件名大小写");
                return;
            }
            Path data = root.resolve("data-different-case-base");

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                var result = backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken());

                assertEquals(mods.resolve("new.jar"), result.path());
                assertArrayEquals(content, Files.readAllBytes(mods.resolve("new.jar")));
                assertEquals("unrelated-upper", readText(upper));
                assertFalse(Files.exists(mods.resolve("old.jar")));
                assertEntryNames(mods, "new.jar", "OLD.JAR");
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void explicitIsolationIgnoresConflictsInOtherDirectories() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-isolation-conflicts");
            Path rootMods = modsDirectory(game, "A", VersionIsolationMode.NONE);
            Path fullMods = modsDirectory(game, "A", VersionIsolationMode.FULL);
            Path otherInstanceMods = modsDirectory(game, "B", VersionIsolationMode.FULL);
            writeText(rootMods.resolve("old.jar"), "root-old");
            writeText(fullMods.resolve("old.jar"), "full-old");
            writeText(fullMods.resolve("old.jar.disabled"), "full-disabled");
            writeText(otherInstanceMods.resolve("old.jar"), "other-old");
            Path data = root.resolve("data-isolation-conflicts");
            SettingsService settings = new SettingsService(data);
            settings.setVersionIsolationMode(VersionIsolationMode.FULL);
            settings.setModDisabled(game, "A", SENTINEL_MOD, true);
            String rawBefore = rawDisabledMods(data);
            Set<String> disabledBefore = settings.disabledMods(game, "A");

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken()));
                assertEquals(0, requests.get());
                assertConfigPreserved(data, rawBefore, settings, game, "A", disabledBefore);

                var result = backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.NONE, DownloadListener.NONE,
                        new DownloadCancellationToken());

                assertEquals(1, requests.get());
                assertEquals(rootMods.resolve("new.jar"), result.path());
                assertArrayEquals(content, Files.readAllBytes(rootMods.resolve("new.jar")));
                assertFalse(Files.exists(rootMods.resolve("old.jar")));
                assertEntryNames(fullMods, "old.jar", "old.jar.disabled");
                assertEquals("full-old", readText(fullMods.resolve("old.jar")));
                assertEquals("full-disabled", readText(fullMods.resolve("old.jar.disabled")));
                assertEntryNames(otherInstanceMods, "old.jar");
                assertEquals("other-old", readText(otherInstanceMods.resolve("old.jar")));
                assertConfigPreserved(data, rawBefore, settings, game, "A", disabledBefore);
                assertNoUpdateStaging(rootMods);
                assertNoUpdateStaging(fullMods);
                assertNoUpdateStaging(otherInstanceMods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void legacyIsolationRejectsConflictInConfiguredDirectory() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-legacy-conflict");
            Path rootMods = modsDirectory(game, "A", VersionIsolationMode.NONE);
            Path fullMods = modsDirectory(game, "A", VersionIsolationMode.FULL);
            writeText(rootMods.resolve("old.jar"), "root-old");
            writeText(fullMods.resolve("old.jar"), "full-old");
            writeText(fullMods.resolve("old.jar.disabled"), "full-disabled");
            Path data = root.resolve("data-legacy-conflict");
            SettingsService settings = new SettingsService(data);
            settings.setVersionIsolationMode(VersionIsolationMode.FULL);
            settings.setModDisabled(game, "A", SENTINEL_MOD, true);
            String rawBefore = rawDisabledMods(data);
            Set<String> disabledBefore = settings.disabledMods(game, "A");

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        DownloadListener.NONE));

                assertEquals(0, requests.get());
                assertEquals("root-old", readText(rootMods.resolve("old.jar")));
                assertEntryNames(fullMods, "old.jar", "old.jar.disabled");
                assertEquals("full-old", readText(fullMods.resolve("old.jar")));
                assertEquals("full-disabled", readText(fullMods.resolve("old.jar.disabled")));
                assertConfigPreserved(data, rawBefore, settings, game, "A", disabledBefore);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsDirectorySourceAndTargetEntries() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-directory-entries");
            Path sourceMods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            Path sourceDirectory = Files.createDirectory(sourceMods.resolve("old.jar"));
            Path sourceData = root.resolve("data-directory-source");
            SettingsService sourceSettings = new SettingsService(sourceData);
            sourceSettings.setModDisabled(game, "A", SENTINEL_MOD, true);
            String sourceRawBefore = rawDisabledMods(sourceData);
            Set<String> sourceDisabledBefore = sourceSettings.disabledMods(game, "A");

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(sourceData, game))) {
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken()));

                assertEquals(0, requests.get());
                assertTrue(Files.isDirectory(sourceDirectory));
                assertEntryNames(sourceMods, "old.jar");
                assertConfigPreserved(sourceData, sourceRawBefore, sourceSettings,
                        game, "A", sourceDisabledBefore);
                assertNoUpdateStaging(sourceMods);
            }

            Path targetGame = root.resolve("game-target-directory");
            Path targetMods = Files.createDirectories(
                    targetGame.resolve("versions").resolve("A").resolve("mods"));
            writeText(targetMods.resolve("old.jar"), "old-mod");
            Path targetDirectory = Files.createDirectory(targetMods.resolve("new.jar"));
            Path targetData = root.resolve("data-target-directory");
            SettingsService targetSettings = new SettingsService(targetData);
            targetSettings.setModDisabled(targetGame, "A", SENTINEL_MOD, true);
            String targetRawBefore = rawDisabledMods(targetData);
            Set<String> targetDisabledBefore = targetSettings.disabledMods(targetGame, "A");

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(targetData, targetGame))) {
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        targetGame, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken()));

                assertEquals(0, requests.get());
                assertTrue(Files.isDirectory(targetDirectory));
                assertEntryNames(targetMods, "old.jar", "new.jar");
                assertEquals("old-mod", readText(targetMods.resolve("old.jar")));
                assertConfigPreserved(targetData, targetRawBefore, targetSettings,
                        targetGame, "A", targetDisabledBefore);
                assertNoUpdateStaging(targetMods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsSymbolicLinkSourceFile() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-symlink-source");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            Path external = root.resolve("external-source-mod.jar");
            writeText(external, "external-source");
            Path link = mods.resolve("old.jar");
            createSymbolicLinkOrSkip(link, external);
            Path data = root.resolve("data-symlink-source");
            SettingsService settings = new SettingsService(data);
            settings.setModDisabled(game, "A", SENTINEL_MOD, true);
            String rawBefore = rawDisabledMods(data);
            Set<String> disabledBefore = settings.disabledMods(game, "A");

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken()));

                assertEquals(0, requests.get());
                assertTrue(Files.isSymbolicLink(link));
                assertEquals("external-source", readText(external));
                assertEntryNames(mods, "old.jar");
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertConfigPreserved(data, rawBefore, settings, game, "A", disabledBefore);
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsSymbolicLinkTargetFile() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-symlink-target");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            writeText(mods.resolve("old.jar"), "old-mod");
            Path external = root.resolve("external-target-mod.jar");
            writeText(external, "external-target");
            Path link = mods.resolve("new.jar");
            createSymbolicLinkOrSkip(link, external);
            Path data = root.resolve("data-symlink-target");
            SettingsService settings = new SettingsService(data);
            settings.setModDisabled(game, "A", SENTINEL_MOD, true);
            String rawBefore = rawDisabledMods(data);
            Set<String> disabledBefore = settings.disabledMods(game, "A");

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken()));

                assertEquals(0, requests.get());
                assertTrue(Files.isSymbolicLink(link));
                assertEquals("external-target", readText(external));
                assertEntryNames(mods, "old.jar", "new.jar");
                assertEquals("old-mod", readText(mods.resolve("old.jar")));
                assertConfigPreserved(data, rawBefore, settings, game, "A", disabledBefore);
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void settingsFailureRestoresSameNamedModWithPaddedSha1() throws Exception {
        byte[] content = utf8("new-mod");
        assertSettingsFailureRestoresOldMod(
                "padded-sha1-same", "old.jar",
                "  " + HashVerifier.sha1(content) + "  ", null);
    }

    @Test
    void settingsFailureRestoresDifferentNamedModWithPaddedSha1() throws Exception {
        byte[] content = utf8("new-mod");
        assertSettingsFailureRestoresOldMod(
                "padded-sha1-different", "new.jar",
                "  " + HashVerifier.sha1(content) + "  ", null);
    }

    @Test
    void settingsFailureRestoresSameNamedModWithPaddedMd5() throws Exception {
        byte[] content = utf8("new-mod");
        assertSettingsFailureRestoresOldMod(
                "padded-md5-same", "old.jar",
                null, "  " + HashVerifier.md5(content) + "  ");
    }

    @Test
    void settingsFailureRestoresDifferentNamedModWithPaddedMd5() throws Exception {
        byte[] content = utf8("new-mod");
        assertSettingsFailureRestoresOldMod(
                "padded-md5-different", "new.jar",
                null, "  " + HashVerifier.md5(content) + "  ");
    }

    @Test
    void configDisabledDiskEnabledSameNameUpdateKeepsDisabledState() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-config-disabled-same");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            writeText(mods.resolve("old.jar"), "old-mod");
            Path data = root.resolve("data-config-disabled-same");
            SettingsService settings = new SettingsService(data);
            settings.setModDisabled(game, "A", "old.jar", true);
            String legacyBefore = rawDisabledMods(data);

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                var result = backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "old.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken());

                assertEquals(1, requests.get());
                assertEquals(mods.resolve("old.jar.disabled"), result.path());
                assertEntryNames(mods, "old.jar.disabled");
                assertArrayEquals(content, Files.readAllBytes(mods.resolve("old.jar.disabled")));
                assertTrue(settings.configuredDisabledModsForDirectory(
                        game, "A", mods).contains("old.jar"));
                assertEquals(legacyBefore, rawDisabledMods(data));
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void configDisabledDiskEnabledDifferentNameUpdateKeepsDisabledState() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-config-disabled-different");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            writeText(mods.resolve("old.jar"), "old-mod");
            Path data = root.resolve("data-config-disabled-different");
            SettingsService settings = new SettingsService(data);
            settings.setModDisabled(game, "A", "old.jar", true);
            String legacyBefore = rawDisabledMods(data);

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                var result = backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken());

                assertEquals(1, requests.get());
                assertEquals(mods.resolve("new.jar.disabled"), result.path());
                assertEntryNames(mods, "new.jar.disabled");
                assertArrayEquals(content, Files.readAllBytes(mods.resolve("new.jar.disabled")));
                Set<String> disabled = settings.configuredDisabledModsForDirectory(
                        game, "A", mods);
                assertTrue(disabled.contains("new.jar"));
                assertEquals(Set.of("old.jar", "new.jar"), disabled);
                assertEquals(legacyBefore, rawDisabledMods(data));
                assertTrue(settings.disabledMods(game, "A").contains("old.jar"));
                assertFalse(settings.disabledMods(game, "A").contains("new.jar"));
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void corruptDisabledModsRejectsSameNamedUpdateBeforeDownload() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-corrupt-config-same");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            writeText(mods.resolve("old.jar"), "old-mod");
            Path data = root.resolve("data-corrupt-config-same");
            Files.createDirectories(data);
            Path settingsFile = data.resolve("settings.properties");
            Files.writeString(settingsFile, "disabledMods={not-json\n",
                    StandardCharsets.UTF_8);
            byte[] settingsBefore = Files.readAllBytes(settingsFile);

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                IOException failure = assertThrows(IOException.class, () ->
                        backend.instances().updateInstanceMod(
                                game, "A", "old.jar",
                                latestFile(server, "old.jar", content),
                                VersionIsolationMode.FULL, DownloadListener.NONE,
                                new DownloadCancellationToken()));

                assertEquals(0, requests.get());
                assertEquals(0, failure.getSuppressed().length);
                assertEquals("old-mod", readText(mods.resolve("old.jar")));
                assertEntryNames(mods, "old.jar");
                assertArrayEquals(settingsBefore, Files.readAllBytes(settingsFile));
                assertNoConfigBackups(data);
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void corruptDisabledModsRejectsRenamedUpdateBeforeDownload() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-corrupt-config-renamed");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            writeText(mods.resolve("old.jar"), "old-mod");
            Path data = root.resolve("data-corrupt-config-renamed");
            Files.createDirectories(data);
            Path settingsFile = data.resolve("settings.properties");
            Files.writeString(settingsFile, "disabledMods={not-json\n",
                    StandardCharsets.UTF_8);
            byte[] settingsBefore = Files.readAllBytes(settingsFile);

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                IOException failure = assertThrows(IOException.class, () ->
                        backend.instances().updateInstanceMod(
                                game, "A", "old.jar",
                                latestFile(server, "new.jar", content),
                                VersionIsolationMode.FULL, DownloadListener.NONE,
                                new DownloadCancellationToken()));

                assertEquals(0, requests.get());
                assertEquals(0, failure.getSuppressed().length);
                assertEquals("old-mod", readText(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertEntryNames(mods, "old.jar");
                assertArrayEquals(settingsBefore, Files.readAllBytes(settingsFile));
                assertNoConfigBackups(data);
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void corruptSettingsDuringDownloadRollsBackSameNamedUpdate() throws Exception {
        assertCorruptSettingsDuringDownloadRestoresOldMod("old.jar");
    }

    @Test
    void corruptSettingsDuringDownloadRollsBackRenamedUpdate() throws Exception {
        assertCorruptSettingsDuringDownloadRestoresOldMod("new.jar");
    }

    @Test
    void validDisabledModsKeepsToggleAndUpdatesWritable() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-valid-config-control");
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            Path data = root.resolve("data-valid-config-control");
            SettingsService settings = new SettingsService(data);
            settings.setModDisabled(game, "A", SENTINEL_MOD, true);
            writeText(mods.resolve("toggle.jar"), "toggle");
            writeText(mods.resolve("same.jar"), "same-old");
            writeText(mods.resolve("old.jar"), "old-mod");

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                backend.instances().setModDisabled(game, "A", "toggle.jar", true);
                assertTrue(Files.isRegularFile(mods.resolve("toggle.jar.disabled")));
                assertFalse(Files.exists(mods.resolve("toggle.jar")));

                backend.instances().setModDisabled(game, "A", "toggle.jar", false);
                assertTrue(Files.isRegularFile(mods.resolve("toggle.jar")));
                assertFalse(Files.exists(mods.resolve("toggle.jar.disabled")));

                var same = backend.instances().updateInstanceMod(
                        game, "A", "same.jar", latestFile(server, "same.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken());
                assertEquals(mods.resolve("same.jar"), same.path());
                assertEquals("new-mod", readText(mods.resolve("same.jar")));

                var renamed = backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken());
                assertEquals(mods.resolve("new.jar"), renamed.path());
                assertFalse(Files.exists(mods.resolve("old.jar")));
                assertEquals("new-mod", readText(mods.resolve("new.jar")));

                assertEquals(2, requests.get());
                assertEquals(Set.of(SENTINEL_MOD),
                        new SettingsService(data).disabledMods(game, "A"));
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void hardLinkClassificationT01NormalPathIoFailureIsNotUnsupported() {
        FileSystemException failure = new FileSystemException(
                "/game/mods/download.identity",
                "/game/mods/download.jar",
                "Input/output error");

        assertFalse(ModUpdateTransaction.isHardLinkUnsupported(failure));
    }

    @Test
    void hardLinkClassificationT02UnsupportedDirectoryDoesNotAffectIoFailure() {
        FileSystemException failure = new FileSystemException(
                "/unsupported-mods/download.identity",
                "/unsupported-mods/download.jar",
                "Input/output error");

        assertFalse(ModUpdateTransaction.isHardLinkUnsupported(failure));
    }

    @Test
    void hardLinkClassificationT03AccessDeniedIsNotUnsupported() {
        FileSystemException failure = new AccessDeniedException(
                "/unsupported-mods/download.identity",
                null,
                "Permission denied");

        assertFalse(ModUpdateTransaction.isHardLinkUnsupported(failure));
    }

    @Test
    void hardLinkClassificationT04NoSpaceIsNotUnsupported() {
        FileSystemException failure = new FileSystemException(
                "/unsupported-mods/download.identity",
                "/unsupported-mods/download.jar",
                "No space left on device");

        assertFalse(ModUpdateTransaction.isHardLinkUnsupported(failure));
    }

    @Test
    void hardLinkClassificationT05FileAlreadyExistsIsNotUnsupported() {
        FileSystemException failure = new FileAlreadyExistsException(
                "/unsupported-mods/download.identity",
                null,
                "File exists");

        assertFalse(ModUpdateTransaction.isHardLinkUnsupported(failure));
    }

    @Test
    void hardLinkClassificationT06MissingReasonIsNotUnsupported() {
        assertFalse(ModUpdateTransaction.isHardLinkUnsupported(new FileSystemException(
                "/unsupported-mods/download.identity",
                "/unsupported-mods/download.jar",
                null)));
        assertFalse(ModUpdateTransaction.isHardLinkUnsupported(new FileSystemException(
                "/unsupported-mods/download.identity",
                "/unsupported-mods/download.jar",
                "")));
        assertFalse(ModUpdateTransaction.isHardLinkUnsupported(new FileSystemException(
                "/unsupported-mods/download.identity",
                "/unsupported-mods/download.jar",
                "   ")));
    }

    @Test
    void hardLinkClassificationT07KnownUnsupportedReasons() {
        assertTrue(ModUpdateTransaction.isHardLinkUnsupported(new FileSystemException(
                "/game/mods/download.identity", "/game/mods/download.jar",
                "Operation not supported")));
        assertTrue(ModUpdateTransaction.isHardLinkUnsupported(new FileSystemException(
                "/game/mods/download.identity", "/game/mods/download.jar",
                "Function not implemented")));
        assertTrue(ModUpdateTransaction.isHardLinkUnsupported(new FileSystemException(
                "/game/mods/download.identity", "/game/mods/download.jar",
                "The request is not supported.")));
        assertTrue(ModUpdateTransaction.isHardLinkUnsupported(new FileSystemException(
                "/game/mods/download.identity", "/game/mods/download.jar",
                "Incorrect function.")));
    }

    @Test
    void hardLinkClassificationT08UnknownReasonsAreNotUnsupported() {
        assertFalse(ModUpdateTransaction.isHardLinkUnsupported(new FileSystemException(
                "/game/mods/download.identity", "/game/mods/download.jar",
                "Unsupported directory name")));
        assertFalse(ModUpdateTransaction.isHardLinkUnsupported(new FileSystemException(
                "/game/mods/download.identity", "/game/mods/download.jar",
                "Unsupported configuration detected")));
    }

    @Test
    void hardLinkClassificationT09ClassificationIsPathIndependent() {
        List<String> directories = List.of(
                "normal",
                "unsupported",
                "not supported",
                "not implemented",
                "invalid function",
                "incorrect function");

        for (String directory : directories) {
            String identity = "/" + directory + "/mods/download.identity";
            String download = "/" + directory + "/mods/download.jar";
            assertFalse(ModUpdateTransaction.isHardLinkUnsupported(new FileSystemException(
                    identity, download, "Input/output error")));
            assertTrue(ModUpdateTransaction.isHardLinkUnsupported(new FileSystemException(
                    identity, download, "Operation not supported")));
        }
    }

    private void assertSettingsFailureRestoresOldMod(
            String scenario, String replacementFileName, String sha1, String md5)
            throws Exception {
        byte[] content = utf8("new-mod");
        Path game = root.resolve("game-" + scenario);
        Path mods = Files.createDirectories(
                game.resolve("versions").resolve("A").resolve("mods"));
        writeText(mods.resolve("old.jar"), "old-mod");
        Path data = root.resolve("data-" + scenario);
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
            ModFile latest = latestFileWithHashes(
                    server, replacementFileName, "/download.jar", content, sha1, md5);

            IOException failure = assertThrows(IOException.class, () ->
                    backend.instances().updateInstanceMod(
                            game, "A", "old.jar", latest, VersionIsolationMode.FULL,
                            DownloadListener.NONE, new DownloadCancellationToken()));

            assertEquals(1, requests.get());
            assertEquals(0, failure.getSuppressed().length);
            assertEquals("old-mod", readText(mods.resolve("old.jar")));
            assertFalse(Files.exists(mods.resolve("new.jar")));
            assertFalse(Files.exists(mods.resolve("new.jar.disabled")));
            assertTrue(Files.isDirectory(data.resolve("settings.properties")));
            assertEntryNames(mods, "old.jar");
            assertNoUpdateStaging(mods);
        } finally {
            server.stop(0);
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

    private void assertCorruptSettingsDuringDownloadRestoresOldMod(String replacementFileName)
            throws Exception {
        byte[] content = utf8("new-mod");
        Path game = root.resolve("game-corrupt-download-"
                + replacementFileName.replace('.', '-'));
        Path mods = Files.createDirectories(
                game.resolve("versions").resolve("A").resolve("mods"));
        writeText(mods.resolve("old.jar"), "old-mod");
        Path data = root.resolve("data-corrupt-download-"
                + replacementFileName.replace('.', '-'));
        Files.createDirectories(data);
        byte[] corruptSettings = utf8("jvmArguments=\\uZZZZ\n");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/download.jar", exchange -> {
            requests.incrementAndGet();
            try {
                Files.write(data.resolve("settings.properties"), corruptSettings);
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
            assertEquals("old-mod", readText(mods.resolve("old.jar")));
            if (!replacementFileName.equals("old.jar")) {
                assertFalse(Files.exists(mods.resolve(replacementFileName)));
            }
            assertArrayEquals(corruptSettings,
                    Files.readAllBytes(data.resolve("settings.properties")));
            assertNoConfigBackups(data);
            assertNoUpdateStaging(mods);
        } finally {
            server.stop(0);
        }
    }

    private void assertExistingTargetRejected(String scenario, String targetName,
                                              String targetContent) throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-" + scenario);
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            writeText(mods.resolve("old.jar"), "old-source");
            writeText(mods.resolve(targetName), targetContent);
            Path data = root.resolve("data-" + scenario);
            SettingsService settings = new SettingsService(data);
            settings.setModDisabled(game, "A", SENTINEL_MOD, true);
            String rawBefore = rawDisabledMods(data);
            Set<String> disabledBefore = settings.disabledMods(game, "A");

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken()));

                assertEquals(0, requests.get());
                assertEntryNames(mods, "old.jar", targetName);
                assertEquals("old-source", readText(mods.resolve("old.jar")));
                assertEquals(targetContent, readText(mods.resolve(targetName)));
                assertConfigPreserved(data, rawBefore, settings, game, "A", disabledBefore);
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    private void assertTargetAppearsDuringDownloadRejected(String scenario, String targetName)
            throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = root.resolve("game-" + scenario);
            Path mods = Files.createDirectories(
                    game.resolve("versions").resolve("A").resolve("mods"));
            writeText(mods.resolve("old.jar"), "old-source");
            Path data = root.resolve("data-" + scenario);
            SettingsService settings = new SettingsService(data);
            settings.setModDisabled(game, "A", SENTINEL_MOD, true);
            String rawBefore = rawDisabledMods(data);
            Set<String> disabledBefore = settings.disabledMods(game, "A");
            AtomicBoolean injected = new AtomicBoolean();
            AtomicReference<IOException> injectionFailure = new AtomicReference<>();
            DownloadListener listener = progress -> {
                if (progress.downloaded() > 0 && injected.compareAndSet(false, true)) {
                    try {
                        Files.writeString(mods.resolve(targetName), "external-target",
                                StandardCharsets.UTF_8,
                                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                    } catch (IOException e) {
                        injectionFailure.set(e);
                    }
                }
            };

            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, listener, new DownloadCancellationToken()));

                assertTrue(injected.get());
                assertNull(injectionFailure.get());
                assertEquals(1, requests.get());
                assertEntryNames(mods, "old.jar", targetName);
                assertEquals("old-source", readText(mods.resolve("old.jar")));
                assertEquals("external-target", readText(mods.resolve(targetName)));
                assertConfigPreserved(data, rawBefore, settings, game, "A", disabledBefore);
                assertNoUpdateStaging(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    private static void assertConfigPreserved(Path data, String rawBefore,
                                              SettingsService settings, Path game,
                                              String instance, Set<String> disabledBefore)
            throws IOException {
        assertEquals(rawBefore, rawDisabledMods(data));
        assertEquals(disabledBefore, settings.disabledMods(game, instance));
        assertTrue(settings.disabledMods(game, instance).contains(SENTINEL_MOD));
    }

    private static String rawDisabledMods(Path data) throws IOException {
        Path file = data.resolve("settings.properties");
        if (!Files.exists(file)) {
            return null;
        }
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(file)) {
            properties.load(input);
        }
        return properties.getProperty("disabledMods");
    }

    private static void assertNoConfigBackups(Path data) throws IOException {
        try (var entries = Files.list(data)) {
            assertTrue(entries.noneMatch(path -> {
                String name = path.getFileName().toString();
                return name.startsWith("settings.properties.corrupt-")
                        || name.startsWith("settings.properties.pre-update-")
                        || name.startsWith(".caml-settings-");
            }));
        }
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static void writeText(Path file, String value) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, value, StandardCharsets.UTF_8);
    }

    private static String readText(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    private static void assertEntryNames(Path mods, String... expected) throws IOException {
        assertEquals(Arrays.stream(expected).sorted().toList(), entryNames(mods));
    }

    private static void createSymbolicLinkOrSkip(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target.toAbsolutePath());
        } catch (UnsupportedOperationException | IOException | SecurityException e) {
            Assumptions.assumeTrue(false, "文件系统不支持符号链接: " + e.getMessage());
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
        return latestFileWithHashes(server, fileName, path, content, sha1, null);
    }

    private static ModFile latestFileWithHashes(HttpServer server, String fileName, String path,
                                                byte[] content, String sha1, String md5) {
        return new ModFile(
                ModSource.MODRINTH, "project", "version", "New", "2.0", fileName,
                List.of(URI.create("http://127.0.0.1:" + server.getAddress().getPort()
                        + path)),
                sha1, md5, content.length,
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
        return Files.createDirectories(modsPath(game, instance, mode));
    }

    private static Path modsPath(Path game, String instance, VersionIsolationMode mode) {
        Path data = mode == VersionIsolationMode.FULL
                ? game.resolve("versions").resolve(instance)
                : game;
        return data.resolve("mods");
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
