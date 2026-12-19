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

import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
    private ScanOperation activeScan;
    private boolean disposed;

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
        return inspectSharedDirectory(directory, null, null, false);
    }

    /**
     * 主页表单专用的目录扫描：先更新选择状态，再通知 View 刷新展示。
     */
    AsyncTaskHandle<GameDirectoryInfo> inspectHomeDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback, Consumer<String> onError) {
        return inspectSharedDirectory(directory, callback, onError, false);
    }

    void onInstanceInstalled(Path installedGameDirectory, String instanceId) {
        if (disposed) {
            return;
        }
        LaunchSettings settings = launchSettings;
        if (settings == null || instanceId == null || instanceId.isBlank()) {
            return;
        }
        Path installed = normalize(installedGameDirectory);
        Path current = normalize(settings.gameDirectory());
        if (installed == null || current == null || !installed.equals(current)) {
            return;
        }
        cancelActiveOperation();
        scanGuard.invalidate();
        gameDirectoryInfo.set(null);
        boolean preserveSelection = instanceId.equals(settings.selectedInstanceId());
        inspectSharedDirectory(current, null, null, preserveSelection);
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
            Path directory, Consumer<GameDirectoryInfo> callback, Consumer<String> onError,
            boolean preserveSelection) {
        if (disposed) {
            return AsyncTaskHandle.cancelled();
        }
        cancelActiveOperation();
        ScanOperation operation = new ScanOperation(
                scanGuard.next(),
                normalize(directory),
                launchSettings,
                launchSettings == null ? null : launchSettings.selectedInstanceId(),
                callback,
                onError,
                preserveSelection
        );
        activeScan = operation;
        operation.start();
        return operation.handle();
    }

    void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        scanGuard.invalidate();
        cancelActiveOperation();
    }

    private void cancelActiveOperation() {
        ScanOperation current = activeScan;
        activeScan = null;
        if (current != null) {
            current.cancelInternal();
        }
    }

    private boolean applyGameDirectoryInfo(GameDirectoryInfo info, LaunchSettings settings,
                                           boolean preserveSelection, ScanOperation operation) {
        gameDirectoryInfo.set(info);
        if (!operation.canPublish()) {
            return false;
        }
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
                    if (!operation.canPublish()) {
                        return false;
                    }
                }
            } else {
                settings.setSelectedInstanceId("");
                if (!operation.canPublish()) {
                    return false;
                }
            }
        }
        if (onGameDirectoryInspected != null) {
            if (!operation.canPublish()) {
                return false;
            }
            onGameDirectoryInspected.accept(info);
        }
        return operation.canPublish();
    }

    private static Path normalize(Path path) {
        return path == null ? null : path.toAbsolutePath().normalize();
    }

    private final class ScanOperation implements Future<GameDirectoryInfo> {
        private final long generation;
        private final Path directory;
        private final LaunchSettings settings;
        private final String selectedInstanceId;
        private final Consumer<GameDirectoryInfo> callback;
        private final Consumer<String> onError;
        private final boolean preserveSelection;
        private final CompletableFuture<GameDirectoryInfo> completion;
        private final AsyncTaskHandle<GameDirectoryInfo> handle;
        private AsyncTaskHandle<GameDirectoryInfo> activeHandle;
        private boolean refreshed;
        private boolean terminal;

        private ScanOperation(long generation, Path directory, LaunchSettings settings,
                              String selectedInstanceId,
                              Consumer<GameDirectoryInfo> callback,
                              Consumer<String> onError,
                              boolean preserveSelection) {
            this.generation = generation;
            this.directory = directory;
            this.settings = settings;
            this.selectedInstanceId = selectedInstanceId;
            this.callback = callback;
            this.onError = onError;
            this.preserveSelection = preserveSelection;
            this.completion = new CompletableFuture<>();
            this.handle = new AsyncTaskHandle<>(completion, this);
        }

        private AsyncTaskHandle<GameDirectoryInfo> handle() {
            return handle;
        }

        private void start() {
            submitPhysical();
        }

        private void submitPhysical() {
            if (terminal) {
                return;
            }
            AsyncTaskHandle<GameDirectoryInfo> physical;
            try {
                physical = context.inspectGameDirectory(
                        directory, this::acceptInfo, this::acceptError);
            } catch (RuntimeException | Error e) {
                abort(e);
                throw e;
            }
            activeHandle = physical;
            if (terminal) {
                physical.cancel();
                return;
            }
            if (physical.isCancelled()) {
                cancelInternal();
            }
        }

        private void acceptInfo(GameDirectoryInfo info) {
            if (terminal) {
                return;
            }
            activeHandle = null;
            if (!isCurrent() || info == null || directory == null
                    || !directory.equals(normalize(info.directory()))) {
                complete(info);
                return;
            }
            String selectedNow = settings == null ? null : settings.selectedInstanceId();
            boolean selectionChanged = !Objects.equals(selectedNow, selectedInstanceId);
            if (!refreshed && selectionChanged && selectedNow != null && !selectedNow.isBlank()
                    && !info.installedVersions().contains(selectedNow)) {
                refreshed = true;
                submitPhysical();
                return;
            }
            try {
                if (!applyGameDirectoryInfo(
                        info, settings, preserveSelection || selectionChanged, this)) {
                    return;
                }
                if (!canPublish()) {
                    return;
                }
                if (callback != null) {
                    callback.accept(info);
                }
                if (!canPublish()) {
                    return;
                }
                complete(info);
            } catch (RuntimeException | Error e) {
                abort(e);
                throw e;
            }
        }

        private void acceptError(String message) {
            if (terminal) {
                return;
            }
            activeHandle = null;
            if (!isCurrent()) {
                fail(message);
                return;
            }
            try {
                if (onError != null) {
                    onError.accept(message);
                }
            } catch (RuntimeException | Error e) {
                abort(e);
                throw e;
            }
            fail(message);
        }

        private boolean isCurrent() {
            if (!scanGuard.isCurrent(generation) || settings != launchSettings
                    || directory == null) {
                return false;
            }
            if (settings == null) {
                return launchSettings == null;
            }
            Path currentDirectory = settings.gameDirectory();
            return currentDirectory != null
                    && directory.equals(normalize(currentDirectory));
        }

        private boolean canPublish() {
            if (terminal) {
                return false;
            }
            if (disposed || activeScan != this || !isCurrent()) {
                cancelInternal();
                return false;
            }
            return true;
        }

        private void complete(GameDirectoryInfo info) {
            if (terminal) {
                return;
            }
            terminal = true;
            activeHandle = null;
            if (activeScan == this) {
                activeScan = null;
            }
            completion.complete(info);
        }

        private void fail(String message) {
            if (terminal) {
                return;
            }
            terminal = true;
            activeHandle = null;
            if (activeScan == this) {
                activeScan = null;
            }
            completion.completeExceptionally(new IOException(
                    message == null ? "Directory scan failed" : message));
        }

        private void abort(Throwable failure) {
            if (terminal) {
                return;
            }
            terminal = true;
            AsyncTaskHandle<GameDirectoryInfo> physical = activeHandle;
            activeHandle = null;
            if (activeScan == this) {
                activeScan = null;
            }
            completion.completeExceptionally(failure);
            if (physical != null) {
                physical.cancel();
            }
        }

        private boolean cancelInternal() {
            if (terminal) {
                return false;
            }
            terminal = true;
            AsyncTaskHandle<GameDirectoryInfo> physical = activeHandle;
            activeHandle = null;
            if (activeScan == this) {
                activeScan = null;
            }
            completion.cancel(false);
            if (physical != null) {
                physical.cancel();
            }
            return true;
        }

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            return cancelInternal();
        }

        @Override
        public boolean isCancelled() {
            return completion.isCancelled();
        }

        @Override
        public boolean isDone() {
            return completion.isDone();
        }

        @Override
        public GameDirectoryInfo get() throws InterruptedException, ExecutionException {
            return completion.get();
        }

        @Override
        public GameDirectoryInfo get(long timeout, TimeUnit unit)
                throws InterruptedException, ExecutionException, TimeoutException {
            return completion.get(timeout, unit);
        }
    }
}
