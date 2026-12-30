package org.chs.camlauncher.backend.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadPolicy;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.instance.install.ModDirectoryLock;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.mod.model.ModContentType;
import org.chs.camlauncher.backend.mod.model.ModDownloadResult;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SharedModDownloadConcurrencyTest {
    private static final byte[] OLD_CONTENT = utf8("old-mod");
    private static final byte[] OTHER_CONTENT = utf8("other-mod");
    private static final byte[] FIRST_CONTENT = utf8("first-mod");
    private static final String SNAPSHOT_KEY = "modStateSnapshot";

    @TempDir
    Path root;

    @Test
    void c01UpdateThenOrdinaryDownloadRejectsOverwrite() throws Exception {
        Fixture fixture = noneFixture("c01", files("old.jar", OLD_CONTENT));
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            Route updateRoute = server.route("/update.jar", FIRST_CONTENT, false);
            Route downloadRoute = server.route("/new.jar", OTHER_CONTENT, true);
            server.start();
            try {
                ModFile updateFile = modFile(server.uri("/update.jar"), "new.jar",
                        FIRST_CONTENT);
                ModFile downloadFile = modFile(server.uri("/new.jar"), "new.jar",
                        OTHER_CONTENT);
                Future<ModDownloadResult> downloadFuture = workers.submit(() ->
                        backend.downloads().downloadMod(
                                downloadFile, fixture.game(), "B",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));

                assertTrue(downloadRoute.awaitRequest(10, TimeUnit.SECONDS),
                        "普通下载未进入 HTTP");
                ModDownloadResult updateResult = backend.instances().updateInstanceMod(
                        fixture.game(), "A", "old.jar", updateFile,
                        VersionIsolationMode.NONE, DownloadListener.NONE,
                        new DownloadCancellationToken());
                assertTrue(updateRoute.awaitCompleted(10, TimeUnit.SECONDS),
                        "更新请求未完成");
                assertArrayEquals(FIRST_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("new.jar")));
                assertEquals("ENABLED", explicitState(
                        fixture.data(), fixture.mods(), "new.jar"));

                downloadRoute.release();
                Outcome outcome = awaitOutcome(downloadFuture, 15);
                assertNull(server.handlerFailure.get());

                Path finalJar = fixture.mods().resolve("new.jar");
                String actualContent = Files.exists(finalJar)
                        ? new String(Files.readAllBytes(finalJar), StandardCharsets.UTF_8)
                        : "<absent>";
                String summary = "http=" + server.totalRequests()
                        + ", entries=" + entryNames(fixture.mods())
                        + ", new.jar=" + actualContent
                        + ", old.jar.exists=" + Files.exists(
                                fixture.mods().resolve("old.jar"))
                        + ", state=" + explicitState(
                                fixture.data(), fixture.mods(), "new.jar")
                        + ", B=" + outcome.describe();
                assertTrue(outcome.failure instanceof IOException,
                        "B 应以 IOException 拒绝覆盖更新结果; actual: " + summary);
                assertTargetAppearedConflict(outcome.failure, summary);
                assertArrayEquals(FIRST_CONTENT, Files.readAllBytes(finalJar),
                        "new.jar 必须保持 A 的更新结果; actual: " + summary);
                assertFalse(Files.exists(fixture.mods().resolve("old.jar")),
                        "A 更新后 old.jar 不应存在; actual: " + summary);
                assertEquals("ENABLED", explicitState(
                        fixture.data(), fixture.mods(), "new.jar"),
                        "配置应保持 A 提交的 ENABLED; actual: " + summary);
                assertEquals(2, server.totalRequests(),
                        "A 更新与 B 普通下载各发出一次请求; actual: " + summary);
                assertTrue(updateResult
                        instanceof org.chs.camlauncher.backend.mod.model.DownloadedFile);
                assertNoDownloadStaging(fixture.mods(), summary);
            } finally {
                downloadRoute.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void red02DisabledVariantBlocksOrdinaryDownloadWithoutHttp() throws Exception {
        byte[] preserved = utf8("preserved-disabled");
        Fixture fixture = noneFixture("red02",
                files("new.jar.DISABLED", preserved));
        SettingsService settings = new SettingsService(fixture.data());
        settings.setModDisabledForDirectory(fixture.mods(), "new.jar", true);
        byte[] settingsBefore = Files.readAllBytes(fixture.data().resolve("settings.properties"));
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            server.route("/new.jar", OTHER_CONTENT, false);
            server.start();
            ModFile file = modFile(server.uri("/new.jar"), "new.jar", OTHER_CONTENT);

            Outcome outcome = callOutcome(() -> backend.downloads().downloadMod(
                    file, fixture.game(), "A", VersionIsolationMode.NONE,
                    DownloadListener.NONE, new DownloadCancellationToken()));

            Path disabled = fixture.mods().resolve("new.jar.DISABLED");
            String summary = "http=" + server.totalRequests()
                    + ", entries=" + entryNames(fixture.mods())
                    + ", disabledBytes=" + (Files.exists(disabled)
                    ? new String(Files.readAllBytes(disabled), StandardCharsets.UTF_8)
                    : "<absent>")
                    + ", enabledExists=" + Files.exists(fixture.mods().resolve("new.jar"))
                    + ", state=" + explicitState(fixture.data(), fixture.mods(), "new.jar")
                    + ", outcome=" + outcome.describe();
            assertTrue(outcome.failure instanceof IOException,
                    "禁用变体存在时必须拒绝普通下载; actual: " + summary);
            assertEquals(0, server.totalRequests(),
                    "冲突预检必须在 HTTP 前拒绝; actual: " + summary);
            assertEquals(List.of("new.jar.DISABLED"), entryNames(fixture.mods()),
                    "不得产生与禁用变体并存的 new.jar; actual: " + summary);
            assertArrayEquals(preserved, Files.readAllBytes(disabled),
                    "禁用变体内容不得变化; actual: " + summary);
            assertArrayEquals(settingsBefore,
                    Files.readAllBytes(fixture.data().resolve("settings.properties")),
                    "配置不得被普通下载修改; actual: " + summary);
            assertEquals("DISABLED", explicitState(
                    fixture.data(), fixture.mods(), "new.jar"));
        }
    }

    @Test
    void red03ForeignPartFilesArePreservedByOrdinaryDownload() throws Exception {
        byte[] preservedPart = utf8("preserved-part");
        byte[] preservedMeta = utf8("preserved-meta");
        Fixture fixture = noneFixture("red03", files(
                "new.jar.part", preservedPart,
                "new.jar.part.json", preservedMeta));
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            server.route("/new.jar", OTHER_CONTENT, false);
            server.start();
            ModFile file = modFile(server.uri("/new.jar"), "new.jar", OTHER_CONTENT);

            Outcome outcome = callOutcome(() -> backend.downloads().downloadMod(
                    file, fixture.game(), "A", VersionIsolationMode.NONE,
                    DownloadListener.NONE, new DownloadCancellationToken()));

            Path part = fixture.mods().resolve("new.jar.part");
            Path meta = fixture.mods().resolve("new.jar.part.json");
            String summary = "http=" + server.totalRequests()
                    + ", entries=" + entryNames(fixture.mods())
                    + ", part.exists=" + Files.exists(part)
                    + ", meta.exists=" + Files.exists(meta)
                    + ", outcome=" + outcome.describe();
            assertNull(outcome.failure, "普通下载应成功; actual: " + summary);
            assertArrayEquals(OTHER_CONTENT,
                    Files.readAllBytes(fixture.mods().resolve("new.jar")),
                    "new.jar 应下载成功; actual: " + summary);
            assertTrue(Files.exists(part), "外来 new.jar.part 不得被清理; actual: " + summary);
            assertTrue(Files.exists(meta),
                    "外来 new.jar.part.json 不得被清理; actual: " + summary);
            assertArrayEquals(preservedPart, Files.readAllBytes(part),
                    "外来 new.jar.part 字节不得变化; actual: " + summary);
            assertArrayEquals(preservedMeta, Files.readAllBytes(meta),
                    "外来 new.jar.part.json 字节不得变化; actual: " + summary);
            assertNoDownloadStaging(fixture.mods(), summary);
        }
    }

    @Test
    void red04CacheHitAvoidsHttp() throws Exception {
        Fixture fixture = noneFixture("red04", files("new.jar", FIRST_CONTENT));
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            server.route("/new.jar", FIRST_CONTENT, false);
            server.start();
            ModFile file = modFile(server.uri("/new.jar"), "new.jar", FIRST_CONTENT);

            Outcome outcome = callOutcome(() -> backend.downloads().downloadMod(
                    file, fixture.game(), "A", VersionIsolationMode.NONE,
                    DownloadListener.NONE, new DownloadCancellationToken()));

            String summary = "http=" + server.totalRequests()
                    + ", entries=" + entryNames(fixture.mods())
                    + ", outcome=" + outcome.describe();
            assertNull(outcome.failure, "合法缓存命中应成功; actual: " + summary);
            assertEquals(fixture.mods().resolve("new.jar"), outcome.result.path(),
                    "必须返回最终路径; actual: " + summary);
            assertEquals(0, server.totalRequests(),
                    "合法缓存命中不得发出 HTTP; actual: " + summary);
            assertArrayEquals(FIRST_CONTENT,
                    Files.readAllBytes(fixture.mods().resolve("new.jar")));
            assertNoDownloadStaging(fixture.mods(), summary);
        }
    }

    @Test
    void red05SerialReplacementRemainsAllowed() throws Exception {
        Fixture fixture = noneFixture("red05", files("new.jar", FIRST_CONTENT));
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            server.route("/new.jar", OTHER_CONTENT, false);
            server.start();
            ModFile file = modFile(server.uri("/new.jar"), "new.jar", OTHER_CONTENT);

            Outcome outcome = callOutcome(() -> backend.downloads().downloadMod(
                    file, fixture.game(), "A", VersionIsolationMode.NONE,
                    DownloadListener.NONE, new DownloadCancellationToken()));

            String summary = "http=" + server.totalRequests()
                    + ", entries=" + entryNames(fixture.mods())
                    + ", outcome=" + outcome.describe();
            assertNull(outcome.failure, "无并发变化时允许合法串行替换; actual: " + summary);
            assertEquals(1, server.totalRequests(),
                    "内容不同且无缓存命中时应请求 HTTP; actual: " + summary);
            assertArrayEquals(OTHER_CONTENT,
                    Files.readAllBytes(fixture.mods().resolve("new.jar")),
                    "目标应替换为请求内容; actual: " + summary);
            assertNoDownloadStaging(fixture.mods(), summary);
        }
    }

    @Test
    void c02OrdinaryDownloadPublishesFirstThenUpdateRejects() throws Exception {
        Fixture fixture = noneFixture("c02", files("old.jar", OLD_CONTENT));
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            Route updateRoute = server.route("/update.jar", FIRST_CONTENT, true);
            server.route("/download.jar", OTHER_CONTENT, false);
            server.start();
            ModFile updateFile = modFile(server.uri("/update.jar"), "new.jar", FIRST_CONTENT);
            ModFile downloadFile = modFile(server.uri("/download.jar"), "new.jar", OTHER_CONTENT);
            try {
                Future<ModDownloadResult> updateFuture = workers.submit(() ->
                        backend.instances().updateInstanceMod(
                                fixture.game(), "A", "old.jar", updateFile,
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(updateRoute.awaitRequest(10, TimeUnit.SECONDS),
                        "更新下载未进入 HTTP");

                ModDownloadResult downloadResult = backend.downloads().downloadMod(
                        downloadFile, fixture.game(), "B", VersionIsolationMode.NONE,
                        DownloadListener.NONE, new DownloadCancellationToken());
                assertEquals(fixture.mods().resolve("new.jar"), downloadResult.path());
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("new.jar")));

                updateRoute.release();
                assertInstanceOf(IOException.class, awaitFailure(updateFuture, 15));
                assertArrayEquals(OLD_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("old.jar")));
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("new.jar")));
                assertNull(explicitState(fixture.data(), fixture.mods(), "new.jar"));
                assertNoDownloadStaging(fixture.mods(), "c02");
            } finally {
                updateRoute.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void c03TwoNoneDownloadsSameMissingTargetSerialize() throws Exception {
        runMissingTargetRace("c03-a", true);
        runMissingTargetRace("c03-b", false);
    }

    @Test
    void c04TwoNoneDownloadsSameExistingTargetSerialize() throws Exception {
        runExistingTargetRace("c04-a", true);
        runExistingTargetRace("c04-b", false);
    }

    @Test
    void c05SameTargetSameContentConcurrentDoesNotClaimForeignWinner() throws Exception {
        Fixture fixture = noneFixture("c05", Map.of());
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            Route routeA = server.route("/a.jar", OTHER_CONTENT, true);
            Route routeB = server.route("/b.jar", OTHER_CONTENT, true);
            server.start();
            ModFile fileA = modFile(server.uri("/a.jar"), "demo.jar", OTHER_CONTENT);
            ModFile fileB = modFile(server.uri("/b.jar"), "demo.jar", OTHER_CONTENT);
            try {
                Future<ModDownloadResult> futureA = workers.submit(() ->
                        backend.downloads().downloadMod(fileA, fixture.game(), "A",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                Future<ModDownloadResult> futureB = workers.submit(() ->
                        backend.downloads().downloadMod(fileB, fixture.game(), "B",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(routeA.awaitRequest(10, TimeUnit.SECONDS));
                assertTrue(routeB.awaitRequest(10, TimeUnit.SECONDS));

                routeA.release();
                assertEquals(fixture.mods().resolve("demo.jar"),
                        awaitSuccess(futureA).path());
                routeB.release();
                assertInstanceOf(IOException.class, awaitFailure(futureB, 15));

                assertEquals(List.of("demo.jar"), entryNames(fixture.mods()));
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("demo.jar")));
                assertEquals(2, server.totalRequests());
                assertNoDownloadStaging(fixture.mods(), "c05");
                assertEquals(0, lockReferenceCount(fixture.mods()));
            } finally {
                routeA.release();
                routeB.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void c06DifferentTargetsDownloadConcurrently() throws Exception {
        Fixture fixture = noneFixture("c06", Map.of());
        byte[] contentA = utf8("concurrent-a");
        byte[] contentB = utf8("concurrent-b");
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            Route routeA = server.route("/a.jar", contentA, true);
            Route routeB = server.route("/b.jar", contentB, true);
            server.start();
            ModFile fileA = modFile(server.uri("/a.jar"), "a.jar", contentA);
            ModFile fileB = modFile(server.uri("/b.jar"), "b.jar", contentB);
            try {
                Future<ModDownloadResult> futureA = workers.submit(() ->
                        backend.downloads().downloadMod(fileA, fixture.game(), "A",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                Future<ModDownloadResult> futureB = workers.submit(() ->
                        backend.downloads().downloadMod(fileB, fixture.game(), "B",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(routeA.awaitRequest(10, TimeUnit.SECONDS));
                assertTrue(routeB.awaitRequest(10, TimeUnit.SECONDS));
                routeA.release();
                routeB.release();

                awaitSuccess(futureA);
                awaitSuccess(futureB);
                assertEquals(List.of("a.jar", "b.jar"), entryNames(fixture.mods()));
                assertArrayEquals(contentA,
                        Files.readAllBytes(fixture.mods().resolve("a.jar")));
                assertArrayEquals(contentB,
                        Files.readAllBytes(fixture.mods().resolve("b.jar")));
                assertEquals(2, server.totalRequests());
                assertNoDownloadStaging(fixture.mods(), "c06");
                assertEquals(0, lockReferenceCount(fixture.mods()));
            } finally {
                routeA.release();
                routeB.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void c07ToggleDisablingTargetDuringDownloadRejectsDownload() throws Exception {
        Fixture fixture = noneFixture("c07", files("demo.jar", FIRST_CONTENT));
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            ModFile file = modFile(server.uri("/demo.jar"), "demo.jar", OTHER_CONTENT);
            try {
                Future<ModDownloadResult> downloadFuture = workers.submit(() ->
                        backend.downloads().downloadMod(file, fixture.game(), "A",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(route.awaitRequest(10, TimeUnit.SECONDS));

                Future<?> toggleFuture = workers.submit(() -> {
                    backend.instances().setModDisabled(
                            fixture.game(), "B", "demo.jar", true,
                            VersionIsolationMode.NONE);
                    return null;
                });
                toggleFuture.get(10, TimeUnit.SECONDS);
                assertFalse(Files.exists(fixture.mods().resolve("demo.jar")));
                assertTrue(Files.exists(fixture.mods().resolve("demo.jar.disabled")));
                assertTrue(entryNames(fixture.mods()).stream()
                        .anyMatch(name -> name.startsWith(".caml-mod-download-")));
                assertEquals("DISABLED", explicitState(
                        fixture.data(), fixture.mods(), "demo.jar"));

                route.release();
                assertInstanceOf(IOException.class, awaitFailure(downloadFuture, 15));
                assertEquals(List.of("demo.jar.disabled"), entryNames(fixture.mods()));
                assertArrayEquals(FIRST_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("demo.jar.disabled")));
                assertEquals("DISABLED", explicitState(
                        fixture.data(), fixture.mods(), "demo.jar"));
                assertNoDownloadStaging(fixture.mods(), "c07");
                assertEquals(0, lockReferenceCount(fixture.mods()));
            } finally {
                route.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void c08NoMoveToggleDuringDownloadDoesNotBlockHttpOrChangeConfig() throws Exception {
        Fixture fixture = noneFixture("c08", files("demo.jar", FIRST_CONTENT));
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            Route route = server.route("/demo.jar", OTHER_CONTENT, true);
            server.start();
            ModFile file = modFile(server.uri("/demo.jar"), "demo.jar", OTHER_CONTENT);
            try {
                Future<ModDownloadResult> downloadFuture = workers.submit(() ->
                        backend.downloads().downloadMod(file, fixture.game(), "A",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(route.awaitRequest(10, TimeUnit.SECONDS));

                Future<?> toggleFuture = workers.submit(() -> {
                    backend.instances().setModDisabled(
                            fixture.game(), "B", "demo.jar", false,
                            VersionIsolationMode.NONE);
                    return null;
                });
                toggleFuture.get(10, TimeUnit.SECONDS);
                assertEquals("ENABLED", explicitState(
                        fixture.data(), fixture.mods(), "demo.jar"));
                assertArrayEquals(FIRST_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("demo.jar")));

                route.release();
                assertEquals(fixture.mods().resolve("demo.jar"),
                        awaitSuccess(downloadFuture).path());
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("demo.jar")));
                assertEquals("ENABLED", explicitState(
                        fixture.data(), fixture.mods(), "demo.jar"));
                assertNoDownloadStaging(fixture.mods(), "c08");
                assertEquals(0, lockReferenceCount(fixture.mods()));
            } finally {
                route.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void c09OrdinaryDownloadCannotPassPrecheckWhileUpdateHoldsDirectoryLock()
            throws Exception {
        Fixture fixture = noneFixture("c09", files("old.jar", OLD_CONTENT));
        CountDownLatch updatePersistEntered = new CountDownLatch(1);
        CountDownLatch releaseUpdatePersist = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            server.route("/other.jar", OTHER_CONTENT, false);
            server.start();
            ModFile downloadFile = modFile(server.uri("/other.jar"), "other.jar",
                    OTHER_CONTENT);
            try {
                Future<?> updateFuture = workers.submit(() -> {
                    ModUpdateTransaction.execute(
                            fixture.mods(),
                            "old.jar",
                            "new.jar",
                            new DownloadCancellationToken(),
                            () -> false,
                            destination -> Files.write(destination, FIRST_CONTENT),
                            disabled -> {
                                updatePersistEntered.countDown();
                                awaitPersistRelease(releaseUpdatePersist);
                            });
                    return null;
                });
                assertTrue(updatePersistEntered.await(10, TimeUnit.SECONDS));
                assertEquals(1, lockReferenceCount(fixture.mods()));

                Future<ModDownloadResult> downloadFuture = workers.submit(() ->
                        backend.downloads().downloadMod(downloadFile, fixture.game(), "B",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(awaitLockReferenceCount(
                                fixture.mods(), 2, 5, TimeUnit.SECONDS),
                        "普通下载未登记等待更新持有的目录锁");
                assertEquals(0, server.totalRequests(),
                        "目录锁被更新持有时普通下载不得进入 HTTP");

                releaseUpdatePersist.countDown();
                updateFuture.get(15, TimeUnit.SECONDS);
                assertEquals(fixture.mods().resolve("other.jar"),
                        awaitSuccess(downloadFuture).path());
                assertArrayEquals(FIRST_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("new.jar")));
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("other.jar")));
                assertFalse(Files.exists(fixture.mods().resolve("old.jar")));
                assertNoDownloadStaging(fixture.mods(), "c09");
                assertEquals(0, lockReferenceCount(fixture.mods()));
            } finally {
                releaseUpdatePersist.countDown();
                shutdown(workers);
            }
        }
    }

    @Test
    void c11DifferentFullInstancesUseIndependentDirectoryLocks() throws Exception {
        Path base = root.resolve("c11");
        Path game = Files.createDirectories(base.resolve("game"));
        Path data = Files.createDirectories(base.resolve("data"));
        Path modsA = Files.createDirectories(game.resolve("versions/A/mods"));
        Path modsB = Files.createDirectories(game.resolve("versions/B/mods"));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();
            ModFile file = modFile(server.uri("/demo.jar"), "demo.jar", OTHER_CONTENT);
            ModDirectoryLock heldA = ModDirectoryLock.acquire(modsA);
            try {
                Future<ModDownloadResult> future = workers.submit(() ->
                        backend.downloads().downloadMod(file, game, "B",
                                VersionIsolationMode.FULL, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                ModDownloadResult result = future.get(10, TimeUnit.SECONDS);
                assertEquals(modsB.resolve("demo.jar"), result.path());
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(modsB.resolve("demo.jar")));
                assertFalse(Files.exists(modsA.resolve("demo.jar")));
                assertEquals(0, lockReferenceCount(modsB));
            } finally {
                heldA.close();
                shutdown(workers);
            }
        }
        assertEquals(0, lockReferenceCount(modsA));
    }

    @Test
    void c12NoneAndModpackForcedFullUseDifferentActualDirectories() throws Exception {
        Path base = root.resolve("c12");
        Path game = Files.createDirectories(base.resolve("game"));
        Path data = Files.createDirectories(base.resolve("data"));
        Path rootMods = Files.createDirectories(game.resolve("mods"));
        Path packVersion = Files.createDirectories(game.resolve("versions/P"));
        Files.writeString(packVersion.resolve("P.json"), "{}", StandardCharsets.UTF_8);
        Files.writeString(packVersion.resolve(".caml-modpack.json"), "{}",
                StandardCharsets.UTF_8);
        Path packMods = packVersion.resolve("mods");
        ExecutorService workers = Executors.newSingleThreadExecutor();
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
            server.route("/demo.jar", OTHER_CONTENT, false);
            server.start();
            ModFile file = modFile(server.uri("/demo.jar"), "demo.jar", OTHER_CONTENT);
            ModDirectoryLock heldRoot = ModDirectoryLock.acquire(rootMods);
            try {
                Future<ModDownloadResult> future = workers.submit(() ->
                        backend.downloads().downloadMod(file, game, "P",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                ModDownloadResult result = future.get(10, TimeUnit.SECONDS);
                assertEquals(packMods.resolve("demo.jar"), result.path());
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(packMods.resolve("demo.jar")));
                assertFalse(Files.exists(rootMods.resolve("demo.jar")));
                assertEquals(0, lockReferenceCount(packMods));
            } finally {
                heldRoot.close();
                shutdown(workers);
            }
        }
        assertEquals(0, lockReferenceCount(rootMods));
    }

    @Test
    void c13TwoDownloadsUseDistinctStagingAndOneCancellationKeepsOtherStaging()
            throws Exception {
        Fixture fixture = noneFixture("c13", Map.of());
        DownloadCancellationToken tokenA = new DownloadCancellationToken();
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            Route routeA = server.route("/a.jar", FIRST_CONTENT, true);
            Route routeB = server.route("/b.jar", OTHER_CONTENT, true);
            server.start();
            ModFile fileA = modFile(server.uri("/a.jar"), "a.jar", FIRST_CONTENT);
            ModFile fileB = modFile(server.uri("/b.jar"), "b.jar", OTHER_CONTENT);
            try {
                Future<ModDownloadResult> futureA = workers.submit(() ->
                        backend.downloads().downloadMod(fileA, fixture.game(), "A",
                                VersionIsolationMode.NONE, DownloadListener.NONE, tokenA));
                Future<ModDownloadResult> futureB = workers.submit(() ->
                        backend.downloads().downloadMod(fileB, fixture.game(), "B",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(routeA.awaitRequest(10, TimeUnit.SECONDS));
                assertTrue(routeB.awaitRequest(10, TimeUnit.SECONDS));

                List<Path> before = stagingDirectories(fixture.mods());
                assertEquals(2, before.size(), "两个并发下载应各有独立暂存目录");
                assertEquals(2, before.stream().distinct().count());

                tokenA.cancel();
                routeA.release();
                assertInstanceOf(InterruptedException.class, awaitFailure(futureA, 15));
                List<Path> during = stagingDirectories(fixture.mods());
                assertEquals(1, during.size(), "取消一方不得删除另一方的暂存目录");
                assertTrue(Files.isDirectory(during.getFirst()));

                routeB.release();
                awaitSuccess(futureB);
                assertFalse(Files.exists(fixture.mods().resolve("a.jar")));
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("b.jar")));
                assertNoDownloadStaging(fixture.mods(), "c13");
                assertEquals(0, lockReferenceCount(fixture.mods()));
            } finally {
                routeA.release();
                routeB.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void c14CancelledDownloadCanBeRetriedSuccessfully() throws Exception {
        Fixture fixture = noneFixture("c14", Map.of());
        DownloadCancellationToken token = new DownloadCancellationToken();
        ExecutorService workers = Executors.newSingleThreadExecutor();
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            Route cancelled = server.route("/cancel.jar", FIRST_CONTENT, true);
            server.route("/ok.jar", OTHER_CONTENT, false);
            server.start();
            ModFile cancelledFile = modFile(server.uri("/cancel.jar"), "demo.jar",
                    FIRST_CONTENT);
            ModFile retryFile = modFile(server.uri("/ok.jar"), "demo.jar", OTHER_CONTENT);
            try {
                Future<ModDownloadResult> first = workers.submit(() ->
                        backend.downloads().downloadMod(cancelledFile, fixture.game(), "A",
                                VersionIsolationMode.NONE, DownloadListener.NONE, token));
                assertTrue(cancelled.awaitRequest(10, TimeUnit.SECONDS));
                token.cancel();
                cancelled.release();
                assertInstanceOf(InterruptedException.class, awaitFailure(first, 15));
                assertFalse(Files.exists(fixture.mods().resolve("demo.jar")));
                assertNoDownloadStaging(fixture.mods(), "c14-first");
                assertEquals(0, lockReferenceCount(fixture.mods()));

                ModDownloadResult result = backend.downloads().downloadMod(
                        retryFile, fixture.game(), "B", VersionIsolationMode.NONE,
                        DownloadListener.NONE, new DownloadCancellationToken());
                assertEquals(fixture.mods().resolve("demo.jar"), result.path());
                assertArrayEquals(OTHER_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("demo.jar")));
                assertNoDownloadStaging(fixture.mods(), "c14-retry");
                assertEquals(0, lockReferenceCount(fixture.mods()));
            } finally {
                cancelled.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void c15DownloadContentModEntersSameTransaction() throws Exception {
        Fixture fixture = noneFixture("c15", Map.of());
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            Route routeA = server.route("/a.jar", FIRST_CONTENT, true);
            Route routeB = server.route("/b.jar", OTHER_CONTENT, true);
            server.start();
            ModFile fileA = modFile(server.uri("/a.jar"), "demo.jar", FIRST_CONTENT);
            ModFile fileB = modFile(server.uri("/b.jar"), "demo.jar", OTHER_CONTENT);
            try {
                Future<ModDownloadResult> futureA = workers.submit(() ->
                        backend.downloads().downloadContent(
                                ModContentType.MOD, fileA, fixture.game(), "A",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                Future<ModDownloadResult> futureB = workers.submit(() ->
                        backend.downloads().downloadContent(
                                ModContentType.MOD, fileB, fixture.game(), "B",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(routeA.awaitRequest(10, TimeUnit.SECONDS));
                assertTrue(routeB.awaitRequest(10, TimeUnit.SECONDS));
                routeA.release();
                awaitSuccess(futureA);
                routeB.release();
                assertInstanceOf(IOException.class, awaitFailure(futureB, 15));

                assertEquals(List.of("demo.jar"), entryNames(fixture.mods()));
                assertArrayEquals(FIRST_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("demo.jar")));
                assertEquals(2, server.totalRequests());
                assertNoDownloadStaging(fixture.mods(), "c15");
                assertEquals(0, lockReferenceCount(fixture.mods()));
            } finally {
                routeA.release();
                routeB.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void c16ExplicitSnapshotOverloadsPreserveTokenPassthrough() throws Exception {
        Fixture fixture = noneFixture("c16", Map.of());
        DownloadTaskSnapshot snapshot = DownloadTaskSnapshot.of(
                new DownloadPolicy(1, 1, 128, 256,
                        DownloadSourceMode.OFFICIAL, ""),
                DownloadSourceSnapshot.create(DownloadSourceMode.OFFICIAL, ""),
                7L);
        DownloadCancellationToken cancelled = new DownloadCancellationToken();
        cancelled.cancel();
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            server.route("/first.jar", FIRST_CONTENT, false);
            server.route("/second.jar", OTHER_CONTENT, false);
            server.start();
            ModFile first = modFile(server.uri("/first.jar"), "first.jar", FIRST_CONTENT);
            ModFile second = modFile(server.uri("/second.jar"), "second.jar", OTHER_CONTENT);

            assertThrows(InterruptedException.class, () ->
                    backend.downloads().downloadMod(
                            first, fixture.game(), "A", VersionIsolationMode.NONE,
                            snapshot, DownloadListener.NONE, cancelled));
            assertEquals(0, server.totalRequests());

            ModDownloadResult firstResult = backend.downloads().downloadMod(
                    first, fixture.game(), "A", VersionIsolationMode.NONE,
                    snapshot, DownloadListener.NONE, new DownloadCancellationToken());
            assertEquals(fixture.mods().resolve("first.jar"), firstResult.path());
            assertArrayEquals(FIRST_CONTENT,
                    Files.readAllBytes(fixture.mods().resolve("first.jar")));
            assertEquals(1, server.totalRequests());

            ModDownloadResult secondResult = backend.downloads().downloadContent(
                    ModContentType.MOD, second, fixture.game(), "B",
                    VersionIsolationMode.NONE, snapshot, DownloadListener.NONE,
                    new DownloadCancellationToken());
            assertEquals(fixture.mods().resolve("second.jar"), secondResult.path());
            assertArrayEquals(OTHER_CONTENT,
                    Files.readAllBytes(fixture.mods().resolve("second.jar")));
            assertEquals(2, server.totalRequests());
            assertNoDownloadStaging(fixture.mods(), "c16");
        }
    }

    @Test
    void c17UpdatePathUsesOwnStagingWithoutNestedDownloadTransaction() throws Exception {
        Fixture fixture = noneFixture("c17", files("old.jar", OLD_CONTENT));
        ExecutorService workers = Executors.newSingleThreadExecutor();
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            Route route = server.route("/new.jar", FIRST_CONTENT, true);
            server.start();
            ModFile latest = modFile(server.uri("/new.jar"), "new.jar", FIRST_CONTENT);
            try {
                Future<ModDownloadResult> updateFuture = workers.submit(() ->
                        backend.instances().updateInstanceMod(
                                fixture.game(), "A", "old.jar", latest,
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(route.awaitRequest(10, TimeUnit.SECONDS));
                List<String> during = entryNames(fixture.mods());
                assertFalse(containsDownloadStaging(fixture.mods()),
                        "更新事务下载不得再创建普通下载暂存: " + during);
                assertTrue(during.stream().anyMatch(name ->
                                name.startsWith(".caml-mod-update-")),
                        "更新事务应使用自身暂存: " + during);

                route.release();
                ModDownloadResult result = awaitSuccess(updateFuture);
                assertEquals(fixture.mods().resolve("new.jar"), result.path());
                assertEquals(List.of("new.jar"), entryNames(fixture.mods()));
                assertArrayEquals(FIRST_CONTENT,
                        Files.readAllBytes(fixture.mods().resolve("new.jar")));
                assertEquals("ENABLED", explicitState(
                        fixture.data(), fixture.mods(), "new.jar"));
                assertNoDownloadStaging(fixture.mods(), "c17");
                assertEquals(0, lockReferenceCount(fixture.mods()));
            } finally {
                route.release();
                shutdown(workers);
            }
        }
    }

    @Test
    void c18NonModContentTypesDoNotUseModDirectoryLock() throws Exception {
        Path base = root.resolve("c18");
        Path game = Files.createDirectories(base.resolve("game"));
        Path data = Files.createDirectories(base.resolve("data"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        byte[] shaderContent = utf8("shader-content");
        byte[] packContent = utf8("resource-pack-content");
        byte[] modpackContent = utf8("modpack-content");
        byte[] worldArchive = worldZip(utf8("level-data"));
        ExecutorService workers = Executors.newFixedThreadPool(4);
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
            server.route("/shader.zip", shaderContent, false);
            server.route("/pack.zip", packContent, false);
            server.route("/world.zip", worldArchive, false);
            server.route("/pack.mrpack", modpackContent, false);
            server.start();
            ModFile shader = modFile(server.uri("/shader.zip"), "shader.zip", shaderContent);
            ModFile pack = modFile(server.uri("/pack.zip"), "pack.zip", packContent);
            ModFile world = modFile(server.uri("/world.zip"), "MyWorld.zip", worldArchive);
            ModFile modpack = modFile(server.uri("/pack.mrpack"), "pack.mrpack",
                    modpackContent);
            ModDirectoryLock heldMods = ModDirectoryLock.acquire(mods);
            try {
                Future<ModDownloadResult> shaderFuture = workers.submit(() ->
                        backend.downloads().downloadContent(
                                ModContentType.SHADER, shader, game, "A",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                Future<ModDownloadResult> packFuture = workers.submit(() ->
                        backend.downloads().downloadContent(
                                ModContentType.RESOURCE_PACK, pack, game, "A",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                Future<ModDownloadResult> worldFuture = workers.submit(() ->
                        backend.downloads().downloadContent(
                                ModContentType.WORLD, world, game, "A",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                Future<ModDownloadResult> modpackFuture = workers.submit(() ->
                        backend.downloads().downloadContent(
                                ModContentType.MODPACK, modpack, game, "A",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                ModDownloadResult shaderResult = shaderFuture.get(10, TimeUnit.SECONDS);
                ModDownloadResult packResult = packFuture.get(10, TimeUnit.SECONDS);
                ModDownloadResult worldResult = worldFuture.get(10, TimeUnit.SECONDS);
                ModDownloadResult modpackResult = modpackFuture.get(10, TimeUnit.SECONDS);

                assertEquals(game.resolve("shaderpacks/shader.zip"), shaderResult.path());
                assertEquals(game.resolve("resourcepacks/pack.zip"), packResult.path());
                assertEquals(game.resolve("saves/MyWorld"), worldResult.path());
                assertEquals(game.resolve("modpacks/pack.mrpack"), modpackResult.path());
                assertArrayEquals(shaderContent, Files.readAllBytes(shaderResult.path()));
                assertArrayEquals(packContent, Files.readAllBytes(packResult.path()));
                assertTrue(Files.isRegularFile(worldResult.path().resolve("level.dat")));
                assertArrayEquals(modpackContent, Files.readAllBytes(modpackResult.path()));
                assertEquals(List.of(), entryNames(mods));
            } finally {
                heldMods.close();
                shutdown(workers);
            }
        }
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void c19RepeatedOrdinaryReplacementsLeaveNoStagingOrCredentials() throws Exception {
        Fixture fixture = noneFixture("c19", files("new.jar", FIRST_CONTENT));
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            server.route("/other.jar", OTHER_CONTENT, false);
            server.route("/first.jar", FIRST_CONTENT, false);
            server.start();

            byte[] current = FIRST_CONTENT;
            for (int index = 1; index <= 4; index++) {
                byte[] expected = index % 2 == 1 ? OTHER_CONTENT : FIRST_CONTENT;
                String path = index % 2 == 1 ? "/other.jar" : "/first.jar";
                assertFalse(Arrays.equals(current, expected),
                        "交替替换内容必须与当前目标不同，避免缓存命中");
                ModFile file = modFile(server.uri(path), "new.jar", expected);
                ModDownloadResult result = backend.downloads().downloadMod(
                        file, fixture.game(), "A", VersionIsolationMode.NONE,
                        DownloadListener.NONE, new DownloadCancellationToken());

                assertEquals(fixture.mods().resolve("new.jar"), result.path());
                assertArrayEquals(expected,
                        Files.readAllBytes(fixture.mods().resolve("new.jar")));
                assertEquals(List.of("new.jar"), entryNames(fixture.mods()),
                        "连续替换不得残留暂存目录或身份凭据");
                assertEquals(0, lockReferenceCount(fixture.mods()));
                current = expected;
            }
        }
    }

    private void runMissingTargetRace(String name, boolean releaseAFirst) throws Exception {
        Fixture fixture = noneFixture(name, Map.of());
        byte[] contentA = utf8("missing-a-" + name);
        byte[] contentB = utf8("missing-b-" + name);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            Route routeA = server.route("/a.jar", contentA, true);
            Route routeB = server.route("/b.jar", contentB, true);
            server.start();
            ModFile fileA = modFile(server.uri("/a.jar"), "demo.jar", contentA);
            ModFile fileB = modFile(server.uri("/b.jar"), "demo.jar", contentB);
            try {
                Future<ModDownloadResult> futureA = workers.submit(() ->
                        backend.downloads().downloadMod(fileA, fixture.game(), "A",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                Future<ModDownloadResult> futureB = workers.submit(() ->
                        backend.downloads().downloadMod(fileB, fixture.game(), "B",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(routeA.awaitRequest(10, TimeUnit.SECONDS));
                assertTrue(routeB.awaitRequest(10, TimeUnit.SECONDS));

                Future<ModDownloadResult> winner = releaseAFirst ? futureA : futureB;
                Future<ModDownloadResult> loser = releaseAFirst ? futureB : futureA;
                Route winnerRoute = releaseAFirst ? routeA : routeB;
                Route loserRoute = releaseAFirst ? routeB : routeA;
                byte[] expected = releaseAFirst ? contentA : contentB;

                winnerRoute.release();
                assertEquals(fixture.mods().resolve("demo.jar"),
                        awaitSuccess(winner).path());
                loserRoute.release();
                Throwable loserFailure = awaitFailure(loser, 15);
                assertInstanceOf(IOException.class, loserFailure);
                assertTargetAppearedConflict(loserFailure, name);

                assertEquals(List.of("demo.jar"), entryNames(fixture.mods()));
                assertArrayEquals(expected,
                        Files.readAllBytes(fixture.mods().resolve("demo.jar")));
                assertEquals(2, server.totalRequests());
                assertNoDownloadStaging(fixture.mods(), name);
                assertEquals(0, lockReferenceCount(fixture.mods()));
            } finally {
                routeA.release();
                routeB.release();
                shutdown(workers);
            }
        }
    }

    private void runExistingTargetRace(String name, boolean releaseAFirst) throws Exception {
        Fixture fixture = noneFixture(name, files("demo.jar", FIRST_CONTENT));
        byte[] contentA = utf8("existing-a-" + name);
        byte[] contentB = utf8("existing-b-" + name);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try (TestHttpServer server = new TestHttpServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data(), fixture.game()))) {
            Route routeA = server.route("/a.jar", contentA, true);
            Route routeB = server.route("/b.jar", contentB, true);
            server.start();
            ModFile fileA = modFile(server.uri("/a.jar"), "demo.jar", contentA);
            ModFile fileB = modFile(server.uri("/b.jar"), "demo.jar", contentB);
            try {
                Future<ModDownloadResult> futureA = workers.submit(() ->
                        backend.downloads().downloadMod(fileA, fixture.game(), "A",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                Future<ModDownloadResult> futureB = workers.submit(() ->
                        backend.downloads().downloadMod(fileB, fixture.game(), "B",
                                VersionIsolationMode.NONE, DownloadListener.NONE,
                                new DownloadCancellationToken()));
                assertTrue(routeA.awaitRequest(10, TimeUnit.SECONDS));
                assertTrue(routeB.awaitRequest(10, TimeUnit.SECONDS));

                Future<ModDownloadResult> winner = releaseAFirst ? futureA : futureB;
                Future<ModDownloadResult> loser = releaseAFirst ? futureB : futureA;
                Route winnerRoute = releaseAFirst ? routeA : routeB;
                Route loserRoute = releaseAFirst ? routeB : routeA;
                byte[] expected = releaseAFirst ? contentA : contentB;

                winnerRoute.release();
                awaitSuccess(winner);
                loserRoute.release();
                assertInstanceOf(IOException.class, awaitFailure(loser, 15));

                assertEquals(List.of("demo.jar"), entryNames(fixture.mods()));
                assertArrayEquals(expected,
                        Files.readAllBytes(fixture.mods().resolve("demo.jar")));
                assertEquals(2, server.totalRequests());
                assertNoDownloadStaging(fixture.mods(), name);
                assertEquals(0, lockReferenceCount(fixture.mods()));
            } finally {
                routeA.release();
                routeB.release();
                shutdown(workers);
            }
        }
    }

    private static ModDownloadResult awaitSuccess(Future<ModDownloadResult> future)
            throws Exception {
        ModDownloadResult result = future.get(15, TimeUnit.SECONDS);
        assertTrue(result != null);
        return result;
    }

    private static Throwable awaitFailure(Future<ModDownloadResult> future, long timeoutSeconds)
            throws Exception {
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> future.get(timeoutSeconds, TimeUnit.SECONDS));
        return failure.getCause();
    }

    private static void assertTargetAppearedConflict(Throwable failure, String summary) {
        IOException io = assertInstanceOf(IOException.class, failure);
        assertTrue(io.getMessage() != null
                        && io.getMessage().contains("下载期间出现"),
                "失败应来自下载后目标复核; actual: " + io + "; " + summary);
    }

    private static void awaitPersistRelease(CountDownLatch release) throws IOException {
        try {
            if (!release.await(10, TimeUnit.SECONDS)) {
                throw new IOException("等待释放持久化回调超时");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("等待释放持久化回调被中断", e);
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

    private Fixture noneFixture(String name, Map<String, byte[]> files) throws IOException {
        Path base = root.resolve(name);
        Path game = Files.createDirectories(base.resolve("game"));
        Path data = Files.createDirectories(base.resolve("data"));
        for (String instance : List.of("A", "B")) {
            Path version = Files.createDirectories(
                    game.resolve("versions").resolve(instance));
            Files.writeString(version.resolve(instance + ".json"), "{}",
                    StandardCharsets.UTF_8);
        }
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);
        Path mods = Files.createDirectories(game.resolve("mods"));
        writeFiles(mods, files);
        return new Fixture(game, data, mods);
    }

    private static void writeFiles(Path directory, Map<String, byte[]> files) throws IOException {
        for (Map.Entry<String, byte[]> entry : files.entrySet()) {
            Files.write(directory.resolve(entry.getKey()), entry.getValue());
        }
    }

    private static Map<String, byte[]> files(String firstKey, byte[] firstValue,
                                             Object... remaining) {
        Map<String, byte[]> result = new LinkedHashMap<>();
        result.put(firstKey, firstValue);
        for (int index = 0; index < remaining.length; index += 2) {
            result.put((String) remaining[index], (byte[]) remaining[index + 1]);
        }
        return result;
    }

    private static ModFile modFile(String uri, String fileName, byte[] content) {
        return new ModFile(
                ModSource.MODRINTH,
                "project",
                "version",
                "Test Mod",
                "1.0",
                fileName,
                List.of(URI.create(uri)),
                HashVerifier.sha1(content),
                null,
                content.length,
                List.of("1.21.4"),
                List.of("fabric"),
                List.of(),
                "",
                1);
    }

    private static Outcome callOutcome(DownloadCall call) {
        try {
            return new Outcome(call.call(), null);
        } catch (Throwable failure) {
            return new Outcome(null, failure);
        }
    }

    private static Outcome awaitOutcome(Future<ModDownloadResult> future, long timeoutSeconds)
            throws Exception {
        try {
            return new Outcome(future.get(timeoutSeconds, TimeUnit.SECONDS), null);
        } catch (ExecutionException failure) {
            return new Outcome(null, failure.getCause());
        }
    }

    private static String explicitState(Path data, Path modsDirectory, String baseFileName)
            throws IOException {
        Properties properties = new Properties();
        Path settingsFile = data.resolve("settings.properties");
        if (!Files.exists(settingsFile)) {
            return null;
        }
        try (InputStream input = Files.newInputStream(settingsFile)) {
            properties.load(input);
        }
        String raw = properties.getProperty(SNAPSHOT_KEY);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
        JsonArray entries = root.getAsJsonArray("entries");
        String normalizedMods = modsDirectory.toAbsolutePath().normalize().toString();
        for (JsonElement element : entries) {
            JsonObject entry = element.getAsJsonObject();
            if (normalizedMods.equals(entry.get("modsDirectory").getAsString())
                    && baseFileName.equals(entry.get("baseFileName").getAsString())) {
                return entry.get("state").getAsString();
            }
        }
        return null;
    }

    private static List<String> entryNames(Path directory) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            return entries
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    private static void assertNoDownloadStaging(Path modsDirectory, String summary)
            throws IOException {
        for (String name : entryNames(modsDirectory)) {
            assertFalse(name.startsWith(".caml-mod-download-"),
                    "不得残留普通下载暂存: " + name + "; actual: " + summary);
            assertFalse(name.startsWith(".caml-atomic-"),
                    "不得残留原子临时文件: " + name + "; actual: " + summary);
        }
    }

    private static List<Path> stagingDirectories(Path modsDirectory) throws IOException {
        try (Stream<Path> entries = Files.list(modsDirectory)) {
            return entries
                    .filter(Files::isDirectory)
                    .filter(path -> path.getFileName().toString()
                            .startsWith(".caml-mod-download-"))
                    .sorted()
                    .toList();
        }
    }

    private static boolean containsDownloadStaging(Path rootDirectory) throws IOException {
        try (Stream<Path> paths = Files.walk(rootDirectory)) {
            return paths
                    .filter(Files::isDirectory)
                    .anyMatch(path -> path.getFileName().toString()
                            .startsWith(".caml-mod-download-"));
        }
    }

    private static byte[] worldZip(byte[] levelData) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("MyWorld/level.dat"));
            zip.write(levelData);
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("MyWorld/icon.png"));
            zip.write(new byte[]{1, 2, 3});
            zip.closeEntry();
        }
        return output.toByteArray();
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private record Fixture(Path game, Path data, Path mods) {
    }

    private record Outcome(ModDownloadResult result, Throwable failure) {
        String describe() {
            if (failure == null) {
                return "success(path=" + result.path() + ")";
            }
            return failure.getClass().getName() + ": " + failure.getMessage();
        }
    }

    @FunctionalInterface
    private interface DownloadCall {
        ModDownloadResult call() throws Exception;
    }

    private static final class Route {
        private final byte[] body;
        private final boolean gated;
        private final CountDownLatch requestArrived = new CountDownLatch(1);
        private final CountDownLatch releaseResponse = new CountDownLatch(1);
        private final CountDownLatch completed = new CountDownLatch(1);
        private final AtomicInteger requests = new AtomicInteger();

        Route(byte[] body, boolean gated) {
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

        boolean awaitCompleted(long timeout, TimeUnit unit) throws InterruptedException {
            return completed.await(timeout, unit);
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
            this.executor = Executors.newFixedThreadPool(8,
                    runnable -> new Thread(runnable, "shared-download-test-http"));
            this.server.setExecutor(executor);
        }

        Route route(String path, byte[] body, boolean gated) {
            Route route = new Route(body, gated);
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
                route.requests.incrementAndGet();
                route.requestArrived.countDown();
                if (route.gated && !route.releaseResponse.await(15, TimeUnit.SECONDS)) {
                    throw new IOException("等待释放 HTTP 响应超时");
                }
                exchange.sendResponseHeaders(200, route.body.length);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(route.body);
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
