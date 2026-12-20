package org.chs.camlauncher.front.task;

import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadStage;
import org.chs.camlauncher.front.text.UiText;

import java.util.*;

/**
 * 把后端下载事件聚合为进度页需要的阶段、总进度和网速。
 */
public final class DownloadTelemetry implements DownloadListener {
    private static final long SPEED_WINDOW_NANOS = 1_000_000_000L;
    private static final double MIN_SPEED_WINDOW_SECONDS = 0.25;
    private static final String FALLBACK_COMPLETED_STAGE = "Complete";
    private static final String FALLBACK_FAILED_STAGE = "Download failed";
    private static final String FALLBACK_CANCELLED_STAGE =
            "Download stopped; return to the list and try again.";
    private static final String FALLBACK_UNKNOWN_ERROR = "Unknown error";

    private final DownloadTaskLifecycle lifecycle;
    private final boolean directTerminalWritesAllowed;
    private final Map<String, Long> itemBytes = new HashMap<>();
    private final Deque<SpeedSample> speedSamples = new ArrayDeque<>();
    private final LinkedHashSet<String> stages = new LinkedHashSet<>();

    private String currentStage = UiText.tr("download.stage.preparing");
    private String currentFile = "";
    private long currentFileDownloaded;
    private long currentFileTotal;
    private long downloadedBytes;
    private long totalBytes;
    private int completedItems;
    private int totalItems;
    private long completedPlanBytes;
    private int completedPlanItems;
    private long lastPlanDownloaded;
    private long lastPlanTotalBytes;
    private int lastPlanCompletedItems;
    private int lastPlanTotalItems;
    private boolean hasPlanSummary;
    private boolean currentPlanBytesKnown;

    public DownloadTelemetry() {
        this(new DownloadTaskLifecycle(DownloadTaskState.RUNNING), true);
    }

    DownloadTelemetry(DownloadTaskLifecycle lifecycle) {
        this(lifecycle, true);
    }

    DownloadTelemetry(DownloadTaskLifecycle lifecycle, boolean directTerminalWritesAllowed) {
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.directTerminalWritesAllowed = directTerminalWritesAllowed;
        stages.add(currentStage);
    }

    DownloadTaskLifecycle lifecycle() {
        return lifecycle;
    }

    @Override
    public void onProgress(DownloadProgress progress) {
        synchronized (lifecycle) {
            if (!acceptsProgressLocked()) {
                return;
            }
            long now = System.nanoTime();
            currentFile = progress.label();
            currentFileDownloaded = progress.downloaded();
            currentFileTotal = progress.total();
            long previous = itemBytes.getOrDefault(progress.label(), 0L);
            itemBytes.put(progress.label(), progress.downloaded());

            boolean alreadyComplete = progress.total() > 0
                    && progress.downloaded() >= progress.total();
            if (alreadyComplete) {
                return;
            }

            long delta = progress.downloaded() >= previous
                    ? progress.downloaded() - previous
                    : progress.downloaded();
            if (delta > 0) {
                speedSamples.addLast(new SpeedSample(now, delta));
            }
        }
    }

    @Override
    public void onSummary(DownloadSummary summary) {
        synchronized (lifecycle) {
            if (!acceptsProgressLocked()) {
                return;
            }
            if (hasPlanSummary && startsNewPlan(summary)) {
                completedPlanBytes += Math.max(lastPlanTotalBytes, lastPlanDownloaded);
                completedPlanItems += lastPlanTotalItems;
            }

            lastPlanDownloaded = summary.downloaded();
            lastPlanTotalBytes = summary.total();
            lastPlanCompletedItems = summary.completedItems();
            lastPlanTotalItems = summary.totalItems();
            hasPlanSummary = true;
            currentPlanBytesKnown = summary.total() > 0;

            downloadedBytes = completedPlanBytes + summary.downloaded();
            totalBytes = completedPlanBytes + summary.total();
            completedItems = completedPlanItems + summary.completedItems();
            totalItems = completedPlanItems + summary.totalItems();
        }
    }

    @Override
    public void onPlanRetry() {
        synchronized (lifecycle) {
            if (!acceptsProgressLocked()) {
                return;
            }
            lastPlanDownloaded = 0;
            lastPlanTotalBytes = 0;
            lastPlanCompletedItems = 0;
            lastPlanTotalItems = 0;
            hasPlanSummary = false;
            currentPlanBytesKnown = false;
        }
    }

    @Override
    public void onStage(String stage) {
        if (stage == null || stage.isBlank()) {
            return;
        }
        synchronized (lifecycle) {
            if (!acceptsProgressLocked()) {
                return;
            }
            if (stages.add(stage)) {
                currentStage = stage;
            }
        }
    }

