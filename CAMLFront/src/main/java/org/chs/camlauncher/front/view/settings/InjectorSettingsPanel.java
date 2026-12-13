package org.chs.camlauncher.front.view.settings;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Window;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.ViewScope;
import org.chs.camlauncher.front.view.common.ViewSupport;
import org.chs.camlauncher.front.viewmodel.account.AccountViewModel;
import org.chs.camlauncher.ui.control.CamlButton;

import java.nio.file.Path;
import java.util.function.BiConsumer;

/**
 * 账号设置页的 authlib-injector 文件选择。
 */
final class InjectorSettingsPanel extends VBox {
    private final AccountViewModel viewModel;
    private final BiConsumer<String, Boolean> onStatus;
    private final ViewScope scope = new ViewScope();
    private final Label injectorLabel = ViewSupport.hintLabel();

    InjectorSettingsPanel(AccountViewModel viewModel, BiConsumer<String, Boolean> onStatus) {
        this.viewModel = viewModel;
        this.onStatus = onStatus;
        setMaxWidth(Double.MAX_VALUE);
        getStyleClass().add("app-settings-group");

        Label heading = new Label(UiText.tr("settings.account.injector.title"));
        heading.getStyleClass().add("app-settings-group-title");

        Label description = new Label(UiText.tr("settings.account.injector.description"));
        description.getStyleClass().addAll("caml-body-medium", "caml-on-surface-muted");
        description.setWrapText(true);

        injectorLabel.setText(UiText.tr("account.injector.builtin"));

        CamlButton browse = CamlButton.outlined(UiText.tr("common.browse"));
        browse.setOnAction(event -> chooseInjector());
        CamlButton reset = CamlButton.outlined(UiText.tr("account.injector.reset"));
        reset.setOnAction(event -> scope.track(
                viewModel.saveInjectorPath(null, scope.live(() -> {
                    injectorLabel.setText(UiText.tr("account.injector.builtin"));
                    showStatus(UiText.tr("account.injector.saved"), false);
                }), scope.live(message -> showStatus(message, true)))));

        HBox actions = new HBox(browse, reset);
        actions.getStyleClass().add("app-settings-row");
        actions.setAlignment(Pos.CENTER_LEFT);

        getChildren().addAll(heading, description, injectorLabel, actions);
        scope.track(viewModel.loadInjectorPath(scope.live(path -> injectorLabel.setText(
                        path == null
                                ? UiText.tr("account.injector.builtin")
                                : UiText.tr("account.injector.custom", path))),
                scope.live(message -> showStatus(message, true))));
    }

    void dispose() {
        scope.close();
    }

    private void chooseInjector() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(UiText.tr("account.injector.chooserTitle"));
        chooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter("JAR", "*.jar"));
        Window window = getScene() == null ? null : getScene().getWindow();
        java.io.File file = chooser.showOpenDialog(window);
        if (file == null) {
            return;
        }
        Path path = file.toPath().toAbsolutePath().normalize();
        scope.track(viewModel.saveInjectorPath(path, scope.live(() -> {
            injectorLabel.setText(UiText.tr("account.injector.custom", path));
            showStatus(UiText.tr("account.injector.saved"), false);
        }), scope.live(message -> showStatus(message, true))));
    }

    private void showStatus(String message, boolean error) {
        onStatus.accept(message, error);
    }
}
