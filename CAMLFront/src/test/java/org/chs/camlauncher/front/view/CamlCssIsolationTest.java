package org.chs.camlauncher.front.view;

import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import org.chs.camlauncher.ui.theme.CamlTheme;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CamlCssIsolationTest {
    @BeforeAll
    static void startToolkit() throws Exception {
        FxTestSupport.ensureStarted();
    }

    @Test
    void camlStylesDoNotLeakOutsideCamlRoot() throws Exception {
        boolean[] transparent = onFxThread(() -> {
            ScrollPane camlScroll = new ScrollPane(new Label("CAML"));
            VBox camlRoot = new VBox(camlScroll);
            camlRoot.getStyleClass().add("caml-root");

            ScrollPane hostScroll = new ScrollPane(new Label("Host"));

            VBox root = new VBox(camlRoot, hostScroll);
            Scene scene = new Scene(root, 400, 300);
            scene.getStylesheets().add(CamlTheme.baseStylesheet());
            root.applyCss();
            root.resize(400, 300);
            root.applyCss();
            root.layout();

            return new boolean[]{
                    isTransparent(camlScroll),
                    isTransparent(hostScroll)
            };
        });

        assertTrue(transparent[0], "CAML 根节点内的滚动面板应使用 CAML 样式");
        assertFalse(transparent[1], "CAML 根节点外的滚动面板不应被 caml.css 修改");
    }

    private static boolean isTransparent(Region region) {
        return region.getBackground() == null
                || region.getBackground().getFills().isEmpty()
                || region.getBackground().getFills().stream()
                .allMatch(fill -> !(fill.getFill() instanceof Color color)
                        || color.getOpacity() == 0);
    }
}
