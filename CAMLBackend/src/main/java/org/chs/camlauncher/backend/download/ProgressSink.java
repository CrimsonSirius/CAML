package org.chs.camlauncher.backend.download;

import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 单个下载项的单调、节流进度出口。
 */
public final class ProgressSink {
    private static final long MIN_BYTES = 256L * 1024;
    private static final long MIN_NANOS = TimeUnit.MILLISECONDS.toNanos(100);

    private final DownloadListener listener;
    private final String label;
    private boolean reported;
    private long lastDownloaded;
    private long lastTotal;
    private long lastNanos;

    public ProgressSink(DownloadListener listener, String label) {
        this.listener = Objects.requireNonNull(listener, "listener");
        this.label = Objects.requireNonNull(label, "label");
    }

    public synchronized void report(long downloaded, long total) {
        long safeDownloaded = Math.max(0L, downloaded);
        long safeTotal = Math.max(0L, total);
        if (reported && safeDownloaded < lastDownloaded) {
            return;
        }
        long now = System.nanoTime();
        boolean completed = safeTotal > 0 && safeDownloaded >= safeTotal;
        if (reported
                && !completed
                && safeTotal == lastTotal
                && safeDownloaded - lastDownloaded < MIN_BYTES
                && now - lastNanos < MIN_NANOS) {
            return;
        }
        emit(safeDownloaded, safeTotal, now);
    }

    public synchronized void finish(long downloaded, long total) {
        long safeDownloaded = Math.max(0L, downloaded);
        long safeTotal = Math.max(0L, total);
        if (reported && safeDownloaded == lastDownloaded && safeTotal == lastTotal) {
            return;
        }
        emit(safeDownloaded, safeTotal, System.nanoTime());
    }

    private void emit(long downloaded, long total, long now) {
        reported = true;
        lastDownloaded = downloaded;
        lastTotal = total;
        lastNanos = now;
        listener.onProgress(new DownloadListener.DownloadProgress(label, downloaded, total));
    }
}
