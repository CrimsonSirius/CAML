package org.chs.camlauncher.front.view.download;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.ui.control.CamlButton;
import org.chs.camlauncher.ui.control.CamlComboBox;

import java.util.List;
import java.util.function.Function;

/**
 * 下载设置页共用的静态 UI 构建与选择器工具。
 */
final class DownloadSetupUi {
    private DownloadSetupUi() {
    }

    static <T> T findByLabel(List<T> items, String value, Function<T, String> label) {
        return items.stream()
                .filter(item -> label.apply(item).equals(value))
                .findFirst()
                .orElse(null);
    }

    static void clearSelection(CamlComboBox<?> selector, String prompt) {
        selector.getSelectionModel().clearSelection();
        selector.setValue(null);

        String targetPrompt = prompt;
        String currentPrompt = selector.getPromptText();
        if (selector.getItems().isEmpty() && currentPrompt != null && !currentPrompt.isBlank()) {
            targetPrompt = currentPrompt;
        }
        // JavaFX 在 promptText 未变化时不会刷新按钮单元格；先清空再设置可强制恢复占位文字。
        selector.setPromptText(null);
        selector.setPromptText(targetPrompt);
        selector.refreshDisplay();
    }

    static void resetSelector(CamlComboBox<?> selector, String prompt) {
        selector.getSelectionModel().clearSelection();
        selector.setValue(null);
        selector.getItems().clear();
        selector.setPromptText(prompt);
        selector.refreshDisplay();
    }

    static HBox optionBar(String title, Node control) {
        return optionBar(title, control, null);
    }

    static <T> HBox selectorBar(String title, CamlComboBox<T> selector, Runnable onClear) {
        CamlButton clear = CamlButton.outlined(UiText.tr("common.clear"));
        clear.getStyleClass().add("app-download-option-clear");
        if (selector.getId() != null) {
            clear.setId(selector.getId() + "-clear");
        }
        clear.setOnAction(event -> onClear.run());
        clear.disableProperty().bind(selector.valueProperty().isNull());
        return optionBar(title, selector, clear);
    }

    private static HBox optionBar(String title, Node control, Node action) {
        Label titleLabel = new Label(title);
        titleLabel.getStyleClass().add("app-download-option-title");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox bar = action == null
                ? new HBox(titleLabel, spacer, control)
                : new HBox(titleLabel, spacer, control, action);

        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setMaxWidth(Double.MAX_VALUE);
        bar.getStyleClass().add("app-download-option-bar");
        return bar;
    }

    static ScrollPane createOptionsScroll(VBox options) {
        ScrollPane scroll = new ScrollPane(options);
        scroll.getStyleClass().add("app-download-setup-options-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scroll.setMinHeight(0);
        scroll.setMaxHeight(Double.MAX_VALUE);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        return scroll;
    }

    static Label valueLabel(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("app-download-option-value");
        label.setWrapText(true);
        return label;
    }
}
