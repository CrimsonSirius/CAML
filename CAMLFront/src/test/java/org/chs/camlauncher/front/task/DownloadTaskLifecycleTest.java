package org.chs.camlauncher.front.task;

import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadStage;
import org.chs.camlauncher.backend.language.contract.LanguageDescriptor;
import org.chs.camlauncher.backend.language.contract.LanguageTextProvider;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.text.UiTextTestProviderScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
        assertEquals(UiText.tr("download.progress.cancelledHint"), cancelled.currentStage());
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

    @Test
    void translationRunsOutsideLifecycleMonitor() throws Exception {
        DownloadTaskLifecycle lifecycle = new DownloadTaskLifecycle(DownloadTaskState.RUNNING);
        DownloadTelemetry telemetry = new DownloadTelemetry(lifecycle);
        AtomicBoolean heldDuringTranslation = new AtomicBoolean(true);
        AtomicInteger translationCalls = new AtomicInteger();

        try (UiTextTestProviderScope ignored = UiTextTestProviderScope.install(provider(key -> {
            translationCalls.incrementAndGet();
            if ("download.stage.completed".equals(key)) {
                heldDuringTranslation.set(Thread.holdsLock(lifecycle));
            }
            return "translated-" + key;
        }))) {
            telemetry.markCompleted();
        }

        assertEquals(1, translationCalls.get());
        assertFalse(heldDuringTranslation.get());
        DownloadTelemetry.Snapshot snapshot = telemetry.snapshot();
        assertEquals(DownloadTaskState.SUCCEEDED, snapshot.state());
        assertEquals("translated-download.stage.completed", snapshot.currentStage());
    }

    @Test
    void reentrantTranslationCannotObservePartialSuccess() throws Exception {
        DownloadTaskLifecycle lifecycle = new DownloadTaskLifecycle(DownloadTaskState.RUNNING);
        DownloadTelemetry telemetry = new DownloadTelemetry(lifecycle);
        telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
        telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 20, 50));
        AtomicReference<DownloadTelemetry.Snapshot> reentrant = new AtomicReference<>();

        try (UiTextTestProviderScope ignored = UiTextTestProviderScope.install(provider(key -> {
            if ("download.stage.completed".equals(key)) {
                reentrant.set(telemetry.snapshot());
                return "完成";
            }
            return "translated-" + key;
        }))) {
            telemetry.markCompleted();
        }

        DownloadTelemetry.Snapshot observed = reentrant.get();
        assertNotNull(observed);
        assertEquals(DownloadTaskState.RUNNING, observed.state());
        assertTrue(observed.isActive());
        assertFalse(observed.isTerminal());
        assertEquals(40, observed.downloadedBytes());
        assertEquals(100, observed.totalBytes());
        assertEquals(1, observed.completedItems());
        assertEquals(3, observed.totalItems());
        assertEquals("client.jar", observed.currentFile());

        DownloadTelemetry.Snapshot completed = telemetry.snapshot();
        assertEquals(DownloadTaskState.SUCCEEDED, completed.state());
        assertEquals(100, completed.downloadedBytes());
        assertEquals(100, completed.totalBytes());
        assertEquals(3, completed.completedItems());
        assertEquals(3, completed.totalItems());
        assertEquals(0, completed.bytesPerSecond());
        assertEquals("", completed.currentFile());
        assertEquals("完成", completed.currentStage());
    }

    @Test
    void translationFailureCannotLeavePartialTerminalState() throws Exception {
        for (TerminalKind kind : TerminalKind.values()) {
            DownloadTaskLifecycle lifecycle = new DownloadTaskLifecycle(DownloadTaskState.RUNNING);
            DownloadTelemetry telemetry = new DownloadTelemetry(lifecycle);
            telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
            telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 20, 50));
            telemetry.onStage("downloading");

            try (UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                    provider(key -> {
                        throw new IllegalStateException("translation failed: " + key);
                    }))) {
                switch (kind) {
                    case COMPLETED -> telemetry.markCompleted();
                    case FAILED -> telemetry.markFailed("network down");
                    case CANCELLED -> telemetry.markCancelled();
                }
            }

            DownloadTelemetry.Snapshot snapshot = telemetry.snapshot();
            DownloadTaskState expected = switch (kind) {
                case COMPLETED -> DownloadTaskState.SUCCEEDED;
                case FAILED -> DownloadTaskState.FAILED;
                case CANCELLED -> DownloadTaskState.CANCELLED;
            };
            assertEquals(expected, snapshot.state(), kind.name());
            assertFalse(snapshot.currentStage().isBlank(), kind.name());
            assertNotEquals("downloading", snapshot.currentStage(), kind.name());
            assertEquals("", snapshot.currentFile(), kind.name());
            assertEquals(0, snapshot.currentFileDownloaded(), kind.name());
            assertEquals(0, snapshot.currentFileTotal(), kind.name());
            assertEquals(0, snapshot.bytesPerSecond(), kind.name());
            switch (kind) {
                case COMPLETED -> {
                    assertEquals(100, snapshot.downloadedBytes());
                    assertEquals(3, snapshot.completedItems());
                    assertEquals("", snapshot.failureMessage());
                }
                case FAILED -> {
                    assertEquals(40, snapshot.downloadedBytes());
                    assertEquals(1, snapshot.completedItems());
                    assertEquals("network down", snapshot.failureMessage());
                }
                case CANCELLED -> {
                    assertEquals(40, snapshot.downloadedBytes());
                    assertEquals(1, snapshot.completedItems());
                    assertEquals("", snapshot.failureMessage());
                }
            }
        }
    }

    @Test
    void blankTranslationUsesStableFallback() throws Exception {
        for (String invalid : new String[]{null, "   "}) {
            DownloadTaskLifecycle lifecycle = new DownloadTaskLifecycle(DownloadTaskState.RUNNING);
            DownloadTelemetry telemetry = new DownloadTelemetry(lifecycle);
            telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
            telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 20, 50));

            try (UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                    provider(key -> invalid))) {
                telemetry.markCompleted();
            }

            DownloadTelemetry.Snapshot snapshot = telemetry.snapshot();
            assertEquals(DownloadTaskState.SUCCEEDED, snapshot.state());
            assertFalse(snapshot.currentStage().isBlank());
            assertEquals(100, snapshot.downloadedBytes());
            assertEquals(3, snapshot.completedItems());
            assertEquals("", snapshot.currentFile());
            assertEquals(0, snapshot.bytesPerSecond());
        }
    }

    @Test
    void translationErrorIsNotSwallowedAndDoesNotCommitTerminalState() throws Exception {
        DownloadTaskLifecycle lifecycle = new DownloadTaskLifecycle(DownloadTaskState.RUNNING);
        DownloadTelemetry telemetry = new DownloadTelemetry(lifecycle);
        telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
        telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 20, 50));

        try (UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                provider(key -> {
                    throw new FatalTranslationError();
                }))) {
            assertThrows(FatalTranslationError.class, telemetry::markCompleted);
        }

        DownloadTelemetry.Snapshot snapshot = telemetry.snapshot();
        assertEquals(DownloadTaskState.RUNNING, snapshot.state());
        assertEquals(40, snapshot.downloadedBytes());
        assertEquals(1, snapshot.completedItems());
        assertEquals("client.jar", snapshot.currentFile());
    }

    @Test
    void rejectedTerminalTransitionDoesNotTranslate() throws Exception {
        DownloadTaskLifecycle lifecycle = new DownloadTaskLifecycle(DownloadTaskState.RUNNING);
        DownloadTelemetry telemetry = new DownloadTelemetry(lifecycle);
        telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
        telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 20, 50));
        AtomicInteger translationCalls = new AtomicInteger();

        try (UiTextTestProviderScope ignored = UiTextTestProviderScope.install(provider(key -> {
            translationCalls.incrementAndGet();
            return "translated-" + key;
        }))) {
            telemetry.markCompleted();
            assertEquals(1, translationCalls.get());
            DownloadTelemetry.Snapshot terminal = telemetry.snapshot();

            telemetry.markFailed(null);
            telemetry.markCompleted();
            telemetry.markCancelled();
            assertFalse(telemetry.tryTransitionAndProject(DownloadTaskState.FAILED, null));

            assertEquals(1, translationCalls.get());
            assertEquals(terminal, telemetry.snapshot());
        }
    }

    @Test
    void competingTerminalWhileTranslationIsPendingDoesNotOverwriteCommittedState()
            throws Exception {
        DownloadTaskLifecycle lifecycle = new DownloadTaskLifecycle(DownloadTaskState.RUNNING);
        DownloadTelemetry telemetry = new DownloadTelemetry(lifecycle);
        telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
        telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 20, 50));
        CountDownLatch translationEntered = new CountDownLatch(1);
        CountDownLatch releaseTranslation = new CountDownLatch(1);
        CountDownLatch secondDone = new CountDownLatch(1);
        AtomicReference<Throwable> firstFailure = new AtomicReference<>();
        AtomicReference<Throwable> secondFailure = new AtomicReference<>();
        AtomicReference<Boolean> firstResult = new AtomicReference<>();
        AtomicReference<Boolean> secondResult = new AtomicReference<>();

        Thread first = new Thread(() -> {
            try {
                firstResult.set(telemetry.tryTransitionAndProject(
                        DownloadTaskState.SUCCEEDED, null));
            } catch (Throwable error) {
                firstFailure.set(error);
            }
        }, "download-terminal-translation");
        Thread second = new Thread(() -> {
            try {
                secondResult.set(telemetry.tryTransitionAndProject(
                        DownloadTaskState.FAILED, "winner"));
            } catch (Throwable error) {
                secondFailure.set(error);
            } finally {
                secondDone.countDown();
            }
        }, "download-terminal-competitor");

        try (UiTextTestProviderScope ignored = UiTextTestProviderScope.install(provider(key -> {
            if ("download.stage.completed".equals(key)) {
                translationEntered.countDown();
                try {
                    if (!releaseTranslation.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("timed out waiting to release translation");
                    }
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("translation interrupted", error);
                }
                return "completed-translation";
            }
            if ("download.stage.failed".equals(key)) {
                return "failed-translation";
            }
            return "translated-" + key;
        }))) {
            try {
                first.start();
                assertTrue(translationEntered.await(5, TimeUnit.SECONDS));
                second.start();
                assertTrue(secondDone.await(3, TimeUnit.SECONDS),
                        "competing terminal must complete while translation is pending");
                assertEquals(Boolean.TRUE, secondResult.get());
                assertNull(secondFailure.get());

                DownloadTelemetry.Snapshot committed = telemetry.snapshot();
                assertEquals(DownloadTaskState.FAILED, committed.state());
                assertEquals("winner", committed.failureMessage());
                assertEquals("failed-translation", committed.currentStage());

                releaseTranslation.countDown();
                first.join(5_000);
                second.join(5_000);
                assertFalse(first.isAlive());
                assertFalse(second.isAlive());
                assertNull(firstFailure.get());
                assertEquals(Boolean.FALSE, firstResult.get());

                DownloadTelemetry.Snapshot after = telemetry.snapshot();
                assertEquals(DownloadTaskState.FAILED, after.state());
                assertEquals("winner", after.failureMessage());
                assertEquals(40, after.downloadedBytes());
                assertEquals(1, after.completedItems());
                assertEquals("failed-translation", after.currentStage());
                assertEquals("", after.currentFile());
                assertEquals(0, after.bytesPerSecond());
            } finally {
                releaseTranslation.countDown();
                first.interrupt();
                second.interrupt();
                first.join(5_000);
                second.join(5_000);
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

    private static LanguageTextProvider provider(Function<String, String> textHandler) {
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

    private enum TerminalKind {
        COMPLETED,
        FAILED,
        CANCELLED
    }

    private static final class FatalTranslationError extends Error {
    }

    private record Transition(DownloadTaskState from, DownloadTaskState to) {
    }
}
