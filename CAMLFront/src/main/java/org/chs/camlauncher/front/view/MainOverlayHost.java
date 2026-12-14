package org.chs.camlauncher.front.view;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.effect.GaussianBlur;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import org.chs.camlauncher.front.view.common.FocusSupport;
import org.chs.camlauncher.front.view.common.OverlayController;
import org.chs.camlauncher.front.view.common.OverlayEntry;

import java.util.Objects;

/**
 * 应用壳层的全局遮罩宿主：负责背景模糊、焦点保存/恢复和遮罩内容替换。
 *
 * <p>{@link MainView} 只决定“显示什么”，遮罩层本身的 JavaFX 结构集中在这里。</p>
 */
final class MainOverlayHost extends StackPane {
    private final OverlayController controller;
    private final StackPane content = new StackPane();
    private final Region scrim = new Region();
    private final GaussianBlur blur = new GaussianBlur(12);
    private final Node blurTarget;
    private final Node focusFallback;
    private Node focusOwner;
    private OverlayEntry currentEntry;

    MainOverlayHost(OverlayController controller, Node blurTarget, Node focusFallback) {
        this.controller = Objects.requireNonNull(controller, "controller");
        this.blurTarget = blurTarget;
        this.focusFallback = focusFallback;

        getStyleClass().add("app-overlay");
        scrim.getStyleClass().add("app-overlay-scrim");
        scrim.setPickOnBounds(true);
        scrim.setOnMouseClicked(event -> {
            if (currentEntry != null && !currentEntry.blocking()) {
                controller.dismissTop();
            }
        });
        addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ESCAPE
                    && currentEntry != null && !currentEntry.blocking()) {
                controller.dismissTop();
                event.consume();
            }
        });
        content.getStyleClass().add("app-overlay-content");
        getChildren().addAll(scrim, content);
        setVisible(false);
        setManaged(false);
        controller.setListener(this::render);
    }

    private void render(OverlayEntry entry) {
        if (entry == null) {
            hideInternal();
            return;
        }
        if (!isVisible() && getScene() != null) {
            focusOwner = getScene().getFocusOwner();
        }
        currentEntry = entry;
        content.getChildren().setAll(entry.content());
        blurTarget.setEffect(blur);
        setVisible(true);
        setManaged(true);
        Platform.runLater(() -> FocusSupport.focusFirst(entry.content(), focusFallback));
    }

    private void hideInternal() {
        boolean wasVisible = isVisible();
        Node restoreFocus = focusOwner;
        focusOwner = null;
        currentEntry = null;
        setVisible(false);
        setManaged(false);
        blurTarget.setEffect(null);
        content.getChildren().clear();
        if (wasVisible) {
            FocusSupport.restoreFocus(restoreFocus, focusFallback);
        }
    }

    void dispose() {
        controller.setListener(null);
        hideInternal();
    }

    static boolean blocksDismissal(Node node) {
        return node.getStyleClass().contains("app-overlay-blocking");
    }
}
