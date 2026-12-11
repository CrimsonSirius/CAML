package org.chs.camlauncher.front.view.settings;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.backend.settings.UpdateCheckMode;
import org.chs.camlauncher.version.update.UpdateCheckResult;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.ui.control.CamlButton;
import org.chs.camlauncher.ui.control.CamlRadioButton;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * 设置页中的“启动器”：更新检查模式、更新检查与官网入口。
 */
public final class LauncherUpdateSettingsView extends VBox {
    private final UpdateCheckAction checkForUpdatesAction;
    private final Runnable openWebsiteAction;
    private final Consumer<UpdateCheckMode> onModeChanged;
    private final Consumer<Node> showOverlay;
    private final Runnable hideOverlay;
    private final Label updateStatus = new Label();
    private final CamlButton checkButton;
    private UpdateCheckMode mode;
    private boolean checking;
    private boolean startupCheckStarted;
    private boolean disposed;

    public LauncherUpdateSettingsView(UpdateCheckMode initialMode,
                                      Consumer<UpdateCheckMode> onModeChanged,
                                      Runnable openWebsiteAction,
                                      UpdateCheckAction checkForUpdatesAction,
                                      Consumer<Node> showOverlay,
                                      Runnable hideOverlay) {
        this.mode = initialMode == null ? UpdateCheckMode.AUTO : initialMode;
        this.onModeChanged = Objects.requireNonNull(onModeChanged, "onModeChanged");
        this.openWebsiteAction = Objects.requireNonNull(openWebsiteAction, "openWebsiteAction");
        this.checkForUpdatesAction = Objects.requireNonNull(
                checkForUpdatesAction, "checkForUpdatesAction");
        this.showOverlay = Objects.requireNonNull(showOverlay, "showOverlay");
        this.hideOverlay = Objects.requireNonNull(hideOverlay, "hideOverlay");

        VBox updateModeGroup = buildUpdateModeGroup();

        Label heading = new Label(UiText.tr("settings.launcher.update.title"));
        heading.getStyleClass().add("app-settings-group-title");

        checkButton = CamlButton.filled(UiText.tr("settings.launcher.update.check"));
        CamlButton openWebsite = CamlButton.outlined(
                UiText.tr("settings.launcher.update.website"));
        updateStatus.getStyleClass().addAll(
                "caml-body-small", "app-launcher-update-status", "field-hint");
        updateStatus.setVisible(false);
        updateStatus.setManaged(false);

        checkButton.setOnAction(event -> runUpdateCheck());
        openWebsite.setOnAction(event -> openWebsiteAction.run());
        HBox actions = new HBox(checkButton, openWebsite, updateStatus);
        actions.getStyleClass().add("app-settings-row");
        actions.setAlignment(Pos.CENTER_LEFT);

        VBox updateGroup = new VBox(heading, actions);
        updateGroup.getStyleClass().add("app-settings-group");
        updateGroup.setMaxWidth(Double.MAX_VALUE);

        setMinWidth(0);
        setMaxWidth(Double.MAX_VALUE);
        getStyleClass().add("app-settings-content");
        getChildren().addAll(updateModeGroup, updateGroup);
    }

    private VBox buildUpdateModeGroup() {
        Label heading = new Label(UiText.tr("settings.launcher.updateMode.title"));
        heading.getStyleClass().add("app-settings-group-title");

        CamlRadioButton automatic = new CamlRadioButton("AUTO");
        CamlRadioButton manual = new CamlRadioButton("MANUAL");
        ToggleGroup group = new ToggleGroup();
        automatic.setToggleGroup(group);
        manual.setToggleGroup(group);
        (mode == UpdateCheckMode.MANUAL ? manual : automatic).setSelected(true);
        group.selectedToggleProperty().addListener((observable, oldValue, selected) -> {
            if (selected == null) {
                return;
            }
            mode = selected == manual ? UpdateCheckMode.MANUAL : UpdateCheckMode.AUTO;
            onModeChanged.accept(mode);
        });

        HBox options = new HBox(automatic, manual);
        options.getStyleClass().add("app-settings-row");
        options.setAlignment(Pos.CENTER_LEFT);

        VBox groupBox = new VBox(heading, options);
        groupBox.getStyleClass().add("app-settings-group");
        groupBox.setMaxWidth(Double.MAX_VALUE);
        return groupBox;
    }

    public void checkForUpdatesOnStartup() {
        if (startupCheckStarted || disposed) {
            return;
        }
        startupCheckStarted = true;
        if (mode == UpdateCheckMode.AUTO) {
            runUpdateCheck();
        }
    }

    private void runUpdateCheck() {
        if (checking || disposed) {
            return;
        }
        checking = true;
        checkButton.setDisable(true);
        setStatus(UiText.tr("settings.launcher.update.checking"), "field-hint");
        try {
            checkForUpdatesAction.check(
                    result -> {
                        if (disposed) {
                            return;
                        }
                        checking = false;
                        checkButton.setDisable(false);
                        clearStatus();
                        // SKIPPED（-Dcaml.version 诊断覆盖）与 UP_TO_DATE 走同一分支：
                        // 不提示更新，也不显示失败。
                        if (result.status() == UpdateCheckResult.Status.UPDATE_AVAILABLE) {
                            showUpdateAvailable(result);
                        }
                    },
                    error -> {
                        if (disposed) {
                            return;
                        }
                        checking = false;
                        checkButton.setDisable(false);
                        setStatus(UiText.tr("settings.launcher.update.failed"), "field-hint-error");
                    });
        } catch (RuntimeException e) {
            if (disposed) {
                return;
            }
            checking = false;
            checkButton.setDisable(false);
            setStatus(UiText.tr("settings.launcher.update.failed"), "field-hint-error");
        }
    }

    private void showUpdateAvailable(UpdateCheckResult result) {
        if (disposed) {
            return;
        }
        Label title = new Label(UiText.tr("settings.launcher.update.availableTitle"));
        title.getStyleClass().add("app-launch-warning-title");

        Label message = new Label(UiText.tr(
                "settings.launcher.update.availableMessage", result.latestVersion()));
        message.getStyleClass().addAll("caml-body-large", "caml-on-surface");
        message.setWrapText(true);

        CamlButton close = CamlButton.outlined(UiText.tr("common.close"));
        close.setOnAction(event -> hideOverlay.run());
        CamlButton update = CamlButton.filled(UiText.tr("settings.launcher.update.updateAction"));
        HBox actions = new HBox(close, update);
        actions.setAlignment(Pos.CENTER_RIGHT);
        actions.getStyleClass().add("app-launch-warning-actions");

        VBox dialog = new VBox(title, message, actions);
        dialog.getStyleClass().add("app-launch-warning-dialog");
        dialog.setMaxHeight(Region.USE_PREF_SIZE);
        showOverlay.accept(dialog);
        Platform.runLater(close::requestFocus);
    }

    private void setStatus(String text, String styleClass) {
        updateStatus.setText(text);
        updateStatus.setVisible(true);
        updateStatus.setManaged(true);
        updateStatus.getStyleClass().removeAll(
                "field-hint", "field-hint-error", "app-launcher-update-available");
        updateStatus.getStyleClass().add(styleClass);
    }

    private void clearStatus() {
        updateStatus.setText("");
        updateStatus.setVisible(false);
        updateStatus.setManaged(false);
    }

    public void dispose() {
        disposed = true;
        checking = false;
    }

    @FunctionalInterface
    public interface UpdateCheckAction {
        void check(Consumer<UpdateCheckResult> onChecked, Consumer<String> onError);
    }
}
