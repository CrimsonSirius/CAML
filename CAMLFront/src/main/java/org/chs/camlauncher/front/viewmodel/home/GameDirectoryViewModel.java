package org.chs.camlauncher.front.viewmodel.home;

import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import org.chs.camlauncher.backend.instance.layout.GameDirectoryInfo;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.GenerationGuard;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 主页与实例页共用的游戏目录扫描状态。
 */
final class GameDirectoryViewModel {
    private final FrontendServices context;
    private final ObjectProperty<GameDirectoryInfo> gameDirectoryInfo =
            new SimpleObjectProperty<>(this, "gameDirectoryInfo");
    private final GenerationGuard scanGuard = new GenerationGuard();
    private Comparator<String> newestVersionFirst = Comparator.naturalOrder();
    private Consumer<GameDirectoryInfo> onGameDirectoryInspected;
    private LaunchSettings launchSettings;

    GameDirectoryViewModel(FrontendServices context) {
        this.context = Objects.requireNonNull(context, "context");
    }

    void attachLaunchSettings(LaunchSettings launchSettings) {
        this.launchSettings = Objects.requireNonNull(launchSettings, "launchSettings");
    }

    void setNewestVersionFirst(Comparator<String> newestVersionFirst) {
        this.newestVersionFirst = Objects.requireNonNull(newestVersionFirst, "newestVersionFirst");
    }

    void setOnGameDirectoryInspected(Consumer<GameDirectoryInfo> onGameDirectoryInspected) {
        this.onGameDirectoryInspected = onGameDirectoryInspected;
    }

    ReadOnlyObjectProperty<GameDirectoryInfo> gameDirectoryInfoProperty() {
        return gameDirectoryInfo;
    }

    AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(Path directory) {
        return inspectSharedDirectory(directory, null, null);
    }

    /**
     * 主页表单专用的目录扫描：先更新选择状态，再通知 View 刷新展示。
     */
    AsyncTaskHandle<GameDirectoryInfo> inspectHomeDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback, Consumer<String> onError) {
        return inspectSharedDirectory(directory, callback, onError);
    }

    AsyncTaskHandle<GameLocation> addGameLocation(
            Path gameDirectory, String displayName,
            Consumer<GameLocation> onSaved, Consumer<String> onError) {
        return context.runSettings(UiText.tr("operation.addGameLocation"),
                () -> context.settings().addGameLocation(gameDirectory, displayName),
                onSaved, onError);
    }

    AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback) {
        return context.inspectGameDirectory(directory, callback);
    }

    AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback, Consumer<String> onError) {
        return context.inspectGameDirectory(directory, callback, onError);
    }

    private AsyncTaskHandle<GameDirectoryInfo> inspectSharedDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback, Consumer<String> onError) {
        ScanRequest request = beginScan(directory);
        return context.inspectGameDirectory(directory, info -> {
            if (!isCurrentScan(request)) {
                return;
            }
            applyScanResult(request, info, callback, onError);
        }, message -> {
            if (isCurrentScan(request) && onError != null) {
                onError.accept(message);
            }
        });
    }

    private ScanRequest beginScan(Path directory) {
        LaunchSettings settings = launchSettings;
        return new ScanRequest(
                scanGuard.next(),
                normalize(directory),
                settings,
                settings == null ? null : settings.selectedInstanceId()
        );
    }

    private boolean isCurrentScan(ScanRequest request) {
        return scanGuard.isCurrent(request.generation())
                && request.settings() == launchSettings
                && matchesCurrentDirectory(request);
    }

    private boolean matchesCurrentDirectory(ScanRequest request) {
        if (request.directory() == null) {
            return false;
        }
        LaunchSettings settings = request.settings();
        if (settings == null) {
            return launchSettings == null;
        }
        Path currentDirectory = settings.gameDirectory();
        return currentDirectory != null
                && request.directory().equals(normalize(currentDirectory));
    }

    private void applyScanResult(ScanRequest request, GameDirectoryInfo info,
                                 Consumer<GameDirectoryInfo> callback,
                                 Consumer<String> onError) {
        if (info == null || request.directory() == null
                || !request.directory().equals(normalize(info.directory()))) {
            return;
        }
        LaunchSettings settings = request.settings();
        String selectedNow = settings == null ? null : settings.selectedInstanceId();
        boolean selectionChanged = !Objects.equals(selectedNow, request.selectedInstanceId());
        if (selectionChanged && selectedNow != null && !selectedNow.isBlank()
                && !info.installedVersions().contains(selectedNow)) {
            inspectSharedDirectory(request.directory(), callback, onError);
            return;
        }
        applyGameDirectoryInfo(info, settings, selectionChanged);
        if (callback != null) {
            callback.accept(info);
        }
    }

    private void applyGameDirectoryInfo(GameDirectoryInfo info, LaunchSettings settings,
                                        boolean preserveSelection) {
        gameDirectoryInfo.set(info);
        if (settings != null && !preserveSelection) {
            if (!info.directoryExists()) {
                // 保留当前选择，只让界面显示目录缺失。
            } else if (info.hasInstalledVersions()) {
                String currentInstanceId = settings.selectedInstanceId();
                if (currentInstanceId == null || currentInstanceId.isBlank()
                        || !info.installedVersions().contains(currentInstanceId)) {
                    info.installedVersions().stream()
                            .min(newestVersionFirst)
                            .ifPresent(settings::setSelectedInstanceId);
                }
            } else {
                settings.setSelectedInstanceId("");
            }
        }
        if (onGameDirectoryInspected != null) {
            onGameDirectoryInspected.accept(info);
        }
    }

    private static Path normalize(Path path) {
        return path == null ? null : path.toAbsolutePath().normalize();
    }

    private record ScanRequest(
            long generation,
            Path directory,
            LaunchSettings settings,
            String selectedInstanceId
    ) {
    }
}
