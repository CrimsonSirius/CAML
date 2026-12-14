package org.chs.camlauncher.front.view.common;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.ui.control.CamlButton;
import org.chs.camlauncher.ui.control.CamlSelectableText;

/**
 * Java 兼容性警告的统一内容，主页和下载页共用。
 */
public final class JavaWarningContent {
    private JavaWarningContent() {
    }

    public static Node create(String messageText, String adviceText,
                              String dismissKey, String actionKey,
                              Runnable onDismiss, Runnable onAction) {
        Label title = new Label(UiText.tr("launch.warning.java.title"));
        title.getStyleClass().add("app-launch-warning-title");

        Label message = new Label(messageText);
        message.getStyleClass().addAll("caml-body-large", "caml-on-surface");
        message.setWrapText(true);

        VBox content = new VBox(title, message);
        content.getStyleClass().addAll("app-launch-warning-dialog", "app-overlay-blocking");
        if (adviceText != null && !adviceText.isBlank()) {
            CamlSelectableText advice = new CamlSelectableText(adviceText);
            advice.setMaxWidth(Double.MAX_VALUE);
            advice.getStyleClass().add("app-launch-warning-commands");
            content.getChildren().add(advice);
        }

        CamlButton dismiss = CamlButton.outlined(UiText.tr(dismissKey));
        dismiss.setOnAction(event -> onDismiss.run());
        CamlButton action = CamlButton.filled(UiText.tr(actionKey));
        action.setOnAction(event -> onAction.run());
        HBox actions = new HBox(dismiss, action);
        actions.setAlignment(Pos.CENTER_RIGHT);
        actions.getStyleClass().add("app-launch-warning-actions");
        content.getChildren().add(actions);
        content.setMaxHeight(Region.USE_PREF_SIZE);
        return content;
    }
}
