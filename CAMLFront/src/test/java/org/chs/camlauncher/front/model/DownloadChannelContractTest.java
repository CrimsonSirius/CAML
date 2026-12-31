package org.chs.camlauncher.front.model;

import javafx.application.Platform;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.RunnableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadChannelContractTest {
    @TempDir
    Path tempDirectory;

    private final List<OpenedServices> openedServices = new ArrayList<>();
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
    void tearDown() throws Exception {
        Throwable cleanupFailure = null;
        for (OpenedServices opened : openedServices) {
            try {
                opened.services.shutdown();
            } catch (Throwable failure) {
                cleanupFailure = recordCleanupFailure(cleanupFailure, failure);
            }
            try {
                if (!opened.executor.isShutdown()) {
                    opened.executor.shutdown();
                }
                if (!opened.executor.awaitTermination(5, TimeUnit.SECONDS)) {
                    opened.executor.shutdownNow();
                    if (!opened.executor.awaitTermination(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException(
                                "download executor did not terminate after test cleanup");
                    }
                    throw new IllegalStateException(
                            "download executor did not terminate after service shutdown");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                opened.executor.shutdownNow();
                cleanupFailure = recordCleanupFailure(cleanupFailure,
                        new IllegalStateException(
                                "interrupted while waiting for download executor cleanup",
                                interrupted));
            } catch (Throwable failure) {
                cleanupFailure = recordCleanupFailure(cleanupFailure, failure);
            }
        }
        openedServices.clear();
        try {
            if (backend != null) {
                backend.close();
            }
        } catch (Throwable failure) {
            cleanupFailure = recordCleanupFailure(cleanupFailure, failure);
        }
        try {
            if (uiText != null) {
                uiText.close();
            }
        } catch (Throwable failure) {
            cleanupFailure = recordCleanupFailure(cleanupFailure, failure);
        }
        rethrowFailure(cleanupFailure);
    }

    private static Throwable recordCleanupFailure(Throwable primary, Throwable failure) {
        if (failure == null) {
            return primary;
        }
        if (primary == null) {
            return failure;
        }
        if (primary != failure) {
            boolean alreadySuppressed = false;
            for (Throwable suppressed : primary.getSuppressed()) {
                if (suppressed == failure) {
                    alreadySuppressed = true;
                    break;
                }
            }
            if (!alreadySuppressed) {
                primary.addSuppressed(failure);
            }
        }
        return primary;
    }

    private static void rethrowFailure(Throwable failure) throws Exception {
        if (failure == null) {
            return;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        if (failure instanceof Exception exception) {
            throw exception;
        }
        throw new AssertionError("unexpected failure", failure);
    }

    @Test
    void t01ManagedFirstKeepsMixedEntriesOnOneFifoQueue() throws Exception {
        assertFifo(List.of(Entry.MANAGED, Entry.RUN_DOWNLOAD, Entry.MANAGED,
                Entry.RUN_DOWNLOAD_LANE));
    }

    @Test
    void t02RunDownloadFirstKeepsMixedEntriesOnOneFifoQueue() throws Exception {
        assertFifo(List.of(Entry.RUN_DOWNLOAD, Entry.MANAGED,
                Entry.RUN_DOWNLOAD_LANE, Entry.MANAGED));
    }

    @Test
    void t03GenericDownloadLaneFirstKeepsMixedEntriesOnOneFifoQueue() throws Exception {
        assertFifo(List.of(Entry.RUN_DOWNLOAD_LANE, Entry.RUN_DOWNLOAD,
                Entry.MANAGED, Entry.RUN_DOWNLOAD));
    }

    @Test
    void t05NextWorkBodyStartsOnlyAfterPreviousWorkBodyExitsCleanup() throws Exception {
        for (Entry entry : legacyEntries()) {
            assertNextWaitsForPreviousExit(entry);
        }
    }

    @Test
    void t06LegacyEntriesDeliverSuccessOnFxAndFinishHandle() throws Exception {
        for (Entry entry : legacyEntries()) {
            assertLegacySuccess(entry);
        }
    }

    @Test
    void t07LegacyEntriesDeliverFailureOnFxWithoutMarkingCancelled() throws Exception {
        for (Entry entry : legacyEntries()) {
            assertLegacyFailure(entry);
        }
    }

    @Test
    void t08LegacyQueuedCancellationSkipsWorkAndDoesNotBlockQueue() throws Exception {
        for (Entry entry : legacyEntries()) {
            assertLegacyQueuedCancellation(entry);
        }
    }

    @Test
    void t09LegacyRunningCancellationBlocksSuccessorUntilCleanupExits() throws Exception {
        for (Entry entry : legacyEntries()) {
            assertLegacyRunningCancellation(entry);
        }
    }

    @Test
    void t10LegacyCancelledWorkReturningNormallySuppressesCallbacks() throws Exception {
        for (Entry entry : legacyEntries()) {
            assertLegacyCancelledWorkOutcome(entry, false);
        }
    }

    @Test
    void t11LegacyCancelledWorkThrowingIoFailureSuppressesCallbacks() throws Exception {
        for (Entry entry : legacyEntries()) {
            assertLegacyCancelledWorkOutcome(entry, true);
        }
    }

    @Test
    void t12LegacyRepeatedCancelReturnsRecordedValueAndInterruptsWorkerOnce() throws Exception {
        for (Entry entry : legacyEntries()) {
            assertRepeatedCancel(entry);
        }
    }

    @Test
    void t13CancelledAsyncTaskHandleReportsDoneCancelledAndCurrentRepeatCancel() {
        AsyncTaskHandle<Void> handle = AsyncTaskHandle.cancelled();
        assertTrue(handle.isDone());
        assertTrue(handle.isCancelled());
        assertTrue(handle.cancel(), "当前 JDK 25 下已取消句柄首次逻辑 cancel 返回 true");
        assertTrue(handle.cancel(), "当前 JDK 25 下已取消句柄再次逻辑 cancel 仍返回 true");
        assertTrue(handle.isDone());
        assertTrue(handle.isCancelled());
    }

    @Test
    void t14LegacyEntriesAcceptNullCallbacks() throws Exception {
        for (Entry entry : legacyEntries()) {
            assertNullCallbacks(entry);
        }
    }

    @Test
    void t15ManagedQueuedCancellationDoesNotRunWorkOrBlockSuccessor() throws Exception {
        OpenedServices open = openServices();
        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        open.services.runDownload("queued-blocker", () -> {
            blockerEntered.countDown();
            if (!releaseBlocker.await(30, TimeUnit.SECONDS)) {
                throw new IOException("timed out waiting to release blocker");
            }
            return null;
        }, null, null);
        assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

        DownloadTask.Managed managed = managed("queued-managed");
        DownloadTask task = managed.task();
        AtomicInteger workCalls = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        CountDownLatch terminal = new CountDownLatch(1);
        task.addListener(() -> {
            notifications.incrementAndGet();
            terminal.countDown();
        });
        try {
            FrontendServices.Submission submission = open.services.submitDownloadTask(
                    "queued-managed", managed.control(), () -> {
                        workCalls.incrementAndGet();
                        return "unexpected";
                    }, value -> successCalls.incrementAndGet(),
                    message -> errorCalls.incrementAndGet());
            assertEquals(FrontendServices.Submission.ACCEPTED, submission);
            assertEquals(DownloadTaskState.QUEUED, task.state());
            assertTrue(task.cancel());
            assertEquals(DownloadTaskState.CANCELLED, task.state());
            assertFalse(task.cancel());
            assertTrue(task.isCancellationRequested());
            assertTrue(managed.control().executionToken().isCancelled());
            await(terminal, "queued managed cancellation did not notify");
            onFxThread(() -> null);
            assertEquals(0, workCalls.get());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertEquals(1, notifications.get());
            assertEquals(0, open.services.activeManagedDownloadCount());
        } finally {
            releaseBlocker.countDown();
        }

        SuccessProbe successor = new SuccessProbe();
        AsyncTaskHandle<String> successorHandle = open.services.runDownload(
                "queued-successor", successor.work("ok"), successor.onSuccess(),
                successor.onError());
        successor.assertSuccess(successorHandle, "ok", "queued managed cancellation successor");
        assertEquals(0, open.services.activeManagedDownloadCount());
    }

    @Test
    void t16ManagedRunningCancellationKeepsCancellingAndRegistrationUntilExit()
            throws Exception {
        OpenedServices open = openServices();
        DownloadTask.Managed managed = managed("running-managed");
        DownloadTask task = managed.task();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch cleanupEntered = new CountDownLatch(1);
        CountDownLatch releaseCleanup = new CountDownLatch(1);
        CountDownLatch terminal = new CountDownLatch(1);
        AtomicInteger interrupts = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        AtomicBoolean successorInterrupted = new AtomicBoolean();
        SuccessProbe successor = new SuccessProbe();
        task.addListener(() -> {
            notifications.incrementAndGet();
            terminal.countDown();
        });
        try {
            open.services.submitDownloadTask("running-managed", managed.control(), () -> {
                entered.countDown();
                try {
                    new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                    return "unexpected";
                } catch (InterruptedException first) {
                    interrupts.incrementAndGet();
                    interrupted.countDown();
                    cleanupEntered.countDown();
                    try {
                        if (!releaseCleanup.await(30, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("cleanup timeout");
                        }
                    } catch (InterruptedException second) {
                        throw new IllegalStateException("unexpected cleanup interrupt", second);
                    }
                    throw first;
                }
            }, value -> { }, message -> { });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(task.cancel());
            assertEquals(DownloadTaskState.CANCELLING, task.state());
            assertTrue(managed.control().executionToken().isCancelled());
            assertEquals(1, open.services.activeManagedDownloadCount());
            assertEquals(0, open.services.activeLegacyDownloadCount());
            assertFalse(task.cancel());
            assertTrue(interrupted.await(5, TimeUnit.SECONDS));
            assertTrue(cleanupEntered.await(5, TimeUnit.SECONDS));
            assertEquals(DownloadTaskState.CANCELLING, task.state());
            assertEquals(0, notifications.get());
            assertEquals(1, open.services.activeManagedDownloadCount());
            assertEquals(0, open.services.activeLegacyDownloadCount());

            AsyncTaskHandle<String> successorHandle = open.services.runDownload(
                    "running-successor", successor.work(() -> {
                        successorInterrupted.set(Thread.currentThread().isInterrupted());
                        return "ok";
                    }), successor.onSuccess(), successor.onError());
            assertEquals(0, successor.workCalls());
            releaseCleanup.countDown();
            await(terminal, "running managed task did not reach terminal state");
            successor.assertSuccess(successorHandle, "ok",
                    "running managed cancellation successor");
            assertEquals(DownloadTaskState.CANCELLED, task.state());
            assertEquals(1, notifications.get());
            assertEquals(1, interrupts.get());
            assertFalse(successorInterrupted.get());
            assertEquals(0, open.services.activeManagedDownloadCount());
            assertEquals(0, open.services.activeLegacyDownloadCount());
        } finally {
            releaseCleanup.countDown();
        }
    }

    @Test
    void t19ManagedBusinessCallbackFailureDoesNotBlockFollowingDownload() throws Exception {
        try (UncaughtCapture uncaught = new UncaughtCapture()) {
            OpenedServices open = openServices();
            DownloadTask.Managed managed = managed("business-callback-failure");
            IllegalStateException callbackFailure = new IllegalStateException("callback failed");
            AtomicInteger successCalls = new AtomicInteger();
            AtomicInteger errorCalls = new AtomicInteger();
            CountDownLatch callback = new CountDownLatch(1);
            open.services.submitDownloadTask("business-callback-failure", managed.control(),
                    () -> "ok", value -> {
                        successCalls.incrementAndGet();
                        callback.countDown();
                        throw callbackFailure;
                    }, message -> errorCalls.incrementAndGet());
            assertTrue(callback.await(5, TimeUnit.SECONDS));
            assertTrue(uncaught.await(10, TimeUnit.SECONDS),
                    "business callback failure was not reported");
            onFxThread(() -> null);
            assertSame(callbackFailure, uncaught.failure());
            assertEquals(1, uncaught.count());
            assertEquals(DownloadTaskState.SUCCEEDED, managed.task().state());
            assertEquals(1, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertEquals(0, open.services.activeManagedDownloadCount());

            SuccessProbe next = new SuccessProbe();
            AsyncTaskHandle<String> nextHandle = open.services.runDownload(
                    "after-callback-failure", next.work("next"), next.onSuccess(),
                    next.onError());
            next.assertSuccess(nextHandle, "next", "following download after callback failure");
        }
    }

    @Test
    void t22PartialShutdownKeepsQueuedLegacyEntriesRunning() throws Exception {
        OpenedServices open = openServices();
        DownloadTask.Managed blocker = managed("partial-blocker");
        CountDownLatch blockerEntered = new CountDownLatch(1);
        open.services.submitDownloadTask("partial-blocker", blocker.control(), () -> {
            blockerEntered.countDown();
            try {
                new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                return "unexpected";
            } catch (InterruptedException interrupted) {
                throw interrupted;
            }
        }, value -> { }, message -> { });
        assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

        AtomicInteger workCalls = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        CountDownLatch legacyDone = new CountDownLatch(2);
        AsyncTaskHandle<String> runDownload = open.services.runDownload("queued-run-download",
                () -> {
                    workCalls.incrementAndGet();
                    return "run";
                }, value -> {
                    successCalls.incrementAndGet();
                    legacyDone.countDown();
                }, message -> legacyDone.countDown());
        AsyncTaskHandle<String> lane = open.services.run(FrontendServices.TaskLane.DOWNLOAD,
                "queued-lane", () -> {
                    workCalls.incrementAndGet();
                    return "lane";
                }, value -> {
                    successCalls.incrementAndGet();
                    legacyDone.countDown();
                }, message -> legacyDone.countDown());
        assertEquals(0, workCalls.get());
        assertFalse(runDownload.isDone());
        assertFalse(lane.isDone());

        open.services.shutdownManagedDownloads();
        await(legacyDone, "queued legacy tasks did not finish after partial shutdown");
        onFxThread(() -> null);
        assertEquals(DownloadTaskState.CANCELLED, blocker.task().state());
        assertEquals(2, workCalls.get());
        assertEquals(2, successCalls.get());
        assertTrue(runDownload.isDone());
        assertFalse(runDownload.isCancelled());
        assertTrue(lane.isDone());
        assertFalse(lane.isCancelled());
        assertEquals(0, open.services.activeManagedDownloadCount());
    }

    @Test
    void t23PartialShutdownKeepsLegacyEntriesAcceptingSuccessAndFailure() throws Exception {
        OpenedServices open = openServices();
        open.services.shutdownManagedDownloads();
        AtomicInteger workCalls = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        CountDownLatch callbacks = new CountDownLatch(4);
        List<AsyncTaskHandle<String>> handles = new ArrayList<>();
        handles.add(open.services.runDownload("partial-success-run-download", () -> {
            workCalls.incrementAndGet();
            return "ok";
        }, value -> {
            successCalls.incrementAndGet();
            callbacks.countDown();
        }, message -> {
            errorCalls.incrementAndGet();
            callbacks.countDown();
        }));
        handles.add(open.services.runDownload("partial-failure-run-download", () -> {
            workCalls.incrementAndGet();
            throw new IOException("controlled failure");
        }, value -> {
            successCalls.incrementAndGet();
            callbacks.countDown();
        }, message -> {
            errorCalls.incrementAndGet();
            callbacks.countDown();
        }));
        handles.add(open.services.run(FrontendServices.TaskLane.DOWNLOAD,
                "partial-success-lane", () -> {
                    workCalls.incrementAndGet();
                    return "ok";
                }, value -> {
                    successCalls.incrementAndGet();
                    callbacks.countDown();
                }, message -> {
                    errorCalls.incrementAndGet();
                    callbacks.countDown();
                }));
        handles.add(open.services.run(FrontendServices.TaskLane.DOWNLOAD,
                "partial-failure-lane", () -> {
                    workCalls.incrementAndGet();
                    throw new IOException("controlled failure");
                }, value -> {
                    successCalls.incrementAndGet();
                    callbacks.countDown();
                }, message -> {
                    errorCalls.incrementAndGet();
                    callbacks.countDown();
                }));

        await(callbacks, "partial shutdown legacy callbacks did not complete");
        onFxThread(() -> null);
        assertEquals(4, workCalls.get());
        assertEquals(2, successCalls.get());
        assertEquals(2, errorCalls.get());
        for (AsyncTaskHandle<String> handle : handles) {
            assertTrue(handle.isDone());
            assertFalse(handle.isCancelled());
        }
    }

    @Test
    void t24PartialShutdownRejectsManagedSubmissions() throws Exception {
        OpenedServices open = openServices();
        open.services.shutdownManagedDownloads();
        AtomicInteger workCalls = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicInteger startedCalls = new AtomicInteger();

        DownloadTask.Managed submitManaged = managed("partial-managed-submit");
        FrontendServices.Submission submission = open.services.submitDownloadTask(
                "partial-managed-submit", submitManaged.control(), () -> {
                    workCalls.incrementAndGet();
                    return "unexpected";
                }, value -> successCalls.incrementAndGet(),
                message -> errorCalls.incrementAndGet());
        assertEquals(FrontendServices.Submission.ALREADY_CANCELLED, submission);
        assertEquals(DownloadTaskState.CANCELLED, submitManaged.task().state());

        DownloadTask.Managed startManaged = managed("partial-managed-start");
        DownloadTask returned = open.services.startManagedDownload(
                startManaged, "partial-managed-start", () -> {
                    workCalls.incrementAndGet();
                    return "unexpected";
                }, value -> successCalls.incrementAndGet(),
                message -> errorCalls.incrementAndGet(),
                task -> startedCalls.incrementAndGet(), task -> { });
        assertSame(startManaged.task(), returned);
        assertEquals(DownloadTaskState.CANCELLED, returned.state());
        onFxThread(() -> null);
        assertEquals(0, workCalls.get());
        assertEquals(0, successCalls.get());
        assertEquals(0, errorCalls.get());
        assertEquals(0, startedCalls.get());
        assertEquals(0, open.services.activeManagedDownloadCount());
    }

    @Test
    void t25PartialShutdownSuppressesManagedFxDeliveryButKeepsLegacyCallbacks() throws Exception {
        try (FxBlocker fx = new FxBlocker()) {
            fx.awaitBlocked();
            OpenedServices open = openServices();

            DownloadTask.Managed managed = managed("partial-fx-managed");
            AtomicInteger managedWork = new AtomicInteger();
            AtomicInteger managedSuccess = new AtomicInteger();
            AtomicInteger managedError = new AtomicInteger();
            AtomicInteger managedNotifications = new AtomicInteger();
            managed.task().addListener(managedNotifications::incrementAndGet);
            open.services.submitDownloadTask("partial-fx-managed", managed.control(),
                    () -> {
                        managedWork.incrementAndGet();
                        return "ok";
                    }, value -> managedSuccess.incrementAndGet(),
                    message -> managedError.incrementAndGet());

            DownloadTask.Managed managedFailure = managed("partial-fx-managed-failure");
            AtomicInteger managedFailureWork = new AtomicInteger();
            AtomicInteger managedFailureSuccess = new AtomicInteger();
            AtomicInteger managedFailureError = new AtomicInteger();
            AtomicInteger managedFailureNotifications = new AtomicInteger();
            managedFailure.task().addListener(managedFailureNotifications::incrementAndGet);
            open.services.submitDownloadTask("partial-fx-managed-failure",
                    managedFailure.control(), () -> {
                        managedFailureWork.incrementAndGet();
                        throw new IOException("controlled managed failure");
                    }, value -> managedFailureSuccess.incrementAndGet(),
                    message -> managedFailureError.incrementAndGet());

            AtomicInteger legacySuccess = new AtomicInteger();
            AtomicInteger legacySuccessError = new AtomicInteger();
            AtomicInteger legacyFailureSuccess = new AtomicInteger();
            AtomicInteger legacyError = new AtomicInteger();
            AtomicReference<String> legacyErrorText = new AtomicReference<>();
            AsyncTaskHandle<String> legacySuccessHandle = open.services.runDownload(
                    "partial-fx-legacy-success", () -> "ok",
                    value -> legacySuccess.incrementAndGet(),
                    message -> legacySuccessError.incrementAndGet());
            AsyncTaskHandle<String> legacyFailureHandle = open.services.run(
                    FrontendServices.TaskLane.DOWNLOAD, "partial-fx-legacy-failure", () -> {
                        throw new IOException("controlled legacy failure");
                    }, value -> legacyFailureSuccess.incrementAndGet(), message -> {
                        legacyError.incrementAndGet();
                        legacyErrorText.set(message);
                    });
            drainExecutor(open);

            String managedFailureMessage = managedFailure.task().snapshot().failureMessage();
            assertEquals(DownloadTaskState.SUCCEEDED, managed.task().state());
            assertEquals(DownloadTaskState.FAILED, managedFailure.task().state());
            assertNotNull(managedFailureMessage);
            assertFalse(managedFailureMessage.isBlank());
            assertEquals(0, open.services.activeManagedDownloadCount());
            assertEquals(0, open.services.activeLegacyDownloadCount());
            assertEquals(1, managedWork.get());
            assertEquals(0, managedSuccess.get());
            assertEquals(0, managedError.get());
            assertEquals(0, managedNotifications.get());
            assertEquals(1, managedFailureWork.get());
            assertEquals(0, managedFailureSuccess.get());
            assertEquals(0, managedFailureError.get());
            assertEquals(0, managedFailureNotifications.get());
            assertEquals(0, legacySuccess.get());
            assertEquals(0, legacySuccessError.get());
            assertEquals(0, legacyFailureSuccess.get());
            assertEquals(0, legacyError.get());
            assertTrue(legacySuccessHandle.isDone());
            assertFalse(legacySuccessHandle.isCancelled());
            assertTrue(legacyFailureHandle.isDone());
            assertFalse(legacyFailureHandle.isCancelled());

            open.services.shutdownManagedDownloads();
            fx.close();
            onFxThread(() -> null);
            assertEquals(DownloadTaskState.SUCCEEDED, managed.task().state());
            assertEquals(DownloadTaskState.FAILED, managedFailure.task().state());
            assertEquals(managedFailureMessage,
                    managedFailure.task().snapshot().failureMessage());
            assertEquals(0, managedSuccess.get());
            assertEquals(0, managedError.get());
            assertEquals(0, managedNotifications.get());
            assertEquals(0, managedFailureSuccess.get());
            assertEquals(0, managedFailureError.get(),
                    "managed failure error callbacks; notifications="
                            + managedFailureNotifications.get());
            assertEquals(0, managedFailureNotifications.get(),
                    "managed failure terminal listeners; error callbacks="
                            + managedFailureError.get());
            assertEquals(1, legacySuccess.get());
            assertEquals(0, legacySuccessError.get());
            assertEquals(0, legacyFailureSuccess.get());
            assertEquals(1, legacyError.get());
            assertNotNull(legacyErrorText.get());
            assertFalse(legacyErrorText.get().isBlank());
            assertTrue(legacySuccessHandle.isDone());
            assertFalse(legacySuccessHandle.isCancelled());
            assertTrue(legacyFailureHandle.isDone());
            assertFalse(legacyFailureHandle.isCancelled());
            assertEquals(0, open.services.activeManagedDownloadCount());
            assertEquals(0, open.services.activeLegacyDownloadCount());
        }
    }

    @Test
    void t26FullShutdownClosesAllThreeSubmissionEntrances() throws Exception {
        OpenedServices open = openServices();
        open.services.shutdown();
        AtomicInteger workCalls = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();

        DownloadTask.Managed managed = managed("closed-managed");
        FrontendServices.Submission submission = open.services.submitDownloadTask(
                "closed-managed", managed.control(), () -> {
                    workCalls.incrementAndGet();
                    return "unexpected";
                }, value -> successCalls.incrementAndGet(),
                message -> errorCalls.incrementAndGet());
        assertEquals(FrontendServices.Submission.ALREADY_CANCELLED, submission);
        assertEquals(DownloadTaskState.CANCELLED, managed.task().state());

        AsyncTaskHandle<String> runDownload = open.services.runDownload("closed-run-download",
                () -> {
                    workCalls.incrementAndGet();
                    return "unexpected";
                }, value -> successCalls.incrementAndGet(),
                message -> errorCalls.incrementAndGet());
        AsyncTaskHandle<String> lane = open.services.run(FrontendServices.TaskLane.DOWNLOAD,
                "closed-lane", () -> {
                    workCalls.incrementAndGet();
                    return "unexpected";
                }, value -> successCalls.incrementAndGet(),
                message -> errorCalls.incrementAndGet());
        onFxThread(() -> null);
        assertTrue(runDownload.isDone());
        assertTrue(runDownload.isCancelled());
        assertTrue(lane.isDone());
        assertTrue(lane.isCancelled());
        assertEquals(0, workCalls.get());
        assertEquals(0, successCalls.get());
        assertEquals(0, errorCalls.get());
        assertEquals(0, open.services.activeManagedDownloadCount());
    }

    @Test
    void t27AndT28FullShutdownCancelsQueuedManagedAndBothLegacyEntries() throws Exception {
        OpenedServices open = openServices();
        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch blockerInterrupted = new CountDownLatch(1);
        open.services.runDownload("full-shutdown-blocker", () -> {
            blockerEntered.countDown();
            try {
                new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                return "unexpected";
            } catch (InterruptedException interrupted) {
                blockerInterrupted.countDown();
                throw interrupted;
            }
        }, null, null);
        assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

        AtomicInteger workCalls = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        DownloadTask.Managed managed = managed("full-shutdown-queued-managed");
        open.services.submitDownloadTask("full-shutdown-queued-managed", managed.control(),
                () -> {
                    workCalls.incrementAndGet();
                    return "unexpected";
                }, value -> successCalls.incrementAndGet(),
                message -> errorCalls.incrementAndGet());
        AsyncTaskHandle<String> runDownload = open.services.runDownload("full-shutdown-queued-run",
                () -> {
                    workCalls.incrementAndGet();
                    return "unexpected";
                }, value -> successCalls.incrementAndGet(),
                message -> errorCalls.incrementAndGet());
        AsyncTaskHandle<String> lane = open.services.run(FrontendServices.TaskLane.DOWNLOAD,
                "full-shutdown-queued-lane", () -> {
                    workCalls.incrementAndGet();
                    return "unexpected";
                }, value -> successCalls.incrementAndGet(),
                message -> errorCalls.incrementAndGet());

        open.services.shutdown();
        assertTrue(blockerInterrupted.await(5, TimeUnit.SECONDS));
        assertTrue(open.executor.awaitTermination(10, TimeUnit.SECONDS));
        onFxThread(() -> null);
        assertEquals(DownloadTaskState.CANCELLED, managed.task().state());
        assertTrue(runDownload.isDone());
        assertTrue(runDownload.isCancelled());
        assertTrue(lane.isDone());
        assertTrue(lane.isCancelled());
        assertEquals(0, workCalls.get());
        assertEquals(0, successCalls.get());
        assertEquals(0, errorCalls.get());
        assertEquals(0, open.services.activeManagedDownloadCount());
    }

    @Test
    void t29FullShutdownInterruptsRunningLegacyCleanupOnceForBothEntries() throws Exception {
        for (Entry entry : legacyEntries()) {
            OpenedServices open = openServices();
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch interrupted = new CountDownLatch(1);
            CountDownLatch cleanupEntered = new CountDownLatch(1);
            CountDownLatch releaseCleanup = new CountDownLatch(1);
            CountDownLatch exited = new CountDownLatch(1);
            AtomicInteger interrupts = new AtomicInteger();
            AtomicInteger cleanupInterrupts = new AtomicInteger();
            AtomicInteger exits = new AtomicInteger();
            AtomicInteger successCalls = new AtomicInteger();
            AtomicInteger errorCalls = new AtomicInteger();
            AsyncTaskHandle<String> handle = submitLegacy(entry, open.services,
                    "full-shutdown-running-" + entry, () -> {
                        entered.countDown();
                        try {
                            new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                            return "unexpected";
                        } catch (InterruptedException first) {
                            interrupts.incrementAndGet();
                            interrupted.countDown();
                            cleanupEntered.countDown();
                            try {
                                if (!releaseCleanup.await(30, TimeUnit.SECONDS)) {
                                    throw new IllegalStateException("cleanup timeout");
                                }
                            } catch (InterruptedException second) {
                                cleanupInterrupts.incrementAndGet();
                            }
                            throw first;
                        } finally {
                            exits.incrementAndGet();
                            exited.countDown();
                        }
                    }, value -> successCalls.incrementAndGet(),
                    message -> errorCalls.incrementAndGet());
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            try {
                open.services.shutdown();
                assertTrue(interrupted.await(5, TimeUnit.SECONDS));
                assertTrue(cleanupEntered.await(5, TimeUnit.SECONDS));
                assertEquals(1, interrupts.get());
                assertEquals(0, cleanupInterrupts.get());
                assertEquals(0, exits.get());
                assertEquals(0, open.services.activeManagedDownloadCount());
                assertEquals(0, open.services.activeLegacyDownloadCount());
                assertTrue(handle.isDone());
                assertTrue(handle.isCancelled());

                open.services.shutdown();
                assertEquals(0, exits.get(),
                        "worker exited during repeated shutdown; cleanupInterrupts="
                                + cleanupInterrupts.get());
                assertEquals(1, interrupts.get());
                assertEquals(0, cleanupInterrupts.get(),
                        "cleanup interrupts after repeated shutdown");
                assertEquals(0, open.services.activeManagedDownloadCount());
                assertEquals(0, open.services.activeLegacyDownloadCount());
                assertTrue(handle.isDone());
                assertTrue(handle.isCancelled());
            } finally {
                releaseCleanup.countDown();
            }
            assertTrue(exited.await(5, TimeUnit.SECONDS));
            assertTrue(open.executor.awaitTermination(10, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals(1, exits.get());
            assertEquals(1, interrupts.get());
            assertEquals(0, cleanupInterrupts.get());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertEquals(0, open.services.activeManagedDownloadCount());
            assertEquals(0, open.services.activeLegacyDownloadCount());
        }
    }

    @Test
    void t30ToT32FullShutdownSuppressesPendingFxDeliveryAndKeepsTerminalState()
            throws Exception {
        try (FxBlocker fx = new FxBlocker()) {
            fx.awaitBlocked();
            OpenedServices open = openServices();

            DownloadTask.Managed managed = managed("full-fx-managed");
            AtomicInteger managedWork = new AtomicInteger();
            AtomicInteger managedSuccess = new AtomicInteger();
            AtomicInteger managedError = new AtomicInteger();
            AtomicInteger managedNotifications = new AtomicInteger();
            managed.task().addListener(managedNotifications::incrementAndGet);
            open.services.submitDownloadTask("full-fx-managed", managed.control(),
                    () -> {
                        managedWork.incrementAndGet();
                        return "ok";
                    }, value -> managedSuccess.incrementAndGet(),
                    message -> managedError.incrementAndGet());

            DownloadTask.Managed managedFailure = managed("full-fx-managed-failure");
            AtomicInteger managedFailureWork = new AtomicInteger();
            AtomicInteger managedFailureSuccess = new AtomicInteger();
            AtomicInteger managedFailureError = new AtomicInteger();
            AtomicInteger managedFailureNotifications = new AtomicInteger();
            managedFailure.task().addListener(managedFailureNotifications::incrementAndGet);
            open.services.submitDownloadTask("full-fx-managed-failure",
                    managedFailure.control(), () -> {
                        managedFailureWork.incrementAndGet();
                        throw new IOException("controlled managed failure");
                    }, value -> managedFailureSuccess.incrementAndGet(),
                    message -> managedFailureError.incrementAndGet());

            AtomicInteger legacySuccess = new AtomicInteger();
            AtomicInteger legacySuccessError = new AtomicInteger();
            AtomicInteger legacyFailureSuccess = new AtomicInteger();
            AtomicInteger legacyError = new AtomicInteger();
            AsyncTaskHandle<String> successHandle = open.services.runDownload(
                    "full-fx-legacy-success", () -> "ok",
                    value -> legacySuccess.incrementAndGet(),
                    message -> legacySuccessError.incrementAndGet());
            AsyncTaskHandle<String> failureHandle = open.services.run(
                    FrontendServices.TaskLane.DOWNLOAD, "full-fx-legacy-failure", () -> {
                        throw new IOException("controlled failure");
                    }, value -> legacyFailureSuccess.incrementAndGet(),
                    message -> legacyError.incrementAndGet());
            drainExecutor(open);

            String managedFailureMessage = managedFailure.task().snapshot().failureMessage();
            assertEquals(DownloadTaskState.SUCCEEDED, managed.task().state());
            assertEquals(DownloadTaskState.FAILED, managedFailure.task().state());
            assertNotNull(managedFailureMessage);
            assertFalse(managedFailureMessage.isBlank());
            assertEquals(0, open.services.activeManagedDownloadCount());
            assertEquals(0, open.services.activeLegacyDownloadCount());
            assertEquals(1, managedWork.get());
            assertEquals(0, managedSuccess.get());
            assertEquals(0, managedError.get());
            assertEquals(0, managedNotifications.get());
            assertEquals(1, managedFailureWork.get());
            assertEquals(0, managedFailureSuccess.get());
            assertEquals(0, managedFailureError.get());
            assertEquals(0, managedFailureNotifications.get());
            assertEquals(0, legacySuccess.get());
            assertEquals(0, legacySuccessError.get());
            assertEquals(0, legacyFailureSuccess.get());
            assertEquals(0, legacyError.get());
            assertTrue(successHandle.isDone());
            assertFalse(successHandle.isCancelled());
            assertTrue(failureHandle.isDone());
            assertFalse(failureHandle.isCancelled());

            open.services.shutdown();
            fx.close();
            onFxThread(() -> null);
            assertEquals(DownloadTaskState.SUCCEEDED, managed.task().state());
            assertEquals(DownloadTaskState.FAILED, managedFailure.task().state());
            assertEquals(managedFailureMessage,
                    managedFailure.task().snapshot().failureMessage());
            assertEquals(0, managedSuccess.get());
            assertEquals(0, managedError.get());
            assertEquals(0, managedNotifications.get());
            assertEquals(0, managedFailureSuccess.get());
            assertEquals(0, managedFailureError.get(),
                    "managed failure error callbacks; notifications="
                            + managedFailureNotifications.get());
            assertEquals(0, managedFailureNotifications.get(),
                    "managed failure terminal listeners; error callbacks="
                            + managedFailureError.get());
            assertEquals(0, legacySuccess.get());
            assertEquals(0, legacySuccessError.get());
            assertEquals(0, legacyFailureSuccess.get());
            assertEquals(0, legacyError.get());
            assertEquals(0, open.services.activeManagedDownloadCount());
            assertEquals(0, open.services.activeLegacyDownloadCount());
            assertTrue(successHandle.isDone());
            assertFalse(successHandle.isCancelled());
            assertTrue(failureHandle.isDone());
            assertFalse(failureHandle.isCancelled());
        }
    }

    @Test
    void t33RepeatedShutdownIsIdempotentAcrossChannels() throws Exception {
        OpenedServices open = openServices();
        open.services.shutdownManagedDownloads();
        open.services.shutdownManagedDownloads();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        CountDownLatch firstDone = new CountDownLatch(1);
        AsyncTaskHandle<String> first = open.services.runDownload("after-managed-shutdown",
                () -> "ok", value -> {
                    successCalls.incrementAndGet();
                    firstDone.countDown();
                }, message -> {
                    errorCalls.incrementAndGet();
                    firstDone.countDown();
                });
        await(firstDone, "legacy task did not finish after repeated partial shutdown");
        onFxThread(() -> null);
        assertTrue(first.isDone());
        assertFalse(first.isCancelled());
        assertEquals(0, open.services.activeManagedDownloadCount());
        assertEquals(0, open.services.activeLegacyDownloadCount());

        open.services.shutdown();
        open.services.shutdown();
        AtomicInteger lateWork = new AtomicInteger();
        AsyncTaskHandle<String> lateRun = open.services.runDownload("late-run", () -> {
            lateWork.incrementAndGet();
            return null;
        }, null, null);
        AsyncTaskHandle<String> lateLane = open.services.run(FrontendServices.TaskLane.DOWNLOAD,
                "late-lane", () -> {
                    lateWork.incrementAndGet();
                    return null;
                }, null, null);
        assertTrue(lateRun.isCancelled());
        assertTrue(lateLane.isCancelled());
        assertEquals(0, lateWork.get());
        assertEquals(1, successCalls.get());
        assertEquals(0, errorCalls.get());
        assertEquals(0, open.services.activeManagedDownloadCount());
        assertEquals(0, open.services.activeLegacyDownloadCount());
    }

    @Test
    void t33bRepeatedShutdownDuringRunningManagedCleanupInterruptsOnce() throws Exception {
        assertManagedRepeatedShutdown(true, true);
        assertManagedRepeatedShutdown(true, false);
        assertManagedRepeatedShutdown(false, false);
    }

    @Test
    void t35UnexpectedExecutorRejectionReturnsCancelledLegacyHandles() throws Exception {
        for (Entry entry : legacyEntries()) {
            OpenedServices open = openServices();
            open.executor.failNext(new RejectedExecutionException("injected rejection"));
            AtomicInteger workCalls = new AtomicInteger();
            AtomicInteger successCalls = new AtomicInteger();
            AtomicInteger errorCalls = new AtomicInteger();
            AsyncTaskHandle<String> handle = assertDoesNotThrow(() ->
                    submitLegacy(entry, open.services, "rejected-" + entry, () -> {
                        workCalls.incrementAndGet();
                        return "unexpected";
                    }, value -> successCalls.incrementAndGet(),
                    message -> errorCalls.incrementAndGet()));
            onFxThread(() -> null);
            assertTrue(handle.isDone());
            assertTrue(handle.isCancelled());
            assertEquals(0, workCalls.get());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertRegistrationCounts(open.services, 0, 0);

            SuccessProbe recovery = new SuccessProbe();
            AsyncTaskHandle<String> recovered = submitLegacy(entry, open.services,
                    "recovered-" + entry, recovery.work("ok"), recovery.onSuccess(),
                    recovery.onError());
            recovery.assertSuccess(recovered, "ok", "rejection recovery " + entry);
            assertRegistrationCounts(open.services, 0, 0);
        }
    }

    @Test
    void t36AndT37SynchronousSubmissionFailuresPreserveObjectAndAllowRecovery() throws Exception {
        List<Throwable> failures = List.of(
                new IllegalStateException("injected sync failure"),
                new AssertionError("injected sync error"));
        for (Throwable failure : failures) {
            assertSynchronousSubmissionFailure(Entry.MANAGED, failure);
            assertSynchronousSubmissionFailure(Entry.RUN_DOWNLOAD, failure);
            assertSynchronousSubmissionFailure(Entry.RUN_DOWNLOAD_LANE, failure);
        }
    }

    @Test
    void t40LegacyCancelAndFullShutdownRaceInterruptsOnce() throws Exception {
        for (Entry entry : legacyEntries()) {
            OpenedServices open = openServices();
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch interrupted = new CountDownLatch(1);
            CountDownLatch exited = new CountDownLatch(1);
            AtomicInteger interrupts = new AtomicInteger();
            AtomicInteger successCalls = new AtomicInteger();
            AtomicInteger errorCalls = new AtomicInteger();
            AtomicInteger lateWork = new AtomicInteger();
            AtomicBoolean released = new AtomicBoolean();
            AtomicReference<Throwable> workerFailure = new AtomicReference<>();
            Object monitor = new Object();
            AsyncTaskHandle<String> handle = submitLegacy(entry, open.services,
                    "cancel-shutdown-race-" + entry, () -> {
                        try {
                            entered.countDown();
                            long deadlineNanos = System.nanoTime()
                                    + TimeUnit.SECONDS.toNanos(5);
                            InterruptedException first = null;
                            synchronized (monitor) {
                                while (!released.get()) {
                                    long remainingNanos = deadlineNanos - System.nanoTime();
                                    if (remainingNanos <= 0) {
                                        workerFailure.compareAndSet(null,
                                                new AssertionError(
                                                        "cancel/shutdown race worker exceeded "
                                                                + "release deadline"));
                                        break;
                                    }
                                    long waitMillis = Math.max(1L,
                                            TimeUnit.NANOSECONDS.toMillis(remainingNanos));
                                    try {
                                        monitor.wait(waitMillis);
                                    } catch (InterruptedException error) {
                                        interrupts.incrementAndGet();
                                        interrupted.countDown();
                                        first = error;
                                    }
                                }
                            }
                            if (first != null) {
                                throw first;
                            }
                            return "unexpected";
                        } finally {
                            exited.countDown();
                        }
                    }, value -> successCalls.incrementAndGet(),
                    message -> errorCalls.incrementAndGet());
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                CyclicBarrier barrier = new CyclicBarrier(2);
                AtomicReference<Boolean> cancelResult = new AtomicReference<>();
                AtomicReference<Throwable> threadFailure = new AtomicReference<>();
                Thread canceller = new Thread(() -> {
                    try {
                        barrier.await(5, TimeUnit.SECONDS);
                        cancelResult.set(handle.cancel());
                    } catch (Throwable failure) {
                        threadFailure.compareAndSet(null, failure);
                    }
                }, "contract-legacy-cancel");
                Thread shutter = new Thread(() -> {
                    try {
                        barrier.await(5, TimeUnit.SECONDS);
                        open.services.shutdown();
                    } catch (Throwable failure) {
                        threadFailure.compareAndSet(null, failure);
                    }
                }, "contract-legacy-shutdown");
                canceller.start();
                shutter.start();
                canceller.join(5_000);
                shutter.join(5_000);
                assertFalse(canceller.isAlive());
                assertFalse(shutter.isAlive());
                assertNull(threadFailure.get());
                assertTrue(cancelResult.get());
                await(interrupted, "worker was not interrupted by cancel/shutdown race");
                assertEquals(1, interrupts.get());
                assertTrue(handle.isDone());
                assertTrue(handle.isCancelled());
                AsyncTaskHandle<Void> afterShutdown = open.services.runDownload(
                        "after-cancel-shutdown-race", () -> {
                            lateWork.incrementAndGet();
                            return null;
                        }, null, null);
                assertTrue(afterShutdown.isDone());
                assertTrue(afterShutdown.isCancelled());
            } finally {
                synchronized (monitor) {
                    released.set(true);
                    monitor.notifyAll();
                }
            }
            assertTrue(exited.await(10, TimeUnit.SECONDS));
            rethrowFailure(workerFailure.get());
            assertTrue(open.executor.awaitTermination(10, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals(1, interrupts.get());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertEquals(0, lateWork.get());
        }
    }

    @Test
    void t41ShutdownWhileLegacySubmissionPausedBeforeExecutorAcceptanceCancelsHandle()
            throws Exception {
        for (Entry entry : legacyEntries()) {
            OpenedServices open = openServices();
            AtomicInteger workCalls = new AtomicInteger();
            AtomicInteger successCalls = new AtomicInteger();
            AtomicInteger errorCalls = new AtomicInteger();
            AtomicReference<AsyncTaskHandle<String>> handleRef = new AtomicReference<>();
            AtomicReference<Throwable> submitFailure = new AtomicReference<>();
            AtomicReference<Throwable> shutdownFailure = new AtomicReference<>();
            open.executor.pauseBeforeNextExecute();
            Thread submitThread = new Thread(() -> {
                try {
                    handleRef.set(submitLegacy(entry, open.services,
                            "paused-before-execute-" + entry, () -> {
                                workCalls.incrementAndGet();
                                return "unexpected";
                            }, value -> successCalls.incrementAndGet(),
                            message -> errorCalls.incrementAndGet()));
                } catch (Throwable failure) {
                    submitFailure.set(failure);
                }
            }, "contract-paused-submit-" + entry);
            Thread shutdownThread = new Thread(() -> {
                try {
                    open.services.shutdown();
                } catch (Throwable failure) {
                    shutdownFailure.set(failure);
                }
            }, "contract-paused-shutdown-" + entry);
            submitThread.start();
            try {
                open.executor.awaitPauseEntered();
                shutdownThread.start();
                shutdownThread.join(5_000);
                assertFalse(shutdownThread.isAlive(),
                        "shutdown was blocked by paused legacy submission");
                assertNull(shutdownFailure.get());
                assertEquals(0, open.services.activeManagedDownloadCount());
                assertEquals(0, open.services.activeLegacyDownloadCount());
            } finally {
                open.executor.releasePausedExecute();
                submitThread.join(5_000);
                shutdownThread.join(5_000);
            }
            assertFalse(submitThread.isAlive());
            assertFalse(shutdownThread.isAlive());
            assertNull(submitFailure.get());
            assertNull(shutdownFailure.get());
            assertNotNull(handleRef.get());
            assertTrue(open.executor.awaitTermination(10, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertTrue(handleRef.get().isDone());
            assertTrue(handleRef.get().isCancelled());
            assertEquals(0, workCalls.get());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertEquals(0, open.services.activeManagedDownloadCount());
            assertEquals(0, open.services.activeLegacyDownloadCount());
        }
    }

    @Test
    void b01FreshServiceStartsWithZeroDownloadRegistrations() {
        OpenedServices open = openServices();
        assertRegistrationCounts(open.services, 0, 0);
    }

    @Test
    void b02ManagedRunningAndLegacyQueuedKeepIndependentCounts() throws Exception {
        OpenedServices open = openServices();
        DownloadTask.Managed running = managed("b02-managed-running");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch runningDone = new CountDownLatch(1);
        AtomicInteger runningWork = new AtomicInteger();
        AtomicInteger runningSuccess = new AtomicInteger();
        AtomicInteger runningError = new AtomicInteger();
        try {
            open.services.submitDownloadTask("b02-managed-running", running.control(), () -> {
                runningWork.incrementAndGet();
                entered.countDown();
                try {
                    if (!release.await(30, TimeUnit.SECONDS)) {
                        throw new IOException("b02 blocker timeout");
                    }
                    return "A";
                } catch (InterruptedException interrupted) {
                    throw interrupted;
                }
            }, value -> {
                runningSuccess.incrementAndGet();
                runningDone.countDown();
            }, message -> {
                runningError.incrementAndGet();
                runningDone.countDown();
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertEquals(DownloadTaskState.RUNNING, running.task().state());
            assertRegistrationCounts(open.services, 1, 0);

            SuccessProbe second = new SuccessProbe();
            SuccessProbe third = new SuccessProbe();
            AsyncTaskHandle<String> secondHandle = open.services.runDownload(
                    "b02-legacy-run-download", second.work("B"),
                    second.onSuccess(), second.onError());
            AsyncTaskHandle<String> thirdHandle = open.services.run(
                    FrontendServices.TaskLane.DOWNLOAD, "b02-legacy-lane", third.work("C"),
                    third.onSuccess(), third.onError());
            assertRegistrationCounts(open.services, 1, 2);
            assertEquals(0, second.workCalls());
            assertEquals(0, third.workCalls());
            assertFalse(secondHandle.isDone());
            assertFalse(thirdHandle.isDone());

            release.countDown();
            await(runningDone, "b02 managed task did not complete");
            second.assertSuccess(secondHandle, "B", "b02 runDownload");
            third.assertSuccess(thirdHandle, "C", "b02 lane");
            drainExecutor(open);
            onFxThread(() -> null);
            assertEquals(1, runningWork.get());
            assertEquals(1, runningSuccess.get());
            assertEquals(0, runningError.get());
            assertEquals(DownloadTaskState.SUCCEEDED, running.task().state());
            assertRegistrationCounts(open.services, 0, 0);
        } finally {
            release.countDown();
        }
    }

    @Test
    void b03LegacyRunningAndManagedQueuedKeepIndependentCounts() throws Exception {
        OpenedServices open = openServices();
        SuccessProbe running = new SuccessProbe();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AsyncTaskHandle<String> runningHandle = open.services.runDownload(
                "b03-legacy-running", running.work(() -> {
                    entered.countDown();
                    try {
                        if (!release.await(30, TimeUnit.SECONDS)) {
                            throw new IOException("b03 blocker timeout");
                        }
                        return "A";
                    } catch (InterruptedException interrupted) {
                        throw interrupted;
                    }
                }), running.onSuccess(), running.onError());
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertRegistrationCounts(open.services, 0, 1);
            DownloadTask.Managed second = managed("b03-managed-b");
            DownloadTask.Managed third = managed("b03-managed-c");
            AtomicInteger secondWork = new AtomicInteger();
            AtomicInteger secondSuccess = new AtomicInteger();
            AtomicInteger secondError = new AtomicInteger();
            AtomicInteger thirdWork = new AtomicInteger();
            AtomicInteger thirdSuccess = new AtomicInteger();
            AtomicInteger thirdError = new AtomicInteger();
            CountDownLatch secondDone = new CountDownLatch(1);
            CountDownLatch thirdDone = new CountDownLatch(1);
            assertEquals(FrontendServices.Submission.ACCEPTED,
                    open.services.submitDownloadTask("b03-managed-b", second.control(), () -> {
                        secondWork.incrementAndGet();
                        return "B";
                    }, value -> {
                        secondSuccess.incrementAndGet();
                        secondDone.countDown();
                    }, message -> {
                        secondError.incrementAndGet();
                        secondDone.countDown();
                    }));
            assertEquals(FrontendServices.Submission.ACCEPTED,
                    open.services.submitDownloadTask("b03-managed-c", third.control(), () -> {
                        thirdWork.incrementAndGet();
                        return "C";
                    }, value -> {
                        thirdSuccess.incrementAndGet();
                        thirdDone.countDown();
                    }, message -> {
                        thirdError.incrementAndGet();
                        thirdDone.countDown();
                    }));
            assertEquals(DownloadTaskState.QUEUED, second.task().state());
            assertEquals(DownloadTaskState.QUEUED, third.task().state());
            assertRegistrationCounts(open.services, 2, 1);
            assertEquals(0, secondWork.get());
            assertEquals(0, thirdWork.get());
            assertFalse(runningHandle.isDone());

            release.countDown();
            running.assertSuccess(runningHandle, "A", "b03 running legacy");
            await(secondDone, "b03 managed B did not complete");
            await(thirdDone, "b03 managed C did not complete");
            drainExecutor(open);
            onFxThread(() -> null);
            assertEquals(DownloadTaskState.SUCCEEDED, second.task().state());
            assertEquals(DownloadTaskState.SUCCEEDED, third.task().state());
            assertEquals(1, secondWork.get());
            assertEquals(1, secondSuccess.get());
            assertEquals(0, secondError.get());
            assertEquals(1, thirdWork.get());
            assertEquals(1, thirdSuccess.get());
            assertEquals(0, thirdError.get());
            assertRegistrationCounts(open.services, 0, 0);
        } finally {
            release.countDown();
        }
    }

    @Test
    void b04LegacyQueuedCancellationClearsOnlyLegacyRegistration() throws Exception {
        for (Entry entry : legacyEntries()) {
            OpenedServices open = openServices();
            SuccessProbe blocker = new SuccessProbe();
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AsyncTaskHandle<String> blockerHandle = open.services.runDownload(
                    "b04-blocker", blocker.work(() -> {
                        entered.countDown();
                        try {
                            if (!release.await(30, TimeUnit.SECONDS)) {
                                throw new IOException("b04 blocker timeout");
                            }
                            return "blocker";
                        } catch (InterruptedException interrupted) {
                            throw interrupted;
                        }
                    }), blocker.onSuccess(), blocker.onError());
            DownloadTask.Managed managed = managed("b04-managed");
            AtomicInteger managedWork = new AtomicInteger();
            AtomicInteger managedSuccess = new AtomicInteger();
            AtomicInteger managedError = new AtomicInteger();
            CountDownLatch managedDone = new CountDownLatch(1);
            AtomicInteger queuedWork = new AtomicInteger();
            AtomicInteger queuedSuccess = new AtomicInteger();
            AtomicInteger queuedError = new AtomicInteger();
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertEquals(FrontendServices.Submission.ACCEPTED,
                        open.services.submitDownloadTask("b04-managed", managed.control(), () -> {
                            managedWork.incrementAndGet();
                            return "managed";
                        }, value -> {
                            managedSuccess.incrementAndGet();
                            managedDone.countDown();
                        }, message -> {
                            managedError.incrementAndGet();
                            managedDone.countDown();
                        }));
                AsyncTaskHandle<String> queued = submitLegacy(entry, open.services,
                        "b04-queued-" + entry, () -> {
                            queuedWork.incrementAndGet();
                            return "unexpected";
                        }, value -> queuedSuccess.incrementAndGet(),
                        message -> queuedError.incrementAndGet());
                assertRegistrationCounts(open.services, 1, 2);
                assertTrue(queued.cancel());
                assertTrue(queued.isDone());
                assertTrue(queued.isCancelled());
                assertRegistrationCounts(open.services, 1, 1);

                release.countDown();
                await(managedDone, "b04 managed task did not complete");
                blocker.assertSuccess(blockerHandle, "blocker", "b04 blocker");
                drainExecutor(open);
                onFxThread(() -> null);
                assertEquals(0, queuedWork.get());
                assertEquals(0, queuedSuccess.get());
                assertEquals(0, queuedError.get());
                assertEquals(1, managedWork.get());
                assertEquals(1, managedSuccess.get());
                assertEquals(0, managedError.get());
                assertEquals(DownloadTaskState.SUCCEEDED, managed.task().state());
                assertRegistrationCounts(open.services, 0, 0);
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void b07PartialShutdownKeepsRunningManagedRegistrationAndLegacyQueue() throws Exception {
        OpenedServices open = openServices();
        DownloadTask.Managed running = managed("b07-managed-running");
        DownloadTask task = running.task();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch cleanupEntered = new CountDownLatch(1);
        CountDownLatch releaseCleanup = new CountDownLatch(1);
        CountDownLatch exited = new CountDownLatch(1);
        AtomicInteger runningWork = new AtomicInteger();
        AtomicInteger runningSuccess = new AtomicInteger();
        AtomicInteger runningError = new AtomicInteger();
        AtomicInteger runningNotifications = new AtomicInteger();
        task.addListener(runningNotifications::incrementAndGet);
        try {
            open.services.submitDownloadTask("b07-managed-running", running.control(), () -> {
                runningWork.incrementAndGet();
                entered.countDown();
                try {
                    new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                    return "unexpected";
                } catch (InterruptedException first) {
                    interrupted.countDown();
                    cleanupEntered.countDown();
                    try {
                        if (!releaseCleanup.await(30, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("b07 cleanup timeout");
                        }
                    } catch (InterruptedException second) {
                        throw new IllegalStateException("unexpected cleanup interrupt", second);
                    }
                    throw first;
                } finally {
                    exited.countDown();
                }
            }, value -> runningSuccess.incrementAndGet(),
                    message -> runningError.incrementAndGet());
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            DownloadTask.Managed queued = managed("b07-managed-queued");
            AtomicInteger queuedWork = new AtomicInteger();
            AtomicInteger queuedSuccess = new AtomicInteger();
            AtomicInteger queuedError = new AtomicInteger();
            assertEquals(FrontendServices.Submission.ACCEPTED,
                    open.services.submitDownloadTask("b07-managed-queued", queued.control(),
                            () -> {
                                queuedWork.incrementAndGet();
                                return "unexpected";
                            }, value -> queuedSuccess.incrementAndGet(),
                            message -> queuedError.incrementAndGet()));
            assertEquals(DownloadTaskState.QUEUED, queued.task().state());

            SuccessProbe runDownload = new SuccessProbe();
            SuccessProbe lane = new SuccessProbe();
            AsyncTaskHandle<String> runDownloadHandle = open.services.runDownload(
                    "b07-legacy-run-download", runDownload.work("C"),
                    runDownload.onSuccess(), runDownload.onError());
            AsyncTaskHandle<String> laneHandle = open.services.run(
                    FrontendServices.TaskLane.DOWNLOAD, "b07-legacy-lane", lane.work("D"),
                    lane.onSuccess(), lane.onError());
            assertRegistrationCounts(open.services, 2, 2);

            open.services.shutdownManagedDownloads();
            assertTrue(interrupted.await(5, TimeUnit.SECONDS));
            assertTrue(cleanupEntered.await(5, TimeUnit.SECONDS));
            assertEquals(DownloadTaskState.CANCELLING, task.state());
            assertEquals(DownloadTaskState.CANCELLED, queued.task().state());
            assertRegistrationCounts(open.services, 1, 2);
            assertEquals(0, queuedWork.get());
            assertEquals(0, queuedSuccess.get());
            assertEquals(0, queuedError.get());

            SuccessProbe extra = new SuccessProbe();
            AsyncTaskHandle<String> extraHandle = open.services.runDownload(
                    "b07-legacy-extra", extra.work("E"), extra.onSuccess(), extra.onError());
            assertRegistrationCounts(open.services, 1, 3);
            assertFalse(extraHandle.isDone());
            assertEquals(0, extra.workCalls());

            releaseCleanup.countDown();
            assertTrue(exited.await(5, TimeUnit.SECONDS));
            runDownload.assertSuccess(runDownloadHandle, "C", "b07 runDownload");
            lane.assertSuccess(laneHandle, "D", "b07 lane");
            extra.assertSuccess(extraHandle, "E", "b07 extra");
            drainExecutor(open);
            onFxThread(() -> null);
            assertEquals(DownloadTaskState.CANCELLED, task.state());
            assertEquals(1, runningWork.get());
            assertEquals(0, runningSuccess.get());
            assertEquals(0, runningError.get());
            assertEquals(0, runningNotifications.get());
            assertEquals(0, queuedWork.get());
            assertEquals(0, queuedSuccess.get());
            assertEquals(0, queuedError.get());
            assertRegistrationCounts(open.services, 0, 0);
        } finally {
            releaseCleanup.countDown();
        }
    }

    @Test
    void b08FullShutdownKeepsRunningManagedRegistrationAndClearsLegacySet() throws Exception {
        OpenedServices open = openServices();
        DownloadTask.Managed running = managed("b08-managed-running");
        DownloadTask task = running.task();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch cleanupEntered = new CountDownLatch(1);
        CountDownLatch releaseCleanup = new CountDownLatch(1);
        CountDownLatch exited = new CountDownLatch(1);
        AtomicInteger runningWork = new AtomicInteger();
        AtomicInteger runningSuccess = new AtomicInteger();
        AtomicInteger runningError = new AtomicInteger();
        AtomicInteger runningNotifications = new AtomicInteger();
        task.addListener(runningNotifications::incrementAndGet);
        try {
            open.services.submitDownloadTask("b08-managed-running", running.control(), () -> {
                runningWork.incrementAndGet();
                entered.countDown();
                try {
                    new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                    return "unexpected";
                } catch (InterruptedException first) {
                    interrupted.countDown();
                    cleanupEntered.countDown();
                    try {
                        if (!releaseCleanup.await(30, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("b08 cleanup timeout");
                        }
                    } catch (InterruptedException second) {
                        throw new IllegalStateException("unexpected cleanup interrupt", second);
                    }
                    throw first;
                } finally {
                    exited.countDown();
                }
            }, value -> runningSuccess.incrementAndGet(),
                    message -> runningError.incrementAndGet());
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            DownloadTask.Managed queued = managed("b08-managed-queued");
            AtomicInteger queuedWork = new AtomicInteger();
            AtomicInteger queuedSuccess = new AtomicInteger();
            AtomicInteger queuedError = new AtomicInteger();
            assertEquals(FrontendServices.Submission.ACCEPTED,
                    open.services.submitDownloadTask("b08-managed-queued", queued.control(),
                            () -> {
                                queuedWork.incrementAndGet();
                                return "unexpected";
                            }, value -> queuedSuccess.incrementAndGet(),
                            message -> queuedError.incrementAndGet()));
            assertEquals(DownloadTaskState.QUEUED, queued.task().state());

            AtomicInteger legacyWork = new AtomicInteger();
            AtomicInteger legacySuccess = new AtomicInteger();
            AtomicInteger legacyError = new AtomicInteger();
            AsyncTaskHandle<String> runDownloadHandle = open.services.runDownload(
                    "b08-legacy-run-download", () -> {
                        legacyWork.incrementAndGet();
                        return "unexpected";
                    }, value -> legacySuccess.incrementAndGet(),
                    message -> legacyError.incrementAndGet());
            AsyncTaskHandle<String> laneHandle = open.services.run(
                    FrontendServices.TaskLane.DOWNLOAD, "b08-legacy-lane", () -> {
                        legacyWork.incrementAndGet();
                        return "unexpected";
                    }, value -> legacySuccess.incrementAndGet(),
                    message -> legacyError.incrementAndGet());
            assertRegistrationCounts(open.services, 2, 2);

            open.services.shutdown();
            assertTrue(interrupted.await(5, TimeUnit.SECONDS));
            assertTrue(cleanupEntered.await(5, TimeUnit.SECONDS));
            assertEquals(DownloadTaskState.CANCELLING, task.state());
            assertEquals(DownloadTaskState.CANCELLED, queued.task().state());
            assertRegistrationCounts(open.services, 1, 0);
            assertTrue(runDownloadHandle.isDone());
            assertTrue(runDownloadHandle.isCancelled());
            assertTrue(laneHandle.isDone());
            assertTrue(laneHandle.isCancelled());
            assertEquals(0, legacyWork.get());
            assertEquals(0, legacySuccess.get());
            assertEquals(0, legacyError.get());
            assertEquals(0, queuedWork.get());
            assertEquals(1, exited.getCount());

            releaseCleanup.countDown();
            assertTrue(exited.await(5, TimeUnit.SECONDS));
            assertTrue(open.executor.awaitTermination(10, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals(DownloadTaskState.CANCELLED, task.state());
            assertEquals(1, runningWork.get());
            assertEquals(0, runningSuccess.get());
            assertEquals(0, runningError.get());
            assertEquals(0, runningNotifications.get());
            assertEquals(0, queuedWork.get());
            assertEquals(0, queuedSuccess.get());
            assertEquals(0, queuedError.get());
            assertEquals(0, legacyWork.get());
            assertEquals(0, legacySuccess.get());
            assertEquals(0, legacyError.get());
            assertRegistrationCounts(open.services, 0, 0);
        } finally {
            releaseCleanup.countDown();
        }
    }

    @Test
    void b10UnexpectedExecutorRejectionClearsRegistrationsAndAllowsRecovery() throws Exception {
        OpenedServices open = openServices();
        DownloadTask.Managed rejected = managed("b10-managed-rejected");
        AtomicInteger work = new AtomicInteger();
        AtomicInteger success = new AtomicInteger();
        AtomicInteger error = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        rejected.task().addListener(notifications::incrementAndGet);
        open.executor.failNext(new RejectedExecutionException("b10 managed rejection"));
        FrontendServices.Submission submission = onFxThread(() ->
                open.services.submitDownloadTask("b10-managed-rejected", rejected.control(), () -> {
                    work.incrementAndGet();
                    return "unexpected";
                }, value -> success.incrementAndGet(), message -> error.incrementAndGet()));
        assertEquals(FrontendServices.Submission.REJECTED, submission);
        assertEquals(DownloadTaskState.FAILED, rejected.task().state());
        assertEquals(0, work.get());
        assertEquals(0, success.get());
        assertEquals(1, error.get());
        assertEquals(1, notifications.get());
        assertRegistrationCounts(open.services, 0, 0);

        DownloadTask.Managed recovered = managed("b10-managed-recovered");
        AtomicInteger recoveredWork = new AtomicInteger();
        AtomicInteger recoveredSuccess = new AtomicInteger();
        AtomicInteger recoveredError = new AtomicInteger();
        CountDownLatch recoveredDone = new CountDownLatch(1);
        open.services.submitDownloadTask("b10-managed-recovered", recovered.control(), () -> {
            recoveredWork.incrementAndGet();
            return "managed-ok";
        }, value -> {
            recoveredSuccess.incrementAndGet();
            recoveredDone.countDown();
        }, message -> {
            recoveredError.incrementAndGet();
            recoveredDone.countDown();
        });
        await(recoveredDone, "b10 managed recovery did not complete");
        onFxThread(() -> null);
        assertEquals(DownloadTaskState.SUCCEEDED, recovered.task().state());
        assertEquals(1, recoveredWork.get());
        assertEquals(1, recoveredSuccess.get());
        assertEquals(0, recoveredError.get());
        assertRegistrationCounts(open.services, 0, 0);

        for (Entry entry : legacyEntries()) {
            AtomicInteger legacyWork = new AtomicInteger();
            AtomicInteger legacySuccess = new AtomicInteger();
            AtomicInteger legacyError = new AtomicInteger();
            open.executor.failNext(new RejectedExecutionException("b10 legacy rejection"));
            AsyncTaskHandle<String> rejectedLegacy = assertDoesNotThrow(() ->
                    submitLegacy(entry, open.services, "b10-legacy-rejected-" + entry, () -> {
                        legacyWork.incrementAndGet();
                        return "unexpected";
                    }, value -> legacySuccess.incrementAndGet(),
                    message -> legacyError.incrementAndGet()));
            onFxThread(() -> null);
            assertTrue(rejectedLegacy.isDone());
            assertTrue(rejectedLegacy.isCancelled());
            assertEquals(0, legacyWork.get());
            assertEquals(0, legacySuccess.get());
            assertEquals(0, legacyError.get());
            assertRegistrationCounts(open.services, 0, 0);

            SuccessProbe legacyRecovery = new SuccessProbe();
            AsyncTaskHandle<String> recoveredLegacy = submitLegacy(entry, open.services,
                    "b10-legacy-recovered-" + entry, legacyRecovery.work("legacy-ok"),
                    legacyRecovery.onSuccess(), legacyRecovery.onError());
            legacyRecovery.assertSuccess(recoveredLegacy, "legacy-ok",
                    "b10 legacy recovery " + entry);
            assertRegistrationCounts(open.services, 0, 0);
        }
    }

    @Test
    void b11ShutdownWinsWhileManagedSubmissionPausedBeforeExecutorAcceptance() throws Exception {
        OpenedServices open = openServices();
        DownloadTask.Managed managed = managed("b11-managed");
        AtomicInteger work = new AtomicInteger();
        AtomicInteger success = new AtomicInteger();
        AtomicInteger error = new AtomicInteger();
        AtomicReference<FrontendServices.Submission> submissionRef = new AtomicReference<>();
        AtomicReference<Throwable> submitFailure = new AtomicReference<>();
        AtomicReference<Throwable> shutdownFailure = new AtomicReference<>();
        open.executor.pauseBeforeNextExecute();
        Thread submitThread = new Thread(() -> {
            try {
                submissionRef.set(open.services.submitDownloadTask(
                        "b11-managed", managed.control(), () -> {
                            work.incrementAndGet();
                            return "unexpected";
                        }, value -> success.incrementAndGet(), message -> error.incrementAndGet()));
            } catch (Throwable failure) {
                submitFailure.set(failure);
            }
        }, "b11-paused-managed-submit");
        Thread shutdownThread = new Thread(() -> {
            try {
                open.services.shutdown();
            } catch (Throwable failure) {
                shutdownFailure.set(failure);
            }
        }, "b11-shutdown");
        submitThread.start();
        try {
            open.executor.awaitPauseEntered();
            assertEquals(DownloadTaskState.QUEUED, managed.task().state());
            shutdownThread.start();
            shutdownThread.join(5_000);
            assertFalse(shutdownThread.isAlive(),
                    "download channel shutdown was blocked by paused managed submission");
            assertNull(shutdownFailure.get());
            assertEquals(DownloadTaskState.CANCELLED, managed.task().state());
            assertRegistrationCounts(open.services, 0, 0);
        } finally {
            open.executor.releasePausedExecute();
            submitThread.join(5_000);
            shutdownThread.join(5_000);
        }
        assertFalse(submitThread.isAlive());
        assertFalse(shutdownThread.isAlive());
        assertNull(submitFailure.get());
        assertNull(shutdownFailure.get());
        assertEquals(FrontendServices.Submission.ALREADY_CANCELLED, submissionRef.get());
        assertTrue(open.executor.awaitTermination(10, TimeUnit.SECONDS));
        onFxThread(() -> null);
        assertEquals(0, work.get());
        assertEquals(0, success.get());
        assertEquals(0, error.get());
        assertRegistrationCounts(open.services, 0, 0);
    }

    @Test
    void b15IndependentServicesKeepIndependentDownloadState() throws Exception {
        OpenedServices first = openServices();
        OpenedServices second = openServices();
        DownloadTask.Managed firstBlocking = managed("b15-first");
        CountDownLatch entered = new CountDownLatch(1);
        first.services.submitDownloadTask("b15-first", firstBlocking.control(), () -> {
            entered.countDown();
            try {
                new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                return "unexpected";
            } catch (InterruptedException interrupted) {
                throw interrupted;
            }
        }, value -> { }, message -> { });
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        assertRegistrationCounts(first.services, 1, 0);
        assertRegistrationCounts(second.services, 0, 0);

        first.services.shutdown();
        assertTrue(first.executor.awaitTermination(10, TimeUnit.SECONDS));
        onFxThread(() -> null);
        assertRegistrationCounts(first.services, 0, 0);

        SuccessProbe legacy = new SuccessProbe();
        AsyncTaskHandle<String> legacyHandle = second.services.runDownload(
                "b15-second-legacy", legacy.work("legacy"),
                legacy.onSuccess(), legacy.onError());
        DownloadTask.Managed secondManaged = managed("b15-second-managed");
        AtomicInteger managedWork = new AtomicInteger();
        AtomicInteger managedSuccess = new AtomicInteger();
        AtomicInteger managedError = new AtomicInteger();
        CountDownLatch managedDone = new CountDownLatch(1);
        second.services.submitDownloadTask("b15-second-managed", secondManaged.control(), () -> {
            managedWork.incrementAndGet();
            return "managed";
        }, value -> {
            managedSuccess.incrementAndGet();
            managedDone.countDown();
        }, message -> {
            managedError.incrementAndGet();
            managedDone.countDown();
        });
        legacy.assertSuccess(legacyHandle, "legacy", "b15 second legacy");
        await(managedDone, "b15 second managed task did not complete");
        drainExecutor(second);
        onFxThread(() -> null);
        assertEquals(DownloadTaskState.SUCCEEDED, secondManaged.task().state());
        assertEquals(1, managedWork.get());
        assertEquals(1, managedSuccess.get());
        assertEquals(0, managedError.get());
        assertRegistrationCounts(second.services, 0, 0);
        assertRegistrationCounts(first.services, 0, 0);
    }

    @Test
    void c01ProductionDownloadWorkerUsesExpectedThreadName() throws Exception {
        FrontendServices services = new FrontendServices(backend);
        AtomicReference<String> workerName = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        try {
            services.runDownload("c01-worker-name", () -> {
                workerName.set(Thread.currentThread().getName());
                return "ok";
            }, value -> done.countDown(), message -> done.countDown());
            await(done, "c01 production download did not complete");
            onFxThread(() -> null);
            assertEquals("caml-download-worker", workerName.get());
            assertRegistrationCounts(services, 0, 0);
        } finally {
            services.shutdown();
        }
    }

    @Test
    void c03LegacyAdapterUsesSameFutureTaskForExecutionAndCancellation() throws Exception {
        for (Entry entry : legacyEntries()) {
            AtomicReference<FutureTask<Void>> created = new AtomicReference<>();
            OpenedServices open = openServices(runnable -> {
                FutureTask<Void> task = new FutureTask<>(runnable, null);
                created.set(task);
                return task;
            });
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch exited = new CountDownLatch(1);
            AtomicInteger workCalls = new AtomicInteger();
            AtomicInteger successCalls = new AtomicInteger();
            AtomicInteger errorCalls = new AtomicInteger();
            AsyncTaskHandle<String> handle = submitLegacy(entry, open.services,
                    "c03-" + entry, () -> {
                        workCalls.incrementAndGet();
                        entered.countDown();
                        try {
                            new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                            return "unexpected";
                        } catch (InterruptedException interrupted) {
                            throw interrupted;
                        } finally {
                            exited.countDown();
                        }
                    }, value -> successCalls.incrementAndGet(),
                    message -> errorCalls.incrementAndGet());

            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertEquals(1, open.executor.acceptedCommands.size());
            assertSame(created.get(), open.executor.acceptedCommands.get(0));
            assertTrue(handle.cancel());
            assertTrue(created.get().isCancelled());
            assertTrue(handle.isDone());
            assertTrue(handle.isCancelled());
            assertTrue(exited.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals(1, workCalls.get());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertRegistrationCounts(open.services, 0, 0);
        }
    }

    @Test
    void c14LegacyWorkCompletesBeforeSubmitReturnsAndDeliversOnce() throws Exception {
        for (Entry entry : legacyEntries()) {
            assertLegacyWorkCompletesBeforeSubmitReturns(entry, false);
            assertLegacyWorkCompletesBeforeSubmitReturns(entry, true);
        }
    }

    private void assertLegacyWorkCompletesBeforeSubmitReturns(Entry entry, boolean fail)
            throws Exception {
        OpenedServices open = openServices();
        AtomicInteger workCalls = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicReference<String> successResult = new AtomicReference<>();
        AtomicReference<String> errorMessage = new AtomicReference<>();
        CountDownLatch workDone = new CountDownLatch(1);
        AtomicReference<AsyncTaskHandle<String>> handleRef = new AtomicReference<>();
        AtomicReference<Throwable> submitFailure = new AtomicReference<>();
        open.executor.pauseAfterNextExecute();
        Thread submitThread = new Thread(() -> {
            try {
                handleRef.set(submitLegacy(entry, open.services,
                        "c14-" + entry + "-" + fail, () -> {
                            workCalls.incrementAndGet();
                            workDone.countDown();
                            if (fail) {
                                throw new IOException("c14 controlled failure");
                            }
                            return "c14-ok";
                        }, value -> {
                            successCalls.incrementAndGet();
                            successResult.set(value);
                        }, message -> {
                            errorCalls.incrementAndGet();
                            errorMessage.set(message);
                        }));
            } catch (Throwable failure) {
                submitFailure.set(failure);
            }
        }, "c14-submit-" + entry + "-" + fail);
        submitThread.start();
        try {
            open.executor.awaitAfterPauseEntered();
            assertTrue(workDone.await(5, TimeUnit.SECONDS));
            CountDownLatch workerDrained = new CountDownLatch(1);
            open.executor.execute(workerDrained::countDown);
            assertTrue(workerDrained.await(5, TimeUnit.SECONDS));
            assertRegistrationCounts(open.services, 0, 0);
        } finally {
            open.executor.releaseAfterPausedExecute();
            submitThread.join(5_000);
        }
        assertFalse(submitThread.isAlive());
        assertNull(submitFailure.get());
        AsyncTaskHandle<String> handle = handleRef.get();
        assertNotNull(handle);
        onFxThread(() -> null);
        assertTrue(handle.isDone());
        assertFalse(handle.isCancelled());
        assertEquals(1, workCalls.get());
        if (fail) {
            assertEquals(0, successCalls.get());
            assertEquals(1, errorCalls.get());
            assertNotNull(errorMessage.get());
            assertFalse(errorMessage.get().isBlank());
        } else {
            assertEquals(1, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertEquals("c14-ok", successResult.get());
        }
        assertRegistrationCounts(open.services, 0, 0);
    }

    private void assertFifo(List<Entry> entries) throws Exception {
        OpenedServices open = openServices();
        List<String> labels = List.of("A", "B", "C", "D");
        List<String> order = new CopyOnWriteArrayList<>();
        Map<String, AtomicInteger> workCalls = new HashMap<>();
        for (String label : labels) {
            workCalls.put(label, new AtomicInteger());
        }
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        CountDownLatch callbacks = new CountDownLatch(4);
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        Submitted[] submitted = new Submitted[4];
        try {
            for (int index = 0; index < entries.size(); index++) {
                String label = labels.get(index);
                boolean first = index == 0;
                Submitted item = submitEntry(open, entries.get(index), label,
                        trackedWork(label, first ? firstEntered : null,
                                first ? releaseFirst : null, order,
                                workCalls.get(label), active, maxActive),
                        value -> {
                            successCalls.incrementAndGet();
                            callbacks.countDown();
                        }, message -> {
                            errorCalls.incrementAndGet();
                            callbacks.countDown();
                        });
                submitted[index] = item;
            }
            assertTrue(firstEntered.await(5, TimeUnit.SECONDS),
                    "first entry did not enter its work body");
            if (submitted[0].managed()) {
                assertEquals(DownloadTaskState.RUNNING, submitted[0].task().state());
            } else {
                assertFalse(submitted[0].handle().isDone());
            }
            for (int index = 1; index < entries.size(); index++) {
                String label = labels.get(index);
                assertEquals(0, workCalls.get(label).get(),
                        label + " started before the first entry was released");
                Submitted queued = submitted[index];
                if (queued.managed()) {
                    assertEquals(DownloadTaskState.QUEUED, queued.task().state());
                } else {
                    assertFalse(queued.handle().isDone());
                }
            }
            assertEquals(List.of("A"), order);
        } finally {
            releaseFirst.countDown();
        }
        await(callbacks, "FIFO callbacks did not finish");
        onFxThread(() -> null);
        assertEquals(labels, order);
        for (String label : labels) {
            assertEquals(1, workCalls.get(label).get(), label + " work count");
        }
        assertEquals(1, maxActive.get());
        assertEquals(0, active.get());
        assertEquals(4, successCalls.get());
        assertEquals(0, errorCalls.get());
        for (Submitted submittedItem : submitted) {
            assertSubmittedSucceeded(submittedItem);
        }
        assertEquals(0, open.services.activeManagedDownloadCount());
    }

    private void assertNextWaitsForPreviousExit(Entry previous) throws Exception {
        OpenedServices open = openServices();
        List<String> events = new CopyOnWriteArrayList<>();
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        AtomicInteger previousInterrupts = new AtomicInteger();
        AtomicInteger previousSuccess = new AtomicInteger();
        AtomicInteger previousError = new AtomicInteger();
        AtomicInteger nextSuccess = new AtomicInteger();
        AtomicInteger nextError = new AtomicInteger();
        CountDownLatch previousEntered = new CountDownLatch(1);
        CountDownLatch cleanupEntered = new CountDownLatch(1);
        CountDownLatch releaseCleanup = new CountDownLatch(1);
        CountDownLatch nextEntered = new CountDownLatch(1);
        CountDownLatch nextDone = new CountDownLatch(1);
        AsyncTaskHandle<String> previousHandle = submitLegacy(previous, open.services,
                "cleanup-previous", () -> {
                    events.add("A-enter");
                    int current = active.incrementAndGet();
                    maxActive.accumulateAndGet(current, Math::max);
                    previousEntered.countDown();
                    try {
                        new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                        return "unexpected";
                    } catch (InterruptedException first) {
                        previousInterrupts.incrementAndGet();
                        events.add("A-cleanup");
                        cleanupEntered.countDown();
                        try {
                            if (!releaseCleanup.await(30, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("cleanup timeout");
                            }
                        } catch (InterruptedException second) {
                            throw new IllegalStateException("unexpected cleanup interrupt", second);
                        }
                        throw first;
                    } finally {
                        events.add("A-exit");
                        active.decrementAndGet();
                    }
                }, value -> previousSuccess.incrementAndGet(),
                message -> previousError.incrementAndGet());
        try {
            assertTrue(previousEntered.await(5, TimeUnit.SECONDS));
            DownloadTask.Managed next = managed("cleanup-next");
            open.services.submitDownloadTask("cleanup-next", next.control(), () -> {
                events.add("B-enter");
                int current = active.incrementAndGet();
                maxActive.accumulateAndGet(current, Math::max);
                nextEntered.countDown();
                try {
                    return "ok";
                } finally {
                    active.decrementAndGet();
                }
            }, value -> {
                nextSuccess.incrementAndGet();
                nextDone.countDown();
            }, message -> {
                nextError.incrementAndGet();
                nextDone.countDown();
            });
            assertTrue(previousHandle.cancel());
            assertTrue(cleanupEntered.await(5, TimeUnit.SECONDS));
            assertTrue(previousHandle.isDone());
            assertTrue(previousHandle.isCancelled());
            assertEquals(1, nextEntered.getCount());
            assertFalse(events.contains("A-exit"));
            assertFalse(events.contains("B-enter"));
            releaseCleanup.countDown();
            assertTrue(nextEntered.await(5, TimeUnit.SECONDS));
            await(nextDone, "next work did not finish");
            onFxThread(() -> null);
            assertTrue(events.indexOf("A-exit") >= 0);
            assertTrue(events.indexOf("B-enter") >= 0);
            assertTrue(events.indexOf("A-exit") < events.indexOf("B-enter"));
            assertEquals(1, previousInterrupts.get());
            assertEquals(1, maxActive.get());
            assertEquals(0, active.get());
            assertEquals(0, previousSuccess.get());
            assertEquals(0, previousError.get());
            assertEquals(1, nextSuccess.get());
            assertEquals(0, nextError.get());
            assertEquals(DownloadTaskState.SUCCEEDED, next.task().state());
        } finally {
            releaseCleanup.countDown();
        }
    }

    private void assertLegacySuccess(Entry entry) throws Exception {
        OpenedServices open = openServices();
        CountDownLatch success = new CountDownLatch(1);
        CountDownLatch error = new CountDownLatch(1);
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicBoolean callbackOnFx = new AtomicBoolean();
        AsyncTaskHandle<String> handle = submitLegacy(entry, open.services, "legacy-success",
                () -> "value", value -> {
                    successCalls.incrementAndGet();
                    callbackOnFx.set(Platform.isFxApplicationThread());
                    success.countDown();
                }, message -> {
                    errorCalls.incrementAndGet();
                    error.countDown();
                });
        assertTrue(success.await(5, TimeUnit.SECONDS));
        onFxThread(() -> null);
        assertEquals(1, successCalls.get());
        assertEquals(0, errorCalls.get());
        assertTrue(callbackOnFx.get());
        assertTrue(handle.isDone());
        assertFalse(handle.isCancelled());
        assertFalse(handle.cancel());
    }

    private void assertLegacyFailure(Entry entry) throws Exception {
        OpenedServices open = openServices();
        CountDownLatch success = new CountDownLatch(1);
        CountDownLatch error = new CountDownLatch(1);
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicBoolean callbackOnFx = new AtomicBoolean();
        AtomicReference<String> message = new AtomicReference<>();
        AsyncTaskHandle<String> handle = submitLegacy(entry, open.services,
                "legacy-failure", () -> {
                    throw new IOException("controlled legacy failure");
                }, value -> {
                    successCalls.incrementAndGet();
                    success.countDown();
                }, text -> {
                    errorCalls.incrementAndGet();
                    message.set(text);
                    callbackOnFx.set(Platform.isFxApplicationThread());
                    error.countDown();
                });
        assertTrue(error.await(5, TimeUnit.SECONDS));
        onFxThread(() -> null);
        assertEquals(0, successCalls.get());
        assertEquals(1, errorCalls.get());
        assertNotNull(message.get());
        assertFalse(message.get().isBlank());
        assertTrue(callbackOnFx.get());
        assertTrue(handle.isDone());
        assertFalse(handle.isCancelled());
        assertFalse(handle.cancel());
    }

    private void assertLegacyQueuedCancellation(Entry entry) throws Exception {
        OpenedServices open = openServices();
        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        open.services.runDownload("queued-cancel-blocker", () -> {
            blockerEntered.countDown();
            if (!releaseBlocker.await(30, TimeUnit.SECONDS)) {
                throw new IOException("blocker timeout");
            }
            return null;
        }, null, null);
        try {
            assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));
            assertRegistrationCounts(open.services, 0, 1);
            AtomicInteger workCalls = new AtomicInteger();
            AtomicInteger successCalls = new AtomicInteger();
            AtomicInteger errorCalls = new AtomicInteger();
            AsyncTaskHandle<String> queued = submitLegacy(entry, open.services,
                    "queued-cancel-" + entry, () -> {
                        workCalls.incrementAndGet();
                        return "unexpected";
                    }, value -> successCalls.incrementAndGet(),
                    message -> errorCalls.incrementAndGet());
            assertRegistrationCounts(open.services, 0, 2);
            assertTrue(queued.cancel());
            assertTrue(queued.isDone());
            assertTrue(queued.isCancelled());
            assertRegistrationCounts(open.services, 0, 1);
            releaseBlocker.countDown();
            CountDownLatch sentinel = new CountDownLatch(1);
            open.executor.execute(sentinel::countDown);
            await(sentinel, "queue sentinel did not run");
            onFxThread(() -> null);
            assertEquals(0, workCalls.get());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertTrue(queued.isDone());
            assertTrue(queued.isCancelled());
            assertRegistrationCounts(open.services, 0, 0);
        } finally {
            releaseBlocker.countDown();
        }
    }

    private void assertLegacyRunningCancellation(Entry entry) throws Exception {
        OpenedServices open = openServices();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch cleanupEntered = new CountDownLatch(1);
        CountDownLatch releaseCleanup = new CountDownLatch(1);
        CountDownLatch exited = new CountDownLatch(1);
        CountDownLatch successorEntered = new CountDownLatch(1);
        CountDownLatch successorDone = new CountDownLatch(1);
        AtomicInteger interrupts = new AtomicInteger();
        AtomicInteger cleanupInterrupts = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicInteger successorWork = new AtomicInteger();
        AtomicInteger successorSuccess = new AtomicInteger();
        AtomicInteger successorError = new AtomicInteger();
        AtomicBoolean successorInterrupted = new AtomicBoolean();
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        AsyncTaskHandle<String> running = submitLegacy(entry, open.services,
                "running-cancel-" + entry, () -> {
                    int current = active.incrementAndGet();
                    maxActive.accumulateAndGet(current, Math::max);
                    entered.countDown();
                    try {
                        new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                        return "unexpected";
                    } catch (InterruptedException first) {
                        interrupts.incrementAndGet();
                        interrupted.countDown();
                        cleanupEntered.countDown();
                        try {
                            if (!releaseCleanup.await(30, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("cleanup timeout");
                            }
                        } catch (InterruptedException second) {
                            cleanupInterrupts.incrementAndGet();
                        }
                        throw first;
                    } finally {
                        active.decrementAndGet();
                        exited.countDown();
                    }
                }, value -> successCalls.incrementAndGet(),
                message -> errorCalls.incrementAndGet());
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(running.cancel());
            assertTrue(interrupted.await(5, TimeUnit.SECONDS));
            assertTrue(cleanupEntered.await(5, TimeUnit.SECONDS));
            assertTrue(running.isDone());
            assertTrue(running.isCancelled());
            assertEquals(1, exited.getCount());
            assertEquals(0, open.services.activeLegacyDownloadCount());
            assertEquals(0, open.services.activeManagedDownloadCount());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());

            AsyncTaskHandle<String> successor = submitLegacy(entry, open.services,
                    "running-successor-" + entry, () -> {
                        successorWork.incrementAndGet();
                        int current = active.incrementAndGet();
                        maxActive.accumulateAndGet(current, Math::max);
                        successorInterrupted.set(Thread.currentThread().isInterrupted());
                        successorEntered.countDown();
                        try {
                            return "ok";
                        } finally {
                            active.decrementAndGet();
                        }
                    }, value -> {
                        successorSuccess.incrementAndGet();
                        successorDone.countDown();
                    }, message -> {
                        successorError.incrementAndGet();
                        successorDone.countDown();
                    });
            assertEquals(1, successorEntered.getCount());
            assertEquals(0, successorWork.get());
            releaseCleanup.countDown();
            assertTrue(exited.await(5, TimeUnit.SECONDS));
            assertTrue(successorEntered.await(5, TimeUnit.SECONDS));
            await(successorDone, "successor did not complete after running cancellation");
            onFxThread(() -> null);
            assertEquals(1, interrupts.get());
            assertEquals(0, cleanupInterrupts.get());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertEquals(1, successorWork.get());
            assertEquals(1, successorSuccess.get());
            assertEquals(0, successorError.get());
            assertFalse(successorInterrupted.get());
            assertTrue(successor.isDone());
            assertFalse(successor.isCancelled());
            assertEquals(1, maxActive.get());
            assertEquals(0, active.get());
            assertRegistrationCounts(open.services, 0, 0);
        } finally {
            releaseCleanup.countDown();
        }
    }

    private void assertLegacyCancelledWorkOutcome(Entry entry, boolean fail) throws Exception {
        OpenedServices open = openServices();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch cleanupEntered = new CountDownLatch(1);
        CountDownLatch releaseCleanup = new CountDownLatch(1);
        CountDownLatch exited = new CountDownLatch(1);
        AtomicInteger interrupts = new AtomicInteger();
        AtomicInteger cleanupInterrupts = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AsyncTaskHandle<String> handle = submitLegacy(entry, open.services,
                "cancelled-outcome-" + fail + "-" + entry, () -> {
                    entered.countDown();
                    try {
                        new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                        return "unexpected";
                    } catch (InterruptedException first) {
                        interrupts.incrementAndGet();
                        interrupted.countDown();
                        cleanupEntered.countDown();
                        try {
                            if (!releaseCleanup.await(30, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("cleanup timeout");
                            }
                        } catch (InterruptedException second) {
                            cleanupInterrupts.incrementAndGet();
                        }
                        if (fail) {
                            throw new IOException("independent failure after cancel");
                        }
                        return "normal return after cancel";
                    } finally {
                        exited.countDown();
                    }
                }, value -> successCalls.incrementAndGet(),
                message -> errorCalls.incrementAndGet());
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(handle.cancel());
            assertTrue(interrupted.await(5, TimeUnit.SECONDS));
            assertTrue(cleanupEntered.await(5, TimeUnit.SECONDS));
            releaseCleanup.countDown();
            assertTrue(exited.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertTrue(handle.isDone());
            assertTrue(handle.isCancelled());
            assertEquals(1, interrupts.get());
            assertEquals(0, cleanupInterrupts.get());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());
        } finally {
            releaseCleanup.countDown();
        }
    }

    private void assertRepeatedCancel(Entry entry) throws Exception {
        OpenedServices open = openServices();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch cleanupEntered = new CountDownLatch(1);
        CountDownLatch releaseCleanup = new CountDownLatch(1);
        CountDownLatch exited = new CountDownLatch(1);
        AtomicInteger interrupts = new AtomicInteger();
        AtomicInteger cleanupInterrupts = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AsyncTaskHandle<String> handle = submitLegacy(entry, open.services,
                "repeated-cancel-" + entry, () -> {
                    entered.countDown();
                    try {
                        new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                        return "unexpected";
                    } catch (InterruptedException first) {
                        interrupts.incrementAndGet();
                        cleanupEntered.countDown();
                        try {
                            if (!releaseCleanup.await(30, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("cleanup timeout");
                            }
                        } catch (InterruptedException second) {
                            cleanupInterrupts.incrementAndGet();
                        }
                        throw first;
                    } finally {
                        exited.countDown();
                    }
                }, value -> successCalls.incrementAndGet(),
                message -> errorCalls.incrementAndGet());
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            boolean firstCancel = handle.cancel();
            assertTrue(firstCancel, "第一次逻辑 cancel 应返回 true");
            assertTrue(cleanupEntered.await(5, TimeUnit.SECONDS));
            boolean secondCancel = handle.cancel();
            assertTrue(secondCancel, "当前 JDK 25 下第二次逻辑 cancel 仍返回 true");
            assertTrue(handle.isDone());
            assertTrue(handle.isCancelled());
            assertEquals(1, interrupts.get());
            assertEquals(0, cleanupInterrupts.get());
            releaseCleanup.countDown();
            assertTrue(exited.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals(1, interrupts.get());
            assertEquals(0, cleanupInterrupts.get());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());
        } finally {
            releaseCleanup.countDown();
        }
    }

    private void assertManagedRepeatedShutdown(boolean firstPartial, boolean secondPartial)
            throws Exception {
        OpenedServices open = openServices();
        assertRegistrationCounts(open.services, 0, 0);
        DownloadTask.Managed managed = managed("repeated-shutdown-managed");
        DownloadTask task = managed.task();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch cleanupEntered = new CountDownLatch(1);
        CountDownLatch releaseCleanup = new CountDownLatch(1);
        CountDownLatch exited = new CountDownLatch(1);
        AtomicInteger workCalls = new AtomicInteger();
        AtomicInteger interrupts = new AtomicInteger();
        AtomicInteger cleanupInterrupts = new AtomicInteger();
        AtomicInteger exits = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        task.addListener(notifications::incrementAndGet);
        try {
            open.services.submitDownloadTask("repeated-shutdown-managed", managed.control(), () -> {
                workCalls.incrementAndGet();
                entered.countDown();
                try {
                    new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                    return "unexpected";
                } catch (InterruptedException first) {
                    interrupts.incrementAndGet();
                    interrupted.countDown();
                    cleanupEntered.countDown();
                    try {
                        if (!releaseCleanup.await(30, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("cleanup timeout");
                        }
                    } catch (InterruptedException second) {
                        cleanupInterrupts.incrementAndGet();
                    }
                    throw first;
                } finally {
                    exits.incrementAndGet();
                    exited.countDown();
                }
            }, value -> successCalls.incrementAndGet(),
                    message -> errorCalls.incrementAndGet());
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            applyShutdown(open.services, firstPartial);
            assertTrue(interrupted.await(5, TimeUnit.SECONDS),
                    "managed task was not interrupted by first shutdown");
            assertTrue(cleanupEntered.await(5, TimeUnit.SECONDS));
            assertEquals(DownloadTaskState.CANCELLING, task.state());
            assertEquals(0, exits.get(), "managed worker exited before cleanup release");
            assertEquals(1, interrupts.get());
            assertEquals(0, cleanupInterrupts.get());
            assertEquals(0, notifications.get());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertRegistrationCounts(open.services, 1, 0);

            applyShutdown(open.services, secondPartial);
            assertEquals(DownloadTaskState.CANCELLING, task.state());
            assertEquals(0, exits.get(),
                    "managed worker exited during repeated shutdown; cleanupInterrupts="
                            + cleanupInterrupts.get());
            assertRegistrationCounts(open.services, 1, 0);
            assertEquals(1, interrupts.get());
            assertEquals(0, cleanupInterrupts.get(),
                    "managed cleanup interrupts after repeated shutdown");
            assertEquals(0, notifications.get());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());
        } finally {
            releaseCleanup.countDown();
        }
        assertTrue(exited.await(5, TimeUnit.SECONDS));
        if (firstPartial && secondPartial) {
            CountDownLatch sentinelDone = new CountDownLatch(1);
            AtomicInteger sentinelSuccess = new AtomicInteger();
            AsyncTaskHandle<String> sentinel = open.services.runDownload(
                    "partial-repeated-shutdown-sentinel", () -> "ok",
                    value -> {
                        sentinelSuccess.incrementAndGet();
                        sentinelDone.countDown();
                    }, message -> sentinelDone.countDown());
            await(sentinelDone,
                    "legacy channel did not remain usable after repeated partial shutdown");
            onFxThread(() -> null);
            assertTrue(sentinel.isDone());
            assertFalse(sentinel.isCancelled());
            assertEquals(1, sentinelSuccess.get());
        } else {
            assertTrue(open.executor.awaitTermination(10, TimeUnit.SECONDS),
                    "download executor did not terminate after repeated full shutdown");
        }
        onFxThread(() -> null);
        assertEquals(DownloadTaskState.CANCELLED, task.state());
        assertEquals(1, workCalls.get());
        assertEquals(1, exits.get());
        assertEquals(1, interrupts.get());
        assertEquals(0, cleanupInterrupts.get());
        assertEquals(0, notifications.get());
        assertEquals(0, successCalls.get());
        assertEquals(0, errorCalls.get());
        assertRegistrationCounts(open.services, 0, 0);
    }

    private static void applyShutdown(FrontendServices services, boolean partial) {
        if (partial) {
            services.shutdownManagedDownloads();
        } else {
            services.shutdown();
        }
    }

    private void assertNullCallbacks(Entry entry) throws Exception {
        OpenedServices open = openServices();
        List<boolean[]> scenarios = List.of(
                new boolean[]{false, false, true},
                new boolean[]{false, true, false},
                new boolean[]{false, true, true},
                new boolean[]{true, false, true},
                new boolean[]{true, true, false},
                new boolean[]{true, true, true});
        for (boolean[] scenario : scenarios) {
            boolean fail = scenario[0];
            boolean successNull = scenario[1];
            boolean errorNull = scenario[2];
            AtomicInteger successCalls = new AtomicInteger();
            AtomicInteger errorCalls = new AtomicInteger();
            AtomicReference<String> errorText = new AtomicReference<>();
            Consumer<String> onSuccess = successNull ? null : value -> {
                successCalls.incrementAndGet();
            };
            Consumer<String> onError = errorNull ? null : text -> {
                errorCalls.incrementAndGet();
                errorText.set(text);
            };
            AsyncTaskHandle<String> handle = submitLegacy(entry, open.services,
                    "null-callback-" + fail + "-" + successNull + "-" + errorNull, () -> {
                        if (fail) {
                            throw new IOException("controlled null callback failure");
                        }
                        return "ok";
                    }, onSuccess, onError);
            drainExecutor(open);
            onFxThread(() -> null);
            assertTrue(handle.isDone());
            assertFalse(handle.isCancelled());
            assertFalse(handle.cancel());
            if (fail) {
                assertEquals(0, successCalls.get());
                assertEquals(errorNull ? 0 : 1, errorCalls.get());
                if (!errorNull) {
                    assertNotNull(errorText.get());
                    assertFalse(errorText.get().isBlank());
                }
            } else {
                assertEquals(successNull ? 0 : 1, successCalls.get());
                assertEquals(0, errorCalls.get());
            }
        }
        SuccessProbe successor = new SuccessProbe();
        AsyncTaskHandle<String> handle = submitLegacy(entry, open.services,
                "null-callback-successor-" + entry, successor.work("ok"),
                successor.onSuccess(), successor.onError());
        successor.assertSuccess(handle, "ok", "null callback successor " + entry);
    }

    private void assertSynchronousSubmissionFailure(Entry entry, Throwable failure) throws Exception {
        OpenedServices open = openServices();
        AtomicInteger workCalls = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicInteger startedCalls = new AtomicInteger();
        open.executor.failNext(failure);
        if (entry == Entry.MANAGED) {
            DownloadTask.Managed managed = managed("sync-failure-" + failure.getClass().getSimpleName());
            Throwable thrown = assertThrows(Throwable.class, () ->
                    open.services.startManagedDownload(managed,
                            "sync-failure", () -> {
                                workCalls.incrementAndGet();
                                return "unexpected";
                            }, value -> successCalls.incrementAndGet(),
                            message -> errorCalls.incrementAndGet(),
                            task -> startedCalls.incrementAndGet(), task -> { }));
            assertSame(failure, thrown);
            assertEquals(DownloadTaskState.FAILED, managed.task().state());
            assertEquals(0, startedCalls.get());
            assertEquals(0, workCalls.get());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());
            assertEquals(0, open.services.activeManagedDownloadCount());
        } else {
            Throwable thrown = assertThrows(Throwable.class, () ->
                    submitLegacy(entry, open.services,
                            "sync-failure-" + failure.getClass().getSimpleName(), () -> {
                                workCalls.incrementAndGet();
                                return "unexpected";
                            }, value -> successCalls.incrementAndGet(),
                            message -> errorCalls.incrementAndGet()));
            assertSame(failure, thrown);
            assertEquals(0, workCalls.get());
            assertEquals(0, successCalls.get());
            assertEquals(0, errorCalls.get());
            onFxThread(() -> null);
        }
        assertRegistrationCounts(open.services, 0, 0);

        CountDownLatch recovery = new CountDownLatch(1);
        AtomicInteger recoverySuccess = new AtomicInteger();
        AtomicInteger recoveryError = new AtomicInteger();
        if (entry == Entry.MANAGED) {
            DownloadTask.Managed recovered = managed("recovered-managed");
            open.services.submitDownloadTask("recovered-managed", recovered.control(),
                    () -> "ok", value -> {
                        recoverySuccess.incrementAndGet();
                        recovery.countDown();
                    }, message -> {
                        recoveryError.incrementAndGet();
                        recovery.countDown();
                    });
            await(recovery, "managed entry did not recover after submission failure");
            onFxThread(() -> null);
            assertEquals(DownloadTaskState.SUCCEEDED, recovered.task().state());
        } else {
            AsyncTaskHandle<String> recovered = submitLegacy(entry, open.services,
                    "recovered-" + failure.getClass().getSimpleName(), () -> "ok",
                    value -> {
                        recoverySuccess.incrementAndGet();
                        recovery.countDown();
                    }, message -> {
                        recoveryError.incrementAndGet();
                        recovery.countDown();
                    });
            await(recovery, "legacy entry did not recover after submission failure");
            onFxThread(() -> null);
            assertTrue(recovered.isDone());
            assertFalse(recovered.isCancelled());
        }
        assertEquals(1, recoverySuccess.get());
        assertEquals(0, recoveryError.get());
        assertRegistrationCounts(open.services, 0, 0);
    }

    private static List<Entry> legacyEntries() {
        return List.of(Entry.RUN_DOWNLOAD, Entry.RUN_DOWNLOAD_LANE);
    }

    private OpenedServices openServices() {
        TestDownloadExecutor executor = new TestDownloadExecutor();
        FrontendServices services = new FrontendServices(backend, executor);
        OpenedServices opened = new OpenedServices(services, executor);
        openedServices.add(opened);
        return opened;
    }

    private OpenedServices openServices(LegacyDownloadAdapter.FutureTaskFactory factory) {
        TestDownloadExecutor executor = new TestDownloadExecutor();
        FrontendServices services = new FrontendServices(backend, executor, factory);
        OpenedServices opened = new OpenedServices(services, executor);
        openedServices.add(opened);
        return opened;
    }

    private static Submitted submitEntry(OpenedServices open, Entry entry, String label,
                                         FrontendServices.IoSupplier<String> supplier,
                                         Consumer<String> onSuccess,
                                         Consumer<String> onError) {
        if (entry == Entry.MANAGED) {
            DownloadTask.Managed managed = managed(label);
            FrontendServices.Submission submission = open.services.submitDownloadTask(
                    label, managed.control(), supplier, onSuccess, onError);
            assertEquals(FrontendServices.Submission.ACCEPTED, submission);
            return new Submitted(managed.task(), null);
        }
        return new Submitted(null, submitLegacy(entry, open.services, label, supplier,
                onSuccess, onError));
    }

    private static AsyncTaskHandle<String> submitLegacy(Entry entry, FrontendServices services,
                                                        String label,
                                                        FrontendServices.IoSupplier<String> supplier,
                                                        Consumer<String> onSuccess,
                                                        Consumer<String> onError) {
        return entry == Entry.RUN_DOWNLOAD
                ? services.runDownload(label, supplier, onSuccess, onError)
                : services.run(FrontendServices.TaskLane.DOWNLOAD, label, supplier,
                onSuccess, onError);
    }

    private static void assertSubmittedSucceeded(Submitted submitted) {
        if (submitted.managed()) {
            assertEquals(DownloadTaskState.SUCCEEDED, submitted.task().state());
        } else {
            assertTrue(submitted.handle().isDone());
            assertFalse(submitted.handle().isCancelled());
        }
    }

    private static DownloadTask.Managed managed(String subject) {
        return DownloadTask.createManaged(
                "download.progress.title", new Object[]{subject}, subject);
    }

    private static FrontendServices.IoSupplier<String> trackedWork(
            String label, CountDownLatch entered, CountDownLatch release,
            List<String> order, AtomicInteger workCalls, AtomicInteger active,
            AtomicInteger maxActive) {
        return () -> {
            workCalls.incrementAndGet();
            int current = active.incrementAndGet();
            maxActive.accumulateAndGet(current, Math::max);
            try {
                order.add(label);
                if (entered != null) {
                    entered.countDown();
                }
                if (release != null && !release.await(15, TimeUnit.SECONDS)) {
                    throw new IOException("timed out waiting to release " + label);
                }
                return label;
            } finally {
                active.decrementAndGet();
            }
        };
    }

    private static void drainExecutor(OpenedServices open) throws InterruptedException {
        CountDownLatch drained = new CountDownLatch(1);
        open.executor.execute(drained::countDown);
        await(drained, "download executor did not drain");
    }

    private static void assertRegistrationCounts(FrontendServices services,
                                                 int managed, int legacy) {
        assertEquals(managed, services.activeManagedDownloadCount(),
                "active managed download registrations");
        assertEquals(legacy, services.activeLegacyDownloadCount(),
                "active legacy download registrations");
    }

    private static void await(CountDownLatch latch, String message) throws InterruptedException {
        assertTrue(latch.await(15, TimeUnit.SECONDS), message);
    }

    private static final class SuccessProbe {
        private final AtomicInteger workCalls = new AtomicInteger();
        private final AtomicInteger successCalls = new AtomicInteger();
        private final AtomicInteger errorCalls = new AtomicInteger();
        private final AtomicReference<String> result = new AtomicReference<>();
        private final AtomicReference<String> errorMessage = new AtomicReference<>();
        private final CountDownLatch callback = new CountDownLatch(1);

        private FrontendServices.IoSupplier<String> work(String value) {
            return work(() -> value);
        }

        private FrontendServices.IoSupplier<String> work(
                FrontendServices.IoSupplier<String> supplier) {
            return () -> {
                workCalls.incrementAndGet();
                return supplier.get();
            };
        }

        private Consumer<String> onSuccess() {
            return value -> {
                successCalls.incrementAndGet();
                result.set(value);
                callback.countDown();
            };
        }

        private Consumer<String> onError() {
            return message -> {
                errorCalls.incrementAndGet();
                errorMessage.set(message);
                callback.countDown();
            };
        }

        private int workCalls() {
            return workCalls.get();
        }

        private void assertSuccess(AsyncTaskHandle<String> handle, String expectedResult,
                                   String label) throws Exception {
            assertTrue(callback.await(15, TimeUnit.SECONDS),
                    label + " did not deliver any callback; work calls=" + workCalls.get());
            onFxThread(() -> null);
            assertEquals(1, workCalls.get(), label + " work calls");
            assertEquals(1, successCalls.get(),
                    label + " success calls; error=" + errorMessage.get()
                            + ", result=" + result.get());
            assertEquals(0, errorCalls.get(),
                    label + " error calls; message=" + errorMessage.get());
            assertEquals(expectedResult, result.get(), label + " success result");
            assertTrue(handle.isDone(), label + " handle not done");
            assertFalse(handle.isCancelled(), label + " handle cancelled");
        }
    }

    private enum Entry {
        MANAGED,
        RUN_DOWNLOAD,
        RUN_DOWNLOAD_LANE
    }

    private record Submitted(DownloadTask task, AsyncTaskHandle<String> handle) {
        private boolean managed() {
            return task != null;
        }
    }

    private record OpenedServices(FrontendServices services, TestDownloadExecutor executor) {
    }

    private static final class TestDownloadExecutor extends ThreadPoolExecutor {
        private final AtomicReference<Throwable> nextSubmitFailure = new AtomicReference<>();
        private final AtomicBoolean pauseBeforeNextExecute = new AtomicBoolean();
        private final CountDownLatch pauseEntered = new CountDownLatch(1);
        private final CountDownLatch pauseRelease = new CountDownLatch(1);
        private final AtomicBoolean pauseAfterNextExecute = new AtomicBoolean();
        private final CountDownLatch afterPauseEntered = new CountDownLatch(1);
        private final CountDownLatch afterPauseRelease = new CountDownLatch(1);
        private final List<Runnable> acceptedCommands = new CopyOnWriteArrayList<>();

        private TestDownloadExecutor() {
            super(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), runnable -> {
                Thread thread = new Thread(runnable, "caml-contract-download-worker");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
        }

        private void failNext(Throwable failure) {
            nextSubmitFailure.set(failure);
        }

        private void pauseBeforeNextExecute() {
            pauseBeforeNextExecute.set(true);
        }

        private void awaitPauseEntered() throws InterruptedException {
            assertTrue(pauseEntered.await(5, TimeUnit.SECONDS),
                    "submission did not reach execute pause");
        }

        private void releasePausedExecute() {
            pauseRelease.countDown();
        }

        private void pauseAfterNextExecute() {
            pauseAfterNextExecute.set(true);
        }

        private void awaitAfterPauseEntered() throws InterruptedException {
            assertTrue(afterPauseEntered.await(5, TimeUnit.SECONDS),
                    "submission did not reach post-acceptance pause");
        }

        private void releaseAfterPausedExecute() {
            afterPauseRelease.countDown();
        }

        @Override
        protected <T> RunnableFuture<T> newTaskFor(Runnable runnable, T value) {
            throw new AssertionError("download channel must use executor.execute");
        }

        @Override
        public void execute(Runnable command) {
            if (pauseBeforeNextExecute.compareAndSet(true, false)) {
                pauseEntered.countDown();
                try {
                    if (!pauseRelease.await(15, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("paused submission timeout");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("paused submission interrupted",
                            interrupted);
                }
            }
            Throwable failure = nextSubmitFailure.getAndSet(null);
            if (failure != null) {
                if (failure instanceof RuntimeException runtime) {
                    throw runtime;
                }
                if (failure instanceof Error error) {
                    throw error;
                }
                throw new AssertionError("unexpected injected failure", failure);
            }
            acceptedCommands.add(command);
            super.execute(command);
            if (pauseAfterNextExecute.compareAndSet(true, false)) {
                afterPauseEntered.countDown();
                try {
                    if (!afterPauseRelease.await(15, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("post-acceptance pause timeout");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("post-acceptance pause interrupted",
                            interrupted);
                }
            }
        }
    }

    private static final class FxBlocker implements AutoCloseable {
        private final CountDownLatch blocked = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        private FxBlocker() {
            Platform.runLater(() -> {
                blocked.countDown();
                try {
                    if (!release.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("timed out waiting to release JavaFX thread");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
        }

        private void awaitBlocked() throws InterruptedException {
            assertTrue(blocked.await(5, TimeUnit.SECONDS), "JavaFX thread not blocked");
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
}
