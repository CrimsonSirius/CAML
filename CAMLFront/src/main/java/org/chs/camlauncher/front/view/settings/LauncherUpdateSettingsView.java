package org.chs.camlauncher.front.view.settings;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.backend.update.UpdateCheckResult;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.ui.control.CamlButton;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * 设置页中的“启动器”：更新检查与官网入口。
 */
public final class LauncherUpdateSettingsView extends VBox {
    private final Label updateStatus = new Label();
    private boolean checking;

    public LauncherUpdateSettingsView(Runnable openWebsiteAction,
                                      UpdateCheckAction checkForUpdatesAction) {
        Objects.requireNonNull(openWebsiteAction, "openWebsiteAction");
        Objects.requireNonNull(checkForUpdatesAction, "checkForUpdatesAction");
        Label heading = new Label(UiText.tr("settings.launcher.update.title"));
        heading.getStyleClass().add("app-settings-group-title");

        CamlButton checkButton = CamlButton.filled(
                UiText.tr("settings.launcher.update.check"));
        CamlButton openWebsite = CamlButton.outlined(
                UiText.tr("settings.launcher.update.website"));
        updateStatus.getStyleClass().addAll(
                "caml-body-small", "app-launcher-update-status", "field-hint");
        updateStatus.setVisible(false);
        updateStatus.setManaged(false);

        checkButton.setOnAction(event -> runUpdateCheck(checkButton, checkForUpdatesAction));
        openWebsite.setOnAction(event -> openWebsiteAction.run());
        HBox actions = new HBox(checkButton, openWebsite, updateStatus);
        actions.getStyleClass().add("app-settings-row");
        actions.setAlignment(Pos.CENTER_LEFT);

        VBox group = new VBox(heading, actions);
        group.getStyleClass().add("app-settings-group");
        group.setMaxWidth(Double.MAX_VALUE);

        setMinWidth(0);
        setMaxWidth(Double.MAX_VALUE);
        getStyleClass().add("app-settings-content");
        getChildren().add(group);
    }

    private void runUpdateCheck(CamlButton button, UpdateCheckAction action) {
        if (checking) {
            return;
        }
        checking = true;
        button.setDisable(true);
        setStatus(UiText.tr("settings.launcher.update.checking"), "field-hint");
        try {
            action.check(
                    result -> {
                        checking = false;
                        button.setDisable(false);
                        boolean available = result.status() == UpdateCheckResult.Status.UPDATE_AVAILABLE;
                        setStatus(UiText.tr(available
                                        ? "settings.launcher.update.available"
                                        : "settings.launcher.update.latest"),
                                available ? "app-launcher-update-available" : "field-hint");
                    },
                    error -> {
                        checking = false;
                        button.setDisable(false);
                        setStatus(UiText.tr("settings.launcher.update.failed"), "field-hint-error");
                    });
        } catch (RuntimeException e) {
            checking = false;
            button.setDisable(false);
            setStatus(UiText.tr("settings.launcher.update.failed"), "field-hint-error");
        }
    }

    private void setStatus(String text, String styleClass) {
        updateStatus.setText(text);
        updateStatus.setVisible(true);
        updateStatus.setManaged(true);
        updateStatus.getStyleClass().removeAll(
                "field-hint", "field-hint-error", "app-launcher-update-available");
        updateStatus.getStyleClass().add(styleClass);
    }

    @FunctionalInterface
    public interface UpdateCheckAction {
        void check(Consumer<UpdateCheckResult> onChecked, Consumer<String> onError);
    }
}
