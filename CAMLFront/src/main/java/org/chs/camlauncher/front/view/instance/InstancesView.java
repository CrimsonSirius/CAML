package org.chs.camlauncher.front.view.instance;

import org.chs.camlauncher.front.view.common.BackNavigable;
import org.chs.camlauncher.front.view.common.PageLifecycle;
import org.chs.camlauncher.front.view.common.SidebarPage;
import org.chs.camlauncher.front.view.common.ViewSupport;
import org.chs.camlauncher.front.view.common.LaunchSettings;
import org.chs.camlauncher.front.view.content.ModDownloadLayout;

import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.front.UiScale;
import org.chs.camlauncher.front.controller.AccountController;
import org.chs.camlauncher.front.controller.HomeController;
import org.chs.camlauncher.front.controller.SettingsController;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.ui.control.CamlButton;
import org.chs.camlauncher.ui.control.CamlPageHost;
import org.chs.camlauncher.ui.control.CamlSideNav;
import org.chs.camlauncher.ui.control.CamlSideNavItem;
import org.chs.camlauncher.ui.control.CamlTextField;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/** 实例页：左侧游戏位置侧栏，右侧实例列表和空白详情页。 */
public final class InstancesView extends StackPane
        implements SidebarPage, PageLifecycle, BackNavigable {
    private final SettingsController controller;
    private final HomeController homeController;
    private final AccountController accountController;
    private final LaunchSettings launchSettings;
    private final Consumer<Node> showOverlay;
    private final Runnable hideOverlay;
    private final CamlSideNav sidebar = new CamlSideNav();
    private final Map<Path, CamlSideNavItem> items = new LinkedHashMap<>();
    private final List<GameLocation> locations = new ArrayList<>();
    private final CamlButton addLocationButton =
            CamlButton.outlined(UiText.tr("settings.game.location.add"));
    private final CamlPageHost contentHost;
    private final javafx.beans.value.ChangeListener<Path> gameDirectoryListener =
            (observable, oldValue, newValue) -> syncSelection();
    private InstanceListView instanceListView;
    private PageLifecycle activeContentPage;
    private Path listedDirectory;
    private Runnable backAction;
    private Runnable backStateListener = () -> {
    };
    private boolean disposed;

    public InstancesView(SettingsController controller, HomeController homeController,
                  AccountController accountController, LaunchSettings launchSettings,
                  List<GameLocation> initialLocations,
                  Consumer<Node> showOverlay, Runnable hideOverlay) {
        this.controller = Objects.requireNonNull(controller, "controller");
        this.homeController = Objects.requireNonNull(homeController, "homeController");
        this.accountController = Objects.requireNonNull(accountController, "accountController");
        this.launchSettings = Objects.requireNonNull(launchSettings, "launchSettings");
        this.showOverlay = Objects.requireNonNull(showOverlay, "showOverlay");
        this.hideOverlay = Objects.requireNonNull(hideOverlay, "hideOverlay");
        getStyleClass().add("app-instances-page");
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);

        sidebar.getStyleClass().add("app-sidebar");
        sidebar.setMaxHeight(Double.MAX_VALUE);
        sidebar.addSection(UiText.tr("settings.game.location.title"));
        for (GameLocation location : effectiveLocations(initialLocations)) {
            addLocation(location);
        }
        addLocationButton.setMaxWidth(Double.MAX_VALUE);
        addLocationButton.getStyleClass().add("app-instance-add-location");
        addLocationButton.setOnAction(event -> showAddLocationDialog());
        sidebar.getChildren().add(addLocationButton);
        syncSelection();

        listedDirectory = normalized(launchSettings.gameDirectory());
        instanceListView = new InstanceListView(controller, listedDirectory,
                this::showInstanceDetail);
        contentHost = new CamlPageHost(instanceListView);
        contentHost.setMinSize(0, 0);
        contentHost.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        getChildren().add(contentHost);
        activeContentPage = instanceListView;

        ViewSupport.onLayoutMetricsChanged(this, this::updateSidebarWidth);
        launchSettings.gameDirectoryProperty().addListener(gameDirectoryListener);
    }

    @Override
    public Node sidebar() {
        return sidebar;
    }

    private CamlSideNavItem addLocation(GameLocation location) {
        CamlSideNavItem existing = items.get(location.path());
        if (existing != null) {
            return existing;
        }
        CamlSideNavItem item = new CamlSideNavItem(location.displayName());
        item.addEventHandler(ActionEvent.ACTION, event -> select(location));
        sidebar.addItem(item);
        items.put(location.path(), item);
        locations.add(location);
        moveAddButtonToBottom();
        return item;
    }

    private void moveAddButtonToBottom() {
        if (sidebar.getChildren().remove(addLocationButton)) {
            sidebar.getChildren().add(addLocationButton);
        }
    }

    public List<GameLocation> gameLocations() {
        return List.copyOf(locations);
    }

    private void select(GameLocation location) {
        if (disposed) {
            return;
        }
        if (!location.path().equals(normalized(launchSettings.gameDirectory()))) {
            launchSettings.setGameDirectory(location.path());
            controller.saveGameDirectoryAsync(location.path());
        }
        sidebar.select(items.get(location.path()));
        Path selectedDirectory = normalized(location.path());
        if (!Objects.equals(selectedDirectory, listedDirectory)) {
            showInstanceList(selectedDirectory);
        } else if (backAction != null) {
            showCurrentInstanceList();
        }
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

    private void showInstanceList(Path directory) {
        if (disposed) {
            return;
        }
        instanceListView = new InstanceListView(controller, directory, this::showInstanceDetail);
        listedDirectory = directory;
        backAction = null;
        setContentPage(instanceListView);
    }

    private void showCurrentInstanceList() {
        if (disposed || instanceListView == null) {
            return;
        }
        backAction = null;
        setContentPage(instanceListView);
    }

    private void showInstanceDetail(String instanceId) {
        showInstanceDetail(listedDirectory, instanceId);
    }

    private void showInstanceDetail(Path directory, String instanceId) {
        if (disposed) {
            return;
        }
        backAction = this::showCurrentInstanceList;
        setContentPage(new InstanceDetailView(
                homeController,
                accountController,
                launchSettings,
                directory,
                instanceId,
                () -> showInstanceMods(directory, instanceId),
                () -> showInstanceResourcePacks(directory, instanceId),
                () -> showInstanceSaves(directory, instanceId)
        ));
    }

    private void showInstanceMods(Path directory, String instanceId) {
        backAction = () -> showInstanceDetail(directory, instanceId);
        setContentPage(new ManageInstancesView(homeController, directory, instanceId));
    }

    private void showInstanceResourcePacks(Path directory, String instanceId) {
        backAction = () -> showInstanceDetail(directory, instanceId);
        setContentPage(new InstanceResourcePackManagementView(
                homeController, directory, instanceId));
    }

    private void showInstanceSaves(Path directory, String instanceId) {
        backAction = () -> showInstanceDetail(directory, instanceId);
        setContentPage(new ManageSavesView(homeController, directory, instanceId));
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
        if (previous != null && previous != next && previous != instanceListView) {
            previous.dispose();
        }
        activeContentPage = next instanceof PageLifecycle lifecycle ? lifecycle : null;
        if (activeContentPage != null) {
            activeContentPage.onShow();
        }
        backStateListener.run();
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
            if (items.containsKey(path)) {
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
            controller.addGameLocationAsync(
                    path,
                    displayName.getText(),
                    location -> {
                        if (disposed) {
                            return;
                        }
                        addLocation(location);
                        launchSettings.setGameDirectory(location.path());
                        select(location);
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

    private List<GameLocation> effectiveLocations(List<GameLocation> locations) {
        Map<Path, GameLocation> merged = new LinkedHashMap<>();
        if (locations != null) {
            for (GameLocation location : locations) {
                if (location != null) {
                    merged.putIfAbsent(location.path(), location);
                }
            }
        }
        Path current = launchSettings.gameDirectory();
        if (current != null) {
            merged.putIfAbsent(normalized(current), new GameLocation(null, current));
        }
        if (merged.isEmpty()) {
            Path fallback = Path.of(System.getProperty("user.home"), ".minecraft");
            merged.put(fallback.toAbsolutePath().normalize(),
                    new GameLocation(null, fallback));
        }
        return List.copyOf(merged.values());
    }

    private static Path normalized(Path path) {
        return path == null ? null : path.toAbsolutePath().normalize();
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
        syncSelection();
        if (backAction == null && instanceListView != null) {
            instanceListView.reload();
        }
    }

    @Override
    public boolean canGoBack() {
        return backAction != null;
    }

    @Override
    public void goBack() {
        if (backAction != null) {
            backAction.run();
        }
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
        launchSettings.gameDirectoryProperty().removeListener(gameDirectoryListener);
        if (activeContentPage != null) {
            activeContentPage.onHide();
            activeContentPage.dispose();
            activeContentPage = null;
        }
        if (instanceListView != null) {
            instanceListView.dispose();
            instanceListView = null;
        }
    }
}
