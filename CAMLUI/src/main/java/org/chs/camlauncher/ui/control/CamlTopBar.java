package org.chs.camlauncher.ui.control;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.Objects;

/**
 * CAML 顶部栏。
 */
public final class CamlTopBar extends HBox {
    private final HBox actions = new HBox();
    private final HBox navigation = new HBox();

    public CamlTopBar(String title) {
        this(title, null);
    }

    public CamlTopBar(String title, String subtitle) {
        this(createTitles(title, subtitle));
    }

    public CamlTopBar(Node leading) {
        getStyleClass().add("caml-top-bar");
        setAlignment(Pos.CENTER_LEFT);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        actions.getStyleClass().add("caml-top-bar-actions");
        navigation.getStyleClass().add("caml-top-bar-navigation");
        actions.setAlignment(Pos.CENTER_RIGHT);
        navigation.setAlignment(Pos.CENTER_LEFT);
        getChildren().addAll(Objects.requireNonNull(leading, "leading"),
                navigation, spacer, actions);
    }

    private static VBox createTitles(String title, String subtitle) {
        Label titleLabel = new Label(title);
        titleLabel.getStyleClass().add("caml-title-large");

        VBox titles = new VBox(titleLabel);
        titles.getStyleClass().add("caml-top-bar-titles");
        if (subtitle != null && !subtitle.isBlank()) {
            Label subtitleLabel = new Label(subtitle);
            subtitleLabel.getStyleClass().addAll("caml-body-small", "caml-on-surface-muted");
            titles.getChildren().add(subtitleLabel);
        }
        return titles;
    }

    public void addAction(Node action) {
        actions.getChildren().add(action);
    }

    public void addNavigation(Node navigationNode) {
        navigation.getChildren().add(navigationNode);
    }
}
