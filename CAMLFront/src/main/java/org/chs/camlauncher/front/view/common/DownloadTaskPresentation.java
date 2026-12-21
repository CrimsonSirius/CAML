package org.chs.camlauncher.front.view.common;

import javafx.scene.control.ProgressBar;
import org.chs.camlauncher.front.task.DownloadTelemetry;

/**
 * 下载任务进度的无状态展示投影。
 */
public final class DownloadTaskPresentation {
    private DownloadTaskPresentation() {
    }

    public static boolean hasUsableByteTotal(DownloadTelemetry.Snapshot snapshot) {
        return snapshot.currentPlanBytesKnown()
                && snapshot.totalBytes() > 0
                && snapshot.downloadedBytes() <= snapshot.totalBytes();
    }

    public static double progress(DownloadTelemetry.Snapshot snapshot) {
        return switch (snapshot.state()) {
            case QUEUED -> 0;
            case SUCCEEDED -> 1;
            case RUNNING, CANCELLING, FAILED, CANCELLED -> determinateOrUnknown(snapshot);
        };
    }

    private static double determinateOrUnknown(DownloadTelemetry.Snapshot snapshot) {
        if (hasUsableByteTotal(snapshot)) {
            double progress = clamp(snapshot.downloadedBytes() / (double) snapshot.totalBytes());
            if (snapshot.completedItems() < snapshot.totalItems()) {
                progress = Math.min(progress, 0.99);
            }
            return progress;
        }
        if (snapshot.totalItems() > 0) {
            return clamp(snapshot.completedItems() / (double) snapshot.totalItems());
        }
        return switch (snapshot.state()) {
            case RUNNING, CANCELLING -> ProgressBar.INDETERMINATE_PROGRESS;
            case FAILED, CANCELLED -> 0;
            default -> throw new IllegalStateException("状态不支持进度投影: " + snapshot.state());
        };
    }

    private static double clamp(double progress) {
        return Math.max(0, Math.min(1, progress));
    }
}
