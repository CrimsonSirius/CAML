package org.chs.camlauncher.front.controller;

import javafx.application.Platform;
import org.chs.camlauncher.backend.api.BackendStatus;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.instance.layout.GameDirectoryInfo;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.language.LanguageSnapshot;
import org.chs.camlauncher.backend.runtime.model.*;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.backend.settings.UpdateCheckMode;
import org.chs.camlauncher.backend.settings.WindowState;
import org.chs.camlauncher.backend.system.DeviceInfo;
import org.chs.camlauncher.backend.system.ProjectDependency;
import org.chs.camlauncher.backend.system.SystemInfo;
import org.chs.camlauncher.backend.system.SystemMemoryInfo;
import org.chs.camlauncher.backend.update.UpdateCheckResult;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.language.contract.LanguageFallbackMode;
import org.chs.camlauncher.language.contract.LanguageSelectionMode;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 设置页控制器：持久化设置、游戏位置检查和系统内存监视。
 */
public final class SettingsController {
    private final ControllerContext context;
    private final ScheduledExecutorService memoryExecutor =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "caml-memory-monitor");
                thread.setDaemon(true);
                return thread;
            });

    private volatile Consumer<SystemMemoryInfo> onSystemMemoryUpdated;
    private volatile Runnable onDownloadSourceSaved;
    private volatile Consumer<String> onSaveFailed;
    private volatile Runnable onSaveSucceeded;
    private volatile String failedSaveOperation;
    private ScheduledFuture<?> memoryMonitorFuture;

    SettingsController(ControllerContext context) {
        this.context = Objects.requireNonNull(context, "context");
    }

    public BackendStatus backendStatus() {
        return context.backend().status();
    }

    public SystemInfo systemInfo() {
        return context.settings().systemInfo();
    }

    public DeviceInfo deviceInfo() {
        return context.settings().deviceInfo();
    }

    public List<ProjectDependency> projectDependencies() {
        return context.settings().projectDependencies();
    }

    public int downloadConcurrency() {
        return context.downloads().downloadConcurrency();
    }

    public UpdateCheckMode updateCheckMode() {
        return context.settings().updateCheckMode();
    }

    public DownloadSourceMode downloadSourceMode() {
        return context.downloads().downloadSourceMode();
    }

    public String customDownloadApi() {
        return context.downloads().customDownloadApi();
    }

    public int archiveMaxEntries() {
        return context.downloads().archiveMaxEntries();
    }

    public long archiveMaxEntryMiB() {
        return context.downloads().archiveMaxEntryMiB();
    }

    public long archiveMaxTotalMiB() {
        return context.downloads().archiveMaxTotalMiB();
    }

    public AsyncTaskHandle<List<JavaCandidate>> scanJavaCandidates(
            Consumer<List<JavaCandidate>> onLoaded, Consumer<String> onError) {
        return context.runJava(UiText.tr("operation.scanJava"),
                () -> context.java().listJavaCandidates(), onLoaded, onError);
    }

    public AsyncTaskHandle<JavaCandidate> addManualJava(
            Path executable, Consumer<JavaCandidate> onAdded, Consumer<String> onError) {
        return context.runJava(UiText.tr("operation.addManualJava"),
                () -> context.java().addManualJavaPath(executable), onAdded, onError);
    }

    public AsyncTaskHandle<Void> setJavaDisabled(
            Path executable, boolean disabled, Runnable onDone, Consumer<String> onError) {
        return context.runJava(UiText.tr("operation.setJavaDisabled"),
                () -> {
                    context.java().setJavaDisabled(executable, disabled);
                    return null;
                },
                result -> onDone.run(), onError);
    }

    public List<JavaDistributionOption> javaDownloadDistributions() {
        return context.java().javaDownloadDistributions();
    }

    public AsyncTaskHandle<List<JavaDownloadOption>> listJavaDownloadOptions(
            String distributionId, JavaPackageType packageType,
            Consumer<List<JavaDownloadOption>> onLoaded, Consumer<String> onError) {
        return context.runMetadata(
                UiText.tr("operation.fetchJavaDownloadList", distributionId),
                () -> context.java().listJavaDownloadOptions(distributionId, packageType),
                onLoaded, onError);
    }

    public AsyncTaskHandle<JavaCandidate> downloadJava(
            JavaDownloadOption option, String name, DownloadListener listener,
            Consumer<JavaCandidate> onInstalled, Consumer<String> onError) {
        return context.runJava(UiText.tr("operation.downloadJava", option.javaVersion()),
                () -> context.java().downloadAndInstallJava(
                        option, name, listener, new org.chs.camlauncher.backend.download.DownloadCancellationToken()),
                onInstalled, onError);
    }

    public AsyncTaskHandle<Void> openJavaFolder(
            Path executable, Runnable onOpened, Consumer<String> onError) {
        return context.runJava(UiText.tr("operation.openJavaFolder"), () -> {
            context.java().openJavaFolder(executable);
            return null;
        }, ignored -> {
            if (onOpened != null) {
                onOpened.run();
            }
        }, onError);
    }

    public AsyncTaskHandle<Void> openProjectWebsite() {
        return context.runJava(UiText.tr("operation.openProjectWebsite"), () -> {
            context.settings().openProjectWebsite();
            return null;
        }, null, null);
    }

    public AsyncTaskHandle<UpdateCheckResult> checkForUpdate(
            Consumer<UpdateCheckResult> onChecked, Consumer<String> onError) {
        return context.runCheck(UiText.tr("operation.checkForUpdate"),
                () -> context.update().checkForUpdate(), onChecked, onError);
    }

    public void saveJavaSelectionAsync(JavaSelectionMode mode, Path selectedJavaPath) {
        save(UiText.tr("operation.saveJavaSelection"),
                () -> context.java().setJavaSelection(mode, selectedJavaPath));
    }

    public AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback) {
        return context.inspectGameDirectory(directory, callback);
    }

    public AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback, Consumer<String> onError) {
        return context.inspectGameDirectory(directory, callback, onError);
    }

    public AsyncTaskHandle<Boolean> checkDirectory(
            Path directory, Consumer<Boolean> callback, Consumer<String> onError) {
        return context.checkDirectory(directory, callback, onError);
    }

    /**
     * 异步保存最大内存，避免在 JavaFX Application Thread 上写文件。
     */
    public void saveMaxMemoryMbAsync(int maxMemoryMb) {
        save(UiText.tr("operation.saveMaxMemory"),
                () -> context.settings().setMaxMemoryMb(maxMemoryMb));
    }

    public AsyncTaskHandle<String> saveJvmArgumentsAsync(
            String arguments, Consumer<String> onSaved, Consumer<String> onError) {
        String normalized = arguments == null ? "" : arguments.trim();
        return context.runSettings(UiText.tr("operation.saveJvmArguments"), () -> {
            context.settings().setJvmArguments(normalized);
            return normalized;
        }, onSaved, onError);
    }

    /**
     * 异步保存游戏位置，避免在 JavaFX Application Thread 上写文件。
     */
    public void saveGameDirectoryAsync(Path gameDirectory) {
        saveGameDirectoryAsync(gameDirectory, null);
    }

    public void saveGameDirectoryAsync(Path gameDirectory, Runnable onSaved) {
        save(UiText.tr("operation.saveGameDirectory"),
                () -> context.settings().setGameDirectory(gameDirectory), onSaved);
    }

    /**
     * 持久化当前选择的实例，不要求用户先启动游戏。
     */
    public void saveLastInstanceAsync(String instanceId) {
        if (instanceId == null || instanceId.isBlank()) {
            return;
        }
        save(UiText.tr("operation.saveLastInstance"),
                () -> context.settings().setLastLaunchedInstanceId(instanceId));
    }

    /**
     * 添加游戏位置并切换当前目录，文件写入留在设置线程。
     */
    public AsyncTaskHandle<GameLocation> addGameLocationAsync(
            Path gameDirectory, String displayName,
            Consumer<GameLocation> onSaved, Consumer<String> onError) {
        return context.runSettings(UiText.tr("operation.addGameLocation"),
                () -> context.settings().addGameLocation(gameDirectory, displayName),
                onSaved, onError);
    }

    public AsyncTaskHandle<List<GameLocation>> loadGameLocationsAsync(
            Path defaultDirectory, Consumer<List<GameLocation>> onLoaded,
            Consumer<String> onError) {
        return context.runSettings(UiText.tr("operation.inspectGameDirectory"),
                () -> context.settings().gameLocations(defaultDirectory),
                onLoaded, onError);
    }

    public void saveWindowStateAsync(WindowState state) {
        Objects.requireNonNull(state, "state");
        context.executeSettings(UiText.tr("operation.saveWindowState"),
                () -> context.settings().saveWindowState(state));
    }

    /**
     * 异步保存版本隔离选择，避免在 JavaFX Application Thread 上写文件。
     */
    public void saveVersionIsolationAsync(boolean fullVersionIsolation) {
        save(UiText.tr("operation.saveVersionIsolation"),
                () -> context.settings().setVersionIsolationMode(fullVersionIsolation
                        ? VersionIsolationMode.FULL
                        : VersionIsolationMode.NONE));
    }

    public void saveUpdateCheckModeAsync(UpdateCheckMode mode) {
        Objects.requireNonNull(mode, "mode");
        save(UiText.tr("operation.saveUpdateCheckMode"),
                () -> context.settings().setUpdateCheckMode(mode));
    }

    public void saveAutoGameLanguageAsync(boolean enabled) {
        save(UiText.tr("operation.saveAutoGameLanguage"),
                () -> context.settings().setAutoGameLanguage(enabled));
    }

    /**
     * 异步保存下载并发数，并立即更新后端下载器。
     */
    public void saveDownloadConcurrencyAsync(int downloadConcurrency) {
        save(UiText.tr("operation.saveDownloadConcurrency"),
                () -> context.downloads().setDownloadConcurrency(downloadConcurrency));
    }

    public void saveDownloadSourceAsync(DownloadSourceMode mode, String customApi) {
        save(UiText.tr("operation.saveDownloadSource"),
                () -> context.downloads().setDownloadSource(mode, customApi),
                () -> {
                    Runnable listener = onDownloadSourceSaved;
                    if (listener != null) {
                        listener.run();
                    }
                });
    }

    public void saveArchiveExtractionLimitsAsync(int maxEntries, long maxEntryMiB,
                                                 long maxTotalMiB) {
        save(UiText.tr("operation.saveArchiveExtractionLimits"),
                () -> context.downloads().setArchiveExtractionLimits(
                        maxEntries, maxEntryMiB, maxTotalMiB));
    }

    /**
     * 异步保存主题选择，确保关闭启动器时也能等待写入完成。
     */
    public void saveThemeAsync(String themeId) {
        Objects.requireNonNull(themeId, "themeId");
        save(UiText.tr("operation.saveTheme"),
                () -> context.settings().selectTheme(themeId));
    }

    /**
     * 在设置线程完成语言持久化与重载，成功后把快照切回 JavaFX 线程。
     */
    public AsyncTaskHandle<LanguageSnapshot> switchLanguageAsync(
            LanguageSelectionMode mode, String locale,
            Consumer<LanguageSnapshot> onLoaded, Consumer<String> onError) {
        String operation = UiText.tr("operation.saveLanguage");
        return context.runSettings(operation,
                () -> context.settings().setLanguage(mode, locale),
                snapshot -> {
                    notifySaveSucceeded(operation);
                    if (onLoaded != null) {
                        onLoaded.accept(snapshot);
                    }
                },
                message -> {
                    notifySaveFailed(operation, message);
                    if (onError != null) {
                        onError.accept(message);
                    }
                });
    }

    public AsyncTaskHandle<LanguageSnapshot> switchLanguageFallbackAsync(
            LanguageFallbackMode mode, String locale,
            Consumer<LanguageSnapshot> onLoaded, Consumer<String> onError) {
        String operation = UiText.tr("operation.saveLanguageFallback");
        return context.runSettings(operation,
                () -> context.settings().setLanguageFallback(mode, locale),
                snapshot -> {
                    notifySaveSucceeded(operation);
                    if (onLoaded != null) {
                        onLoaded.accept(snapshot);
                    }
                },
                message -> {
                    notifySaveFailed(operation, message);
                    if (onError != null) {
                        onError.accept(message);
                    }
                });
    }

    public void setOnDownloadSourceSaved(Runnable listener) {
        onDownloadSourceSaved = listener;
    }

    public void setOnSaveFailed(Consumer<String> listener) {
        onSaveFailed = listener;
    }

    public void setOnSaveSucceeded(Runnable listener) {
        onSaveSucceeded = listener;
    }

    private void save(String operation, ControllerContext.IoAction action) {
        save(operation, action, null);
    }

    private void save(String operation, ControllerContext.IoAction action, Runnable onSaved) {
        context.executeSettings(operation, action,
                () -> {
                    notifySaveSucceeded(operation);
                    if (onSaved != null) {
                        onSaved.run();
                    }
                },
                message -> notifySaveFailed(operation, message));
    }

    private void notifySaveSucceeded(String operation) {
        if (!Objects.equals(failedSaveOperation, operation)) {
            return;
        }
        failedSaveOperation = null;
        Runnable listener = onSaveSucceeded;
        if (listener != null) {
            listener.run();
        }
    }

    private void notifySaveFailed(String operation, String message) {
        failedSaveOperation = operation;
        Consumer<String> listener = onSaveFailed;
        if (listener != null) {
            listener.accept(UiText.tr("log.error.operationFailed", operation, message));
        }
    }

    /**
     * 每 500ms 读取一次系统内存，并立即在 JavaFX 线程刷新监听者。
     */
    public void setOnSystemMemoryUpdated(Consumer<SystemMemoryInfo> listener) {
        onSystemMemoryUpdated = listener;
    }

    public synchronized void startMemoryMonitor() {
        if (memoryMonitorFuture != null && !memoryMonitorFuture.isCancelled()) {
            return;
        }
        memoryMonitorFuture = memoryExecutor.scheduleAtFixedRate(() -> {
            SystemMemoryInfo memory = context.settings().systemMemory();
            Consumer<SystemMemoryInfo> current = onSystemMemoryUpdated;
            if (current != null) {
                Platform.runLater(() -> current.accept(memory));
            }
        }, 0, 500, TimeUnit.MILLISECONDS);
    }

    public synchronized void stopMemoryMonitor() {
        if (memoryMonitorFuture != null) {
            memoryMonitorFuture.cancel(false);
            memoryMonitorFuture = null;
        }
    }

    void shutdown() {
        stopMemoryMonitor();
        memoryExecutor.shutdownNow();
    }
}
