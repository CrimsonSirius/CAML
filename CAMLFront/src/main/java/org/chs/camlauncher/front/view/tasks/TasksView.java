package org.chs.camlauncher.front.view.tasks;

import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.beans.value.ChangeListener;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.task.DownloadTelemetry;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.BackNavigable;
import org.chs.camlauncher.front.view.common.BackNavigationSupport;
import org.chs.camlauncher.front.view.common.PageLifecycle;
import org.chs.camlauncher.front.view.common.PageNavigator;
import org.chs.camlauncher.front.view.common.ViewScope;
import org.chs.camlauncher.front.view.common.ViewSupport;
import org.chs.camlauncher.front.view.content.ModDownloadLayout;
import org.chs.camlauncher.front.view.content.ModViewSupport;
import org.chs.camlauncher.front.view.download.DownloadProgressView;
import org.chs.camlauncher.front.viewmodel.download.DownloadsViewModel;
import org.chs.camlauncher.front.viewmodel.tasks.TasksViewModel;
import org.chs.camlauncher.ui.control.CamlPageHost;
import org.chs.camlauncher.ui.control.CamlProgressBar;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 任务中心：列出下载与安装任务，并复用下载进度页展示单个任务。
 */
public final class TasksView extends VBox implements PageLifecycle, BackNavigable {
    private static final Duration REFRESH_INTERVAL = Duration.millis(250);
    private static final String[] STATUS_CLASSES = {
            "app-task-status-running",
            "app-task-status-completed",
            "app-task-status-failed",
            "app-task-status-cancelled"
    };

    private final ObservableList<DownloadTask> tasks;
    private final TasksViewModel viewModel;
    private final VBox listPage = new VBox();
    private final VBox taskList = new VBox();
    private final Label emptyLabel = new Label(UiText.tr("tasks.empty"));
    private final ScrollPane taskScroll = new ScrollPane(listPage);
    private final CamlPageHost contentHost;
    private final PageNavigator<Node> contentNavigator;
    private final Map<DownloadTask, TaskRow> taskRows = new LinkedHashMap<>();
    private final ListChangeListener<DownloadTask> taskListListener = change -> rebuildRows();
    private final ChangeListener<DownloadTask> selectedTaskListener =
            (observable, oldValue, newValue) -> renderSelection(newValue);
    private final Timeline refreshTimeline = new Timeline(
            new KeyFrame(REFRESH_INTERVAL, event -> refreshRows()));
    private ModDownloadLayout.Plan appliedPlan;
    private DownloadProgressView detailView;
    private final BackNavigationSupport backNavigation = new BackNavigationSupport();
    private boolean shown;
    private final ViewScope scope = new ViewScope();

    public TasksView(DownloadsViewModel downloads) {
        this(new TasksViewModel(downloads));
    }

    public TasksView(ObservableList<DownloadTask> tasks) {
        this(new TasksViewModel(tasks));
    }

    public TasksView(TasksViewModel viewModel) {
        this.viewModel = viewModel;
        this.tasks = viewModel.tasks();
        getStyleClass().add("app-task-page");
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);

        Label title = new Label(UiText.tr("tasks.title"));
        title.getStyleClass().add("app-task-title");
        Label subtitle = new Label(UiText.tr("tasks.subtitle"));
        subtitle.getStyleClass().addAll("caml-body-medium", "caml-on-surface-muted");
        subtitle.setWrapText(true);

        emptyLabel.getStyleClass().addAll("caml-body-medium", "caml-on-surface-muted");
        taskList.getStyleClass().add("app-task-list");
        taskList.setFillWidth(true);
        listPage.getChildren().addAll(title, subtitle, emptyLabel, taskList);
        listPage.getStyleClass().add("app-task-list-page");
        listPage.setFillWidth(true);
        listPage.setMaxWidth(Double.MAX_VALUE);

        taskScroll.setFitToWidth(true);
        taskScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        taskScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        taskScroll.getStyleClass().add("app-instance-scroll");
        taskScroll.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        VBox.setVgrow(taskScroll, Priority.ALWAYS);

        contentHost = new CamlPageHost(taskScroll);
        contentNavigator = new PageNavigator<>(contentHost::setPage);
        contentNavigator.show(taskScroll, PageNavigator.Retention.RETAIN);
        contentHost.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        VBox.setVgrow(contentHost, Priority.ALWAYS);
        getChildren().setAll(contentHost);

