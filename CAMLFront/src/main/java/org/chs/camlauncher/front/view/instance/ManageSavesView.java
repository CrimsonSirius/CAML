package org.chs.camlauncher.front.view.instance;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.backend.instance.content.InstanceDetails;
import org.chs.camlauncher.backend.instance.content.InstanceSave;
import org.chs.camlauncher.front.viewmodel.home.HomeViewModel;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.PageLifecycle;
import org.chs.camlauncher.front.view.common.ViewSupport;
import org.chs.camlauncher.ui.control.CamlButton;
import org.chs.camlauncher.ui.control.CamlIcon;

import java.nio.file.Path;

/**
 * 实例存档管理页：只读展示 saves 目录中的全部存档。
 */
public final class ManageSavesView extends VBox implements PageLifecycle {
    private final HomeViewModel controller;
    private final Path gameDirectory;
    private final String instanceId;
    private final Label instanceLabel = new Label();
    private final Label pathLabel = new Label();
    private final Label statusLabel = ViewSupport.hintLabel();
    private final VBox saveList = new VBox();
    private final ScrollPane scroll = new ScrollPane(saveList);
    private final CamlButton openFolderButton =
            CamlButton.outlined(UiText.tr("instances.manage.openSavesFolder"));
    private AsyncTaskHandle<?> inspectTask;
    private int lastCount;
    private boolean disposed;

    public ManageSavesView(HomeViewModel controller, Path gameDirectory, String instanceId) {
        this.controller = controller;
        this.gameDirectory = gameDirectory;
        this.instanceId = instanceId;

        getStyleClass().add("app-instance-picker");
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);

        Label title = new Label(UiText.tr("instances.manage.saves.title"));
        title.getStyleClass().add("caml-headline-small");

        instanceLabel.getStyleClass().addAll("caml-body-medium", "caml-on-surface-muted");
        pathLabel.getStyleClass().addAll("caml-body-small", "caml-on-surface-muted");
        pathLabel.setWrapText(true);

        VBox titles = new VBox(title, instanceLabel, pathLabel);
        titles.getStyleClass().add("app-instance-picker-titles");
        HBox header = new HBox(titles);
        header.getStyleClass().add("app-instance-picker-header");
        header.setAlignment(Pos.CENTER_LEFT);

        openFolderButton.setDisable(true);
        openFolderButton.setOnAction(event -> openFolder());
        HBox toolbar = new HBox(openFolderButton);
        toolbar.getStyleClass().add("app-instance-manage-toolbar");
        toolbar.setAlignment(Pos.CENTER_LEFT);

        saveList.getStyleClass().add("app-instance-save-list");
        saveList.setMaxWidth(Double.MAX_VALUE);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scroll.getStyleClass().add("app-instance-scroll");
        VBox.setVgrow(scroll, Priority.ALWAYS);

        getChildren().addAll(header, statusLabel, toolbar, scroll);
        loadInstance();
    }

    private void loadInstance() {
        if (gameDirectory == null) {
            setStatus(UiText.tr("instances.manage.noGameDirectory"), true);
            return;
        }
        if (instanceId == null || instanceId.isBlank()) {
            setStatus(UiText.tr("instances.manage.noInstance"), true);
            return;
        }

        instanceLabel.setText(UiText.tr("instances.manage.instance", instanceId));
        setContentVisible(true);
        setStatus(UiText.tr("instances.manage.saves.scanning"), false);
        inspectTask = controller.inspectInstance(gameDirectory, instanceId,
                this::applyDetails,
                message -> {
                    if (!disposed) {
                        setStatus(UiText.tr(
                                "instances.manage.saves.scanFailed", message), true);
                    }
                });
    }

    private void applyDetails(InstanceDetails details) {
        if (disposed) {
            return;
        }
        instanceLabel.setText(UiText.tr("instances.manage.instance", details.instanceId()));
        pathLabel.setText(UiText.tr("instances.manage.folder", details.gameDataDirectory()));
        openFolderButton.setDisable(false);

        saveList.getChildren().clear();
        lastCount = details.saveCount();
        if (details.saves().isEmpty()) {
            setContentVisible(false);
            return;
        }
        setContentVisible(true);
        for (InstanceSave save : details.saves()) {
            Label name = new Label(save.displayName());
            name.getStyleClass().add("caml-body-medium");
            name.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(name, Priority.ALWAYS);

            Label folder = new Label(save.folderName());
            folder.getStyleClass().add("app-instance-save-folder");
            folder.setMinWidth(Region.USE_PREF_SIZE);

            HBox row = new HBox(new CamlIcon(CamlIcon.Glyph.FOLDER, 18), name, folder);
            row.getStyleClass().add("app-instance-save-row");
            row.setAlignment(Pos.CENTER_LEFT);
            saveList.getChildren().add(row);
        }
        setStatus(UiText.tr("instances.manage.saves.count", lastCount), false);
    }

    private void openFolder() {
        openFolderButton.setDisable(true);
        if (lastCount > 0) {
            setStatus(UiText.tr("instances.manage.openContentFolder.opening"), false);
        }
        controller.openInstanceContentFolder(gameDirectory, instanceId, "saves",
                () -> {
                    if (!disposed) {
                        openFolderButton.setDisable(false);
                        if (lastCount > 0) {
                            setStatus(UiText.tr(
                                    "instances.manage.saves.count", lastCount), false);
                        }
                    }
                },
                message -> {
                    if (!disposed) {
                        openFolderButton.setDisable(false);
                        setStatus(UiText.tr(
                                "instances.manage.openContentFolder.failed", message), true);
                    }
                });
    }

    private void setStatus(String text, boolean error) {
        statusLabel.setText(text);
        statusLabel.setVisible(true);
        statusLabel.setManaged(true);
        statusLabel.getStyleClass().remove("field-hint-error");
        if (error) {
            statusLabel.getStyleClass().add("field-hint-error");
        }
    }

    private void setContentVisible(boolean visible) {
        statusLabel.setVisible(visible);
        statusLabel.setManaged(visible);
        scroll.setVisible(visible);
        scroll.setManaged(visible);
    }

    @Override
    public void dispose() {
        disposed = true;
        if (inspectTask != null) {
            inspectTask.cancel();
            inspectTask = null;
        }
    }
}
