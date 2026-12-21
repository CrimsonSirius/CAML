package org.chs.camlauncher.front.view.tasks;

import org.chs.camlauncher.front.view.FxTestSupport;

import javafx.animation.Animation;
import javafx.animation.Timeline;
import javafx.collections.FXCollections;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadStage;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.task.DownloadTelemetry;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.ui.control.CamlProgressBar;
import org.chs.camlauncher.ui.theme.CamlTheme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.List;

import static org.chs.camlauncher.front.view.FxTestSupport.addStylesheet;
import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TasksViewTest {
    @TempDir
    Path dataDirectory;

    @BeforeAll
    static void startToolkit() throws Exception {
        FxTestSupport.ensureStarted();
    }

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
    void listsTasksAsModRowsAndOpensDownloadProgressDetail() throws Exception {
        boolean[] measured = onFxThread(() -> {
            DownloadTask task = task();
            TasksView view = new TasksView(
                    FXCollections.observableArrayList(task));
            Scene scene = layout(view);
            view.onShow();
            layout(view, scene);

            Label heading = (Label) view.lookup(".app-task-title");
            Button row = (Button) view.lookup(".app-mod-item");
            Label running = (Label) view.lookup(".app-task-status-running");
            assertNotNull(heading);
            assertNotNull(row);
            assertNotNull(running);
            assertEquals("任务", heading.getText());
            assertEquals("进行中", running.getText());

            row.fire();
            layout(view, scene);
            assertSame(task, view.currentTask());
            assertNotNull(view.lookup(".app-download-progress-page"));
            List<Button> pills = view.lookupAll(".app-pill-button").stream()
                    .map(Button.class::cast)
                    .toList();
            assertEquals(1, pills.size());

            Button cancel = pills.stream()
                    .filter(button -> UiText.tr("common.cancel").equals(button.getText()))
                    .findFirst()
                    .orElseThrow();
            cancel.fire();
            assertTrue(task.snapshot().cancelled());

            assertTrue(view.canGoBack());
            view.goBack();
            layout(view, scene);
            assertNull(view.currentTask());
            assertNotNull(view.lookup(".app-mod-item"));

            return new boolean[]{true};
        });

        assertTrue(measured[0]);
    }

    @Test
    void completedTaskKeepsItsHistoryRowAndShowsCompletedStatus() throws Exception {
        onFxThread(() -> {
            DownloadTask task = task();
            TasksView view = new TasksView(FXCollections.observableArrayList(task));
            Scene scene = layout(view);
            view.onShow();

            task.complete();
            view.refreshNow();
            layout(view, scene);

            Label completed = (Label) view.lookup(".app-task-status-completed");
            assertNotNull(completed);
            assertEquals("已完成", completed.getText());
            assertNotNull(view.lookup(".app-mod-item"));
            return null;
        });
    }

    @Test
    void queuedOnlyTaskKeepsRefreshActiveAndCanBeCancelled() throws Exception {
        onFxThread(() -> {
            DownloadTask task = DownloadTask.createManaged(
                    "operation.installLoader", new Object[]{"Fabric", "queued-test"},
                    "queued-test").task();
            TasksView view = new TasksView(FXCollections.observableArrayList(task));
            Scene scene = layout(view);
            view.onShow();
            layout(view, scene);

            Timeline timeline = refreshTimeline(view);
            assertEquals(Animation.Status.RUNNING, timeline.getStatus());
            Label queued = (Label) view.lookup(".app-mod-source");
            assertNotNull(queued);
            assertEquals(UiText.tr("tasks.status.queued"), queued.getText());

            Button row = (Button) view.lookup(".app-mod-item");
            assertNotNull(row);
            row.fire();
            layout(view, scene);
            Button cancel = view.lookupAll(".app-pill-button").stream()
                    .map(Button.class::cast)
                    .filter(button -> UiText.tr("common.cancel").equals(button.getText()))
                    .findFirst()
                    .orElseThrow();
            assertTrue(cancel.isVisible());

            cancel.fire();
            assertTrue(task.snapshot().cancelled());
            assertTrue(task.isTerminal());
            view.dispose();
            return null;
        });
    }

    @Test
    void allSixStatesRenderExpectedPresentationAndRefreshActivity() throws Exception {
        onFxThread(() -> {
            List<String> statusClasses = List.of(
                    "app-task-status-running",
                    "app-task-status-completed",
                    "app-task-status-failed",
                    "app-task-status-cancelled");
            for (DownloadTaskState state : DownloadTaskState.values()) {
                DownloadTask.Managed managed = managedTask(state);
                TasksView view = new TasksView(FXCollections.observableArrayList(managed.task()));
                Scene scene = layout(view);
                view.onShow();
                layout(view, scene);

                Label icon = (Label) view.lookup(".app-task-icon");
                Label status = (Label) view.lookup(".app-mod-source");
                Label detail = (Label) view.lookup(".app-mod-meta");
                CamlProgressBar progress = (CamlProgressBar) view.lookup(".app-task-progress");
                assertNotNull(icon, state.name());
                assertNotNull(status, state.name());
                assertNotNull(detail, state.name());
                assertNotNull(progress, state.name());

                String expectedStatus;
                String expectedIcon;
                String expectedDetail;
                String expectedClass;
                double expectedProgress;
                Animation.Status expectedTimeline;
                switch (state) {
                    case QUEUED -> {
                        expectedStatus = UiText.tr("tasks.status.queued");
                        expectedIcon = "○";
                        expectedDetail = UiText.tr("download.progress.queuedHint");
                        expectedClass = "app-task-status-running";
                        expectedProgress = 0;
                        expectedTimeline = Animation.Status.RUNNING;
                    }
                    case RUNNING -> {
                        expectedStatus = UiText.tr("tasks.status.running");
                        expectedIcon = "▶";
                        expectedDetail = UiText.tr("download.stage.version.downloadFiles");
                        expectedClass = "app-task-status-running";
                        expectedProgress = 0.4;
                        expectedTimeline = Animation.Status.RUNNING;
                    }
                    case CANCELLING -> {
                        expectedStatus = UiText.tr("tasks.status.cancelling");
                        expectedIcon = "…";
                        expectedDetail = UiText.tr("download.progress.cancellingHint");
                        expectedClass = "app-task-status-running";
                        expectedProgress = 0.4;
                        expectedTimeline = Animation.Status.RUNNING;
                    }
                    case SUCCEEDED -> {
                        expectedStatus = UiText.tr("tasks.status.completed");
                        expectedIcon = "✓";
                        expectedDetail = UiText.tr("download.progress.finishedHint");
                        expectedClass = "app-task-status-completed";
                        expectedProgress = 1;
                        expectedTimeline = Animation.Status.STOPPED;
                    }
                    case FAILED -> {
                        expectedStatus = UiText.tr("tasks.status.failed");
                        expectedIcon = "!";
                        expectedDetail = "boom";
                        expectedClass = "app-task-status-failed";
                        expectedProgress = 0.4;
                        expectedTimeline = Animation.Status.STOPPED;
                    }
                    case CANCELLED -> {
                        expectedStatus = UiText.tr("tasks.status.cancelled");
                        expectedIcon = "×";
                        expectedDetail = UiText.tr("download.progress.cancelledHint");
                        expectedClass = "app-task-status-cancelled";
                        expectedProgress = 0.4;
                        expectedTimeline = Animation.Status.STOPPED;
                    }
                    default -> throw new AssertionError(state);
                }

                assertEquals(expectedIcon, icon.getText(), state.name());
                assertEquals(expectedStatus, status.getText(), state.name());
                assertEquals(expectedDetail, detail.getText(), state.name());
                assertEquals(expectedProgress, progress.getProgress(), 0.001, state.name());
                for (String statusClass : statusClasses) {
                    assertEquals(statusClass.equals(expectedClass),
                            status.getStyleClass().contains(statusClass),
                            state.name() + " " + statusClass);
                }
                assertEquals(expectedTimeline, refreshTimeline(view).getStatus(), state.name());
                view.dispose();
            }
            return null;
        });
    }

    @Test
    void queuedTaskTransitionsThroughRunningAndCancellingUntilTerminal() throws Exception {
        onFxThread(() -> {
            DownloadTask.Managed managed = DownloadTask.createManaged(
                    "operation.installLoader", new Object[]{"Fabric", "queued-flow"},
                    "queued-flow");
            TasksView view = new TasksView(FXCollections.observableArrayList(managed.task()));
            Scene scene = layout(view);
            view.onShow();
            layout(view, scene);

            Label status = (Label) view.lookup(".app-mod-source");
            CamlProgressBar progress = (CamlProgressBar) view.lookup(".app-task-progress");
            Timeline timeline = refreshTimeline(view);
            assertEquals(UiText.tr("tasks.status.queued"), status.getText());
            assertEquals(Animation.Status.RUNNING, timeline.getStatus());

            assertTrue(managed.control().tryStart());
            view.refreshNow();
            layout(view, scene);
            assertEquals(UiText.tr("tasks.status.running"), status.getText());
            assertEquals(ProgressBar.INDETERMINATE_PROGRESS, progress.getProgress(), 0.001);
            assertEquals(Animation.Status.RUNNING, timeline.getStatus());

            assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING,
                    managed.control().requestCancel());
            view.refreshNow();
            layout(view, scene);
            assertEquals(UiText.tr("tasks.status.cancelling"), status.getText());
            assertEquals(ProgressBar.INDETERMINATE_PROGRESS, progress.getProgress(), 0.001);
            assertEquals(Animation.Status.RUNNING, timeline.getStatus());

            assertTrue(managed.control().tryCancelAfterExit());
            view.refreshNow();
            layout(view, scene);
            assertEquals(UiText.tr("tasks.status.cancelled"), status.getText());
            assertEquals(Animation.Status.STOPPED, timeline.getStatus());
            view.dispose();
            return null;
        });
    }

    @Test
    void multiPlanUnknownBytesUsesFileProgressAcrossCancellationStates() throws Exception {
        onFxThread(() -> {
            DownloadTask.Managed managed = DownloadTask.createManaged(
                    "operation.installLoader", new Object[]{"Fabric", "multi-plan"},
                    "multi-plan");
            assertTrue(managed.control().tryStart());
            DownloadTelemetry telemetry = managed.task().telemetry();
            telemetry.onSummary(new DownloadListener.DownloadSummary(100, 100, 1, 1));
            telemetry.onSummary(new DownloadListener.DownloadSummary(0, 0, 0, 3));
            telemetry.onSummary(new DownloadListener.DownloadSummary(30, 0, 1, 3));
            DownloadTelemetry.Snapshot raw = telemetry.snapshot();
            assertEquals(130, raw.downloadedBytes());
            assertEquals(100, raw.totalBytes());
            assertEquals(2, raw.completedItems());
            assertEquals(4, raw.totalItems());
            assertTrue(!raw.currentPlanBytesKnown());

            TasksView view = new TasksView(FXCollections.observableArrayList(managed.task()));
            Scene scene = layout(view);
            view.onShow();
            layout(view, scene);
            CamlProgressBar progress = (CamlProgressBar) view.lookup(".app-task-progress");
            assertNotNull(progress);
            assertEquals(0.5, progress.getProgress(), 0.001);

            assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING,
                    managed.control().requestCancel());
            view.refreshNow();
            assertEquals(0.5, progress.getProgress(), 0.001);

            assertTrue(managed.control().tryCancelAfterExit());
            view.refreshNow();
            assertEquals(0.5, progress.getProgress(), 0.001);
            view.dispose();
            return null;
        });
    }

    @Test
    void hiddenThenShownTaskListReadsLatestTerminalState() throws Exception {
        onFxThread(() -> {
            DownloadTask.Managed managed = managedTask(DownloadTaskState.RUNNING);
            TasksView view = new TasksView(FXCollections.observableArrayList(managed.task()));
            Scene scene = layout(view);
            view.onShow();
            layout(view, scene);
            Timeline timeline = refreshTimeline(view);
            assertEquals(Animation.Status.RUNNING, timeline.getStatus());

            view.onHide();
            assertEquals(Animation.Status.STOPPED, timeline.getStatus());
            assertTrue(managed.control().trySucceed());
            view.onShow();
            layout(view, scene);

            Label status = (Label) view.lookup(".app-mod-source");
            CamlProgressBar progress = (CamlProgressBar) view.lookup(".app-task-progress");
            assertEquals(UiText.tr("tasks.status.completed"), status.getText());
            assertEquals(1, progress.getProgress(), 0.001);
            assertEquals(Animation.Status.STOPPED, timeline.getStatus());
            view.dispose();
            return null;
        });
    }

    private static DownloadTask task() {
        DownloadTelemetry telemetry = new DownloadTelemetry();
        DownloadTask task = new DownloadTask(
                "operation.installLoader", new Object[]{"Fabric", "fabric-test"},
                "fabric-test", telemetry, new DownloadCancellationToken());
        task.attach(() -> true);
        return task;
    }

    private static DownloadTask.Managed managedTask(DownloadTaskState target) {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "operation.installLoader", new Object[]{"Fabric", "state-" + target.name()},
                "state-" + target.name());
        DownloadTelemetry telemetry = managed.task().telemetry();
        if (target != DownloadTaskState.QUEUED) {
            assertTrue(managed.control().tryStart());
        }
        switch (target) {
            case QUEUED -> {
            }
            case RUNNING -> {
                telemetry.onStage(DownloadStage.of("version.downloadFiles"));
                telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
            }
            case CANCELLING -> {
                telemetry.onStage(DownloadStage.of("version.downloadFiles"));
                telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
                assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING,
                        managed.control().requestCancel());
            }
            case SUCCEEDED -> {
                telemetry.onStage(DownloadStage.of("version.downloadFiles"));
                telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
                assertTrue(managed.control().trySucceed());
            }
            case FAILED -> {
                telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
                assertTrue(managed.control().tryFail("boom"));
            }
            case CANCELLED -> {
                telemetry.onStage(DownloadStage.of("version.downloadFiles"));
                telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
                assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING,
                        managed.control().requestCancel());
                assertTrue(managed.control().tryCancelAfterExit());
            }
        }
        return managed;
    }

    private static Scene layout(TasksView view) {
        Scene scene = new Scene(view, 900, 600);
        CamlTheme.install(scene);
        addStylesheet(scene, "/themes/coffee.css");
        addStylesheet(scene, "/styles/app.css");
        return scene;
    }

    private static void layout(TasksView view, Scene scene) {
        view.applyCss();
        view.resize(scene.getWidth(), scene.getHeight());
        view.applyCss();
        view.layout();
    }

    private static Timeline refreshTimeline(TasksView view) {
        try {
            Field field = TasksView.class.getDeclaredField("refreshTimeline");
            field.setAccessible(true);
            return (Timeline) field.get(view);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }
}
