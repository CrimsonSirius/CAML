package org.chs.camlauncher.front.view.common;

import javafx.scene.control.ProgressBar;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.task.DownloadTelemetry;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadTaskPresentationTest {
    @TempDir
    Path dataDirectory;

    private UiTextTestScope uiText;

    @BeforeEach
    void initializeUiText() throws Exception {
        uiText = UiTextTestScope.initialize(dataDirectory);
    }

    @AfterEach
    void restoreUiText() {
        if (uiText != null) {
            uiText.close();
        }
    }

    @Test
    void usableByteTotalRequiresKnownPositiveAndBoundedDownloadedBytes() {
        assertTrue(DownloadTaskPresentation.hasUsableByteTotal(
                snapshot(DownloadTaskState.RUNNING, 40, 100, 1, 3, true)));
        assertTrue(DownloadTaskPresentation.hasUsableByteTotal(
                snapshot(DownloadTaskState.RUNNING, 100, 100, 3, 3, true)));

        assertFalse(DownloadTaskPresentation.hasUsableByteTotal(
                snapshot(DownloadTaskState.RUNNING, 40, 100, 1, 3, false)));
        assertFalse(DownloadTaskPresentation.hasUsableByteTotal(
                snapshot(DownloadTaskState.RUNNING, 40, 0, 1, 3, true)));
        assertFalse(DownloadTaskPresentation.hasUsableByteTotal(
                snapshot(DownloadTaskState.RUNNING, 101, 100, 1, 3, true)));
    }

    @Test
    void queuedAndSucceededUseStableBoundaryProgress() {
        assertEquals(0, DownloadTaskPresentation.progress(
                snapshot(DownloadTaskState.QUEUED, 40, 100, 1, 3, true)), 0.001);
        assertEquals(1, DownloadTaskPresentation.progress(
                snapshot(DownloadTaskState.SUCCEEDED, 0, 0, 0, 0, false)), 0.001);
    }

    @Test
    void usableByteTotalUsesByteRatioAndCapsIncompleteProgressAtNinetyNinePercent() {
        assertEquals(0.4, DownloadTaskPresentation.progress(
                snapshot(DownloadTaskState.RUNNING, 40, 100, 1, 3, true)), 0.001);
        assertEquals(0.99, DownloadTaskPresentation.progress(
                snapshot(DownloadTaskState.RUNNING, 100, 100, 1, 3, true)), 0.001);
        assertEquals(1.0, DownloadTaskPresentation.progress(
                snapshot(DownloadTaskState.RUNNING, 100, 100, 3, 3, true)), 0.001);
        assertEquals(0.3, DownloadTaskPresentation.progress(
                snapshot(DownloadTaskState.RUNNING, 30, 100, 0, 0, true)), 0.001);
    }

    @Test
    void untrustedByteTotalFallsBackToKnownItemProgress() {
        assertEquals(0.5, DownloadTaskPresentation.progress(
                snapshot(DownloadTaskState.RUNNING, 0, 0, 2, 4, false)), 0.001);
        assertEquals(1.0, DownloadTaskPresentation.progress(
                snapshot(DownloadTaskState.RUNNING, 0, 0, 10, 4, false)), 0.001);
        assertEquals(0.5, DownloadTaskPresentation.progress(
                snapshot(DownloadTaskState.FAILED, 130, 100, 2, 4, true)), 0.001);
    }

    @Test
    void unknownProgressUsesIndeterminateOnlyForActiveStates() {
        assertEquals(ProgressBar.INDETERMINATE_PROGRESS, DownloadTaskPresentation.progress(
                snapshot(DownloadTaskState.RUNNING, 0, 0, 0, 0, false)), 0.001);
        assertEquals(ProgressBar.INDETERMINATE_PROGRESS, DownloadTaskPresentation.progress(
                snapshot(DownloadTaskState.CANCELLING, 0, 0, 0, 0, false)), 0.001);
        assertEquals(0, DownloadTaskPresentation.progress(
                snapshot(DownloadTaskState.FAILED, 0, 0, 0, 0, false)), 0.001);
        assertEquals(0, DownloadTaskPresentation.progress(
                snapshot(DownloadTaskState.CANCELLED, 0, 0, 0, 0, false)), 0.001);
    }

    @Test
    void downloadedBytesAboveTotalCannotBeProjectedAsOneHundredPercent() {
        DownloadTelemetry.Snapshot snapshot = snapshot(
                DownloadTaskState.RUNNING, 130, 100, 0, 0, true);
        assertFalse(DownloadTaskPresentation.hasUsableByteTotal(snapshot));
        assertEquals(ProgressBar.INDETERMINATE_PROGRESS,
                DownloadTaskPresentation.progress(snapshot), 0.001);
        assertEquals(0, DownloadTaskPresentation.progress(
                snapshot(DownloadTaskState.CANCELLED, 130, 100, 0, 0, true)), 0.001);
    }

    @Test
    void realMultiPlanTelemetryUsesItemProgressWithoutChangingRawCounters() {
        DownloadTelemetry telemetry = new DownloadTelemetry();
        telemetry.onSummary(new DownloadListener.DownloadSummary(100, 100, 1, 1));
        telemetry.onSummary(new DownloadListener.DownloadSummary(0, 0, 0, 3));
        telemetry.onSummary(new DownloadListener.DownloadSummary(30, 0, 1, 3));

        DownloadTelemetry.Snapshot snapshot = telemetry.snapshot();
        assertEquals(130, snapshot.downloadedBytes());
        assertEquals(100, snapshot.totalBytes());
        assertEquals(2, snapshot.completedItems());
        assertEquals(4, snapshot.totalItems());
        assertFalse(snapshot.currentPlanBytesKnown());
        assertFalse(DownloadTaskPresentation.hasUsableByteTotal(snapshot));
        assertEquals(0.5, DownloadTaskPresentation.progress(snapshot), 0.001);
    }

    private static DownloadTelemetry.Snapshot snapshot(
            DownloadTaskState state, long downloaded, long total,
            int completedItems, int totalItems, boolean currentPlanBytesKnown) {
        return new DownloadTelemetry.Snapshot(
                List.of(), "", "", 0, 0,
                downloaded, total, completedItems, totalItems,
                0, currentPlanBytesKnown, state, "");
    }
}
