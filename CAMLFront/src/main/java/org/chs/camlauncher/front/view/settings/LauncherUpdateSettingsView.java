package org.chs.camlauncher.front.view.settings;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.ui.control.CamlButton;

import java.util.Objects;

/**
 * 设置页中的“启动器”：更新检查与官网入口。
 */
public final class LauncherUpdateSettingsView extends VBox {

    public LauncherUpdateSettingsView(Runnable openWebsiteAction) {
        Objects.requireNonNull(openWebsiteAction, "openWebsiteAction");
        Label heading = new Label(UiText.tr("settings.launcher.update.title"));
        heading.getStyleClass().add("app-settings-group-title");

        CamlButton checkForUpdates = CamlButton.filled(
                UiText.tr("settings.launcher.update.check"));
        CamlButton openWebsite = CamlButton.outlined(
                UiText.tr("settings.launcher.update.website"));
        openWebsite.setOnAction(event -> openWebsiteAction.run());
        HBox actions = new HBox(checkForUpdates, openWebsite);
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
}
