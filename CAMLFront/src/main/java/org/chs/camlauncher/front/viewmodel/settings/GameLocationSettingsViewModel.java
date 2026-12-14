package org.chs.camlauncher.front.viewmodel.settings;

import org.chs.camlauncher.backend.instance.layout.GameDirectoryInfo;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 设置页的游戏目录、游戏位置、实例和版本隔离。
 */
final class GameLocationSettingsViewModel {
    private final FrontendServices services;
    private final Supplier<LaunchSettings> launchSettings;
    private final SettingsSaveSupport saves;

    GameLocationSettingsViewModel(FrontendServices services,
                                  Supplier<LaunchSettings> launchSettings,
                                  SettingsSaveSupport saves) {
        this.services = services;
        this.launchSettings = launchSettings;
        this.saves = saves;
    }

    AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback) {
        return services.inspectGameDirectory(directory, callback);
    }

    AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback, Consumer<String> onError) {
        return services.inspectGameDirectory(directory, callback, onError);
    }

    AsyncTaskHandle<Boolean> checkDirectory(
            Path directory, Consumer<Boolean> callback, Consumer<String> onError) {
        return services.checkDirectory(directory, callback, onError);
    }

    void saveGameDirectoryAsync(Path gameDirectory) {
        saveGameDirectoryAsync(gameDirectory, null);
    }

    void saveGameDirectoryAsync(Path gameDirectory, Runnable onSaved) {
        saves.save(UiText.tr("operation.saveGameDirectory"),
                () -> services.settings().setGameDirectory(gameDirectory), onSaved);
    }

    void saveLastInstanceAsync(String instanceId) {
        if (instanceId == null || instanceId.isBlank()) {
            return;
        }
        saves.save(UiText.tr("operation.saveLastInstance"),
                () -> services.settings().setLastLaunchedInstanceId(instanceId));
    }

    AsyncTaskHandle<GameLocation> addGameLocationAsync(
            Path gameDirectory, String displayName,
            Consumer<GameLocation> onSaved, Consumer<String> onError) {
        return saves.saveAsync(UiText.tr("operation.addGameLocation"),
                () -> services.settings().addGameLocation(gameDirectory, displayName),
                null, onSaved, null, onError);
    }

    AsyncTaskHandle<List<GameLocation>> loadGameLocationsAsync(
            Path defaultDirectory, Consumer<List<GameLocation>> onLoaded,
            Consumer<String> onError) {
        return services.runSettings(UiText.tr("operation.inspectGameDirectory"),
                () -> services.settings().gameLocations(defaultDirectory),
                onLoaded, onError);
    }

    void saveVersionIsolationAsync(boolean fullVersionIsolation) {
        LaunchSettings settings = launchSettings.get();
        if (settings == null) {
            return;
        }
        boolean previous = settings.fullVersionIsolation();
        settings.setFullVersionIsolation(fullVersionIsolation);
        saves.saveWithRollback(UiText.tr("operation.saveVersionIsolation"),
                () -> services.settings().setVersionIsolationMode(fullVersionIsolation
                        ? VersionIsolationMode.FULL
                        : VersionIsolationMode.NONE),
                () -> {
                    if (settings.fullVersionIsolation() == fullVersionIsolation) {
                        settings.setFullVersionIsolation(previous);
                    }
                });
    }
}
