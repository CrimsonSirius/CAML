package org.chs.camlauncher.front.view;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.backend.instance.InstanceDetails;
import org.chs.camlauncher.front.controller.HomeController;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.ui.control.CamlButton;
import org.chs.camlauncher.ui.control.CamlCard;

import java.nio.file.Path;

/** 单个实例的总览页：显示基本信息并进入现有内容管理页。 */
final class InstanceDetailView extends VBox implements PageLifecycle {
    private final HomeController homeController;
    private final LaunchSettings launchSettings;
    private final Path gameDirectory;
    private final String instanceId;
    private final Runnable onManageMods;
    private final Runnable onManageResourcePacks;
    private final Runnable onManageAccounts;
    private final Label pathLabel = new Label();
    private final Label statusLabel = ViewSupport.hintLabel();
    private final Label modCountLabel = new Label();
    private final Label resourcePackCountLabel = new Label();
    private final CamlButton setCurrentButton =
            CamlButton.filled(UiText.tr("instances.manage.setCurrent"));
    private final CamlButton openFolderButton =
            CamlButton.outlined(UiText.tr("instances.manage.openFolder"));
    private final CamlButton manageModsButton =
            CamlButton.filled(UiText.tr("instances.manage.manageMods"));
    private final CamlButton manageResourcePacksButton =
            CamlButton.tonal(UiText.tr("instances.manage.manageResourcePacks"));
    private final CamlButton manageAccountsButton =
            CamlButton.outlined(UiText.tr("home.manageAccounts"));
    private AsyncTaskHandle<?> inspectTask;
    private InstanceDetails details;
    private boolean disposed;

    InstanceDetailView(HomeController homeController, LaunchSettings launchSettings,
                       Path gameDirectory, String instanceId,
                       Runnable onManageMods, Runnable onManageResourcePacks,
                       Runnable onManageAccounts) {
        this.homeController = homeController;
        this.launchSettings = launchSettings;
        this.gameDirectory = gameDirectory;
        this.instanceId = instanceId;
        this.onManageMods = onManageMods;
        this.onManageResourcePacks = onManageResourcePacks;
        this.onManageAccounts = onManageAccounts;

        getStyleClass().add("app-instance-picker");
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);

        Label title = new Label(instanceId);
        title.getStyleClass().add("caml-headline-small");
        title.setFocusTraversable(true);
        pathLabel.getStyleClass().addAll("caml-body-small", "caml-on-surface-muted");
        pathLabel.setWrapText(true);
        pathLabel.setText(gameDirectory == null
                ? UiText.tr("instances.picker.noGameDirectory")
                : UiText.tr("instances.picker.gameDirectory", gameDirectory));
        VBox titles = new VBox(title, pathLabel);
        titles.getStyleClass().add("app-instance-picker-titles");

        setCurrentButton.setOnAction(event -> {
            launchSettings.setSelectedVersion(instanceId);
            setStatus(UiText.tr("home.instance.current", instanceId), false);
        });
        openFolderButton.setDisable(true);
        openFolderButton.setOnAction(event -> openFolder());
        HBox actions = new HBox(setCurrentButton, openFolderButton);
        actions.getStyleClass().add("app-instance-manage-actions");
        actions.setAlignment(Pos.CENTER_LEFT);

        modCountLabel.setText(UiText.tr("instances.manage.scanning"));
        resourcePackCountLabel.setText(UiText.tr("instances.manage.scanning"));
        manageModsButton.setDisable(true);
        manageResourcePacksButton.setDisable(true);
        manageAccountsButton.setDisable(true);
        manageModsButton.setOnAction(event -> onManageMods.run());
        manageResourcePacksButton.setOnAction(event -> onManageResourcePacks.run());
        manageAccountsButton.setOnAction(event -> onManageAccounts.run());

        FlowPane cards = new FlowPane(
                card(UiText.tr("instances.manage.mods.title"), modCountLabel, manageModsButton),
                card(UiText.tr("instances.manage.resourcePacks.pageTitle"),
                        resourcePackCountLabel, manageResourcePacksButton),
                card(UiText.tr("account.instance.title"), null, manageAccountsButton)
        );
        cards.getStyleClass().add("app-instance-detail-cards");
        cards.setMaxWidth(Double.MAX_VALUE);

        getChildren().addAll(titles, statusLabel, actions, cards);
        loadInstance();
    }

    private static CamlCard card(String titleText, Label detailLabel, CamlButton action) {
        Label title = new Label(titleText);
        title.getStyleClass().add("caml-title-small");
        action.setMaxWidth(Double.MAX_VALUE);
        Region spacer = new Region();
        VBox.setVgrow(spacer, Priority.ALWAYS);

        CamlCard card = new CamlCard(CamlCard.Variant.OUTLINED);
        card.getStyleClass().add("app-instance-detail-card");
        card.getChildren().add(title);
        if (detailLabel != null) {
            detailLabel.getStyleClass().addAll("caml-body-medium", "caml-on-surface-muted");
            card.getChildren().add(detailLabel);
        }
        card.getChildren().addAll(spacer, action);
        return card;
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
        setStatus(UiText.tr("instances.manage.scanning"), false);
        inspectTask = homeController.inspectInstance(gameDirectory, instanceId,
                this::applyDetails,
                message -> {
                    if (!disposed) {
                        setStatus(UiText.tr("instances.manage.scanFailed", message), true);
                    }
                });
    }

    private void applyDetails(InstanceDetails details) {
        if (disposed) {
            return;
        }
        this.details = details;
        pathLabel.setText(UiText.tr("instances.manage.folder", details.gameDataDirectory()));
        modCountLabel.setText(UiText.tr("instances.manage.mods.count", details.modCount()));
        resourcePackCountLabel.setText(UiText.tr(
                "instances.manage.resourcePacks.count", details.resourcePackCount()));
        openFolderButton.setDisable(false);
        manageModsButton.setDisable(false);
        manageResourcePacksButton.setDisable(false);
        manageAccountsButton.setDisable(false);
        setStatus(UiText.tr("instances.manage.summary",
                details.modCount(), details.resourcePackCount()), false);
    }

    private void openFolder() {
        openFolderButton.setDisable(true);
        setStatus(UiText.tr("instances.manage.openFolder.opening"), false);
        homeController.openInstanceFolder(gameDirectory, instanceId,
                () -> {
                    if (disposed) {
                        return;
                    }
                    openFolderButton.setDisable(false);
                    if (details != null) {
                        setStatus(UiText.tr("instances.manage.summary",
                                details.modCount(), details.resourcePackCount()), false);
                    }
                },
                message -> {
                    if (disposed) {
                        return;
                    }
                    openFolderButton.setDisable(false);
                    setStatus(UiText.tr("instances.manage.openFolder.failed", message), true);
                });
    }

    private void setStatus(String text, boolean error) {
        statusLabel.setText(text);
        statusLabel.getStyleClass().remove("field-hint-error");
        if (error) {
            statusLabel.getStyleClass().add("field-hint-error");
        }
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
