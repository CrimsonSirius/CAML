package org.chs.camlauncher.front.view;

import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.task.DownloadTelemetry;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.ui.control.CamlButton;
import org.chs.camlauncher.ui.control.CamlProgressBar;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 独立下载进度页：左侧网速，右侧阶段、总进度和当前文件。 */
final class DownloadProgressView extends VBox implements PageLifecycle {
    private static final Duration REFRESH_INTERVAL = Duration.millis(200);
    private static final String[] STAGE_STATE_CLASSES = {
            "app-download-stage-done",
            "app-download-stage-active",
            "app-download-stage-failed"
    };

    private final DownloadTelemetry telemetry;
    private final Label speedLabel = new Label(UiText.tr("download.progress.speedValue"));
    private final Label totalsLabel = new Label();
    private final Label stageLabel = new Label(UiText.tr("download.progress.preparing"));
    private final Label currentFileLabel = new Label(UiText.tr("download.progress.waiting"));
    private final Label progressDetail = new Label();
    private final CamlProgressBar progressBar = new CamlProgressBar();
    private final VBox stageList = new VBox();
    private final List<HBox> stageRows = new ArrayList<>();
    private final List<Label> stageMarkers = new ArrayList<>();
    private final List<Label> stageTitles = new ArrayList<>();
    private final DownloadTask task;
    private final CamlButton cancelButton;
    private final Timeline refreshTimeline;
    private boolean disposed;

    DownloadProgressView(DownloadRequest request, DownloadTelemetry telemetry, Runnable onBack) {
        this(UiText.tr("download.progress.title", request.instanceId()),
                UiText.tr("download.progress.subtitle",
                        request.description(), request.version().id()),
                telemetry, onBack, UiText.tr("download.progress.back"), null);
    }

    DownloadProgressView(DownloadRequest request, DownloadTask task, Runnable onBack) {
        this(UiText.tr("download.progress.title", request.instanceId()),
                UiText.tr("download.progress.subtitle",
                        request.description(), request.version().id()),
                task.telemetry(), onBack, UiText.tr("download.progress.back"), task);
    }

    DownloadProgressView(DownloadTask task, Runnable onBack) {
        this(task.title(), task.subject(), task.telemetry(), onBack,
                UiText.tr("tasks.back"), task);
    }

    private DownloadProgressView(String titleText, String subtitleText,
                                 DownloadTelemetry telemetry, Runnable onBack,
                                 String backText, DownloadTask task) {
        this.telemetry = telemetry;
        this.task = task;
        // 留白与间距来自 app.css 的 .app-download-progress-page（em），随根字号等比缩放。
        getStyleClass().add("app-download-progress-page");
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);

        Label title = new Label(titleText);
        title.getStyleClass().add("app-download-progress-heading");
        title.setWrapText(true);
        title.setFocusTraversable(true);
        Label subtitle = new Label(subtitleText);
        subtitle.getStyleClass().addAll("caml-body-medium", "caml-on-surface-muted");
        subtitle.setWrapText(true);
        VBox titleBlock = new VBox(title, subtitle);
        titleBlock.getStyleClass().add("app-download-title-block");

        CamlButton back = CamlButton.outlined(backText);
        back.getStyleClass().add("app-pill-button");
        back.setOnAction(event -> onBack.run());

        cancelButton = CamlButton.outlined(UiText.tr("common.cancel"));
        cancelButton.getStyleClass().add("app-pill-button");
        cancelButton.setOnAction(event -> {
            if (task != null) {
                task.cancel();
                refreshNow();
            }
        });

        Region headerSpacer = new Region();
        HBox.setHgrow(headerSpacer, Priority.ALWAYS);
        HBox header = new HBox(titleBlock, headerSpacer, cancelButton, back);
        header.getStyleClass().add("app-download-header");
        header.setAlignment(Pos.CENTER_LEFT);

        Label speedTitle = new Label(UiText.tr("download.progress.speed"));
        speedTitle.getStyleClass().add("app-download-card-title");
        speedLabel.getStyleClass().add("app-download-speed-value");
        totalsLabel.getStyleClass().addAll("caml-body-small", "caml-on-surface-muted");
        totalsLabel.setWrapText(true);
        VBox speedCard = new VBox(speedTitle, speedLabel, totalsLabel);
        speedCard.getStyleClass().addAll("app-download-card", "app-download-speed-card");
        speedCard.setAlignment(Pos.TOP_LEFT);

