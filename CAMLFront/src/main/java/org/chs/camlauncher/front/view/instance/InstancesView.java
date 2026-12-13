package org.chs.camlauncher.front.view.instance;

import javafx.application.Platform;
import javafx.collections.ListChangeListener;
import javafx.event.ActionEvent;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.*;
import javafx.stage.DirectoryChooser;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.front.UiScale;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.*;
import org.chs.camlauncher.front.view.content.ModDownloadLayout;
import org.chs.camlauncher.front.viewmodel.account.AccountViewModel;
import org.chs.camlauncher.front.viewmodel.home.HomeViewModel;
import org.chs.camlauncher.front.viewmodel.instance.InstancesViewModel;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.ui.control.*;

import java.io.File;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 实例页：左侧游戏位置侧栏，右侧实例列表和二级内容页。
 */
public final class InstancesView extends StackPane
        implements SidebarPage, PageLifecycle, BackNavigable {
    private final HomeViewModel homeController;
    private final AccountViewModel accountController;
    private final LaunchSettings launchSettings;
    private final InstancesViewModel viewModel;
    private final Consumer<Node> showOverlay;
    private final Runnable hideOverlay;
    private final CamlSideNav sidebar = new CamlSideNav();
    private final Map<Path, CamlSideNavItem> items = new LinkedHashMap<>();
    private final CamlButton addLocationButton =
            CamlButton.outlined(UiText.tr("settings.game.location.add"));
    private final CamlPageHost contentHost = new CamlPageHost(new Pane());
    private final ListChangeListener<GameLocation> locationsListener = change -> {
        while (change.next()) {
            if (change.wasAdded()) {
                change.getAddedSubList().forEach(this::addLocation);
            }
        }
    };
    private final javafx.beans.value.ChangeListener<Path> gameDirectoryListener =
            (observable, oldValue, newValue) -> syncSelection();
    private final javafx.beans.value.ChangeListener<InstancesViewModel.Route> routeListener =
            (observable, oldValue, newValue) -> handleRouteChange(newValue);
    private InstanceListView instanceListView;
    private PageLifecycle activeContentPage;
    private Runnable backStateListener = () -> {
    };
    private boolean disposed;

    private void handleRouteChange(InstancesViewModel.Route route) {
        if (!disposed) {
            showRoute(route);
            backStateListener.run();
        }
    }

    public InstancesView(InstancesViewModel viewModel, HomeViewModel homeController,
                         AccountViewModel accountController, LaunchSettings launchSettings,
                         List<GameLocation> initialLocations,
                         Consumer<Node> showOverlay, Runnable hideOverlay) {
        this.homeController = Objects.requireNonNull(homeController, "homeController");
        this.accountController = Objects.requireNonNull(accountController, "accountController");
        this.launchSettings = Objects.requireNonNull(launchSettings, "launchSettings");
        this.showOverlay = Objects.requireNonNull(showOverlay, "showOverlay");
        this.hideOverlay = Objects.requireNonNull(hideOverlay, "hideOverlay");
        this.viewModel = Objects.requireNonNull(viewModel, "viewModel");
        viewModel.synchronizeLocations(initialLocations);

        getStyleClass().add("app-instances-page");
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);

        sidebar.getStyleClass().add("app-sidebar");
        sidebar.setMaxHeight(Double.MAX_VALUE);
        sidebar.addSection(UiText.tr("settings.game.location.title"));
        for (GameLocation location : viewModel.locations()) {
            addLocation(location);
        }
        addLocationButton.setMaxWidth(Double.MAX_VALUE);
        addLocationButton.getStyleClass().add("app-instance-add-location");
        addLocationButton.setOnAction(event -> showAddLocationDialog());
        sidebar.getChildren().add(addLocationButton);
        syncSelection();

        contentHost.setMinSize(0, 0);
        contentHost.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        getChildren().add(contentHost);

        viewModel.locations().addListener(locationsListener);
        viewModel.routeProperty().addListener(routeListener);
        launchSettings.gameDirectoryProperty().addListener(gameDirectoryListener);

        ViewSupport.onLayoutMetricsChanged(this, this::updateSidebarWidth);
        showRoute(viewModel.route());
    }

    private static void showHint(Label hint, String text, boolean error) {
        hint.setText(text);
        hint.getStyleClass().removeAll("field-hint", "field-hint-error");
        hint.getStyleClass().add(error ? "field-hint-error" : "field-hint");
        hint.setVisible(true);
        hint.setManaged(true);
    }

    private static void hideHint(Label hint) {
        hint.setVisible(false);
        hint.setManaged(false);
    }

    private static Path normalized(Path path) {
        return path == null ? null : path.toAbsolutePath().normalize();
    }

    @Override
    public Node sidebar() {
        return sidebar;
    }

    private CamlSideNavItem addLocation(GameLocation location) {
        CamlSideNavItem existing = items.get(normalized(location.path()));
        if (existing != null) {
            return existing;
        }
        CamlSideNavItem item = new CamlSideNavItem(location.displayName());
        item.addEventHandler(ActionEvent.ACTION, event -> select(location));
        sidebar.addItem(item);
        items.put(normalized(location.path()), item);
        moveAddButtonToBottom();
        return item;
    }

    private void moveAddButtonToBottom() {
        if (sidebar.getChildren().remove(addLocationButton)) {
            sidebar.getChildren().add(addLocationButton);
        }
    }

    public List<GameLocation> gameLocations() {
        return viewModel.gameLocations();
    }

    private void select(GameLocation location) {
        if (disposed) {
            return;
        }
        viewModel.selectLocation(location);
        sidebar.select(items.get(normalized(location.path())));
    }

    private void syncSelection() {
        if (disposed) {
            return;
        }
        CamlSideNavItem item = items.get(normalized(launchSettings.gameDirectory()));
        if (item != null) {
            sidebar.select(item);
        }
    }

    private void showRoute(InstancesViewModel.Route route) {
        if (disposed || route == null) {
            return;
        }
        Node next;
        switch (route.section()) {
            case LIST -> {
                instanceListView = new InstanceListView(
                        viewModel, route.directory(), this::showInstanceDetail);
                next = instanceListView;
            }
            case DETAIL -> next = new InstanceDetailView(
                    homeController,
                    accountController,
                    launchSettings,
                    route.directory(),
                    route.instanceId(),
                    viewModel::openMods,
                    viewModel::openResourcePacks,
                    viewModel::openSaves
            );
            case MODS -> next = new ManageInstancesView(
                    homeController, route.directory(), route.instanceId());
            case RESOURCE_PACKS -> next = new InstanceResourcePackManagementView(
                    homeController, route.directory(), route.instanceId());
            case SAVES -> next = new ManageSavesView(
                    homeController, route.directory(), route.instanceId());
            default -> throw new IllegalStateException("Unknown section: " + route.section());
        }
        setContentPage(next);
    }

    private void showInstanceDetail(String instanceId) {
        viewModel.openDetail(instanceId);
    }

    private void setContentPage(Node next) {
        if (disposed) {
            return;
        }
        PageLifecycle previous = activeContentPage;
        if (previous != null) {
            previous.onHide();
        }
        contentHost.setPage(next);
        if (previous != null && previous != next) {
            previous.dispose();
        }
        activeContentPage = next instanceof PageLifecycle lifecycle ? lifecycle : null;
        if (activeContentPage != null) {
            activeContentPage.onShow();
        }
    }

    private void showAddLocationDialog() {
        if (disposed || getScene() == null) {
            return;
        }

        Label title = new Label(UiText.tr("settings.game.location.addTitle"));
        title.getStyleClass().add("app-launch-warning-title");

        Label description = new Label(UiText.tr("settings.game.location.addDescription"));
        description.getStyleClass().addAll("caml-body-medium", "caml-on-surface-muted");
        description.setWrapText(true);

        Label nameLabel = new Label(UiText.tr("settings.game.location.displayName"));
        nameLabel.getStyleClass().add("caml-label-medium");
        CamlTextField displayName = new CamlTextField();
        displayName.setPromptText(UiText.tr("settings.game.location.displayNamePrompt"));
        displayName.setMaxWidth(Double.MAX_VALUE);

        Label folderLabel = new Label(UiText.tr("settings.game.location.folder"));
        folderLabel.getStyleClass().add("caml-label-medium");
        Label selectedPathLabel = new Label(UiText.tr("settings.game.location.notSelected"));
        selectedPathLabel.getStyleClass().addAll("caml-body-small", "caml-on-surface-muted");
        selectedPathLabel.setWrapText(true);
        selectedPathLabel.setMaxWidth(Double.MAX_VALUE);
        CamlButton choose = CamlButton.outlined(
                UiText.tr("settings.game.location.chooseFolder"));
        HBox folderRow = new HBox(selectedPathLabel, choose);
        folderRow.setAlignment(Pos.CENTER_LEFT);
        folderRow.getStyleClass().add("app-add-location-folder-row");
        HBox.setHgrow(selectedPathLabel, Priority.ALWAYS);

        Label hint = new Label();
        hint.getStyleClass().add("field-hint");
        hint.setWrapText(true);
        hint.setVisible(false);
        hint.setManaged(false);

        CamlButton cancel = CamlButton.outlined(UiText.tr("common.cancel"));
        CamlButton add = CamlButton.filled(UiText.tr("settings.game.location.addConfirm"));
        add.setDisable(true);
        HBox actions = new HBox(cancel, add);
        actions.setAlignment(Pos.CENTER_RIGHT);
        actions.getStyleClass().add("app-add-location-actions");

        VBox dialog = new VBox(
                title, description, nameLabel, displayName,
                folderLabel, folderRow, hint, actions);
        dialog.getStyleClass().addAll("app-add-location-dialog", "app-overlay-blocking");
        dialog.setMaxHeight(Region.USE_PREF_SIZE);

        Path[] selectedPath = new Path[1];
        Runnable updateAddState = () -> {
            Path path = selectedPath[0];
            if (path == null) {
                add.setDisable(true);
                return;
            }
            if (items.containsKey(normalized(path))) {
                showHint(hint, UiText.tr("settings.game.location.alreadyExists"), true);
                add.setDisable(true);
            } else {
                hideHint(hint);
                add.setDisable(false);
            }
        };

        choose.setOnAction(event -> {
            DirectoryChooser chooser = new DirectoryChooser();
            chooser.setTitle(UiText.tr("settings.game.location.chooserTitle"));
            Path initial = selectedPath[0] == null
                    ? launchSettings.gameDirectory()
                    : selectedPath[0];
            if (initial != null) {
                try {
                    chooser.setInitialDirectory(initial.toFile());
                } catch (IllegalArgumentException ignored) {
                    // 当前目录可能已失效，交给目录选择器使用系统默认位置。
                }
            }
            File chosen = chooser.showDialog(getScene().getWindow());
            if (chosen == null || disposed) {
                return;
            }
            selectedPath[0] = chosen.toPath().toAbsolutePath().normalize();
            selectedPathLabel.setText(selectedPath[0].toString());
            if (displayName.getText().isBlank()) {
                displayName.setText(GameLocation.defaultName(selectedPath[0]));
            }
            updateAddState.run();
        });

        cancel.setOnAction(event -> hideOverlay.run());
        add.setOnAction(event -> {
            Path path = selectedPath[0];
            if (path == null) {
                return;
            }
            add.setDisable(true);
            choose.setDisable(true);
            cancel.setDisable(true);
            viewModel.addGameLocation(
                    path,
                    displayName.getText(),
                    location -> {
                        if (disposed) {
                            return;
                        }
                        CamlSideNavItem item = items.get(normalized(location.path()));
                        if (item != null) {
                            sidebar.select(item);
                        }
                        hideOverlay.run();
                    },
                    message -> {
                        if (disposed) {
                            return;
                        }
                        add.setDisable(false);
                        choose.setDisable(false);
                        cancel.setDisable(false);
                        showHint(hint,
                                UiText.tr("settings.game.location.addFailed", message), true);
                    });
        });

        showOverlay.accept(dialog);
        Platform.runLater(displayName::requestFocus);
    }

    private void updateSidebarWidth() {
        Scene scene = getScene();
        double width = scene == null ? getWidth() : scene.getWidth();
        double factor = ViewSupport.uiFactor(this);
        double sidebarWidth = width <= 0
                ? UiScale.size(ModDownloadLayout.SIDEBAR_MIN_WIDTH, factor)
                : ModDownloadLayout.sidebarWidth(width, factor);
        sidebar.setMinWidth(sidebarWidth);
        sidebar.setPrefWidth(sidebarWidth);
        sidebar.setMaxWidth(sidebarWidth);
    }

    @Override
    public void onShow() {
        if (disposed) {
            return;
        }
        syncSelection();
        if (viewModel.route() != null
                && viewModel.route().section() == InstancesViewModel.Section.LIST
                && instanceListView != null) {
            instanceListView.reload();
        } else if (activeContentPage != null) {
            activeContentPage.onShow();
        }
    }

    @Override
    public boolean canGoBack() {
        return viewModel.canGoBack();
    }

    @Override
    public void goBack() {
        viewModel.back();
    }

    @Override
    public void setBackStateListener(Runnable listener) {
        backStateListener = listener == null ? () -> {
        } : listener;
        backStateListener.run();
    }

    @Override
    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        viewModel.locations().removeListener(locationsListener);
        viewModel.routeProperty().removeListener(routeListener);
        launchSettings.gameDirectoryProperty().removeListener(gameDirectoryListener);
        if (activeContentPage != null) {
            activeContentPage.onHide();
            activeContentPage.dispose();
            activeContentPage = null;
        } else if (instanceListView != null) {
            instanceListView.dispose();
        }
        instanceListView = null;
    }
}