    @Override
    public void onStage(DownloadStage stage) {
        if (stage == null) {
            return;
        }
        synchronized (lifecycle) {
            if (!acceptsProgressLocked()) {
                return;
            }
        }
        String label = stage.detail() == null
                ? UiText.tr("download.stage." + stage.key())
                : UiText.tr("download.stage." + stage.key(), stage.detail());
        onStage(label);
    }

    public void markCompleted() {
        tryMarkCompleted();
    }

    public void markFailed(String message) {
        tryMarkFailed(message);
    }

    public void markCancelled() {
        tryMarkCancelled();
    }

    boolean tryMarkCompleted() {
        ensureDirectTerminalWriteAllowed();
        return tryTransitionAndProject(DownloadTaskState.SUCCEEDED, null);
    }

    boolean tryMarkFailed(String message) {
        ensureDirectTerminalWriteAllowed();
        return tryTransitionAndProject(DownloadTaskState.FAILED, message);
    }

    boolean tryMarkCancelled() {
        ensureDirectTerminalWriteAllowed();
        return tryTransitionAndProject(DownloadTaskState.CANCELLED, null);
    }

    boolean tryTransitionAndProject(DownloadTaskState target, String message) {
        synchronized (lifecycle) {
            if (target == null
                    || !DownloadTaskTransitions.allows(lifecycle.readState(), target)) {
                return false;
            }
        }

        String resolvedFailure = null;
        String stageLabel = null;
        switch (target) {
            case SUCCEEDED -> stageLabel = translate(
                    "download.stage.completed", FALLBACK_COMPLETED_STAGE);
            case FAILED -> {
                resolvedFailure = failureText(message);
                stageLabel = translate("download.stage.failed", FALLBACK_FAILED_STAGE);
            }
            case CANCELLED -> stageLabel = translate(
                    "download.progress.failedHint", FALLBACK_CANCELLED_STAGE);
            case QUEUED, RUNNING, CANCELLING -> {
            }
        }

        synchronized (lifecycle) {
            if (!lifecycle.tryTransition(target, resolvedFailure)) {
                return false;
            }
            projectLocked(target, stageLabel);
            return true;
        }
    }

    boolean tryTransitionAndProjectFrom(DownloadTaskState expectedSource,
                                        DownloadTaskState target,
                                        String failureMessage,
                                        String stageLabel) {
        synchronized (lifecycle) {
            if (!lifecycle.tryTransitionFrom(expectedSource, target, failureMessage)) {
                return false;
            }
            projectLocked(target, stageLabel);
            return true;
        }
    }

    boolean tryTransitionAndProjectFallback(DownloadTaskState expectedSource,
                                           DownloadTaskState target,
                                           String failureMessage) {
        if (target == null || !target.isTerminal()) {
            return false;
        }
        String stageLabel = switch (target) {
            case SUCCEEDED -> FALLBACK_COMPLETED_STAGE;
            case FAILED -> FALLBACK_FAILED_STAGE;
            case CANCELLED -> FALLBACK_CANCELLED_STAGE;
            default -> null;
        };
        String resolvedFailure = null;
        if (target == DownloadTaskState.FAILED) {
            resolvedFailure = failureMessage == null || failureMessage.isBlank()
                    ? FALLBACK_UNKNOWN_ERROR
                    : failureMessage;
        }
        synchronized (lifecycle) {
            if (!lifecycle.tryTransitionFrom(expectedSource, target, resolvedFailure)) {
                return false;
            }
            projectLocked(target, stageLabel);
            return true;
        }
    }

    String completedStageLabel() {
        return translate("download.stage.completed", FALLBACK_COMPLETED_STAGE);
    }

    String failedStageLabel() {
        return translate("download.stage.failed", FALLBACK_FAILED_STAGE);
    }

    String cancelledStageLabel() {
        return translate("download.progress.failedHint", FALLBACK_CANCELLED_STAGE);
    }

    static String failureText(String message) {
        if (message != null && !message.isBlank()) {
            return message;
        }
        return translate("download.stage.unknownError", FALLBACK_UNKNOWN_ERROR);
    }

    private void ensureDirectTerminalWriteAllowed() {
        if (!directTerminalWritesAllowed) {
            throw new UnsupportedOperationException(
                    "受管下载任务必须通过 DownloadTask.Control 更新终态");
        }
    }

    private static String translate(String key, String fallback) {
        try {
            String translated = UiText.tr(key);
            if (translated == null || translated.isBlank()) {
                return fallback;
            }
            return translated;
        } catch (RuntimeException unavailable) {
            return fallback;
        }
    }

    private boolean acceptsProgressLocked() {
        return lifecycle.readState() == DownloadTaskState.RUNNING;
    }

    private void projectLocked(DownloadTaskState target, String stageLabel) {
        switch (target) {
            case SUCCEEDED -> projectSucceeded(stageLabel);
            case FAILED -> projectFailed(stageLabel);
            case CANCELLED -> projectCancelled(stageLabel);
            case QUEUED, RUNNING, CANCELLING -> {
            }
        }
    }

