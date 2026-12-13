package org.chs.camlauncher.front.view.instance;

import javafx.beans.binding.Bindings;
import javafx.geometry.Pos;
import javafx.scene.AccessibleRole;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.backend.instance.layout.GameDirectoryInfo;
import org.chs.camlauncher.front.viewmodel.instance.InstancesViewModel;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.PageLifecycle;
import org.chs.camlauncher.ui.control.CamlIcon;

import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * 实例页右侧：列出当前游戏位置中的全部实例。
 */
public final class InstanceListView extends VBox implements PageLifecycle {
    private final InstancesViewModel viewModel;
    private final Path gameDirectory;
    private final Label statusLabel = new Label();
    private final ListView<String> instanceList;
    private AsyncTaskHandle<GameDirectoryInfo> scanTask;
    private boolean disposed;

    public InstanceListView(InstancesViewModel viewModel, Path gameDirectory,
                            Consumer<String> onInstanceSelected) {
        this.viewModel = viewModel;
        this.gameDirectory = gameDirectory;
        getStyleClass().addAll("app-download-content", "app-download-list-page");
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);

        statusLabel.getStyleClass().addAll("caml-body-small", "field-hint");
        statusLabel.setWrapText(true);

        instanceList = createInstanceList(onInstanceSelected);
        instanceList.getStyleClass().add("app-download-version-list");
        VBox.setVgrow(instanceList, Priority.ALWAYS);

        getChildren().addAll(statusLabel, instanceList);
        reload();
    }

    private static ListView<String> createInstanceList(Consumer<String> onInstanceSelected) {
        ListView<String> list = new ListView<>();
        list.setAccessibleRole(AccessibleRole.LIST_VIEW);
        list.setCellFactory(view -> new InstanceCell(onInstanceSelected));
        list.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER || event.getCode() == KeyCode.SPACE) {
                String selected = list.getSelectionModel().getSelectedItem();
                if (selected != null) {
                    onInstanceSelected.accept(selected);
                    event.consume();
                }
            }
        });
        list.focusedProperty().addListener((observable, oldValue, focused) -> {
            if (focused && list.getSelectionModel().getSelectedIndex() < 0
                    && !list.getItems().isEmpty()) {
                list.getSelectionModel().selectFirst();
            }
        });
        return list;
    }

    public void reload() {
        if (disposed) {
            return;
        }
        if (scanTask != null) {
            scanTask.cancel();
            scanTask = null;
        }
        instanceList.getItems().clear();
        statusLabel.getStyleClass().removeAll("field-hint", "field-hint-error", "app-empty-state");
        statusLabel.getStyleClass().add("field-hint");
        if (gameDirectory == null) {
            statusLabel.setText(UiText.tr("instances.picker.noGameDirectoryHint"));
            return;
        }
        statusLabel.setText(UiText.tr("instances.picker.scanning"));
        scanTask = viewModel.inspectGameDirectory(gameDirectory,
                this::showInstances, this::showError);
    }

    private void showInstances(GameDirectoryInfo info) {
        if (disposed) {
            return;
        }
        scanTask = null;
        statusLabel.getStyleClass().removeAll("field-hint-error", "app-empty-state");
        statusLabel.getStyleClass().add("field-hint");
        if (!info.directoryExists()) {
            instanceList.getItems().clear();
            statusLabel.setText(UiText.tr("instances.picker.missing", info.directory()));
            statusLabel.getStyleClass().remove("field-hint");
            statusLabel.getStyleClass().add("field-hint-error");
            return;
        }
        if (!info.hasInstalledVersions()) {
            instanceList.getItems().clear();
            statusLabel.setText(UiText.tr("instances.picker.empty"));
            statusLabel.getStyleClass().remove("field-hint");
            statusLabel.getStyleClass().add("app-empty-state");
            return;
        }
        instanceList.getItems().setAll(info.installedVersions());
        instanceList.scrollTo(0);
        statusLabel.setText(UiText.tr("instances.picker.count", info.installedVersions().size()));
    }

    private void showError(String message) {
        if (disposed) {
            return;
        }
        scanTask = null;
        instanceList.getItems().clear();
        statusLabel.setText(UiText.tr("instances.picker.scanFailed", message));
        statusLabel.getStyleClass().removeAll("field-hint", "app-empty-state");
        statusLabel.getStyleClass().add("field-hint-error");
    }

    @Override
    public void dispose() {
        disposed = true;
        if (scanTask != null) {
            scanTask.cancel();
            scanTask = null;
        }
        instanceList.getItems().clear();
    }

    private static final class InstanceCell extends ListCell<String> {
        private final Consumer<String> onInstanceSelected;
        private final HBox row;
        private final Label idLabel = new Label();

        private InstanceCell(Consumer<String> onInstanceSelected) {
            this.onInstanceSelected = onInstanceSelected;
            getStyleClass().add("app-download-version-cell");
            setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            setAccessibleRole(AccessibleRole.LIST_ITEM);

            idLabel.getStyleClass().add("app-download-version-id");
            Region spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);
            row = new HBox(new CamlIcon(CamlIcon.Glyph.GRID, 18), idLabel, spacer);
            row.setAlignment(Pos.CENTER_LEFT);
            row.getStyleClass().addAll("app-instance-item", "app-download-version-item");
            row.setMaxWidth(Double.MAX_VALUE);
            row.prefWidthProperty().bind(Bindings.createDoubleBinding(
                    () -> Math.max(0, getWidth() - getPadding().getLeft() - getPadding().getRight()),
                    widthProperty(), paddingProperty()));
            setGraphic(row);

            setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY && !isEmpty()) {
                    getListView().getSelectionModel().select(getIndex());
                    onInstanceSelected.accept(getItem());
                    event.consume();
                }
            });
        }

        @Override
        protected void updateItem(String instanceId, boolean empty) {
            super.updateItem(instanceId, empty);
            if (empty || instanceId == null) {
                setGraphic(null);
                setAccessibleText(null);
                return;
            }
            idLabel.setText(instanceId);
            setGraphic(row);
            setAccessibleText(instanceId);
        }
    }
}
