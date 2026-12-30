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
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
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
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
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
import static org.junit.jupiter.api.Assertions.fail;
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
                StagingCredentials credentials = captureStagingCredentials(staging);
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
                assertExpectedStagingResidue(staging,
                        List.of("download.jar", "saved-download.jar"), credentials,
                        true, saved);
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
                StagingCredentials credentials = captureStagingCredentials(staging);
                Path stagedFile = staging.resolve("download.jar");
                Path saved = Files.move(stagedFile, mods.resolve("saved-download-t56.jar"));
                Path replacement = Files.write(stagedFile, FIRST_CONTENT);
                held.close();
                held = null;

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(saved));
                assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(replacement));
                assertExpectedStagingResidue(staging,
                        List.of("download.jar"), credentials, true, saved);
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
                StagingCredentials credentials = captureStagingCredentials(staging);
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
                assertExpectedStagingResidue(staging,
                        List.of("download.jar"), credentials, true, saved);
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
                StagingCredentials credentials = captureStagingCredentials(staging);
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
                assertExpectedStagingResidue(staging,
                        List.of("target-identity"), credentials, false, null);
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
                StagingCredentials credentials = captureStagingCredentials(staging);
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
                assertExpectedStagingResidue(staging,
                        List.of("download.jar.part.json"), credentials, false, null);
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
                StagingCredentials credentials = captureStagingCredentials(staging);
                Path stagedFile = staging.resolve("download.jar");
                Path saved = Files.move(stagedFile, mods.resolve("saved-download-t57.jar"));
                Path replacement = Files.write(stagedFile, SAME_LENGTH_B);
                held.close();
                held = null;

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertArrayEquals(SAME_LENGTH_A, Files.readAllBytes(saved));
                assertArrayEquals(SAME_LENGTH_B, Files.readAllBytes(replacement));
                assertExpectedStagingResidue(staging,
                        List.of("download.jar"), credentials, true, saved);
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
                StagingCredentials credentials = captureStagingCredentials(staging);
                Path stagedFile = staging.resolve("download.jar");
                Path saved = Files.move(stagedFile, mods.resolve("saved-download-t58.jar"));
                Files.createDirectory(stagedFile);
                held.close();
                held = null;

                assertInstanceOf(IOException.class, awaitFailure(future, 15));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                assertTrue(Files.isDirectory(stagedFile));
                assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(saved));
                assertExpectedStagingResidue(staging,
                        List.of("download.jar"), credentials, true, saved);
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
                StagingCredentials credentials = captureStagingCredentials(staging);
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
                assertExpectedStagingResidue(staging,
                        List.of("download.jar"), credentials, true, saved);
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
                StagingCredentials credentials = captureStagingCredentials(staging);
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
                assertExpectedStagingResidue(staging,
                        List.of("download.jar"), credentials, true, saved);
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
                StagingCredentials credentials = captureStagingCredentials(staging);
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
                assertExpectedStagingResidue(staging,
                        List.of("download.jar"), credentials, true, saved);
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
                StagingCredentials credentials = captureStagingCredentials(staging);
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
                assertExpectedStagingResidue(staging,
                        List.of("download.jar.part"), credentials, false, null);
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
                StagingCredentials credentials = captureStagingCredentials(staging);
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
                assertExpectedStagingResidue(staging,
                        List.of("foreign-dir"), credentials, false, null);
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
        requireStagedFileKeyUnavailable(root.resolve("capability-nofilekey-t74"));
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
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t75"));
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
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t75b"));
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

    @Test
    void t91NormalReplacementDoesNotCreateAuxiliaryCredential() throws Exception {
        requireFileKeyAvailable(root.resolve("capability-filekey-t91"));
        Path game = game("t91");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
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
                assertFalse(Files.exists(staging.resolve("target-identity")),
                        "目标 fileKey 可用时不应创建主身份凭据");
                assertEquals(List.of(), auxiliaryCredentials(staging),
                        "目标 fileKey 可用时不应创建辅助身份凭据");
                held.close();
                held = null;

                ModDownloadResult result = future.get(15, TimeUnit.SECONDS);
                assertEquals(target, result.path());
                assertOnlyModFile(mods, "demo.jar", OTHER_CONTENT);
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
    void t92TargetFileKeyMissingPrimaryAvailableCleansCredentials() throws Exception {
        requireTargetKeyUnavailablePrimaryAvailable(root.resolve("capability-nofilekey-t92"));
        requireHardLinks(root.resolve("capability-hardlink-t92"));
        Path game = game("t92");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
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
                assertRegularNonSymlink(staging.resolve("target-identity"));
                assertTrue(Files.isSameFile(staging.resolve("target-identity"), target));
                assertEquals(List.of(), auxiliaryCredentials(staging),
                        "主凭据 fileKey 可用时不应建立辅助凭据");
                held.close();
                held = null;

                ModDownloadResult result = future.get(15, TimeUnit.SECONDS);
                assertEquals(target, result.path());
                assertOnlyModFile(mods, "demo.jar", OTHER_CONTENT);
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
    void t93DualCredentialsCreatedWhenTargetAndPrimaryFileKeyMissing() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t93"));
        requireHardLinks(root.resolve("capability-hardlink-t93"));
        Path game = game("t93");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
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
                assertDualTargetCredentials(staging, target);
                held.close();
                held = null;

                ModDownloadResult result = future.get(15, TimeUnit.SECONDS);
                assertEquals(target, result.path());
                assertOnlyModFile(mods, "demo.jar", OTHER_CONTENT);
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
    void t94AllFileKeysMissingFourRepeatedReplacesNoResidue() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t94"));
        requireHardLinks(root.resolve("capability-hardlink-t94"));
        Path game = game("t94");
        Path mods = Files.createDirectories(game.resolve("mods"));
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/other.jar", OTHER_CONTENT, false);
            server.route("/first.jar", FIRST_CONTENT, false);
            server.start();

            assertAlternatingReplacements(game, mods, server, 4);
        }
    }

    @Test
    void t95AllFileKeysMissingTwentyRepeatedReplacesNoResidue() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t95"));
        requireHardLinks(root.resolve("capability-hardlink-t95"));
        Path game = game("t95");
        Path mods = Files.createDirectories(game.resolve("mods"));
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/other.jar", OTHER_CONTENT, false);
            server.route("/first.jar", FIRST_CONTENT, false);
            server.start();

            assertAlternatingReplacements(game, mods, server, 20);
        }
    }

    @Test
    void t96DualCredentialDownloadFailureCleansCredentials() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t96"));
        requireHardLinks(root.resolve("capability-hardlink-t96"));
        Path game = game("t96");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path destination = Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        IOException expected = new IOException("dual download failure t96");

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
                            throw expected;
                        }));

        assertSame(expected, thrown);
        assertOnlyModFile(mods, "demo.jar", FIRST_CONTENT);
    }

    @Test
    void t97DualCredentialSha1FailureDoesNotPublish() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t97"));
        requireHardLinks(root.resolve("capability-hardlink-t97"));
        Path game = game("t97");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();
            ModFile wrongSha = new ModFile(
                    ModSource.MODRINTH, "project", "version", "Demo", "1.0",
                    "demo.jar", List.of(URI.create(server.uri("/demo.jar"))),
                    HashVerifier.sha1(OLD_CONTENT), null, OTHER_CONTENT.length,
                    List.of("1.21.4"), List.of("fabric"), List.of(), "", 1);

            assertThrows(IOException.class, () -> download(service(), wrongSha, game,
                    new DownloadCancellationToken()));

            assertEquals(1, server.totalRequests());
            assertOnlyModFile(mods, "demo.jar", FIRST_CONTENT);
        }
    }

    @Test
    void t98DualCredentialMd5FailureDoesNotPublish() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t98"));
        requireHardLinks(root.resolve("capability-hardlink-t98"));
        Path game = game("t98");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();
            ModFile wrongMd5 = new ModFile(
                    ModSource.CURSEFORGE, "project", "version", "Demo", "1.0",
                    "demo.jar", List.of(URI.create(server.uri("/demo.jar"))),
                    null, HashVerifier.md5(OLD_CONTENT), OTHER_CONTENT.length,
                    List.of("1.21.4"), List.of("fabric"), List.of(), "", 1);

            assertThrows(IOException.class, () -> download(service(), wrongMd5, game,
                    new DownloadCancellationToken()));

            assertEquals(1, server.totalRequests());
            assertOnlyModFile(mods, "demo.jar", FIRST_CONTENT);
        }
    }

    @Test
    void t99DualCredentialTokenCancelWhileWaitingCommitLock() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t99"));
        requireHardLinks(root.resolve("capability-hardlink-t99"));
        Path game = game("t99");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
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
                assertDualTargetCredentials(singleStagingDirectory(mods), target);
                token.cancel();
                held.close();
                held = null;

                assertInstanceOf(InterruptedException.class, awaitFailure(future, 15));
                assertOnlyModFile(mods, "demo.jar", FIRST_CONTENT);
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
    void t100DualCredentialPhysicalInterruptWhileWaitingCommitLock() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t100"));
        requireHardLinks(root.resolve("capability-hardlink-t100"));
        Path game = game("t100");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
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
            }, "t100-download");
            try {
                worker.start();
                held = holdCommitWindow(mods, route);
                assertDualTargetCredentials(singleStagingDirectory(mods), target);
                worker.interrupt();
                worker.join(TimeUnit.SECONDS.toMillis(10));
                if (worker.isAlive()) {
                    worker.interrupt();
                    worker.join(TimeUnit.SECONDS.toMillis(5));
                }
                assertFalse(worker.isAlive(), "下载线程未在超时内退出");
                held.close();
                held = null;

                assertInstanceOf(InterruptedException.class, failure.get());
                assertOnlyModFile(mods, "demo.jar", FIRST_CONTENT);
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
    void t101PrimaryCredentialCreationFailurePreservesForeign() throws Exception {
        requireHardLinks(root.resolve("capability-hardlink-t101"));
        Path base = Files.createDirectories(root.resolve("t101"));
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
    void t102AuxiliaryCreationFailureCleansTrustedPrimary() throws Exception {
        requireHardLinks(root.resolve("capability-hardlink-t102"));
        Path base = Files.createDirectories(root.resolve("t102"));
        Path target = Files.write(base.resolve("target.jar"), FIRST_CONTENT);
        Path primary = base.resolve("target-identity");
        Path auxiliary = base.resolve("missing-dir").resolve("target-identity-aux-test");
        ModDownloadTransaction.createIdentityLink(primary, target);

        IOException failure = assertThrows(IOException.class,
                () -> ModDownloadTransaction.createAuxiliaryIdentityLink(
                        primary, auxiliary, target));

        assertInstanceOf(NoSuchFileException.class, failure);
        assertFalse(Files.exists(primary), "可信主身份凭据应在辅助创建失败后清理");
        assertFalse(Files.exists(auxiliary));
        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(target));
    }

    @Test
    void t103AuxiliaryOccupiedPreservesForeign() throws Exception {
        requireHardLinks(root.resolve("capability-hardlink-t103"));
        Path base = Files.createDirectories(root.resolve("t103"));
        Path target = Files.write(base.resolve("target.jar"), FIRST_CONTENT);
        Path primary = base.resolve("target-identity");
        Path auxiliary = Files.write(base.resolve("target-identity-aux-occupied"), OTHER_CONTENT);
        ModDownloadTransaction.createIdentityLink(primary, target);

        FileAlreadyExistsException failure = assertThrows(FileAlreadyExistsException.class,
                () -> ModDownloadTransaction.createAuxiliaryIdentityLink(
                        primary, auxiliary, target));

        assertEquals(FileAlreadyExistsException.class, failure.getClass());
        assertFalse(Files.exists(primary), "可信主身份凭据应被清理");
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(auxiliary));
        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(target));
    }

    @Test
    void t104AuxiliaryCreationFailurePreservesForeignPrimary() throws Exception {
        requireHardLinks(root.resolve("capability-hardlink-t104"));
        Path base = Files.createDirectories(root.resolve("t104"));
        Path target = Files.write(base.resolve("target.jar"), FIRST_CONTENT);
        Path foreignPrimary = Files.write(base.resolve("target-identity"), OLD_CONTENT);
        Path foreignAuxiliary = Files.write(
                base.resolve("target-identity-aux-occupied"), OTHER_CONTENT);

        FileAlreadyExistsException failure = assertThrows(FileAlreadyExistsException.class,
                () -> ModDownloadTransaction.createAuxiliaryIdentityLink(
                        foreignPrimary, foreignAuxiliary, target));

        assertEquals(FileAlreadyExistsException.class, failure.getClass());
        assertArrayEquals(OLD_CONTENT, Files.readAllBytes(foreignPrimary));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(foreignAuxiliary));
        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(target));
    }

    @Test
    void t105AuxiliaryCreationFailurePreservesForeignWhenTargetReplaced() throws Exception {
        requireHardLinks(root.resolve("capability-hardlink-t105"));
        Path base = Files.createDirectories(root.resolve("t105"));
        Path target = Files.write(base.resolve("target.jar"), FIRST_CONTENT);
        Path primary = base.resolve("target-identity");
        ModDownloadTransaction.createIdentityLink(primary, target);
        Path savedOldTarget = Files.move(target, base.resolve("saved-old-target.jar"));
        Path replacementTarget = Files.write(target, FIRST_CONTENT);
        Path foreignAuxiliary = Files.write(
                base.resolve("target-identity-aux-occupied"), OTHER_CONTENT);

        FileAlreadyExistsException failure = assertThrows(FileAlreadyExistsException.class,
                () -> ModDownloadTransaction.createAuxiliaryIdentityLink(
                        primary, foreignAuxiliary, replacementTarget));

        assertEquals(FileAlreadyExistsException.class, failure.getClass());
        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(primary));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(foreignAuxiliary));
        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(replacementTarget));
        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(savedOldTarget));
    }

    @Test
    void t106RepeatedPartialAuxiliaryFailureNoAccumulatedLeak() throws Exception {
        requireHardLinks(root.resolve("capability-hardlink-t106"));
        Path base = Files.createDirectories(root.resolve("t106"));
        for (int index = 1; index <= 3; index++) {
            Path iteration = Files.createDirectory(base.resolve("iteration-" + index));
            Path target = Files.write(iteration.resolve("target.jar"), FIRST_CONTENT);
            Path primary = iteration.resolve("target-identity");
            Path foreignAuxiliary = Files.write(
                    iteration.resolve("target-identity-aux-occupied"), OTHER_CONTENT);
            ModDownloadTransaction.createIdentityLink(primary, target);

            assertThrows(FileAlreadyExistsException.class,
                    () -> ModDownloadTransaction.createAuxiliaryIdentityLink(
                            primary, foreignAuxiliary, target));

            assertFalse(Files.exists(primary));
            assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(foreignAuxiliary));
            assertEquals(List.of("target-identity-aux-occupied", "target.jar"),
                    entryNames(iteration));
        }
    }

    @Test
    void t107PrimaryCredentialReplacedByRegularFile() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t107"));
        requireHardLinks(root.resolve("capability-hardlink-t107"));
        runDualCredentialScenario("t107", false,
                window -> {
                    Files.move(window.primary(), window.mods().resolve("saved-primary-t107"));
                    Files.write(window.primary(), utf8("foreign-primary"));
                },
                (failure, window) -> {
                    assertInstanceOf(IOException.class, failure);
                    assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(window.target()));
                    assertArrayEquals(utf8("foreign-primary"),
                            Files.readAllBytes(window.primary()));
                    assertFalse(Files.exists(window.auxiliary()),
                            "可信辅助凭据应清理，不得残留");
                    assertEquals(0, lockReferenceCount(window.mods()));
                });
    }

    @Test
    void t108AuxiliaryCredentialReplacedByRegularFile() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t108"));
        requireHardLinks(root.resolve("capability-hardlink-t108"));
        runDualCredentialScenario("t108", false,
                window -> {
                    Files.move(window.auxiliary(), window.mods().resolve("saved-aux-t108"));
                    Files.write(window.auxiliary(), utf8("foreign-auxiliary"));
                },
                (failure, window) -> {
                    assertInstanceOf(IOException.class, failure);
                    assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(window.target()));
                    assertFalse(Files.exists(window.primary()),
                            "可信主凭据应清理，不得残留");
                    assertArrayEquals(utf8("foreign-auxiliary"),
                            Files.readAllBytes(window.auxiliary()));
                    assertEquals(0, lockReferenceCount(window.mods()));
                });
    }

    @Test
    void t109AuxiliaryReplacedBySameContentDifferentObject() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t109"));
        requireHardLinks(root.resolve("capability-hardlink-t109"));
        runDualCredentialScenario("t109", false,
                window -> {
                    Path saved = Files.move(window.auxiliary(),
                            window.mods().resolve("saved-aux-t109"));
                    Object originalKey = fileKey(saved);
                    Path replacement = Files.write(window.auxiliary(), FIRST_CONTENT);
                    Object replacementKey = fileKey(replacement);
                    if (originalKey != null || replacementKey != null) {
                        assertFalse(Objects.equals(originalKey, replacementKey),
                                "辅助凭据替换夹具未产生不同文件对象");
                    }
                },
                (failure, window) -> {
                    assertInstanceOf(IOException.class, failure);
                    assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(window.target()));
                    assertFalse(Files.exists(window.primary()));
                    assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(window.auxiliary()));
                    assertEquals(0, lockReferenceCount(window.mods()));
                });
    }

    @Test
    void t110PrimaryCredentialTurnedIntoSymlink() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t110"));
        requireHardLinks(root.resolve("capability-hardlink-t110"));
        Path external = Files.write(root.resolve("t110-external.bin"), OTHER_CONTENT);
        runDualCredentialScenario("t110", true,
                window -> {
                    Files.move(window.primary(), window.mods().resolve("saved-primary-t110"));
                    Files.createSymbolicLink(window.primary(), external);
                },
                (failure, window) -> {
                    assertInstanceOf(IOException.class, failure);
                    assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(window.target()));
                    assertTrue(Files.isSymbolicLink(window.primary()));
                    assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(external));
                    assertFalse(Files.exists(window.auxiliary()));
                    assertEquals(0, lockReferenceCount(window.mods()));
                });
    }

    @Test
    void t111AuxiliaryCredentialTurnedIntoDanglingSymlink() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t111"));
        requireHardLinks(root.resolve("capability-hardlink-t111"));
        runDualCredentialScenario("t111", true,
                window -> {
                    Files.move(window.auxiliary(), window.mods().resolve("saved-aux-t111"));
                    Files.createSymbolicLink(
                            window.auxiliary(), window.mods().resolve("missing-t111.jar"));
                },
                (failure, window) -> {
                    assertInstanceOf(IOException.class, failure);
                    assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(window.target()));
                    assertFalse(Files.exists(window.primary()));
                    assertTrue(Files.isSymbolicLink(window.auxiliary()));
                    assertFalse(Files.exists(window.auxiliary()));
                    assertEquals(0, lockReferenceCount(window.mods()));
                });
    }

    @Test
    void t112AuxiliaryCredentialTurnedIntoDirectory() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t112"));
        requireHardLinks(root.resolve("capability-hardlink-t112"));
        runDualCredentialScenario("t112", false,
                window -> {
                    Files.move(window.auxiliary(), window.mods().resolve("saved-aux-t112"));
                    Files.createDirectory(window.auxiliary());
                },
                (failure, window) -> {
                    assertInstanceOf(IOException.class, failure);
                    assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(window.target()));
                    assertFalse(Files.exists(window.primary()));
                    assertTrue(Files.isDirectory(window.auxiliary()));
                    assertEquals(0, lockReferenceCount(window.mods()));
                });
    }

    @Test
    void t113PrimaryCredentialDeletedRejectsCommit() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t113"));
        requireHardLinks(root.resolve("capability-hardlink-t113"));
        runDualCredentialScenario("t113", false,
                window -> Files.delete(window.primary()),
                (failure, window) -> {
                    assertInstanceOf(IOException.class, failure);
                    assertOnlyModFile(window.mods(), "demo.jar", FIRST_CONTENT);
                });
    }

    @Test
    void t114AuxiliaryCredentialDeletedRejectsCommit() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t114"));
        requireHardLinks(root.resolve("capability-hardlink-t114"));
        runDualCredentialScenario("t114", false,
                window -> Files.delete(window.auxiliary()),
                (failure, window) -> {
                    assertInstanceOf(IOException.class, failure);
                    assertOnlyModFile(window.mods(), "demo.jar", FIRST_CONTENT);
                });
    }

    @Test
    void t115DualCredentialTargetReplacedByOtherDownloadRejects() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t115"));
        requireHardLinks(root.resolve("capability-hardlink-t115"));
        runDualCredentialScenario("t115", false,
                window -> {
                    Files.move(window.target(), window.mods().resolve("saved-target-t115"));
                    Files.write(window.target(), OTHER_CONTENT);
                },
                (failure, window) -> {
                    assertInstanceOf(IOException.class, failure);
                    assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(window.target()));
                    assertArrayEquals(FIRST_CONTENT,
                            Files.readAllBytes(window.mods().resolve("saved-target-t115")));
                    assertFalse(Files.exists(window.staging()));
                    assertEquals(0, lockReferenceCount(window.mods()));
                });
    }

    @Test
    void t116DualCredentialTargetDisabledDuringDownloadRejects() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t116"));
        requireHardLinks(root.resolve("capability-hardlink-t116"));
        runDualCredentialScenario("t116", false,
                window -> Files.move(window.target(), window.mods().resolve("demo.jar.disabled")),
                (failure, window) -> {
                    assertInstanceOf(IOException.class, failure);
                    assertFalse(Files.exists(window.target()));
                    assertArrayEquals(FIRST_CONTENT,
                            Files.readAllBytes(window.mods().resolve("demo.jar.disabled")));
                    assertFalse(Files.exists(window.staging()));
                    assertEquals(0, lockReferenceCount(window.mods()));
                });
    }

    @Test
    void t117DualCredentialInPlaceModifiedTargetPreservesModifiedTarget() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t117"));
        requireHardLinks(root.resolve("capability-hardlink-t117"));
        runDualCredentialScenario("t117", false,
                window -> {
                    try (OutputStream output = Files.newOutputStream(window.target(),
                            StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                        output.write(OTHER_CONTENT);
                    }
                },
                (failure, window) -> {
                    assertInstanceOf(IOException.class, failure);
                    assertOnlyModFile(window.mods(), "demo.jar", OTHER_CONTENT);
                });
    }

    @Test
    void t117bDualCredentialUniqueModifiedOldFileIsConservativelyRetained() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t117b"));
        requireHardLinks(root.resolve("capability-hardlink-t117b"));
        runDualCredentialScenario("t117b", false,
                window -> {
                    try (OutputStream output = Files.newOutputStream(window.target(),
                            StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                        output.write(OTHER_CONTENT);
                    }
                    Files.move(window.target(), window.mods().resolve("saved-modified-old.jar"));
                    Files.write(window.target(), FIRST_CONTENT);
                },
                (failure, window) -> {
                    assertInstanceOf(IOException.class, failure);
                    assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(window.target()));
                    assertArrayEquals(OTHER_CONTENT,
                            Files.readAllBytes(window.mods().resolve("saved-modified-old.jar")));
                    assertTrue(Files.isRegularFile(window.primary()));
                    assertTrue(Files.isRegularFile(window.auxiliary()));
                    assertTrue(Files.isSameFile(window.primary(), window.auxiliary()));
                    assertEquals(0, lockReferenceCount(window.mods()));
                });
    }

    @Test
    void t118DualCredentialPrimaryAndSuppressedFailureIdentityPreserved() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t118"));
        requireHardLinks(root.resolve("capability-hardlink-t118"));
        Path game = game("t118");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path destination = Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        IOException expected = new IOException("dual stage failure t118");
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
                            Files.move(staging, mods.resolve("saved-staging-t118"));
                            Files.createDirectory(staging);
                            throw expected;
                        }));

        assertSame(expected, thrown);
        assertTrue(expected.getSuppressed().length >= 1);
        for (Throwable suppressed : expected.getSuppressed()) {
            assertFalse(suppressed == expected);
        }
        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(destination));
        assertTrue(Files.isDirectory(stagingRef.get()));
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void t124HardLinkUnsupportedWithExistingTargetConservativelyRejects() throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-t124"));
        requireNoHardLinks(root.resolve("capability-hardlink-t124"));
        Path game = game("t124");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        try (TestHttpServer server = new TestHttpServer()) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();

            IOException failure = assertThrows(IOException.class, () -> download(service(),
                    file(server, "/demo.jar", "demo.jar", OTHER_CONTENT), game,
                    new DownloadCancellationToken()));

            assertTrue(failure.getMessage() != null,
                    "硬链接不支持应保留明确失败信息");
            assertOnlyModFile(mods, "demo.jar", FIRST_CONTENT);
        }
    }

    @Test
    void t126PrimaryCredentialReplacedByDifferentContentIsPreserved() throws Exception {
        DualCleanupState state = prepareDualCleanupState("t126");
        Path saved = state.window().game().resolve("saved-primary-t126.jar");
        Files.move(state.window().primary(), saved);
        byte[] foreign = utf8("foreign-primary-t126");
        Files.write(state.window().primary(), foreign);
        Object foreignKey = fileKey(state.window().primary());

        invokeDeleteOwnedCredentials(state);

        assertArrayEquals(foreign, Files.readAllBytes(state.window().primary()));
        assertEquals(foreignKey, fileKey(state.window().primary()));
        assertTrue(Files.isSameFile(state.window().auxiliary(), saved));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(state.window().target()));
    }

    @Test
    void t127PrimaryCredentialReplacedBySameContentDifferentObjectIsPreserved() throws Exception {
        DualCleanupState state = prepareDualCleanupState("t127");
        Path saved = state.window().game().resolve("saved-primary-t127.jar");
        Files.move(state.window().primary(), saved);
        Files.write(state.window().primary(), FIRST_CONTENT);
        Object foreignKey = fileKey(state.window().primary());

        invokeDeleteOwnedCredentials(state);

        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(state.window().primary()));
        assertEquals(foreignKey, fileKey(state.window().primary()));
        assertFalse(Files.isSameFile(state.window().primary(), state.window().auxiliary()));
        assertTrue(Files.isSameFile(state.window().auxiliary(), saved));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(state.window().target()));
    }

    @Test
    void t128AuxiliaryCredentialReplacedByDifferentContentIsPreserved() throws Exception {
        DualCleanupState state = prepareDualCleanupState("t128");
        Path saved = state.window().game().resolve("saved-auxiliary-t128.jar");
        Files.move(state.window().auxiliary(), saved);
        byte[] foreign = utf8("foreign-auxiliary-t128");
        Files.write(state.window().auxiliary(), foreign);
        Object foreignKey = fileKey(state.window().auxiliary());

        invokeDeleteOwnedCredentials(state);

        assertArrayEquals(foreign, Files.readAllBytes(state.window().auxiliary()));
        assertEquals(foreignKey, fileKey(state.window().auxiliary()));
        assertTrue(Files.isSameFile(state.window().primary(), saved));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(state.window().target()));
    }

    @Test
    void t129AuxiliaryCredentialReplacedBySameContentDifferentObjectIsPreserved() throws Exception {
        DualCleanupState state = prepareDualCleanupState("t129");
        Path saved = state.window().game().resolve("saved-auxiliary-t129.jar");
        Files.move(state.window().auxiliary(), saved);
        Files.write(state.window().auxiliary(), FIRST_CONTENT);
        Object foreignKey = fileKey(state.window().auxiliary());

        invokeDeleteOwnedCredentials(state);

        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(state.window().auxiliary()));
        assertEquals(foreignKey, fileKey(state.window().auxiliary()));
        assertFalse(Files.isSameFile(state.window().primary(), state.window().auxiliary()));
        assertTrue(Files.isSameFile(state.window().primary(), saved));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(state.window().target()));
    }

    @Test
    void t130PrimaryCredentialReplacedByDirectoryIsPreserved() throws Exception {
        DualCleanupState state = prepareDualCleanupState("t130");
        Path saved = state.window().game().resolve("saved-primary-t130.jar");
        Files.move(state.window().primary(), saved);
        Files.createDirectory(state.window().primary());

        invokeDeleteOwnedCredentials(state);

        assertTrue(Files.isDirectory(state.window().primary()));
        assertTrue(Files.isRegularFile(state.window().auxiliary()));
        assertTrue(Files.isRegularFile(saved));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(state.window().target()));
    }

    @Test
    void t131AuxiliaryCredentialReplacedByDirectoryIsPreserved() throws Exception {
        DualCleanupState state = prepareDualCleanupState("t131");
        Path saved = state.window().game().resolve("saved-auxiliary-t131.jar");
        Files.move(state.window().auxiliary(), saved);
        Files.createDirectory(state.window().auxiliary());

        invokeDeleteOwnedCredentials(state);

        assertTrue(Files.isDirectory(state.window().auxiliary()));
        assertTrue(Files.isRegularFile(state.window().primary()));
        assertTrue(Files.isRegularFile(saved));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(state.window().target()));
    }

    @Test
    void t132PrimaryCredentialReplacedBySymlinkPreservesLinkAndExternalTarget()
            throws Exception {
        requireSymbolicLinks(root.resolve("capability-symlink-t132"));
        DualCleanupState state = prepareDualCleanupState("t132");
        Path saved = state.window().game().resolve("saved-primary-t132.jar");
        Path external = Files.write(
                state.window().game().resolve("external-t132.jar"), OTHER_CONTENT);
        Files.move(state.window().primary(), saved);
        Files.createSymbolicLink(state.window().primary(), external);

        invokeDeleteOwnedCredentials(state);

        assertTrue(Files.isSymbolicLink(state.window().primary()));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(external));
        assertTrue(Files.isRegularFile(saved));
        assertTrue(Files.isRegularFile(state.window().auxiliary()));
    }

    @Test
    void t133AuxiliaryCredentialReplacedByDanglingSymlinkIsPreserved() throws Exception {
        requireSymbolicLinks(root.resolve("capability-symlink-t133"));
        DualCleanupState state = prepareDualCleanupState("t133");
        Path saved = state.window().game().resolve("saved-auxiliary-t133.jar");
        Path dangling = state.window().game().resolve("missing-t133.jar");
        Files.move(state.window().auxiliary(), saved);
        Files.createSymbolicLink(state.window().auxiliary(), dangling);

        invokeDeleteOwnedCredentials(state);

        assertTrue(Files.isSymbolicLink(state.window().auxiliary()));
        assertFalse(Files.exists(dangling));
        assertTrue(Files.isRegularFile(saved));
        assertTrue(Files.isRegularFile(state.window().primary()));
    }

    @Test
    void t134MovedPrimaryCredentialIsNotDeletedWithUnknownPath() throws Exception {
        DualCleanupState state = prepareDualCleanupState("t134");
        Path saved = state.window().game().resolve("saved-primary-t134.jar");
        Files.move(state.window().primary(), saved);

        invokeDeleteOwnedCredentials(state);

        assertFalse(Files.exists(state.window().primary()));
        assertTrue(Files.isRegularFile(saved));
        assertTrue(Files.isRegularFile(state.window().auxiliary()));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(state.window().target()));
    }

    @Test
    void t135MovedAuxiliaryCredentialIsNotDeletedWithUnknownPath() throws Exception {
        DualCleanupState state = prepareDualCleanupState("t135");
        Path saved = state.window().game().resolve("saved-auxiliary-t135.jar");
        Files.move(state.window().auxiliary(), saved);

        invokeDeleteOwnedCredentials(state);

        assertFalse(Files.exists(state.window().auxiliary()));
        assertTrue(Files.isRegularFile(saved));
        assertTrue(Files.isRegularFile(state.window().primary()));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(state.window().target()));
    }

    @Test
    void t136ExpiredPrimaryDecisionDoesNotDeleteReplacement() throws Exception {
        DualCleanupState state = prepareDualCleanupState("t136");
        assertCleanupPlanDeletesBoth(state.cleanupPlan());
        Path saved = state.window().game().resolve("saved-primary-t136.jar");
        Files.move(state.window().primary(), saved);
        byte[] foreign = utf8("foreign-primary-t136");
        Files.write(state.window().primary(), foreign);

        invokeDeleteOwnedCredentials(state);

        assertArrayEquals(foreign, Files.readAllBytes(state.window().primary()));
        assertTrue(Files.isRegularFile(state.window().auxiliary()));
    }

    @Test
    void t137ExpiredAuxiliaryDecisionDoesNotDeleteReplacement() throws Exception {
        DualCleanupState state = prepareDualCleanupState("t137");
        assertCleanupPlanDeletesBoth(state.cleanupPlan());
        Path saved = state.window().game().resolve("saved-auxiliary-t137.jar");
        Files.move(state.window().auxiliary(), saved);
        byte[] foreign = utf8("foreign-auxiliary-t137");
        Files.write(state.window().auxiliary(), foreign);

        invokeDeleteOwnedCredentials(state);

        assertArrayEquals(foreign, Files.readAllBytes(state.window().auxiliary()));
        assertTrue(Files.isRegularFile(state.window().primary()));
    }

    @Test
    void t138PostEnumerationPrimaryReplacementIsPreserved() throws Exception {
        DualCleanupState state = prepareDualCleanupState("t138");
        assertCleanupPlanDeletesBoth(state.cleanupPlan());
        Path saved = state.window().game().resolve("saved-primary-t138.jar");
        Files.move(state.window().primary(), saved);
        Files.write(state.window().primary(), FIRST_CONTENT);

        invokeDeleteOwnedCredentials(state);

        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(state.window().primary()));
        assertFalse(Files.isSameFile(state.window().primary(), state.window().auxiliary()));
        assertTrue(Files.isRegularFile(saved));
    }

    @Test
    void t139PostEnumerationAuxiliaryReplacementIsPreserved() throws Exception {
        DualCleanupState state = prepareDualCleanupState("t139");
        assertCleanupPlanDeletesBoth(state.cleanupPlan());
        Path saved = state.window().game().resolve("saved-auxiliary-t139.jar");
        Files.move(state.window().auxiliary(), saved);
        Files.write(state.window().auxiliary(), FIRST_CONTENT);

        invokeDeleteOwnedCredentials(state);

        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(state.window().auxiliary()));
        assertFalse(Files.isSameFile(state.window().primary(), state.window().auxiliary()));
        assertTrue(Files.isRegularFile(saved));
    }

    @Test
    void t140SingleCredentialFileKeyChangeBeforeDeleteIsRejected() throws Exception {
        requireTargetKeyUnavailablePrimaryAvailable(root.resolve("capability-nofilekey-t140"));
        requireHardLinks(root.resolve("capability-hardlink-t140"));
        Path game = game("t140");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        Path staging = Files.createDirectory(
                mods.resolve(".caml-mod-download-" + UUID.randomUUID()));
        Object stagingDirectory = invokePrivateStatic(
                "captureStagingDirectory", new Class<?>[]{Path.class}, staging);
        Path primary = staging.resolve("target-identity");
        Files.createLink(primary, target);
        Object owned = newOwnedIdentityLink(
                primary, fileKey(primary), null, null,
                FIRST_CONTENT.length, HashVerifier.sha256(primary));
        Object cleanupPlan = invokePrivateStatic(
                "decideIdentityCredentialCleanup",
                new Class<?>[]{ownedIdentityLinkClass(), Path.class},
                owned, target);
        assertTrue(cleanupPlanDeletesPrimary(cleanupPlan));
        invokePrivateStatic(
                "listStagingEntries", new Class<?>[]{Path.class}, staging);
        Path saved = game.resolve("saved-primary-t140.jar");
        Files.move(primary, saved);
        Files.write(primary, FIRST_CONTENT);
        Object foreignKey = fileKey(primary);

        invokePrivateStatic(
                "deleteOwnedIdentityCredentials",
                new Class<?>[]{stagingDirectoryClass(), ownedIdentityLinkClass(),
                        Path.class, identityCredentialCleanupClass()},
                stagingDirectory, owned, target, cleanupPlan);

        assertEquals(foreignKey, fileKey(primary));
        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(primary));
        assertTrue(Files.isRegularFile(saved));
        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(target));
    }

    @Test
    void t141BrokenDualRelationWithSameContentDoesNotDeleteForeignFiles() throws Exception {
        DualCleanupState state = prepareDualCleanupState("t141");
        assertCleanupPlanDeletesBoth(state.cleanupPlan());
        Path savedPrimary = state.window().game().resolve("saved-primary-t141.jar");
        Path savedAuxiliary = state.window().game().resolve("saved-auxiliary-t141.jar");
        Files.move(state.window().primary(), savedPrimary);
        Files.move(state.window().auxiliary(), savedAuxiliary);
        Files.write(state.window().primary(), FIRST_CONTENT);
        Files.write(state.window().auxiliary(), FIRST_CONTENT);
        Object primaryKey = fileKey(state.window().primary());
        Object auxiliaryKey = fileKey(state.window().auxiliary());

        invokeDeleteOwnedCredentials(state);

        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(state.window().primary()));
        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(state.window().auxiliary()));
        assertEquals(primaryKey, fileKey(state.window().primary()));
        assertEquals(auxiliaryKey, fileKey(state.window().auxiliary()));
        assertFalse(Files.isSameFile(state.window().primary(), state.window().auxiliary()));
        assertTrue(Files.isRegularFile(savedPrimary));
        assertTrue(Files.isRegularFile(savedAuxiliary));
    }

    @Test
    void t142StagingOwnershipChangeDuringFinalRevalidationPreservesCredentials()
            throws Exception {
        DualCleanupState state = prepareDualCleanupState("t142");
        assertCleanupPlanDeletesBoth(state.cleanupPlan());
        Path savedStaging = state.window().game().resolve("saved-staging-t142");
        Files.move(state.window().staging(), savedStaging);
        Path staging = Files.createDirectory(state.window().staging());
        Path primary = Files.write(staging.resolve("target-identity"), FIRST_CONTENT);
        Path auxiliary = Files.write(
                staging.resolve(state.window().auxiliary().getFileName()), OTHER_CONTENT);

        assertThrows(IOException.class, () -> invokeDeleteOwnedCredentials(state));

        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(primary));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(auxiliary));
        assertTrue(Files.isDirectory(savedStaging));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(state.window().target()));
    }

    @Test
    void t156ReplacedDownloadIdentityDifferentContentIsPreserved() throws Exception {
        StagingCleanupFixture fixture = prepareStagingCleanupFixture("t156", true, false);
        Path saved = fixture.game().resolve("saved-identity-t156");
        Files.move(fixture.identityLink(), saved);
        byte[] foreign = utf8("unrelated data");
        Files.write(fixture.identityLink(), foreign);
        Object foreignKey = fileKey(fixture.identityLink());

        invokeDeleteOwnedStagingEntries(fixture, List.of(fixture.identityLink()));

        assertArrayEquals(foreign, Files.readAllBytes(fixture.identityLink()));
        assertEquals(foreignKey, fileKey(fixture.identityLink()));
        assertFalse(Files.isSameFile(fixture.identityLink(), fixture.target()));
        assertTrue(Files.isSameFile(saved, fixture.target()));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(fixture.target()));
    }

    @Test
    void t157ReplacedDownloadIdentitySameContentDifferentObjectIsPreserved() throws Exception {
        StagingCleanupFixture fixture = prepareStagingCleanupFixture("t157", true, false);
        Path saved = fixture.game().resolve("saved-identity-t157");
        Files.move(fixture.identityLink(), saved);
        Files.write(fixture.identityLink(), OTHER_CONTENT);
        Object foreignKey = fileKey(fixture.identityLink());

        invokeDeleteOwnedStagingEntries(fixture, List.of(fixture.identityLink()));

        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(fixture.identityLink()));
        assertEquals(foreignKey, fileKey(fixture.identityLink()));
        assertFalse(Files.isSameFile(fixture.identityLink(), fixture.target()));
        assertTrue(Files.isSameFile(saved, fixture.target()));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(fixture.target()));
    }

    @Test
    void t158ReplacedDownloadIdentityDirectoryIsPreserved() throws Exception {
        StagingCleanupFixture fixture = prepareStagingCleanupFixture("t158", true, false);
        Path saved = fixture.game().resolve("saved-identity-t158");
        Files.move(fixture.identityLink(), saved);
        Files.createDirectory(fixture.identityLink());

        invokeDeleteOwnedStagingEntries(fixture, List.of(fixture.identityLink()));

        assertTrue(Files.isDirectory(fixture.identityLink()));
        assertTrue(Files.isRegularFile(saved));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(fixture.target()));
    }

    @Test
    void t159ReplacedDownloadIdentitySymlinkIsPreserved() throws Exception {
        requireSymbolicLinks(root.resolve("capability-symlink-t159"));
        StagingCleanupFixture fixture = prepareStagingCleanupFixture("t159", true, false);
        Path saved = fixture.game().resolve("saved-identity-t159");
        Path external = Files.write(
                fixture.game().resolve("external-t159.jar"), OTHER_CONTENT);
        Files.move(fixture.identityLink(), saved);
        Files.createSymbolicLink(fixture.identityLink(), external);

        invokeDeleteOwnedStagingEntries(fixture, List.of(fixture.identityLink()));

        assertTrue(Files.isSymbolicLink(fixture.identityLink()));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(external));
        assertTrue(Files.isRegularFile(saved));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(fixture.target()));
    }

    @Test
    void t160ReplacedDownloadIdentityDanglingSymlinkIsPreserved() throws Exception {
        requireSymbolicLinks(root.resolve("capability-symlink-t160"));
        StagingCleanupFixture fixture = prepareStagingCleanupFixture("t160", true, false);
        Path saved = fixture.game().resolve("saved-identity-t160");
        Path dangling = fixture.game().resolve("missing-t160.jar");
        Files.move(fixture.identityLink(), saved);
        Files.createSymbolicLink(fixture.identityLink(), dangling);

        invokeDeleteOwnedStagingEntries(fixture, List.of(fixture.identityLink()));

        assertTrue(Files.isSymbolicLink(fixture.identityLink()));
        assertFalse(Files.exists(dangling));
        assertTrue(Files.isRegularFile(saved));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(fixture.target()));
    }

    @Test
    void t161MovedDownloadIdentityIsPreserved() throws Exception {
        StagingCleanupFixture fixture = prepareStagingCleanupFixture("t161", true, false);
        Path saved = fixture.game().resolve("saved-identity-t161");
        Files.move(fixture.identityLink(), saved);

        invokeDeleteOwnedStagingEntries(fixture, List.of(fixture.identityLink()));

        assertFalse(Files.exists(fixture.identityLink()));
        assertTrue(Files.isRegularFile(saved));
        assertTrue(Files.isSameFile(saved, fixture.target()));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(fixture.target()));
    }

    @Test
    void t162ChangedStagingDirectoryPreservesForeignEntries() throws Exception {
        StagingCleanupFixture fixture = prepareStagingCleanupFixture("t162", true, false);
        Path savedStaging = fixture.game().resolve("saved-staging-t162");
        Files.move(fixture.staging(), savedStaging);
        Path replaced = Files.createDirectory(fixture.staging());
        Files.createLink(fixture.identityLink(), fixture.target());
        Files.createLink(fixture.downloadJar(), fixture.target());

        assertThrows(IOException.class, () -> invokeDeleteOwnedStagingEntries(
                fixture, List.of(fixture.downloadJar(), fixture.identityLink())));

        assertTrue(Files.isDirectory(replaced));
        assertTrue(Files.isDirectory(savedStaging));
        assertTrue(Files.isSameFile(fixture.identityLink(), fixture.target()));
        assertTrue(Files.isSameFile(fixture.downloadJar(), fixture.target()));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(fixture.identityLink()));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(fixture.downloadJar()));
        assertArrayEquals(OTHER_CONTENT, Files.readAllBytes(fixture.target()));
    }

    @Test
    void t163ReplacedDownloadJarDifferentContentIsPreserved() throws Exception {
        StagingCleanupFixture fixture = prepareStagingCleanupFixture("t163", false, false);
        Path saved = fixture.game().resolve("saved-download-t163");
        Files.move(fixture.downloadJar(), saved);
        byte[] foreign = utf8("unrelated data");
        Files.write(fixture.downloadJar(), foreign);

        invokeDeleteOwnedStagingEntries(
                fixture, List.of(fixture.downloadJar(), fixture.identityLink()));

        assertArrayEquals(foreign, Files.readAllBytes(fixture.downloadJar()));
        assertTrue(Files.isRegularFile(fixture.identityLink()));
        assertTrue(Files.isSameFile(fixture.identityLink(), saved));
        assertArrayEquals(OLD_CONTENT, Files.readAllBytes(fixture.target()));
    }

    @Test
    void t164ReplacedDownloadJarSameContentDifferentObjectIsPreserved() throws Exception {
        StagingCleanupFixture fixture = prepareStagingCleanupFixture("t164", false, false);
        Path saved = fixture.game().resolve("saved-download-t164");
        Files.move(fixture.downloadJar(), saved);
        Files.write(fixture.downloadJar(), FIRST_CONTENT);
        Object foreignKey = fileKey(fixture.downloadJar());

        invokeDeleteOwnedStagingEntries(
                fixture, List.of(fixture.downloadJar(), fixture.identityLink()));

        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(fixture.downloadJar()));
        assertEquals(foreignKey, fileKey(fixture.downloadJar()));
        assertFalse(Files.isSameFile(fixture.downloadJar(), fixture.identityLink()));
        assertTrue(Files.isSameFile(fixture.identityLink(), saved));
        assertArrayEquals(OLD_CONTENT, Files.readAllBytes(fixture.target()));
    }

    @Test
    void t165ReplacedUnpublishedDownloadIdentityIsPreserved() throws Exception {
        StagingCleanupFixture fixture = prepareStagingCleanupFixture("t165", false, false);
        Path saved = fixture.game().resolve("saved-identity-t165");
        Files.move(fixture.identityLink(), saved);
        byte[] foreign = utf8("unrelated data");
        Files.write(fixture.identityLink(), foreign);

        invokeDeleteOwnedStagingEntries(
                fixture, List.of(fixture.downloadJar(), fixture.identityLink()));

        assertTrue(Files.isRegularFile(fixture.downloadJar()));
        assertArrayEquals(foreign, Files.readAllBytes(fixture.identityLink()));
        assertTrue(Files.isRegularFile(saved));
        assertArrayEquals(OLD_CONTENT, Files.readAllBytes(fixture.target()));
    }

    @Test
    void t166UnpublishedDualEntriesAreCleanedNormally() throws Exception {
        StagingCleanupFixture fixture = prepareStagingCleanupFixture("t166", false, false);

        invokeDeleteOwnedStagingEntries(
                fixture, List.of(fixture.downloadJar(), fixture.identityLink()));

        assertFalse(Files.exists(fixture.downloadJar()));
        assertFalse(Files.exists(fixture.identityLink()));
        List<String> remaining = entryNames(fixture.staging());
        assertFalse(remaining.contains("download.jar"));
        assertTrue(remaining.stream().noneMatch(name -> name.startsWith("download-identity-")));
        assertArrayEquals(OLD_CONTENT, Files.readAllBytes(fixture.target()));
    }

    @Test
    void t167BrokenCredentialRelationDuringCancelPreservesForeign() throws Exception {
        StagingCleanupFixture fixture = prepareStagingCleanupFixture("t167", false, false);
        Path saved = fixture.game().resolve("saved-identity-t167");
        Files.move(fixture.identityLink(), saved);

        invokeDeleteOwnedStagingEntries(
                fixture, List.of(fixture.downloadJar(), fixture.identityLink()));

        assertTrue(Files.isRegularFile(fixture.downloadJar()));
        assertFalse(Files.exists(fixture.identityLink()));
        assertTrue(Files.isRegularFile(saved));
        assertArrayEquals(OLD_CONTENT, Files.readAllBytes(fixture.target()));
    }

    @Test
    void t168FinalIdentityReadIOExceptionPreservesExceptionSemantics() throws Exception {
        StagingCleanupFixture fixture = prepareStagingCleanupFixture("t168", false, false);
        Path unreadable = fixture.staging().resolve("x".repeat(300));
        Object unreadableIdentity = newStagedFileIdentity(
                unreadable, null, FIRST_CONTENT.length, null, null);

        assertThrows(IOException.class, () -> invokePrivateStatic(
                "deleteOwnedStagingEntries",
                new Class<?>[]{stagingDirectoryClass(), stagedFileIdentityClass(),
                        Path.class, boolean.class, List.class},
                fixture.stagingDirectory(), unreadableIdentity, fixture.target(), false,
                List.of(unreadable)));

        Path game = game("t168-cleanup");
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path staging = Files.createDirectory(
                mods.resolve(".caml-mod-download-" + UUID.randomUUID()));
        Path markerDirectory = Files.createDirectory(
                staging.resolve(".caml-mod-download-owner-" + UUID.randomUUID()));
        Object stagingDirectory = newStagingDirectory(
                staging, null, markerDirectory, UUID.randomUUID().toString(), null);
        IOException primary = new IOException("primary t168");
        invokePrivateStatic(
                "cleanupStaging",
                new Class<?>[]{stagingDirectoryClass(), ownedIdentityLinkClass(),
                        stagedFileIdentityClass(), Path.class, Throwable.class, boolean.class},
                stagingDirectory, null, null, mods.resolve("demo.jar"), primary, false);
        assertEquals(1, primary.getSuppressed().length);
        assertInstanceOf(IOException.class, primary.getSuppressed()[0]);
        assertFalse(primary.getSuppressed()[0] == primary);
    }

    @Test
    void t169FirstDeleteFailureDoesNotDeleteSecondEntry() throws Exception {
        requirePosixDeletionDenied(root.resolve("capability-posix-delete-t169"));
        StagingCleanupFixture fixture = prepareStagingCleanupFixture("t169", false, false);
        var original = Files.getPosixFilePermissions(fixture.staging());
        IOException failure = null;
        try {
            Files.setPosixFilePermissions(
                    fixture.staging(), PosixFilePermissions.fromString("r-x------"));
            failure = assertThrows(IOException.class, () -> invokeDeleteOwnedStagingEntries(
                    fixture, List.of(fixture.downloadJar(), fixture.identityLink())));
        } finally {
            Files.setPosixFilePermissions(fixture.staging(), original);
        }

        assertTrue(failure != null, "删除失败应保留异常");
        assertTrue(Files.isRegularFile(fixture.downloadJar()));
        assertTrue(Files.isRegularFile(fixture.identityLink()));
        assertArrayEquals(OLD_CONTENT, Files.readAllBytes(fixture.target()));
    }

    @Test
    void t170ChangedStagingDirectoryMarkerOwnershipPreservesForeign() throws Exception {
        StagingCleanupFixture fixture = prepareStagingCleanupFixture("t170", false, true);
        Path savedStaging = fixture.game().resolve("saved-staging-t170");
        Files.move(fixture.staging(), savedStaging);
        Path replaced = Files.createDirectory(fixture.staging());
        Files.write(fixture.downloadJar(), FIRST_CONTENT);
        Files.createLink(fixture.identityLink(), fixture.downloadJar());

        assertThrows(IOException.class, () -> invokeDeleteOwnedStagingEntries(
                fixture, List.of(fixture.downloadJar(), fixture.identityLink())));

        assertTrue(Files.isDirectory(replaced));
        assertTrue(Files.isDirectory(savedStaging));
        assertTrue(Files.isSameFile(fixture.downloadJar(), fixture.identityLink()));
        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(fixture.downloadJar()));
        assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(fixture.identityLink()));
        assertArrayEquals(OLD_CONTENT, Files.readAllBytes(fixture.target()));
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

    private record StagingCredentials(
            Path markerPath,
            String markerContent,
            Path downloadIdentityPath
    ) {
    }

    private record DualCredentialWindow(
            Path game,
            Path mods,
            Path staging,
            Path target,
            Path primary,
            Path auxiliary
    ) {
    }

    private record DualCleanupState(
            DualCredentialWindow window,
            Object stagingDirectory,
            Object ownedIdentityLink,
            Object cleanupPlan
    ) {
    }

    private record StagingCleanupFixture(
            Path game,
            Path mods,
            Path staging,
            Path target,
            Path downloadJar,
            Path identityLink,
            Object stagingDirectory,
            Object stagedIdentity,
            boolean afterPublish
    ) {
    }

    @FunctionalInterface
    private interface CredentialMutation {
        void apply(DualCredentialWindow window) throws Exception;
    }

    @FunctionalInterface
    private interface FailureAssertion {
        void verify(Throwable failure, DualCredentialWindow window) throws Exception;
    }

    private DualCleanupState prepareDualCleanupState(String name) throws Exception {
        requireAllFileKeysUnavailable(root.resolve("capability-nofilekey-" + name));
        requireHardLinks(root.resolve("capability-hardlink-" + name));
        Path game = game(name);
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        Path staging = Files.createDirectory(
                mods.resolve(".caml-mod-download-" + UUID.randomUUID()));
        Object stagingDirectory = invokePrivateStatic(
                "captureStagingDirectory", new Class<?>[]{Path.class}, staging);
        Path primary = staging.resolve("target-identity");
        Path auxiliary = staging.resolve("target-identity-aux-" + UUID.randomUUID());
        Files.createLink(primary, target);
        Files.createLink(auxiliary, primary);
        Files.move(target, game.resolve("saved-old-target-" + name + ".jar"));
        Files.write(target, OTHER_CONTENT);
        String sha256 = HashVerifier.sha256(primary);
        Object owned = newOwnedIdentityLink(
                primary, null, auxiliary, null, FIRST_CONTENT.length, sha256);
        Object cleanupPlan = invokePrivateStatic(
                "decideIdentityCredentialCleanup",
                new Class<?>[]{ownedIdentityLinkClass(), Path.class},
                owned, target);
        assertCleanupPlanDeletesBoth(cleanupPlan);
        invokePrivateStatic(
                "listStagingEntries", new Class<?>[]{Path.class}, staging);
        assertEquals(sha256, HashVerifier.sha256(primary),
                "摘要完成后的旧凭据内容应仍与目标快照一致");
        return new DualCleanupState(
                new DualCredentialWindow(game, mods, staging, target, primary, auxiliary),
                stagingDirectory,
                owned,
                cleanupPlan);
    }

    private StagingCleanupFixture prepareStagingCleanupFixture(
            String name,
            boolean afterPublish,
            boolean markerBased
    ) throws Exception {
        requireHardLinks(root.resolve("capability-hardlink-" + name));
        Path game = game(name);
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = Files.write(
                mods.resolve("demo.jar"), afterPublish ? OTHER_CONTENT : OLD_CONTENT);
        Path staging = Files.createDirectory(
                mods.resolve(".caml-mod-download-" + UUID.randomUUID()));
        Object stagingDirectory;
        if (markerBased) {
            Path markerPath = staging.resolve(
                    ".caml-mod-download-owner-" + UUID.randomUUID());
            String markerContent = UUID.randomUUID().toString();
            Files.writeString(markerPath, markerContent, StandardCharsets.UTF_8);
            stagingDirectory = newStagingDirectory(
                    staging, null, markerPath, markerContent, null);
        } else {
            stagingDirectory = invokePrivateStatic(
                    "captureStagingDirectory", new Class<?>[]{Path.class}, staging);
        }
        Path downloadJar = staging.resolve("download.jar");
        Path identityLink = staging.resolve(
                "download-identity-" + UUID.randomUUID());
        byte[] stagedContent;
        if (afterPublish) {
            stagedContent = OTHER_CONTENT;
            Files.createLink(identityLink, target);
        } else {
            stagedContent = FIRST_CONTENT;
            Files.write(downloadJar, stagedContent);
            Files.createLink(identityLink, downloadJar);
        }
        Object stagedIdentity = newStagedFileIdentity(
                downloadJar, null, stagedContent.length, identityLink, null);
        return new StagingCleanupFixture(
                game,
                mods,
                staging,
                target,
                downloadJar,
                identityLink,
                stagingDirectory,
                stagedIdentity,
                afterPublish);
    }

    private static void invokeDeleteOwnedStagingEntries(
            StagingCleanupFixture fixture,
            List<Path> deletable
    ) throws Exception {
        invokePrivateStatic(
                "deleteOwnedStagingEntries",
                new Class<?>[]{
                        stagingDirectoryClass(),
                        stagedFileIdentityClass(),
                        Path.class,
                        boolean.class,
                        List.class
                },
                fixture.stagingDirectory(),
                fixture.stagedIdentity(),
                fixture.target(),
                fixture.afterPublish(),
                deletable);
    }

    private static Object newStagingDirectory(
            Path path,
            Object fileKey,
            Path markerPath,
            String markerContent,
            Object markerFileKey
    ) throws Exception {
        Constructor<?> constructor = stagingDirectoryClass().getDeclaredConstructor(
                Path.class, Object.class, Path.class, String.class, Object.class);
        constructor.setAccessible(true);
        return constructor.newInstance(path, fileKey, markerPath, markerContent, markerFileKey);
    }

    private static Object newStagedFileIdentity(
            Path path,
            Object fileKey,
            long size,
            Path identityLink,
            Object identityLinkFileKey
    ) throws Exception {
        Constructor<?> constructor = stagedFileIdentityClass().getDeclaredConstructor(
                Path.class, Object.class, long.class, Path.class, Object.class);
        constructor.setAccessible(true);
        return constructor.newInstance(
                path, fileKey, size, identityLink, identityLinkFileKey);
    }

    private static void requirePosixDeletionDenied(Path probeDirectory) throws IOException {
        Files.createDirectories(probeDirectory);
        if (!Files.getFileStore(probeDirectory)
                .supportsFileAttributeView(PosixFileAttributeView.class)) {
            Assumptions.assumeTrue(false, "当前平台不支持 POSIX 权限，无法构造删除失败场景");
            return;
        }
        Path probe = Files.createDirectory(
                probeDirectory.resolve("probe-" + UUID.randomUUID()));
        Path file = Files.write(probe.resolve("file"), FIRST_CONTENT);
        var original = Files.getPosixFilePermissions(probe);
        try {
            Files.setPosixFilePermissions(
                    probe, PosixFilePermissions.fromString("r-x------"));
            try {
                Files.delete(file);
                Assumptions.assumeTrue(false, "当前用户可绕过只读目录限制，无法构造删除失败场景");
            } catch (AccessDeniedException expected) {
                // 能力确认。
            }
        } finally {
            Files.setPosixFilePermissions(probe, original);
            Files.deleteIfExists(file);
            Files.deleteIfExists(probe);
        }
    }

    private static Object invokeDeleteOwnedCredentials(DualCleanupState state) throws Exception {
        return invokePrivateStatic(
                "deleteOwnedIdentityCredentials",
                new Class<?>[]{
                        stagingDirectoryClass(),
                        ownedIdentityLinkClass(),
                        Path.class,
                        identityCredentialCleanupClass()
                },
                state.stagingDirectory(),
                state.ownedIdentityLink(),
                state.window().target(),
                state.cleanupPlan());
    }

    private static Object newOwnedIdentityLink(
            Path primary,
            Object primaryFileKey,
            Path auxiliary,
            Object auxiliaryFileKey,
            long targetSize,
            String targetSha256
    ) throws Exception {
        Constructor<?> constructor = ownedIdentityLinkClass().getDeclaredConstructor(
                Path.class, Object.class, Path.class, Object.class, long.class, String.class);
        constructor.setAccessible(true);
        return constructor.newInstance(
                primary, primaryFileKey, auxiliary, auxiliaryFileKey, targetSize, targetSha256);
    }

    private static void assertCleanupPlanDeletesBoth(Object cleanupPlan) throws Exception {
        assertTrue(cleanupPlanDeletesPrimary(cleanupPlan),
                "初步清理决定应允许删除主凭据");
        assertTrue(cleanupPlanDeletesAuxiliary(cleanupPlan),
                "初步清理决定应允许删除辅助凭据");
    }

    private static boolean cleanupPlanDeletesPrimary(Object cleanupPlan) throws Exception {
        return invokeBooleanAccessor(cleanupPlan, "deletePrimary");
    }

    private static boolean cleanupPlanDeletesAuxiliary(Object cleanupPlan) throws Exception {
        return invokeBooleanAccessor(cleanupPlan, "deleteAuxiliary");
    }

    private static boolean invokeBooleanAccessor(Object target, String name) throws Exception {
        Method method = target.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        return (boolean) method.invoke(target);
    }

    private static Object invokePrivateStatic(
            String name,
            Class<?>[] parameterTypes,
            Object... arguments
    ) throws Exception {
        Method method = ModDownloadTransaction.class.getDeclaredMethod(name, parameterTypes);
        method.setAccessible(true);
        try {
            return method.invoke(null, arguments);
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Exception exception) {
                throw exception;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw failure;
        }
    }

    private static Class<?> stagingDirectoryClass() throws ClassNotFoundException {
        return nestedTransactionClass("StagingDirectory");
    }

    private static Class<?> stagedFileIdentityClass() throws ClassNotFoundException {
        return nestedTransactionClass("StagedFileIdentity");
    }

    private static Class<?> ownedIdentityLinkClass() throws ClassNotFoundException {
        return nestedTransactionClass("OwnedIdentityLink");
    }

    private static Class<?> identityCredentialCleanupClass() throws ClassNotFoundException {
        return nestedTransactionClass("IdentityCredentialCleanup");
    }

    private static Class<?> nestedTransactionClass(String simpleName) throws ClassNotFoundException {
        for (Class<?> nested : ModDownloadTransaction.class.getDeclaredClasses()) {
            if (nested.getSimpleName().equals(simpleName)) {
                return nested;
            }
        }
        throw new ClassNotFoundException(simpleName);
    }

    private static StagingCredentials captureStagingCredentials(Path staging) throws IOException {
        Path markerPath = null;
        String markerContent = null;
        Path downloadIdentityPath = null;
        for (String name : entryNames(staging)) {
            Path entry = staging.resolve(name);
            if (name.startsWith(".caml-mod-download-owner-")) {
                assertTrue(markerPath == null, "暂存目录不应存在多个所有权标记: " + name);
                assertTrue(name.substring(".caml-mod-download-owner-".length()).matches(
                                "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"),
                        "目录所有权标记名称结构非法: " + name);
                assertRegularNonSymlink(entry);
                markerContent = Files.readString(entry, StandardCharsets.UTF_8);
                assertEquals(UUID.fromString(markerContent).toString(), markerContent,
                        "目录所有权标记内容不是规范 UUID");
                markerPath = entry;
            } else if (name.startsWith("download-identity-")) {
                assertTrue(downloadIdentityPath == null,
                        "暂存目录不应存在多个下载文件身份凭据: " + name);
                assertTrue(name.substring("download-identity-".length()).matches(
                                "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"),
                        "下载文件身份凭据名称结构非法: " + name);
                assertRegularNonSymlink(entry);
                downloadIdentityPath = entry;
            } else {
                assertFalse(name.equals("target-identity") || name.startsWith("target-identity-aux-"),
                        "目标原本不存在时不应出现目标身份凭据: " + name);
            }
        }
        return new StagingCredentials(markerPath, markerContent, downloadIdentityPath);
    }

    private static void assertExpectedStagingResidue(
            Path staging,
            List<String> expectedBusinessEntries,
            StagingCredentials credentials,
            boolean expectDownloadIdentityRetained,
            Path expectedDownloadIdentityTarget
    ) throws IOException {
        List<String> actual = new ArrayList<>(entryNames(staging));
        if (credentials.markerPath() != null) {
            String markerName = credentials.markerPath().getFileName().toString();
            assertTrue(actual.remove(markerName), "目录所有权标记不得被删除: " + markerName);
            assertRegularNonSymlink(credentials.markerPath());
            assertEquals(credentials.markerContent(),
                    Files.readString(credentials.markerPath(), StandardCharsets.UTF_8));
        } else {
            assertTrue(actual.stream().noneMatch(name -> name.startsWith(".caml-mod-download-owner-")),
                    "不应出现未声明的目录所有权标记: " + actual);
        }
        if (credentials.downloadIdentityPath() != null) {
            String identityName = credentials.downloadIdentityPath().getFileName().toString();
            if (expectDownloadIdentityRetained) {
                assertTrue(actual.remove(identityName),
                        "合法下载文件身份凭据不得被删除: " + identityName);
                assertRegularNonSymlink(credentials.downloadIdentityPath());
                assertTrue(expectedDownloadIdentityTarget != null,
                        "需要提供下载文件身份凭据应指向的原文件对象");
                assertTrue(Files.isSameFile(
                                credentials.downloadIdentityPath(), expectedDownloadIdentityTarget),
                        "下载文件身份凭据未指向原下载文件对象");
            } else {
                assertTrue(actual.stream().noneMatch(name -> name.startsWith("download-identity-")),
                        "下载文件身份凭据应已清理: " + actual);
            }
        } else if (actual.stream().anyMatch(name -> name.startsWith("download-identity-"))) {
            fail("出现了未声明的下载文件身份凭据: " + actual);
        }
        List<String> expectedSorted = expectedBusinessEntries.stream().sorted().toList();
        actual.sort(String::compareTo);
        assertEquals(expectedSorted, actual,
                "暂存目录业务条目必须精确匹配，不得残留未声明辅助条目");
    }

    private static void assertRegularNonSymlink(Path path) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(
                path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        assertFalse(attributes.isSymbolicLink(), "条目不得为符号链接: " + path);
        assertTrue(attributes.isRegularFile(), "条目必须为普通文件: " + path);
    }

    private static List<Path> auxiliaryCredentials(Path staging) throws IOException {
        try (Stream<Path> entries = Files.list(staging)) {
            return entries
                    .filter(path -> path.getFileName().toString()
                            .startsWith("target-identity-aux-"))
                    .toList();
        }
    }

    private static Path singleAuxiliaryCredential(Path staging) throws IOException {
        List<Path> auxiliary = auxiliaryCredentials(staging);
        assertEquals(1, auxiliary.size(), "应恰好存在一个目标辅助身份凭据");
        String name = auxiliary.getFirst().getFileName().toString();
        assertTrue(name.substring("target-identity-aux-".length()).matches(
                        "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"),
                "目标辅助身份凭据名称结构非法: " + name);
        return auxiliary.getFirst();
    }

    private static void assertDualTargetCredentials(Path staging, Path target) throws IOException {
        Path primary = staging.resolve("target-identity");
        Path auxiliary = singleAuxiliaryCredential(staging);
        assertRegularNonSymlink(primary);
        assertRegularNonSymlink(auxiliary);
        assertTrue(Files.isSameFile(primary, auxiliary), "主、辅助身份凭据必须指向同一对象");
        assertTrue(Files.isSameFile(primary, target), "主身份凭据必须指向原目标对象");
        assertTrue(Files.isSameFile(auxiliary, target), "辅助身份凭据必须指向原目标对象");
    }

    private static void assertOnlyModFile(Path mods, String name, byte[] expected)
            throws IOException, InterruptedException {
        assertEquals(List.of(name), entryNames(mods));
        assertArrayEquals(expected, Files.readAllBytes(mods.resolve(name)));
        assertEquals(0, lockReferenceCount(mods));
        assertDirectoryLockFree(mods);
    }

    private void runDualCredentialScenario(
            String name,
            boolean needsSymlink,
            CredentialMutation mutation,
            FailureAssertion assertion
    ) throws Exception {
        if (needsSymlink) {
            requireSymbolicLinks(root.resolve("capability-symlink-" + name));
        }
        Path game = game(name);
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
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
                assertDualTargetCredentials(staging, target);
                DualCredentialWindow window = new DualCredentialWindow(
                        game,
                        mods,
                        staging,
                        target,
                        staging.resolve("target-identity"),
                        singleAuxiliaryCredential(staging));
                mutation.apply(window);
                held.close();
                held = null;
                Throwable failure = awaitFailure(future, 15);
                assertion.verify(failure, window);
            } finally {
                route.release();
                if (held != null) {
                    held.close();
                }
                shutdown(workers);
            }
        }
    }

    private void assertAlternatingReplacements(
            Path game,
            Path mods,
            TestHttpServer server,
            int replacements
    ) throws Exception {
        Files.write(mods.resolve("demo.jar"), FIRST_CONTENT);
        for (int index = 1; index <= replacements; index++) {
            byte[] expected = index % 2 == 1 ? OTHER_CONTENT : FIRST_CONTENT;
            String path = index % 2 == 1 ? "/other.jar" : "/first.jar";
            int requestsBefore = server.totalRequests();
            ModDownloadResult result = download(service(),
                    file(server, path, "demo.jar", expected), game,
                    new DownloadCancellationToken());
            assertEquals(mods.resolve("demo.jar"), result.path());
            assertEquals(requestsBefore + 1, server.totalRequests(),
                    "交替替换不得被缓存命中跳过");
            assertOnlyModFile(mods, "demo.jar", expected);
        }
    }

    private static void requireNoFileKey(Path probeDirectory) throws IOException {
        Files.createDirectories(probeDirectory);
        Path probe = Files.writeString(
                probeDirectory.resolve("filekey-probe"), "probe", StandardCharsets.UTF_8);
        Assumptions.assumeTrue(fileKeyForPathForTest(probe) == null,
                "当前平台提供 fileKey，缺失路径通过仓库外隔离副本故障注入验证");
    }

    private static void requireFileKeyAvailable(Path probeDirectory) throws IOException {
        Files.createDirectories(probeDirectory);
        Path probe = Files.writeString(
                probeDirectory.resolve("filekey-probe"), "probe", StandardCharsets.UTF_8);
        Assumptions.assumeTrue(fileKeyForPathForTest(probe) != null,
                "当前为 fileKey 不可用模拟环境，该用例仅适用于 fileKey 可用环境");
    }

    private static void requireTargetKeyUnavailablePrimaryAvailable(Path probeDirectory)
            throws IOException {
        Files.createDirectories(probeDirectory);
        Path outside = Files.writeString(
                probeDirectory.resolve("target-probe.jar"), "probe", StandardCharsets.UTF_8);
        Path staging = Files.createDirectory(
                probeDirectory.resolve(".caml-mod-download-probe"));
        Path inside = Files.writeString(
                staging.resolve("download-identity-probe"), "probe", StandardCharsets.UTF_8);
        Assumptions.assumeTrue(fileKeyForPathForTest(outside) == null
                        && fileKeyForPathForTest(inside) != null,
                "需要目标 fileKey 缺失且身份链接 fileKey 可用的环境 B");
    }

    private static void requireAllFileKeysUnavailable(Path probeDirectory) throws IOException {
        Files.createDirectories(probeDirectory);
        Path outside = Files.writeString(
                probeDirectory.resolve("target-probe.jar"), "probe", StandardCharsets.UTF_8);
        Path staging = Files.createDirectory(
                probeDirectory.resolve(".caml-mod-download-probe"));
        Path inside = Files.writeString(
                staging.resolve("download.jar"), "probe", StandardCharsets.UTF_8);
        Assumptions.assumeTrue(fileKeyForPathForTest(outside) == null
                        && fileKeyForPathForTest(staging) == null
                        && fileKeyForPathForTest(inside) == null,
                "需要目标、暂存目录与暂存文件 fileKey 均不可用的环境 E");
    }

    private static void requireStagedFileKeyUnavailable(Path probeDirectory) throws IOException {
        Files.createDirectories(probeDirectory);
        Path staging = Files.createDirectory(
                probeDirectory.resolve(".caml-mod-download-probe"));
        Path inside = Files.writeString(
                staging.resolve("download.jar"), "probe", StandardCharsets.UTF_8);
        Assumptions.assumeTrue(fileKeyForPathForTest(inside) == null,
                "需要暂存文件 fileKey 不可用的环境 D");
    }

    private static Object fileKeyForPathForTest(Path path) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(
                path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        return fileKeyForTest(attributes);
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
