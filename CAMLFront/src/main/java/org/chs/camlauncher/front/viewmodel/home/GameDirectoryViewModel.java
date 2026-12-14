package org.chs.camlauncher.front.viewmodel.home;

import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import org.chs.camlauncher.backend.instance.layout.GameDirectoryInfo;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 主页与实例页共用的游戏目录扫描状态。
 */
final class GameDirectoryViewModel {
    private final FrontendServices context;
    private final ObjectProperty<GameDirectoryInfo> gameDirectoryInfo =
            new SimpleObjectProperty<>(this, "gameDirectoryInfo");
    private final AtomicLong directoryScanGeneration = new AtomicLong();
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
        return context.inspectGameDirectory(directory, this::applyGameDirectoryInfo);
    }

    /**
     * 主页表单专用的目录扫描：先更新选择状态，再通知 View 刷新展示。
     */
    AsyncTaskHandle<GameDirectoryInfo> inspectHomeDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback, Consumer<String> onError) {
        long generation = directoryScanGeneration.incrementAndGet();
        return context.inspectGameDirectory(directory, info -> {
            if (generation != directoryScanGeneration.get()) {
                return;
            }
            applyGameDirectoryInfo(info);
            if (callback != null) {
                callback.accept(info);
            }
        }, message -> {
            if (generation == directoryScanGeneration.get() && onError != null) {
                onError.accept(message);
            }
        });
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

    private void applyGameDirectoryInfo(GameDirectoryInfo info) {
        gameDirectoryInfo.set(info);
        if (launchSettings != null) {
            if (!info.directoryExists()) {
                // 保留当前选择，只让界面显示目录缺失。
            } else if (info.hasInstalledVersions()) {
                String currentInstanceId = launchSettings.selectedInstanceId();
                if (currentInstanceId == null || currentInstanceId.isBlank()
                        || !info.installedVersions().contains(currentInstanceId)) {
                    info.installedVersions().stream()
                            .min(newestVersionFirst)
                            .ifPresent(launchSettings::setSelectedInstanceId);
                }
            } else {
                launchSettings.setSelectedInstanceId("");
            }
        }
        if (onGameDirectoryInspected != null) {
            onGameDirectoryInspected.accept(info);
        }
    }
}
