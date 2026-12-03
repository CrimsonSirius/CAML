package org.chs.camlauncher.front.view.instance;

import org.chs.camlauncher.front.view.common.PageLifecycle;
import org.chs.camlauncher.front.view.common.ViewSupport;
import org.chs.camlauncher.front.view.common.LaunchSettings;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import org.chs.camlauncher.backend.auth.AccountSummary;
import org.chs.camlauncher.backend.instance.InstanceDetails;
import org.chs.camlauncher.front.controller.AccountController;
import org.chs.camlauncher.front.controller.HomeController;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.AccountChoice;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.ui.control.CamlButton;
import org.chs.camlauncher.ui.control.CamlCard;
import org.chs.camlauncher.ui.control.CamlComboBox;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** 单个实例的总览页：显示基本信息并进入现有内容管理页。 */
public final class InstanceDetailView extends ScrollPane implements PageLifecycle {
    private final HomeController homeController;
    private final AccountController accountController;
    private final LaunchSettings launchSettings;
    private final Path gameDirectory;
    private final String instanceId;
    private final Runnable onManageMods;
    private final Runnable onManageResourcePacks;
    private final Runnable onManageSaves;
    private final Label pathLabel = new Label();
    private final Label statusLabel = ViewSupport.hintLabel();
    private final Label modCountLabel = new Label();
    private final Label resourcePackCountLabel = new Label();
    private final Label saveCountLabel = new Label();
    private final VBox content = new VBox();
    private final CamlButton setCurrentButton =
            CamlButton.filled(UiText.tr("instances.manage.setCurrent"));
    private final CamlButton openFolderButton =
            CamlButton.outlined(UiText.tr("instances.manage.openFolder"));
    private final CamlButton manageModsButton =
            CamlButton.filled(UiText.tr("instances.manage.manageMods"));
    private final CamlButton manageResourcePacksButton =
            CamlButton.filled(UiText.tr("instances.manage.manageResourcePacks"));
    private final CamlButton manageSavesButton =
            CamlButton.filled(UiText.tr("instances.manage.saves.title"));
    private final CamlComboBox<String> accountSelector = new CamlComboBox<>();
    private final List<AccountSummary> accounts = new ArrayList<>();
    private final List<AsyncTaskHandle<?>> accountTasks = new ArrayList<>();
    private AsyncTaskHandle<?> inspectTask;
    private InstanceDetails details;
    private boolean disposed;

    public InstanceDetailView(HomeController homeController, AccountController accountController,
                       LaunchSettings launchSettings, Path gameDirectory, String instanceId,
                       Runnable onManageMods, Runnable onManageResourcePacks,
                       Runnable onManageSaves) {
        this.homeController = homeController;
        this.accountController = accountController;
        this.launchSettings = launchSettings;
        this.gameDirectory = gameDirectory;
        this.instanceId = instanceId;
        this.onManageMods = onManageMods;
        this.onManageResourcePacks = onManageResourcePacks;
        this.onManageSaves = onManageSaves;

        getStyleClass().add("app-instance-detail-scroll");
        setFitToWidth(true);
        setHbarPolicy(ScrollBarPolicy.NEVER);
        setVbarPolicy(ScrollBarPolicy.AS_NEEDED);
        setMinSize(0, 0);
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        content.getStyleClass().add("app-instance-picker");
        content.setFillWidth(true);
        content.setMinSize(0, 0);
        content.setMaxWidth(Double.MAX_VALUE);
        setContent(content);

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
        saveCountLabel.setText(UiText.tr("instances.manage.scanning"));
        manageModsButton.setDisable(true);
        manageResourcePacksButton.setDisable(true);
        manageSavesButton.setDisable(true);
        manageModsButton.setOnAction(event -> onManageMods.run());
        manageResourcePacksButton.setOnAction(event -> onManageResourcePacks.run());
        manageSavesButton.setOnAction(event -> onManageSaves.run());

        accountSelector.setMaxWidth(Double.MAX_VALUE);
        accountSelector.setDisable(true);
        accountSelector.setPromptText(UiText.tr("account.instance.loading"));
        accountSelector.setConverter(new StringConverter<>() {
            @Override
            public String toString(String value) {
                return AccountChoice.label(value, accounts);
            }

            @Override
            public String fromString(String value) {
                return accountSelector.getItems().stream()
                        .filter(item -> AccountChoice.label(item, accounts).equals(value))
                        .findFirst()
                        .orElse(AccountChoice.DEFAULT);
            }
        });

        FlowPane cards = new FlowPane(
                card(UiText.tr("instances.manage.manageMods"), modCountLabel, manageModsButton),
                card(UiText.tr("instances.manage.resourcePacks.pageTitle"),
                        resourcePackCountLabel, manageResourcePacksButton),
                card(UiText.tr("instances.manage.saves.title"), saveCountLabel,
                        manageSavesButton),
                card(UiText.tr("account.instance.title"), null, accountSelector)
        );
        cards.getStyleClass().add("app-instance-detail-cards");
        cards.setMaxWidth(Double.MAX_VALUE);

        content.getChildren().addAll(titles, statusLabel, actions, cards);
        loadAccounts();
        loadInstance();
    }

