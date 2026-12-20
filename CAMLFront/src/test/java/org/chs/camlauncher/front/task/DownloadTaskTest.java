package org.chs.camlauncher.front.task;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadTaskTest {
    @TempDir
    Path dataDirectory;

    private UiTextTestScope uiText;

    @BeforeEach
    void initializeText() throws Exception {
        uiText = UiTextTestScope.initialize(dataDirectory);
    }

    @AfterEach
    void restoreText() {
        if (uiText != null) {
            uiText.close();
        }
    }

    @Test
    void cancelUpdatesTelemetryAndNotifiesListeners() {
        DownloadTelemetry telemetry = new DownloadTelemetry();
        DownloadTask task = new DownloadTask(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4",
                telemetry, new DownloadCancellationToken());
        AtomicInteger notifications = new AtomicInteger();
        task.addListener(notifications::incrementAndGet);
        task.attach(() -> true);

        assertTrue(task.cancel());
        assertTrue(task.snapshot().cancelled());
        assertFalse(task.isRunning());
        assertEquals(1, notifications.get());
        assertEquals("正在下载 1.21.4", task.title());
    }

    @Test
    void completionAndFailureArePropagated() {
        DownloadTelemetry completedTelemetry = new DownloadTelemetry();
        DownloadTask completed = new DownloadTask(
                "operation.downloadMod", new Object[]{"sodium.jar"}, "sodium.jar",
                completedTelemetry, new DownloadCancellationToken());
        AtomicInteger completedNotifications = new AtomicInteger();
        completed.addListener(completedNotifications::incrementAndGet);

        completed.complete();

        assertTrue(completed.snapshot().finished());
        assertEquals(1, completedNotifications.get());

        DownloadTelemetry failedTelemetry = new DownloadTelemetry();
        DownloadTask failed = new DownloadTask(
                "operation.downloadMod", new Object[]{"sodium.jar"}, "sodium.jar",
                failedTelemetry, new DownloadCancellationToken());
        AtomicInteger failedNotifications = new AtomicInteger();
        failed.addListener(failedNotifications::incrementAndGet);

        failed.fail("网络中断");

        assertTrue(failed.snapshot().failed());
        assertEquals("网络中断", failed.snapshot().failureMessage());
        assertEquals(1, failedNotifications.get());
    }

    @Test
    void legacyRepeatedTerminalWritesNotifyOnceAndDoNotPolluteToken() {
        DownloadTask task = new DownloadTask(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4",
                new DownloadTelemetry(), new DownloadCancellationToken());
        AtomicInteger notifications = new AtomicInteger();
        task.addListener(notifications::incrementAndGet);

        task.complete();
        task.complete();
        task.fail("late failure");
        task.markCancelled();
        assertFalse(task.cancel());

        assertEquals(1, notifications.get());
        assertEquals(DownloadTaskState.SUCCEEDED, task.state());
        assertFalse(task.token().isCancelled());
    }

    @Test
    void managedTaskStartsQueuedWithIndependentStateAndDefensiveTitleArgs() {
        Object[] titleArgs = {"1.21.4"};
        DownloadTask.Managed first = DownloadTask.createManaged(
                "download.progress.title", titleArgs, "first");
        DownloadTask.Managed second = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.20.6"}, "second");
        titleArgs[0] = "mutated";

        DownloadTask task = first.task();
        assertEquals(DownloadTaskState.QUEUED, task.state());
        assertTrue(task.isQueued());
        assertTrue(task.isActive());
        assertFalse(task.isRunning());
        assertFalse(task.isCancelling());
        assertTrue(task.canCancel());
        assertFalse(task.isTerminal());
        assertEquals(DownloadTaskState.QUEUED, task.snapshot().state());
        assertEquals("正在下载 1.21.4", task.title());
        assertNotSame(first.task().telemetry(), second.task().telemetry());
        assertNotSame(first.control().executionToken(), second.control().executionToken());
        assertNotSame(first.control(), second.control());
    }

    @Test
    void managedCancelBeforeStartIsTerminalButWaitsForExplicitDispatch() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        AtomicInteger notifications = new AtomicInteger();
        task.addListener(notifications::incrementAndGet);

        assertTrue(task.cancel());
        assertEquals(DownloadTaskState.CANCELLED, task.state());
        assertTrue(task.isCancellationRequested());
        assertTrue(task.isTerminal());
        assertFalse(task.canCancel());
        assertFalse(managed.control().tryStart());
        assertEquals(0, notifications.get());

        assertTrue(managed.control().dispatchTerminalOnce());
        assertEquals(1, notifications.get());
        assertFalse(managed.control().dispatchTerminalOnce());
        assertEquals(1, notifications.get());
        assertFalse(task.cancel());
    }

    @Test
    void managedDirectTerminalWritesAndTelemetryBypassAreRejected() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        AtomicInteger notifications = new AtomicInteger();
        task.addListener(notifications::incrementAndGet);

        assertThrows(UnsupportedOperationException.class, task::complete);
        assertThrows(UnsupportedOperationException.class, () -> task.fail("direct"));
        assertThrows(UnsupportedOperationException.class, task::markCancelled);
        assertThrows(UnsupportedOperationException.class,
                () -> task.telemetry().markCompleted());
        assertThrows(UnsupportedOperationException.class,
                () -> task.telemetry().markFailed("direct"));
        assertThrows(UnsupportedOperationException.class,
                () -> task.telemetry().markCancelled());

        assertEquals(DownloadTaskState.QUEUED, task.state());
        assertFalse(task.isCancellationRequested());
        assertEquals(0, notifications.get());
        assertTrue(managed.control().tryStart());
        assertEquals(DownloadTaskState.RUNNING, task.state());
    }

    @Test
    void managedRunningCancelEntersCancellingAndRepeatsAreIgnored() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        assertTrue(managed.control().tryStart());

        assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING,
                managed.control().requestCancel());
        assertEquals(DownloadTaskState.CANCELLING, task.state());
        assertTrue(task.isCancelling());
        assertTrue(task.isActive());
        assertFalse(task.canCancel());
        assertTrue(task.isCancellationRequested());

        assertEquals(DownloadTask.CancelResult.IGNORED, managed.control().requestCancel());
        assertFalse(task.cancel());
        assertFalse(managed.control().tryStart());
        assertTrue(managed.control().tryCancelAfterExit());
        assertEquals(DownloadTaskState.CANCELLED, task.state());
    }

    @Test
    void managedCancelAfterSuccessDoesNotChangeToken() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        AtomicInteger notifications = new AtomicInteger();
        task.addListener(notifications::incrementAndGet);
        assertTrue(managed.control().tryStart());
        assertTrue(managed.control().trySucceed());
        assertEquals(DownloadTaskState.SUCCEEDED, task.state());

        assertFalse(task.cancel());
        assertEquals(DownloadTask.CancelResult.IGNORED, managed.control().requestCancel());
        assertFalse(task.isCancellationRequested());
        assertEquals(DownloadTaskState.SUCCEEDED, task.state());
        assertEquals(0, notifications.get());
        assertTrue(managed.control().dispatchTerminalOnce());
        assertEquals(1, notifications.get());
    }

    @Test
    void managedRepeatedFailurePreservesFirstError() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        assertTrue(managed.control().tryStart());

        assertTrue(managed.control().tryFail("first failure"));
        assertFalse(managed.control().tryFail("second failure"));
        assertFalse(managed.control().trySucceed());
        assertFalse(managed.control().tryCancelAfterExit());

        assertEquals(DownloadTaskState.FAILED, task.state());
        assertEquals("first failure", task.snapshot().failureMessage());
        assertFalse(task.isCancellationRequested());
    }

    @Test
    void managedCancellingCanFinishAsSuccessOrFailure() {
        for (boolean succeed : new boolean[]{true, false}) {
            DownloadTask.Managed managed = DownloadTask.createManaged(
                    "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
            DownloadTask task = managed.task();
            AtomicInteger notifications = new AtomicInteger();
            task.addListener(notifications::incrementAndGet);

            assertTrue(managed.control().tryStart());
            assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING,
                    managed.control().requestCancel());
            assertTrue(task.isCancelling());
            if (succeed) {
                assertTrue(managed.control().trySucceed());
                assertEquals(DownloadTaskState.SUCCEEDED, task.state());
            } else {
                assertTrue(managed.control().tryFail("io failure"));
                assertEquals(DownloadTaskState.FAILED, task.state());
                assertEquals("io failure", task.snapshot().failureMessage());
            }
            assertEquals(0, notifications.get());
            assertTrue(managed.control().dispatchTerminalOnce());
            assertEquals(1, notifications.get());
            assertFalse(managed.control().dispatchTerminalOnce());
        }
    }

    @Test
    void managedRejectOnlyAcceptsQueuedTask() {
        DownloadTask.Managed queued = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        assertTrue(queued.control().reject());
        assertEquals(DownloadTaskState.FAILED, queued.task().state());
        assertFalse(queued.task().snapshot().failureMessage().isBlank());
        assertFalse(queued.task().isCancellationRequested());
        assertFalse(queued.control().tryStart());

        DownloadTask.Managed running = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        assertTrue(running.control().tryStart());
        assertFalse(running.control().reject());
        assertEquals(DownloadTaskState.RUNNING, running.task().state());
        assertEquals("", running.task().snapshot().failureMessage());
        assertFalse(running.task().isCancellationRequested());
    }

    @Test
    void managedTerminalNotificationIsDispatchedOnce() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        AtomicInteger beforeTerminal = new AtomicInteger();
        AtomicInteger afterTerminal = new AtomicInteger();
        task.addListener(beforeTerminal::incrementAndGet);

        assertFalse(managed.control().dispatchTerminalOnce());
        assertTrue(managed.control().tryStart());
        assertTrue(managed.control().trySucceed());
        task.addListener(afterTerminal::incrementAndGet);
        assertEquals(0, beforeTerminal.get());
        assertEquals(0, afterTerminal.get());

        assertTrue(managed.control().dispatchTerminalOnce());
        assertEquals(1, beforeTerminal.get());
        assertEquals(1, afterTerminal.get());
        assertFalse(managed.control().dispatchTerminalOnce());
        assertEquals(1, beforeTerminal.get());
        assertEquals(1, afterTerminal.get());
    }

    @Test
    void managedListenerReentryAndRemovalDoNotDuplicateNotification() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        AtomicInteger first = new AtomicInteger();
        AtomicInteger second = new AtomicInteger();
        AtomicReference<Runnable> firstListener = new AtomicReference<>();
        firstListener.set(() -> {
            first.incrementAndGet();
            assertFalse(task.cancel());
            task.removeListener(firstListener.get());
        });
        task.addListener(firstListener.get());
        task.addListener(() -> {
            second.incrementAndGet();
            assertFalse(task.cancel());
        });

        assertTrue(managed.control().tryStart());
        assertTrue(managed.control().trySucceed());
        assertTrue(managed.control().dispatchTerminalOnce());
        assertFalse(managed.control().dispatchTerminalOnce());

        assertEquals(1, first.get());
        assertEquals(1, second.get());
        assertEquals(DownloadTaskState.SUCCEEDED, task.state());
        assertFalse(task.isCancellationRequested());
    }

    @Test
    void managedListenerExceptionsDoNotPreventRemainingListeners() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        AtomicInteger remaining = new AtomicInteger();
        task.addListener(() -> {
            throw new IllegalStateException("listener failure");
        });
        task.addListener(remaining::incrementAndGet);

        assertTrue(managed.control().tryStart());
        assertTrue(managed.control().tryFail("business failure"));
        assertThrows(IllegalStateException.class, managed.control()::dispatchTerminalOnce);
        assertEquals(1, remaining.get());
        assertFalse(managed.control().dispatchTerminalOnce());
        assertEquals(1, remaining.get());
        assertEquals(DownloadTaskState.FAILED, task.state());
        assertEquals("business failure", task.snapshot().failureMessage());
    }

    @Test
    void managedListenerErrorPropagatesAfterRemainingListeners() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        AtomicInteger remaining = new AtomicInteger();
        task.addListener(() -> {
            throw new ListenerError();
        });
        task.addListener(remaining::incrementAndGet);

        assertTrue(managed.control().tryStart());
        assertTrue(managed.control().trySucceed());
        assertThrows(ListenerError.class, managed.control()::dispatchTerminalOnce);
        assertEquals(1, remaining.get());
    }

    @Test
    void managedBoundCancelActionRunsOnceWithEffectiveResult() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        DownloadTaskLifecycle lifecycle = task.telemetry().lifecycle();
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<DownloadTask.CancelResult> observed = new AtomicReference<>();
        managed.control().bindCancelAction(result -> {
            calls.incrementAndGet();
            observed.set(result);
            assertFalse(Thread.holdsLock(lifecycle));
            assertEquals(DownloadTaskState.CANCELLING, task.state());
        });

        assertTrue(managed.control().tryStart());
        assertTrue(task.cancel());
        assertEquals(1, calls.get());
        assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING, observed.get());
        assertEquals(DownloadTaskState.CANCELLING, task.state());
        assertFalse(task.cancel());
        assertEquals(1, calls.get());
    }

    @Test
    void managedQueuedCancelUsesBoundActionWithoutSkippingState() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        AtomicReference<DownloadTask.CancelResult> observed = new AtomicReference<>();
        managed.control().bindCancelAction(observed::set);

        assertTrue(task.cancel());
        assertEquals(DownloadTask.CancelResult.CANCELLED_BEFORE_START, observed.get());
        assertEquals(DownloadTaskState.CANCELLED, task.state());
        assertTrue(task.isCancellationRequested());
        assertFalse(managed.control().tryStart());
    }

    @Test
    void managedAttachCannotReplaceQueuedCancellationAction() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        DownloadTask.Control control = managed.control();
        AtomicInteger executorCalls = new AtomicInteger();
        AtomicInteger externalCalls = new AtomicInteger();
        AtomicReference<DownloadTask.CancelResult> executorResult = new AtomicReference<>();
        control.bindCancelAction(result -> {
            executorCalls.incrementAndGet();
            executorResult.set(result);
        });

        assertThrows(UnsupportedOperationException.class, () -> task.attach(() -> {
            externalCalls.incrementAndGet();
            return false;
        }));
        assertTrue(task.cancel());
        assertEquals(DownloadTaskState.CANCELLED, task.state());
        assertEquals(1, executorCalls.get());
        assertEquals(0, externalCalls.get());
        assertEquals(DownloadTask.CancelResult.CANCELLED_BEFORE_START, executorResult.get());
    }

    @Test
    void managedAttachCannotReplaceRunningCancellationAction() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        DownloadTask.Control control = managed.control();
        AtomicInteger executorCalls = new AtomicInteger();
        AtomicInteger externalCalls = new AtomicInteger();
        AtomicReference<DownloadTask.CancelResult> executorResult = new AtomicReference<>();
        control.bindCancelAction(result -> {
            executorCalls.incrementAndGet();
            executorResult.set(result);
        });

        assertTrue(control.tryStart());
        assertThrows(UnsupportedOperationException.class, () -> task.attach(() -> {
            externalCalls.incrementAndGet();
            return false;
        }));
        assertTrue(task.cancel());
        assertEquals(DownloadTaskState.CANCELLING, task.state());
        assertEquals(1, executorCalls.get());
        assertEquals(0, externalCalls.get());
        assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING, executorResult.get());
    }

    @Test
    void managedControlRejectsDuplicateBinding() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask.Control control = managed.control();
        AtomicInteger firstCalls = new AtomicInteger();
        AtomicInteger secondCalls = new AtomicInteger();
        AtomicReference<DownloadTask.CancelResult> firstResult = new AtomicReference<>();
        control.bindCancelAction(result -> {
            firstCalls.incrementAndGet();
            firstResult.set(result);
        });

        assertThrows(IllegalStateException.class,
                () -> control.bindCancelAction(result -> secondCalls.incrementAndGet()));

        assertTrue(control.tryStart());
        assertTrue(managed.task().cancel());
        assertEquals(1, firstCalls.get());
        assertEquals(0, secondCalls.get());
        assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING, firstResult.get());
    }

    @Test
    void managedAttachBeforeControlBindingIsRejected() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        AtomicInteger externalCalls = new AtomicInteger();

        assertThrows(UnsupportedOperationException.class, () -> task.attach(() -> {
            externalCalls.incrementAndGet();
            return true;
        }));

        AtomicInteger executorCalls = new AtomicInteger();
        managed.control().bindCancelAction(result -> executorCalls.incrementAndGet());
        assertTrue(task.cancel());
        assertEquals(1, executorCalls.get());
        assertEquals(0, externalCalls.get());
        assertEquals(DownloadTaskState.CANCELLED, task.state());
    }

    @Test
    void legacyAttachStillWorks() {
        DownloadCancellationToken token = new DownloadCancellationToken();
        DownloadTask task = new DownloadTask(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4",
                new DownloadTelemetry(), token);
        AtomicInteger actionCalls = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        task.addListener(notifications::incrementAndGet);
        task.attach(() -> {
            actionCalls.incrementAndGet();
            return true;
        });

        assertTrue(task.cancel());
        assertEquals(1, actionCalls.get());
        assertEquals(1, notifications.get());
        assertTrue(task.snapshot().cancelled());
        assertTrue(token.isCancelled());
        assertSame(token, task.token());
    }

    @Test
    void managedTaskCannotExposeMutableCancellationToken() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");

        assertThrows(UnsupportedOperationException.class, managed.task()::token);
    }

    @Test
    void managedQueuedTaskCannotBypassCancellationControl() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();

        assertThrows(UnsupportedOperationException.class, () -> task.token().cancel());
        assertFalse(task.isCancellationRequested());
        assertFalse(managed.control().executionToken().isCancelled());
        assertTrue(managed.control().tryStart());
        assertEquals(DownloadTaskState.RUNNING, task.state());
        assertFalse(task.isCancellationRequested());
        assertFalse(managed.control().executionToken().isCancelled());
    }

    @Test
    void managedSuccessfulTaskCannotHaveTokenMutatedThroughTask() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        assertTrue(managed.control().tryStart());
        assertTrue(managed.control().trySucceed());

        assertThrows(UnsupportedOperationException.class, () -> task.token().cancel());
        assertEquals(DownloadTaskState.SUCCEEDED, task.state());
        assertFalse(task.isCancellationRequested());
        assertFalse(managed.control().executionToken().isCancelled());
    }

    @Test
    void legacyTaskPreservesOriginalTokenIdentity() {
        DownloadCancellationToken token = new DownloadCancellationToken();
        DownloadTask task = new DownloadTask(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4",
                new DownloadTelemetry(), token);

        assertSame(token, task.token());
        task.token().cancel();
        assertTrue(token.isCancelled());
        assertTrue(task.isCancellationRequested());
    }

    @Test
    void managedControlProvidesUniqueExecutionToken() {
        DownloadTask.Managed first = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "first");
        DownloadTask.Managed second = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.20.6"}, "second");

        assertNotSame(first.control().executionToken(), second.control().executionToken());
        assertFalse(first.control().executionToken().isCancelled());
        assertFalse(second.control().executionToken().isCancelled());
        assertTrue(first.control().tryStart());
        assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING,
                first.control().requestCancel());
        assertTrue(first.control().executionToken().isCancelled());
        assertFalse(second.control().executionToken().isCancelled());
    }

    @Test
    void managedCancellationReadOnlyQueryMatchesExecutionToken() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        DownloadTask.Control control = managed.control();

        assertFalse(task.isCancellationRequested());
        assertFalse(control.executionToken().isCancelled());
        assertTrue(control.tryStart());
        assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING, control.requestCancel());
        assertTrue(task.isCancellationRequested());
        assertTrue(control.executionToken().isCancelled());
        assertTrue(control.trySucceed());
        assertEquals(DownloadTaskState.SUCCEEDED, task.state());
        assertTrue(task.isCancellationRequested());
        assertTrue(control.executionToken().isCancelled());
    }

    @Test
    void managedLateBindingReceivesRunningCancellationSignal() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        assertTrue(managed.control().tryStart());
        assertTrue(task.cancel());
        assertEquals(DownloadTaskState.CANCELLING, task.state());

        AtomicReference<DownloadTask.CancelResult> observed = new AtomicReference<>();
        DownloadTaskLifecycle lifecycle = task.telemetry().lifecycle();
        managed.control().bindCancelAction(result -> {
            assertFalse(Thread.holdsLock(lifecycle));
            observed.set(result);
        });
        assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING, observed.get());
        assertEquals(DownloadTaskState.CANCELLING, task.state());
    }

    @Test
    void managedTerminalTransitionReleasesBoundCancelAction() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        AtomicInteger actionCalls = new AtomicInteger();
        managed.control().bindCancelAction(result -> actionCalls.incrementAndGet());

        assertTrue(managed.control().tryStart());
        assertTrue(managed.control().trySucceed());
        assertFalse(task.cancel());
        assertEquals(0, actionCalls.get());
        assertFalse(task.isCancellationRequested());
    }

    @Test
    void sameRuntimeExceptionInstanceDoesNotStopListeners() {
        DownloadTask task = new DownloadTask(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4",
                new DownloadTelemetry(), new DownloadCancellationToken());
        IllegalStateException failure = new IllegalStateException("shared listener failure");
        Runnable throwingListener = () -> {
            throw failure;
        };
        AtomicInteger remaining = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        task.addListener(throwingListener);
        task.addListener(throwingListener);
        task.addListener(() -> {
            notifications.incrementAndGet();
            remaining.incrementAndGet();
        });

        IllegalStateException thrown = assertThrows(IllegalStateException.class, task::complete);

        assertSame(failure, thrown);
        assertEquals(0, thrown.getSuppressed().length);
        assertEquals(1, remaining.get());
        assertEquals(1, notifications.get());
        assertEquals(DownloadTaskState.SUCCEEDED, task.state());
        task.complete();
        assertEquals(1, remaining.get());
        assertEquals(1, notifications.get());
    }

    @Test
    void sameErrorInstanceDoesNotStopListeners() {
        DownloadTask task = new DownloadTask(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4",
                new DownloadTelemetry(), new DownloadCancellationToken());
        AssertionError failure = new AssertionError("shared listener error");
        Runnable throwingListener = () -> {
            throw failure;
        };
        AtomicInteger remaining = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        task.addListener(throwingListener);
        task.addListener(throwingListener);
        task.addListener(() -> {
            notifications.incrementAndGet();
            remaining.incrementAndGet();
        });

        AssertionError thrown = assertThrows(AssertionError.class, task::complete);

        assertSame(failure, thrown);
        assertEquals(0, thrown.getSuppressed().length);
        assertEquals(1, remaining.get());
        assertEquals(1, notifications.get());
        assertEquals(DownloadTaskState.SUCCEEDED, task.state());
        task.complete();
        assertEquals(1, remaining.get());
        assertEquals(1, notifications.get());
    }

    @Test
    void differentListenersThrowingSameFailureStillNotifyRemaining() {
        DownloadTask task = new DownloadTask(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4",
                new DownloadTelemetry(), new DownloadCancellationToken());
        IllegalStateException failure = new IllegalStateException("shared listener failure");
        AtomicInteger remaining = new AtomicInteger();
        AtomicInteger notifications = new AtomicInteger();
        task.addListener(() -> {
            throw failure;
        });
        task.addListener(() -> {
            throw failure;
        });
        task.addListener(() -> {
            notifications.incrementAndGet();
            remaining.incrementAndGet();
        });

        IllegalStateException thrown = assertThrows(IllegalStateException.class, task::complete);

        assertSame(failure, thrown);
        assertEquals(0, thrown.getSuppressed().length);
        assertEquals(1, remaining.get());
        assertEquals(1, notifications.get());
        assertEquals(DownloadTaskState.SUCCEEDED, task.state());
    }

    private static final class ListenerError extends Error {
    }
}
