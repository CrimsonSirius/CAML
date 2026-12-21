package org.chs.camlauncher.front.view.download;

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
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.task.DownloadTelemetry;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.PageLifecycle;
import org.chs.camlauncher.front.view.common.ViewScope;
import org.chs.camlauncher.front.view.common.ViewSupport;
import org.chs.camlauncher.front.viewmodel.download.InstallPresentation;
import org.chs.camlauncher.ui.control.CamlButton;
import org.chs.camlauncher.ui.control.CamlProgressBar;

import java.util.ArrayList;
import java.util.List;

/**
 * 独立下载进度页：左侧网速，右侧阶段、总进度和当前文件。
 */
public final class DownloadProgressView extends VBox implements PageLifecycle {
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
    private final ViewScope scope = new ViewScope();
    private boolean shown;

    public DownloadProgressView(InstallRequest request, DownloadTelemetry telemetry) {
        this(UiText.tr("download.progress.title", request.instanceId().value()),
                UiText.tr("download.progress.subtitle",
                        InstallPresentation.description(request), request.gameVersion()),
                telemetry, null);
    }

    public DownloadProgressView(InstallRequest request, DownloadTask task) {
        this(UiText.tr("download.progress.title", request.instanceId().value()),
                UiText.tr("download.progress.subtitle",
                        InstallPresentation.description(request), request.gameVersion()),
                task.telemetry(), task);
    }

    public DownloadProgressView(DownloadTask task) {
        this(task.title(), task.subject(), task.telemetry(), task);
    }

    private DownloadProgressView(String titleText, String subtitleText,
                                 DownloadTelemetry telemetry, DownloadTask task) {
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
        HBox header = new HBox(titleBlock, headerSpacer, cancelButton);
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
        refreshNow();
    }

    private static String formatSpeed(long bytesPerSecond) {
        return ViewSupport.formatBytes(bytesPerSecond) + "/s";
    }

    public void refreshNow() {
        if (scope.isClosed()) {
            return;
        }
        DownloadTelemetry.Snapshot snapshot = task != null
                ? task.snapshot()
                : telemetry.snapshot();
        boolean cancellable = task != null && snapshot.canCancel();
        cancelButton.setVisible(cancellable);
        cancelButton.setManaged(cancellable);
        speedLabel.setText(formatSpeed(snapshot.bytesPerSecond()));
        totalsLabel.setText(snapshot.finished()
                ? UiText.tr("download.progress.completedTotal")
                : snapshot.totalBytes() > 0
                ? UiText.tr("download.progress.totalWithMax",
                ViewSupport.formatBytes(snapshot.downloadedBytes()),
                ViewSupport.formatBytes(snapshot.totalBytes()))
                : UiText.tr("download.progress.total",
                ViewSupport.formatBytes(snapshot.downloadedBytes())));

        updateStatus(snapshot);
        updateProgress(snapshot);
        updateStages(snapshot);
        if (!snapshot.isActive()) {
            refreshTimeline.stop();
        } else if (shown && refreshTimeline.getStatus() != Animation.Status.RUNNING) {
            refreshTimeline.play();
        }
    }

    @Override
    public void dispose() {
        shown = false;
        scope.close();
        refreshTimeline.stop();
    }

    @Override
    public void onShow() {
        if (!scope.isClosed()) {
            shown = true;
            refreshNow();
        }
    }

    @Override
    public void onHide() {
        shown = false;
        refreshTimeline.stop();
    }

    private void updateStatus(DownloadTelemetry.Snapshot snapshot) {
        stageLabel.getStyleClass().removeAll(
                "app-download-status-error", "app-download-status-success");
        switch (snapshot.state()) {
            case QUEUED -> {
                stageLabel.setText(UiText.tr("tasks.status.queued"));
                currentFileLabel.setText("");
            }
            case RUNNING -> {
                stageLabel.setText(snapshot.currentStage());
                updateCurrentFile(snapshot);
            }
            case CANCELLING -> {
                stageLabel.setText(UiText.tr("tasks.status.cancelling"));
                currentFileLabel.setText(UiText.tr("download.progress.cancellingHint"));
            }
            case SUCCEEDED -> {
                stageLabel.setText(UiText.tr("download.progress.completed"));
                stageLabel.getStyleClass().add("app-download-status-success");
                currentFileLabel.setText("");
            }
            case FAILED -> {
                stageLabel.setText(UiText.tr(
                        "download.progress.failed", snapshot.failureMessage()));
                stageLabel.getStyleClass().add("app-download-status-error");
                currentFileLabel.setText("");
            }
            case CANCELLED -> {
                stageLabel.setText(UiText.tr("download.progress.cancelledHint"));
                currentFileLabel.setText("");
            }
        }
    }