    private static CamlCard card(String titleText, Label detailLabel, Node action) {
        Label title = new Label(titleText);
        title.getStyleClass().add("caml-title-small");
        if (action instanceof Region region) {
            region.setMaxWidth(Double.MAX_VALUE);
        }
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

    private void loadAccounts() {
        boolean[] restoring = {true};
        accountSelector.valueProperty().addListener((observable, oldValue, value) -> {
            if (restoring[0] || disposed || value == null || value.equals(oldValue)) {
                return;
            }
            String accountId = AccountChoice.DEFAULT.equals(value) ? null : value;
            accountSelector.setDisable(true);
            AsyncTaskHandle<Void> task = accountController.saveInstanceAccount(
                    gameDirectory, instanceId, accountId,
                    () -> {
                        if (disposed) {
                            return;
                        }
                        accountSelector.setDisable(false);
                        setStatus(UiText.tr("account.instance.saved", instanceId), false);
                    },
                    message -> {
                        if (disposed) {
                            return;
                        }
                        restoring[0] = true;
                        accountSelector.setValue(oldValue);
                        restoring[0] = false;
                        accountSelector.setDisable(false);
                        setStatus(message, true);
                    });
            if (task != null) {
                accountTasks.add(task);
            }
        });

        AsyncTaskHandle<List<AccountSummary>> task = accountController.loadAccounts(
                loaded -> {
                    if (disposed) {
                        return;
                    }
                    accounts.clear();
                    if (loaded != null) {
                        accounts.addAll(loaded);
                    }
                    List<String> choices = new ArrayList<>();
                    choices.add(AccountChoice.DEFAULT);
                    for (AccountSummary account : accounts) {
                        choices.add(account.id());
                    }
                    accountSelector.getItems().setAll(choices);
                    accountSelector.setValue(AccountChoice.DEFAULT);
                    AsyncTaskHandle<String> bindingTask = accountController.loadInstanceAccount(
                            gameDirectory, instanceId,
                            accountId -> {
                                restoring[0] = false;
                                if (disposed) {
                                    return;
                                }
                                String value = accountId == null ? AccountChoice.DEFAULT : accountId;
                                if (!accountSelector.getItems().contains(value)) {
                                    accountSelector.getItems().add(value);
                                }
                                accountSelector.setValue(value);
                                accountSelector.setDisable(false);
                            },
                            message -> {
                                restoring[0] = false;
                                if (!disposed) {
                                    accountSelector.setDisable(false);
                                    setStatus(message, true);
                                }
                            });
                    if (bindingTask != null) {
                        accountTasks.add(bindingTask);
                    }
                },
                message -> {
                    if (!disposed) {
                        setStatus(message, true);
                    }
                });
        if (task != null) {
            accountTasks.add(task);
        }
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
        saveCountLabel.setText(UiText.tr("instances.manage.saves.count", details.saveCount()));
        openFolderButton.setDisable(false);
        manageModsButton.setDisable(false);
        manageResourcePacksButton.setDisable(false);
        manageSavesButton.setDisable(false);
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
        for (AsyncTaskHandle<?> task : accountTasks) {
            if (task != null) {
                task.cancel();
            }
        }
        accountTasks.clear();
    }
}
