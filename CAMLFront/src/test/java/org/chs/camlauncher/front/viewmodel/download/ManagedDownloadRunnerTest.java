package org.chs.camlauncher.front.viewmodel.download;

import javafx.application.Platform;
import javafx.collections.ListChangeListener;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManagedDownloadRunnerTest {
    @TempDir
    Path tempDirectory;

    private final List<FrontendServices> openedServices = new ArrayList<>();
    private CAMLBackend backend;
    private UiTextTestScope uiText;

    @BeforeAll
    static void startToolkit() throws Exception {
        FxTestSupport.ensureStarted();
    }

    @BeforeEach
    void setUp() throws Exception {
        uiText = UiTextTestScope.initialize(tempDirectory.resolve("ui"));
        backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("backend-data"), tempDirectory.resolve("backend-game")));
    }

    @AfterEach
    void tearDown() {
        for (FrontendServices services : openedServices) {
            services.shutdown();
        }
        if (backend != null) {
            backend.close();
        }
        if (uiText != null) {
            uiText.close();
        }
    }

    @Test
    void startManagedRegistersSubmitsAndCallsStartedOnce() throws Exception {
        FrontendServices services = openServices();
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        CountDownLatch success = new CountDownLatch(1);
        AtomicInteger started = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicBoolean successOnFx = new AtomicBoolean();
        AtomicBoolean startedOnFx = new AtomicBoolean();

        DownloadTask task = onFxThread(() -> runner.startManaged(
                services,
                spec("runner-success"),
                "runner-success",
                (DownloadListener listener, DownloadCancellationToken token) -> {
                    listener.onProgress(new DownloadListener.DownloadProgress("file", 4, 8));
                    return "ok";
                },
                result -> {
                    successOnFx.set(Platform.isFxApplicationThread());
                    successCalls.incrementAndGet();
                    success.countDown();
                },
                message -> errorCalls.incrementAndGet(),
                startedTask -> {
                    startedOnFx.set(Platform.isFxApplicationThread());
                    started.incrementAndGet();
                }));

        assertTrue(success.await(5, TimeUnit.SECONDS));
        onFxThread(() -> null);
        assertEquals(1, started.get());
        assertTrue(startedOnFx.get());
        assertEquals(1, successCalls.get());
        assertEquals(0, errorCalls.get());
        assertTrue(successOnFx.get());
        assertTrue(tasks.tasks().contains(task));
        assertEquals(DownloadTaskState.SUCCEEDED, task.state());
        assertFalse(task.isCancellationRequested());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void registrationListenerCancelsBeforeSubmission() throws Exception {
        FrontendServices services = openServices();
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        AtomicInteger notifications = new AtomicInteger();
        AtomicInteger workCalls = new AtomicInteger();
        AtomicInteger started = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        tasks.tasks().addListener((ListChangeListener<DownloadTask>) change -> {
            while (change.next()) {
                if (!change.wasAdded()) {
                    continue;
                }
                for (DownloadTask added : change.getAddedSubList()) {
                    added.addListener(notifications::incrementAndGet);
                    assertTrue(added.cancel(), "登记监听器应能在提交前取消任务");
                }
            }
        });

        DownloadTask task = onFxThread(() -> runner.startManaged(
                services,
                spec("register-cancel"),
                "register-cancel",
                (listener, token) -> {
                    workCalls.incrementAndGet();
                    return "unexpected";
                },
                result -> successCalls.incrementAndGet(),
                message -> errorCalls.incrementAndGet(),
                startedTask -> started.incrementAndGet()));

        assertEquals(1, tasks.tasks().size());
        assertSame(task, tasks.tasks().get(0));
        assertEquals(DownloadTaskState.CANCELLED, task.state());
        assertEquals(1, notifications.get());
        assertEquals(0, workCalls.get());
        assertEquals(0, started.get());
        assertEquals(0, successCalls.get());
        assertEquals(0, errorCalls.get());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void startedCallbackFailureLeavesSubmittedTaskActive() throws Exception {
        FrontendServices services = openServices();
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch success = new CountDownLatch(1);
        AtomicReference<DownloadTask> taskRef = new AtomicReference<>();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        IllegalStateException pageFailure = new IllegalStateException("progress page failed");

        try {
            AssertionError thrown = assertThrows(AssertionError.class, () -> onFxThread(() ->
                    runner.startManaged(
                            services,
                            spec("started-failure"),
                            "started-failure",
                            (listener, token) -> {
                                entered.countDown();
                                if (!release.await(15, TimeUnit.SECONDS)) {
                                    throw new IOException("timeout");
                                }
                                return "ok";
                            },
                            result -> {
                                successCalls.incrementAndGet();
                                success.countDown();
                            },
                            message -> errorCalls.incrementAndGet(),
                            task -> {
                                taskRef.set(task);
                                task.addListener(notifications::incrementAndGet);
                                throw pageFailure;
                            })));

            assertSame(pageFailure, thrown.getCause());
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            DownloadTask task = taskRef.get();
            assertNotNull(task);
            assertTrue(task.isActive());
            assertEquals(DownloadTaskState.RUNNING, task.state());

            release.countDown();
            assertTrue(success.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals(DownloadTaskState.SUCCEEDED, task.state());
            assertEquals(1, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertEquals(1, notifications.get());
            assertEquals(0, services.activeManagedDownloadCount());
        } finally {
            release.countDown();
        }
    }

    @Test
    void queuedCancellationNotifiesListenersWithoutBusinessCallbacks() throws Exception {
        FrontendServices services = openServices();
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        AtomicInteger notifications = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicInteger workCalls = new AtomicInteger();
        try {
            services.runDownload("blocker", () -> {
                blockerEntered.countDown();
                if (!releaseBlocker.await(15, TimeUnit.SECONDS)) {
                    throw new IOException("timeout");
                }
                return null;
            }, null, null);
            assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

            DownloadTask task = onFxThread(() -> runner.startManaged(
                    services,
                    spec("queued-cancel"),
                    "queued-cancel",
                    (listener, token) -> {
                        workCalls.incrementAndGet();
                        return "unexpected";
                    },
                    result -> successCalls.incrementAndGet(),
                    message -> errorCalls.incrementAndGet(),
                    startedTask -> startedTask.addListener(notifications::incrementAndGet)));
            assertEquals(DownloadTaskState.QUEUED, task.state());

            assertTrue(onFxThread(task::cancel));
            assertEquals(DownloadTaskState.CANCELLED, task.state());
            assertEquals(1, notifications.get());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertEquals(0, workCalls.get());
            assertEquals(0, services.activeManagedDownloadCount());
        } finally {
            releaseBlocker.countDown();
        }
    }

    @Test
    void managedWorkFailureInvokesErrorCallbackOnceOnFxThread() throws Exception {
        FrontendServices services = openServices();
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        CountDownLatch error = new CountDownLatch(1);
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicInteger started = new AtomicInteger();
        AtomicBoolean errorOnFx = new AtomicBoolean();

        DownloadTask task = onFxThread(() -> runner.startManaged(
                services,
                spec("work-failure"),
                "work-failure",
                (listener, token) -> {
                    throw new IOException("download failed");
                },
                result -> successCalls.incrementAndGet(),
                message -> {
                    errorOnFx.set(Platform.isFxApplicationThread());
                    errorCalls.incrementAndGet();
                    error.countDown();
                },
                startedTask -> started.incrementAndGet()));

        assertTrue(error.await(5, TimeUnit.SECONDS));
        onFxThread(() -> null);
        assertEquals(1, started.get());
        assertEquals(0, successCalls.get());
        assertEquals(1, errorCalls.get());
        assertTrue(errorOnFx.get());
        assertEquals(DownloadTaskState.FAILED, task.state());
        assertFalse(task.snapshot().failureMessage().isBlank());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void managedTerminalListenerFailureDoesNotSuppressSuccessCallback() throws Exception {
        FrontendServices services = openServices();
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        CountDownLatch workerEntered = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        CountDownLatch success = new CountDownLatch(1);
        AtomicInteger remainingListeners = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        RuntimeException listenerFailure = new RuntimeException("listener failure");
        try (UncaughtCapture uncaught = new UncaughtCapture()) {
            DownloadTask task = onFxThread(() -> runner.startManaged(
                    services,
                    spec("listener-failure"),
                    "listener-failure",
                    (listener, token) -> {
                        workerEntered.countDown();
                        if (!releaseWorker.await(15, TimeUnit.SECONDS)) {
                            throw new IOException("timeout");
                        }
                        return "ok";
                    },
                    result -> {
                        successCalls.incrementAndGet();
                        success.countDown();
                    },
                    message -> errorCalls.incrementAndGet(),
                    startedTask -> {
                        startedTask.addListener(() -> {
                            throw listenerFailure;
                        });
                        startedTask.addListener(remainingListeners::incrementAndGet);
                    }));

            assertTrue(workerEntered.await(5, TimeUnit.SECONDS));
            releaseWorker.countDown();
            assertTrue(success.await(5, TimeUnit.SECONDS));
            assertTrue(uncaught.await(5, TimeUnit.SECONDS),
                    "listener failure was not reported");
            onFxThread(() -> null);
            assertEquals(DownloadTaskState.SUCCEEDED, task.state());
            assertEquals(1, remainingListeners.get());
            assertEquals(1, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertSame(listenerFailure, uncaught.failure());
            assertEquals(0, services.activeManagedDownloadCount());
        } finally {
            releaseWorker.countDown();
        }
    }

    @Test
    void managedSuccessCallbackFailureDoesNotRewriteSuccessfulState() throws Exception {
        FrontendServices services = openServices();
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        CountDownLatch callback = new CountDownLatch(1);
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        IllegalStateException callbackFailure = new IllegalStateException("callback failed");
        try (UncaughtCapture uncaught = new UncaughtCapture()) {
            DownloadTask task = onFxThread(() -> runner.startManaged(
                    services,
                    spec("callback-failure"),
                    "callback-failure",
                    (listener, token) -> "ok",
                    result -> {
                        successCalls.incrementAndGet();
                        callback.countDown();
                        throw callbackFailure;
                    },
                    message -> errorCalls.incrementAndGet(),
                    startedTask -> {
                    }));

            assertTrue(callback.await(5, TimeUnit.SECONDS));
            assertTrue(uncaught.await(5, TimeUnit.SECONDS),
                    "callback failure was not reported");
            onFxThread(() -> null);
            assertEquals(DownloadTaskState.SUCCEEDED, task.state());
            assertEquals(1, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertEquals(0, services.activeManagedDownloadCount());
            assertSame(callbackFailure, uncaught.failure());
        }
    }

    @Test
    void submissionAfterShutdownCancelsWithoutStartedCallback() throws Exception {
        FrontendServices services = openServices();
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        AtomicInteger started = new AtomicInteger();
        AtomicInteger workCalls = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        services.shutdownManagedDownloads();

        DownloadTask task = onFxThread(() -> runner.startManaged(
                services,
                spec("after-shutdown"),
                "after-shutdown",
                (listener, token) -> {
                    workCalls.incrementAndGet();
                    return "unexpected";
                },
                result -> successCalls.incrementAndGet(),
                message -> errorCalls.incrementAndGet(),
                startedTask -> started.incrementAndGet()));

        assertEquals(DownloadTaskState.CANCELLED, task.state());
        assertEquals(0, started.get());
        assertEquals(0, workCalls.get());
        assertEquals(0, successCalls.get());
        assertEquals(0, errorCalls.get());
        assertTrue(tasks.tasks().contains(task));
        assertEquals(0, services.activeManagedDownloadCount());
    }

    private FrontendServices openServices() {
        FrontendServices services = new FrontendServices(backend);
        openedServices.add(services);
        return services;
    }

    private static DownloadTaskRunner.Spec spec(String subject) {
        return new DownloadTaskRunner.Spec(
                "download.progress.title", new Object[]{subject}, subject);
    }

    private static final class UncaughtCapture implements AutoCloseable {
        private final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        private final CountDownLatch reported = new CountDownLatch(1);
        private final AtomicReference<Throwable> failure = new AtomicReference<>();

        private UncaughtCapture() {
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
                failure.compareAndSet(null, error);
                reported.countDown();
            });
        }

        private boolean await(long timeout, TimeUnit unit) throws InterruptedException {
            return reported.await(timeout, unit);
        }

        private Throwable failure() {
            return failure.get();
        }

        @Override
        public void close() {
            Thread.setDefaultUncaughtExceptionHandler(previous);
        }
    }
}
