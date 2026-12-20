package org.chs.camlauncher.front.model;

import javafx.application.Platform;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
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
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManagedDownloadExecutionTest {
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
    void legacyRunDownloadAndManagedDownloadShareSingleWorkerQueue() throws Exception {
        FrontendServices services = openServices();
        CountDownLatch legacyEntered = new CountDownLatch(1);
        CountDownLatch releaseLegacy = new CountDownLatch(1);
        CountDownLatch managedEntered = new CountDownLatch(1);
        CountDownLatch terminal = new CountDownLatch(1);
        AtomicInteger managedRuns = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        try {
            services.runDownload("legacy-blocker", () -> {
                legacyEntered.countDown();
                if (!releaseLegacy.await(15, TimeUnit.SECONDS)) {
                    throw new IOException("timed out waiting to release legacy download");
                }
                return null;
            }, null, null);
            assertTrue(legacyEntered.await(5, TimeUnit.SECONDS));

            DownloadTask.Managed managed = managed("managed-queued");
            DownloadTask task = managed.task();
            task.addListener(notifications::incrementAndGet);
            task.addListener(terminal::countDown);
            FrontendServices.Submission submission = services.submitDownloadTask(
                    "managed-queued", managed.control(),
                    () -> {
                        managedRuns.incrementAndGet();
                        managedEntered.countDown();
                        return "unexpected";
                    }, value -> {
                    }, message -> {
                    });

            assertEquals(FrontendServices.Submission.ACCEPTED, submission);
            assertEquals(DownloadTaskState.QUEUED, task.state());
            assertTrue(task.isQueued());
            assertTrue(task.isActive());
            assertFalse(task.isRunning());
            assertEquals(1, managedEntered.getCount());
            assertEquals(0, managedRuns.get());

            assertTrue(task.cancel());
            assertEquals(DownloadTaskState.CANCELLED, task.state());
            assertEquals(0, services.activeManagedDownloadCount());
            releaseLegacy.countDown();
            assertTrue(terminal.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals(1, managedEntered.getCount());
            assertEquals(0, managedRuns.get());
            assertEquals(1, notifications.get());
        } finally {
            releaseLegacy.countDown();
        }
    }

    @Test
    void managedRunningTaskBlocksLegacyRunDownloadOnSameQueue() throws Exception {
        FrontendServices services = openServices();
        CountDownLatch managedEntered = new CountDownLatch(1);
        CountDownLatch releaseManaged = new CountDownLatch(1);
        CountDownLatch legacyEntered = new CountDownLatch(1);
        CountDownLatch legacyDone = new CountDownLatch(1);
        CountDownLatch managedDone = new CountDownLatch(1);
        try {
            DownloadTask.Managed managed = managed("managed-blocker");
            services.submitDownloadTask("managed-blocker", managed.control(), () -> {
                managedEntered.countDown();
                if (!releaseManaged.await(15, TimeUnit.SECONDS)) {
                    throw new IOException("timed out waiting to release managed download");
                }
                return "ok";
            }, value -> managedDone.countDown(), message -> managedDone.countDown());
            assertTrue(managedEntered.await(5, TimeUnit.SECONDS));

            services.runDownload("legacy-waiter", () -> {
                legacyEntered.countDown();
                return null;
            }, ignored -> legacyDone.countDown(), message -> legacyDone.countDown());

            assertEquals(1, legacyEntered.getCount());
            assertEquals(1, legacyDone.getCount());
            releaseManaged.countDown();
            assertTrue(legacyEntered.await(5, TimeUnit.SECONDS));
            assertTrue(legacyDone.await(5, TimeUnit.SECONDS));
            assertTrue(managedDone.await(5, TimeUnit.SECONDS));
            assertEquals(DownloadTaskState.SUCCEEDED, managed.task().state());
        } finally {
            releaseManaged.countDown();
        }
    }

    @Test
    void cancellationKeepsCancellingUntilSupplierExitsAndNextTaskIsClean() throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed first = managed("first");
        DownloadTask firstTask = first.task();
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch firstInterrupted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch firstTerminal = new CountDownLatch(1);
        CountDownLatch secondEntered = new CountDownLatch(1);
        CountDownLatch secondDone = new CountDownLatch(1);
        AtomicInteger firstNotifications = new AtomicInteger();
        AtomicInteger interruptCount = new AtomicInteger();
        AtomicBoolean secondInterrupted = new AtomicBoolean();
        firstTask.addListener(() -> {
            firstNotifications.incrementAndGet();
            firstTerminal.countDown();
        });

        try {
            services.submitDownloadTask("first", first.control(), () -> {
                firstEntered.countDown();
                try {
                    new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                    return "unexpected";
                } catch (InterruptedException interrupted) {
                    interruptCount.incrementAndGet();
                    firstInterrupted.countDown();
                    if (!releaseFirst.await(30, TimeUnit.SECONDS)) {
                        throw interrupted;
                    }
                    throw interrupted;
                }
            }, value -> {
            }, message -> {
            });
            assertTrue(firstEntered.await(5, TimeUnit.SECONDS));
            assertTrue(firstTask.cancel());
            assertEquals(DownloadTaskState.CANCELLING, firstTask.state());
            assertTrue(firstInterrupted.await(5, TimeUnit.SECONDS));
            assertEquals(DownloadTaskState.CANCELLING, firstTask.state());
            assertEquals(0, firstNotifications.get());

            DownloadTask.Managed second = managed("second");
            services.submitDownloadTask("second", second.control(), () -> {
                secondInterrupted.set(Thread.currentThread().isInterrupted());
                secondEntered.countDown();
                return "ok";
            }, value -> secondDone.countDown(), message -> secondDone.countDown());
            assertEquals(1, secondEntered.getCount());
            assertEquals(0, firstNotifications.get());

            releaseFirst.countDown();
            assertTrue(firstTerminal.await(5, TimeUnit.SECONDS));
            assertEquals(DownloadTaskState.CANCELLED, firstTask.state());
            assertEquals(1, firstNotifications.get());
            assertTrue(secondEntered.await(5, TimeUnit.SECONDS));
            assertTrue(secondDone.await(5, TimeUnit.SECONDS));
            assertFalse(secondInterrupted.get());
            assertEquals(DownloadTaskState.SUCCEEDED, second.task().state());
            onFxThread(() -> null);
            assertEquals(0, services.activeManagedDownloadCount());
            assertEquals(1, interruptCount.get());
        } finally {
            releaseFirst.countDown();
        }
    }

    @Test
    void cancelledTaskThatReturnsNormallyStillSucceeds() throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed managed = managed("cancel-then-success");
        DownloadTask task = managed.task();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch success = new CountDownLatch(1);
        CountDownLatch terminal = new CountDownLatch(1);
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        task.addListener(notifications::incrementAndGet);
        task.addListener(terminal::countDown);

        try {
            services.submitDownloadTask("cancel-then-success", managed.control(), () -> {
                entered.countDown();
                boolean interruptedOnce = false;
                try {
                    new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                } catch (InterruptedException error) {
                    interruptedOnce = true;
                    interrupted.countDown();
                }
                try {
                    if (!release.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("release timeout");
                    }
                } catch (InterruptedException error) {
                    interruptedOnce = true;
                }
                if (!interruptedOnce) {
                    throw new IllegalStateException("supplier was not interrupted");
                }
                return "result";
            }, value -> {
                successCalls.incrementAndGet();
                success.countDown();
            }, message -> errorCalls.incrementAndGet());
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(task.cancel());
            assertTrue(interrupted.await(5, TimeUnit.SECONDS));
            assertEquals(DownloadTaskState.CANCELLING, task.state());

            release.countDown();
            assertTrue(success.await(5, TimeUnit.SECONDS));
            assertTrue(terminal.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals(DownloadTaskState.SUCCEEDED, task.state());
            assertTrue(task.isCancellationRequested());
            assertEquals(1, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertEquals(1, notifications.get());
            assertEquals(0, services.activeManagedDownloadCount());
        } finally {
            release.countDown();
        }
    }

    @Test
    void cancelledTaskWithIndependentIoFailureEndsFailed() throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed managed = managed("cancel-then-io-failure");
        DownloadTask task = managed.task();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch error = new CountDownLatch(1);
        CountDownLatch terminal = new CountDownLatch(1);
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        task.addListener(notifications::incrementAndGet);
        task.addListener(terminal::countDown);

        try {
            services.submitDownloadTask("cancel-then-io-failure", managed.control(), () -> {
                entered.countDown();
                try {
                    new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    // Independent I/O failure follows after the backend leaves.
                }
                try {
                    if (!release.await(30, TimeUnit.SECONDS)) {
                        throw new IOException("release timeout");
                    }
                } catch (InterruptedException ignored) {
                }
                throw new IOException("independent io failure");
            }, value -> successCalls.incrementAndGet(), message -> {
                errorCalls.incrementAndGet();
                error.countDown();
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(task.cancel());
            release.countDown();
            assertTrue(error.await(5, TimeUnit.SECONDS));
            assertTrue(terminal.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals(DownloadTaskState.FAILED, task.state());
            assertTrue(task.isCancellationRequested());
            assertEquals(0, successCalls.get());
            assertEquals(1, errorCalls.get());
            assertFalse(task.snapshot().failureMessage().isBlank());
            assertEquals(1, notifications.get());
            assertEquals(0, services.activeManagedDownloadCount());
        } finally {
            release.countDown();
        }
    }

    @Test
    void isolatedInterruptionEndsFailedWithoutCancellationRequest() throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed managed = managed("isolated-interrupt");
        DownloadTask task = managed.task();
        CountDownLatch error = new CountDownLatch(1);
        CountDownLatch terminal = new CountDownLatch(1);
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        task.addListener(notifications::incrementAndGet);
        task.addListener(terminal::countDown);

        services.submitDownloadTask("isolated-interrupt", managed.control(), () -> {
            Thread.currentThread().interrupt();
            throw new InterruptedException("unexpected interruption");
        }, value -> successCalls.incrementAndGet(), message -> error.countDown());

        assertTrue(error.await(5, TimeUnit.SECONDS));
        assertTrue(terminal.await(5, TimeUnit.SECONDS));
        onFxThread(() -> null);
        assertEquals(DownloadTaskState.FAILED, task.state());
        assertFalse(task.isCancellationRequested());
        assertEquals(0, successCalls.get());
        assertEquals(1, notifications.get());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void backendCancellationExceptionEndsCancelled() throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed managed = managed("backend-cancellation");
        DownloadTask task = managed.task();
        CountDownLatch terminal = new CountDownLatch(1);
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        task.addListener(terminal::countDown);

        services.submitDownloadTask("backend-cancellation", managed.control(), () -> {
            throw new CancellationException("backend cancelled");
        }, value -> successCalls.incrementAndGet(), message -> errorCalls.incrementAndGet());

        assertTrue(terminal.await(5, TimeUnit.SECONDS));
        onFxThread(() -> null);
        assertEquals(DownloadTaskState.CANCELLED, task.state());
        assertEquals(0, successCalls.get());
        assertEquals(0, errorCalls.get());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void workerErrorFinalizesTaskAndReachesUncaughtHandler() throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed managed = managed("worker-error");
        DownloadTask task = managed.task();
        CountDownLatch terminal = new CountDownLatch(1);
        CountDownLatch uncaught = new CountDownLatch(1);
        AtomicReference<Throwable> captured = new AtomicReference<>();
        AssertionError error = new AssertionError("fatal worker error");
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, failure) -> {
            captured.set(failure);
            uncaught.countDown();
        });
        try {
            task.addListener(terminal::countDown);
            services.submitDownloadTask("worker-error", managed.control(), () -> {
                throw error;
            }, value -> {
            }, message -> {
            });

            assertTrue(uncaught.await(5, TimeUnit.SECONDS));
            assertSame(error, captured.get());
            assertTrue(terminal.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals(DownloadTaskState.FAILED, task.state());
            assertEquals(0, services.activeManagedDownloadCount());
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous);
        }
    }

    @Test
    void workCompletesBeforeFxDeliveryNotifiesOnceOnFxThread() throws Exception {
        FrontendServices services = openServices();
        CountDownLatch fxBlocked = new CountDownLatch(1);
        CountDownLatch releaseFx = new CountDownLatch(1);
        AtomicBoolean listenerOnFx = new AtomicBoolean();
        AtomicBoolean callbackOnFx = new AtomicBoolean();
        AtomicInteger notifications = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        CountDownLatch success = new CountDownLatch(1);
        try {
            blockFxThread(fxBlocked, releaseFx);
            assertTrue(fxBlocked.await(5, TimeUnit.SECONDS));

            DownloadTask.Managed managed = managed("fast-work");
            DownloadTask task = managed.task();
            task.addListener(() -> {
                listenerOnFx.set(Platform.isFxApplicationThread());
                notifications.incrementAndGet();
            });
            services.submitDownloadTask("fast-work", managed.control(), () -> "value",
                    value -> {
                        callbackOnFx.set(Platform.isFxApplicationThread());
                        successCalls.incrementAndGet();
                        success.countDown();
                    }, message -> {
                    });
            CountDownLatch sentinel = new CountDownLatch(1);
            services.runDownload("sentinel", () -> {
                sentinel.countDown();
                return null;
            }, null, null);
            assertTrue(sentinel.await(5, TimeUnit.SECONDS));

            assertEquals(DownloadTaskState.SUCCEEDED, task.state());
            assertEquals(0, services.activeManagedDownloadCount());
            assertEquals(0, successCalls.get());
            assertEquals(0, notifications.get());

            releaseFx.countDown();
            assertTrue(success.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals(1, successCalls.get());
            assertEquals(1, notifications.get());
            assertTrue(listenerOnFx.get());
            assertTrue(callbackOnFx.get());
            assertFalse(task.cancel());
            assertEquals(1, notifications.get());
        } finally {
            releaseFx.countDown();
        }
    }

    @Test
    void shutdownBeforePendingFxDeliverySuppressesUiButKeepsTerminalState() throws Exception {
        FrontendServices services = openServices();
        CountDownLatch fxBlocked = new CountDownLatch(1);
        CountDownLatch releaseFx = new CountDownLatch(1);
        AtomicInteger notifications = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        try {
            blockFxThread(fxBlocked, releaseFx);
            assertTrue(fxBlocked.await(5, TimeUnit.SECONDS));

            DownloadTask.Managed managed = managed("shutdown-pending-delivery");
            DownloadTask task = managed.task();
            task.addListener(notifications::incrementAndGet);
            services.submitDownloadTask("shutdown-pending-delivery", managed.control(),
                    () -> "value", value -> successCalls.incrementAndGet(), message -> {
                    });
            CountDownLatch sentinel = new CountDownLatch(1);
            services.runDownload("sentinel", () -> {
                sentinel.countDown();
                return null;
            }, null, null);
            assertTrue(sentinel.await(5, TimeUnit.SECONDS));
            assertEquals(DownloadTaskState.SUCCEEDED, task.state());
            assertEquals(0, services.activeManagedDownloadCount());

            services.shutdownManagedDownloads();
            releaseFx.countDown();
            onFxThread(() -> null);
            assertEquals(0, successCalls.get());
            assertEquals(0, notifications.get());
            assertEquals(DownloadTaskState.SUCCEEDED, task.state());
            assertEquals(0, services.activeManagedDownloadCount());
        } finally {
            releaseFx.countDown();
        }
    }

    @Test
    void queuedCancellationBeforeBindingDoesNotLeakRegistration() throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed managed = managed("cancelled-before-binding");
        DownloadTask task = managed.task();
        AtomicInteger notifications = new AtomicInteger();
        AtomicInteger workCalls = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        task.addListener(notifications::incrementAndGet);

        assertTrue(task.cancel());
        assertEquals(DownloadTaskState.CANCELLED, task.state());
        assertEquals(0, notifications.get());

        FrontendServices.Submission submission = onFxThread(() -> services.submitDownloadTask(
                "cancelled-before-binding", managed.control(),
                () -> {
                    workCalls.incrementAndGet();
                    return "unexpected";
                }, value -> successCalls.incrementAndGet(),
                message -> errorCalls.incrementAndGet()));

        assertEquals(FrontendServices.Submission.ALREADY_CANCELLED, submission);
        assertEquals(0, workCalls.get());
        assertEquals(0, successCalls.get());
        assertEquals(0, errorCalls.get());
        assertEquals(1, notifications.get());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void unexpectedExecutorRejectionFailsQueuedTask() throws Exception {
        ExecutorService rejectedExecutor = Executors.newSingleThreadExecutor();
        rejectedExecutor.shutdownNow();
        FrontendServices services = openServices(rejectedExecutor);
        DownloadTask.Managed managed = managed("executor-rejected");
        DownloadTask task = managed.task();
        AtomicInteger notifications = new AtomicInteger();
        AtomicInteger workCalls = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicReference<String> errorMessage = new AtomicReference<>();
        task.addListener(notifications::incrementAndGet);

        FrontendServices.Submission submission = onFxThread(() -> services.submitDownloadTask(
                "executor-rejected", managed.control(),
                () -> {
                    workCalls.incrementAndGet();
                    return "unexpected";
                }, value -> successCalls.incrementAndGet(), message -> {
                    errorCalls.incrementAndGet();
                    errorMessage.set(message);
                }));

        assertEquals(FrontendServices.Submission.REJECTED, submission);
        assertEquals(DownloadTaskState.FAILED, task.state());
        assertTrue(task.snapshot().failed());
        assertEquals(0, workCalls.get());
        assertEquals(0, successCalls.get());
        assertEquals(1, errorCalls.get());
        assertNotNull(errorMessage.get());
        assertFalse(errorMessage.get().isBlank());
        assertEquals(1, notifications.get());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void synchronousSubmissionFailureMarksFailedCleansUpAndPropagates() throws Exception {
        IllegalStateException failure = new IllegalStateException("synchronous submit failure");
        ExecutorService failingExecutor = new AbstractExecutorService() {
            @Override
            public void shutdown() {
            }

            @Override
            public List<Runnable> shutdownNow() {
                return List.of();
            }

            @Override
            public boolean isShutdown() {
                return false;
            }

            @Override
            public boolean isTerminated() {
                return false;
            }

            @Override
            public boolean awaitTermination(long timeout, TimeUnit unit) {
                return true;
            }

            @Override
            public void execute(Runnable command) {
                throw failure;
            }
        };
        FrontendServices services = openServices(failingExecutor);
        DownloadTask.Managed managed = managed("sync-submit-failure");
        DownloadTask task = managed.task();
        AtomicInteger notifications = new AtomicInteger();
        CountDownLatch terminal = new CountDownLatch(1);
        AtomicInteger workCalls = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        task.addListener(notifications::incrementAndGet);
        task.addListener(terminal::countDown);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> services.submitDownloadTask("sync-submit-failure", managed.control(),
                        () -> {
                            workCalls.incrementAndGet();
                            return "unexpected";
                        }, value -> successCalls.incrementAndGet(),
                        message -> errorCalls.incrementAndGet()));

        assertSame(failure, thrown);
        assertEquals(DownloadTaskState.FAILED, task.state());
        assertEquals(0, workCalls.get());
        assertEquals(0, successCalls.get());
        assertEquals(0, errorCalls.get());
        assertEquals(0, services.activeManagedDownloadCount());
        assertTrue(terminal.await(5, TimeUnit.SECONDS));
        assertEquals(1, notifications.get());
    }

    @Test
    void registrationFailureMarksTaskFailedCleansUpAndPropagates() throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed managed = managed("register-failure");
        DownloadTask task = managed.task();
        IllegalStateException failure = new IllegalStateException("register failed");
        AtomicInteger notifications = new AtomicInteger();
        CountDownLatch terminal = new CountDownLatch(1);
        AtomicInteger workCalls = new AtomicInteger();
        task.addListener(notifications::incrementAndGet);
        task.addListener(terminal::countDown);

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () ->
                services.startManagedDownload(
                        managed,
                        "register-failure",
                        () -> {
                            workCalls.incrementAndGet();
                            return "unexpected";
                        },
                        value -> {
                        },
                        message -> {
                        },
                        null,
                        registered -> {
                            throw failure;
                        }));

        assertSame(failure, thrown);
        assertTrue(terminal.await(5, TimeUnit.SECONDS));
        assertEquals(DownloadTaskState.FAILED, task.state());
        assertEquals(0, workCalls.get());
        assertEquals(1, notifications.get());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void shutdownCancelsRunningAndQueuedTasksWithoutWaitingForWorkerExit() throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed running = managed("shutdown-running");
        DownloadTask runningTask = running.task();
        CountDownLatch runningEntered = new CountDownLatch(1);
        CountDownLatch runningInterrupted = new CountDownLatch(1);
        CountDownLatch releaseRunning = new CountDownLatch(1);
        services.submitDownloadTask("shutdown-running", running.control(), () -> {
            runningEntered.countDown();
            try {
                new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                return "unexpected";
            } catch (InterruptedException interrupted) {
                runningInterrupted.countDown();
                if (!releaseRunning.await(30, TimeUnit.SECONDS)) {
                    throw interrupted;
                }
                throw interrupted;
            }
        }, value -> {
        }, message -> {
        });
        assertTrue(runningEntered.await(5, TimeUnit.SECONDS));

        DownloadTask.Managed queued = managed("shutdown-queued");
        AtomicInteger queuedRuns = new AtomicInteger();
        services.submitDownloadTask("shutdown-queued", queued.control(), () -> {
            queuedRuns.incrementAndGet();
            return "unexpected";
        }, value -> {
        }, message -> {
        });
        assertEquals(DownloadTaskState.QUEUED, queued.task().state());

        try {
            services.shutdownManagedDownloads();
            assertTrue(runningInterrupted.await(5, TimeUnit.SECONDS));
            assertEquals(DownloadTaskState.CANCELLED, queued.task().state());
            assertEquals(DownloadTaskState.CANCELLING, runningTask.state());
            assertEquals(1, services.activeManagedDownloadCount());
            assertEquals(0, queuedRuns.get());

            CountDownLatch sentinel = new CountDownLatch(1);
            services.runDownload("sentinel", () -> {
                sentinel.countDown();
                return null;
            }, null, null);
            releaseRunning.countDown();
            assertTrue(sentinel.await(5, TimeUnit.SECONDS));
            assertEquals(DownloadTaskState.CANCELLED, runningTask.state());
            assertEquals(0, services.activeManagedDownloadCount());
        } finally {
            releaseRunning.countDown();
        }
    }

    @Test
    void shutdownAndPublicCancellationSendOneEffectiveSignal() throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed managed = managed("shutdown-race");
        DownloadTask task = managed.task();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Object monitor = new Object();
        AtomicBoolean released = new AtomicBoolean();
        AtomicInteger interruptCount = new AtomicInteger();
        AtomicReference<Boolean> publicCancel = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();

        services.submitDownloadTask("shutdown-race", managed.control(), () -> {
            entered.countDown();
            synchronized (monitor) {
                while (!released.get()) {
                    try {
                        monitor.wait();
                    } catch (InterruptedException error) {
                        if (interruptCount.incrementAndGet() == 1) {
                            interrupted.countDown();
                        }
                    }
                }
            }
            if (interruptCount.get() > 0) {
                throw new InterruptedException("cancelled");
            }
            return "ok";
        }, value -> {
        }, message -> {
        });
        assertTrue(entered.await(5, TimeUnit.SECONDS));

        CyclicBarrier barrier = new CyclicBarrier(2);
        Thread publicCanceller = new Thread(() -> {
            try {
                barrier.await(5, TimeUnit.SECONDS);
                publicCancel.set(task.cancel());
            } catch (Throwable error) {
                failure.compareAndSet(null, error);
            }
        }, "managed-public-cancel");
        Thread shutdownCanceller = new Thread(() -> {
            try {
                barrier.await(5, TimeUnit.SECONDS);
                services.shutdownManagedDownloads();
            } catch (Throwable error) {
                failure.compareAndSet(null, error);
            }
        }, "managed-shutdown-cancel");
        try {
            publicCanceller.start();
            shutdownCanceller.start();
            publicCanceller.join(5_000);
            shutdownCanceller.join(5_000);
            assertFalse(publicCanceller.isAlive());
            assertFalse(shutdownCanceller.isAlive());
            assertNull(failure.get());
            assertNotNull(publicCancel.get());
            assertTrue(interrupted.await(5, TimeUnit.SECONDS));
            assertEquals(DownloadTaskState.CANCELLING, task.state());

            CountDownLatch sentinel = new CountDownLatch(1);
            AtomicBoolean sentinelInterrupted = new AtomicBoolean();
            services.runDownload("post-cancel-sentinel", () -> {
                sentinelInterrupted.set(Thread.currentThread().isInterrupted());
                sentinel.countDown();
                return null;
            }, null, null);
            synchronized (monitor) {
                released.set(true);
                monitor.notifyAll();
            }
            assertTrue(sentinel.await(5, TimeUnit.SECONDS));
            assertEquals(DownloadTaskState.CANCELLED, task.state());
            assertEquals(1, interruptCount.get());
            assertFalse(sentinelInterrupted.get());
            assertEquals(0, services.activeManagedDownloadCount());
        } finally {
            synchronized (monitor) {
                released.set(true);
                monitor.notifyAll();
            }
            publicCanceller.interrupt();
            shutdownCanceller.interrupt();
            publicCanceller.join(5_000);
            shutdownCanceller.join(5_000);
        }
    }

    @Test
    void shutdownRacingSubmissionCancelsWithoutLeakingRegistration() throws Exception {
        BlockingExecutor executor = new BlockingExecutor();
        FrontendServices services = openServices(executor);
        DownloadTask.Managed managed = managed("shutdown-race-submit");
        DownloadTask task = managed.task();
        AtomicInteger registered = new AtomicInteger();
        AtomicInteger started = new AtomicInteger();
        AtomicInteger workCalls = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<DownloadTask> returned = new AtomicReference<>();

        Thread submitThread = new Thread(() -> {
            try {
                returned.set(services.startManagedDownload(
                        managed,
                        "shutdown-race-submit",
                        () -> {
                            workCalls.incrementAndGet();
                            return "unexpected";
                        },
                        value -> {
                        },
                        message -> {
                        },
                        startedTask -> started.incrementAndGet(),
                        registeredTask -> registered.incrementAndGet()));
            } catch (Throwable error) {
                failure.set(error);
            }
        }, "managed-submit-race");

        submitThread.start();
        assertTrue(executor.entered.await(5, TimeUnit.SECONDS));
        services.shutdown();
        submitThread.join(5_000);
        assertFalse(submitThread.isAlive());
        assertNull(failure.get());
        assertSame(task, returned.get());
        assertEquals(DownloadTaskState.CANCELLED, task.state());
        assertEquals(1, registered.get());
        assertEquals(0, started.get());
        assertEquals(0, workCalls.get());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void publicQueuedCancellationListenerFailurePropagatesWithoutRewritingState() throws Exception {
        FrontendServices services = openServices();
        CountDownLatch legacyEntered = new CountDownLatch(1);
        CountDownLatch releaseLegacy = new CountDownLatch(1);
        try {
            services.runDownload("legacy-blocker", () -> {
                legacyEntered.countDown();
                if (!releaseLegacy.await(15, TimeUnit.SECONDS)) {
                    throw new IOException("timeout");
                }
                return null;
            }, null, null);
            assertTrue(legacyEntered.await(5, TimeUnit.SECONDS));

            DownloadTask.Managed managed = managed("throwing-listener");
            DownloadTask task = managed.task();
            AtomicInteger remaining = new AtomicInteger();
            IllegalStateException listenerFailure = new IllegalStateException("listener failure");
            task.addListener(() -> {
                throw listenerFailure;
            });
            task.addListener(remaining::incrementAndGet);
            services.submitDownloadTask("throwing-listener", managed.control(),
                    () -> "unexpected", value -> {
                    }, message -> {
                    });

            AssertionError thrown = assertThrows(AssertionError.class,
                    () -> onFxThread(() -> task.cancel()));
            assertSame(listenerFailure, thrown.getCause());
            assertEquals(DownloadTaskState.CANCELLED, task.state());
            assertEquals(1, remaining.get());
            assertEquals(0, services.activeManagedDownloadCount());
        } finally {
            releaseLegacy.countDown();
        }
    }

    private FrontendServices openServices() {
        FrontendServices services = new FrontendServices(backend);
        openedServices.add(services);
        return services;
    }

    private FrontendServices openServices(ExecutorService downloadExecutor) {
        FrontendServices services = new FrontendServices(backend, downloadExecutor);
        openedServices.add(services);
        return services;
    }

    private static DownloadTask.Managed managed(String subject) {
        return DownloadTask.createManaged(
                "download.progress.title", new Object[]{subject}, subject);
    }

    private static void blockFxThread(CountDownLatch blocked, CountDownLatch release) {
        Platform.runLater(() -> {
            blocked.countDown();
            try {
                if (!release.await(30, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("timed out waiting to release JavaFX thread");
                }
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private static final class BlockingExecutor extends AbstractExecutorService {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicBoolean shutdown = new AtomicBoolean();

        @Override
        public void shutdown() {
            shutdownNow();
        }

        @Override
        public List<Runnable> shutdownNow() {
            shutdown.set(true);
            release.countDown();
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return shutdown.get();
        }

        @Override
        public boolean isTerminated() {
            return shutdown.get();
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return true;
        }

        @Override
        public void execute(Runnable command) {
            if (shutdown.get()) {
                throw new RejectedExecutionException("shutdown");
            }
            entered.countDown();
            try {
                if (!release.await(30, TimeUnit.SECONDS)) {
                    throw new RejectedExecutionException("timeout");
                }
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new RejectedExecutionException("interrupted");
            }
            if (shutdown.get()) {
                throw new RejectedExecutionException("shutdown");
            }
            Thread worker = new Thread(command, "managed-blocking-executor-worker");
            worker.setDaemon(true);
            worker.start();
        }
    }
}