        Label progressTitle = new Label(UiText.tr("download.progress.progress"));
        progressTitle.getStyleClass().add("app-download-card-title");
        progressBar.setMaxWidth(Double.MAX_VALUE);
        stageLabel.getStyleClass().add("app-download-stage-current");
        stageLabel.setWrapText(true);
        currentFileLabel.getStyleClass().addAll("caml-body-small", "caml-on-surface-muted");
        currentFileLabel.setWrapText(true);
        progressDetail.getStyleClass().add("app-download-progress-detail");
        progressDetail.setWrapText(true);
        stageList.getStyleClass().add("app-download-stage-list");

        VBox progressCard = new VBox(
                progressTitle, progressBar, progressDetail, stageLabel, currentFileLabel, stageList);
        progressCard.getStyleClass().addAll("app-download-card", "app-download-progress-card");
        progressCard.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(progressCard, Priority.ALWAYS);

        HBox body = new HBox(speedCard, progressCard);
        body.getStyleClass().add("app-download-progress-body");
        body.setAlignment(Pos.TOP_LEFT);
        body.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);

        ScrollPane bodyScroll = new ScrollPane(body);
        bodyScroll.getStyleClass().add("app-download-progress-scroll");
        bodyScroll.setFitToWidth(true);
        bodyScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        bodyScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        bodyScroll.setMinHeight(0);
        bodyScroll.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        VBox.setVgrow(bodyScroll, Priority.ALWAYS);

        getChildren().addAll(header, bodyScroll);

        refreshTimeline = new Timeline(new KeyFrame(REFRESH_INTERVAL, event -> refreshNow()));
        refreshTimeline.setCycleCount(Animation.INDEFINITE);
        refreshTimeline.play();
        refreshNow();
    }

    void refreshNow() {
        if (disposed) {
            return;
        }
        DownloadTelemetry.Snapshot snapshot = telemetry.snapshot();
        boolean cancellable = task != null && task.isRunning();
        cancelButton.setVisible(cancellable);
        cancelButton.setManaged(cancellable);
        speedLabel.setText(formatSpeed(snapshot.bytesPerSecond()));
        totalsLabel.setText(snapshot.finished()
                ? UiText.tr("download.progress.completedTotal")
                : snapshot.totalBytes() > 0
                ? UiText.tr("download.progress.totalWithMax",
                        formatBytes(snapshot.downloadedBytes()),
                        formatBytes(snapshot.totalBytes()))
                : UiText.tr("download.progress.total",
                        formatBytes(snapshot.downloadedBytes())));

        updateStatus(snapshot);
        updateProgress(snapshot);
        updateStages(snapshot);
    }

    @Override
    public void dispose() {
        disposed = true;
        refreshTimeline.stop();
    }

    @Override
    public void onShow() {
        if (!disposed && refreshTimeline.getStatus() != Animation.Status.RUNNING) {
            refreshNow();
            refreshTimeline.play();
        }
    }

    @Override
    public void onHide() {
        refreshTimeline.stop();
    }

    private void updateStatus(DownloadTelemetry.Snapshot snapshot) {
        stageLabel.getStyleClass().removeAll(
                "app-download-status-error", "app-download-status-success");
        if (snapshot.failed()) {
            stageLabel.setText(UiText.tr("download.progress.failed", snapshot.failureMessage()));
            stageLabel.getStyleClass().add("app-download-status-error");
        } else if (snapshot.cancelled()) {
            stageLabel.setText(UiText.tr("download.progress.failedHint"));
        } else if (snapshot.finished()) {
            stageLabel.setText(UiText.tr("download.progress.completed"));
            stageLabel.getStyleClass().add("app-download-status-success");
        } else {
            stageLabel.setText(snapshot.currentStage());
        }
        if (snapshot.currentFile().isBlank()) {
            currentFileLabel.setText(UiText.tr("download.progress.waiting"));
        } else if (snapshot.currentFileTotal() > 0) {
            currentFileLabel.setText(UiText.tr("download.progress.currentFileWithBytes",
                    snapshot.currentFile(),
                    formatBytes(snapshot.currentFileDownloaded()),
                    formatBytes(snapshot.currentFileTotal())));
        } else {
            currentFileLabel.setText(UiText.tr("download.progress.currentFile", snapshot.currentFile()));
        }
    }

    private void updateProgress(DownloadTelemetry.Snapshot snapshot) {
        if (snapshot.finished()) {
            progressBar.setProgress(1.0);
            progressDetail.setText(UiText.tr("download.progress.finishedHint"));
            return;
        }
        if (snapshot.failed()) {
            progressDetail.setText(UiText.tr("download.progress.failedHint"));
            return;
        }
        if (snapshot.cancelled()) {
            progressDetail.setText(UiText.tr("download.progress.failedHint"));
            return;
        }

        if (snapshot.totalBytes() > 0 && snapshot.currentPlanBytesKnown()) {
            double progress = Math.max(0, Math.min(1,
                    snapshot.downloadedBytes() / (double) snapshot.totalBytes()));
            if (snapshot.completedItems() < snapshot.totalItems()) {
                progress = Math.min(progress, 0.99);
            }
            progressBar.setProgress(progress);
            progressDetail.setText(UiText.tr("download.progress.bytesDetail",
                    progress * 100,
                    formatBytes(snapshot.downloadedBytes()),
                    formatBytes(snapshot.totalBytes()),
                    snapshot.completedItems(),
                    snapshot.totalItems()));
        } else if (snapshot.totalItems() > 0) {
            double progress = Math.max(0, Math.min(1,
                    snapshot.completedItems() / (double) snapshot.totalItems()));
            progressBar.setProgress(progress);
            progressDetail.setText(UiText.tr("download.progress.filesDetail",
                    snapshot.completedItems(), snapshot.totalItems()));
        } else {
            progressBar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
            progressDetail.setText(UiText.tr("download.progress.planning"));
        }
    }

    private void updateStages(DownloadTelemetry.Snapshot snapshot) {
        List<String> stages = snapshot.stages();
        while (stageRows.size() < stages.size()) {
            Label marker = new Label("○");
            marker.getStyleClass().add("app-download-stage-marker");
            Label title = new Label();
            title.getStyleClass().add("app-download-stage-title");
            title.setWrapText(true);
            HBox row = new HBox(marker, title);
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().add("app-download-stage-row");
            HBox.setHgrow(title, Priority.ALWAYS);
            stageRows.add(row);
            stageMarkers.add(marker);
            stageTitles.add(title);
            stageList.getChildren().add(row);
        }

        int currentIndex = stages.indexOf(snapshot.currentStage());
        for (int index = 0; index < stages.size(); index++) {
            HBox row = stageRows.get(index);
            Label marker = stageMarkers.get(index);
            Label title = stageTitles.get(index);
            title.setText(stages.get(index));
            row.getStyleClass().removeAll(STAGE_STATE_CLASSES);

            boolean done = snapshot.finished() || index < currentIndex;
            boolean active = !snapshot.finished() && !snapshot.failed()
                    && !snapshot.cancelled() && index == currentIndex;
            boolean failed = snapshot.failed() && index == currentIndex;
            boolean cancelled = snapshot.cancelled() && index == currentIndex;
            if (done) {
                marker.setText("✓");
                row.getStyleClass().add("app-download-stage-done");
            } else if (active) {
                marker.setText("●");
                row.getStyleClass().add("app-download-stage-active");
            } else if (failed) {
                marker.setText("!");
                row.getStyleClass().add("app-download-stage-failed");
            } else if (cancelled) {
                marker.setText("×");
            } else {
                marker.setText("○");
            }
        }
    }

    private static String formatSpeed(long bytesPerSecond) {
        return formatBytes(bytesPerSecond) + "/s";
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double value = bytes;
        String[] units = {"KB", "MB", "GB", "TB"};
        int unit = -1;
        do {
            value /= 1024.0;
            unit++;
        } while (value >= 1024 && unit < units.length - 1);
        return String.format(Locale.ROOT, value >= 100 ? "%.0f %s" : "%.1f %s",
                value, units[unit]);
    }
}
