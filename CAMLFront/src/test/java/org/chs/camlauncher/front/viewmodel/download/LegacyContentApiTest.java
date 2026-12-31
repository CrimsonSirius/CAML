package org.chs.camlauncher.front.viewmodel.download;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.mod.model.ModContentType;
import org.chs.camlauncher.backend.mod.model.ModDownloadResult;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModProjectSummary;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.content.ContentDetailViewModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class LegacyContentApiTest {
    private static final String MANIFEST_PATH = "/mc/game/version_manifest_v2.json";
    private static final String CLIENT_PATH = "/test.jar";
    private static final String LIBRARY_PATH = "/libraries/com/example/lib/1.0/lib-1.0.jar";
    private static final String ASSET_INDEX_PATH = "/assets.json";

    @TempDir
    Path tempDirectory;

    private UiTextTestScope uiText;

    @BeforeAll
    static void startToolkit() throws Exception {
        FxTestSupport.ensureStarted();
    }

    @BeforeEach
    void initializeUiText() throws Exception {
        uiText = UiTextTestScope.initialize(tempDirectory.resolve("ui"));
    }

    @AfterEach
    void restoreUiText() {
        if (uiText != null) {
            uiText.close();
        }
    }

    @Test
    void t01LegacyDownloadModPublishesFileWithoutVisibleTask() throws Exception {
        byte[] content = "t01-content".getBytes(StandardCharsets.UTF_8);
        Path game = tempDirectory.resolve("t01-game");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("t01", game)) {
            server.serve("/demo.jar", content);
            server.start();
            ModFile file = modFile(server.base() + "/demo.jar", "demo.jar", content);
            CallbackRecorder callbacks = new CallbackRecorder();
            AtomicInteger downloaded = new AtomicInteger();
            DownloadListener listener = progress -> downloaded.set((int) progress.downloaded());

            AsyncTaskHandle<ModDownloadResult> handle = onFxThread(() ->
                    env.downloads.downloadMod(
                            file, game, "A", false, listener,
                            new DownloadCancellationToken(),
                            callbacks.onSuccess(), callbacks.onError()));
            assertNotNull(handle);
            assertTrue(callbacks.done.await(30, TimeUnit.SECONDS),
                    () -> "downloadMod 未完成: " + callbacks.error.get());
            assertTrue(handle.isDone());
            assertFalse(handle.isCancelled());
            assertTrue(Files.isRegularFile(target(game, "A", false)));
            assertArrayEquals(content, Files.readAllBytes(target(game, "A", false)));
            assertEquals(1, callbacks.success.get());
            assertEquals(0, callbacks.failure.get());
            assertEquals(content.length, downloaded.get());
            assertEquals(1, server.count("/demo.jar"));
            assertEquals(0, taskCount(env));
        }
    }

    @Test
    void t02LegacyDownloadContentModPublishesFileWithoutVisibleTask() throws Exception {
        byte[] content = "t02-content".getBytes(StandardCharsets.UTF_8);
        Path game = tempDirectory.resolve("t02-game");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("t02", game)) {
            server.serve("/demo.jar", content);
            server.start();
            ModFile file = modFile(server.base() + "/demo.jar", "demo.jar", content);
            CallbackRecorder callbacks = new CallbackRecorder();
            AtomicInteger downloaded = new AtomicInteger();
            DownloadListener listener = progress -> downloaded.set((int) progress.downloaded());

            AsyncTaskHandle<ModDownloadResult> handle = onFxThread(() ->
                    env.downloads.downloadContent(
                            ModContentType.MOD, file, game, "A", false, listener,
                            new DownloadCancellationToken(),
                            callbacks.onSuccess(), callbacks.onError()));
            assertNotNull(handle);
            assertTrue(callbacks.done.await(30, TimeUnit.SECONDS),
                    () -> "downloadContent 未完成: " + callbacks.error.get());
            assertTrue(handle.isDone());
            assertFalse(handle.isCancelled());
            assertTrue(Files.isRegularFile(target(game, "A", false)));
            assertArrayEquals(content, Files.readAllBytes(target(game, "A", false)));
            assertEquals(1, callbacks.success.get());
            assertEquals(0, callbacks.failure.get());
            assertEquals(content.length, downloaded.get());
            assertEquals(1, server.count("/demo.jar"));
            assertEquals(0, taskCount(env));
        }
    }

    @Test
    void t03LegacyDownloadModAndDownloadContentAreEquivalent() throws Exception {
        byte[] content = "t03-same-content".getBytes(StandardCharsets.UTF_8);
        Path gameMod = tempDirectory.resolve("t03-game-mod");
        Path gameContent = tempDirectory.resolve("t03-game-content");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("t03", gameMod)) {
            server.serve("/demo.jar", content);
            server.start();
            ModFile file = modFile(server.base() + "/demo.jar", "demo.jar", content);
            CallbackRecorder first = new CallbackRecorder();
            CallbackRecorder second = new CallbackRecorder();
            ProgressRecorder progressFirst = new ProgressRecorder();
            ProgressRecorder progressSecond = new ProgressRecorder();

            AsyncTaskHandle<ModDownloadResult> firstHandle = onFxThread(() ->
                    env.downloads.downloadMod(
                            file, gameMod, "A", false, progressFirst,
                            new DownloadCancellationToken(),
                            first.onSuccess(), first.onError()));
            assertTrue(first.done.await(30, TimeUnit.SECONDS));
            AsyncTaskHandle<ModDownloadResult> secondHandle = onFxThread(() ->
                    env.downloads.downloadContent(
                            ModContentType.MOD, file, gameContent, "A", false,
                            progressSecond, new DownloadCancellationToken(),
                            second.onSuccess(), second.onError()));
            assertTrue(second.done.await(30, TimeUnit.SECONDS));
            assertTrue(firstHandle.isDone());
            assertTrue(secondHandle.isDone());

            assertEquals(first.result.get().file().fileName(),
                    second.result.get().file().fileName());
            assertEquals(gameMod.relativize(first.result.get().path()),
                    gameContent.relativize(second.result.get().path()));
            assertEquals(first.result.get().file(), second.result.get().file());
            assertArrayEquals(content, Files.readAllBytes(first.result.get().path()));
            assertArrayEquals(content, Files.readAllBytes(second.result.get().path()));
            assertEquals(progressFirst.finalDownloaded(), content.length);
            assertEquals(progressSecond.finalDownloaded(), content.length);
            assertEquals(progressFirst.finalTotal(), content.length);
            assertEquals(progressSecond.finalTotal(), content.length);
            assertTrue(progressFirst.events() > 0);
            assertTrue(progressSecond.events() > 0);
            assertEquals(1, first.success.get());
            assertEquals(1, second.success.get());
            assertEquals(0, first.failure.get());
            assertEquals(0, second.failure.get());
            assertEquals(0, taskCount(env));
            assertEquals(2, env.services.operations().size());
            assertEquals(env.services.operations().get(0), env.services.operations().get(1));
            assertEquals(UiText.tr("operation.downloadMod", file.name()),
                    env.services.operations().get(0));
        }
    }

    @Test
    void t04NoneIsolationWritesSharedModsDirectory() throws Exception {
        byte[] content = "t04-content".getBytes(StandardCharsets.UTF_8);
        Path game = tempDirectory.resolve("t04-game");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("t04", game)) {
            server.serve("/demo.jar", content);
            server.start();
            CallbackRecorder callbacks = new CallbackRecorder();
            ModFile file = modFile(server.base() + "/demo.jar", "demo.jar", content);
            onFxThread(() -> env.downloads.downloadMod(
                    file, game, "A", false, DownloadListener.NONE,
                    new DownloadCancellationToken(), callbacks.onSuccess(), callbacks.onError()));
            assertTrue(callbacks.done.await(30, TimeUnit.SECONDS));
            assertEquals(1, callbacks.success.get());
            assertArrayEquals(content, Files.readAllBytes(game.resolve("mods/demo.jar")));
            assertFalse(Files.exists(game.resolve("versions/A/mods/demo.jar")));
        }
    }

    @Test
    void t05FullIsolationWritesVersionModsDirectory() throws Exception {
        byte[] content = "t05-content".getBytes(StandardCharsets.UTF_8);
        Path game = tempDirectory.resolve("t05-game");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("t05", game)) {
            server.serve("/demo.jar", content);
            server.start();
            CallbackRecorder callbacks = new CallbackRecorder();
            ModFile file = modFile(server.base() + "/demo.jar", "demo.jar", content);
            onFxThread(() -> env.downloads.downloadMod(
                    file, game, "A", true, DownloadListener.NONE,
                    new DownloadCancellationToken(), callbacks.onSuccess(), callbacks.onError()));
            assertTrue(callbacks.done.await(30, TimeUnit.SECONDS));
            assertEquals(1, callbacks.success.get());
            assertArrayEquals(content,
                    Files.readAllBytes(game.resolve("versions/A/mods/demo.jar")));
            assertFalse(Files.exists(game.resolve("mods/demo.jar")));
        }
    }

    @Test
    void t06PreCancelledCallerTokenPreservesLegacyContract() throws Exception {
        byte[] content = "t06-content".getBytes(StandardCharsets.UTF_8);
        Path game = tempDirectory.resolve("t06-game");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("t06", game)) {
            server.serve("/demo.jar", content);
            server.start();
            ModFile file = modFile(server.base() + "/demo.jar", "demo.jar", content);
            DownloadCancellationToken token = new DownloadCancellationToken();
            token.cancel();
            CallbackRecorder callbacks = new CallbackRecorder();
            AsyncTaskHandle<ModDownloadResult> handle = onFxThread(() ->
                    env.downloads.downloadMod(
                            file, game, "A", false, DownloadListener.NONE, token,
                            callbacks.onSuccess(), callbacks.onError()));
            assertNotNull(handle);
            assertTrue(callbacks.done.await(15, TimeUnit.SECONDS));
            assertTrue(handle.isDone());
            assertFalse(handle.isCancelled(),
                    "调用方 token 取消不等同于 AsyncTaskHandle.cancel()");
            assertTrue(token.isCancelled());
            assertEquals(0, callbacks.success.get());
            assertEquals(1, callbacks.failure.get());
            assertNotNull(callbacks.error.get());
            assertFalse(callbacks.error.get().isBlank());
            assertFalse(Files.exists(target(game, "A", false)));
            assertEquals(List.of(), entryNames(game.resolve("mods")));
            assertEquals(0, server.requests());
        }
    }

    @Test
    void t07CallerTokenCancellationDuringDownloadStopsPublish() throws Exception {
        byte[] content = patternedBytes(16 * 1024);
        byte[] first = Arrays.copyOfRange(content, 0, 8 * 1024);
        byte[] second = Arrays.copyOfRange(content, 8 * 1024, content.length);
        CountDownLatch releaseSecond = new CountDownLatch(1);
        CountDownLatch firstProgress = new CountDownLatch(1);
        AtomicInteger progressEvents = new AtomicInteger();
        AtomicLong maxDownloaded = new AtomicLong();
        Path game = tempDirectory.resolve("t07-game");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("t07", game)) {
            server.serveTwoPart("/demo.jar", first, second, releaseSecond);
            server.start();
            ModFile file = modFile(server.base() + "/demo.jar", "demo.jar", content);
            DownloadCancellationToken token = new DownloadCancellationToken();
            CallbackRecorder callbacks = new CallbackRecorder();
            DownloadListener listener = progress -> {
                maxDownloaded.accumulateAndGet(progress.downloaded(), Math::max);
                progressEvents.incrementAndGet();
                if (progress.downloaded() > 0) {
                    firstProgress.countDown();
                }
            };
            try {
                AsyncTaskHandle<ModDownloadResult> handle = onFxThread(() ->
                        env.downloads.downloadContent(
                                ModContentType.MOD, file, game, "A", false,
                                listener, token, callbacks.onSuccess(), callbacks.onError()));
                assertTrue(firstProgress.await(10, TimeUnit.SECONDS),
                        "下载层必须产生首段有效进度");
                assertTrue(progressEvents.get() > 0);
                token.cancel();
                releaseSecond.countDown();
                assertTrue(callbacks.done.await(20, TimeUnit.SECONDS));
                assertTrue(handle.isDone());
                assertFalse(handle.isCancelled());
                assertTrue(token.isCancelled());
                assertEquals(0, callbacks.success.get());
                assertEquals(1, callbacks.failure.get());
                assertTrue(maxDownloaded.get() > 0
                                && maxDownloaded.get() <= first.length,
                        "取消后下载层仍处理了第二段响应，实际字节数："
                                + maxDownloaded.get());
                assertFalse(Files.exists(target(game, "A", false)));
                assertEquals(List.of(), entryNames(game.resolve("mods")));
                assertEquals(1, server.count("/demo.jar"));
            } finally {
                releaseSecond.countDown();
            }
        }
    }

    @Test
    void t08CancelQueuedHandleSkipsWorkAndCallbacks() throws Exception {
        byte[] content = "t08-content".getBytes(StandardCharsets.UTF_8);
        Path game = tempDirectory.resolve("t08-game");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("t08", game);
             ExecutorBlocker blocker = new ExecutorBlocker(env.services, "t08-blocker")) {
            server.serve("/b.jar", content);
            server.start();
            ModFile file = modFile(server.base() + "/b.jar", "b.jar", content);
            CallbackRecorder callbacks = new CallbackRecorder();
            AsyncTaskHandle<ModDownloadResult> handle = onFxThread(() ->
                    env.downloads.downloadMod(
                            file, game, "A", false, DownloadListener.NONE,
                            new DownloadCancellationToken(),
                            callbacks.onSuccess(), callbacks.onError()));
            assertNotNull(handle);
            assertFalse(handle.isDone());
            assertEquals(0, server.count("/b.jar"));
            assertTrue(handle.cancel());
            assertTrue(handle.isDone());
            assertTrue(handle.isCancelled());

            blocker.release();
            blocker.awaitDone();
            CountDownLatch sentinelDone = new CountDownLatch(1);
            env.services.runDownload("t08-sentinel", () -> null,
                    ignored -> sentinelDone.countDown(), null);
            assertTrue(sentinelDone.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);

            assertEquals(0, callbacks.success.get());
            assertEquals(0, callbacks.failure.get());
            assertEquals(0, server.count("/b.jar"));
            assertFalse(Files.exists(target(game, "A", false)));
            assertEquals(0, taskCount(env));
        }
    }

    @Test
    void t09CancelRunningHandleSuppressesCallbacksAndInterruptsWorker() throws Exception {
        byte[] content = patternedBytes(16 * 1024);
        byte[] first = Arrays.copyOfRange(content, 0, 8 * 1024);
        byte[] second = Arrays.copyOfRange(content, 8 * 1024, content.length);
        CountDownLatch releaseSecond = new CountDownLatch(1);
        CountDownLatch firstProgress = new CountDownLatch(1);
        Path game = tempDirectory.resolve("t09-game");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("t09", game)) {
            server.serveTwoPart("/demo.jar", first, second, releaseSecond);
            server.start();
            ModFile file = modFile(server.base() + "/demo.jar", "demo.jar", content);
            DownloadCancellationToken token = new DownloadCancellationToken();
            CallbackRecorder callbacks = new CallbackRecorder();
            DownloadListener listener = progress -> {
                if (progress.downloaded() > 0) {
                    firstProgress.countDown();
                }
            };
            try {
                AsyncTaskHandle<ModDownloadResult> handle = onFxThread(() ->
                        env.downloads.downloadContent(
                                ModContentType.MOD, file, game, "A", false,
                                listener, token, callbacks.onSuccess(), callbacks.onError()));
                assertTrue(firstProgress.await(10, TimeUnit.SECONDS));
                assertTrue(handle.cancel());
                assertTrue(handle.isDone());
                assertTrue(handle.isCancelled());
                assertFalse(token.isCancelled(),
                        "handle.cancel() 不直接设置调用方 token");

                CountDownLatch sentinelDone = new CountDownLatch(1);
                env.services.runDownload("t09-sentinel", () -> null,
                        ignored -> sentinelDone.countDown(), null);
                assertTrue(sentinelDone.await(5, TimeUnit.SECONDS),
                        "旧句柄取消应尽力中断阻塞中的下载工作体");
                onFxThread(() -> null);

                assertEquals(0, callbacks.success.get());
                assertEquals(0, callbacks.failure.get());
                assertFalse(Files.exists(target(game, "A", false)));
                assertEquals(List.of(), entryNames(game.resolve("mods")));
                assertEquals(0, taskCount(env));
            } finally {
                releaseSecond.countDown();
            }
        }
    }

    @Test
    void t10InvalidShaOneFailsCleanlyAndRetrySucceeds() throws Exception {
        byte[] content = "t10-content".getBytes(StandardCharsets.UTF_8);
        Path game = tempDirectory.resolve("t10-game");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("t10", game)) {
            server.serve("/demo.jar", content);
            server.start();
            ModFile invalid = modFileWithSha1(
                    server.base() + "/demo.jar", "demo.jar", content, "0".repeat(40));
            CallbackRecorder failed = new CallbackRecorder();
            AsyncTaskHandle<ModDownloadResult> failedHandle = onFxThread(() ->
                    env.downloads.downloadMod(
                            invalid, game, "A", false, DownloadListener.NONE,
                            new DownloadCancellationToken(),
                            failed.onSuccess(), failed.onError()));
            assertTrue(failed.done.await(30, TimeUnit.SECONDS));
            assertTrue(failedHandle.isDone());
            assertFalse(failedHandle.isCancelled());
            assertEquals(0, failed.success.get());
            assertEquals(1, failed.failure.get());
            assertFalse(Files.exists(target(game, "A", false)));
            assertEquals(List.of(), entryNames(game.resolve("mods")));
            assertTrue(server.count("/demo.jar") >= 1);

            ModFile valid = modFile(server.base() + "/demo.jar", "demo.jar", content);
            CallbackRecorder retried = new CallbackRecorder();
            onFxThread(() -> env.downloads.downloadMod(
                    valid, game, "A", false, DownloadListener.NONE,
                    new DownloadCancellationToken(), retried.onSuccess(), retried.onError()));
            assertTrue(retried.done.await(30, TimeUnit.SECONDS));
            assertEquals(1, retried.success.get());
            assertEquals(0, retried.failure.get());
            assertArrayEquals(content, Files.readAllBytes(target(game, "A", false)));
        }
    }

    @Test
    void t11NullCallbacksDoNotThrowOrRegisterVisibleTask() throws Exception {
        byte[] content = "t11-content".getBytes(StandardCharsets.UTF_8);
        Path game = tempDirectory.resolve("t11-game");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("t11", game)) {
            server.serve("/one.jar", content);
            server.serve("/two.jar", content);
            server.start();
            ModFile one = modFile(server.base() + "/one.jar", "one.jar", content);
            ModFile two = modFile(server.base() + "/two.jar", "two.jar", content);

            AtomicInteger errors = new AtomicInteger();
            AsyncTaskHandle<ModDownloadResult> nullSuccess = onFxThread(() ->
                    env.downloads.downloadMod(
                            one, game, "A", false, DownloadListener.NONE,
                            new DownloadCancellationToken(), null, message -> errors.incrementAndGet()));
            awaitHandleDone(nullSuccess, 30);
            assertEquals(0, errors.get());

            AsyncTaskHandle<ModDownloadResult> nullError = onFxThread(() ->
                    env.downloads.downloadMod(
                            modFileWithoutUri("missing.jar"), game, "A", false,
                            DownloadListener.NONE, new DownloadCancellationToken(), result -> {
                            }, null));
            awaitHandleDone(nullError, 30);

            AsyncTaskHandle<ModDownloadResult> bothNull = onFxThread(() ->
                    env.downloads.downloadMod(
                            two, game, "A", false, DownloadListener.NONE,
                            new DownloadCancellationToken(), null, null));
            awaitHandleDone(bothNull, 30);
            assertFalse(Files.exists(game.resolve("mods/missing.jar")));
            assertArrayEquals(content, Files.readAllBytes(game.resolve("mods/one.jar")));
            assertArrayEquals(content, Files.readAllBytes(game.resolve("mods/two.jar")));
            assertEquals(0, taskCount(env));
        }
    }

    @Test
    void t12LegacyModDownloadsCompleteAfterQueuedSettingChange() throws Exception {
        byte[] content = "t12-content".getBytes(StandardCharsets.UTF_8);
        Path game = tempDirectory.resolve("t12-game");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("t12", game)) {
            server.serve("/first.jar", content);
            server.serve("/second.jar", content);
            server.start();
            env.backend.downloads().setDownloadConcurrency(2);
            try (ExecutorBlocker blocker = new ExecutorBlocker(env.services, "t12-blocker")) {
                CallbackRecorder first = new CallbackRecorder();
                ModFile firstFile = modFile(server.base() + "/first.jar", "first.jar", content);
                AsyncTaskHandle<ModDownloadResult> firstHandle = onFxThread(() ->
                        env.downloads.downloadMod(
                                firstFile, game, "A", false, DownloadListener.NONE,
                                new DownloadCancellationToken(),
                                first.onSuccess(), first.onError()));
                assertNotNull(firstHandle);
                assertFalse(firstHandle.isDone());
                assertEquals(0, server.count("/first.jar"));
                assertEquals(0, taskCount(env));

                env.backend.downloads().setDownloadConcurrency(3);
                blocker.release();
                blocker.awaitDone();
                assertTrue(first.done.await(30, TimeUnit.SECONDS));
                assertTrue(firstHandle.isDone());
                assertFalse(firstHandle.isCancelled());
                assertEquals(1, first.success.get());
                assertEquals(0, first.failure.get());

                CallbackRecorder second = new CallbackRecorder();
                ModFile secondFile = modFile(server.base() + "/second.jar", "second.jar", content);
                AsyncTaskHandle<ModDownloadResult> secondHandle = onFxThread(() ->
                        env.downloads.downloadContent(
                                ModContentType.MOD, secondFile, game, "A", false,
                                DownloadListener.NONE, new DownloadCancellationToken(),
                                second.onSuccess(), second.onError()));
                assertNotNull(secondHandle);
                assertTrue(second.done.await(30, TimeUnit.SECONDS));
                assertTrue(secondHandle.isDone());
                assertFalse(secondHandle.isCancelled());
                assertEquals(1, second.success.get());
                assertEquals(0, second.failure.get());
                assertEquals(1, server.count("/first.jar"));
                assertEquals(1, server.count("/second.jar"));
                assertArrayEquals(content, Files.readAllBytes(game.resolve("mods/first.jar")));
                assertArrayEquals(content, Files.readAllBytes(game.resolve("mods/second.jar")));
                assertEquals(0, taskCount(env));
            }
        }
    }

    @Test
    void t12bLegacyWorldUsesArchiveLimitsCapturedBeforeQueueing() throws Exception {
        byte[] level = "t12b-level".getBytes(StandardCharsets.UTF_8);
        byte[] extra = "t12b-extra".getBytes(StandardCharsets.UTF_8);
        byte[] archive = worldZip(level, extra);
        Path game = tempDirectory.resolve("t12b-game");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("t12b", game)) {
            server.serve("/one.zip", archive);
            server.serve("/two.zip", archive);
            server.start();
            env.backend.downloads().setArchiveExtractionLimits(2, 1, 2);
            try (ExecutorBlocker blocker = new ExecutorBlocker(env.services, "t12b-blocker")) {
                CallbackRecorder first = new CallbackRecorder();
                ModFile one = modFile(server.base() + "/one.zip", "one.zip", archive);
                AsyncTaskHandle<ModDownloadResult> firstHandle = onFxThread(() ->
                        env.downloads.downloadContent(
                                ModContentType.WORLD, one, game, "A", false,
                                DownloadListener.NONE, new DownloadCancellationToken(),
                                first.onSuccess(), first.onError()));
                assertNotNull(firstHandle);
                assertFalse(firstHandle.isDone());
                assertEquals(0, server.count("/one.zip"));
                assertEquals(0, taskCount(env));

                env.backend.downloads().setArchiveExtractionLimits(1, 1, 2);
                blocker.release();
                blocker.awaitDone();
                assertTrue(first.done.await(30, TimeUnit.SECONDS));
                assertTrue(firstHandle.isDone());
                assertFalse(firstHandle.isCancelled());
                assertEquals(1, first.success.get());
                assertEquals(0, first.failure.get());
                assertEquals(1, server.count("/one.zip"));

                CallbackRecorder second = new CallbackRecorder();
                ModFile two = modFile(server.base() + "/two.zip", "two.zip", archive);
                AsyncTaskHandle<ModDownloadResult> secondHandle = onFxThread(() ->
                        env.downloads.downloadContent(
                                ModContentType.WORLD, two, game, "A", false,
                                DownloadListener.NONE, new DownloadCancellationToken(),
                                second.onSuccess(), second.onError()));
                assertNotNull(secondHandle);
                assertTrue(second.done.await(30, TimeUnit.SECONDS));
                assertTrue(secondHandle.isDone());
                assertFalse(secondHandle.isCancelled());
                assertEquals(0, second.success.get());
                assertEquals(1, second.failure.get());
                assertEquals(UiText.tr("mod.error.worldArchiveInvalid", "two.zip"),
                        second.error.get());
                assertEquals(1, server.count("/two.zip"));

                Path saves = game.resolve("saves");
                assertTrue(Files.isDirectory(saves.resolve("one")));
                assertArrayEquals(level, Files.readAllBytes(saves.resolve("one/level.dat")));
                assertArrayEquals(extra, Files.readAllBytes(saves.resolve("one/extra.dat")));
                assertFalse(Files.exists(saves.resolve("two")));
                assertEquals(List.of("one"), entryNames(saves));
                assertEquals(0, taskCount(env));
            }
        }
    }

    @Test
    void t13T15InstallModpackKeepsExplicitTargetWhenSettingsSwitch() throws Exception {
        byte[] pack = modpackZip();
        ModpackFixture fixture = modpackFixture();
        Path gameA = tempDirectory.resolve("t13-game-a");
        Path gameB = tempDirectory.resolve("t13-game-b");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("t13", gameA)) {
            serveFixture(server, "/a", fixture);
            server.serve("/pack.zip", pack);
            server.start();
            env.backend.downloads().setDownloadSource(
                    DownloadSourceMode.CUSTOM, server.base() + "/a");
            LaunchSettings settings = new LaunchSettings(
                    2048, gameA, false, "A-current",
                    JavaSelectionMode.AUTO, null, false, "");
            env.downloads.bindLaunchSettings(settings);

            AtomicInteger notifications = new AtomicInteger();
            AtomicReference<Path> notifiedDirectory = new AtomicReference<>();
            AtomicReference<String> notifiedInstance = new AtomicReference<>();
            env.downloads.setOnInstanceInstalled((directory, instanceId) -> {
                notifications.incrementAndGet();
                notifiedDirectory.set(directory);
                notifiedInstance.set(instanceId);
            });
            CallbackRecorder callbacks = new CallbackRecorder();
            try (ExecutorBlocker blocker = new ExecutorBlocker(env.services, "t13-blocker")) {
                AsyncTaskHandle<ModDownloadResult> handle = onFxThread(() ->
                        env.downloads.installModpack(
                                modpackFile(server.base() + "/pack.zip", pack),
                                gameA, "A-pack", DownloadListener.NONE,
                                new DownloadCancellationToken(),
                                callbacks.onSuccess(), callbacks.onError()));
                assertNotNull(handle);
                assertFalse(handle.isDone());
                onFxThread(() -> {
                    settings.setGameDirectory(gameB);
                    settings.setSelectedInstanceId("B-instance");
                    settings.setFullVersionIsolation(true);
                    return null;
                });
                blocker.release();
                blocker.awaitDone();
                assertTrue(callbacks.done.await(60, TimeUnit.SECONDS),
                        () -> "installModpack 未完成: " + callbacks.error.get());
                assertEquals(1, callbacks.success.get());
                assertEquals(0, callbacks.failure.get());
            }
            assertTrue(Files.isDirectory(gameA.resolve("versions/A-pack")));
            assertFalse(Files.exists(gameB.resolve("versions/A-pack")));
            assertEquals(1, notifications.get());
            assertEquals(gameA.toAbsolutePath().normalize(),
                    notifiedDirectory.get().toAbsolutePath().normalize());
            assertEquals("A-pack", notifiedInstance.get());
            assertEquals(gameB.toAbsolutePath().normalize(),
                    onFxThread(settings::gameDirectory).toAbsolutePath().normalize());
            assertEquals("B-instance", onFxThread(settings::selectedInstanceId));
            assertTrue(onFxThread(settings::fullVersionIsolation));
            assertEquals(0, taskCount(env));
        }
    }

    @Test
    void t14LegacyInstallModpackNotifiesOnceBeforeSuccess() throws Exception {
        byte[] pack = modpackZip();
        ModpackFixture fixture = modpackFixture();
        Path game = tempDirectory.resolve("t14-game");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("t14", game)) {
            serveFixture(server, "/a", fixture);
            server.serve("/pack.zip", pack);
            server.start();
            env.backend.downloads().setDownloadSource(
                    DownloadSourceMode.CUSTOM, server.base() + "/a");

            List<String> order = new CopyOnWriteArrayList<>();
            AtomicInteger notifications = new AtomicInteger();
            AtomicReference<Path> notifiedDirectory = new AtomicReference<>();
            AtomicReference<String> notifiedInstance = new AtomicReference<>();
            env.downloads.setOnInstanceInstalled((directory, instanceId) -> {
                notifications.incrementAndGet();
                notifiedDirectory.set(directory);
                notifiedInstance.set(instanceId);
                order.add("notify");
            });
            AtomicInteger successes = new AtomicInteger();
            AtomicInteger failures = new AtomicInteger();
            CountDownLatch done = new CountDownLatch(1);
            AsyncTaskHandle<ModDownloadResult> handle = onFxThread(() ->
                    env.downloads.installModpack(
                            modpackFile(server.base() + "/pack.zip", pack),
                            game, "A-pack", DownloadListener.NONE,
                            new DownloadCancellationToken(),
                            result -> {
                                successes.incrementAndGet();
                                order.add("success");
                                done.countDown();
                            },
                            message -> {
                                failures.incrementAndGet();
                                order.add("error");
                                done.countDown();
                            }));
            assertNotNull(handle);
            assertTrue(done.await(60, TimeUnit.SECONDS));
            assertTrue(handle.isDone());
            assertFalse(handle.isCancelled());
            assertEquals(1, successes.get());
            assertEquals(0, failures.get());
            assertEquals(1, notifications.get());
            assertEquals(List.of("notify", "success"), order);
            assertEquals(game.toAbsolutePath().normalize(),
                    notifiedDirectory.get().toAbsolutePath().normalize());
            assertEquals("A-pack", notifiedInstance.get());
            assertTrue(Files.isDirectory(game.resolve("versions/A-pack")));
            assertEquals(0, taskCount(env));
        }
    }

    @Test
    void t16StringCompatibilityNullAndNoDirectoryContract() throws Exception {
        byte[] content = "t16-content".getBytes(StandardCharsets.UTF_8);
        Path game = tempDirectory.resolve("t16-game");
        try (TestServer server = new TestServer();
             TestEnv env = openEnv("t16", game)) {
            server.serve("/legacy.jar", content);
            server.start();
            ModFile file = modFile(server.base() + "/legacy.jar", "legacy.jar", content);
            LaunchSettings settings = new LaunchSettings(
                    2048, game, false, "A",
                    JavaSelectionMode.AUTO, null, false, "");
            env.downloads.bindLaunchSettings(settings);
            ContentDetailViewModel detail = new ContentDetailViewModel(
                    env.downloads, ModContentType.MOD, summary());
            AtomicInteger successes = new AtomicInteger();
            AtomicInteger errors = new AtomicInteger();
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<DownloadTask> failedTask = new AtomicReference<>();
            onFxThread(() -> {
                failedTask.set(detail.install(file, null,
                        result -> {
                            successes.incrementAndGet();
                            done.countDown();
                        },
                        message -> {
                            errors.incrementAndGet();
                            done.countDown();
                        }));
                return null;
            });
            assertNotNull(failedTask.get(), "null 实例名必须异步创建受管任务");
            assertTrue(done.await(30, TimeUnit.SECONDS));
            assertEquals(DownloadTaskState.FAILED, failedTask.get().state());
            assertEquals(0, successes.get());
            assertEquals(1, errors.get());
            assertFalse(Files.exists(game.resolve("mods/legacy.jar")));
            assertEquals(1, taskCount(env));

            DownloadsViewModel unbound = new DownloadsViewModel(env.services);
            ContentDetailViewModel unboundDetail = new ContentDetailViewModel(
                    unbound, ModContentType.MOD, summary());
            AtomicReference<String> noDirectoryError = new AtomicReference<>();
            AtomicReference<DownloadTask> noDirectoryTask = new AtomicReference<>();
            onFxThread(() -> {
                noDirectoryTask.set(unboundDetail.install(
                        file, "A", result -> {
                        }, noDirectoryError::set));
                return null;
            });
            assertNull(noDirectoryTask.get());
            assertEquals(UiText.tr("mods.detail.noGameDirectory"), noDirectoryError.get());
            assertEquals(0, taskCount(unbound));
        }
    }

    private TestEnv openEnv(String name, Path game) throws Exception {
        CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-" + name), game));
        backend.start();
        RecordingFrontendServices services = new RecordingFrontendServices(backend);
        DownloadsViewModel downloads = new DownloadsViewModel(services);
        return new TestEnv(backend, services, downloads);
    }

    private static Path target(Path game, String instanceId, boolean fullIsolation) {
        return fullIsolation
                ? game.resolve("versions").resolve(instanceId).resolve("mods/demo.jar")
                : game.resolve("mods/demo.jar");
    }

    private static int taskCount(TestEnv env) throws Exception {
        return taskCount(env.downloads);
    }

    private static int taskCount(DownloadsViewModel downloads) throws Exception {
        return onFxThread(() -> downloads.downloadTasks().size());
    }

    private static List<String> entryNames(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    private static void awaitHandleDone(AsyncTaskHandle<?> handle, long timeoutSeconds)
            throws InterruptedException {
        if (handle == null) {
            fail("兼容入口必须返回非 null 句柄");
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (!handle.isDone()) {
            if (System.nanoTime() - deadline >= 0) {
                fail("等待兼容下载结束超时");
            }
            Thread.onSpinWait();
        }
    }

    private static byte[] patternedBytes(int size) {
        byte[] content = new byte[size];
        for (int index = 0; index < content.length; index++) {
            content[index] = (byte) (index * 31 + 7);
        }
        return content;
    }

    private static ModFile modFile(String uri, String fileName, byte[] content) {
        return modFileWithSha1(uri, fileName, content, sha1(content));
    }

    private static ModFile modFileWithSha1(
            String uri, String fileName, byte[] content, String sha1
    ) {
        return new ModFile(
                ModSource.MODRINTH,
                "project",
                "version",
                "Test Mod",
                "2.0",
                fileName,
                List.of(URI.create(uri)),
                sha1,
                null,
                content.length,
                List.of("1.21.4"),
                List.of("fabric"),
                List.of(),
                "",
                1L);
    }

    private static ModFile modFileWithoutUri(String fileName) {
        return new ModFile(
                ModSource.MODRINTH,
                "project",
                "missing",
                "Missing Mod",
                "1.0",
                fileName,
                List.of(),
                "0".repeat(40),
                null,
                1L,
                List.of("1.21.4"),
                List.of("fabric"),
                List.of(),
                "",
                1L);
    }

    private static ModProjectSummary summary() {
        return new ModProjectSummary(
                ModSource.MODRINTH,
                "project",
                "project",
                "Test Mod",
                "",
                "",
                "",
                0L,
                "",
                List.of(),
                List.of(),
                List.of(),
                "");
    }

    private static ModFile modpackFile(String url, byte[] pack) {
        return new ModFile(
                ModSource.CURSEFORGE,
                "1",
                "1",
                "Test Pack",
                "1.0",
                "pack.zip",
                List.of(URI.create(url)),
                sha1(pack),
                "",
                pack.length,
                List.of("1.21.5"),
                List.of(),
                List.of(),
                "2026-01-01T00:00:00Z",
                0L);
    }

    private static byte[] modpackZip() throws IOException {
        byte[] manifest = """
                {
                  "manifestType": "minecraftModpack",
                  "name": "Test Pack",
                  "version": "1.0",
                  "minecraft": {"version": "1.21.5"},
                  "files": [],
                  "overrides": "overrides"
                }
                """.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write(manifest);
            zip.closeEntry();
        }
        return output.toByteArray();
    }

    private static byte[] worldZip(byte[] level, byte[] extra) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("level.dat"));
            zip.write(level);
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("extra.dat"));
            zip.write(extra);
            zip.closeEntry();
        }
        return output.toByteArray();
    }

    private static void serveFixture(TestServer server, String prefix, ModpackFixture fixture) {
        server.serve(prefix + MANIFEST_PATH, fixture.manifest());
        server.serve(prefix + "/version.json", fixture.versionJson());
        server.serve(prefix + CLIENT_PATH, fixture.client());
        server.serve(prefix + LIBRARY_PATH, fixture.library());
        server.serve(prefix + ASSET_INDEX_PATH, fixture.assetIndex());
        server.serve(prefix + "/assets/", fixture.asset());
    }

    private static ModpackFixture modpackFixture() {
        byte[] client = "client".getBytes(StandardCharsets.UTF_8);
        byte[] library = "library".getBytes(StandardCharsets.UTF_8);
        byte[] asset = "asset-1".getBytes(StandardCharsets.UTF_8);
        String assetIndexJson = "{\"objects\": {\"test/1\": {\"hash\": \"%s\", \"size\": %d}}}"
                .formatted(sha1(asset), asset.length);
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
                sha1(library), library.length);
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
        return new ModpackFixture(client, library, asset, assetIndex, versionBytes,
                manifestJson.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha1(byte[] content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            return HexFormat.of().formatHex(digest.digest(content));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private record ModpackFixture(
            byte[] client,
            byte[] library,
            byte[] asset,
            byte[] assetIndex,
            byte[] versionJson,
            byte[] manifest
    ) {
    }

    private static final class CallbackRecorder {
        private final CountDownLatch done = new CountDownLatch(1);
        private final AtomicInteger success = new AtomicInteger();
        private final AtomicInteger failure = new AtomicInteger();
        private final AtomicReference<ModDownloadResult> result = new AtomicReference<>();
        private final AtomicReference<String> error = new AtomicReference<>();

        private Consumer<ModDownloadResult> onSuccess() {
            return value -> {
                success.incrementAndGet();
                result.set(value);
                done.countDown();
            };
        }

        private Consumer<String> onError() {
            return message -> {
                failure.incrementAndGet();
                error.set(message);
                done.countDown();
            };
        }
    }

    private static final class ProgressRecorder implements DownloadListener {
        private final AtomicInteger events = new AtomicInteger();
        private final AtomicInteger downloaded = new AtomicInteger();
        private final AtomicInteger total = new AtomicInteger();

        @Override
        public void onProgress(DownloadProgress progress) {
            events.incrementAndGet();
            downloaded.set((int) progress.downloaded());
            total.set((int) progress.total());
        }

        private int events() {
            return events.get();
        }

        private int finalDownloaded() {
            return downloaded.get();
        }

        private int finalTotal() {
            return total.get();
        }
    }

    private static final class RecordingFrontendServices extends FrontendServices {
        private final List<String> operations = new CopyOnWriteArrayList<>();

        private RecordingFrontendServices(CAMLBackend backend) {
            super(backend);
        }

        @Override
        public <T> AsyncTaskHandle<T> runDownload(
                String operation, IoSupplier<T> supplier,
                Consumer<T> onSuccess, Consumer<String> onError) {
            operations.add(operation);
            return super.runDownload(operation, supplier, onSuccess, onError);
        }

        private List<String> operations() {
            return List.copyOf(operations);
        }
    }

    private static final class TestEnv implements AutoCloseable {
        private final CAMLBackend backend;
        private final RecordingFrontendServices services;
        private final DownloadsViewModel downloads;

        private TestEnv(CAMLBackend backend, RecordingFrontendServices services,
                        DownloadsViewModel downloads) {
            this.backend = backend;
            this.services = services;
            this.downloads = downloads;
        }

        @Override
        public void close() {
            downloads.disposeModUpdates();
            services.shutdown();
            backend.close();
        }
    }

    private static final class ExecutorBlocker implements AutoCloseable {
        private final CountDownLatch release = new CountDownLatch(1);
        private final CountDownLatch done = new CountDownLatch(1);
        private final CountDownLatch entered = new CountDownLatch(1);
        private final AsyncTaskHandle<Void> handle;

        private ExecutorBlocker(FrontendServices services, String name) throws Exception {
            handle = services.runDownload(name, () -> {
                entered.countDown();
                if (!release.await(15, TimeUnit.SECONDS)) {
                    throw new IOException("blocker timeout");
                }
                done.countDown();
                return null;
            }, null, null);
            assertTrue(entered.await(5, TimeUnit.SECONDS), "下载执行器阻塞任务未进入");
        }

        private void release() {
            release.countDown();
        }

        private void awaitDone() throws Exception {
            assertTrue(done.await(10, TimeUnit.SECONDS), "下载执行器阻塞任务未结束");
            awaitHandleDone(handle, 10);
            assertFalse(handle.isCancelled());
        }

        @Override
        public void close() {
            release.countDown();
            try {
                awaitDone();
            } catch (Exception failure) {
                throw new AssertionError("等待下载执行器阻塞任务结束失败", failure);
            }
        }
    }

    @FunctionalInterface
    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private static final class TestServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "legacy-content-api-http");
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
                try {
                    handler.handle(exchange);
                } catch (IOException failure) {
                    exchange.close();
                }
            });
        }

        private void serveTwoPart(String path, byte[] first, byte[] second,
                                  CountDownLatch releaseSecond) {
            serve(path, exchange -> {
                exchange.sendResponseHeaders(200, first.length + second.length);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(first);
                    output.flush();
                    if (!releaseSecond.await(15, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting to release second part");
                    }
                    output.write(second);
                    output.flush();
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted while waiting second part", failure);
                }
            });
        }

        private void start() {
            server.start();
            started = true;
        }

        private String base() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private int count(String path) {
            return (int) requests.stream().filter(path::equals).count();
        }

        private int requests() {
            return requests.size();
        }

        @Override
        public void close() {
            if (started) {
                server.stop(0);
            }
            executor.shutdownNow();
        }
    }

    private static void respond(HttpExchange exchange, byte[] body) throws IOException {
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }
}
