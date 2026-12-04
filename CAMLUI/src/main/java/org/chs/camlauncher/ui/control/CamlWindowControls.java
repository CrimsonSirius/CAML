package org.chs.camlauncher.ui.control;

import javafx.geometry.Pos;
import javafx.scene.AccessibleRole;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.HeaderBar;
import javafx.scene.layout.HeaderButtonType;
import javafx.stage.Stage;

import java.util.Objects;

/**
 * CAML 自绘窗口按钮：最小化、最大化/还原和关闭。
 */
@SuppressWarnings("deprecation")
public final class CamlWindowControls extends HBox {
    private final CamlWindowButton maximizeButton;
    private final String maximizeText;
    private final String restoreText;

    public CamlWindowControls(Stage stage, String minimizeText, String maximizeText,
                              String restoreText, String closeText) {
        Objects.requireNonNull(stage, "stage");
        this.maximizeText = Objects.requireNonNull(maximizeText, "maximizeText");
        this.restoreText = Objects.requireNonNull(restoreText, "restoreText");

        getStyleClass().add("caml-window-controls");
        setAlignment(Pos.CENTER_RIGHT);
        setAccessibleRole(AccessibleRole.TOOL_BAR);

        CamlWindowButton minimizeButton = new CamlWindowButton(
                CamlIcon.Glyph.MINIMIZE, minimizeText);
        maximizeButton = new CamlWindowButton(CamlIcon.Glyph.MAXIMIZE, maximizeText);
        CamlWindowButton closeButton = new CamlWindowButton(
                CamlIcon.Glyph.CLOSE, closeText);
        closeButton.getStyleClass().add("caml-window-button-close");

        HeaderBar.setButtonType(minimizeButton, HeaderButtonType.ICONIFY);
        HeaderBar.setButtonType(maximizeButton, HeaderButtonType.MAXIMIZE);
        HeaderBar.setButtonType(closeButton, HeaderButtonType.CLOSE);

        stage.maximizedProperty().addListener((observable, oldValue, maximized) ->
                updateMaximize(maximized));
        updateMaximize(stage.isMaximized());
        getChildren().setAll(minimizeButton, maximizeButton, closeButton);
    }

    private void updateMaximize(boolean maximized) {
        maximizeButton.setGlyph(maximized ? CamlIcon.Glyph.RESTORE : CamlIcon.Glyph.MAXIMIZE);
        maximizeButton.setLabel(maximized ? restoreText : maximizeText);
    }

    private static final class CamlWindowButton extends Button {
        private final Tooltip tooltip = new Tooltip();

        private CamlWindowButton(CamlIcon.Glyph glyph, String text) {
            getStyleClass().add("caml-window-button");
            setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            setGraphic(new CamlIcon(glyph, 16));
            setFocusTraversable(false);
            setTooltip(tooltip);
            setLabel(text);
        }

        private void setGlyph(CamlIcon.Glyph glyph) {
            setGraphic(new CamlIcon(glyph, 16));
        }

        private void setLabel(String text) {
            setAccessibleText(text);
            tooltip.setText(text);
        }
    }
}
