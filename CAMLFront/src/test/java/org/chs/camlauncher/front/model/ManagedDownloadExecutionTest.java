package org.chs.camlauncher.front.model;

import javafx.application.Platform;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.instance.install.SharedLibraryTransaction;
import org.chs.camlauncher.backend.language.contract.LanguageDescriptor;
import org.chs.camlauncher.backend.language.contract.LanguageTextProvider;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.text.UiTextTestProviderScope;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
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
import java.util.function.Function;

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
    void startManagedDownloadDistinguishesSyncSubmissionFailureFromExecutorRejection()
            throws Exception {
        IllegalStateException syncFailure = new IllegalStateException("sync start failure");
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
                throw syncFailure;
            }
        };
        FrontendServices syncServices = openServices(failingExecutor);
        DownloadTask.Managed syncManaged = managed("sync-start-failure");
        DownloadTask syncTask = syncManaged.task();
        CountDownLatch syncTerminal = new CountDownLatch(1);
        AtomicInteger syncNotifications = new AtomicInteger();
        AtomicInteger syncStarted = new AtomicInteger();
        AtomicInteger syncWork = new AtomicInteger();
        AtomicInteger syncSuccess = new AtomicInteger();
        AtomicInteger syncError = new AtomicInteger();
        syncTask.addListener(() -> {
            syncNotifications.incrementAndGet();
            syncTerminal.countDown();
        });

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () ->
                syncServices.startManagedDownload(
                        syncManaged,
                        "sync-start-failure",
                        () -> {
                            syncWork.incrementAndGet();
                            return "unexpected";
                        },
                        value -> syncSuccess.incrementAndGet(),
                        message -> syncError.incrementAndGet(),
                        started -> syncStarted.incrementAndGet(),
                        registered -> {
                        }));

        assertSame(syncFailure, thrown);
        assertTrue(syncTerminal.await(5, TimeUnit.SECONDS));
        assertEquals(DownloadTaskState.FAILED, syncTask.state());
        assertEquals(0, syncStarted.get());
        assertEquals(0, syncWork.get());
        assertEquals(0, syncSuccess.get());
        assertEquals(0, syncError.get());
        assertEquals(1, syncNotifications.get());
        assertEquals(0, syncServices.activeManagedDownloadCount());

        ExecutorService rejectedExecutor = newTestDownloadExecutor();
        rejectedExecutor.shutdownNow();
        FrontendServices rejectedServices = openServices(rejectedExecutor);
        DownloadTask.Managed rejectedManaged = managed("executor-rejection-start");
        DownloadTask rejectedTask = rejectedManaged.task();
        CountDownLatch rejectedTerminal = new CountDownLatch(1);
        CountDownLatch rejectedError = new CountDownLatch(1);
        AtomicInteger rejectedStarted = new AtomicInteger();
        AtomicInteger rejectedWork = new AtomicInteger();
        AtomicInteger rejectedSuccess = new AtomicInteger();
        AtomicInteger rejectedErrors = new AtomicInteger();
        rejectedTask.addListener(rejectedTerminal::countDown);

        DownloadTask returned = rejectedServices.startManagedDownload(
                rejectedManaged,
                "executor-rejection-start",
                () -> {
                    rejectedWork.incrementAndGet();
                    return "unexpected";
                },
                value -> rejectedSuccess.incrementAndGet(),
                message -> {
                    rejectedErrors.incrementAndGet();
                    rejectedError.countDown();
                },
                started -> rejectedStarted.incrementAndGet(),
                registered -> {
                });

        assertSame(rejectedTask, returned);
        assertTrue(rejectedTerminal.await(5, TimeUnit.SECONDS));
        assertTrue(rejectedError.await(5, TimeUnit.SECONDS));
        assertEquals(DownloadTaskState.FAILED, rejectedTask.state());
        assertEquals(0, rejectedStarted.get());
        assertEquals(0, rejectedWork.get());
        assertEquals(0, rejectedSuccess.get());
        assertEquals(1, rejectedErrors.get());
        assertEquals(0, rejectedServices.activeManagedDownloadCount());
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

    @Test
    void fullShutdownDoesNotInterruptCancelledWorkerCleanupTwice() throws Exception {
        ExecutorService executor = newTestDownloadExecutor();
        FrontendServices services = openServices(executor);
        DownloadTask.Managed managed = managed("full-shutdown-cancelled-cleanup");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interruptedOnce = new CountDownLatch(1);
        CountDownLatch cleanupEntered = new CountDownLatch(1);
        CountDownLatch releaseCleanup = new CountDownLatch(1);
        AtomicInteger interruptCount = new AtomicInteger();
        AtomicInteger cleanupInterruptCount = new AtomicInteger();

        services.submitDownloadTask("full-shutdown-cancelled-cleanup", managed.control(), () -> {
            entered.countDown();
            InterruptedException interrupted = null;
            try {
                new CountDownLatch(1).await(30, TimeUnit.SECONDS);
            } catch (InterruptedException first) {
                interruptCount.incrementAndGet();
                interruptedOnce.countDown();
                interrupted = first;
            } finally {
                cleanupEntered.countDown();
                try {
                    if (!releaseCleanup.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("cleanup timed out");
                    }
                } catch (InterruptedException second) {
                    cleanupInterruptCount.incrementAndGet();
                }
            }
            if (interrupted != null) {
                throw interrupted;
            }
            return "unexpected";
        }, value -> { }, message -> { });
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        assertTrue(managed.task().cancel());
        assertTrue(interruptedOnce.await(5, TimeUnit.SECONDS));
        assertTrue(cleanupEntered.await(5, TimeUnit.SECONDS));
        try {
            services.shutdown();
            assertEquals(1, interruptCount.get());
            assertEquals(0, cleanupInterruptCount.get());
        } finally {
            releaseCleanup.countDown();
        }
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(1, interruptCount.get());
        assertEquals(0, cleanupInterruptCount.get());
        assertEquals(DownloadTaskState.CANCELLED, managed.task().state());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void fullShutdownDoesNotInterruptRunningCleanupTwice() throws Exception {
        ExecutorService executor = newTestDownloadExecutor();
        FrontendServices services = openServices(executor);
        DownloadTask.Managed managed = managed("full-shutdown-running-cleanup");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interruptedOnce = new CountDownLatch(1);
        CountDownLatch cleanupEntered = new CountDownLatch(1);
        CountDownLatch releaseCleanup = new CountDownLatch(1);
        AtomicInteger interruptCount = new AtomicInteger();
        AtomicInteger cleanupInterruptCount = new AtomicInteger();

        services.submitDownloadTask("full-shutdown-running-cleanup", managed.control(), () -> {
            entered.countDown();
            InterruptedException interrupted = null;
            try {
                new CountDownLatch(1).await(30, TimeUnit.SECONDS);
            } catch (InterruptedException first) {
                interruptCount.incrementAndGet();
                interruptedOnce.countDown();
                interrupted = first;
            } finally {
                cleanupEntered.countDown();
                try {
                    if (!releaseCleanup.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("cleanup timed out");
                    }
                } catch (InterruptedException second) {
                    cleanupInterruptCount.incrementAndGet();
                }
            }
            if (interrupted != null) {
                throw interrupted;
            }
            return "unexpected";
        }, value -> { }, message -> { });
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        services.shutdownManagedDownloads();
        assertTrue(interruptedOnce.await(5, TimeUnit.SECONDS));
        assertTrue(cleanupEntered.await(5, TimeUnit.SECONDS));
        try {
            services.shutdown();
            assertEquals(1, interruptCount.get());
            assertEquals(0, cleanupInterruptCount.get());
        } finally {
            releaseCleanup.countDown();
        }
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(1, interruptCount.get());
        assertEquals(0, cleanupInterruptCount.get());
        assertEquals(DownloadTaskState.CANCELLED, managed.task().state());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void fullShutdownPreservesLegacyDownloadShutdownSemantics() throws Exception {
        ExecutorService executor = newTestDownloadExecutor();
        FrontendServices services = openServices(executor);
        CountDownLatch runningEntered = new CountDownLatch(1);
        CountDownLatch runningInterrupted = new CountDownLatch(1);
        CountDownLatch releaseCleanup = new CountDownLatch(1);
        CountDownLatch runningExited = new CountDownLatch(1);
        AtomicInteger runningInterrupts = new AtomicInteger();
        AtomicInteger queuedRuns = new AtomicInteger();

        services.runDownload("legacy-running", () -> {
            runningEntered.countDown();
            InterruptedException interrupted = null;
            try {
                new CountDownLatch(1).await(30, TimeUnit.SECONDS);
            } catch (InterruptedException first) {
                if (runningInterrupts.incrementAndGet() == 1) {
                    runningInterrupted.countDown();
                }
                interrupted = first;
            } finally {
                try {
                    if (!releaseCleanup.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("cleanup timed out");
                    }
                } catch (InterruptedException second) {
                    runningInterrupts.incrementAndGet();
                }
                runningExited.countDown();
            }
            if (interrupted != null) {
                throw interrupted;
            }
            return null;
        }, null, null);
        assertTrue(runningEntered.await(5, TimeUnit.SECONDS));
        services.runDownload("legacy-queued", () -> {
            queuedRuns.incrementAndGet();
            return null;
        }, null, null);

        services.shutdown();
        assertTrue(runningInterrupted.await(5, TimeUnit.SECONDS));
        assertEquals(1, runningInterrupts.get());
        assertEquals(0, queuedRuns.get());
        releaseCleanup.countDown();
        assertTrue(runningExited.await(5, TimeUnit.SECONDS));
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(1, runningInterrupts.get());
        assertEquals(0, queuedRuns.get());
        assertTrue(services.runDownload("legacy-after-shutdown", () -> {
            queuedRuns.incrementAndGet();
            return null;
        }, null, null).isCancelled());
        assertEquals(0, queuedRuns.get());
    }

    @Test
    void cancelDuringSharedLibraryRecoveryWaitEndsCancelled() throws Exception {
        FrontendServices services = openServices();
        Path libraries = tempDirectory.resolve("shared-recovery").resolve("libraries");
        Files.createDirectories(libraries);
        DownloadTask.Managed managed = managed("shared-recovery-wait");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch terminal = new CountDownLatch(1);
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        managed.task().addListener(terminal::countDown);

        SharedLibraryTransaction holder = SharedLibraryTransaction.begin(
                libraries, Duration.ofSeconds(10));
        try {
            holder.track(libraries.resolve("held.jar"));
            services.submitDownloadTask("shared-recovery-wait", managed.control(), () -> {
                entered.countDown();
                try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(
                        libraries, Duration.ofSeconds(10))) {
                    transaction.recoverNow();
                    return "unexpected";
                }
            }, value -> successCalls.incrementAndGet(), message -> errorCalls.incrementAndGet());

            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(managed.task().cancel());
            assertTrue(terminal.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals(DownloadTaskState.CANCELLED, managed.task().state());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertTrue(managed.task().isCancellationRequested());
            assertEquals(0, services.activeManagedDownloadCount());
        } finally {
            holder.close();
        }
    }

    @Test
    void cancelDuringSharedLibraryMaterializeWaitEndsCancelled() throws Exception {
        FrontendServices services = openServices();
        Path root = tempDirectory.resolve("shared-materialize");
        Path libraries = root.resolve("libraries");
        Path staged = root.resolve("staged");
        Files.createDirectories(libraries);
        Files.createDirectories(staged);
        Files.writeString(staged.resolve("client.jar"), "payload");
        DownloadTask.Managed managed = managed("shared-materialize-wait");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch terminal = new CountDownLatch(1);
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        managed.task().addListener(terminal::countDown);

        SharedLibraryTransaction holder = SharedLibraryTransaction.begin(
                libraries, Duration.ofSeconds(10));
        try {
            holder.merge(staged);
            holder.materialize();
            services.submitDownloadTask("shared-materialize-wait", managed.control(), () -> {
                try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(
                        libraries, Duration.ofSeconds(10))) {
                    transaction.merge(staged);
                    entered.countDown();
                    transaction.materialize();
                    return "unexpected";
                }
            }, value -> successCalls.incrementAndGet(), message -> errorCalls.incrementAndGet());

            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(managed.task().cancel());
            assertTrue(terminal.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals(DownloadTaskState.CANCELLED, managed.task().state());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertTrue(managed.task().isCancellationRequested());
            assertEquals(0, services.activeManagedDownloadCount());
        } finally {
            holder.close();
        }
    }

    @Test
    void independentIoFailureDespiteCancellationStillFails() throws Exception {
        assertFailsAfterCancellation("independent-io-failure", interrupted ->
                new IOException("SHA-1 mismatch for client.jar"));
    }

    @Test
    void backendFailureDespiteCancellationStillFails() throws Exception {
        assertFailsAfterCancellation("backend-failure-after-cancel", interrupted ->
                new BackendException(BackendError.of("download.test.backendFailure")));
    }

    @Test
    void unrelatedWrappedInterruptedFailureDoesNotBecomeCancellation() throws Exception {
        assertFailsAfterCancellation("unrelated-wrapped-runtime", interrupted ->
                new IllegalStateException("unrelated", interrupted));
        assertFailsAfterCancellation("unrelated-nested-io", interrupted ->
                new IOException("unrelated", new IllegalStateException("inner", interrupted)));
    }

    @Test
    void shutdownGatePreventsQueuedSupplierFromStarting() throws Exception {
        assertQueuedStartRejectedByShutdown(false);
    }

    @Test
    void shutdownDuringQueuedCancellationTranslationPreventsWork() throws Exception {
        assertQueuedStartRejectedByShutdown(true);
    }

    @Test
    void workerStartAndShutdownHaveSingleLinearizationPoint() throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed managed = managed("work-start-wins");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch releaseCleanup = new CountDownLatch(1);
        AtomicInteger workCalls = new AtomicInteger();
        services.submitDownloadTask("work-start-wins", managed.control(), () -> {
            workCalls.incrementAndGet();
            entered.countDown();
            try {
                new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                return "unexpected";
            } catch (InterruptedException first) {
                interrupted.countDown();
                try {
                    if (!releaseCleanup.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("cleanup timed out");
                    }
                } catch (InterruptedException ignored) {
                }
                throw first;
            }
        }, value -> { }, message -> { });

        assertTrue(entered.await(5, TimeUnit.SECONDS));
        services.shutdownManagedDownloads();
        assertTrue(interrupted.await(5, TimeUnit.SECONDS));
        assertEquals(DownloadTaskState.CANCELLING, managed.task().state());
        releaseCleanup.countDown();
        CountDownLatch sentinel = new CountDownLatch(1);
        services.runDownload("work-start-sentinel", () -> {
            sentinel.countDown();
            return null;
        }, null, null);
        assertTrue(sentinel.await(5, TimeUnit.SECONDS));
        assertEquals(1, workCalls.get());
        assertEquals(DownloadTaskState.CANCELLED, managed.task().state());
        assertEquals(0, services.activeManagedDownloadCount());

        assertQueuedStartRejectedByShutdown(false);
    }

    @Test
    void successProjectionErrorDoesNotLeakManagedDownload() throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed managed = managed("success-projection-error");
        DownloadTask task = managed.task();
        AssertionError projectionError = new AssertionError("completed translation failed");
        CountDownLatch terminal = new CountDownLatch(1);
        CountDownLatch success = new CountDownLatch(1);
        AtomicInteger notifications = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        task.addListener(() -> {
            notifications.incrementAndGet();
            terminal.countDown();
        });

        try (UncaughtCapture uncaught = new UncaughtCapture();
             UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                     failingProvider("download.stage.completed", projectionError))) {
            services.submitDownloadTask("success-projection-error", managed.control(), () -> "value",
                    value -> {
                        successCalls.incrementAndGet();
                        success.countDown();
                    }, message -> { });

            assertTrue(uncaught.await(5, TimeUnit.SECONDS));
            assertTrue(terminal.await(5, TimeUnit.SECONDS));
            assertTrue(success.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertSame(projectionError, uncaught.failure());
            assertEquals(1, successCalls.get());
            assertEquals(1, notifications.get());
            assertEquals(DownloadTaskState.SUCCEEDED, task.state());
            assertEquals(0, services.activeManagedDownloadCount());
        }
    }

    @Test
    void failureProjectionErrorDoesNotLeakManagedDownload() throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed managed = managed("failure-projection-error");
        DownloadTask task = managed.task();
        BackendException businessFailure = new BackendException(
                BackendError.of("test.originalFailure"));
        AssertionError projectionError = new AssertionError("failed translation failed");
        CountDownLatch terminal = new CountDownLatch(1);
        CountDownLatch error = new CountDownLatch(1);
        AtomicInteger notifications = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicReference<String> errorMessage = new AtomicReference<>();
        task.addListener(() -> {
            notifications.incrementAndGet();
            terminal.countDown();
        });

        try (UncaughtCapture uncaught = new UncaughtCapture();
             UiTextTestProviderScope ignored = UiTextTestProviderScope.install(uiProvider(key -> {
                 if ("download.stage.failed".equals(key)) {
                     throw projectionError;
                 }
                 if ("test.originalFailure".equals(key)) {
                     return "original business failure";
                 }
                 return "translated-" + key;
             }))) {
            services.submitDownloadTask("failure-projection-error", managed.control(), () -> {
                throw businessFailure;
            }, value -> successCalls.incrementAndGet(), message -> {
                errorCalls.incrementAndGet();
                errorMessage.set(message);
                error.countDown();
            });

            assertTrue(uncaught.await(5, TimeUnit.SECONDS));
            assertTrue(terminal.await(5, TimeUnit.SECONDS));
            assertTrue(error.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertSame(projectionError, uncaught.failure());
            assertEquals(1, notifications.get());
            assertEquals(0, successCalls.get());
            assertEquals(1, errorCalls.get());
            assertEquals("original business failure", errorMessage.get());
            assertEquals(DownloadTaskState.FAILED, task.state());
            assertEquals("original business failure", task.snapshot().failureMessage());
            assertTrue(Arrays.asList(businessFailure.getSuppressed()).contains(projectionError));
            assertEquals(0, services.activeManagedDownloadCount());
        }
    }

    @Test
    void cancellationProjectionErrorDoesNotLeakManagedDownload() throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed managed = managed("cancellation-projection-error");
        DownloadTask task = managed.task();
        AssertionError projectionError = new AssertionError("cancelled translation failed");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch terminal = new CountDownLatch(1);
        AtomicInteger notifications = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        task.addListener(() -> {
            notifications.incrementAndGet();
            terminal.countDown();
        });

        try (UncaughtCapture uncaught = new UncaughtCapture();
             UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                     failingProvider("download.progress.cancelledHint", projectionError))) {
            services.submitDownloadTask("cancellation-projection-error", managed.control(), () -> {
                entered.countDown();
                try {
                    new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                    return "unexpected";
                } catch (InterruptedException interrupted) {
                    throw interrupted;
                }
            }, value -> successCalls.incrementAndGet(), message -> errorCalls.incrementAndGet());

            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(task.cancel());
            assertTrue(uncaught.await(5, TimeUnit.SECONDS));
            assertTrue(terminal.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertSame(projectionError, uncaught.failure());
            assertEquals(1, notifications.get());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertEquals(DownloadTaskState.CANCELLED, task.state());
            assertEquals(0, services.activeManagedDownloadCount());
        }
    }

    @Test
    void rejectionProjectionErrorStillTerminatesTask() throws Exception {
        ExecutorService rejectedExecutor = Executors.newSingleThreadExecutor();
        rejectedExecutor.shutdownNow();
        FrontendServices services = openServices(rejectedExecutor);
        DownloadTask.Managed managed = managed("rejection-projection-error");
        DownloadTask task = managed.task();
        AssertionError projectionError = new AssertionError("rejected translation failed");
        CountDownLatch terminal = new CountDownLatch(1);
        CountDownLatch error = new CountDownLatch(1);
        AtomicInteger notifications = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        task.addListener(() -> {
            notifications.incrementAndGet();
            terminal.countDown();
        });

        try (UncaughtCapture uncaught = new UncaughtCapture();
             UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                     failingProvider("download.stage.failed", projectionError))) {
            FrontendServices.Submission submission = services.submitDownloadTask(
                    "rejection-projection-error", managed.control(), () -> "unexpected",
                    value -> successCalls.incrementAndGet(), message -> {
                        errorCalls.incrementAndGet();
                        error.countDown();
                    });

            assertTrue(uncaught.await(5, TimeUnit.SECONDS));
            assertTrue(terminal.await(5, TimeUnit.SECONDS));
            assertTrue(error.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals(FrontendServices.Submission.REJECTED, submission);
            assertSame(projectionError, uncaught.failure());
            assertEquals(1, notifications.get());
            assertEquals(0, successCalls.get());
            assertEquals(1, errorCalls.get());
            assertEquals(DownloadTaskState.FAILED, task.state());
            assertEquals(0, services.activeManagedDownloadCount());
        }
    }

    @Test
    void projectionErrorIsReportedAndDoesNotPreventNextTask() throws Exception {
        FrontendServices services = openServices();
        AssertionError projectionError = new AssertionError("completed translation failed once");
        AtomicBoolean failedOnce = new AtomicBoolean();
        CountDownLatch firstTerminal = new CountDownLatch(1);
        CountDownLatch firstSuccess = new CountDownLatch(1);
        CountDownLatch secondTerminal = new CountDownLatch(1);
        CountDownLatch secondSuccess = new CountDownLatch(1);
        AtomicInteger firstSuccessCalls = new AtomicInteger();
        AtomicInteger secondSuccessCalls = new AtomicInteger();

        try (UncaughtCapture uncaught = new UncaughtCapture();
             UiTextTestProviderScope ignored = UiTextTestProviderScope.install(uiProvider(key -> {
                 if ("download.stage.completed".equals(key) && failedOnce.compareAndSet(false, true)) {
                     throw projectionError;
                 }
                 return "translated-" + key;
             }))) {
            DownloadTask.Managed first = managed("projection-error-first");
            first.task().addListener(firstTerminal::countDown);
            services.submitDownloadTask("projection-error-first", first.control(), () -> "first",
                    value -> {
                        firstSuccessCalls.incrementAndGet();
                        firstSuccess.countDown();
                    }, message -> { });
            assertTrue(uncaught.await(5, TimeUnit.SECONDS));
            assertTrue(firstTerminal.await(5, TimeUnit.SECONDS));
            assertTrue(firstSuccess.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertSame(projectionError, uncaught.failure());
            assertEquals(1, firstSuccessCalls.get());
            assertEquals(DownloadTaskState.SUCCEEDED, first.task().state());
            assertEquals(0, services.activeManagedDownloadCount());

            DownloadTask.Managed second = managed("projection-error-second");
            second.task().addListener(secondTerminal::countDown);
            services.submitDownloadTask("projection-error-second", second.control(), () -> "second",
                    value -> {
                        secondSuccessCalls.incrementAndGet();
                        secondSuccess.countDown();
                    }, message -> { });
            assertTrue(secondTerminal.await(5, TimeUnit.SECONDS));
            assertTrue(secondSuccess.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals(1, secondSuccessCalls.get());
            assertEquals(DownloadTaskState.SUCCEEDED, second.task().state());
            assertEquals(0, services.activeManagedDownloadCount());
        }
    }

    @Test
    void shutdownQueuedCancellationProjectionErrorStillCleansUp() throws Exception {
        ExecutorService executor = newTestDownloadExecutor();
        FrontendServices services = openServices(executor);
        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        services.runDownload("shutdown-projection-blocker", () -> {
            blockerEntered.countDown();
            try {
                releaseBlocker.await(30, TimeUnit.SECONDS);
                return null;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return null;
            }
        }, null, null);
        assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

        DownloadTask.Managed queued = managed("shutdown-projection-queued");
        DownloadTask task = queued.task();
        services.submitDownloadTask("shutdown-projection-queued", queued.control(), () -> "unexpected",
                value -> { }, message -> { });
        assertEquals(DownloadTaskState.QUEUED, task.state());

        AssertionError projectionError = new AssertionError("bad cancel translation");
        try (UncaughtCapture uncaught = new UncaughtCapture();
             UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                     failingProvider("download.progress.cancelledHint", projectionError))) {
            try {
                services.shutdown();
                assertTrue(uncaught.await(5, TimeUnit.SECONDS));
                assertSame(projectionError, uncaught.failure());
            } finally {
                releaseBlocker.countDown();
                executor.shutdownNow();
            }
        }

        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(DownloadTaskState.CANCELLED, task.state());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void submissionAfterShutdownProjectionErrorEndsCancelled() throws Exception {
        FrontendServices services = openServices();
        services.shutdown();
        DownloadTask.Managed managed = managed("after-shutdown-projection-error");
        DownloadTask task = managed.task();
        AtomicInteger onStartedCalls = new AtomicInteger();
        AssertionError projectionError = new AssertionError("bad cancel translation after shutdown");

        try (UncaughtCapture uncaught = new UncaughtCapture();
             UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                     failingProvider("download.progress.cancelledHint", projectionError))) {
            DownloadTask returned = services.startManagedDownload(
                    managed,
                    "after-shutdown-projection-error",
                    () -> "unexpected",
                    value -> { },
                    message -> { },
                    started -> onStartedCalls.incrementAndGet(),
                    registered -> { });
            assertSame(task, returned);
            assertTrue(uncaught.await(5, TimeUnit.SECONDS));
            assertSame(projectionError, uncaught.failure());
        }

        assertEquals(DownloadTaskState.CANCELLED, task.state());
        assertEquals(0, onStartedCalls.get());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void oneCancellationProjectionErrorDoesNotAbortRemainingShutdown() throws Exception {
        ExecutorService executor = newTestDownloadExecutor();
        FrontendServices services = openServices(executor);
        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        services.runDownload("shutdown-multiple-blocker", () -> {
            blockerEntered.countDown();
            try {
                releaseBlocker.await(30, TimeUnit.SECONDS);
                return null;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return null;
            }
        }, null, null);
        assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

        DownloadTask.Managed first = managed("shutdown-multiple-first");
        DownloadTask.Managed second = managed("shutdown-multiple-second");
        services.submitDownloadTask("shutdown-multiple-first", first.control(), () -> "unexpected",
                value -> { }, message -> { });
        services.submitDownloadTask("shutdown-multiple-second", second.control(), () -> "unexpected",
                value -> { }, message -> { });

        AssertionError projectionError = new AssertionError("bad cancel translation once");
        AtomicBoolean failedOnce = new AtomicBoolean();
        try (UncaughtCapture uncaught = new UncaughtCapture();
             UiTextTestProviderScope ignored = UiTextTestProviderScope.install(uiProvider(key -> {
                 if ("download.progress.cancelledHint".equals(key)
                         && failedOnce.compareAndSet(false, true)) {
                     throw projectionError;
                 }
                 return "translated-" + key;
             }))) {
            try {
                services.shutdown();
                assertTrue(uncaught.await(5, TimeUnit.SECONDS));
                assertSame(projectionError, uncaught.failure());
            } finally {
                releaseBlocker.countDown();
                executor.shutdownNow();
            }
        }

        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(DownloadTaskState.CANCELLED, first.task().state());
        assertEquals(DownloadTaskState.CANCELLED, second.task().state());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void shutdownProjectionErrorDoesNotLeaveLegacyChannelOpen() throws Exception {
        ExecutorService executor = newTestDownloadExecutor();
        FrontendServices services = openServices(executor);
        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        services.runDownload("shutdown-legacy-channel-blocker", () -> {
            blockerEntered.countDown();
            try {
                releaseBlocker.await(30, TimeUnit.SECONDS);
                return null;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return null;
            }
        }, null, null);
        assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

        DownloadTask.Managed queued = managed("shutdown-legacy-channel-queued");
        services.submitDownloadTask("shutdown-legacy-channel-queued", queued.control(), () -> "unexpected",
                value -> { }, message -> { });
        AssertionError projectionError = new AssertionError("bad cancel translation channel");
        AtomicInteger lateLegacyRuns = new AtomicInteger();
        AsyncTaskHandle<Void> lateLegacy;
        try (UncaughtCapture uncaught = new UncaughtCapture();
             UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                     failingProvider("download.progress.cancelledHint", projectionError))) {
            try {
                services.shutdown();
                assertTrue(uncaught.await(5, TimeUnit.SECONDS));
                assertSame(projectionError, uncaught.failure());
                lateLegacy = services.runDownload("legacy-after-projection-error", () -> {
                    lateLegacyRuns.incrementAndGet();
                    return null;
                }, null, null);
            } finally {
                releaseBlocker.countDown();
                executor.shutdownNow();
            }
        }

        assertTrue(lateLegacy.isDone());
        assertTrue(lateLegacy.isCancelled());
        assertTrue(executor.isShutdown());
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(0, lateLegacyRuns.get());
        assertEquals(DownloadTaskState.CANCELLED, queued.task().state());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void registrationFailurePreservesPrimaryWhenListenerThrows() throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed managed = managed("registration-primary-listener");
        DownloadTask task = managed.task();
        IllegalArgumentException primary = new IllegalArgumentException("register failure");
        IllegalStateException secondary = new IllegalStateException("listener failure");
        AtomicInteger supplierCalls = new AtomicInteger();
        AtomicInteger onStartedCalls = new AtomicInteger();
        task.addListener(() -> {
            throw secondary;
        });

        Throwable thrown = onFxThread(() -> {
            try {
                services.startManagedDownload(
                        managed,
                        "registration-primary-listener",
                        () -> {
                            supplierCalls.incrementAndGet();
                            return "unexpected";
                        },
                        value -> { },
                        message -> { },
                        started -> onStartedCalls.incrementAndGet(),
                        registered -> {
                            throw primary;
                        });
                return null;
            } catch (Throwable failure) {
                return failure;
            }
        });

        assertSame(primary, thrown);
        assertEquals(1, primary.getSuppressed().length);
        assertSame(secondary, primary.getSuppressed()[0]);
        assertEquals(DownloadTaskState.FAILED, task.state());
        assertEquals(0, supplierCalls.get());
        assertEquals(0, onStartedCalls.get());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void registrationFailureAsyncPreservesPrimary() throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed managed = managed("registration-primary-listener-async");
        DownloadTask task = managed.task();
        IllegalArgumentException primary = new IllegalArgumentException("register failure async");
        IllegalStateException secondary = new IllegalStateException("listener failure async");
        AtomicInteger listenerCalls = new AtomicInteger();
        AtomicInteger supplierCalls = new AtomicInteger();
        task.addListener(() -> {
            listenerCalls.incrementAndGet();
            throw secondary;
        });

        try (UncaughtCapture uncaught = new UncaughtCapture()) {
            Throwable thrown = null;
            try {
                services.startManagedDownload(
                        managed,
                        "registration-primary-listener-async",
                        () -> {
                            supplierCalls.incrementAndGet();
                            return "unexpected";
                        },
                        value -> { },
                        message -> { },
                        null,
                        registered -> {
                            throw primary;
                        });
            } catch (Throwable failure) {
                thrown = failure;
            }
            assertSame(primary, thrown);
            onFxThread(() -> null);
            assertTrue(uncaught.await(5, TimeUnit.SECONDS),
                    "listener failure was not reported");
            assertEquals(1, listenerCalls.get());
            assertSame(secondary, uncaught.failure());
        }

        assertEquals(DownloadTaskState.FAILED, task.state());
        assertEquals(0, supplierCalls.get());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void submissionFailurePreservesPrimaryWhenListenerThrows() throws Exception {
        assertSubmissionFailurePreservesPrimary(new IllegalStateException("sync submission failure"));
        assertSubmissionFailurePreservesPrimary(new AssertionError("sync submission error"));
    }

    @Test
    void registrationFailureWithProjectionAndListenerFailures() throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed managed = managed("registration-projection-listener");
        DownloadTask task = managed.task();
        IllegalArgumentException primary = new IllegalArgumentException("register failure");
        AssertionError projectionFailure = new AssertionError("failed projection");
        IllegalStateException listenerFailure = new IllegalStateException("listener failure");
        task.addListener(() -> {
            throw listenerFailure;
        });

        Throwable thrown;
        try (UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                failingProvider("download.stage.failed", projectionFailure))) {
            thrown = onFxThread(() -> {
                try {
                    services.startManagedDownload(
                            managed,
                            "registration-projection-listener",
                            () -> "unexpected",
                            value -> { },
                            message -> { },
                            null,
                            registered -> {
                                throw primary;
                            });
                    return null;
                } catch (Throwable failure) {
                    return failure;
                }
            });
        }

        assertSame(primary, thrown);
        assertEquals(2, primary.getSuppressed().length);
        assertTrue(Arrays.asList(primary.getSuppressed()).contains(projectionFailure));
        assertTrue(Arrays.asList(primary.getSuppressed()).contains(listenerFailure));
        assertEquals(DownloadTaskState.FAILED, task.state());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    @Test
    void sameRegistrationAndListenerThrowableDoesNotSelfSuppress() throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed managed = managed("same-throwable");
        DownloadTask task = managed.task();
        IllegalStateException shared = new IllegalStateException("shared failure");
        task.addListener(() -> {
            throw shared;
        });

        Throwable thrown = onFxThread(() -> {
            try {
                services.startManagedDownload(
                        managed,
                        "same-throwable",
                        () -> "unexpected",
                        value -> { },
                        message -> { },
                        null,
                        registered -> {
                            throw shared;
                        });
                return null;
            } catch (Throwable failure) {
                return failure;
            }
        });

        assertSame(shared, thrown);
        assertEquals(0, shared.getSuppressed().length);
        assertEquals(DownloadTaskState.FAILED, task.state());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    private void assertSubmissionFailurePreservesPrimary(Throwable primary) throws Exception {
        FrontendServices services = openServices(failingDownloadExecutor(primary));
        DownloadTask.Managed managed = managed("submission-primary-listener");
        DownloadTask task = managed.task();
        IllegalStateException secondary = new IllegalStateException("listener failure");
        AtomicInteger supplierCalls = new AtomicInteger();
        AtomicInteger onStartedCalls = new AtomicInteger();
        task.addListener(() -> {
            throw secondary;
        });

        Throwable thrown = onFxThread(() -> {
            try {
                services.startManagedDownload(
                        managed,
                        "submission-primary-listener",
                        () -> {
                            supplierCalls.incrementAndGet();
                            return "unexpected";
                        },
                        value -> { },
                        message -> { },
                        started -> onStartedCalls.incrementAndGet(),
                        registered -> { });
                return null;
            } catch (Throwable failure) {
                return failure;
            }
        });

        assertSame(primary, thrown);
        assertEquals(1, primary.getSuppressed().length);
        assertSame(secondary, primary.getSuppressed()[0]);
        assertEquals(DownloadTaskState.FAILED, task.state());
        assertEquals(0, supplierCalls.get());
        assertEquals(0, onStartedCalls.get());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    private void assertFailsAfterCancellation(String subject,
                                              Function<InterruptedException, Throwable> failureFactory)
            throws Exception {
        FrontendServices services = openServices();
        DownloadTask.Managed managed = managed(subject);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch error = new CountDownLatch(1);
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();

        services.submitDownloadTask(subject, managed.control(), () -> {
            entered.countDown();
            try {
                new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                return "unexpected";
            } catch (InterruptedException first) {
                interrupted.countDown();
                Throwable failure = failureFactory.apply(first);
                if (failure instanceof IOException io) {
                    throw io;
                }
                if (failure instanceof RuntimeException runtime) {
                    throw runtime;
                }
                throw new IOException(failure);
            }
        }, value -> successCalls.incrementAndGet(), message -> {
            errorCalls.incrementAndGet();
            error.countDown();
        });

        assertTrue(entered.await(5, TimeUnit.SECONDS));
        assertTrue(managed.task().cancel());
        assertTrue(interrupted.await(5, TimeUnit.SECONDS));
        assertTrue(error.await(5, TimeUnit.SECONDS));
        onFxThread(() -> null);
        assertEquals(DownloadTaskState.FAILED, managed.task().state());
        assertEquals(0, successCalls.get());
        assertEquals(1, errorCalls.get());
        assertEquals(0, services.activeManagedDownloadCount());
    }

    private void assertQueuedStartRejectedByShutdown(boolean withSecondQueued) throws Exception {
        ExecutorService executor = newTestDownloadExecutor();
        FrontendServices services = openServices(executor);
        DownloadTask.Managed queued = managed("shutdown-gate-queued");
        DownloadTask.Managed second = withSecondQueued
                ? managed("shutdown-gate-queued-2")
                : null;
        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        AtomicInteger supplierCalls = new AtomicInteger();

        services.runDownload("shutdown-gate-blocker", () -> {
            blockerEntered.countDown();
            try {
                if (!releaseBlocker.await(30, TimeUnit.SECONDS)) {
                    throw new IOException("blocker timed out");
                }
                return null;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return null;
            }
        }, null, null);
        assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));
        services.submitDownloadTask("shutdown-gate-queued", queued.control(), () -> {
            supplierCalls.incrementAndGet();
            return "unexpected";
        }, value -> { }, message -> { });
        if (second != null) {
            services.submitDownloadTask("shutdown-gate-queued-2", second.control(), () -> {
                supplierCalls.incrementAndGet();
                return "unexpected";
            }, value -> { }, message -> { });
        }
        assertEquals(DownloadTaskState.QUEUED, queued.task().state());
        if (second != null) {
            assertEquals(DownloadTaskState.QUEUED, second.task().state());
        }

        CountDownLatch translationEntered = new CountDownLatch(1);
        CountDownLatch releaseTranslation = new CountDownLatch(1);
        AtomicReference<Throwable> shutdownFailure = new AtomicReference<>();
        Thread shutdownThread = new Thread(() -> {
            try {
                services.shutdown();
            } catch (Throwable failure) {
                shutdownFailure.set(failure);
            }
        }, "managed-queued-shutdown");
        try (UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                pausingProvider("download.progress.cancelledHint", translationEntered,
                        releaseTranslation, new AtomicBoolean()))) {
            try {
                shutdownThread.start();
                assertTrue(translationEntered.await(5, TimeUnit.SECONDS));
                assertTrue(services.isManagedDownloadsShutdown());
                releaseBlocker.countDown();
                CountDownLatch workerDrained = new CountDownLatch(1);
                executor.execute(workerDrained::countDown);
                assertTrue(workerDrained.await(5, TimeUnit.SECONDS));
                AsyncTaskHandle<Void> probe = services.runDownload("shutdown-gate-probe", () -> {
                    supplierCalls.incrementAndGet();
                    return null;
                }, null, null);

                assertTrue(probe.isDone());
                assertTrue(probe.isCancelled());
                assertEquals(0, supplierCalls.get());
                assertEquals(DownloadTaskState.CANCELLED, queued.task().state());
                if (second != null) {
                    assertEquals(DownloadTaskState.CANCELLED, second.task().state());
                }
                assertEquals(0, services.activeManagedDownloadCount());
            } finally {
                releaseBlocker.countDown();
                releaseTranslation.countDown();
                shutdownThread.join(5_000);
            }
            assertFalse(shutdownThread.isAlive());
            assertNull(shutdownFailure.get());
            assertEquals(0, supplierCalls.get());
            assertEquals(DownloadTaskState.CANCELLED, queued.task().state());
            if (second != null) {
                assertEquals(DownloadTaskState.CANCELLED, second.task().state());
            }
            assertEquals(0, services.activeManagedDownloadCount());
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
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

    private static ExecutorService newTestDownloadExecutor() {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "caml-download-test-worker");
            thread.setDaemon(true);
            return thread;
        });
    }

    private static LanguageTextProvider uiProvider(Function<String, String> textHandler) {
        return new LanguageTextProvider() {
            @Override
            public String text(String key, Object... args) {
                return textHandler.apply(key);
            }

            @Override
            public String activeLocale() {
                return "zh_cn";
            }

            @Override
            public String requestedLocale() {
                return "zh_cn";
            }

            @Override
            public String defaultLocale() {
                return "en_us";
            }

            @Override
            public List<LanguageDescriptor> availableLanguages() {
                return List.of();
            }

            @Override
            public List<String> availableLocales() {
                return List.of("zh_cn");
            }

            @Override
            public boolean supportsLocale(String locale) {
                return true;
            }

            @Override
            public String normalizeLocale(String locale) {
                return locale;
            }

            @Override
            public String displayName(String locale) {
                return locale;
            }
        };
    }

    private static LanguageTextProvider pausingProvider(String pausedKey,
                                                         CountDownLatch entered,
                                                         CountDownLatch release,
                                                         AtomicBoolean paused) {
        return uiProvider(key -> {
            if (pausedKey.equals(key) && paused.compareAndSet(false, true)) {
                entered.countDown();
                try {
                    if (!release.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("timed out waiting to release translation");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("translation interrupted", interrupted);
                }
            }
            return "translated-" + key;
        });
    }

    private static LanguageTextProvider failingProvider(String failingKey, Error failure) {
        return uiProvider(key -> {
            if (failingKey.equals(key)) {
                throw failure;
            }
            return "translated-" + key;
        });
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

    private static ExecutorService failingDownloadExecutor(Throwable failure) {
        return new AbstractExecutorService() {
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
                if (failure instanceof RuntimeException runtime) {
                    throw runtime;
                }
                if (failure instanceof Error error) {
                    throw error;
                }
                throw new AssertionError(failure);
            }
        };
    }
}