    private void updateCurrentFile(DownloadTelemetry.Snapshot snapshot) {
        if (snapshot.currentFile().isBlank()) {
            currentFileLabel.setText(UiText.tr("download.progress.waiting"));
        } else if (snapshot.currentFileTotal() > 0) {
            currentFileLabel.setText(UiText.tr("download.progress.currentFileWithBytes",
                    snapshot.currentFile(),
                    ViewSupport.formatBytes(snapshot.currentFileDownloaded()),
                    ViewSupport.formatBytes(snapshot.currentFileTotal())));
        } else {
            currentFileLabel.setText(UiText.tr("download.progress.currentFile", snapshot.currentFile()));
        }
    }

    private void updateProgress(DownloadTelemetry.Snapshot snapshot) {
        switch (snapshot.state()) {
            case QUEUED -> {
                progressBar.setProgress(0);
                progressDetail.setText(UiText.tr("download.progress.queuedHint"));
                return;
            }
            case SUCCEEDED -> {
                progressBar.setProgress(1.0);
                progressDetail.setText(UiText.tr("download.progress.finishedHint"));
                return;
            }
            case FAILED -> {
                updateKnownProgress(snapshot);
                progressDetail.setText(UiText.tr("download.progress.failedHint"));
                return;
            }
            case CANCELLED -> {
                updateKnownProgress(snapshot);
                progressDetail.setText(UiText.tr("download.progress.cancelledHint"));
                return;
            }
            case CANCELLING -> {
                if (hasKnownProgress(snapshot)) {
                    updateKnownProgress(snapshot);
                } else {
                    progressBar.setProgress(0);
                    progressDetail.setText(UiText.tr("download.progress.cancellingHint"));
                }
                return;
            }
            case RUNNING -> {
                if (hasKnownProgress(snapshot)) {
                    updateKnownProgress(snapshot);
                } else {
                    progressBar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
                    progressDetail.setText(UiText.tr("download.progress.planning"));
                }
            }
        }
    }

    private static boolean hasKnownProgress(DownloadTelemetry.Snapshot snapshot) {
        return (snapshot.totalBytes() > 0 && snapshot.currentPlanBytesKnown())
                || snapshot.totalItems() > 0;
    }

    private void updateKnownProgress(DownloadTelemetry.Snapshot snapshot) {
        if (snapshot.totalBytes() > 0 && snapshot.currentPlanBytesKnown()) {
            double progress = Math.max(0, Math.min(1,
                    snapshot.downloadedBytes() / (double) snapshot.totalBytes()));
            if (snapshot.completedItems() < snapshot.totalItems()) {
                progress = Math.min(progress, 0.99);
            }
            progressBar.setProgress(progress);
            progressDetail.setText(UiText.tr("download.progress.bytesDetail",
                    progress * 100,
                    ViewSupport.formatBytes(snapshot.downloadedBytes()),
                    ViewSupport.formatBytes(snapshot.totalBytes()),
                    snapshot.completedItems(),
                    snapshot.totalItems()));
        } else if (snapshot.totalItems() > 0) {
            double progress = Math.max(0, Math.min(1,
                    snapshot.completedItems() / (double) snapshot.totalItems()));
            progressBar.setProgress(progress);
            progressDetail.setText(UiText.tr("download.progress.filesDetail",
                    snapshot.completedItems(), snapshot.totalItems()));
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
        DownloadTaskState state = snapshot.state();
        for (int index = 0; index < stages.size(); index++) {
            HBox row = stageRows.get(index);
            Label marker = stageMarkers.get(index);
            Label title = stageTitles.get(index);
            title.setText(stages.get(index));
            row.getStyleClass().removeAll(STAGE_STATE_CLASSES);

            boolean done = state == DownloadTaskState.SUCCEEDED
                    || (state != DownloadTaskState.QUEUED && index < currentIndex);
            boolean active = (state == DownloadTaskState.RUNNING
                    || state == DownloadTaskState.CANCELLING) && index == currentIndex;
            boolean failed = state == DownloadTaskState.FAILED && index == currentIndex;
            boolean cancelled = state == DownloadTaskState.CANCELLED && index == currentIndex;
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
}
