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
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.TestAbortedException;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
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
import static org.junit.jupiter.api.Assertions.assertSame;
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
        requireSymbolicLinks(root.resolve("capability-symlink-t09"));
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
        requireSymbolicLinks(root.resolve("capability-symlink-t10"));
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
        requireSymbolicLinks(root.resolve("capability-symlink-t11"));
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
        requireDistinctDisabledCaseEntries(root.resolve("capability-case-t16"));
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
        requireSymbolicLinks(root.resolve("capability-symlink-t18"));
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
        requireSymbolicLinks(root.resolve("capability-symlink-t28"));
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

    @Test
    void t52ReplacedStagingDirectoryIsRejectedAndForeignPreserved() throws Exception {
        Path game = game("t52");
        Path mods = Files.createDirectories(game.resolve("mods"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path saved = mods.resolve("saved-staging-t52");
                Files.move(staging, saved);
                Path foreignDirectory = Files.createDirectory(staging);
                Path originalDownloaded = saved.resolve("download.jar");
                Path foreignFile = foreignDirectory.resolve("download.jar");
                Files.createLink(foreignFile, originalDownloaded);
                assertTrue(Files.isRegularFile(originalDownloaded));
                assertEquals(fileKey(originalDownloaded), fileKey(foreignFile));
                held.close();
                held = null;

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")), "不得发布外来文件");
                assertTrue(Files.isDirectory(foreignDirectory), "外来目录必须保留");
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(foreignFile));
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(originalDownloaded));
                assertEquals(List.of("download.jar"), entryNames(foreignDirectory));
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
    void t52bForeignDownloadWithDifferentIdentityIsRejectedAndPreserved() throws Exception {
        Path game = game("t52b");
        Path mods = Files.createDirectories(game.resolve("mods"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path saved = mods.resolve("saved-staging-t52b");
                Files.move(staging, saved);
                Path foreignDirectory = Files.createDirectory(staging);
                Path foreignFile = Files.write(
                        foreignDirectory.resolve("download.jar"), OTHER_CONTENT);
                Path originalDownloaded = saved.resolve("download.jar");
                assertTrue(Files.isRegularFile(originalDownloaded));
                Object originalKey = fileKey(originalDownloaded);
                Object foreignKey = fileKey(foreignFile);
                if (originalKey != null || foreignKey != null) {
                    assertFalse(Objects.equals(originalKey, foreignKey),
                            "独立外来文件应具有不同 fileKey");
                }
                held.close();
                held = null;

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")), "不得发布外来文件");
                assertTrue(Files.isDirectory(foreignDirectory), "外来目录必须保留");
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(foreignFile));
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(originalDownloaded));
                assertEquals(List.of("download.jar"), entryNames(foreignDirectory));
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
    void t55StagedFileReplacedBySameContentDifferentIdentityIsRejected() throws Exception {
        Path game = game("t55");
        Path mods = Files.createDirectories(game.resolve("mods"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path stagedFile = staging.resolve("download.jar");
                Object beforeKey = fileKey(stagedFile);
                Path saved = Files.move(stagedFile, staging.resolve("saved-download.jar"));
                Path replacement = Files.write(stagedFile, OTHER_CONTENT);
                Object afterKey = fileKey(replacement);
                if (beforeKey != null || afterKey != null) {
                    assertFalse(Objects.equals(beforeKey, afterKey),
                            "测试夹具未产生不同 fileKey");
                }
                held.close();
                held = null;

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(saved));
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(replacement));
                assertEquals(List.of("download.jar", "saved-download.jar"),
                        entryNames(staging));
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
    void t56StagedFileReplacedByDifferentContentIsRejectedAndPreserved() throws Exception {
        Path game = game("t56");
        Path mods = Files.createDirectories(game.resolve("mods"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path stagedFile = staging.resolve("download.jar");
                Path saved = Files.move(stagedFile, mods.resolve("saved-download-t56.jar"));
                Path replacement = Files.write(stagedFile, FIRST_CONTENT);
                held.close();
                held = null;

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(saved));
                assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(replacement));
                assertEquals(List.of("download.jar"), entryNames(staging));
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
    void t61StagedFileReplacedThenCancelledPreservesForeign() throws Exception {
        Path game = game("t61");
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
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path stagedFile = staging.resolve("download.jar");
                Path saved = Files.move(stagedFile, mods.resolve("saved-download-t61.jar"));
                Path replacement = Files.write(stagedFile, OTHER_CONTENT);
                token.cancel();
                held.close();
                held = null;

                assertInstanceOf(InterruptedException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(saved));
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(replacement));
                assertTrue(Files.isDirectory(staging));
                assertEquals(List.of("download.jar"), entryNames(staging));
                assertEquals(0, lockReferenceCount(mods));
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
    void t63ForeignTargetIdentityIsNotDeleted() throws Exception {
        Path game = game("t63");
        Path mods = Files.createDirectories(game.resolve("mods"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path foreign = Files.write(staging.resolve("target-identity"),
                        utf8("foreign-identity"));
                held.close();
                held = null;

                ModDownloadResult result = future.get(15, TimeUnit.SECONDS);
                assertEquals(mods.resolve("demo.jar"), result.path());
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(mods.resolve("demo.jar")));
                assertArrayEquals(utf8("foreign-identity"), Files.readAllBytes(foreign));
                assertTrue(Files.isDirectory(staging));
                assertEquals(List.of("target-identity"), entryNames(staging));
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
    void t68ForeignPartMetadataAfterDownloadCancelIsNotDeleted() throws Exception {
        Path game = game("t68");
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
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path foreign = Files.write(staging.resolve("download.jar.part.json"),
                        utf8("foreign-part-metadata"));
                token.cancel();
                held.close();
                held = null;

                assertInstanceOf(InterruptedException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertArrayEquals(utf8("foreign-part-metadata"), Files.readAllBytes(foreign));
                assertFalse(Files.exists(staging.resolve("download.jar")),
                        "本次任务下载文件应被清理");
                assertTrue(Files.isDirectory(staging));
                assertEquals(List.of("download.jar.part.json"), entryNames(staging));
                assertEquals(0, lockReferenceCount(mods));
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
    void t51NormalStagingDirectoryIdentityRecheckSucceeds() throws Exception {
        Path game = game("t51");
        Path mods = Files.createDirectories(game.resolve("mods"));
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            ModDownloadResult result = download(service(), file(server, "/demo.jar",
                    "demo.jar", OTHER_CONTENT), game, new DownloadCancellationToken());

            assertEquals(mods.resolve("demo.jar"), result.path());
            assertArrayEquals(OTHER_CONTENT,
                    Files.readAllBytes(mods.resolve("demo.jar")));
            assertEquals(List.of("demo.jar"), entryNames(mods));
            assertEquals(0, lockReferenceCount(mods));
        }
    }

    @Test
    void t53StagingDirectoryReplacedBySymlinkIsRejected() throws Exception {
        Path game = game("t53");
        Path mods = Files.createDirectories(game.resolve("mods"));
        requireSymbolicLinks(root.resolve("capability-symlink-t53"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path saved = mods.resolve("saved-staging-t53");
                Files.move(staging, saved);
                Files.createSymbolicLink(staging, saved);
                held.close();
                held = null;

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertTrue(Files.isSymbolicLink(staging));
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(saved.resolve("download.jar")));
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
    void t54StagingDirectoryRemovedAndRecreatedEmptyIsRejected() throws Exception {
        Path game = game("t54");
        Path mods = Files.createDirectories(game.resolve("mods"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path saved = mods.resolve("saved-staging-t54");
                Files.move(staging, saved);
                Files.createDirectory(staging);
                held.close();
                held = null;

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertEquals(List.of(), entryNames(staging));
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(saved.resolve("download.jar")));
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
    void t57StagedFileReplacedBySameLengthDifferentContentIsRejected() throws Exception {
        Path game = game("t57");
        Path mods = Files.createDirectories(game.resolve("mods"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", SAME_LENGTH_A, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", SAME_LENGTH_A), game,
                        new DownloadCancellationToken()));
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path stagedFile = staging.resolve("download.jar");
                Path saved = Files.move(stagedFile, mods.resolve("saved-download-t57.jar"));
                Path replacement = Files.write(stagedFile, SAME_LENGTH_B);
                held.close();
                held = null;

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertArrayEquals(SAME_LENGTH_A, Files.readAllBytes(saved));
                assertArrayEquals(SAME_LENGTH_B, Files.readAllBytes(replacement));
                assertEquals(List.of("download.jar"), entryNames(staging));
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
    void t58StagedFileReplacedByDirectoryIsRejected() throws Exception {
        Path game = game("t58");
        Path mods = Files.createDirectories(game.resolve("mods"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path stagedFile = staging.resolve("download.jar");
                Path saved = Files.move(stagedFile, mods.resolve("saved-download-t58.jar"));
                Files.createDirectory(stagedFile);
                held.close();
                held = null;

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertTrue(Files.isDirectory(stagedFile));
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(saved));
                assertEquals(List.of("download.jar"), entryNames(staging));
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
    void t59StagedFileReplacedBySymlinkIsRejected() throws Exception {
        Path game = game("t59");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path external = Files.write(root.resolve("t59-external.bin"), OTHER_CONTENT);
        requireSymbolicLinks(root.resolve("capability-symlink-t59"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path stagedFile = staging.resolve("download.jar");
                Path saved = Files.move(stagedFile, mods.resolve("saved-download-t59.jar"));
                Files.createSymbolicLink(stagedFile, external);
                held.close();
                held = null;

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertTrue(Files.isSymbolicLink(stagedFile));
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(external));
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(saved));
                assertEquals(List.of("download.jar"), entryNames(staging));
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
    void t60StagedFileReplacedByDanglingSymlinkIsRejected() throws Exception {
        Path game = game("t60");
        Path mods = Files.createDirectories(game.resolve("mods"));
        requireSymbolicLinks(root.resolve("capability-symlink-t60"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path stagedFile = staging.resolve("download.jar");
                Path saved = Files.move(stagedFile, mods.resolve("saved-download-t60.jar"));
                Files.createSymbolicLink(stagedFile, mods.resolve("missing-t60.jar"));
                held.close();
                held = null;

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertTrue(Files.isSymbolicLink(stagedFile));
                assertFalse(Files.exists(stagedFile));
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(saved));
                assertEquals(List.of("download.jar"), entryNames(staging));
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
    void t62StagedFileReplacedBySymlinkThenCancelledPreservesLink() throws Exception {
        Path game = game("t62");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path external = Files.write(root.resolve("t62-external.bin"), OTHER_CONTENT);
        DownloadCancellationToken token = new DownloadCancellationToken();
        requireSymbolicLinks(root.resolve("capability-symlink-t62"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game, token));
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path stagedFile = staging.resolve("download.jar");
                Path saved = Files.move(stagedFile, mods.resolve("saved-download-t62.jar"));
                Files.createSymbolicLink(stagedFile, external);
                token.cancel();
                held.close();
                held = null;

                assertInstanceOf(InterruptedException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertTrue(Files.isSymbolicLink(stagedFile));
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(external));
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(saved));
                assertTrue(Files.isDirectory(staging));
                assertEquals(List.of("download.jar"), entryNames(staging));
                assertEquals(0, lockReferenceCount(mods));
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
    void t67ForeignPartAppearingAfterDownloadIsNotDeleted() throws Exception {
        Path game = game("t67");
        Path mods = Files.createDirectories(game.resolve("mods"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path foreign = Files.write(staging.resolve("download.jar.part"),
                        utf8("foreign-part"));
                held.close();
                held = null;

                ModDownloadResult result = future.get(15, TimeUnit.SECONDS);
                assertEquals(mods.resolve("demo.jar"), result.path());
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(mods.resolve("demo.jar")));
                assertArrayEquals(utf8("foreign-part"), Files.readAllBytes(foreign));
                assertTrue(Files.isDirectory(staging));
                assertEquals(List.of("download.jar.part"), entryNames(staging));
                assertEquals(0, lockReferenceCount(mods));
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
    void t69UnknownStagingDirectoryEntryIsPreserved() throws Exception {
        Path game = game("t69");
        Path mods = Files.createDirectories(game.resolve("mods"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path foreignDir = Files.createDirectory(staging.resolve("foreign-dir"));
                Path foreignFile = Files.write(foreignDir.resolve("keep.txt"), FIRST_CONTENT);
                held.close();
                held = null;

                ModDownloadResult result = future.get(15, TimeUnit.SECONDS);
                assertEquals(mods.resolve("demo.jar"), result.path());
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(mods.resolve("demo.jar")));
                assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(foreignFile));
                assertTrue(Files.isDirectory(staging));
                assertEquals(List.of("foreign-dir"), entryNames(staging));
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
    void t65CreateIdentityLinkExistingTargetPropagatesFileAlreadyExistsException()
            throws Exception {
        Path base = Files.createDirectories(root.resolve("t65"));
        Path target = Files.write(base.resolve("target.jar"), FIRST_CONTENT);
        Path existing = Files.write(base.resolve("target-identity"), OTHER_CONTENT);

        FileAlreadyExistsException failure = assertThrows(
                FileAlreadyExistsException.class,
                () -> ModDownloadTransaction.createIdentityLink(existing, target));

        assertEquals(FileAlreadyExistsException.class, failure.getClass());
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(existing));
        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(target));
    }

    @Test
    void t76FileSystemExceptionUnsupportedReasonIsClassifiedTrue() {
        assertTrue(ModDownloadTransaction.isHardLinkUnsupported(
                new FileSystemException("source", "target", "Operation not supported")));
        assertTrue(ModDownloadTransaction.isHardLinkUnsupported(
                new FileSystemException("source", "target", "Function not implemented")));
    }

    @Test
    void t77AccessDeniedWithUnsupportedReasonIsClassifiedFalse() {
        FileSystemException failure = new AccessDeniedException(
                "source", "target", "Operation not supported");
        assertFalse(ModDownloadTransaction.isHardLinkUnsupported(failure));
    }

    @Test
    void t78FileAlreadyExistsWithUnsupportedReasonIsClassifiedFalse() {
        FileSystemException failure = new FileAlreadyExistsException(
                "source", "target", "Operation not supported");
        assertFalse(ModDownloadTransaction.isHardLinkUnsupported(failure));
    }

    @Test
    void t79NoSuchFileWithUnsupportedReasonIsClassifiedFalse() {
        FileSystemException failure = new NoSuchFileException(
                "source", "target", "Operation not supported");
        assertFalse(ModDownloadTransaction.isHardLinkUnsupported(failure));
    }

    @Test
    void t80UnsupportedPathWithOrdinaryReasonIsClassifiedFalse() {
        FileSystemException failure = new FileSystemException(
                "/tmp/unsupported-path", null, "Input/output error");
        assertFalse(ModDownloadTransaction.isHardLinkUnsupported(failure));
    }

    @Test
    void t81BlankAndUnknownReasonAreClassifiedFalse() {
        assertFalse(ModDownloadTransaction.isHardLinkUnsupported(
                new FileSystemException("source", "target", "   ")));
        assertFalse(ModDownloadTransaction.isHardLinkUnsupported(
                new FileSystemException("source", "target", "Unknown reason")));
    }

    @Test
    void t82SymlinkProbeSucceedsWhenSupported() throws Exception {
        Path parent = Files.createDirectories(root.resolve("t82"));
        requireSymbolicLinks(parent);
        assertEquals(List.of(), entryNames(parent));
    }

    @Test
    void t83SymlinkProbeAccessDeniedSkipsConditionally() throws Exception {
        Path parent = Files.createDirectories(root.resolve("t83"));
        assertThrows(TestAbortedException.class, () -> ensureSymbolicLinkSupport(
                parent,
                (link, target) -> {
                    throw new AccessDeniedException(link.toString());
                }));
        assertEquals(List.of(), entryNames(parent));
    }

    @Test
    void t84SymlinkProbeOrdinaryIOExceptionIsNotSkipped() throws Exception {
        Path parent = Files.createDirectories(root.resolve("t84"));
        IOException expected = new IOException("ordinary symlink probe failure");

        IOException thrown = assertThrows(IOException.class,
                () -> ensureSymbolicLinkSupport(parent, (link, target) -> {
                    throw expected;
                }));

        assertSame(expected, thrown);
        assertEquals(List.of(), entryNames(parent));
    }

    @Test
    void t85CaseSensitiveProbeDetectsDistinctEntries() throws Exception {
        Path probe = Files.createDirectories(root.resolve("t85"));
        requireDistinctDisabledCaseEntries(probe);
        assertTrue(hasDistinctDisabledCaseEntries(probe));
        assertEquals(2, entryNames(probe).size());
    }

    @Test
    void t86CaseInsensitiveCapabilityIsDetectedFromDirectoryEnumeration() throws Exception {
        Path probe = Files.createDirectories(root.resolve("t86"));
        Files.write(probe.resolve("demo.jar.disabled"), OLD_CONTENT);
        Files.write(probe.resolve("demo.jar.DISABLED"), FIRST_CONTENT);

        if (hasDistinctDisabledCaseEntries(probe)) {
            assertEquals(2, entryNames(probe).size());
        } else {
            assertEquals(1, entryNames(probe).size(),
                    "大小写不敏感文件系统只能保留一个真实目录条目");
        }
    }

    @Test
    void t64ReplacedTargetIdentityIsNotDeleted() throws Exception {
        requireNoFileKey(root.resolve("capability-nofilekey-t64"));
        Path game = game("t64");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path identity = staging.resolve("target-identity");
                assertTrue(Files.isRegularFile(identity), "目标 fileKey 缺失时应创建身份凭据");
                Path saved = Files.move(identity,
                        mods.resolve("saved-target-identity-t64"));
                Path replacement = Files.write(identity, utf8("foreign-identity"));
                held.close();
                held = null;

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertArrayEquals(FIRST_CONTENT,
                        Files.readAllBytes(mods.resolve("demo.jar")));
                assertArrayEquals(utf8("foreign-identity"), Files.readAllBytes(replacement));
                assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(saved));
                assertTrue(Files.isRegularFile(replacement));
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
    void t66TargetIdentityIsCleanedAfterLegalReplace() throws Exception {
        requireNoFileKey(root.resolve("capability-nofilekey-t66"));
        Path game = game("t66");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            ModDownloadResult result = download(service(), file(server, "/demo.jar",
                    "demo.jar", OTHER_CONTENT), game, new DownloadCancellationToken());

            assertEquals(mods.resolve("demo.jar"), result.path());
            assertArrayEquals(OTHER_CONTENT,
                    Files.readAllBytes(mods.resolve("demo.jar")));
            assertEquals(List.of("demo.jar"), entryNames(mods));
            assertEquals(0, lockReferenceCount(mods));
        }
    }

    @Test
    void t70MissingDirectoryFileKeyNormalDownloadSucceeds() throws Exception {
        requireNoFileKey(root.resolve("capability-nofilekey-t70"));
        Path game = game("t70");
        Path mods = Files.createDirectories(game.resolve("mods"));
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            ModDownloadResult result = download(service(), file(server, "/demo.jar",
                    "demo.jar", OTHER_CONTENT), game, new DownloadCancellationToken());

            assertEquals(mods.resolve("demo.jar"), result.path());
            assertArrayEquals(OTHER_CONTENT,
                    Files.readAllBytes(mods.resolve("demo.jar")));
            assertEquals(List.of("demo.jar"), entryNames(mods));
            assertEquals(0, lockReferenceCount(mods));
        }
    }

    @Test
    void t71MissingDirectoryFileKeyReplacedDirectoryIsRejected() throws Exception {
        requireNoFileKey(root.resolve("capability-nofilekey-t71"));
        Path game = game("t71");
        Path mods = Files.createDirectories(game.resolve("mods"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            try {
                Future<ModDownloadResult> future = workers.submit(() -> download(service(),
                        file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path saved = mods.resolve("saved-staging-t71");
                Files.move(staging, saved);
                Path foreignDirectory = Files.createDirectory(staging);
                Path foreignFile = foreignDirectory.resolve("download.jar");
                Files.createLink(foreignFile, saved.resolve("download.jar"));
                try (Stream<Path> savedEntries = Files.list(saved)) {
                    for (Path entry : savedEntries.toList()) {
                        String name = entry.getFileName().toString();
                        if (name.startsWith("download-identity-")) {
                            Files.createLink(foreignDirectory.resolve(name), entry);
                        }
                    }
                }
                held.close();
                held = null;

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertTrue(Files.isDirectory(foreignDirectory));
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(foreignFile));
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(saved.resolve("download.jar")));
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
    void t72MissingDirectoryFileKeyReplacedDirectoryCancelPreservesForeign() throws Exception {
        requireNoFileKey(root.resolve("capability-nofilekey-t72"));
        Path game = game("t72");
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
                held = holdCommitWindow(mods, route);
                Path staging = singleStagingDirectory(mods);
                Path saved = mods.resolve("saved-staging-t72");
                Files.move(staging, saved);
                Path foreignDirectory = Files.createDirectory(staging);
                Path foreignFile = foreignDirectory.resolve("download.jar");
                Files.createLink(foreignFile, saved.resolve("download.jar"));
                try (Stream<Path> savedEntries = Files.list(saved)) {
                    for (Path entry : savedEntries.toList()) {
                        String name = entry.getFileName().toString();
                        if (name.startsWith("download-identity-")) {
                            Files.createLink(foreignDirectory.resolve(name), entry);
                        }
                    }
                }
                token.cancel();
                held.close();
                held = null;

                assertInstanceOf(InterruptedException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertTrue(Files.isDirectory(foreignDirectory));
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(foreignFile));
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(saved.resolve("download.jar")));
                assertEquals(0, lockReferenceCount(mods));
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
    void t73MissingTargetFileKeyHardLinkProtectionIsPreserved() throws Exception {
        requireNoFileKey(root.resolve("capability-nofilekey-t73"));
        Path game = game("t73");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            ModDownloadResult result = download(service(), file(server, "/demo.jar",
                    "demo.jar", OTHER_CONTENT), game, new DownloadCancellationToken());

            assertEquals(mods.resolve("demo.jar"), result.path());
            assertArrayEquals(OTHER_CONTENT,
                    Files.readAllBytes(mods.resolve("demo.jar")));
            assertEquals(List.of("demo.jar"), entryNames(mods));
            assertEquals(0, lockReferenceCount(mods));
        }
    }

    @Test
    void t74MissingStagedFileKeyHardLinkIdentityIsPreserved() throws Exception {
        requireNoFileKey(root.resolve("capability-nofilekey-t74"));
        requireHardLinks(root.resolve("capability-hardlink-t74"));
        Path game = game("t74");
        Path mods = Files.createDirectories(game.resolve("mods"));
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            ModDownloadResult result = download(service(), file(server, "/demo.jar",
                    "demo.jar", OTHER_CONTENT), game, new DownloadCancellationToken());

            assertEquals(mods.resolve("demo.jar"), result.path());
            assertArrayEquals(OTHER_CONTENT,
                    Files.readAllBytes(mods.resolve("demo.jar")));
            assertEquals(List.of("demo.jar"), entryNames(mods));
            assertEquals(0, lockReferenceCount(mods));
        }
    }

    @Test
    void t75MissingAllFileKeysNormalPathSucceeds() throws Exception {
        requireNoFileKey(root.resolve("capability-nofilekey-t75"));
        Path game = game("t75");
        Path mods = Files.createDirectories(game.resolve("mods"));
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            ModDownloadResult result = download(service(), file(server, "/demo.jar",
                    "demo.jar", OTHER_CONTENT), game, new DownloadCancellationToken());

            assertEquals(mods.resolve("demo.jar"), result.path());
            assertArrayEquals(OTHER_CONTENT,
                    Files.readAllBytes(mods.resolve("demo.jar")));
            assertEquals(List.of("demo.jar"), entryNames(mods));
            assertEquals(0, lockReferenceCount(mods));
        }
    }

    @Test
    void t75bMissingFileKeyHardLinkUnsupportedConservativelyRejects() throws Exception {
        requireNoFileKey(root.resolve("capability-nofilekey-t75b"));
        requireNoHardLinks(root.resolve("capability-hardlink-t75b"));
        Path game = game("t75b");
        Path mods = Files.createDirectories(game.resolve("mods"));
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            assertThrows(IOException.class, () -> download(service(), file(server,
                    "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                    new DownloadCancellationToken()));

            assertFalse(Files.exists(mods.resolve("demo.jar")));
            assertEquals(0, lockReferenceCount(mods));
        }
    }

    @Test
    void t87NormalDownloadSerialReplaceAndCacheHitRemainValid() throws Exception {
        Path game = game("t87");
        Path mods = Files.createDirectories(game.resolve("mods"));
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/first.jar", FIRST_CONTENT, false);
            server.route("/other.jar", OTHER_CONTENT, false);
            server.start();

            download(service(), file(server, "/first.jar", "demo.jar", FIRST_CONTENT),
                    game, new DownloadCancellationToken());
            assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(mods.resolve("demo.jar")));
            assertEquals(1, server.totalRequests());

            download(service(), file(server, "/other.jar", "demo.jar", OTHER_CONTENT),
                    game, new DownloadCancellationToken());
            assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(mods.resolve("demo.jar")));
            assertEquals(2, server.totalRequests());

            download(service(), file(server, "/other.jar", "demo.jar", OTHER_CONTENT),
                    game, new DownloadCancellationToken());
            assertEquals(2, server.totalRequests(), "缓存命中不得发出 HTTP 请求");
            assertEquals(List.of("demo.jar"), entryNames(mods));
            assertEquals(0, lockReferenceCount(mods));
        }
    }

    @Test
    void t89PrimaryAndCleanupFailurePreserveIdentityAndSuppressed() throws Exception {
        Path mods = Files.createDirectories(root.resolve("t89").resolve("mods"));
        Path destination = mods.resolve("demo.jar");
        IOException expected = new IOException("stage failure t89");
        AtomicReference<Path> stagingRef = new AtomicReference<>();

        IOException thrown = assertThrows(IOException.class,
                () -> ModDownloadTransaction.execute(
                        mods,
                        destination,
                        "demo.jar",
                        "Demo",
                        DownloadIntegrity.of(HashVerifier.sha1(OTHER_CONTENT), null),
                        OTHER_CONTENT.length,
                        DownloadListener.NONE,
                        new DownloadCancellationToken(),
                        staged -> {
                            Path staging = staged.getParent();
                            stagingRef.set(staging);
                            Files.move(staging, mods.resolve("t89-saved-staging"));
                            Files.createDirectory(staging);
                            throw expected;
                        }));

        assertSame(expected, thrown);
        assertTrue(expected.getSuppressed().length >= 1,
                "暂存目录被替换时清理冲突应作为 suppressed 保留");
        for (Throwable suppressed : expected.getSuppressed()) {
            assertFalse(suppressed == expected, "不得自抑制");
        }
        assertFalse(Files.exists(destination));
        assertTrue(Files.isDirectory(stagingRef.get()));
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void t90RepeatedSuccessRejectCancelAndCleanupFailureLeaveNoLeaks() throws Exception {
        Path game = game("t90");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path otherStaging = Files.createDirectories(
                mods.resolve(".caml-mod-download-other-task"));
        Path otherFile = Files.write(otherStaging.resolve("download.jar"), FIRST_CONTENT);
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = null;
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/ok.jar", OTHER_CONTENT, false);
            Route cancelled = server.route("/cancel.jar", FIRST_CONTENT, true);
            Route slow = server.route("/slow.jar", OTHER_CONTENT, true);
            server.start();
            try {
                download(service(), file(server, "/ok.jar", "ok.jar", OTHER_CONTENT),
                        game, new DownloadCancellationToken());
                assertEquals(0, lockReferenceCount(mods));

                Files.write(mods.resolve("reject.jar.disabled"), FIRST_CONTENT);
                assertThrows(IOException.class, () -> download(service(), file(server,
                        "/ok.jar", "reject.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                assertEquals(0, lockReferenceCount(mods));

                DownloadCancellationToken token = new DownloadCancellationToken();
                Future<ModDownloadResult> cancelledFuture = workers.submit(() -> download(
                        service(), file(server, "/cancel.jar", "cancel.jar", FIRST_CONTENT),
                        game, token));
                assertTrue(cancelled.awaitRequest(10, TimeUnit.SECONDS));
                token.cancel();
                cancelled.release();
                assertInstanceOf(InterruptedException.class,
                        awaitFailure(cancelledFuture, 15));
                assertEquals(0, lockReferenceCount(mods));

                Future<ModDownloadResult> slowFuture = workers.submit(() -> download(service(),
                        file(server, "/slow.jar", "slow.jar", OTHER_CONTENT), game,
                        new DownloadCancellationToken()));
                held = holdCommitWindow(mods, slow);
                Path staging = stagingDirectoryOtherThan(mods, otherStaging);
                assertTrue(Files.isRegularFile(staging.resolve("download.jar")),
                        "慢下载暂存文件尚未完成");
                Path foreign = Files.write(staging.resolve("foreign.tmp"), FIRST_CONTENT);
                held.close();
                held = null;
                ModDownloadResult slowResult = slowFuture.get(15, TimeUnit.SECONDS);
                assertEquals(mods.resolve("slow.jar"), slowResult.path());
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(mods.resolve("slow.jar")));
                assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(foreign));
                assertTrue(Files.isDirectory(staging));
                assertEquals(0, lockReferenceCount(mods));
                assertDirectoryLockFree(mods);

                assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(otherFile));
                assertTrue(Files.isDirectory(otherStaging));
            } finally {
                cancelled.release();
                slow.release();
                if (held != null) {
                    held.close();
                }
                shutdown(workers);
            }
        }
    }

    private ModDirectoryLock holdCommitWindow(Path mods, Route route) throws Exception {
        assertTrue(route.awaitRequest(10, TimeUnit.SECONDS), "下载未进入 HTTP");
        ModDirectoryLock held = ModDirectoryLock.acquire(mods);
        route.release();
        try {
            assertTrue(awaitLockReferenceCount(mods, 2, 5, TimeUnit.SECONDS),
                    "下载任务未登记等待提交目录锁");
            boolean stagedDownloadReady;
            try (Stream<Path> entries = Files.list(mods)) {
                stagedDownloadReady = entries.anyMatch(entry -> Files.isDirectory(entry)
                        && entry.getFileName().toString().startsWith(".caml-mod-download-")
                        && Files.isRegularFile(entry.resolve("download.jar")));
            }
            assertTrue(stagedDownloadReady, "暂存文件尚未完成下载");
            return held;
        } catch (Throwable failure) {
            held.close();
            if (failure instanceof Exception exception) {
                throw exception;
            }
            throw (Error) failure;
        }
    }

    private static Object fileKey(Path path) throws IOException {
        return Files.readAttributes(
                path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey();
    }

    private static void requireNoFileKey(Path probeDirectory) throws IOException {
        Files.createDirectories(probeDirectory);
        Path probe = Files.writeString(
                probeDirectory.resolve("filekey-probe"), "probe", StandardCharsets.UTF_8);
        BasicFileAttributes attributes = Files.readAttributes(
                probe, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        Assumptions.assumeTrue(fileKeyForTest(attributes) == null,
                "当前平台提供 fileKey，缺失路径通过仓库外隔离副本故障注入验证");
    }

    private static Object fileKeyForTest(BasicFileAttributes attributes) {
        return attributes.fileKey();
    }

    private static void requireHardLinks(Path probeDirectory) throws IOException {
        try {
            createHardLinkProbe(probeDirectory);
        } catch (UnsupportedOperationException failure) {
            Assumptions.assumeTrue(false, "当前平台不支持硬链接");
        } catch (FileSystemException failure) {
            if (ModDownloadTransaction.isHardLinkUnsupported(failure)) {
                Assumptions.assumeTrue(false, "当前平台不支持硬链接: " + failure.getReason());
            }
            throw failure;
        }
    }

    private static void requireNoHardLinks(Path probeDirectory) throws IOException {
        try {
            createHardLinkProbe(probeDirectory);
        } catch (UnsupportedOperationException failure) {
            return;
        } catch (FileSystemException failure) {
            if (ModDownloadTransaction.isHardLinkUnsupported(failure)) {
                return;
            }
            throw failure;
        }
        Assumptions.assumeTrue(false,
                "当前平台支持硬链接，需在隔离副本注入不支持场景");
    }

    private static void createHardLinkProbe(Path probeDirectory) throws IOException {
        Files.createDirectories(probeDirectory);
        Path source = Files.writeString(
                probeDirectory.resolve("hardlink-source"), "probe", StandardCharsets.UTF_8);
        Path link = probeDirectory.resolve("hardlink-link");
        try {
            Files.createLink(link, source);
            assertTrue(Files.isSameFile(source, link));
        } finally {
            Files.deleteIfExists(link);
            Files.deleteIfExists(source);
        }
    }

    private static Path stagingDirectoryOtherThan(Path modsDirectory, Path excluded)
            throws IOException {
        try (Stream<Path> entries = Files.list(modsDirectory)) {
            List<Path> staging = entries
                    .filter(Files::isDirectory)
                    .filter(path -> path.getFileName().toString()
                            .startsWith(".caml-mod-download-"))
                    .filter(path -> !path.equals(excluded))
                    .toList();
            assertEquals(1, staging.size(), "应恰好存在一个本次下载暂存目录");
            return staging.getFirst();
        }
    }

    private static void requireSymbolicLinks(Path probeDirectory) throws IOException {
        Files.createDirectories(probeDirectory);
        ensureSymbolicLinkSupport(probeDirectory,
                (link, target) -> Files.createSymbolicLink(link, target));
    }

    private static void ensureSymbolicLinkSupport(
            Path parent,
            SymlinkCreator creator
    ) throws IOException {
        Path probeDirectory = Files.createTempDirectory(parent, ".symlink-probe-");
        Path probeTarget = probeDirectory.resolve("probe-target");
        Path probeLink = probeDirectory.resolve("probe-link");
        try {
            Files.writeString(probeTarget, "probe", StandardCharsets.UTF_8);
            try {
                creator.create(probeLink, probeTarget);
            } catch (UnsupportedOperationException failure) {
                Assumptions.assumeTrue(false,
                        "文件系统不支持符号链接: " + failure.getMessage());
                return;
            } catch (AccessDeniedException failure) {
                Assumptions.assumeTrue(false,
                        "当前平台不允许创建符号链接: " + failure.getMessage());
                return;
            } catch (SecurityException failure) {
                Assumptions.assumeTrue(false,
                        "平台安全策略禁止创建符号链接: " + failure.getMessage());
                return;
            } catch (FileAlreadyExistsException failure) {
                throw failure;
            } catch (FileSystemException failure) {
                if (isKnownSymlinkUnsupportedReason(failure.getReason())) {
                    Assumptions.assumeTrue(false,
                            "当前平台或文件系统不支持符号链接: " + failure.getReason());
                    return;
                }
                throw failure;
            }
            assertTrue(Files.isSymbolicLink(probeLink));
        } finally {
            Files.deleteIfExists(probeLink);
            Files.deleteIfExists(probeTarget);
            Files.deleteIfExists(probeDirectory);
        }
    }

    private static boolean isKnownSymlinkUnsupportedReason(String reason) {
        if (reason == null) {
            return false;
        }
        return switch (reason.strip().toLowerCase(Locale.ROOT)) {
            case "operation not permitted",
                 "operation not supported",
                 "function not implemented",
                 "a required privilege is not held by the client",
                 "a required privilege is not held by the client.",
                 "the request is not supported",
                 "the request is not supported." -> true;
            default -> false;
        };
    }

    private static void requireDistinctDisabledCaseEntries(Path probeDirectory)
            throws IOException {
        Files.createDirectories(probeDirectory);
        Files.write(probeDirectory.resolve("demo.jar.disabled"), OLD_CONTENT);
        Files.write(probeDirectory.resolve("demo.jar.DISABLED"), FIRST_CONTENT);
        if (!hasDistinctDisabledCaseEntries(probeDirectory)) {
            Assumptions.assumeTrue(false,
                    "当前平台文件系统大小写不敏感，无法构造两个不同禁用变体条目");
        }
    }

    private static boolean hasDistinctDisabledCaseEntries(Path directory) throws IOException {
        List<String> names;
        try (Stream<Path> entries = Files.list(directory)) {
            names = entries.map(path -> path.getFileName().toString()).toList();
        }
        return names.contains("demo.jar.disabled")
                && names.contains("demo.jar.DISABLED");
    }

    @FunctionalInterface
    private interface SymlinkCreator {
        void create(Path link, Path target) throws IOException;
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
