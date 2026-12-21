package org.chs.camlauncher.front.view.download;

import javafx.animation.Animation;
import javafx.animation.Timeline;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadStage;
import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.task.DownloadTelemetry;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.chs.camlauncher.front.view.common.ViewSupport;
import org.chs.camlauncher.ui.control.CamlProgressBar;
import org.chs.camlauncher.ui.theme.CamlTheme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Path;

import static org.chs.camlauncher.front.view.FxTestSupport.addStylesheet;
import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadTaskStateViewTest {
    @TempDir
    Path dataDirectory;

    private UiTextTestScope uiText;

    @BeforeAll
    static void startToolkit() throws Exception {
        FxTestSupport.ensureStarted();
    }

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
    void allSixStatesRenderExpectedProgressPageState() throws Exception {
        onFxThread(() -> {
            for (DownloadTaskState state : DownloadTaskState.values()) {
                DownloadTask.Managed managed = managedTask(state);
                DownloadProgressView view = new DownloadProgressView(managed.task());
                Scene scene = layout(view);
                view.onShow();
                layout(view, scene);

                Label stage = (Label) view.lookup(".app-download-stage-current");
                Label detail = (Label) view.lookup(".app-download-progress-detail");
                Label speed = (Label) view.lookup(".app-download-speed-value");
                Label currentFile = field(view, "currentFileLabel", Label.class);
                Button cancel = (Button) view.lookup(".app-pill-button");
                CamlProgressBar progress = (CamlProgressBar) view.lookup(".caml-progress-bar");
                assertNotNull(stage, state.name());
                assertNotNull(detail, state.name());
                assertNotNull(speed, state.name());
                assertNotNull(cancel, state.name());
                assertNotNull(progress, state.name());

                String expectedStage;
                String expectedDetail;
                String expectedCurrentFile;
                double expectedProgress;
                boolean cancellable;
                Animation.Status expectedTimeline;
                boolean errorStyle;
                boolean successStyle;
                switch (state) {
                    case QUEUED -> {
                        expectedStage = UiText.tr("tasks.status.queued");
                        expectedDetail = UiText.tr("download.progress.queuedHint");
                        expectedCurrentFile = "";
                        expectedProgress = 0;
                        cancellable = true;
                        expectedTimeline = Animation.Status.RUNNING;
                        errorStyle = false;
                        successStyle = false;
                    }
                    case RUNNING -> {
                        expectedStage = UiText.tr("download.stage.version.downloadFiles");
                        expectedDetail = bytesDetail();
                        expectedCurrentFile = UiText.tr("download.progress.currentFileWithBytes",
                                "client.jar", ViewSupport.formatBytes(20),
                                ViewSupport.formatBytes(50));
                        expectedProgress = 0.4;
                        cancellable = true;
                        expectedTimeline = Animation.Status.RUNNING;
                        errorStyle = false;
                        successStyle = false;
                    }
                    case CANCELLING -> {
                        expectedStage = UiText.tr("tasks.status.cancelling");
                        expectedDetail = bytesDetail();
                        expectedCurrentFile = UiText.tr("download.progress.cancellingHint");
                        expectedProgress = 0.4;
                        cancellable = false;
                        expectedTimeline = Animation.Status.RUNNING;
                        errorStyle = false;
                        successStyle = false;
                    }
                    case SUCCEEDED -> {
                        expectedStage = UiText.tr("download.progress.completed");
                        expectedDetail = UiText.tr("download.progress.finishedHint");
                        expectedCurrentFile = "";
                        expectedProgress = 1;
                        cancellable = false;
                        expectedTimeline = Animation.Status.STOPPED;
                        errorStyle = false;
                        successStyle = true;
                    }
                    case FAILED -> {
                        expectedStage = UiText.tr("download.progress.failed", "boom");
                        expectedDetail = UiText.tr("download.progress.failedHint");
                        expectedCurrentFile = "";
                        expectedProgress = 0.4;
                        cancellable = false;
                        expectedTimeline = Animation.Status.STOPPED;
                        errorStyle = true;
                        successStyle = false;
                    }
                    case CANCELLED -> {
                        expectedStage = UiText.tr("download.progress.cancelledHint");
                        expectedDetail = UiText.tr("download.progress.cancelledHint");
                        expectedCurrentFile = "";
                        expectedProgress = 0.4;
                        cancellable = false;
                        expectedTimeline = Animation.Status.STOPPED;
                        errorStyle = false;
                        successStyle = false;
                    }
                    default -> throw new AssertionError(state);
                }

                assertEquals(expectedStage, stage.getText(), state.name());
                assertEquals(expectedDetail, detail.getText(), state.name());
                assertEquals(expectedCurrentFile, currentFile.getText(), state.name());
                assertEquals(expectedProgress, progress.getProgress(), 0.001, state.name());
                assertEquals(cancellable, cancel.isVisible(), state.name());
                assertEquals(cancellable, cancel.isManaged(), state.name());
                assertEquals(errorStyle,
                        stage.getStyleClass().contains("app-download-status-error"), state.name());
                assertEquals(successStyle,
                        stage.getStyleClass().contains("app-download-status-success"), state.name());
                assertEquals(expectedTimeline, timeline(view).getStatus(), state.name());
                if (state == DownloadTaskState.QUEUED) {
                    assertTrue(view.lookupAll(".app-download-stage-active").isEmpty(), state.name());
                }
                if (state == DownloadTaskState.CANCELLED || state == DownloadTaskState.CANCELLING) {
                    assertTrue(view.lookupAll(".app-download-stage-failed").isEmpty(), state.name());
                }
                if (state == DownloadTaskState.RUNNING) {
                    assertFalse(UiText.tr("download.progress.speedValue").equals(speed.getText()),
                            state.name() + " speed " + speed.getText());
                } else {
                    assertEquals(UiText.tr("download.progress.speedValue"), speed.getText(),
                            state.name());
                }
                view.dispose();
            }
            return null;
        });
    }

    @Test
    void queuedTransitionsToRunningAndTerminalStopsPolling() throws Exception {
        onFxThread(() -> {
            DownloadTask.Managed managed = DownloadTask.createManaged(
                    "download.progress.title", new Object[]{"queued-flow"}, "queued-flow");
            DownloadProgressView view = new DownloadProgressView(managed.task());
            Scene scene = layout(view);
            view.onShow();
            layout(view, scene);
            Label stage = (Label) view.lookup(".app-download-stage-current");
            CamlProgressBar progress = (CamlProgressBar) view.lookup(".caml-progress-bar");
            Button cancel = (Button) view.lookup(".app-pill-button");
            Timeline timeline = timeline(view);

            assertEquals(UiText.tr("tasks.status.queued"), stage.getText());
            assertEquals(0, progress.getProgress(), 0.001);
            assertTrue(cancel.isVisible());
            assertTrue(view.lookupAll(".app-download-stage-active").isEmpty());
            assertEquals(Animation.Status.RUNNING, timeline.getStatus());

            assertTrue(managed.control().tryStart());
            view.refreshNow();
            layout(view, scene);
            assertEquals(UiText.tr("download.stage.preparing"), stage.getText());
            assertFalse(view.lookupAll(".app-download-stage-active").isEmpty());
            assertEquals(Animation.Status.RUNNING, timeline.getStatus());

            managed.task().telemetry().onStage(DownloadStage.of("version.downloadFiles"));
            managed.task().telemetry().onSummary(
                    new DownloadListener.DownloadSummary(40, 100, 1, 3));
            view.refreshNow();
            layout(view, scene);
            assertEquals(UiText.tr("download.stage.version.downloadFiles"), stage.getText());
            assertEquals(0.4, progress.getProgress(), 0.001);

            assertTrue(managed.control().trySucceed());
            view.refreshNow();
            layout(view, scene);
            assertEquals(UiText.tr("download.progress.completed"), stage.getText());
            assertEquals(1, progress.getProgress(), 0.001);
            assertFalse(cancel.isVisible());
            assertTrue(view.lookupAll(".app-download-stage-active").isEmpty());
            assertEquals(Animation.Status.STOPPED, timeline.getStatus());
            view.dispose();
            return null;
        });
    }

    @Test
    void cancellingKeepsProgressHidesCancelAndRejectsDuplicateCancel() throws Exception {
        onFxThread(() -> {
            DownloadTask.Managed managed = managedTask(DownloadTaskState.RUNNING);
            DownloadProgressView view = new DownloadProgressView(managed.task());
            Scene scene = layout(view);
            view.onShow();
            layout(view, scene);
            Label stage = (Label) view.lookup(".app-download-stage-current");
            Label detail = (Label) view.lookup(".app-download-progress-detail");
            Label speed = (Label) view.lookup(".app-download-speed-value");
            Label currentFile = field(view, "currentFileLabel", Label.class);
            Button cancel = (Button) view.lookup(".app-pill-button");
            CamlProgressBar progress = (CamlProgressBar) view.lookup(".caml-progress-bar");
            Timeline timeline = timeline(view);
            String previousDetail = detail.getText();
            double previousProgress = progress.getProgress();

            cancel.fire();
            assertEquals(DownloadTaskState.CANCELLING, managed.task().state());
            layout(view, scene);
            assertEquals(UiText.tr("tasks.status.cancelling"), stage.getText());
            assertEquals(UiText.tr("download.progress.cancellingHint"), currentFile.getText());
            assertEquals(UiText.tr("download.progress.speedValue"), speed.getText());
            assertEquals(previousDetail, detail.getText());
            assertEquals(previousProgress, progress.getProgress(), 0.001);
            assertFalse(cancel.isVisible());
            assertFalse(cancel.isManaged());
            assertEquals(Animation.Status.RUNNING, timeline.getStatus());

            assertFalse(managed.task().cancel());
            cancel.fire();
            assertEquals(DownloadTaskState.CANCELLING, managed.task().state());
            assertEquals(UiText.tr("tasks.status.cancelling"), stage.getText());
            assertEquals(Animation.Status.RUNNING, timeline.getStatus());

            assertTrue(managed.control().tryCancelAfterExit());
            view.refreshNow();
            layout(view, scene);
            assertEquals(UiText.tr("download.progress.cancelledHint"), stage.getText());
            assertEquals(UiText.tr("download.progress.cancelledHint"), detail.getText());
            assertEquals("", currentFile.getText());
            assertEquals(previousProgress, progress.getProgress(), 0.001);
            assertFalse(stage.getStyleClass().contains("app-download-status-error"));
            assertFalse(stage.getStyleClass().contains("app-download-status-success"));
            assertTrue(view.lookupAll(".app-download-stage-failed").isEmpty());
            assertFalse(cancel.isVisible());
            assertEquals(Animation.Status.STOPPED, timeline.getStatus());
            view.dispose();
            return null;
        });
    }

    @Test
    void hiddenThenShownProgressPageReadsLatestTerminalState() throws Exception {
        onFxThread(() -> {
            DownloadTask.Managed managed = managedTask(DownloadTaskState.RUNNING);
            DownloadProgressView view = new DownloadProgressView(managed.task());
            Scene scene = layout(view);
            view.onShow();
            layout(view, scene);
            Timeline timeline = timeline(view);
            assertEquals(Animation.Status.RUNNING, timeline.getStatus());

            view.onHide();
            assertEquals(Animation.Status.STOPPED, timeline.getStatus());
            assertTrue(managed.control().trySucceed());
            view.onShow();
            layout(view, scene);

            Label stage = (Label) view.lookup(".app-download-stage-current");
            Button cancel = (Button) view.lookup(".app-pill-button");
            assertEquals(UiText.tr("download.progress.completed"), stage.getText());
            assertFalse(cancel.isVisible());
            assertEquals(Animation.Status.STOPPED, timeline.getStatus());
            view.dispose();
            return null;
        });
    }

    @Test
    void standaloneTelemetryAlwaysHidesCancelAndStopsOnTerminal() throws Exception {
        onFxThread(() -> {
            DownloadTelemetry telemetry = new DownloadTelemetry();
            InstallRequest request = new InstallRequest(
                    "1.20.1", InstanceId.of("standalone-progress"), dataDirectory,
                    new LoaderSpec.Vanilla());
            DownloadProgressView view = new DownloadProgressView(request, telemetry);
            Scene scene = layout(view);
            view.onShow();
            layout(view, scene);
            Button cancel = (Button) view.lookup(".app-pill-button");
            assertNotNull(cancel);
            assertFalse(cancel.isVisible());
            assertFalse(cancel.isManaged());
            Timeline timeline = timeline(view);
            assertEquals(Animation.Status.RUNNING, timeline.getStatus());

            telemetry.markCompleted();
            view.refreshNow();
            layout(view, scene);
            Label stage = (Label) view.lookup(".app-download-stage-current");
            assertEquals(UiText.tr("download.progress.completed"), stage.getText());
            assertFalse(cancel.isVisible());
            assertEquals(Animation.Status.STOPPED, timeline.getStatus());
            view.dispose();
            return null;
        });
    }

    private static DownloadTask.Managed managedTask(DownloadTaskState target) {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"state-" + target.name()},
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
                telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 20, 50));
            }
            case CANCELLING -> {
                telemetry.onStage(DownloadStage.of("version.downloadFiles"));
                telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
                telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 20, 50));
                assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING,
                        managed.control().requestCancel());
            }
            case SUCCEEDED -> {
                telemetry.onStage(DownloadStage.of("version.downloadFiles"));
                telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
                telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 20, 50));
                assertTrue(managed.control().trySucceed());
            }
            case FAILED -> {
                telemetry.onStage(DownloadStage.of("version.downloadFiles"));
                telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
                telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 20, 50));
                assertTrue(managed.control().tryFail("boom"));
            }
            case CANCELLED -> {
                telemetry.onStage(DownloadStage.of("version.downloadFiles"));
                telemetry.onSummary(new DownloadListener.DownloadSummary(40, 100, 1, 3));
                telemetry.onProgress(new DownloadListener.DownloadProgress("client.jar", 20, 50));
                assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING,
                        managed.control().requestCancel());
                assertTrue(managed.control().tryCancelAfterExit());
            }
        }
        return managed;
    }

    private static String bytesDetail() {
        return UiText.tr("download.progress.bytesDetail", 40.0,
                ViewSupport.formatBytes(40), ViewSupport.formatBytes(100), 1, 3);
    }

    private static Scene layout(DownloadProgressView view) {
        VBox root = new VBox(view);
        VBox.setVgrow(view, javafx.scene.layout.Priority.ALWAYS);
        root.setPrefSize(900, 600);
        Scene scene = new Scene(root, 900, 600);
        CamlTheme.install(scene);
        addStylesheet(scene, "/themes/coffee.css");
        addStylesheet(scene, "/styles/app.css");
        root.applyCss();
        root.resize(900, 600);
        root.applyCss();
        root.layout();
        return scene;
    }

    private static void layout(DownloadProgressView view, Scene scene) {
        view.applyCss();
        view.resize(scene.getWidth(), scene.getHeight());
        view.applyCss();
        view.layout();
    }

    private static Timeline timeline(DownloadProgressView view) {
        return field(view, "refreshTimeline", Timeline.class);
    }

    private static <T> T field(Object target, String name, Class<T> type) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return type.cast(field.get(target));
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }
}
