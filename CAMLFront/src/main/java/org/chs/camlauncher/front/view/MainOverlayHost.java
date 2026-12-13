package org.chs.camlauncher.front.view;

import javafx.scene.Node;
import javafx.scene.effect.GaussianBlur;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import org.chs.camlauncher.front.view.common.FocusSupport;

/**
 * 应用壳层的全局遮罩宿主：负责背景模糊、焦点保存/恢复和遮罩内容替换。
 *
 * <p>{@link MainView} 只决定“显示什么”，遮罩层本身的 JavaFX 结构集中在这里。</p>
 */
final class MainOverlayHost extends StackPane {
    private final StackPane content = new StackPane();
    private final Region scrim = new Region();
    private final GaussianBlur blur = new GaussianBlur(12);
    private final Node blurTarget;
    private final Node focusFallback;
    private Node focusOwner;

    MainOverlayHost(Node blurTarget, Node focusFallback) {
        this.blurTarget = blurTarget;
        this.focusFallback = focusFallback;

        getStyleClass().add("app-overlay");
        scrim.getStyleClass().add("app-overlay-scrim");
        scrim.setPickOnBounds(true);
        scrim.setOnMouseClicked(event -> {
            if (!hasBlockingContent()) {
                hide();
            }
        });
        content.getStyleClass().add("app-overlay-content");
        getChildren().addAll(scrim, content);
        setVisible(false);
        setManaged(false);
    }

    void show(Node node) {
        if (!isVisible() && getScene() != null) {
            focusOwner = getScene().getFocusOwner();
        }
        content.getChildren().setAll(node);
        blurTarget.setEffect(blur);
        setVisible(true);
        setManaged(true);
    }

    void hide() {
        boolean wasVisible = isVisible();
        Node restoreFocus = focusOwner;
        focusOwner = null;
        setVisible(false);
        setManaged(false);
        blurTarget.setEffect(null);
        content.getChildren().clear();
        if (wasVisible) {
            FocusSupport.restoreFocus(restoreFocus, focusFallback);
        }
    }

    static boolean blocksDismissal(Node node) {
        return node.getStyleClass().contains("app-overlay-blocking");
    }

    private boolean hasBlockingContent() {
        return content.getChildren().stream().anyMatch(MainOverlayHost::blocksDismissal);
    }
}