        refreshTimeline.setCycleCount(Timeline.INDEFINITE);
        tasks.addListener(taskListListener);
        viewModel.selectedTaskProperty().addListener(selectedTaskListener);
        applyPlan(ModDownloadLayout.WIDE);
        ViewSupport.onLayoutMetricsChanged(this, this::updateLayout);
        rebuildRows();
        renderSelection(viewModel.selectedTask());
    }

    private static String statusText(DownloadTelemetry.Snapshot snapshot) {
        return switch (snapshot.state()) {
            case QUEUED -> UiText.tr("tasks.status.queued");
            case RUNNING -> UiText.tr("tasks.status.running");
            case CANCELLING -> UiText.tr("tasks.status.cancelling");
            case SUCCEEDED -> UiText.tr("tasks.status.completed");
            case FAILED -> UiText.tr("tasks.status.failed");
            case CANCELLED -> UiText.tr("tasks.status.cancelled");
        };
    }

    private static void applyStatusClass(Label status, DownloadTelemetry.Snapshot snapshot) {
        status.getStyleClass().removeAll(STATUS_CLASSES);
        status.getStyleClass().add(switch (snapshot.state()) {
            case QUEUED, RUNNING, CANCELLING -> "app-task-status-running";
            case SUCCEEDED -> "app-task-status-completed";
            case FAILED -> "app-task-status-failed";
            case CANCELLED -> "app-task-status-cancelled";
        });
    }

    private static String iconText(DownloadTelemetry.Snapshot snapshot) {
        return switch (snapshot.state()) {
            case QUEUED -> "○";
            case RUNNING -> "▶";
            case CANCELLING -> "…";
            case SUCCEEDED -> "✓";
            case FAILED -> "!";
            case CANCELLED -> "×";
        };
    }

    private static String detailText(DownloadTelemetry.Snapshot snapshot) {
        return switch (snapshot.state()) {
            case QUEUED -> UiText.tr("download.progress.queuedHint");
            case RUNNING -> snapshot.currentFile().isBlank()
                    ? snapshot.currentStage()
                    : snapshot.currentFile();
            case CANCELLING -> UiText.tr("download.progress.cancellingHint");
            case SUCCEEDED -> UiText.tr("download.progress.finishedHint");
            case FAILED -> snapshot.failureMessage().isBlank()
                    ? snapshot.currentStage()
                    : snapshot.failureMessage();
            case CANCELLED -> UiText.tr("download.progress.cancelledHint");
        };
    }

    private static double progress(DownloadTelemetry.Snapshot snapshot) {
        if (snapshot.state() == DownloadTaskState.SUCCEEDED) {
            return 1;
        }
        if (snapshot.totalBytes() > 0) {
            return Math.max(0, Math.min(1,
                    snapshot.downloadedBytes() / (double) snapshot.totalBytes()));
        }
        return switch (snapshot.state()) {
            case QUEUED -> 0;
            case RUNNING, CANCELLING -> ProgressBar.INDETERMINATE_PROGRESS;
            case SUCCEEDED -> 1;
            case FAILED, CANCELLED -> 0;
        };
    }

    public DownloadTask currentTask() {
        return viewModel.selectedTask();
    }

    public void showTask(DownloadTask task) {
        if (scope.isClosed() || task == null) {
            return;
        }
        viewModel.selectTask(task);
    }

    private void renderSelection(DownloadTask task) {
        if (scope.isClosed()) {
            return;
        }
        if (task == null) {
            showListPage();
            return;
        }
        detailView = new DownloadProgressView(task);
        contentNavigator.show(detailView, PageNavigator.Retention.DISPOSE);
        backNavigation.setBackAction(this::showList);
    }

    public void showList() {
        if (scope.isClosed()) {
            return;
        }
        viewModel.clearSelection();
    }

    private void showListPage() {
        detailView = null;
        contentNavigator.show(taskScroll, PageNavigator.Retention.RETAIN);
        backNavigation.setBackAction(null);
        refreshRows();
    }

    @Override
    public boolean canGoBack() {
        return backNavigation.canGoBack();
    }

    @Override
    public void goBack() {
        backNavigation.goBack();
    }

    @Override
    public void setBackStateListener(Runnable listener) {
        backNavigation.setBackStateListener(listener);
    }

    private void updateLayout() {
        double width = getWidth();
        if (width <= 0) {
            return;
        }
        applyPlan(ModDownloadLayout.plan(width, ViewSupport.uiFactor(this)));
    }

    private void applyPlan(ModDownloadLayout.Plan plan) {
        if (plan.equals(appliedPlan)) {
            return;
        }
        boolean scaleChanged = appliedPlan != null && appliedPlan.factor() != plan.factor();
        appliedPlan = plan;
        listPage.setPadding(new Insets(plan.contentPaddingVertical(),
                plan.contentPaddingHorizontal(), plan.contentPaddingVertical(),
                plan.contentPaddingHorizontal()));
        listPage.setSpacing(plan.sectionSpacing());
        taskList.setSpacing(plan.listSpacing());
        if (scaleChanged) {
            rebuildRows();
        }
    }

    private void rebuildRows() {
        if (scope.isClosed()) {
            return;
        }
        taskList.getChildren().clear();
        taskRows.clear();
        for (DownloadTask task : tasks) {
            TaskRow row = createTaskRow(task);
            taskRows.put(task, row);
            taskList.getChildren().add(row.container());
        }
        boolean empty = taskRows.isEmpty();
        emptyLabel.setVisible(empty);
        emptyLabel.setManaged(empty);
        refreshRows();
    }

    private TaskRow createTaskRow(DownloadTask task) {
        ModDownloadLayout.Plan plan = plan();
        int iconSize = (int) Math.round(plan.iconSize());

        Label icon = new Label();
        icon.getStyleClass().addAll("app-mod-icon-text", "app-task-icon");
        StackPane placeholder = new StackPane(icon);
        placeholder.getStyleClass().add("app-mod-icon-placeholder");
        placeholder.setMinSize(iconSize, iconSize);
        placeholder.setPrefSize(iconSize, iconSize);
        placeholder.setMaxSize(iconSize, iconSize);

        Label title = new Label(task.title());
        title.getStyleClass().add("app-mod-title");
        title.setMinWidth(0);
        title.setMaxWidth(Double.MAX_VALUE);

        Label status = new Label();
        status.getStyleClass().add("app-mod-source");
        status.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        status.setAlignment(Pos.CENTER_RIGHT);

        HBox heading = new HBox(title, status);
        heading.getStyleClass().add("app-mod-title-row");
        heading.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(title, Priority.ALWAYS);

        Label subject = new Label(task.subject());
        subject.getStyleClass().add("app-mod-summary");
        subject.setMinWidth(0);
        subject.setMaxWidth(Double.MAX_VALUE);

        CamlProgressBar progress = new CamlProgressBar();
        progress.getStyleClass().add("app-task-progress");
        progress.setMaxWidth(Double.MAX_VALUE);

        Label detail = new Label();
        detail.getStyleClass().add("app-mod-meta");
        detail.setMinWidth(0);
        detail.setMaxWidth(Double.MAX_VALUE);

        VBox text = new VBox(heading, subject, progress, detail);
        text.getStyleClass().add("app-mod-text");
        text.setFillWidth(true);
        text.setMinWidth(0);
        text.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(text, Priority.ALWAYS);

        StackPane row = ModViewSupport.resultRow(plan, placeholder, text,
                UiText.tr("tasks.open", task.title(), task.subject()),
                () -> showTask(task));
        return new TaskRow(row, icon, title, status, subject, detail, progress);
    }

    private void refreshRows() {
        if (scope.isClosed()) {
            return;
        }
        boolean anyActive = false;
        for (Map.Entry<DownloadTask, TaskRow> entry : taskRows.entrySet()) {
            DownloadTask task = entry.getKey();
            TaskRow row = entry.getValue();
            DownloadTelemetry.Snapshot snapshot = task.snapshot();
            anyActive |= snapshot.isActive();
            row.icon().setText(iconText(snapshot));
            row.title().setText(task.title());
            row.status().setText(statusText(snapshot));
            applyStatusClass(row.status(), snapshot);
            row.subject().setText(task.subject());
            row.detail().setText(detailText(snapshot));
            row.progress().setProgress(progress(snapshot));
        }
        if (shown && anyActive) {
            if (refreshTimeline.getStatus() != Animation.Status.RUNNING) {
                refreshTimeline.play();
            }
        } else {
            refreshTimeline.stop();
        }
    }

    private ModDownloadLayout.Plan plan() {
        return appliedPlan == null ? ModDownloadLayout.WIDE : appliedPlan;
    }

    public void refreshNow() {
        refreshRows();
    }

    @Override
    public void onShow() {
        shown = true;
        contentNavigator.resume();
        if (detailView == null) {
            refreshRows();
        }
    }

    @Override
    public void onHide() {
        shown = false;
        refreshTimeline.stop();
        contentNavigator.hide();
    }

    @Override
    public void dispose() {
        if (scope.isClosed()) {
            return;
        }
        scope.close();
        refreshTimeline.stop();
        tasks.removeListener(taskListListener);
        viewModel.selectedTaskProperty().removeListener(selectedTaskListener);
        contentNavigator.dispose();
        detailView = null;
    }

    private record TaskRow(
            StackPane container,
            Label icon,
            Label title,
            Label status,
            Label subject,
            Label detail,
            CamlProgressBar progress
    ) {
    }
}
