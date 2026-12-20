package org.chs.camlauncher.front.task;

import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadStage;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadTaskLifecycleTest {
    private static final Set<Transition> ALLOWED_TRANSITIONS = Set.of(
            new Transition(DownloadTaskState.QUEUED, DownloadTaskState.RUNNING),
            new Transition(DownloadTaskState.QUEUED, DownloadTaskState.CANCELLED),
            new Transition(DownloadTaskState.QUEUED, DownloadTaskState.FAILED),
            new Transition(DownloadTaskState.RUNNING, DownloadTaskState.SUCCEEDED),
            new Transition(DownloadTaskState.RUNNING, DownloadTaskState.FAILED),
            new Transition(DownloadTaskState.RUNNING, DownloadTaskState.CANCELLING),
            new Transition(DownloadTaskState.RUNNING, DownloadTaskState.CANCELLED),
            new Transition(DownloadTaskState.CANCELLING, DownloadTaskState.CANCELLED),
            new Transition(DownloadTaskState.CANCELLING, DownloadTaskState.SUCCEEDED),
            new Transition(DownloadTaskState.CANCELLING, DownloadTaskState.FAILED)
    );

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
    void lifecycleAllowsOnlyQueuedOrRunningInitialState() {
        assertThrows(IllegalArgumentException.class, () -> new DownloadTaskLifecycle(null));
        for (DownloadTaskState state : List.of(
                DownloadTaskState.CANCELLING,
                DownloadTaskState.SUCCEEDED,
                DownloadTaskState.FAILED,
                DownloadTaskState.CANCELLED)) {
            assertThrows(IllegalArgumentException.class,
                    () -> new DownloadTaskLifecycle(state), state.name());
        }

        DownloadTaskLifecycle queued = new DownloadTaskLifecycle(DownloadTaskState.QUEUED);
        assertEquals(DownloadTaskState.QUEUED, queued.readState());
        assertEquals("", queued.failureMessage());

        DownloadTaskLifecycle running = new DownloadTaskLifecycle(DownloadTaskState.RUNNING);
        assertEquals(DownloadTaskState.RUNNING, running.readState());
        assertEquals("", running.failureMessage());
    }

    @Test
    void lifecycleTransitionsFollowUniqueTableAndKeepFailureMessage() {
        for (DownloadTaskState from : DownloadTaskState.values()) {
            for (DownloadTaskState to : DownloadTaskState.values()) {
                DownloadTaskLifecycle lifecycle = lifecycleInState(from);
                String message = "message-" + from + "-" + to;
                boolean expected = ALLOWED_TRANSITIONS.contains(new Transition(from, to));

                assertEquals(expected, lifecycle.tryTransition(to, message),
                        from + " -> " + to);
                if (expected) {
                    assertEquals(to, lifecycle.readState(), from + " -> " + to);
                    if (to == DownloadTaskState.FAILED) {
                        assertEquals(message, lifecycle.failureMessage(), from + " -> " + to);
                    } else {
                        assertEquals("", lifecycle.failureMessage(), from + " -> " + to);
                    }
                } else {
                    assertEquals(from, lifecycle.readState(), from + " -> " + to);
                    assertEquals(from == DownloadTaskState.FAILED ? "initial failure" : "",
                            lifecycle.failureMessage(), from + " -> " + to);
                }
            }
        }
    }

    @Test
    void illegalTransitionDoesNotMutateFailureReason() {
        DownloadTaskLifecycle lifecycle = new DownloadTaskLifecycle(DownloadTaskState.RUNNING);
        assertFalse(lifecycle.tryTransition(DownloadTaskState.QUEUED, "ignored"));
        assertFalse(lifecycle.tryTransition(null, "ignored"));
        assertEquals(DownloadTaskState.RUNNING, lifecycle.readState());
        assertEquals("", lifecycle.failureMessage());

        assertTrue(lifecycle.tryTransition(DownloadTaskState.FAILED, "first failure"));
        assertFalse(lifecycle.tryTransition(DownloadTaskState.FAILED, "second failure"));
        assertFalse(lifecycle.tryTransition(DownloadTaskState.CANCELLED, "third failure"));
        assertFalse(lifecycle.tryTransition(DownloadTaskState.SUCCEEDED, "fourth failure"));
        assertEquals(DownloadTaskState.FAILED, lifecycle.readState());
        assertEquals("first failure", lifecycle.failureMessage());
    }

    @Test
    void queuedTelemetryIgnoresProgressUntilRunning() throws Exception {
        DownloadTaskLifecycle lifecycle = new DownloadTaskLifecycle(DownloadTaskState.QUEUED);
        DownloadTelemetry telemetry = new DownloadTelemetry(lifecycle);
        DownloadTelemetry.Snapshot queued = telemetry.snapshot();

        assertSnapshotMatchesState(queued, DownloadTaskState.QUEUED);
        assertTrue(queued.isActive());
        assertTrue(queued.canCancel());
        assertFalse(queued.isTerminal());
        assertEquals(0, queued.bytesPerSecond());
        assertEquals("", queued.currentFile());
        assertEquals(List.of(UiText.tr("download.stage.preparing")), queued.stages());

        telemetry.onSummary(new DownloadListener.DownloadSummary(50, 100, 1, 2));
        telemetry.onProgress(new DownloadListener.DownloadProgress("queued.jar", 25, 100));
        telemetry.onPlanRetry();
        telemetry.onStage(DownloadStage.of("version.fetch"));
        assertEquals(queued, telemetry.snapshot());

        assertTrue(telemetry.tryTransitionAndProject(DownloadTaskState.RUNNING, null));
        DownloadTelemetry.Snapshot running = telemetry.snapshot();
        assertSnapshotMatchesState(running, DownloadTaskState.RUNNING);
        assertEquals(0, running.downloadedBytes());

        telemetry.onSummary(new DownloadListener.DownloadSummary(50, 100, 1, 2));
        telemetry.onProgress(new DownloadListener.DownloadProgress("running.jar", 25, 100));
        DownloadTelemetry.Snapshot progressed = telemetry.snapshot();
        assertEquals(50, progressed.downloadedBytes());
        assertEquals(100, progressed.totalBytes());
        assertEquals("running.jar", progressed.currentFile());
        assertEquals(25, progressed.currentFileDownloaded());
        assertTrue(progressed.bytesPerSecond() > 0);
    }

    @Test
    void cancellingTelemetryFreezesProgressAndHidesSpeed() throws Exception {
        DownloadTaskLifecycle lifecycle = new DownloadTaskLifecycle(DownloadTaskState.RUNNING);
        DownloadTelemetry telemetry = new DownloadTelemetry(lifecycle);
        telemetry.onSummary(new DownloadListener.DownloadSummary(50, 100, 1, 2));
        telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 25, 100));
        telemetry.onStage("download-client");
        DownloadTelemetry.Snapshot beforeCancelling = telemetry.snapshot();
        assertTrue(beforeCancelling.bytesPerSecond() > 0);

        assertTrue(telemetry.tryTransitionAndProject(DownloadTaskState.CANCELLING, null));
        DownloadTelemetry.Snapshot cancelling = telemetry.snapshot();
        assertSnapshotMatchesState(cancelling, DownloadTaskState.CANCELLING);
        assertTrue(cancelling.isActive());
        assertFalse(cancelling.canCancel());
        assertFalse(cancelling.isTerminal());
        assertEquals(0, cancelling.bytesPerSecond());
        assertEquals("client.jar", cancelling.currentFile());
        assertEquals(25, cancelling.currentFileDownloaded());
        assertEquals(100, cancelling.currentFileTotal());
        assertEquals(50, cancelling.downloadedBytes());
        assertEquals(100, cancelling.totalBytes());
        assertEquals(1, cancelling.completedItems());
        assertEquals(2, cancelling.totalItems());
        assertEquals("download-client", cancelling.currentStage());

        telemetry.onProgress(new DownloadListener.DownloadProgress("late.jar", 90, 100));
        telemetry.onSummary(new DownloadListener.DownloadSummary(95, 100, 2, 2));
        telemetry.onPlanRetry();
        telemetry.onStage("late-stage");
        telemetry.onStage(DownloadStage.of("version.fetch"));
        assertEquals(cancelling, telemetry.snapshot());

        telemetry.markCompleted();
        DownloadTelemetry.Snapshot succeeded = telemetry.snapshot();
        assertSnapshotMatchesState(succeeded, DownloadTaskState.SUCCEEDED);
        assertEquals(100, succeeded.downloadedBytes());
        assertEquals(2, succeeded.completedItems());
        assertEquals("", succeeded.currentFile());
        assertEquals(0, succeeded.bytesPerSecond());
    }

    @Test
    void cancellingTelemetryCanFinishAsFailureWithoutFakingCompletion() throws Exception {
        DownloadTaskLifecycle lifecycle = new DownloadTaskLifecycle(DownloadTaskState.RUNNING);
        DownloadTelemetry telemetry = new DownloadTelemetry(lifecycle);
        telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
        telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 20, 50));
        assertTrue(telemetry.tryTransitionAndProject(DownloadTaskState.CANCELLING, null));

        telemetry.markFailed("io failure");

        DownloadTelemetry.Snapshot failed = telemetry.snapshot();
        assertSnapshotMatchesState(failed, DownloadTaskState.FAILED);
        assertEquals(40, failed.downloadedBytes());
        assertEquals(100, failed.totalBytes());
        assertEquals(1, failed.completedItems());
        assertEquals(3, failed.totalItems());
        assertEquals("io failure", failed.failureMessage());
        assertTerminalTransferCleared(failed);
        assertEquals(UiText.tr("download.stage.failed"), failed.currentStage());
    }

    @Test
    void succeededTelemetryFillsKnownTotalsAndClearsTransfer() throws Exception {
        DownloadTaskLifecycle lifecycle = new DownloadTaskLifecycle(DownloadTaskState.RUNNING);
        DownloadTelemetry telemetry = new DownloadTelemetry(lifecycle);
        telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
        telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 20, 50));
        assertTrue(telemetry.snapshot().bytesPerSecond() > 0);

        telemetry.markCompleted();

        DownloadTelemetry.Snapshot succeeded = telemetry.snapshot();
        assertSnapshotMatchesState(succeeded, DownloadTaskState.SUCCEEDED);
        assertEquals(100, succeeded.downloadedBytes());
        assertEquals(100, succeeded.totalBytes());
        assertEquals(3, succeeded.completedItems());
        assertEquals(3, succeeded.totalItems());
        assertEquals("", succeeded.failureMessage());
        assertTerminalTransferCleared(succeeded);
        assertEquals(UiText.tr("download.stage.completed"), succeeded.currentStage());
    }

    @Test
    void failedTelemetryKeepsFirstMessageAndOriginalTotals() throws Exception {
        DownloadTaskLifecycle lifecycle = new DownloadTaskLifecycle(DownloadTaskState.RUNNING);
        DownloadTelemetry telemetry = new DownloadTelemetry(lifecycle);
        telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
        telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 20, 50));

        telemetry.markFailed("first failure");
        DownloadTelemetry.Snapshot failed = telemetry.snapshot();

        assertSnapshotMatchesState(failed, DownloadTaskState.FAILED);
        assertEquals(40, failed.downloadedBytes());
        assertEquals(100, failed.totalBytes());
        assertEquals(1, failed.completedItems());
        assertEquals(3, failed.totalItems());
        assertEquals("first failure", failed.failureMessage());
        assertTerminalTransferCleared(failed);
        assertEquals(UiText.tr("download.stage.failed"), failed.currentStage());

        telemetry.onProgress(new DownloadListener.DownloadProgress("late.jar", 30, 50));
        telemetry.onSummary(new DownloadListener.DownloadSummary(90, 100, 2, 3));
        telemetry.onPlanRetry();
        telemetry.onStage("late-stage");
        telemetry.markFailed("second failure");
        telemetry.markCompleted();
        telemetry.markCancelled();
        assertEquals(failed, telemetry.snapshot());
    }

    @Test
    void failedTelemetryWithoutMessageUsesUnknownError() throws Exception {
        DownloadTelemetry nullMessage = new DownloadTelemetry(
                new DownloadTaskLifecycle(DownloadTaskState.RUNNING));
        nullMessage.markFailed(null);
        DownloadTelemetry.Snapshot nullSnapshot = nullMessage.snapshot();
        assertSnapshotMatchesState(nullSnapshot, DownloadTaskState.FAILED);
        assertEquals(UiText.tr("download.stage.unknownError"), nullSnapshot.failureMessage());

        DownloadTelemetry blankMessage = new DownloadTelemetry(
                new DownloadTaskLifecycle(DownloadTaskState.RUNNING));
        blankMessage.markFailed("   ");
        assertEquals(UiText.tr("download.stage.unknownError"),
                blankMessage.snapshot().failureMessage());
    }

    @Test
    void cancelledTelemetryDoesNotFakeCompletionOrFailure() throws Exception {
        DownloadTaskLifecycle lifecycle = new DownloadTaskLifecycle(DownloadTaskState.RUNNING);
        DownloadTelemetry telemetry = new DownloadTelemetry(lifecycle);
        telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
        telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 20, 50));

        telemetry.markCancelled();

        DownloadTelemetry.Snapshot cancelled = telemetry.snapshot();
        assertSnapshotMatchesState(cancelled, DownloadTaskState.CANCELLED);
        assertEquals(40, cancelled.downloadedBytes());
        assertEquals(100, cancelled.totalBytes());
        assertEquals(1, cancelled.completedItems());
        assertEquals(3, cancelled.totalItems());
        assertEquals("", cancelled.failureMessage());
        assertTerminalTransferCleared(cancelled);
        assertEquals(UiText.tr("download.progress.failedHint"), cancelled.currentStage());
    }

    @Test
    void terminalTelemetryIgnoresLateEventsAndOppositeTerminals() throws Exception {
        for (TerminalKind kind : TerminalKind.values()) {
            DownloadTelemetry telemetry = new DownloadTelemetry(
                    new DownloadTaskLifecycle(DownloadTaskState.RUNNING));
            telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
            telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 20, 50));
            switch (kind) {
                case COMPLETED -> telemetry.markCompleted();
                case FAILED -> telemetry.markFailed("boom");
                case CANCELLED -> telemetry.markCancelled();
            }
            DownloadTelemetry.Snapshot terminal = telemetry.snapshot();
            assertTrue(terminal.isTerminal());

            telemetry.onProgress(new DownloadListener.DownloadProgress("late.jar", 30, 50));
            telemetry.onSummary(new DownloadListener.DownloadSummary(95, 100, 2, 3));
            telemetry.onPlanRetry();
            telemetry.onStage("late-stage");
            telemetry.onStage(DownloadStage.of("version.fetch"));
            telemetry.markCompleted();
            telemetry.markFailed("late failure");
            telemetry.markCancelled();

            assertEquals(terminal, telemetry.snapshot(), kind.name());
        }
    }

    @Test
    void concurrentSnapshotAndCompletionPublishConsistentState() throws Exception {
        int iterations = 30;
        for (int index = 0; index < iterations; index++) {
            DownloadTelemetry telemetry = new DownloadTelemetry(
                    new DownloadTaskLifecycle(DownloadTaskState.RUNNING));
            telemetry.onSummary(new DownloadListener.DownloadSummary(50, 100, 1, 2));
            telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 25, 100));

            CyclicBarrier barrier = new CyclicBarrier(2);
            AtomicReference<DownloadTelemetry.Snapshot> observed = new AtomicReference<>();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            TerminalKind kind = TerminalKind.values()[index % TerminalKind.values().length];
            Thread reader = new Thread(() -> {
                try {
                    barrier.await(5, TimeUnit.SECONDS);
                    observed.set(telemetry.snapshot());
                    barrier.await(5, TimeUnit.SECONDS);
                } catch (Throwable error) {
                    failure.set(error);
                }
            }, "download-telemetry-reader");
            reader.start();
            try {
                barrier.await(5, TimeUnit.SECONDS);
                switch (kind) {
                    case COMPLETED -> telemetry.markCompleted();
                    case FAILED -> telemetry.markFailed("concurrent failure");
                    case CANCELLED -> telemetry.markCancelled();
                }
                barrier.await(5, TimeUnit.SECONDS);
                reader.join(5_000);
                assertFalse(reader.isAlive());
                assertNull(failure.get());
                DownloadTelemetry.Snapshot raced = observed.get();
                assertNotNull(raced);
                assertSnapshotInvariants(raced);

                DownloadTelemetry.Snapshot terminal = telemetry.snapshot();
                assertTrue(terminal.isTerminal());
                assertSnapshotInvariants(terminal);
                assertEquals(0, terminal.bytesPerSecond());
                assertEquals("", terminal.currentFile());
            } finally {
                barrier.reset();
                reader.interrupt();
            }
        }
    }

    private static DownloadTaskLifecycle lifecycleInState(DownloadTaskState state) {
        return switch (state) {
            case QUEUED -> new DownloadTaskLifecycle(DownloadTaskState.QUEUED);
            case RUNNING -> new DownloadTaskLifecycle(DownloadTaskState.RUNNING);
            case CANCELLING -> transitioned(DownloadTaskState.RUNNING, DownloadTaskState.CANCELLING);
            case SUCCEEDED -> transitioned(DownloadTaskState.RUNNING, DownloadTaskState.SUCCEEDED);
            case FAILED -> transitioned(DownloadTaskState.RUNNING, DownloadTaskState.FAILED,
                    "initial failure");
            case CANCELLED -> transitioned(DownloadTaskState.RUNNING, DownloadTaskState.CANCELLED);
        };
    }

    private static DownloadTaskLifecycle transitioned(DownloadTaskState initial,
                                                      DownloadTaskState target) {
        return transitioned(initial, target, null);
    }

    private static DownloadTaskLifecycle transitioned(DownloadTaskState initial,
                                                      DownloadTaskState target,
                                                      String failureMessage) {
        DownloadTaskLifecycle lifecycle = new DownloadTaskLifecycle(initial);
        assertTrue(lifecycle.tryTransition(target, failureMessage));
        return lifecycle;
    }

    private static void assertSnapshotMatchesState(DownloadTelemetry.Snapshot snapshot,
                                                   DownloadTaskState state) {
        assertEquals(state, snapshot.state());
        assertEquals(state == DownloadTaskState.SUCCEEDED, snapshot.finished());
        assertEquals(state == DownloadTaskState.FAILED, snapshot.failed());
        assertEquals(state == DownloadTaskState.CANCELLED, snapshot.cancelled());
        assertEquals(state.isActive(), snapshot.isActive());
        assertEquals(state.canCancel(), snapshot.canCancel());
        assertEquals(state.isTerminal(), snapshot.isTerminal());
    }

    private static void assertTerminalTransferCleared(DownloadTelemetry.Snapshot snapshot) {
        assertEquals(0, snapshot.bytesPerSecond());
        assertEquals("", snapshot.currentFile());
        assertEquals(0, snapshot.currentFileDownloaded());
        assertEquals(0, snapshot.currentFileTotal());
    }

    private static void assertSnapshotInvariants(DownloadTelemetry.Snapshot snapshot) {
        DownloadTaskState state = snapshot.state();
        assertEquals(state == DownloadTaskState.SUCCEEDED, snapshot.finished());
        assertEquals(state == DownloadTaskState.FAILED, snapshot.failed());
        assertEquals(state == DownloadTaskState.CANCELLED, snapshot.cancelled());
        assertEquals(state.isActive(), snapshot.isActive());
        assertEquals(state.canCancel(), snapshot.canCancel());
        assertEquals(state.isTerminal(), snapshot.isTerminal());
        if (state.isTerminal()) {
            assertEquals(0, snapshot.bytesPerSecond());
            assertEquals("", snapshot.currentFile());
        }
        if (state == DownloadTaskState.SUCCEEDED) {
            assertEquals("", snapshot.failureMessage());
        }
        if (state == DownloadTaskState.CANCELLED) {
            assertEquals("", snapshot.failureMessage());
        }
        if (state == DownloadTaskState.FAILED) {
            assertFalse(snapshot.failureMessage().isBlank());
        }
    }

    private enum TerminalKind {
        COMPLETED,
        FAILED,
        CANCELLED
    }

    private record Transition(DownloadTaskState from, DownloadTaskState to) {
    }
}
