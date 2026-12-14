package org.chs.camlauncher.front.view;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.text.ErrorText;
import org.chs.camlauncher.front.view.common.OverlayOwner;
import org.chs.camlauncher.front.view.common.OverlayService;
import org.chs.camlauncher.front.viewmodel.home.HomeViewModel;
import org.chs.camlauncher.front.viewmodel.InstallerApprovalRequest;
import org.chs.camlauncher.front.viewmodel.MainViewModel;
import org.chs.camlauncher.ui.control.CamlButton;

import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 应用壳层遮罩中的跨页面对话框。
 *
 * <p>只负责把 {@link MainViewModel} 的通知投影成 JavaFX 内容，再交给
 * {@link MainView} 的遮罩宿主显示。</p>
 */
final class MainOverlayDialogs {
    private final MainViewModel viewModel;
    private final OverlayService overlays;

    MainOverlayDialogs(MainViewModel viewModel, OverlayService overlays) {
        this.viewModel = Objects.requireNonNull(viewModel, "viewModel");
        this.overlays = Objects.requireNonNull(overlays, "overlays");
    }

    void showGameExit(HomeViewModel.GameExitNotice notice) {
        HomeViewModel homeController = viewModel.homeViewModel();

        Label title = new Label(UiText.tr("crash.exit.title"));
        title.getStyleClass().add("app-launch-warning-title");

        Label instance = new Label(UiText.tr("crash.exit.instance", notice.instanceId())
                + " · " + notice.sessionId());
        instance.getStyleClass().addAll("caml-body-small", "caml-on-surface-muted");

        Label message = new Label(notice.message());
        message.getStyleClass().addAll("caml-body-large", "caml-on-surface");
        message.setWrapText(true);

        Label analysisTitle = new Label(UiText.tr("crash.exit.analysisTitle"));
        analysisTitle.getStyleClass().add("caml-title-small");

        String findingsText = notice.exit().crashAnalysis().findings().stream()
                .map(finding -> ErrorText.translateCode(finding.code(), finding.args().toArray()))
                .collect(Collectors.joining("\n"));
        Label findings = new Label(findingsText.isBlank()
                ? UiText.tr("crash.exit.noFindings")
                : findingsText);
        findings.getStyleClass().addAll("caml-body-medium", "caml-on-surface");
        findings.setWrapText(true);

        Label status = new Label();
        status.getStyleClass().addAll("caml-body-small", "field-hint-error");
        status.setWrapText(true);

        CamlButton openGameLogs = CamlButton.filled(UiText.tr("crash.exit.openLogs"));
        openGameLogs.setOnAction(event -> {
            openGameLogs.setDisable(true);
            status.setText("");
            homeController.openGameDataLogsFolder(
                    notice.gameDataDirectory(),
                    () -> openGameLogs.setDisable(false), failure -> {
                        openGameLogs.setDisable(false);
                        status.setText(UiText.tr("crash.exit.openLogsFailed", failure));
                    });
        });

        CamlButton openCrashReports = CamlButton.outlined(
                UiText.tr("crash.exit.openCrashReports"));
        openCrashReports.setOnAction(event -> {
            openCrashReports.setDisable(true);
            status.setText("");
            homeController.openGameDataCrashReportsFolder(
                    notice.gameDataDirectory(),
                    () -> openCrashReports.setDisable(false), failure -> {
                        openCrashReports.setDisable(false);
                        status.setText(UiText.tr(
                                "crash.exit.openCrashReportsFailed", failure));
                    });
        });

        CamlButton openLauncherLog = CamlButton.outlined(
                UiText.tr("crash.exit.openLauncherLog"));
        openLauncherLog.setOnAction(event -> {
            openLauncherLog.setDisable(true);
            status.setText("");
            homeController.openLauncherLog(() -> openLauncherLog.setDisable(false), failure -> {
                openLauncherLog.setDisable(false);
                status.setText(UiText.tr("crash.exit.openLauncherLogFailed", failure));
            });
        });

        CamlButton close = CamlButton.outlined(UiText.tr("common.close"));
        close.setOnAction(event -> {
            overlays.dismiss(OverlayOwner.GAME_EXIT);
            viewModel.dismissGameExit(notice.sessionId());
        });

        FlowPane actions = new FlowPane();
        actions.setHgap(8);
        actions.setVgap(8);
        actions.setAlignment(Pos.CENTER_RIGHT);
        actions.getStyleClass().add("app-launch-warning-actions");
        actions.getChildren().addAll(openGameLogs, openCrashReports, openLauncherLog, close);

        VBox dialog = new VBox(title, instance, message, analysisTitle, findings, status, actions);
        dialog.getStyleClass().addAll("app-launch-warning-dialog", "app-overlay-blocking");
        dialog.setMaxHeight(Region.USE_PREF_SIZE);
        overlays.show(OverlayOwner.GAME_EXIT, dialog, true);
        Platform.runLater(close::requestFocus);
    }

    void showInstallerApproval(InstallerApprovalRequest request) {
        Label title = new Label(UiText.tr("loader.installer.unverified.title"));
        title.getStyleClass().add("app-launch-warning-title");

        Label message = new Label(UiText.tr("loader.installer.unverified.message",
                request.installer().loaderName(), request.installer().installerUri()));
        message.getStyleClass().addAll("caml-body-large", "caml-on-surface");
        message.setWrapText(true);

        Label source = new Label(request.installer().installerUri().toString());
        source.getStyleClass().addAll("caml-body-small", "caml-on-surface-muted");
        source.setWrapText(true);

        CamlButton stop = CamlButton.outlined(
                UiText.tr("loader.installer.unverified.stop"));
        stop.setOnAction(event -> {
            overlays.dismiss(OverlayOwner.INSTALLER_APPROVAL);
            viewModel.completeInstallerApproval(request, false);
        });
        CamlButton proceed = CamlButton.filled(
                UiText.tr("loader.installer.unverified.continue"));
        proceed.setOnAction(event -> {
            overlays.dismiss(OverlayOwner.INSTALLER_APPROVAL);
            viewModel.completeInstallerApproval(request, true);
        });

        HBox actions = new HBox(stop, proceed);
        actions.setAlignment(Pos.CENTER_RIGHT);
        actions.getStyleClass().add("app-launch-warning-actions");

        VBox content = new VBox(title, message, source, actions);
        content.getStyleClass().addAll("app-launch-warning-dialog", "app-overlay-blocking");
        content.setMaxHeight(Region.USE_PREF_SIZE);
        overlays.show(OverlayOwner.INSTALLER_APPROVAL, content, true);
        Platform.runLater(stop::requestFocus);
    }
}
