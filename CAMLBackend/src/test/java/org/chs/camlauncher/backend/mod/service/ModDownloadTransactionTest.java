package org.chs.camlauncher.backend.mod.service;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadIntegrity;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.instance.install.ModDirectoryLock;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.mod.model.DownloadedFile;
import org.chs.camlauncher.backend.mod.model.ModContentType;
import org.chs.camlauncher.backend.mod.model.ModDownloadResult;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.mod.source.CurseForgeClient;
import org.chs.camlauncher.backend.mod.source.ModrinthClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModDownloadTransactionTest {
    private static final byte[] OLD_CONTENT = utf8("old-mod");
    private static final byte[] FIRST_CONTENT = utf8("first-mod");
    private static final byte[] OTHER_CONTENT = utf8("other-mod");
    private static final byte[] SAME_LENGTH_A = utf8("content-a");
    private static final byte[] SAME_LENGTH_B = utf8("content-b");

    @TempDir
    Path root;

    @Test
    void t01MissingTargetCreatesFile() throws Exception {
        Path game = game("t01");
        Path mods = game.resolve("mods");
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OLD_CONTENT, false);
            server.start();
            ModDownloadResult result = download(service(), file(server, "/demo.jar", "demo.jar",
                    OLD_CONTENT), game, new DownloadCancellationToken());

            assertEquals(mods.resolve("demo.jar"), result.path());
            assertTrue(Files.isDirectory(mods));
            assertArrayEquals(OLD_CONTENT, Files.readAllBytes(mods.resolve("demo.jar")));
            assertEquals(1, server.totalRequests());
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t02ExistingEnabledFileWithDifferentContentIsReplaced() throws Exception {
        Path game = game("t02");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();
            ModDownloadResult result = download(service(), file(server, "/demo.jar", "demo.jar",
                    OTHER_CONTENT), game, new DownloadCancellationToken());

            assertEquals(mods.resolve("demo.jar"), result.path());
            assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(mods.resolve("demo.jar")));
            assertEquals(1, server.totalRequests());
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t03MatchingSha1CacheHitAvoidsHttp() throws Exception {
        Path game = game("t03");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), OLD_CONTENT);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OLD_CONTENT, false);
            server.start();
            ModDownloadResult result = download(service(), file(server, "/demo.jar", "demo.jar",
                    OLD_CONTENT), game, new DownloadCancellationToken());

            assertEquals(mods.resolve("demo.jar"), result.path());
            assertEquals(0, server.totalRequests());
            assertArrayEquals(OLD_CONTENT, Files.readAllBytes(mods.resolve("demo.jar")));
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t04MatchingMd5CacheHitAvoidsHttp() throws Exception {
        Path game = game("t04");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), OLD_CONTENT);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OLD_CONTENT, false);
            server.start();
            ModFile file = new ModFile(
                    ModSource.CURSEFORGE, "project", "version", "Demo", "1.0",
                    "demo.jar", List.of(URI.create(server.uri("/demo.jar"))),
                    null, HashVerifier.md5(OLD_CONTENT), OLD_CONTENT.length,
                    List.of("1.21.4"), List.of("fabric"), List.of(), "", 1);
            ModDownloadResult result = download(service(), file, game,
                    new DownloadCancellationToken());

            assertEquals(mods.resolve("demo.jar"), result.path());
            assertEquals(0, server.totalRequests());
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t05SameSizeDifferentHashDownloadsAgain() throws Exception {
        Path game = game("t05");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), SAME_LENGTH_A);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", SAME_LENGTH_B, false);
            server.start();
            ModDownloadResult result = download(service(), file(server, "/demo.jar", "demo.jar",
                    SAME_LENGTH_B), game, new DownloadCancellationToken());

            assertEquals(mods.resolve("demo.jar"), result.path());
            assertArrayEquals(SAME_LENGTH_B, Files.readAllBytes(mods.resolve("demo.jar")));
            assertEquals(1, server.totalRequests());
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t06MissingIntegrityHashIsRejected() throws Exception {
        Path game = game("t06");
        Path mods = Files.createDirectories(game.resolve("mods"));
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();
            ModFile file = new ModFile(
                    ModSource.MODRINTH, "project", "version", "Demo", "1.0",
                    "demo.jar", List.of(URI.create(server.uri("/demo.jar"))),
                    null, null, OTHER_CONTENT.length,
                    List.of("1.21.4"), List.of("fabric"), List.of(), "", 1);

            BackendException failure = assertThrows(BackendException.class,
                    () -> download(service(), file, game, new DownloadCancellationToken()));

            assertEquals("mod.error.hashMissing", failure.error().code());
            assertEquals(0, server.totalRequests());
            assertFalse(Files.exists(mods.resolve("demo.jar")));
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t07IllegalFileNameAndTraversalAreRejected() throws Exception {
        Path game = game("t07");
        Path mods = Files.createDirectories(game.resolve("mods"));
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();
            for (String fileName : List.of("../escape.jar", "sub/demo.jar", "demo\\evil.jar")) {
                ModFile file = new ModFile(
                        ModSource.MODRINTH, "project", "version", "Demo", "1.0",
                        fileName, List.of(URI.create(server.uri("/demo.jar"))),
                        HashVerifier.sha1(OTHER_CONTENT), null, OTHER_CONTENT.length,
                        List.of("1.21.4"), List.of("fabric"), List.of(), "", 1);
                assertThrows(IllegalArgumentException.class,
                        () -> download(service(), file, game, new DownloadCancellationToken()));
            }
            assertEquals(0, server.totalRequests());
            assertFalse(Files.exists(game.resolve("escape.jar")));
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t08TargetDirectoryIsRejectedWithoutHttp() throws Exception {
        Path game = game("t08");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.createDirectory(mods.resolve("demo.jar"));
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            assertThrows(IOException.class, () -> download(service(), file(server,
                    "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                    new DownloadCancellationToken()));

            assertEquals(0, server.totalRequests());
            assertTrue(Files.isDirectory(mods.resolve("demo.jar")));
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t09TargetSymlinkIsRejectedAndExternalFileUnchanged() throws Exception {
        Path game = game("t09");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path external = Files.write(root.resolve("t09-external.bin"), FIRST_CONTENT);
        Files.createSymbolicLink(mods.resolve("demo.jar"), external);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            assertThrows(IOException.class, () -> download(service(), file(server,
                    "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                    new DownloadCancellationToken()));

            assertEquals(0, server.totalRequests());
            assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(external));
            assertTrue(Files.isSymbolicLink(mods.resolve("demo.jar")));
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t10DanglingTargetSymlinkIsRejected() throws Exception {
        Path game = game("t10");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.createSymbolicLink(mods.resolve("demo.jar"), mods.resolve("missing.jar"));
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            assertThrows(IOException.class, () -> download(service(), file(server,
                    "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                    new DownloadCancellationToken()));

            assertEquals(0, server.totalRequests());
            assertTrue(Files.isSymbolicLink(mods.resolve("demo.jar")));
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t11ModsDirectorySymlinkIsRejected() throws Exception {
        Path game = game("t11");
        Path externalMods = Files.createDirectories(root.resolve("t11-external"));
        Files.createSymbolicLink(game.resolve("mods"), externalMods);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            assertThrows(IOException.class, () -> download(service(), file(server,
                    "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                    new DownloadCancellationToken()));

            assertEquals(0, server.totalRequests());
            assertTrue(Files.isSymbolicLink(game.resolve("mods")));
            assertFalse(Files.exists(externalMods.resolve("demo.jar")));
        }
    }

    @Test
    void t12LowercaseDisabledVariantBlocksDownload() throws Exception {
        assertDisabledVariantBlocks("t12", "demo.jar.disabled");
    }

    @Test
    void t13UppercaseDisabledVariantBlocksDownload() throws Exception {
        assertDisabledVariantBlocks("t13", "demo.jar.DISABLED");
    }

    @Test
    void t14MixedCaseDisabledVariantBlocksDownload() throws Exception {
        assertDisabledVariantBlocks("t14", "demo.jar.DiSaBlEd");
    }

    @Test
    void t15EnabledAndDisabledVariantsTogetherAreRejected() throws Exception {
        Path game = game("t15");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), OLD_CONTENT);
        Files.write(mods.resolve("demo.jar.disabled"), FIRST_CONTENT);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            assertThrows(IOException.class, () -> download(service(), file(server,
                    "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                    new DownloadCancellationToken()));

            assertEquals(0, server.totalRequests());
            assertArrayEquals(OLD_CONTENT, Files.readAllBytes(mods.resolve("demo.jar")));
            assertArrayEquals(FIRST_CONTENT,
                    Files.readAllBytes(mods.resolve("demo.jar.disabled")));
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t16MultipleDisabledVariantsAreRejected() throws Exception {
        Path game = game("t16");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar.disabled"), OLD_CONTENT);
        Files.write(mods.resolve("demo.jar.DISABLED"), FIRST_CONTENT);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            assertThrows(IOException.class, () -> download(service(), file(server,
                    "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                    new DownloadCancellationToken()));

            assertEquals(0, server.totalRequests());
            assertTrue(Files.exists(mods.resolve("demo.jar.disabled")));
            assertTrue(Files.exists(mods.resolve("demo.jar.DISABLED")));
            assertFalse(Files.exists(mods.resolve("demo.jar")));
        }
    }

    @Test
    void t17DisabledVariantDirectoryIsRejected() throws Exception {
        Path game = game("t17");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path variant = Files.createDirectory(mods.resolve("demo.jar.disabled"));
        Files.writeString(variant.resolve("marker.txt"), "keep", StandardCharsets.UTF_8);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            assertThrows(IOException.class, () -> download(service(), file(server,
                    "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                    new DownloadCancellationToken()));

            assertEquals(0, server.totalRequests());
            assertTrue(Files.isDirectory(mods.resolve("demo.jar.disabled")));
            assertEquals("keep", Files.readString(
                    variant.resolve("marker.txt"), StandardCharsets.UTF_8));
        }
    }

    @Test
    void t18DisabledVariantSymlinkIsRejected() throws Exception {
        Path game = game("t18");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path external = Files.write(root.resolve("t18-external.bin"), FIRST_CONTENT);
        Files.createSymbolicLink(mods.resolve("demo.jar.disabled"), external);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            assertThrows(IOException.class, () -> download(service(), file(server,
                    "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                    new DownloadCancellationToken()));

            assertEquals(0, server.totalRequests());
            assertTrue(Files.isSymbolicLink(mods.resolve("demo.jar.disabled")));
            assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(external));
        }
    }

    @Test
    void t19RequestFileNameWithDisabledSuffixIsRejected() throws Exception {
        Path game = game("t19");
        Path mods = Files.createDirectories(game.resolve("mods"));
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();
            ModFile file = new ModFile(
                    ModSource.MODRINTH, "project", "version", "Demo", "1.0",
                    "demo.jar.disabled", List.of(URI.create(server.uri("/demo.jar"))),
                    HashVerifier.sha1(OTHER_CONTENT), null, OTHER_CONTENT.length,
                    List.of("1.21.4"), List.of("fabric"), List.of(), "", 1);

            assertThrows(IOException.class,
                    () -> download(service(), file, game, new DownloadCancellationToken()));

            assertEquals(0, server.totalRequests());
            assertEquals(List.of(), entryNames(mods));
        }
    }

    @Test
    void t20UnrelatedBaseNameCaseVariantIsPreserved() throws Exception {
        Path game = game("t20");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("Demo.jar"), FIRST_CONTENT);
        boolean caseInsensitive = isCaseInsensitive(root);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();
            if (caseInsensitive) {
                assertThrows(IOException.class, () -> download(service(), file(server,
                        "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                assertEquals(0, server.totalRequests());
                assertEquals(List.of("Demo.jar"), entryNames(mods));
            } else {
                ModDownloadResult result = download(service(), file(server,
                        "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken());
                assertEquals(mods.resolve("demo.jar"), result.path());
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(mods.resolve("demo.jar")));
                assertEquals(1, server.totalRequests());
                assertEquals(List.of("Demo.jar", "demo.jar"), entryNames(mods));
            }
            assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(mods.resolve("Demo.jar")));
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t21TargetAppearingDuringDownloadIsRejected() throws Exception {
        Path game = game("t21");
        Path mods = Files.createDirectories(game.resolve("mods"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                assertTrue(route.awaitRequest(10, TimeUnit.SECONDS));
                Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
                route.release();

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertArrayEquals(FIRST_CONTENT,
                        Files.readAllBytes(mods.resolve("demo.jar")));
                assertNoDownloadStaging(mods);
            } finally {
                route.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void t22SameContentTargetAppearingDuringDownloadIsRejected() throws Exception {
        Path game = game("t22");
        Path mods = Files.createDirectories(game.resolve("mods"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                assertTrue(route.awaitRequest(10, TimeUnit.SECONDS));
                Files.write(mods.resolve("demo.jar"), OTHER_CONTENT);
                route.release();

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(mods.resolve("demo.jar")));
                assertNoDownloadStaging(mods);
            } finally {
                route.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void t23DisabledVariantAppearingDuringDownloadIsRejected() throws Exception {
        Path game = game("t23");
        Path mods = Files.createDirectories(game.resolve("mods"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                assertTrue(route.awaitRequest(10, TimeUnit.SECONDS));
                Files.write(mods.resolve("demo.jar.disabled"), FIRST_CONTENT);
                route.release();

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertArrayEquals(FIRST_CONTENT,
                        Files.readAllBytes(mods.resolve("demo.jar.disabled")));
                assertNoDownloadStaging(mods);
            } finally {
                route.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void t24TargetDeletedDuringDownloadIsNotRecreated() throws Exception {
        Path game = game("t24");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        ExecutorService workers = Executors.newSingleThreadExecutor();
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                assertTrue(route.awaitRequest(10, TimeUnit.SECONDS));
                Files.delete(mods.resolve("demo.jar"));
                route.release();

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertNoDownloadStaging(mods);
            } finally {
                route.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void t25EqualLengthContentChangeDuringDownloadIsRejected() throws Exception {
        Path game = game("t25");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), SAME_LENGTH_A);
        ExecutorService workers = Executors.newSingleThreadExecutor();
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                assertTrue(route.awaitRequest(10, TimeUnit.SECONDS));
                Files.write(mods.resolve("demo.jar"), SAME_LENGTH_B);
                route.release();

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertArrayEquals(SAME_LENGTH_B,
                        Files.readAllBytes(mods.resolve("demo.jar")));
                assertNoDownloadStaging(mods);
            } finally {
                route.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void t26SameContentDifferentIdentityReplacementIsRejected() throws Exception {
        Path game = game("t26");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        ExecutorService workers = Executors.newSingleThreadExecutor();
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                assertTrue(route.awaitRequest(10, TimeUnit.SECONDS));
                Path replacement = Files.write(
                        mods.resolve(".replacement-demo.jar"), FIRST_CONTENT);
                Files.move(replacement, mods.resolve("demo.jar"),
                        StandardCopyOption.REPLACE_EXISTING);
                route.release();

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertArrayEquals(FIRST_CONTENT,
                        Files.readAllBytes(mods.resolve("demo.jar")));
                assertNoDownloadStaging(mods);
            } finally {
                route.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void t27TargetTurningIntoDirectoryDuringDownloadIsRejected() throws Exception {
        Path game = game("t27");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        ExecutorService workers = Executors.newSingleThreadExecutor();
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                assertTrue(route.awaitRequest(10, TimeUnit.SECONDS));
                Files.delete(mods.resolve("demo.jar"));
                Files.createDirectory(mods.resolve("demo.jar"));
                route.release();

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertTrue(Files.isDirectory(mods.resolve("demo.jar")));
                assertNoDownloadStaging(mods);
            } finally {
                route.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void t28TargetTurningIntoSymlinkDuringDownloadIsRejected() throws Exception {
        Path game = game("t28");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        Path external = Files.write(root.resolve("t28-external.bin"), OLD_CONTENT);
        ExecutorService workers = Executors.newSingleThreadExecutor();
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                assertTrue(route.awaitRequest(10, TimeUnit.SECONDS));
                Files.delete(mods.resolve("demo.jar"));
                Files.createSymbolicLink(mods.resolve("demo.jar"), external);
                route.release();

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertTrue(Files.isSymbolicLink(mods.resolve("demo.jar")));
                assertArrayEquals(OLD_CONTENT, Files.readAllBytes(external));
                assertNoDownloadStaging(mods);
            } finally {
                route.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void t29WrongSha1DoesNotOverwriteExistingTarget() throws Exception {
        Path game = game("t29");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();
            ModFile file = new ModFile(
                    ModSource.MODRINTH, "project", "version", "Demo", "1.0",
                    "demo.jar", List.of(URI.create(server.uri("/demo.jar"))),
                    HashVerifier.sha1(OLD_CONTENT), null, OTHER_CONTENT.length,
                    List.of("1.21.4"), List.of("fabric"), List.of(), "", 1);

            assertThrows(IOException.class,
                    () -> download(service(), file, game, new DownloadCancellationToken()));

            assertEquals(1, server.totalRequests());
            assertArrayEquals(FIRST_CONTENT,
                    Files.readAllBytes(mods.resolve("demo.jar")));
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t30WrongMd5DoesNotOverwriteExistingTarget() throws Exception {
        Path game = game("t30");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();
            ModFile file = new ModFile(
                    ModSource.CURSEFORGE, "project", "version", "Demo", "1.0",
                    "demo.jar", List.of(URI.create(server.uri("/demo.jar"))),
                    null, HashVerifier.md5(OLD_CONTENT), OTHER_CONTENT.length,
                    List.of("1.21.4"), List.of("fabric"), List.of(), "", 1);

            assertThrows(IOException.class,
                    () -> download(service(), file, game, new DownloadCancellationToken()));

            assertEquals(1, server.totalRequests());
            assertArrayEquals(FIRST_CONTENT,
                    Files.readAllBytes(mods.resolve("demo.jar")));
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t31DownloadExceptionPreservesExistingTarget() throws Exception {
        Path game = game("t31");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        try (TestHttpServer server = new TestHttpServer()) {
            server.routeStatus("/demo.jar", 500, new byte[0], false);
            server.start();

            assertThrows(BackendException.class, () -> download(service(), file(server,
                    "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                    new DownloadCancellationToken()));

            assertEquals(1, server.totalRequests());
            assertArrayEquals(FIRST_CONTENT,
                    Files.readAllBytes(mods.resolve("demo.jar")));
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t32PreCancelledDownloadSendsNoHttp() throws Exception {
        Path game = game("t32");
        Path mods = Files.createDirectories(game.resolve("mods"));
        DownloadCancellationToken token = new DownloadCancellationToken();
        token.cancel();
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            assertThrows(InterruptedException.class, () -> download(service(), file(server,
                    "/demo.jar", "demo.jar", OTHER_CONTENT), game, token));

            assertEquals(0, server.totalRequests());
            assertFalse(Files.exists(mods.resolve("demo.jar")));
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t33CancellationDuringDownloadDoesNotPublish() throws Exception {
        Path game = game("t33");
        Path mods = Files.createDirectories(game.resolve("mods"));
        DownloadCancellationToken token = new DownloadCancellationToken();
        ExecutorService workers = Executors.newSingleThreadExecutor();
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game, token));
                assertTrue(route.awaitRequest(10, TimeUnit.SECONDS));
                token.cancel();
                route.release();

                assertInstanceOf(InterruptedException.class, awaitFailure(future, 15));
                assertEquals(1, server.totalRequests());
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertNoDownloadStaging(mods);
            } finally {
                route.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void t34CancellationAfterDownloadCompletedDoesNotPublish() throws Exception {
        Path game = game("t34");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = mods.resolve("demo.jar");
        Files.write(target, FIRST_CONTENT);
        DownloadCancellationToken token = new DownloadCancellationToken();

        assertThrows(InterruptedException.class, () -> ModDownloadTransaction.execute(
                mods, target, "demo.jar", "Demo",
                DownloadIntegrity.of(HashVerifier.sha1(OTHER_CONTENT), null),
                OTHER_CONTENT.length, DownloadListener.NONE, token,
                staged -> {
                    Files.write(staged, OTHER_CONTENT);
                    token.cancel();
                }));

        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(target));
        assertNoDownloadStaging(mods);
    }

    @Test
    void t35TokenCancellationWhileWaitingForCommitLockExits() throws Exception {
        Path game = game("t35");
        Path mods = Files.createDirectories(game.resolve("mods"));
        DownloadCancellationToken token = new DownloadCancellationToken();
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game, token));
                assertTrue(route.awaitRequest(10, TimeUnit.SECONDS));
                held = ModDirectoryLock.acquire(mods);
                route.release();
                assertTrue(awaitLockReferenceCount(
                        mods, 2, 5, TimeUnit.SECONDS), "下载任务未登记等待提交目录锁");
                token.cancel();

                assertInstanceOf(InterruptedException.class, awaitFailure(future, 10));
                assertEquals(1, lockReferenceCount(mods));
                held.close();
                held = null;
                assertEquals(0, lockReferenceCount(mods));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertNoDownloadStaging(mods);
            } finally {
                route.release();
                if (held != null) {
                    held.close();
                }
                shutdown(workers);
            }
        }
    }

    @Test
    void t36PhysicalInterruptWhileWaitingForCommitLockExits() throws Exception {
        Path game = game("t36");
        Path mods = Files.createDirectories(game.resolve("mods"));
        DownloadCancellationToken token = new DownloadCancellationToken();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            Thread worker = new Thread(() -> {
                try {
                    download(service(), file(server, "/demo.jar", "demo.jar", OTHER_CONTENT),
                            game, token);
                } catch (Throwable thrown) {
                    failure.set(thrown);
                }
            }, "t36-download");
            try {
                worker.start();
                assertTrue(route.awaitRequest(10, TimeUnit.SECONDS));
                held = ModDirectoryLock.acquire(mods);
                route.release();
                assertTrue(awaitLockReferenceCount(
                        mods, 2, 5, TimeUnit.SECONDS), "下载任务未登记等待提交目录锁");
                worker.interrupt();
                worker.join(TimeUnit.SECONDS.toMillis(10));
                if (worker.isAlive()) {
                    worker.interrupt();
                    worker.join(TimeUnit.SECONDS.toMillis(5));
                }
                assertFalse(worker.isAlive(), "下载线程未在超时内退出");
                assertInstanceOf(InterruptedException.class, failure.get());
                assertEquals(1, lockReferenceCount(mods));
                held.close();
                held = null;
                assertEquals(0, lockReferenceCount(mods));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertNoDownloadStaging(mods);
            } finally {
                route.release();
                if (worker.isAlive()) {
                    worker.interrupt();
                    worker.join(TimeUnit.SECONDS.toMillis(5));
                }
                if (held != null) {
                    held.close();
                }
            }
        }
    }

    @Test
    void t37ForeignPartFileBesideTargetIsPreserved() throws Exception {
        Path game = game("t37");
        Path mods = Files.createDirectories(game.resolve("mods"));
        byte[] preservedPart = utf8("preserved-part");
        Files.write(mods.resolve("demo.jar.part"), preservedPart);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            ModDownloadResult result = download(service(), file(server, "/demo.jar",
                    "demo.jar", OTHER_CONTENT), game, new DownloadCancellationToken());

            assertEquals(mods.resolve("demo.jar"), result.path());
            assertArrayEquals(OTHER_CONTENT,
                    Files.readAllBytes(mods.resolve("demo.jar")));
            assertArrayEquals(preservedPart,
                    Files.readAllBytes(mods.resolve("demo.jar.part")));
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t38ForeignPartMetadataBesideTargetIsPreserved() throws Exception {
        Path game = game("t38");
        Path mods = Files.createDirectories(game.resolve("mods"));
        byte[] preservedMeta = utf8("preserved-part-meta");
        Files.write(mods.resolve("demo.jar.part.json"), preservedMeta);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            ModDownloadResult result = download(service(), file(server, "/demo.jar",
                    "demo.jar", OTHER_CONTENT), game, new DownloadCancellationToken());

            assertEquals(mods.resolve("demo.jar"), result.path());
            assertArrayEquals(preservedMeta,
                    Files.readAllBytes(mods.resolve("demo.jar.part.json")));
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t39OtherTaskAndHistoricalStagingAreNotCleaned() throws Exception {
        Path game = game("t39");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path otherDownload = Files.createDirectories(
                mods.resolve(".caml-mod-download-other-task"));
        Path otherFile = Files.write(otherDownload.resolve("download.jar"), FIRST_CONTENT);
        Path history = Files.createDirectories(mods.resolve(".caml-mod-update-history"));
        Path historyFile = Files.write(history.resolve("keep.part"), OTHER_CONTENT);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            download(service(), file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                    new DownloadCancellationToken());

            assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(otherFile));
            assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(historyFile));
            assertEquals(List.of(".caml-mod-download-other-task",
                    ".caml-mod-update-history", "demo.jar"), entryNames(mods));
        }
    }

    @Test
    void t40ReturnedPathIsFinalPathNotStagingPath() throws Exception {
        Path game = game("t40");
        Path mods = Files.createDirectories(game.resolve("mods"));
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            ModDownloadResult result = download(service(), file(server, "/demo.jar",
                    "demo.jar", OTHER_CONTENT), game, new DownloadCancellationToken());

            assertInstanceOf(DownloadedFile.class, result);
            assertEquals(mods.resolve("demo.jar"), result.path());
            assertFalse(result.path().startsWith(mods.resolve(".caml-mod-download-")));
            assertTrue(Files.isRegularFile(result.path()));
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t41DownloadProgressCallbackRunsWithoutDirectoryLock() throws Exception {
        Path game = game("t41");
        Path mods = Files.createDirectories(game.resolve("mods"));
        AtomicInteger progressEvents = new AtomicInteger();
        AtomicBoolean lockHeldDuringCallback = new AtomicBoolean();
        DownloadListener listener = progress -> {
            progressEvents.incrementAndGet();
            if (lockReferenceCount(mods) != 0) {
                lockHeldDuringCallback.set(true);
            }
        };
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            download(service(), file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                    listener, new DownloadCancellationToken());

            assertTrue(progressEvents.get() > 0, "下载进度回调应至少触发一次");
            assertFalse(lockHeldDuringCallback.get(), "下载进度回调不得持有目录锁");
            assertEquals(0, lockReferenceCount(mods));
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t42CacheHitProgressCallbackRunsWithoutDirectoryLock() throws Exception {
        Path game = game("t42");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), OLD_CONTENT);
        AtomicInteger progressEvents = new AtomicInteger();
        AtomicBoolean lockHeldDuringCallback = new AtomicBoolean();
        DownloadListener listener = progress -> {
            progressEvents.incrementAndGet();
            if (lockReferenceCount(mods) != 0) {
                lockHeldDuringCallback.set(true);
            }
        };
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OLD_CONTENT, false);
            server.start();

            download(service(), file(server, "/demo.jar", "demo.jar", OLD_CONTENT), game,
                    listener, new DownloadCancellationToken());

            assertEquals(1, progressEvents.get(), "缓存命中应产生一次完成进度");
            assertFalse(lockHeldDuringCallback.get(), "缓存命中回调不得持有目录锁");
            assertEquals(0, server.totalRequests());
            assertEquals(0, lockReferenceCount(mods));
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t43OwnStagingIsCleanedLeavingNoExtraFiles() throws Exception {
        Path game = game("t43");
        Path mods = Files.createDirectories(game.resolve("mods"));
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            download(service(), file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                    new DownloadCancellationToken());

            assertEquals(List.of("demo.jar"), entryNames(mods));
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t44AttributeReadFailureIsRejectedConservatively() throws Exception {
        Path base = Files.createDirectories(root.resolve("t44"));
        Path blockingFile = Files.write(base.resolve("not-a-directory"), FIRST_CONTENT);
        Path modsDirectory = blockingFile.resolve("mods");
        AtomicInteger stageCalls = new AtomicInteger();

        assertThrows(IOException.class, () -> ModDownloadTransaction.execute(
                modsDirectory,
                modsDirectory.resolve("demo.jar"),
                "demo.jar",
                "Demo",
                DownloadIntegrity.of(HashVerifier.sha1(OTHER_CONTENT), null),
                OTHER_CONTENT.length,
                DownloadListener.NONE,
                new DownloadCancellationToken(),
                staged -> stageCalls.incrementAndGet()));

        assertEquals(0, stageCalls.get());
        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(blockingFile));
    }

    @Test
    void t45RepeatedDownloadsLeaveDirectoryLockReferencesAtZero() throws Exception {
        Path game = game("t45");
        Path mods = Files.createDirectories(game.resolve("mods"));
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", FIRST_CONTENT, false);
            server.route("/other.jar", OTHER_CONTENT, false);
            server.start();

            download(service(), file(server, "/demo.jar", "demo.jar", FIRST_CONTENT), game,
                    new DownloadCancellationToken());
            assertEquals(0, lockReferenceCount(mods));
            assertDirectoryLockFree(mods);

            download(service(), file(server, "/other.jar", "other.jar", OTHER_CONTENT), game,
                    new DownloadCancellationToken());
            assertEquals(0, lockReferenceCount(mods));
            assertDirectoryLockFree(mods);
            assertNoDownloadStaging(mods);
        }
    }

    @Test
    void t49CreateOnlyRejectsTargetAppearingBeforePublish() throws Exception {
        Path game = game("t49");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path destination = mods.resolve("demo.jar");
        Files.write(destination, FIRST_CONTENT);
        Path staged = Files.write(root.resolve("t49-staged.jar"), OTHER_CONTENT);

        assertThrows(IOException.class,
                () -> ModDownloadTransaction.publishCreateOnly(staged, destination));

        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(destination));
        assertTrue(Files.exists(staged), "createOnly 失败不得消耗暂存文件");
    }

    @Test
    void t50CleanupFailureAfterPublishKeepsPublishedTarget() throws Exception {
        Path game = game("t50");
        Path mods = Files.createDirectories(game.resolve("mods"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                assertTrue(route.awaitRequest(10, TimeUnit.SECONDS));
                Path staging = singleStagingDirectory(mods);
                Path foreign = Files.write(staging.resolve("foreign.tmp"), FIRST_CONTENT);
                route.release();

                ModDownloadResult result = future.get(15, TimeUnit.SECONDS);
                assertEquals(mods.resolve("demo.jar"), result.path());
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(mods.resolve("demo.jar")));
                assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(foreign));
            } finally {
                route.release();
                shutdown(workers);
            }
        }
    }

    private void assertDisabledVariantBlocks(String name, String variantName) throws Exception {
        Path game = game(name);
        Path mods = Files.createDirectories(game.resolve("mods"));
        byte[] preserved = utf8("preserved-" + name);
        Files.write(mods.resolve(variantName), preserved);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            assertThrows(IOException.class, () -> download(service(), file(server,
                    "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                    new DownloadCancellationToken()));

            assertEquals(0, server.totalRequests());
            assertEquals(List.of(variantName), entryNames(mods));
            assertArrayEquals(preserved, Files.readAllBytes(mods.resolve(variantName)));
            assertNoDownloadStaging(mods);
        }
    }

    private Path game(String name) throws IOException {
        return Files.createDirectories(root.resolve(name).resolve("game"));
    }

    private ModService service() {
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        return new ModService(
                new ModrinthClient(client, URI.create("https://example.invalid/v2/")),
                new CurseForgeClient(client, URI.create("https://example.invalid/v1/"), ""),
                new FileDownloader(client, 1));
    }

    private static ModFile file(TestHttpServer server, String path, String fileName,
                                byte[] content) {
        return new ModFile(
                ModSource.MODRINTH, "project", "version", "Demo", "1.0",
                fileName, List.of(URI.create(server.uri(path))),
                HashVerifier.sha1(content), null, content.length,
                List.of("1.21.4"), List.of("fabric"), List.of(), "", 1);
    }

    private static ModDownloadResult download(
            ModService service,
            ModFile file,
            Path game,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        return download(service, file, game, DownloadListener.NONE, token);
    }

    private static ModDownloadResult download(
            ModService service,
            ModFile file,
            Path game,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        return service.download(file, ModContentType.MOD, game, "A",
                VersionIsolationMode.NONE, listener, token);
    }

    private static Throwable awaitFailure(Future<ModDownloadResult> future, long timeoutSeconds)
            throws Exception {
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> future.get(timeoutSeconds, TimeUnit.SECONDS));
        return failure.getCause();
    }

    private static List<String> entryNames(Path directory) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    private static void assertNoDownloadStaging(Path modsDirectory) throws IOException {
        for (String name : entryNames(modsDirectory)) {
            assertFalse(name.startsWith(".caml-mod-download-"),
                    "残留普通下载暂存: " + name);
            assertFalse(name.startsWith(".caml-atomic-"),
                    "残留原子临时文件: " + name);
        }
    }

    private static void assertDirectoryLockFree(Path modsDirectory)
            throws IOException, InterruptedException {
        try (ModDirectoryLock ignored = ModDirectoryLock.acquire(
                modsDirectory, Duration.ZERO)) {
            // 能立即获取说明当前没有其他持有者。
        }
        assertEquals(0, lockReferenceCount(modsDirectory));
    }

    private static Path singleStagingDirectory(Path modsDirectory) throws IOException {
        try (Stream<Path> entries = Files.list(modsDirectory)) {
            List<Path> staging = entries
                    .filter(Files::isDirectory)
                    .filter(path -> path.getFileName().toString()
                            .startsWith(".caml-mod-download-"))
                    .toList();
            assertEquals(1, staging.size(), "应恰好存在一个本次下载暂存目录");
            return staging.getFirst();
        }
    }

    private static boolean isCaseInsensitive(Path directory) throws IOException {
        Path probe = Files.createTempFile(directory, "case-probe-", ".tmp");
        try {
            String name = probe.getFileName().toString();
            String upper = name.toUpperCase(Locale.ROOT);
            return !name.equals(upper)
                    && Files.exists(directory.resolve(upper), LinkOption.NOFOLLOW_LINKS);
        } finally {
            Files.deleteIfExists(probe);
        }
    }

    private static int lockReferenceCount(Path modsDirectory) {
        try {
            Method method = ModDirectoryLock.class.getDeclaredMethod(
                    "referenceCount", Path.class);
            method.setAccessible(true);
            return (Integer) method.invoke(null, modsDirectory);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("无法查询 ModDirectoryLock 引用计数", failure);
        }
    }

    private static boolean awaitLockReferenceCount(Path modsDirectory, int expected,
                                                   long timeout, TimeUnit unit) {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (lockReferenceCount(modsDirectory) < expected) {
            if (System.nanoTime() - deadline >= 0) {
                return false;
            }
            Thread.onSpinWait();
        }
        return true;
    }

    private static void shutdown(ExecutorService executor) throws InterruptedException {
        executor.shutdownNow();
        assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS),
                "测试执行器未在超时内结束");
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static final class Route {
        private final int status;
        private final byte[] body;
        private final boolean gated;
        private final CountDownLatch requestArrived = new CountDownLatch(1);
        private final CountDownLatch releaseResponse = new CountDownLatch(1);
        private final CountDownLatch completed = new CountDownLatch(1);

        Route(int status, byte[] body, boolean gated) {
            this.status = status;
            this.body = body;
            this.gated = gated;
            if (!gated) {
                releaseResponse.countDown();
            }
        }

        void release() {
            releaseResponse.countDown();
        }

        boolean awaitRequest(long timeout, TimeUnit unit) throws InterruptedException {
            return requestArrived.await(timeout, unit);
        }
    }

    private static final class TestHttpServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor;
        private final Map<String, Route> routes = new ConcurrentHashMap<>();
        private final AtomicInteger totalRequests = new AtomicInteger();
        private final AtomicReference<Throwable> handlerFailure = new AtomicReference<>();

        TestHttpServer() throws IOException {
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.executor = Executors.newFixedThreadPool(4,
                    runnable -> new Thread(runnable, "mod-download-transaction-test-http"));
            this.server.setExecutor(executor);
        }

        Route route(String path, byte[] body, boolean gated) {
            return routeStatus(path, 200, body, gated);
        }

        Route routeStatus(String path, int status, byte[] body, boolean gated) {
            Route route = new Route(status, body, gated);
            routes.put(path, route);
            server.createContext(path, exchange -> handle(route, exchange));
            return route;
        }

        void start() {
            server.start();
        }

        String uri(String path) {
            return "http://127.0.0.1:" + server.getAddress().getPort() + path;
        }

        int totalRequests() {
            return totalRequests.get();
        }

        private void handle(Route route, HttpExchange exchange) {
            try {
                totalRequests.incrementAndGet();
                route.requestArrived.countDown();
                if (route.gated && !route.releaseResponse.await(15, TimeUnit.SECONDS)) {
                    throw new IOException("等待释放 HTTP 响应超时");
                }
                if (route.status >= 400) {
                    exchange.sendResponseHeaders(route.status, -1);
                } else {
                    exchange.sendResponseHeaders(route.status, route.body.length);
                    try (OutputStream output = exchange.getResponseBody()) {
                        output.write(route.body);
                    }
                }
                route.completed.countDown();
            } catch (Throwable failure) {
                handlerFailure.compareAndSet(null, failure);
            } finally {
                exchange.close();
            }
        }

        @Override
        public void close() throws IOException {
            for (Route route : routes.values()) {
                route.release();
            }
            server.stop(0);
            executor.shutdownNow();
            try {
                if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                    throw new IOException("HTTP 执行器未在超时内结束");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("等待 HTTP 执行器结束被中断", e);
            }
        }
    }
}
