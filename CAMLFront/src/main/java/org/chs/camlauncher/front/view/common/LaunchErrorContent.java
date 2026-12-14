package org.chs.camlauncher.front.view.common;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.ui.control.CamlButton;

/**
 * 启动失败提示的统一内容。
 */
public final class LaunchErrorContent {
    private LaunchErrorContent() {
    }

    public static Node create(String message, Runnable onRetry, Runnable onClose) {
        Label title = new Label(UiText.tr("home.launchFailedTitle"));
        title.getStyleClass().add("app-launch-warning-title");
        Label detail = new Label(message);
        detail.getStyleClass().addAll("caml-body-large", "caml-on-surface");
        detail.setWrapText(true);

        CamlButton retry = CamlButton.filled(UiText.tr("common.retry"));
        retry.setOnAction(event -> onRetry.run());
        CamlButton close = CamlButton.outlined(UiText.tr("common.close"));
        close.setOnAction(event -> onClose.run());
        HBox actions = new HBox(retry, close);
        actions.setAlignment(Pos.CENTER_RIGHT);
        actions.getStyleClass().add("app-launch-warning-actions");

        VBox content = new VBox(title, detail, actions);
        content.getStyleClass().addAll("app-launch-warning-dialog", "app-overlay-blocking");
        content.setMaxHeight(Region.USE_PREF_SIZE);
        return content;
    }
}
