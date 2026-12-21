package org.chs.camlauncher.front.viewmodel.download;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import javafx.collections.ListChangeListener;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManagedModUpdateTest {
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
    void modUpdateRequestPreservesOldFileNameAndValidatesFields() {
        Path game = tempDirectory.resolve("game-request");
        ContentInstallTarget target = new ContentInstallTarget(
                game, "target", VersionIsolationMode.FULL);
        ModFile latest = modFile("http://127.0.0.1:1/new.jar", "new.jar",
                "new".getBytes(StandardCharsets.UTF_8));

        ModUpdateRequest request = new ModUpdateRequest(target, "old.jar", latest);

        assertSame(target, request.target());
        assertEquals("old.jar", request.currentFileName());
        assertSame(latest, request.latestFile());
        assertEquals(latest.downloadUris(), request.latestFile().downloadUris());
        assertThrows(NullPointerException.class,
                () -> new ModUpdateRequest(null, "old.jar", latest));
        assertThrows(NullPointerException.class,
                () -> new ModUpdateRequest(target, null, latest));
        assertThrows(NullPointerException.class,
                () -> new ModUpdateRequest(target, "old.jar", null));
        for (String blank : List.of("", " ", "\t", "\u3000", "\u2003")) {
            assertThrows(IllegalArgumentException.class,
                    () -> new ModUpdateRequest(target, blank, latest));
        }
    }

    @Test
    void queuedSecondUpdateSharesTaskListDeduplicatesAndCancelLeavesNoWrite() throws Exception {
        byte[] contentA = "new-a".getBytes(StandardCharsets.UTF_8);
        byte[] contentB = "new-b".getBytes(StandardCharsets.UTF_8);
        CountDownLatch aStarted = new CountDownLatch(1);
        CountDownLatch releaseA = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serveBlocked("/a.jar", contentA, aStarted, releaseA);
            server.serve("/b.jar", contentB);
            server.start();
            Path game = tempDirectory.resolve("game-queue");
            Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
            Files.writeString(mods.resolve("old-a.jar"), "old-a");
            Files.writeString(mods.resolve("old-b.jar"), "old-b");
            try (TestEnv env = openEnv("queue", game)) {
                ModUpdateRequest requestA = request(game, "target", VersionIsolationMode.FULL,
                        "old-a.jar", modFile(server.base() + "/a.jar", "new-a.jar", contentA));
                ModUpdateRequest requestB = request(game, "target", VersionIsolationMode.FULL,
                        "old-b.jar", modFile(server.base() + "/b.jar", "new-b.jar", contentB));

                DownloadTask taskA = startUpdate(env.viewModel, requestA);
                assertTrue(aStarted.await(5, TimeUnit.SECONDS), "A 未进入传输");

                DownloadTask taskB = startUpdate(env.viewModel, requestB);
                assertEquals(DownloadTaskState.QUEUED, taskB.state());
                assertNotSame(taskA, taskB);
                assertEquals(2, onFxThread(() -> env.viewModel.downloadTasks().size()));
                assertTrue(onFxThread(() ->
                        env.viewModel.downloadTasks().containsAll(List.of(taskA, taskB))));
                assertEquals(Optional.of(taskA), active(env.viewModel, requestA));
                assertEquals(Optional.of(taskB), active(env.viewModel, requestB));
                assertEquals(0, server.count("/b.jar"));

                DownloadTask duplicate = startUpdate(env.viewModel, requestB);
                assertSame(taskB, duplicate);
                assertEquals(2, onFxThread(() -> env.viewModel.downloadTasks().size()));
                assertEquals(0, server.count("/b.jar"));

                assertTrue(onFxThread(taskB::cancel));
                assertEquals(DownloadTaskState.CANCELLED, taskB.state());
                assertTrue(active(env.viewModel, requestB).isEmpty());
                assertEquals(1, env.services.activeManagedDownloadCount());

                releaseA.countDown();
                awaitTerminal(taskA);

                assertTrue(active(env.viewModel, requestA).isEmpty());
                assertEquals(DownloadTaskState.SUCCEEDED, taskA.state());
                assertEquals("new-a", Files.readString(mods.resolve("new-a.jar")));
                assertFalse(Files.exists(mods.resolve("old-a.jar")));
                assertEquals("old-b", Files.readString(mods.resolve("old-b.jar")));
                assertFalse(Files.exists(mods.resolve("new-b.jar")));
                assertEquals(0, server.count("/b.jar"));
                assertEquals(2, env.services.operations.size());
                assertNoStaging(mods);
            }
        } finally {
            releaseA.countDown();
        }
    }

    @Test
    void successAndRealDownloadFailureUseManagedTaskWithoutSelectionOrInstallNotification()
            throws Exception {
        byte[] okContent = "ok-new".getBytes(StandardCharsets.UTF_8);
        byte[] failContent = "fail-new".getBytes(StandardCharsets.UTF_8);
        Path game = tempDirectory.resolve("game-outcomes");
        Path mods = modsDirectory(game, "target", VersionIsolationMode.NONE);
        Files.writeString(mods.resolve("old-ok.jar"), "ok-old");
        Files.writeString(mods.resolve("old-fail.jar"), "fail-old");
        LaunchSettings settings = new LaunchSettings(
                2048, tempDirectory.resolve("settings-outcomes"), true, "selected",
                JavaSelectionMode.AUTO, null, false, "");
        try (TestServer server = new TestServer()) {
            server.serve("/ok.jar", okContent);
            server.serveStatus("/fail.jar", 500);
            server.start();
            try (TestEnv env = openEnv("outcomes", game, settings)) {
                AtomicInteger notifications = new AtomicInteger();
                env.viewModel.setOnInstanceInstalled((directory, instanceId) ->
                        notifications.incrementAndGet());

                ModUpdateRequest okRequest = request(game, "target", VersionIsolationMode.NONE,
                        "old-ok.jar", modFile(server.base() + "/ok.jar", "new-ok.jar", okContent));
                DownloadTask okTask = startUpdate(env.viewModel, okRequest);
                awaitTerminal(okTask);

                assertEquals(DownloadTaskState.SUCCEEDED, okTask.state());
                assertEquals("ok-new", Files.readString(mods.resolve("new-ok.jar")));
                assertFalse(Files.exists(mods.resolve("old-ok.jar")));
                assertEquals(UiText.tr("operation.updateMod", "old-ok.jar"), okTask.title());
                assertEquals("old-ok.jar", okTask.subject());
                assertEquals(1, env.services.operations.size());
                assertEquals(UiText.tr("operation.updateMod", "old-ok.jar"),
                        env.services.operations.getFirst());
                assertEquals(1, onFxThread(() -> env.viewModel.downloadTasks().size()));
                assertTrue(onFxThread(() -> env.viewModel.downloadTasks().contains(okTask)));
                assertEquals(0, notifications.get());
                assertEquals("selected", onFxThread(settings::selectedInstanceId));
                assertEquals(0, env.services.activeManagedDownloadCount());
                assertTrue(active(env.viewModel, okRequest).isEmpty());
                assertNoStaging(mods);

                ModUpdateRequest failRequest = request(game, "target", VersionIsolationMode.NONE,
                        "old-fail.jar",
                        modFile(server.base() + "/fail.jar", "new-fail.jar", failContent));
                DownloadTask failTask = startUpdate(env.viewModel, failRequest);
                awaitTerminal(failTask);

                assertEquals(DownloadTaskState.FAILED, failTask.state());
                assertFalse(failTask.snapshot().failureMessage().isBlank());
                assertEquals("fail-old", Files.readString(mods.resolve("old-fail.jar")));
                assertFalse(Files.exists(mods.resolve("new-fail.jar")));
                assertEquals(2, onFxThread(() -> env.viewModel.downloadTasks().size()));
                assertEquals(2, env.services.operations.size());
                assertEquals(0, notifications.get());
                assertEquals("selected", onFxThread(settings::selectedInstanceId));
                assertEquals(0, env.services.activeManagedDownloadCount());
                assertTrue(active(env.viewModel, failRequest).isEmpty());
                assertNoStaging(mods);
            }
        }
    }

    @Test
    void cancellingDuringTransferEndsCancelledAndUsesManagedExecutionToken() throws Exception {
        byte[] content = new byte[8192];
        Arrays.fill(content, (byte) 'c');
        CountDownLatch transferStarted = new CountDownLatch(1);
        CountDownLatch releaseResponse = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serveTwoPhase("/cancel.jar", content, transferStarted, releaseResponse);
            server.start();
            Path game = tempDirectory.resolve("game-cancel-transfer");
            Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
            Files.writeString(mods.resolve("old.jar"), "old-c");
            try (TestEnv env = openEnv("cancel-transfer", game)) {
                AtomicInteger notifications = new AtomicInteger();
                env.viewModel.setOnInstanceInstalled((directory, instanceId) ->
                        notifications.incrementAndGet());
                ModUpdateRequest request = request(game, "target", VersionIsolationMode.FULL,
                        "old.jar", modFile(server.base() + "/cancel.jar", "new.jar", content));

                DownloadTask task = startUpdate(env.viewModel, request);
                assertTrue(transferStarted.await(5, TimeUnit.SECONDS), "传输未开始");
                assertTrue(onFxThread(task::isRunning));
                assertEquals(1, env.services.managedSubmissions.size());
                DownloadTask.Managed managed = env.services.managedSubmissions.getFirst();
                DownloadCancellationToken executionToken = managed.control().executionToken();
                assertFalse(executionToken.isCancelled());
                assertFalse(task.isCancellationRequested());

                assertTrue(onFxThread(task::cancel));
                assertTrue(executionToken.isCancelled());
                assertTrue(task.isCancellationRequested());
                releaseResponse.countDown();
                awaitTerminal(task);

                assertEquals(DownloadTaskState.CANCELLED, task.state());
                assertEquals("old-c", Files.readString(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertEquals(1, onFxThread(() -> env.viewModel.downloadTasks().size()));
                assertEquals(1, env.services.operations.size());
                assertEquals(0, notifications.get());
                assertEquals("selected", onFxThread(env.settings::selectedInstanceId));
                assertEquals(0, env.services.activeManagedDownloadCount());
                assertTrue(active(env.viewModel, request).isEmpty());
                assertNoStaging(mods);
            }
        } finally {
            releaseResponse.countDown();
        }
    }

    @Test
    void requestCancelWithoutPhysicalInterruptRequiresExecutionTokenPropagation() throws Exception {
        byte[] content = new byte[8192];
        Arrays.fill(content, (byte) 't');
        CountDownLatch transferStarted = new CountDownLatch(1);
        CountDownLatch releaseResponse = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serveTwoPhase("/token.jar", content, transferStarted, releaseResponse);
            server.start();
            Path game = tempDirectory.resolve("game-token-propagation");
            Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
            Files.writeString(mods.resolve("old.jar"), "old-token");
            try (TestEnv env = openEnv("token-propagation", game)) {
                ModUpdateRequest request = request(game, "target", VersionIsolationMode.FULL,
                        "old.jar", modFile(server.base() + "/token.jar", "new.jar", content));

                DownloadTask task = startUpdate(env.viewModel, request);
                assertTrue(transferStarted.await(5, TimeUnit.SECONDS), "传输未开始");
                assertTrue(onFxThread(task::isRunning));
                assertEquals(1, env.services.managedSubmissions.size());
                DownloadTask.Managed managed = env.services.managedSubmissions.getFirst();

                assertEquals(
                        DownloadTask.CancelResult.SIGNAL_RUNNING,
                        onFxThread(() -> managed.control().requestCancel()));
                assertEquals(DownloadTaskState.CANCELLING, task.state());
                assertTrue(managed.control().executionToken().isCancelled());

                releaseResponse.countDown();
                awaitTerminal(task);

                assertEquals(DownloadTaskState.CANCELLED, task.state());
                assertEquals("old-token", Files.readString(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertEquals(1, onFxThread(() -> env.viewModel.downloadTasks().size()));
                assertTrue(active(env.viewModel, request).isEmpty());
                assertNoStaging(mods);
            }
        } finally {
            releaseResponse.countDown();
        }
    }

    @Test
    void listRegistrationSyncResubmitReturnsNullWithoutExtraTask() throws Exception {
        byte[] content = "sync-new".getBytes(StandardCharsets.UTF_8);
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch releaseResponse = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serveBlocked("/sync.jar", content, requestStarted, releaseResponse);
            server.start();
            Path game = tempDirectory.resolve("game-sync-resubmit");
            Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
            Files.writeString(mods.resolve("old.jar"), "old-sync");
            try (TestEnv env = openEnv("sync-resubmit", game)) {
                ModUpdateRequest request = request(game, "target", VersionIsolationMode.FULL,
                        "old.jar", modFile(server.base() + "/sync.jar", "new.jar", content));
                AtomicBoolean reentered = new AtomicBoolean();
                AtomicBoolean reentrantActive = new AtomicBoolean();
                AtomicReference<DownloadTask> innerTask = new AtomicReference<>();
                ListChangeListener<DownloadTask> listener = change -> {
                    while (change.next()) {
                        if (change.wasAdded() && !change.getAddedSubList().isEmpty()
                                && reentered.compareAndSet(false, true)) {
                            reentrantActive.set(env.viewModel.activeModUpdate(request).isPresent());
                            innerTask.set(env.viewModel.startModUpdate(request));
                        }
                    }
                };
                onFxThread(() -> {
                    env.viewModel.downloadTasks().addListener(listener);
                    return null;
                });
                try {
                    DownloadTask outer = startUpdate(env.viewModel, request);
                    assertTrue(reentered.get());
                    assertFalse(reentrantActive.get());
                    assertNull(innerTask.get());
                    assertEquals(1, onFxThread(() -> env.viewModel.downloadTasks().size()));
                    assertEquals(Optional.of(outer), active(env.viewModel, request));
                    assertEquals(1, env.services.operations.size());

                    assertTrue(requestStarted.await(5, TimeUnit.SECONDS), "更新未进入传输");
                    assertTrue(onFxThread(outer::cancel));
                    releaseResponse.countDown();
                    awaitTerminal(outer);
                    assertEquals(DownloadTaskState.CANCELLED, outer.state());
                    assertEquals("old-sync", Files.readString(mods.resolve("old.jar")));
                    assertFalse(Files.exists(mods.resolve("new.jar")));
                } finally {
                    releaseResponse.countDown();
                    onFxThread(() -> {
                        env.viewModel.downloadTasks().removeListener(listener);
                        return null;
                    });
                }
            }
        } finally {
            releaseResponse.countDown();
        }
    }

    @Test
    void listRegistrationSyncCancelLeavesNoWorkAndNoIndex() throws Exception {
        byte[] content = "cancel-new".getBytes(StandardCharsets.UTF_8);
        try (TestServer server = new TestServer()) {
            server.serve("/never.jar", content);
            server.start();
            Path game = tempDirectory.resolve("game-sync-cancel");
            Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
            Files.writeString(mods.resolve("old.jar"), "old-cancel");
            try (TestEnv env = openEnv("sync-cancel", game)) {
                ModUpdateRequest request = request(game, "target", VersionIsolationMode.FULL,
                        "old.jar", modFile(server.base() + "/never.jar", "new.jar", content));
                AtomicBoolean handled = new AtomicBoolean();
                AtomicBoolean cancelled = new AtomicBoolean();
                ListChangeListener<DownloadTask> listener = change -> {
                    while (change.next()) {
                        if (change.wasAdded() && !change.getAddedSubList().isEmpty()
                                && handled.compareAndSet(false, true)) {
                            cancelled.set(change.getAddedSubList().getFirst().cancel());
                        }
                    }
                };
                onFxThread(() -> {
                    env.viewModel.downloadTasks().addListener(listener);
                    return null;
                });
                try {
                    DownloadTask task = startUpdate(env.viewModel, request);
                    assertTrue(handled.get());
                    assertTrue(cancelled.get());
                    assertEquals(DownloadTaskState.CANCELLED, task.state());
                    assertEquals(1, onFxThread(() -> env.viewModel.downloadTasks().size()));
                    assertEquals(0, server.count("/never.jar"));
                    assertEquals(0, env.services.activeManagedDownloadCount());
                    assertTrue(active(env.viewModel, request).isEmpty());
                    assertTrue(activeUpdates(env.viewModel).isEmpty());
                    assertTrue(updateListeners(env.viewModel).isEmpty());
                    assertTrue(submittingUpdates(env.viewModel).isEmpty());
                    assertEquals(0, taskListenerCount(task));
                    assertEquals("old-cancel", Files.readString(mods.resolve("old.jar")));
                    assertFalse(Files.exists(mods.resolve("new.jar")));
                } finally {
                    onFxThread(() -> {
                        env.viewModel.downloadTasks().removeListener(listener);
                        return null;
                    });
                }
            }
        }
    }

    @Test
    void registrationExceptionReleasesReservationAndRetrySucceeds() throws Exception {
        byte[] content = "retry-new".getBytes(StandardCharsets.UTF_8);
        try (TestServer server = new TestServer()) {
            server.serve("/retry.jar", content);
            server.start();
            Path game = tempDirectory.resolve("game-register-error");
            Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
            Files.writeString(mods.resolve("old.jar"), "old-retry");
            try (TestEnv env = openEnv("register-error", game)) {
                ModUpdateRequest request = request(game, "target", VersionIsolationMode.FULL,
                        "old.jar", modFile(server.base() + "/retry.jar", "new.jar", content));
                env.services.failNextRegister(new IllegalStateException("register boom"));

                AssertionError error = assertThrows(AssertionError.class,
                        () -> onFxThread(() -> env.viewModel.startModUpdate(request)));
                assertInstanceOf(IllegalStateException.class, error.getCause());
                assertEquals(1, onFxThread(() -> env.viewModel.downloadTasks().size()));
                assertEquals(0, server.count("/retry.jar"));
                assertEquals(0, env.services.activeManagedDownloadCount());
                assertTrue(active(env.viewModel, request).isEmpty());
                assertTrue(activeUpdates(env.viewModel).isEmpty());
                assertTrue(updateListeners(env.viewModel).isEmpty());
                assertTrue(submittingUpdates(env.viewModel).isEmpty());

                DownloadTask retry = startUpdate(env.viewModel, request);
                awaitTerminal(retry);
                assertEquals(DownloadTaskState.SUCCEEDED, retry.state());
                assertEquals(2, onFxThread(() -> env.viewModel.downloadTasks().size()));
                assertEquals("retry-new", Files.readString(mods.resolve("new.jar")));
                assertTrue(active(env.viewModel, request).isEmpty());
                assertTrue(activeUpdates(env.viewModel).isEmpty());
                assertTrue(updateListeners(env.viewModel).isEmpty());
                assertTrue(submittingUpdates(env.viewModel).isEmpty());
            }
        }
    }

    @Test
    void oldTerminalCleanupDoesNotRemoveNewRetryTask() throws Exception {
        byte[] content = "retry-after-fail".getBytes(StandardCharsets.UTF_8);
        CountDownLatch retryStarted = new CountDownLatch(1);
        CountDownLatch releaseRetry = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serveBlocked("/retry-ok.jar", content, retryStarted, releaseRetry);
            server.start();
            Path game = tempDirectory.resolve("game-old-cleanup");
            Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
            Files.writeString(mods.resolve("old.jar"), "old-content");
            try (TestEnv env = openEnv("old-cleanup", game)) {
                ModUpdateRequest failingRequest = request(game, "target",
                        VersionIsolationMode.FULL, "old.jar", modFileWithoutUri("broken.jar"));
                ModUpdateRequest retryRequest = request(game, "target",
                        VersionIsolationMode.FULL, "old.jar",
                        modFile(server.base() + "/retry-ok.jar", "new.jar", content));
                AtomicBoolean attached = new AtomicBoolean();
                AtomicReference<DownloadTask> retryRef = new AtomicReference<>();
                CountDownLatch retrySubmitted = new CountDownLatch(1);
                ListChangeListener<DownloadTask> listener = change -> {
                    while (change.next()) {
                        if (change.wasAdded() && !change.getAddedSubList().isEmpty()
                                && attached.compareAndSet(false, true)) {
                            change.getAddedSubList().getFirst().addListener(() -> {
                                retryRef.set(env.viewModel.startModUpdate(retryRequest));
                                retrySubmitted.countDown();
                            });
                        }
                    }
                };
                onFxThread(() -> {
                    env.viewModel.downloadTasks().addListener(listener);
                    return null;
                });
                try {
                    DownloadTask failingTask = startUpdate(env.viewModel, failingRequest);
                    assertTrue(retrySubmitted.await(5, TimeUnit.SECONDS), "旧任务终态未触发重试");
                    DownloadTask retryTask = retryRef.get();
                    assertNotNull(retryTask);
                    assertNotSame(failingTask, retryTask);
                    assertEquals(DownloadTaskState.FAILED, failingTask.state());
                    assertTrue(retryStarted.await(5, TimeUnit.SECONDS), "重试任务未进入传输");
                    onFxThread(() -> null);

                    assertEquals(Optional.of(retryTask), active(env.viewModel, retryRequest));
                    assertEquals(1, activeUpdates(env.viewModel).size());
                    assertTrue(updateListeners(env.viewModel).containsKey(retryTask));
                    assertFalse(updateListeners(env.viewModel).containsKey(failingTask));
                    assertEquals(2, onFxThread(() -> env.viewModel.downloadTasks().size()));
                    assertSame(retryTask, startUpdate(env.viewModel, retryRequest));
                    assertEquals(2, onFxThread(() -> env.viewModel.downloadTasks().size()));

                    releaseRetry.countDown();
                    awaitTerminal(retryTask);
                    assertEquals(DownloadTaskState.SUCCEEDED, retryTask.state());
                    assertEquals("retry-after-fail", Files.readString(mods.resolve("new.jar")));
                    assertFalse(Files.exists(mods.resolve("old.jar")));
                    assertTrue(active(env.viewModel, retryRequest).isEmpty());
                    assertTrue(activeUpdates(env.viewModel).isEmpty());
                    assertTrue(updateListeners(env.viewModel).isEmpty());
                    assertTrue(submittingUpdates(env.viewModel).isEmpty());
                } finally {
                    releaseRetry.countDown();
                    onFxThread(() -> {
                        env.viewModel.downloadTasks().removeListener(listener);
                        return null;
                    });
                }
            }
        } finally {
            releaseRetry.countDown();
        }
    }

    @Test
    void terminalBeforeListenerInstallCleansIndexAfterShutdownSuppression() throws Exception {
        Path game = tempDirectory.resolve("game-terminal-first");
        Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
        Files.writeString(mods.resolve("old.jar"), "old-terminal");
        ModFile latest = modFile("http://127.0.0.1:1/new.jar", "new.jar",
                "new-terminal".getBytes(StandardCharsets.UTF_8));
        try (TestEnv env = openEnv("terminal-first", game)) {
            env.services.shutdownManagedDownloads();
            ModUpdateRequest request = request(game, "target", VersionIsolationMode.FULL,
                    "old.jar", latest);

            DownloadTask task = startUpdate(env.viewModel, request);

            assertEquals(DownloadTaskState.CANCELLED, task.state());
            assertEquals(1, onFxThread(() -> env.viewModel.downloadTasks().size()));
            assertEquals(0, env.services.activeManagedDownloadCount());
            assertTrue(active(env.viewModel, request).isEmpty());
            assertTrue(activeUpdates(env.viewModel).isEmpty());
            assertTrue(updateListeners(env.viewModel).isEmpty());
            assertTrue(submittingUpdates(env.viewModel).isEmpty());
            assertEquals(0, taskListenerCount(task));
            assertEquals("old-terminal", Files.readString(mods.resolve("old.jar")));
            assertFalse(Files.exists(mods.resolve("new.jar")));

            onFxThread(() -> {
                env.viewModel.disposeModUpdates();
                env.viewModel.disposeModUpdates();
                return null;
            });
            assertTrue(activeUpdates(env.viewModel).isEmpty());
            assertTrue(updateListeners(env.viewModel).isEmpty());
            assertTrue(submittingUpdates(env.viewModel).isEmpty());
        }
    }

    @Test
    void disposeModUpdatesIsIdempotentAndDoesNotCancelWorker() throws Exception {
        byte[] content = "worker-new".getBytes(StandardCharsets.UTF_8);
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch releaseResponse = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serveBlocked("/worker.jar", content, requestStarted, releaseResponse);
            server.start();
            Path game = tempDirectory.resolve("game-dispose");
            Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
            Files.writeString(mods.resolve("old.jar"), "old-worker");
            try (TestEnv env = openEnv("dispose", game)) {
                ModUpdateRequest request = request(game, "target", VersionIsolationMode.FULL,
                        "old.jar", modFile(server.base() + "/worker.jar", "new.jar", content));
                DownloadTask task = startUpdate(env.viewModel, request);
                assertTrue(requestStarted.await(5, TimeUnit.SECONDS), "更新未进入传输");
                assertTrue(onFxThread(task::isRunning));

                onFxThread(() -> {
                    env.viewModel.disposeModUpdates();
                    env.viewModel.disposeModUpdates();
                    return null;
                });

                assertTrue(active(env.viewModel, request).isEmpty());
                assertTrue(activeUpdates(env.viewModel).isEmpty());
                assertTrue(updateListeners(env.viewModel).isEmpty());
                assertTrue(submittingUpdates(env.viewModel).isEmpty());
                assertEquals(0, taskListenerCount(task));
                assertEquals(1, env.services.activeManagedDownloadCount());
                assertTrue(onFxThread(task::isRunning));
                assertFalse(task.isCancellationRequested());

                releaseResponse.countDown();
                awaitTerminal(task);
                assertEquals(DownloadTaskState.SUCCEEDED, task.state());
                assertEquals("worker-new", Files.readString(mods.resolve("new.jar")));
                assertFalse(Files.exists(mods.resolve("old.jar")));
                assertEquals(1, onFxThread(() -> env.viewModel.downloadTasks().size()));
                assertEquals(0, env.services.activeManagedDownloadCount());
            }
        } finally {
            releaseResponse.countDown();
        }
    }

    @Test
    void targetKeyDistinguishesGameDirectoriesWithSameInstanceAndOldFileName() throws Exception {
        byte[] contentA = "dir-a-new".getBytes(StandardCharsets.UTF_8);
        byte[] contentB = "dir-b-new".getBytes(StandardCharsets.UTF_8);
        CountDownLatch aStarted = new CountDownLatch(1);
        CountDownLatch releaseA = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serveBlocked("/a.jar", contentA, aStarted, releaseA);
            server.serve("/b.jar", contentB);
            server.start();
            Path gameA = tempDirectory.resolve("game-key-a");
            Path gameB = tempDirectory.resolve("game-key-b");
            Path modsA = modsDirectory(gameA, "same-instance", VersionIsolationMode.FULL);
            Path modsB = modsDirectory(gameB, "same-instance", VersionIsolationMode.FULL);
            Files.writeString(modsA.resolve("old.jar"), "old-a");
            Files.writeString(modsB.resolve("old.jar"), "old-b");
            try (TestEnv env = openEnv("key-directories", gameA)) {
                ModUpdateRequest requestA = request(gameA, "same-instance",
                        VersionIsolationMode.FULL, "old.jar",
                        modFile(server.base() + "/a.jar", "new-a.jar", contentA));
                ModUpdateRequest requestB = request(gameB, "same-instance",
                        VersionIsolationMode.FULL, "old.jar",
                        modFile(server.base() + "/b.jar", "new-b.jar", contentB));

                DownloadTask taskA = startUpdate(env.viewModel, requestA);
                assertTrue(aStarted.await(5, TimeUnit.SECONDS), "目录 A 更新未进入传输");
                DownloadTask taskB = startUpdate(env.viewModel, requestB);

                assertNotSame(taskA, taskB);
                assertEquals(DownloadTaskState.QUEUED, taskB.state());
                assertEquals(Optional.of(taskA), active(env.viewModel, requestA));
                assertEquals(Optional.of(taskB), active(env.viewModel, requestB));
                assertEquals(2, onFxThread(() -> env.viewModel.downloadTasks().size()));
                assertEquals(0, server.count("/b.jar"));

                assertTrue(onFxThread(taskB::cancel));
                releaseA.countDown();
                awaitTerminal(taskA);

                assertEquals(DownloadTaskState.SUCCEEDED, taskA.state());
                assertEquals("dir-a-new", Files.readString(modsA.resolve("new-a.jar")));
                assertFalse(Files.exists(modsA.resolve("old.jar")));
                assertEquals("old-b", Files.readString(modsB.resolve("old.jar")));
                assertFalse(Files.exists(modsB.resolve("new-b.jar")));
                assertEquals(0, server.count("/b.jar"));
                assertNoStaging(modsA);
                assertNoStaging(modsB);
            }
        } finally {
            releaseA.countDown();
        }
    }

    private TestEnv openEnv(String name, Path game) throws Exception {
        return openEnv(name, game, new LaunchSettings(
                2048, game, true, "selected", JavaSelectionMode.AUTO, null, false, ""));
    }

    private TestEnv openEnv(String name, Path game, LaunchSettings settings) throws Exception {
        CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("backend-data-" + name),
                tempDirectory.resolve("backend-game-" + name)));
        backend.start();
        RecordingFrontendServices services = new RecordingFrontendServices(backend);
        DownloadsViewModel viewModel = new DownloadsViewModel(services);
        viewModel.bindLaunchSettings(settings);
        return new TestEnv(backend, services, viewModel, settings);
    }

    private static Path modsDirectory(Path game, String instanceId, VersionIsolationMode mode)
            throws IOException {
        Path mods = mode == VersionIsolationMode.FULL
                ? game.resolve("versions").resolve(instanceId).resolve("mods")
                : game.resolve("mods");
        return Files.createDirectories(mods);
    }

    private static ModUpdateRequest request(Path game, String instanceId,
                                            VersionIsolationMode mode,
                                            String currentFileName, ModFile latestFile) {
        return new ModUpdateRequest(
                new ContentInstallTarget(game, instanceId, mode),
                currentFileName,
                latestFile);
    }

    private static DownloadTask startUpdate(DownloadsViewModel viewModel, ModUpdateRequest request)
            throws Exception {
        return onFxThread(() -> viewModel.startModUpdate(request));
    }

    private static Optional<DownloadTask> active(DownloadsViewModel viewModel,
                                                 ModUpdateRequest request) throws Exception {
        return onFxThread(() -> viewModel.activeModUpdate(request));
    }

    private static void awaitTerminal(DownloadTask task) throws Exception {
        CountDownLatch terminal = new CountDownLatch(1);
        Runnable signal = terminal::countDown;
        if (!task.isTerminal()) {
            task.addListener(signal);
        }
        if (task.isTerminal()) {
            signal.run();
        }
        assertTrue(terminal.await(30, TimeUnit.SECONDS),
                () -> "task terminal timeout: " + task.snapshot());
        onFxThread(() -> null);
    }

    private static ModFile modFile(String url, String fileName, byte[] content) {
        return new ModFile(
                ModSource.MODRINTH,
                "project",
                "version",
                "Test Mod",
                "2.0",
                fileName,
                List.of(URI.create(url)),
                sha1(content),
                "",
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
                "version",
                "Broken Mod",
                "2.0",
                fileName,
                List.of(),
                "0000000000000000000000000000000000000000",
                "",
                0L,
                List.of("1.21.4"),
                List.of("fabric"),
                List.of(),
                "",
                1L);
    }

    private static String sha1(byte[] content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            return HexFormat.of().formatHex(digest.digest(content));
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    private static void assertNoStaging(Path mods) throws IOException {
        try (var entries = Files.list(mods)) {
            assertTrue(entries.noneMatch(path ->
                    path.getFileName().toString().startsWith(".caml-mod-update-")));
        }
    }

    private static Map<?, ?> activeUpdates(DownloadsViewModel viewModel) {
        return (Map<?, ?>) readField(contentDownload(viewModel), "activeModUpdates");
    }

    private static Map<?, ?> updateListeners(DownloadsViewModel viewModel) {
        return (Map<?, ?>) readField(contentDownload(viewModel), "modUpdateListeners");
    }

    private static Set<?> submittingUpdates(DownloadsViewModel viewModel) {
        return (Set<?>) readField(contentDownload(viewModel), "submittingModUpdates");
    }

    private static Object contentDownload(DownloadsViewModel viewModel) {
        return readField(viewModel, "contentDownload");
    }

    private static int taskListenerCount(DownloadTask task) {
        Object listeners = readField(task, "listeners");
        return listeners instanceof Collection<?> collection ? collection.size() : -1;
    }

    private static Object readField(Object target, String name) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private static final class TestEnv implements AutoCloseable {
        private final CAMLBackend backend;
        private final RecordingFrontendServices services;
        private final DownloadsViewModel viewModel;
        private final LaunchSettings settings;
        private boolean closed;

        private TestEnv(CAMLBackend backend, RecordingFrontendServices services,
                        DownloadsViewModel viewModel, LaunchSettings settings) {
            this.backend = backend;
            this.services = services;
            this.viewModel = viewModel;
            this.settings = settings;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            services.shutdown();
            backend.close();
        }
    }

    private static final class RecordingFrontendServices extends FrontendServices {
        private final List<String> operations = new CopyOnWriteArrayList<>();
        private final List<DownloadTask.Managed> managedSubmissions = new CopyOnWriteArrayList<>();
        private volatile RuntimeException nextRegisterFailure;

        private RecordingFrontendServices(CAMLBackend backend) {
            super(backend);
        }

        private void failNextRegister(RuntimeException failure) {
            nextRegisterFailure = failure;
        }

        @Override
        public <T> DownloadTask startManagedDownload(
                DownloadTask.Managed managed, String operation, IoSupplier<T> supplier,
                Consumer<T> onSuccess, Consumer<String> onError,
                Consumer<DownloadTask> onStarted, Consumer<DownloadTask> register) {
            operations.add(operation);
            managedSubmissions.add(managed);
            RuntimeException failure = nextRegisterFailure;
            if (failure != null) {
                nextRegisterFailure = null;
                Consumer<DownloadTask> delegate = register;
                register = task -> {
                    delegate.accept(task);
                    throw failure;
                };
            }
            return super.startManagedDownload(managed, operation, supplier, onSuccess, onError,
                    onStarted, register);
        }
    }

    @FunctionalInterface
    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private static final class TestServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "managed-mod-update-http");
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

        private void serveStatus(String path, int status) {
            serve(path, exchange -> {
                exchange.sendResponseHeaders(status, -1);
                exchange.close();
            });
        }

        private void serveBlocked(String path, byte[] body,
                                  CountDownLatch requestStarted, CountDownLatch release) {
            serve(path, exchange -> {
                requestStarted.countDown();
                try {
                    if (!release.await(15, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting to release response");
                    }
                    respond(exchange, body);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    exchange.close();
                } catch (IOException error) {
                    exchange.close();
                }
            });
        }

        private void serveTwoPhase(String path, byte[] content,
                                   CountDownLatch firstSent, CountDownLatch release) {
            int split = content.length / 2;
            serve(path, exchange -> {
                exchange.sendResponseHeaders(200, content.length);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(content, 0, split);
                    output.flush();
                    firstSent.countDown();
                    if (!release.await(15, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting to release second half");
                    }
                    output.write(content, split, content.length - split);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted waiting to release second half", error);
                } catch (IOException error) {
                    exchange.close();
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
