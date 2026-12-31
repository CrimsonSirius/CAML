package org.chs.camlauncher.front.viewmodel.download;

import javafx.collections.ListChangeListener;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.text.ErrorText;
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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadTaskRunnerTest {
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
    void successCompletesTaskAndRunsTerminalListenerBeforeSuccessCallback() throws Exception {
        FrontendServices services = openServices();
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        List<String> events = new CopyOnWriteArrayList<>();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicReference<DownloadTask> taskRef = new AtomicReference<>();
        AtomicReference<DownloadTaskState> listenerState = new AtomicReference<>();
        AtomicReference<DownloadTaskState> callbackState = new AtomicReference<>();
        CountDownLatch success = new CountDownLatch(1);
        try (WorkerGate gate = new WorkerGate()) {
            DownloadTask task = onFxThread(() -> runner.startManaged(
                    services,
                    spec("success"),
                    "success",
                    (listener, token) -> {
                        gate.enter();
                        return "result";
                    },
                    result -> {
                        callbackState.set(taskRef.get().state());
                        successCalls.incrementAndGet();
                        events.add("success:" + result);
                        success.countDown();
                    },
                    message -> errorCalls.incrementAndGet(),
                    started -> {
                        taskRef.set(started);
                        events.add("started");
                        started.addListener(() -> {
                            listenerState.set(started.state());
                            events.add("listener");
                        });
                    }));
            gate.awaitEntered();
            assertFalse(task.isTerminal());
            gate.release();
            assertTrue(success.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);

            assertEquals(List.of("started", "listener", "success:result"), events);
            assertEquals(DownloadTaskState.SUCCEEDED, task.state());
            assertEquals(DownloadTaskState.SUCCEEDED, listenerState.get());
            assertEquals(DownloadTaskState.SUCCEEDED, callbackState.get());
            assertEquals(1, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertTrue(tasks.tasks().contains(task));
            assertEquals(0, services.activeManagedDownloadCount());
        }
    }

    @Test
    void failureMarksTaskFailedAndForwardsManagedMessage() throws Exception {
        FrontendServices services = openServices();
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        IOException workFailure = new IOException("a05 worker failure");
        List<String> events = new CopyOnWriteArrayList<>();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicReference<DownloadTask> taskRef = new AtomicReference<>();
        AtomicReference<DownloadTaskState> listenerState = new AtomicReference<>();
        AtomicReference<DownloadTaskState> errorState = new AtomicReference<>();
        AtomicReference<String> errorMessage = new AtomicReference<>();
        CountDownLatch error = new CountDownLatch(1);
        try (WorkerGate gate = new WorkerGate()) {
            DownloadTask task = onFxThread(() -> runner.startManaged(
                    services,
                    spec("failure"),
                    "failure",
                    (listener, token) -> {
                        gate.enter();
                        throw workFailure;
                    },
                    result -> successCalls.incrementAndGet(),
                    message -> {
                        errorState.set(taskRef.get().state());
                        errorMessage.set(message);
                        events.add("error:" + message);
                        errorCalls.incrementAndGet();
                        error.countDown();
                    },
                    started -> {
                        taskRef.set(started);
                        started.addListener(() -> {
                            listenerState.set(started.state());
                            events.add("listener");
                        });
                    }));
            gate.awaitEntered();
            gate.release();
            assertTrue(error.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);

            assertTrue(task.snapshot().failed());
            assertEquals(DownloadTaskState.FAILED, task.state());
            assertFalse(task.snapshot().failureMessage().isBlank());
            assertEquals(ErrorText.translate(workFailure), task.snapshot().failureMessage());
            assertEquals(task.snapshot().failureMessage(), errorMessage.get());
            assertEquals(DownloadTaskState.FAILED, listenerState.get());
            assertEquals(DownloadTaskState.FAILED, errorState.get());
            assertEquals(List.of("listener", "error:" + errorMessage.get()), events);
            assertEquals(0, successCalls.get());
            assertEquals(1, errorCalls.get());
            assertTrue(tasks.tasks().contains(task));
            assertEquals(0, services.activeManagedDownloadCount());
        }
    }

    @Test
    void registrationFailureMarksTaskFailedAndDoesNotStart() throws Exception {
        IllegalStateException failure = new IllegalStateException("register failed");
        RegistrationFailingServices services = new RegistrationFailingServices(backend, failure);
        openedServices.add(services);
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        AtomicInteger started = new AtomicInteger();
        AtomicInteger workCalls = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () ->
                runner.startManaged(
                        services,
                        spec("register-failure"),
                        "register-failure",
                        (listener, token) -> {
                            workCalls.incrementAndGet();
                            return "unexpected";
                        },
                        result -> successCalls.incrementAndGet(),
                        message -> errorCalls.incrementAndGet(),
                        task -> started.incrementAndGet()));

        assertSame(failure, thrown);
        onFxThread(() -> null);
        DownloadTask failedTask = services.capturedTask();
        assertNotNull(failedTask);
        assertEquals(DownloadTaskState.FAILED, failedTask.state());
        assertTrue(failedTask.snapshot().failed());
        assertEquals(0, started.get());
        assertEquals(0, workCalls.get());
        assertEquals(0, successCalls.get());
        assertEquals(0, errorCalls.get());
        assertEquals(1, services.terminalNotifications());
        assertEquals(0, services.activeManagedDownloadCount());
        onFxThread(() -> null);
        assertEquals(1, services.terminalNotifications());
    }

    @Test
    void startedCallbackFailureLeavesAcceptedTaskRunning() throws Exception {
        FrontendServices services = openServices();
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        AtomicReference<DownloadTask> taskRef = new AtomicReference<>();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        CountDownLatch success = new CountDownLatch(1);
        IllegalStateException pageFailure = new IllegalStateException("progress page failed");
        try (WorkerGate gate = new WorkerGate()) {
            AssertionError thrown = assertThrows(AssertionError.class, () -> onFxThread(() ->
                    runner.startManaged(
                            services,
                            spec("started-failure"),
                            "started-failure",
                            (listener, token) -> {
                                gate.enter();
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
            gate.awaitEntered();
            DownloadTask task = taskRef.get();
            assertNotNull(task);
            assertTrue(task.isActive());
            assertEquals(DownloadTaskState.RUNNING, task.state());
            assertFalse(task.snapshot().failed());
            assertTrue(tasks.tasks().contains(task));

            gate.release();
            assertTrue(success.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals(DownloadTaskState.SUCCEEDED, task.state());
            assertEquals(1, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertEquals(1, notifications.get());
            assertEquals(0, services.activeManagedDownloadCount());
        }
    }

    @Test
    void registrationCancellationAndShutdownMapToManagedCancellation() throws Exception {
        FrontendServices registrationServices = openServices();
        DownloadTaskList registrationTasks = new DownloadTaskList();
        DownloadTaskRunner registrationRunner = new DownloadTaskRunner(registrationTasks);
        AtomicInteger registrationNotifications = new AtomicInteger();
        AtomicInteger registrationStarted = new AtomicInteger();
        AtomicInteger registrationWork = new AtomicInteger();
        AtomicInteger registrationSuccess = new AtomicInteger();
        AtomicInteger registrationError = new AtomicInteger();
        registrationTasks.tasks().addListener((ListChangeListener<DownloadTask>) change -> {
            while (change.next()) {
                if (!change.wasAdded()) {
                    continue;
                }
                for (DownloadTask added : change.getAddedSubList()) {
                    added.addListener(registrationNotifications::incrementAndGet);
                    assertTrue(added.cancel(), "登记监听器应能在提交前取消任务");
                }
            }
        });

        DownloadTask registrationCancelled = onFxThread(() -> registrationRunner.startManaged(
                registrationServices,
                spec("registration-cancel"),
                "registration-cancel",
                (listener, token) -> {
                    registrationWork.incrementAndGet();
                    return "unexpected";
                },
                result -> registrationSuccess.incrementAndGet(),
                message -> registrationError.incrementAndGet(),
                started -> registrationStarted.incrementAndGet()));

        assertEquals(DownloadTaskState.CANCELLED, registrationCancelled.state());
        assertTrue(registrationTasks.tasks().contains(registrationCancelled));
        assertEquals(1, registrationNotifications.get());
        assertEquals(0, registrationStarted.get());
        assertEquals(0, registrationWork.get());
        assertEquals(0, registrationSuccess.get());
        assertEquals(0, registrationError.get());
        assertEquals(0, registrationServices.activeManagedDownloadCount());

        FrontendServices shutdownServices = openServices();
        DownloadTaskList shutdownTasks = new DownloadTaskList();
        DownloadTaskRunner shutdownRunner = new DownloadTaskRunner(shutdownTasks);
        AtomicInteger shutdownStarted = new AtomicInteger();
        AtomicInteger shutdownWork = new AtomicInteger();
        AtomicInteger shutdownSuccess = new AtomicInteger();
        AtomicInteger shutdownError = new AtomicInteger();
        shutdownServices.shutdownManagedDownloads();

        DownloadTask shutdownCancelled = onFxThread(() -> shutdownRunner.startManaged(
                shutdownServices,
                spec("shutdown-cancel"),
                "shutdown-cancel",
                (listener, token) -> {
                    shutdownWork.incrementAndGet();
                    return "unexpected";
                },
                result -> shutdownSuccess.incrementAndGet(),
                message -> shutdownError.incrementAndGet(),
                started -> shutdownStarted.incrementAndGet()));

        assertEquals(DownloadTaskState.CANCELLED, shutdownCancelled.state());
        assertTrue(shutdownTasks.tasks().contains(shutdownCancelled));
        assertEquals(0, shutdownStarted.get());
        assertEquals(0, shutdownWork.get());
        assertEquals(0, shutdownSuccess.get());
        assertEquals(0, shutdownError.get());
        assertEquals(0, shutdownServices.activeManagedDownloadCount());
    }

    @Test
    void terminalListenerFailureDoesNotSuppressSuccessCallback() throws Exception {
        FrontendServices services = openServices();
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        RuntimeException listenerFailure = new RuntimeException("listener failed");
        AtomicInteger subsequentListeners = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        CountDownLatch success = new CountDownLatch(1);
        try (WorkerGate gate = new WorkerGate();
             UncaughtCapture uncaught = new UncaughtCapture()) {
            DownloadTask task = onFxThread(() -> runner.startManaged(
                    services,
                    spec("listener-success"),
                    "listener-success",
                    (listener, token) -> {
                        gate.enter();
                        return "ok";
                    },
                    result -> {
                        successCalls.incrementAndGet();
                        success.countDown();
                    },
                    message -> errorCalls.incrementAndGet(),
                    started -> {
                        started.addListener(() -> {
                            throw listenerFailure;
                        });
                        started.addListener(subsequentListeners::incrementAndGet);
                    }));
            gate.awaitEntered();
            gate.release();
            assertTrue(success.await(5, TimeUnit.SECONDS));
            assertTrue(uncaught.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);

            assertSame(listenerFailure, uncaught.failure());
            assertEquals(1, uncaught.count());
            assertEquals(1, subsequentListeners.get());
            assertEquals(1, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertEquals(DownloadTaskState.SUCCEEDED, task.state());
            assertEquals(0, services.activeManagedDownloadCount());
        }
    }

    @Test
    void terminalListenerFailureDoesNotSuppressErrorCallback() throws Exception {
        FrontendServices services = openServices();
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        RuntimeException listenerFailure = new RuntimeException("listener failed");
        IOException workFailure = new IOException("work failed");
        List<String> events = new CopyOnWriteArrayList<>();
        AtomicInteger subsequentListeners = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicReference<String> errorMessage = new AtomicReference<>();
        AtomicReference<DownloadTask> taskRef = new AtomicReference<>();
        AtomicReference<DownloadTaskState> listenerState = new AtomicReference<>();
        AtomicReference<DownloadTaskState> errorState = new AtomicReference<>();
        CountDownLatch error = new CountDownLatch(1);
        try (WorkerGate gate = new WorkerGate();
             UncaughtCapture uncaught = new UncaughtCapture()) {
            DownloadTask task = onFxThread(() -> runner.startManaged(
                    services,
                    spec("listener-error"),
                    "listener-error",
                    (listener, token) -> {
                        gate.enter();
                        throw workFailure;
                    },
                    result -> successCalls.incrementAndGet(),
                    message -> {
                        errorState.set(taskRef.get().state());
                        errorMessage.set(message);
                        events.add("error:" + message);
                        errorCalls.incrementAndGet();
                        error.countDown();
                    },
                    started -> {
                        taskRef.set(started);
                        started.addListener(() -> {
                            listenerState.set(started.state());
                            events.add("listener");
                            throw listenerFailure;
                        });
                        started.addListener(() -> {
                            events.add("subsequent");
                            subsequentListeners.incrementAndGet();
                        });
                    }));
            gate.awaitEntered();
            gate.release();
            assertTrue(error.await(5, TimeUnit.SECONDS));
            assertTrue(uncaught.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);

            assertSame(listenerFailure, uncaught.failure());
            assertEquals(1, uncaught.count());
            assertTrue(task.snapshot().failed());
            assertEquals(DownloadTaskState.FAILED, task.state());
            assertEquals(ErrorText.translate(workFailure), task.snapshot().failureMessage());
            assertEquals(task.snapshot().failureMessage(), errorMessage.get());
            assertEquals(DownloadTaskState.FAILED, listenerState.get());
            assertEquals(DownloadTaskState.FAILED, errorState.get());
            assertEquals(1, subsequentListeners.get());
            assertEquals(List.of("listener", "subsequent", "error:" + errorMessage.get()), events);
            assertEquals(0, successCalls.get());
            assertEquals(1, errorCalls.get());
            assertEquals(0, services.activeManagedDownloadCount());
        }
    }

    @Test
    void businessCallbackFailureDoesNotRewriteSuccessfulState() throws Exception {
        FrontendServices services = openServices();
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        IllegalStateException callbackFailure = new IllegalStateException("callback failed");
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        CountDownLatch callback = new CountDownLatch(1);
        try (WorkerGate gate = new WorkerGate();
             UncaughtCapture uncaught = new UncaughtCapture()) {
            DownloadTask task = onFxThread(() -> runner.startManaged(
                    services,
                    spec("callback-failure"),
                    "callback-failure",
                    (listener, token) -> {
                        gate.enter();
                        return "ok";
                    },
                    result -> {
                        successCalls.incrementAndGet();
                        callback.countDown();
                        throw callbackFailure;
                    },
                    message -> errorCalls.incrementAndGet(),
                    started -> {
                    }));
            gate.awaitEntered();
            gate.release();
            assertTrue(callback.await(5, TimeUnit.SECONDS));
            assertTrue(uncaught.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);

            assertSame(callbackFailure, uncaught.failure());
            assertEquals(1, uncaught.count());
            assertEquals(DownloadTaskState.SUCCEEDED, task.state());
            assertFalse(task.snapshot().failed());
            assertEquals(1, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertEquals(0, services.activeManagedDownloadCount());
        }
    }

    @Test
    void listenerAndBusinessFailuresPreserveBothExceptions() throws Exception {
        FrontendServices services = openServices();
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        RuntimeException listenerFailure = new RuntimeException("listener failed");
        IllegalArgumentException callbackFailure =
                new IllegalArgumentException("callback failed");
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        try (WorkerGate gate = new WorkerGate();
             UncaughtCapture uncaught = new UncaughtCapture()) {
            DownloadTask task = onFxThread(() -> runner.startManaged(
                    services,
                    spec("combined-failures"),
                    "combined-failures",
                    (listener, token) -> {
                        gate.enter();
                        return "ok";
                    },
                    result -> {
                        successCalls.incrementAndGet();
                        throw callbackFailure;
                    },
                    message -> errorCalls.incrementAndGet(),
                    started -> started.addListener(() -> {
                        throw listenerFailure;
                    })));
            gate.awaitEntered();
            gate.release();
            assertTrue(uncaught.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);

            assertSame(listenerFailure, uncaught.failure());
            assertEquals(1, uncaught.count());
            assertEquals(1, uncaught.failure().getSuppressed().length);
            assertSame(callbackFailure, uncaught.failure().getSuppressed()[0]);
            assertEquals(1, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertEquals(DownloadTaskState.SUCCEEDED, task.state());
            assertEquals(0, services.activeManagedDownloadCount());
        }

        FrontendServices sameServices = openServices();
        DownloadTaskList sameTasks = new DownloadTaskList();
        DownloadTaskRunner sameRunner = new DownloadTaskRunner(sameTasks);
        RuntimeException sharedFailure = new RuntimeException("shared failure");
        AtomicInteger listeners = new AtomicInteger();
        AtomicInteger sameSuccessCalls = new AtomicInteger();
        AtomicInteger sameErrorCalls = new AtomicInteger();
        try (WorkerGate gate = new WorkerGate();
             UncaughtCapture uncaught = new UncaughtCapture()) {
            DownloadTask task = onFxThread(() -> sameRunner.startManaged(
                    sameServices,
                    spec("same-failure"),
                    "same-failure",
                    (listener, token) -> {
                        gate.enter();
                        return "ok";
                    },
                    result -> {
                        sameSuccessCalls.incrementAndGet();
                        throw sharedFailure;
                    },
                    message -> sameErrorCalls.incrementAndGet(),
                    started -> started.addListener(() -> {
                        listeners.incrementAndGet();
                        throw sharedFailure;
                    })));
            gate.awaitEntered();
            gate.release();
            assertTrue(uncaught.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);

            assertSame(sharedFailure, uncaught.failure());
            assertEquals(0, uncaught.failure().getSuppressed().length);
            assertEquals(1, listeners.get());
            assertEquals(1, sameSuccessCalls.get());
            assertEquals(0, sameErrorCalls.get());
            assertEquals(DownloadTaskState.SUCCEEDED, task.state());
            assertEquals(0, sameServices.activeManagedDownloadCount());
        }
    }

    @Test
    void terminalListenerErrorStillRunsBusinessCallbackAndPropagates() throws Exception {
        FrontendServices services = openServices();
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        AssertionError listenerError = new AssertionError("listener failed");
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        try (WorkerGate gate = new WorkerGate();
             UncaughtCapture uncaught = new UncaughtCapture()) {
            DownloadTask task = onFxThread(() -> runner.startManaged(
                    services,
                    spec("listener-assertion"),
                    "listener-assertion",
                    (listener, token) -> {
                        gate.enter();
                        return "ok";
                    },
                    result -> successCalls.incrementAndGet(),
                    message -> errorCalls.incrementAndGet(),
                    started -> started.addListener(() -> {
                        throw listenerError;
                    })));
            gate.awaitEntered();
            gate.release();
            assertTrue(uncaught.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);

            assertSame(listenerError, uncaught.failure());
            assertEquals(1, uncaught.count());
            assertEquals(1, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertEquals(DownloadTaskState.SUCCEEDED, task.state());
            assertEquals(0, services.activeManagedDownloadCount());
        }

        FrontendServices mixedServices = openServices();
        DownloadTaskList mixedTasks = new DownloadTaskList();
        DownloadTaskRunner mixedRunner = new DownloadTaskRunner(mixedTasks);
        RuntimeException listenerFailure = new RuntimeException("listener runtime");
        AssertionError callbackError = new AssertionError("callback error");
        AtomicInteger mixedSuccessCalls = new AtomicInteger();
        AtomicInteger mixedErrorCalls = new AtomicInteger();
        try (WorkerGate gate = new WorkerGate();
             UncaughtCapture uncaught = new UncaughtCapture()) {
            DownloadTask task = onFxThread(() -> mixedRunner.startManaged(
                    mixedServices,
                    spec("mixed-errors"),
                    "mixed-errors",
                    (listener, token) -> {
                        gate.enter();
                        return "ok";
                    },
                    result -> {
                        mixedSuccessCalls.incrementAndGet();
                        throw callbackError;
                    },
                    message -> mixedErrorCalls.incrementAndGet(),
                    started -> started.addListener(() -> {
                        throw listenerFailure;
                    })));
            gate.awaitEntered();
            gate.release();
            assertTrue(uncaught.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);

            assertSame(callbackError, uncaught.failure());
            assertEquals(1, uncaught.failure().getSuppressed().length);
            assertSame(listenerFailure, uncaught.failure().getSuppressed()[0]);
            assertEquals(1, mixedSuccessCalls.get());
            assertEquals(0, mixedErrorCalls.get());
            assertEquals(DownloadTaskState.SUCCEEDED, task.state());
            assertEquals(0, mixedServices.activeManagedDownloadCount());
        }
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

    private static final class WorkerGate implements AutoCloseable {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        private void enter() throws IOException, InterruptedException {
            entered.countDown();
            if (!release.await(15, TimeUnit.SECONDS)) {
                throw new IOException("worker release timeout");
            }
        }

        private void awaitEntered() throws InterruptedException {
            assertTrue(entered.await(5, TimeUnit.SECONDS), "worker did not enter");
        }

        private void release() {
            release.countDown();
        }

        @Override
        public void close() {
            release.countDown();
        }
    }

    private static final class UncaughtCapture implements AutoCloseable {
        private final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        private final CountDownLatch reported = new CountDownLatch(1);
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private final AtomicInteger count = new AtomicInteger();

        private UncaughtCapture() {
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
                failure.compareAndSet(null, error);
                count.incrementAndGet();
                reported.countDown();
            });
        }

        private boolean await(long timeout, TimeUnit unit) throws InterruptedException {
            return reported.await(timeout, unit);
        }

        private Throwable failure() {
            return failure.get();
        }

        private int count() {
            return count.get();
        }

        @Override
        public void close() {
            Thread.setDefaultUncaughtExceptionHandler(previous);
        }
    }

    private static final class RegistrationFailingServices extends FrontendServices {
        private final RuntimeException failure;
        private final AtomicReference<DownloadTask> capturedTask = new AtomicReference<>();
        private final AtomicInteger terminalNotifications = new AtomicInteger();

        private RegistrationFailingServices(CAMLBackend backend, RuntimeException failure) {
            super(backend);
            this.failure = failure;
        }

        @Override
        public <T> DownloadTask startManagedDownload(
                DownloadTask.Managed managed, String operation, IoSupplier<T> supplier,
                Consumer<T> onSuccess, Consumer<String> onError,
                Consumer<DownloadTask> onStarted, Consumer<DownloadTask> register) {
            DownloadTask task = managed.task();
            capturedTask.set(task);
            task.addListener(terminalNotifications::incrementAndGet);
            return super.startManagedDownload(
                    managed, operation, supplier, onSuccess, onError, onStarted,
                    ignored -> {
                        throw failure;
                    });
        }

        private DownloadTask capturedTask() {
            return capturedTask.get();
        }

        private int terminalNotifications() {
            return terminalNotifications.get();
        }
    }
}
