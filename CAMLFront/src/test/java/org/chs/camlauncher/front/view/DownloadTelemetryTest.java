package org.chs.camlauncher.front.view;

import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadStage;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.task.DownloadTelemetry;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.backend.language.contract.LanguageSelectionMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadTelemetryTest {
    @TempDir
    Path dataDirectory;

    private UiTextTestScope uiText;

    @BeforeEach
    void useChineseLocale() throws Exception {
        uiText = UiTextTestScope.initialize(dataDirectory);
    }

    @AfterEach
    void restoreUiText() {
        if (uiText != null) {
            uiText.close();
        }
    }

    @Test
    void keepsStageOrderAndIgnoresRegressions() {
        DownloadTelemetry telemetry = new DownloadTelemetry();

        telemetry.onStage(DownloadStage.of("version.fetch"));
        telemetry.onStage(DownloadStage.of("version.downloadFiles"));
        telemetry.onStage(DownloadStage.of("version.fetch"));

        DownloadTelemetry.Snapshot snapshot = telemetry.snapshot();
        assertEquals(
                List.of(
                        UiText.tr("download.stage.preparing"),
                        UiText.tr("download.stage.version.fetch"),
                        UiText.tr("download.stage.version.downloadFiles")
                ),
                snapshot.stages()
        );
        assertEquals(UiText.tr("download.stage.version.downloadFiles"), snapshot.currentStage());
        assertFalse(snapshot.finished());
        assertFalse(snapshot.failed());
    }

    @Test
    void translatesStageCodesWithCurrentLocale() throws Exception {
        uiText.languageService().switchLanguage(LanguageSelectionMode.MANUAL, "en_us");
        DownloadTelemetry telemetry = new DownloadTelemetry();

        telemetry.onStage(DownloadStage.of("loader.installer.download", "Forge"));

        assertEquals("Downloading Forge installer", telemetry.snapshot().currentStage());
    }

    @Test
    void aggregatesSummaryAndCompletion() {
        DownloadTelemetry telemetry = new DownloadTelemetry();
        telemetry.onSummary(new DownloadListener.DownloadSummary(50, 100, 0, 2));

        DownloadTelemetry.Snapshot running = telemetry.snapshot();
        assertEquals(50, running.downloadedBytes());
        assertEquals(100, running.totalBytes());
        assertEquals(2, running.totalItems());
        assertEquals(0, running.completedItems());

        telemetry.markCompleted();
        DownloadTelemetry.Snapshot completed = telemetry.snapshot();
        assertTrue(completed.finished());
        assertEquals(100, completed.downloadedBytes());
        assertEquals(2, completed.completedItems());
        assertEquals(UiText.tr("download.stage.completed"), completed.currentStage());
        assertTrue(completed.stages().contains(UiText.tr("download.stage.completed")));
    }

    @Test
    void recordsFailureMessage() {
        DownloadTelemetry telemetry = new DownloadTelemetry();
        telemetry.markFailed("网络中断");

        DownloadTelemetry.Snapshot snapshot = telemetry.snapshot();
        assertTrue(snapshot.failed());
        assertEquals(UiText.tr("download.stage.failed"), snapshot.currentStage());
        assertEquals("网络中断", snapshot.failureMessage());
    }

    @Test
    void recordsCancellationWithoutMarkingFailure() {
        DownloadTelemetry telemetry = new DownloadTelemetry();
        telemetry.onStage(DownloadStage.of("version.downloadFiles"));

        telemetry.markCancelled();

        DownloadTelemetry.Snapshot snapshot = telemetry.snapshot();
        assertTrue(snapshot.cancelled());
        assertFalse(snapshot.failed());
        assertFalse(snapshot.finished());
        assertEquals(UiText.tr("download.progress.cancelledHint"), snapshot.currentStage());
        assertTrue(snapshot.stages().contains(UiText.tr("download.progress.cancelledHint")));

        telemetry.markCompleted();
        assertTrue(telemetry.snapshot().cancelled());
        assertFalse(telemetry.snapshot().finished());
    }

    @Test
    void accumulatesProgressAcrossDownloadPlans() {
        DownloadTelemetry telemetry = new DownloadTelemetry();
        telemetry.onSummary(new DownloadListener.DownloadSummary(0, 100, 0, 1));
        telemetry.onSummary(new DownloadListener.DownloadSummary(100, 100, 1, 1));

        telemetry.onSummary(new DownloadListener.DownloadSummary(0, 50, 0, 2));
        DownloadTelemetry.Snapshot secondPlan = telemetry.snapshot();
        assertEquals(100, secondPlan.downloadedBytes());
        assertEquals(150, secondPlan.totalBytes());
        assertEquals(1, secondPlan.completedItems());
        assertEquals(3, secondPlan.totalItems());

        telemetry.onSummary(new DownloadListener.DownloadSummary(25, 50, 1, 2));
        DownloadTelemetry.Snapshot halfSecondPlan = telemetry.snapshot();
        assertEquals(125, halfSecondPlan.downloadedBytes());
        assertEquals(2, halfSecondPlan.completedItems());
    }

    @Test
    void retryingSamePlanDoesNotAccumulateItsBytesAgain() {
        DownloadTelemetry telemetry = new DownloadTelemetry();
        telemetry.onSummary(new DownloadListener.DownloadSummary(0, 100, 0, 2));
        telemetry.onSummary(new DownloadListener.DownloadSummary(60, 100, 1, 2));

        telemetry.onPlanRetry();
        telemetry.onSummary(new DownloadListener.DownloadSummary(0, 100, 0, 2));

        DownloadTelemetry.Snapshot retry = telemetry.snapshot();
        assertEquals(0, retry.downloadedBytes());
        assertEquals(100, retry.totalBytes());
        assertEquals(2, retry.totalItems());
        assertEquals(0, retry.completedItems());
    }

    @Test
    void reportsWhenCurrentPlanLearnsItsByteTotal() {
        DownloadTelemetry telemetry = new DownloadTelemetry();
        telemetry.onSummary(new DownloadListener.DownloadSummary(0, 0, 0, 4));

        assertFalse(telemetry.snapshot().currentPlanBytesKnown());

        telemetry.onSummary(new DownloadListener.DownloadSummary(25, 100, 0, 4));

        assertTrue(telemetry.snapshot().currentPlanBytesKnown());
    }

    @Test
    void standaloneTelemetryStartsRunning() {
        DownloadTelemetry.Snapshot snapshot = new DownloadTelemetry().snapshot();

        assertEquals(DownloadTaskState.RUNNING, snapshot.state());
        assertTrue(snapshot.isActive());
        assertTrue(snapshot.canCancel());
        assertFalse(snapshot.isTerminal());
        assertFalse(snapshot.finished());
        assertFalse(snapshot.failed());
        assertFalse(snapshot.cancelled());
        assertEquals(0, snapshot.bytesPerSecond());
    }

    @Test
    void snapshotDerivedQueriesMatchState() {
        for (DownloadTaskState state : DownloadTaskState.values()) {
            DownloadTelemetry.Snapshot snapshot = snapshotWithState(state, "message");

            assertEquals(state, snapshot.state());
            assertEquals(state == DownloadTaskState.SUCCEEDED, snapshot.finished());
            assertEquals(state == DownloadTaskState.FAILED, snapshot.failed());
            assertEquals(state == DownloadTaskState.CANCELLED, snapshot.cancelled());
            assertEquals(state.isActive(), snapshot.isActive());
            assertEquals(state.canCancel(), snapshot.canCancel());
            assertEquals(state.isTerminal(), snapshot.isTerminal());
            assertEquals("message", snapshot.failureMessage());
        }
    }

    @Test
    void legacySnapshotConstructorMapsTerminalBooleansAndRejectsMultipleTerminals() {
        DownloadTelemetry.Snapshot running = legacySnapshot(false, false, false, "");
        assertEquals(DownloadTaskState.RUNNING, running.state());
        assertFalse(running.finished());
        assertFalse(running.failed());
        assertFalse(running.cancelled());

        DownloadTelemetry.Snapshot succeeded = legacySnapshot(true, false, false, "");
        assertEquals(DownloadTaskState.SUCCEEDED, succeeded.state());
        assertTrue(succeeded.finished());
        assertTrue(succeeded.isTerminal());
        assertFalse(succeeded.isActive());
        assertFalse(succeeded.canCancel());

        DownloadTelemetry.Snapshot failed = legacySnapshot(false, true, false, "boom");
        assertEquals(DownloadTaskState.FAILED, failed.state());
        assertTrue(failed.failed());
        assertEquals("boom", failed.failureMessage());

        DownloadTelemetry.Snapshot cancelled = legacySnapshot(false, false, true, "");
        assertEquals(DownloadTaskState.CANCELLED, cancelled.state());
        assertTrue(cancelled.cancelled());

        assertThrows(IllegalArgumentException.class,
                () -> legacySnapshot(true, true, false, ""));
        assertThrows(IllegalArgumentException.class,
                () -> legacySnapshot(true, false, true, ""));
        assertThrows(IllegalArgumentException.class,
                () -> legacySnapshot(false, true, true, ""));
        assertThrows(IllegalArgumentException.class,
                () -> legacySnapshot(true, true, true, ""));
    }

    @Test
    void snapshotDefensivelyCopiesStages() {
        List<String> mutableStages = new ArrayList<>(List.of("preparing"));
        DownloadTelemetry.Snapshot snapshot = new DownloadTelemetry.Snapshot(
                mutableStages, "preparing", "", 0, 0, 0, 0, 0, 0, 0, false,
                DownloadTaskState.RUNNING, "");

        mutableStages.add("mutated");

        assertEquals(List.of("preparing"), snapshot.stages());
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.stages().add("another"));
    }

    @Test
    void runningTelemetryReportsSpeedAndTerminalClearsIt() {
        DownloadTelemetry telemetry = new DownloadTelemetry();
        telemetry.onSummary(new DownloadListener.DownloadSummary(0, 100, 0, 1));
        telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 50, 100));

        DownloadTelemetry.Snapshot running = telemetry.snapshot();
        assertEquals(DownloadTaskState.RUNNING, running.state());
        assertTrue(running.bytesPerSecond() > 0);
        assertEquals("client.jar", running.currentFile());

        telemetry.markCompleted();
        DownloadTelemetry.Snapshot completed = telemetry.snapshot();
        assertEquals(DownloadTaskState.SUCCEEDED, completed.state());
        assertEquals(0, completed.bytesPerSecond());
        assertEquals("", completed.currentFile());
    }

    @Test
    void completedTelemetryIgnoresLateEventsAndOppositeTerminals() {
        DownloadTelemetry telemetry = new DownloadTelemetry();
        telemetry.onSummary(new DownloadListener.DownloadSummary(50, 100, 1, 2));
        telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 25, 100));
        telemetry.markCompleted();
        DownloadTelemetry.Snapshot completed = telemetry.snapshot();

        telemetry.onProgress(new DownloadListener.DownloadProgress("late.jar", 30, 50));
        telemetry.onSummary(new DownloadListener.DownloadSummary(95, 100, 2, 2));
        telemetry.onPlanRetry();
        telemetry.onStage("late-stage");
        telemetry.onStage(DownloadStage.of("version.fetch"));
        telemetry.markFailed("late failure");
        telemetry.markCancelled();

        assertEquals(completed, telemetry.snapshot());
    }

    @Test
    void failedTelemetryKeepsFirstFailureMessage() {
        DownloadTelemetry telemetry = new DownloadTelemetry();
        telemetry.markFailed("first failure");
        DownloadTelemetry.Snapshot failed = telemetry.snapshot();

        telemetry.markFailed("second failure");
        telemetry.markCompleted();
        telemetry.markCancelled();

        assertEquals(failed, telemetry.snapshot());
        assertEquals("first failure", telemetry.snapshot().failureMessage());
    }

    @Test
    void successPreservesUnknownLastPlanBytes() {
        DownloadTelemetry telemetry = new DownloadTelemetry();
        telemetry.onSummary(new DownloadListener.DownloadSummary(100, 100, 1, 1));
        telemetry.onSummary(new DownloadListener.DownloadSummary(0, 0, 0, 1));
        telemetry.onSummary(new DownloadListener.DownloadSummary(50, 0, 1, 1));
        DownloadTelemetry.Snapshot before = telemetry.snapshot();
        assertEquals(150, before.downloadedBytes());
        assertFalse(before.currentPlanBytesKnown());

        telemetry.markCompleted();

        DownloadTelemetry.Snapshot completed = telemetry.snapshot();
        assertEquals(DownloadTaskState.SUCCEEDED, completed.state());
        assertEquals(150, completed.downloadedBytes());
        assertTrue(completed.totalBytes() >= completed.downloadedBytes());
        assertFalse(completed.currentPlanBytesKnown());
        assertEquals(2, completed.completedItems());
    }

    @Test
    void successPreservesMixedKnownAndUnknownBytes() {
        DownloadTelemetry telemetry = new DownloadTelemetry();
        telemetry.onSummary(new DownloadListener.DownloadSummary(150, 100, 2, 2));
        assertTrue(telemetry.snapshot().currentPlanBytesKnown());

        telemetry.markCompleted();

        DownloadTelemetry.Snapshot completed = telemetry.snapshot();
        assertEquals(DownloadTaskState.SUCCEEDED, completed.state());
        assertEquals(150, completed.downloadedBytes());
        assertTrue(completed.totalBytes() >= completed.downloadedBytes());
        assertTrue(completed.currentPlanBytesKnown());
    }

    @Test
    void successStillCompletesKnownTotals() {
        DownloadTelemetry telemetry = new DownloadTelemetry();
        telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));

        telemetry.markCompleted();

        DownloadTelemetry.Snapshot completed = telemetry.snapshot();
        assertEquals(DownloadTaskState.SUCCEEDED, completed.state());
        assertEquals(100, completed.downloadedBytes());
        assertEquals(100, completed.totalBytes());
        assertEquals(3, completed.completedItems());
        assertEquals(3, completed.totalItems());
    }

    @Test
    void failedAndCancelledNeverCompleteStatistics() {
        DownloadTelemetry failedTelemetry = new DownloadTelemetry();
        failedTelemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
        failedTelemetry.markFailed("boom");
        DownloadTelemetry.Snapshot failed = failedTelemetry.snapshot();
        assertEquals(DownloadTaskState.FAILED, failed.state());
        assertEquals(40, failed.downloadedBytes());
        assertEquals(100, failed.totalBytes());
        assertEquals(1, failed.completedItems());
        assertEquals(3, failed.totalItems());

        DownloadTelemetry cancelledTelemetry = new DownloadTelemetry();
        cancelledTelemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
        cancelledTelemetry.markCancelled();
        DownloadTelemetry.Snapshot cancelled = cancelledTelemetry.snapshot();
        assertEquals(DownloadTaskState.CANCELLED, cancelled.state());
        assertEquals(40, cancelled.downloadedBytes());
        assertEquals(100, cancelled.totalBytes());
        assertEquals(1, cancelled.completedItems());
        assertEquals(3, cancelled.totalItems());
    }

    @Test
    void unknownOnlyDownloadPreservesActualBytes() {
        DownloadTelemetry telemetry = new DownloadTelemetry();
        telemetry.onSummary(new DownloadListener.DownloadSummary(50, 0, 1, 1));
        DownloadTelemetry.Snapshot before = telemetry.snapshot();
        assertEquals(50, before.downloadedBytes());
        assertFalse(before.currentPlanBytesKnown());

        telemetry.markCompleted();

        DownloadTelemetry.Snapshot completed = telemetry.snapshot();
        assertEquals(DownloadTaskState.SUCCEEDED, completed.state());
        assertEquals(50, completed.downloadedBytes());
        assertTrue(completed.totalBytes() >= completed.downloadedBytes());
        assertFalse(completed.currentPlanBytesKnown());
    }

    private static DownloadTelemetry.Snapshot snapshotWithState(DownloadTaskState state,
                                                                String failureMessage) {
        return new DownloadTelemetry.Snapshot(
                List.of("stage"), "stage", "file.jar", 10, 20, 10, 20, 0, 1,
                0, true, state, failureMessage);
    }

    private static DownloadTelemetry.Snapshot legacySnapshot(boolean finished, boolean failed,
                                                             boolean cancelled,
                                                             String failureMessage) {
        return new DownloadTelemetry.Snapshot(
                List.of("stage"), "stage", "file.jar", 10, 20, 10, 20, 0, 1,
                0, true, finished, failed, cancelled, failureMessage);
    }
}