    private void projectSucceeded(String stageLabel) {
        clearActiveTransfer();
        currentStage = stageLabel;
        stages.add(currentStage);
        if (currentPlanBytesKnown && totalBytes > 0) {
            downloadedBytes = Math.max(downloadedBytes, totalBytes);
        }
        totalBytes = Math.max(totalBytes, downloadedBytes);
        completedItems = totalItems;
        speedSamples.clear();
    }

    private void projectFailed(String stageLabel) {
        clearActiveTransfer();
        currentStage = stageLabel;
        stages.add(currentStage);
        speedSamples.clear();
    }

    private void projectCancelled(String stageLabel) {
        clearActiveTransfer();
        currentStage = stageLabel;
        stages.add(currentStage);
        speedSamples.clear();
    }

    private void clearActiveTransfer() {
        currentFile = "";
        currentFileDownloaded = 0;
        currentFileTotal = 0;
    }

    public Snapshot snapshot() {
        synchronized (lifecycle) {
            DownloadTaskState state = lifecycle.readState();
            long bytesPerSecond = 0;
            if (state == DownloadTaskState.RUNNING) {
                long now = System.nanoTime();
                long cutoff = now - SPEED_WINDOW_NANOS;
                while (!speedSamples.isEmpty()
                        && speedSamples.peekFirst().timestamp() < cutoff) {
                    speedSamples.removeFirst();
                }
                if (!speedSamples.isEmpty()) {
                    long bytes = speedSamples.stream().mapToLong(SpeedSample::bytes).sum();
                    double seconds = Math.max(
                            MIN_SPEED_WINDOW_SECONDS,
                            (now - speedSamples.peekFirst().timestamp()) / 1_000_000_000.0
                    );
                    bytesPerSecond = Math.round(bytes / seconds);
                }
            }

            return new Snapshot(
                    List.copyOf(stages),
                    currentStage,
                    currentFile,
                    currentFileDownloaded,
                    currentFileTotal,
                    downloadedBytes,
                    totalBytes,
                    completedItems,
                    totalItems,
                    bytesPerSecond,
                    currentPlanBytesKnown,
                    state,
                    lifecycle.failureMessage()
            );
        }
    }

    private boolean startsNewPlan(DownloadSummary summary) {
        return summary.downloaded() == 0
                && summary.completedItems() == 0
                && (lastPlanDownloaded > 0
                || lastPlanCompletedItems > 0
                || summary.totalItems() != lastPlanTotalItems);
    }

    public record Snapshot(
            List<String> stages,
            String currentStage,
            String currentFile,
            long currentFileDownloaded,
            long currentFileTotal,
            long downloadedBytes,
            long totalBytes,
            int completedItems,
            int totalItems,
            long bytesPerSecond,
            boolean currentPlanBytesKnown,
            DownloadTaskState state,
            String failureMessage
    ) {
        public Snapshot {
            stages = List.copyOf(stages);
            Objects.requireNonNull(state, "state");
        }

        public Snapshot(
                List<String> stages,
                String currentStage,
                String currentFile,
                long currentFileDownloaded,
                long currentFileTotal,
                long downloadedBytes,
                long totalBytes,
                int completedItems,
                int totalItems,
                long bytesPerSecond,
                boolean currentPlanBytesKnown,
                boolean finished,
                boolean failed,
                boolean cancelled,
                String failureMessage
        ) {
            this(stages, currentStage, currentFile, currentFileDownloaded, currentFileTotal,
                    downloadedBytes, totalBytes, completedItems, totalItems, bytesPerSecond,
                    currentPlanBytesKnown, legacyState(finished, failed, cancelled), failureMessage);
        }

        public boolean finished() {
            return state == DownloadTaskState.SUCCEEDED;
        }

        public boolean failed() {
            return state == DownloadTaskState.FAILED;
        }

        public boolean cancelled() {
            return state == DownloadTaskState.CANCELLED;
        }

        public boolean isActive() {
            return state.isActive();
        }

        public boolean canCancel() {
            return state.canCancel();
        }

        public boolean isTerminal() {
            return state.isTerminal();
        }

        private static DownloadTaskState legacyState(boolean finished, boolean failed,
                                                     boolean cancelled) {
            int terminals = (finished ? 1 : 0) + (failed ? 1 : 0) + (cancelled ? 1 : 0);
            if (terminals > 1) {
                throw new IllegalArgumentException(
                        "Snapshot cannot represent multiple terminal states");
            }
            if (finished) {
                return DownloadTaskState.SUCCEEDED;
            }
            if (failed) {
                return DownloadTaskState.FAILED;
            }
            if (cancelled) {
                return DownloadTaskState.CANCELLED;
            }
            return DownloadTaskState.RUNNING;
        }
    }

    private record SpeedSample(long timestamp, long bytes) {
    }
}
