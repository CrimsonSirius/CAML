package org.chs.camlauncher.front.viewmodel.instance;

import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import org.chs.camlauncher.backend.instance.layout.GameDirectoryInfo;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.account.AccountViewModel;
import org.chs.camlauncher.front.viewmodel.home.HomeViewModel;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 实例页的状态：游戏位置、当前列表目录和二级页面路由。
 */
public final class InstancesViewModel {
    public enum Section {
        LIST,
        DETAIL,
        MODS,
        RESOURCE_PACKS,
        SAVES
    }

    public record Route(Section section, Path directory, String instanceId) {
        public static Route list(Path directory) {
            return new Route(Section.LIST, directory, null);
        }
    }

    private final HomeViewModel home;
    private final AccountViewModel accounts;
    private final LaunchSettings launchSettings;
    private final ObservableList<GameLocation> locations = FXCollections.observableArrayList();
    private final ObjectProperty<Path> listedDirectory =
            new SimpleObjectProperty<>(this, "listedDirectory");
    private final ObjectProperty<Route> route = new SimpleObjectProperty<>(this, "route");
    private final BooleanProperty canGoBack = new SimpleBooleanProperty(this, "canGoBack");

    public InstancesViewModel(HomeViewModel home, AccountViewModel accounts,
                              LaunchSettings launchSettings,
                              List<GameLocation> initialLocations) {
        this.home = Objects.requireNonNull(home, "home");
        this.accounts = Objects.requireNonNull(accounts, "accounts");
        this.launchSettings = Objects.requireNonNull(launchSettings, "launchSettings");
        locations.setAll(effectiveLocations(initialLocations, launchSettings.gameDirectory()));
        listedDirectory.set(normalized(launchSettings.gameDirectory()));
        route.set(Route.list(listedDirectory.get()));
        route.addListener((observable, oldValue, newValue) -> canGoBack.set(canGoBack(newValue)));
    }

    private static List<GameLocation> effectiveLocations(List<GameLocation> locations,
                                                         Path current) {
        Map<Path, GameLocation> merged = new LinkedHashMap<>();
        if (locations != null) {
            for (GameLocation location : locations) {
                if (location != null) {
                    merged.putIfAbsent(normalized(location.path()), location);
                }
            }
        }
        Path normalizedCurrent = normalized(current);
        if (normalizedCurrent != null) {
            merged.putIfAbsent(normalizedCurrent, new GameLocation(null, current));
        }
        if (merged.isEmpty()) {
            Path fallback = Path.of(System.getProperty("user.home"), ".minecraft");
            merged.put(normalized(fallback), new GameLocation(null, fallback));
        }
        return List.copyOf(merged.values());
    }

    private static Path normalized(Path path) {
        return path == null ? null : path.toAbsolutePath().normalize();
    }

    public HomeViewModel home() {
        return home;
    }

    public AccountViewModel accounts() {
        return accounts;
    }

    public LaunchSettings launchSettings() {
        return launchSettings;
    }

    public ObservableList<GameLocation> locations() {
        return locations;
    }

    public void synchronizeLocations(List<GameLocation> updatedLocations) {
        locations.setAll(effectiveLocations(updatedLocations, launchSettings.gameDirectory()));
        if (route.get() == null) {
            listedDirectory.set(normalized(launchSettings.gameDirectory()));
            route.set(Route.list(listedDirectory.get()));
        }
    }

    public List<GameLocation> gameLocations() {
        return List.copyOf(locations);
    }

    public ReadOnlyBooleanProperty canGoBackProperty() {
        return canGoBack;
    }

    public boolean canGoBack() {
        return canGoBack.get();
    }

    public ObjectProperty<Route> routeProperty() {
        return route;
    }

    public Route route() {
        return route.get();
    }

    public Path selectedDirectory() {
        return normalized(launchSettings.gameDirectory());
    }

    public void selectLocation(GameLocation location) {
        if (location == null) {
            return;
        }
        Path directory = normalized(location.path());
        if (!Objects.equals(directory, selectedDirectory())) {
            launchSettings.setGameDirectory(location.path());
        }
        listedDirectory.set(directory);
        route.set(Route.list(directory));
    }

    public void showList() {
        route.set(Route.list(listedDirectory.get()));
    }

    public void openDetail(String instanceId) {
        Route current = route.get();
        if (current == null || instanceId == null) {
            return;
        }
        route.set(new Route(Section.DETAIL, current.directory(), instanceId));
    }

    public void openMods() {
        openSection(Section.MODS);
    }

    public void openResourcePacks() {
        openSection(Section.RESOURCE_PACKS);
    }

    public void openSaves() {
        openSection(Section.SAVES);
    }

    private void openSection(Section section) {
        Route current = route.get();
        if (current == null || current.instanceId() == null) {
            return;
        }
        route.set(new Route(section, current.directory(), current.instanceId()));
    }

    public void back() {
        Route current = route.get();
        if (current == null) {
            return;
        }
        switch (current.section()) {
            case LIST -> {
            }
            case DETAIL -> showList();
            case MODS, RESOURCE_PACKS, SAVES -> route.set(
                    new Route(Section.DETAIL, current.directory(), current.instanceId()));
        }
    }

    public AsyncTaskHandle<GameLocation> addGameLocation(
            Path path, String displayName,
            Consumer<GameLocation> onSaved, Consumer<String> onError) {
        return home.addGameLocation(path, displayName, location -> {
            if (locations.stream().noneMatch(item -> item.path().equals(location.path()))) {
                locations.add(location);
            }
            selectLocation(location);
            if (onSaved != null) {
                onSaved.accept(location);
            }
        }, onError);
    }

    public AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(
            Path directory, Consumer<GameDirectoryInfo> onLoaded, Consumer<String> onError) {
        return home.inspectGameDirectory(directory, onLoaded, onError);
    }

    private static boolean canGoBack(Route route) {
        return route != null && route.section() != Section.LIST;
    }
}
