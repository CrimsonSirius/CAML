package org.chs.camlauncher.front.view;

import javafx.event.ActionEvent;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.layout.StackPane;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.front.UiScale;
import org.chs.camlauncher.front.controller.SettingsController;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.ui.control.CamlSideNav;
import org.chs.camlauncher.ui.control.CamlSideNavItem;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 实例页：左侧游戏位置侧栏，右侧内容暂为空。 */
final class InstancesView extends StackPane implements SidebarPage, PageLifecycle {
    private final SettingsController controller;
    private final LaunchSettings launchSettings;
    private final CamlSideNav sidebar = new CamlSideNav();
    private final Map<Path, CamlSideNavItem> items = new LinkedHashMap<>();
    private final javafx.beans.value.ChangeListener<Path> gameDirectoryListener =
            (observable, oldValue, newValue) -> syncSelection();
    private boolean disposed;

    InstancesView(SettingsController controller, LaunchSettings launchSettings,
                  List<GameLocation> initialLocations) {
        this.controller = Objects.requireNonNull(controller, "controller");
        this.launchSettings = Objects.requireNonNull(launchSettings, "launchSettings");
        getStyleClass().add("app-instances-page");
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);

        sidebar.getStyleClass().add("app-sidebar");
        sidebar.setMaxHeight(Double.MAX_VALUE);
        sidebar.addSection(UiText.tr("settings.game.location.title"));
        for (GameLocation location : effectiveLocations(initialLocations)) {
            addLocation(location);
        }
        syncSelection();
        ViewSupport.onLayoutMetricsChanged(this, this::updateSidebarWidth);
        launchSettings.gameDirectoryProperty().addListener(gameDirectoryListener);
    }

    @Override
    public Node sidebar() {
        return sidebar;
    }

    private void addLocation(GameLocation location) {
        if (items.containsKey(location.path())) {
            return;
        }
        CamlSideNavItem item = new CamlSideNavItem(location.displayName());
        item.addEventHandler(ActionEvent.ACTION, event -> select(location));
        sidebar.addItem(item);
        items.put(location.path(), item);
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
    }

    @Override
    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        launchSettings.gameDirectoryProperty().removeListener(gameDirectoryListener);
    }
}
