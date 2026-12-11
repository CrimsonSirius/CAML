package org.chs.camlauncher.front.viewmodel;

import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import org.chs.camlauncher.backend.api.BackendSettings;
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
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.language.contract.LanguageFallbackMode;
import org.chs.camlauncher.language.contract.LanguageSelectionMode;
import org.chs.camlauncher.version.update.UpdateCheckResult;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 设置页 ViewModel：持久化设置、游戏位置检查和系统内存监视。
 *
 * <p>保留后端 facade 的命令方法，并把设置页需要的无副作用校验与 Java 候选选择规则集中到这里。
 * 本类不依赖 Scene/Stage/View。</p>
 */
public class SettingsViewModel {
    private final ObjectProperty<SettingsSection> section =
            new SimpleObjectProperty<>(this, "section", SettingsSection.GAME);
    private final FrontendServices services;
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
    private volatile LaunchSettings launchSettings;
    private Object memoryMonitorOwner;
    private ScheduledFuture<?> memoryMonitorFuture;

    public SettingsViewModel(FrontendServices services) {
        this.services = Objects.requireNonNull(services, "services");
    }

    public void bindLaunchSettings(LaunchSettings launchSettings) {
        this.launchSettings = Objects.requireNonNull(launchSettings, "launchSettings");
    }

    public ObjectProperty<SettingsSection> sectionProperty() {
        return section;
    }

    public SettingsSection section() {
        return section.get();
    }

    public void showSection(SettingsSection section) {
        this.section.set(section == null ? SettingsSection.GAME : section);
    }

    public BackendStatus backendStatus() {
        return services.backend().status();
    }

    public SystemInfo systemInfo() {
        return services.settings().systemInfo();
    }

    public DeviceInfo deviceInfo() {
        return services.settings().deviceInfo();
    }

    public List<ProjectDependency> projectDependencies() {
        return services.settings().projectDependencies();
    }

    public int downloadConcurrency() {
        return services.downloads().downloadConcurrency();
    }

    public UpdateCheckMode updateCheckMode() {
        return services.settings().updateCheckMode();
    }

    public DownloadSourceMode downloadSourceMode() {
        return services.downloads().downloadSourceMode();
    }

    public String customDownloadApi() {
        return services.downloads().customDownloadApi();
    }

    public int archiveMaxEntries() {
        return services.downloads().archiveMaxEntries();
    }

    public long archiveMaxEntryMiB() {
        return services.downloads().archiveMaxEntryMiB();
    }

    public long archiveMaxTotalMiB() {
        return services.downloads().archiveMaxTotalMiB();
    }

    public AsyncTaskHandle<List<JavaCandidate>> scanJavaCandidates(
            Consumer<List<JavaCandidate>> onLoaded, Consumer<String> onError) {
        return services.runJava(UiText.tr("operation.scanJava"),
                () -> services.java().listJavaCandidates(), onLoaded, onError);
    }

    public AsyncTaskHandle<JavaCandidate> addManualJava(
            Path executable, Consumer<JavaCandidate> onAdded, Consumer<String> onError) {
        return services.runJava(UiText.tr("operation.addManualJava"),
                () -> services.java().addManualJavaPath(executable), onAdded, onError);
    }

    public AsyncTaskHandle<Void> setJavaDisabled(
            Path executable, boolean disabled, Runnable onDone, Consumer<String> onError) {
        return services.runJava(UiText.tr("operation.setJavaDisabled"),
                () -> {
                    services.java().setJavaDisabled(executable, disabled);
                    return null;
                },
                result -> onDone.run(), onError);
    }

    public List<JavaDistributionOption> javaDownloadDistributions() {
        return services.java().javaDownloadDistributions();
    }

    public AsyncTaskHandle<List<JavaDownloadOption>> listJavaDownloadOptions(
            String distributionId, JavaPackageType packageType,
            Consumer<List<JavaDownloadOption>> onLoaded, Consumer<String> onError) {
        return services.runMetadata(
                UiText.tr("operation.fetchJavaDownloadList", distributionId),
                () -> services.java().listJavaDownloadOptions(distributionId, packageType),
                onLoaded, onError);
    }

    public AsyncTaskHandle<JavaCandidate> downloadJava(
            JavaDownloadOption option, String name, DownloadListener listener,
            Consumer<JavaCandidate> onInstalled, Consumer<String> onError) {
        return services.runJava(UiText.tr("operation.downloadJava", option.javaVersion()),
                () -> services.java().downloadAndInstallJava(
                        option, name, listener,
                        new org.chs.camlauncher.backend.download.DownloadCancellationToken()),
                onInstalled, onError);
    }

    public AsyncTaskHandle<Void> openJavaFolder(
            Path executable, Runnable onOpened, Consumer<String> onError) {
        return services.runJava(UiText.tr("operation.openJavaFolder"), () -> {
            services.java().openJavaFolder(executable);
            return null;
        }, ignored -> {
            if (onOpened != null) {
                onOpened.run();
            }
        }, onError);
    }

    public AsyncTaskHandle<Void> openProjectWebsite() {
        return services.runJava(UiText.tr("operation.openProjectWebsite"), () -> {
            services.settings().openProjectWebsite();
            return null;
        }, null, null);
    }

    public AsyncTaskHandle<UpdateCheckResult> checkForUpdate(
            Consumer<UpdateCheckResult> onChecked, Consumer<String> onError) {
        return services.runCheck(UiText.tr("operation.checkForUpdate"),
                () -> services.update().checkForUpdate(), onChecked, onError);
    }

    public void saveJavaSelectionAsync(JavaSelectionMode mode, Path selectedJavaPath) {
        LaunchSettings settings = launchSettings;
        if (settings == null) {
            return;
        }
        JavaSelectionMode previousMode = settings.javaSelectionMode();
        Path previousPath = settings.selectedJavaPath();
        settings.setJavaSelectionMode(mode);
        settings.setSelectedJavaPath(selectedJavaPath);
        saveWithRollback(UiText.tr("operation.saveJavaSelection"),
                () -> services.java().setJavaSelection(mode, selectedJavaPath),
                () -> {
                    if (settings.javaSelectionMode() == mode
                            && Objects.equals(settings.selectedJavaPath(), selectedJavaPath)) {
                        settings.setJavaSelectionMode(previousMode);
                        settings.setSelectedJavaPath(previousPath);
                    }
                });
    }

    public void clearJavaSelectionIfDisabled(Path executable, boolean disabled) {
        if (launchSettings != null && disabled && samePath(launchSettings.selectedJavaPath(), executable)) {
            saveJavaSelectionAsync(JavaSelectionMode.AUTO, null);
        }
    }

    public AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback) {
        return services.inspectGameDirectory(directory, callback);
    }

    public AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback, Consumer<String> onError) {
        return services.inspectGameDirectory(directory, callback, onError);
    }

    public AsyncTaskHandle<Boolean> checkDirectory(
            Path directory, Consumer<Boolean> callback, Consumer<String> onError) {
        return services.checkDirectory(directory, callback, onError);
    }

    /**
     * 异步保存最大内存，避免在 JavaFX Application Thread 上写文件。
     */
    public void saveMaxMemoryMbAsync(int maxMemoryMb) {
        LaunchSettings settings = launchSettings;
        if (settings == null) {
            return;
        }
        int previous = settings.maxMemoryMb();
        settings.setMaxMemoryMb(maxMemoryMb);
        saveWithRollback(UiText.tr("operation.saveMaxMemory"),
                () -> services.settings().setMaxMemoryMb(maxMemoryMb),
                () -> {
                    if (settings.maxMemoryMb() == maxMemoryMb) {
                        settings.setMaxMemoryMb(previous);
                    }
                });
    }

    public AsyncTaskHandle<String> saveJvmArgumentsAsync(
            String arguments, Consumer<String> onSaved, Consumer<String> onError) {
        String normalized = arguments == null ? "" : arguments.trim();
        LaunchSettings settings = launchSettings;
        String previous = settings == null ? "" : settings.jvmArguments();
        if (settings != null) {
            settings.setJvmArguments(normalized);
        }
        return services.runSettings(UiText.tr("operation.saveJvmArguments"), () -> {
            services.settings().setJvmArguments(normalized);
            return normalized;
        }, onSaved, message -> {
            if (settings != null && Objects.equals(settings.jvmArguments(), normalized)) {
                settings.setJvmArguments(previous);
            }
            if (onError != null) {
                onError.accept(message);
            }
        });
    }

    /**
     * 异步保存游戏位置，避免在 JavaFX Application Thread 上写文件。
     */
    public void saveGameDirectoryAsync(Path gameDirectory) {
        saveGameDirectoryAsync(gameDirectory, null);
    }

    public void saveGameDirectoryAsync(Path gameDirectory, Runnable onSaved) {
        save(UiText.tr("operation.saveGameDirectory"),
                () -> services.settings().setGameDirectory(gameDirectory), onSaved);
    }

    /**
     * 持久化当前选择的实例，不要求用户先启动游戏。
     */
    public void saveLastInstanceAsync(String instanceId) {
        if (instanceId == null || instanceId.isBlank()) {
            return;
        }
        save(UiText.tr("operation.saveLastInstance"),
                () -> services.settings().setLastLaunchedInstanceId(instanceId));
    }

    /**
     * 添加游戏位置并切换当前目录，文件写入留在设置线程。
     */
    public AsyncTaskHandle<GameLocation> addGameLocationAsync(
            Path gameDirectory, String displayName,
            Consumer<GameLocation> onSaved, Consumer<String> onError) {
        return services.runSettings(UiText.tr("operation.addGameLocation"),
                () -> services.settings().addGameLocation(gameDirectory, displayName),
                onSaved, onError);
    }

    public AsyncTaskHandle<List<GameLocation>> loadGameLocationsAsync(
            Path defaultDirectory, Consumer<List<GameLocation>> onLoaded,
            Consumer<String> onError) {
        return services.runSettings(UiText.tr("operation.inspectGameDirectory"),
                () -> services.settings().gameLocations(defaultDirectory),
                onLoaded, onError);
    }

    public void saveWindowStateAsync(WindowState state) {
        Objects.requireNonNull(state, "state");
        services.executeSettings(UiText.tr("operation.saveWindowState"),
                () -> services.settings().saveWindowState(state));
    }

    /**
     * 异步保存版本隔离选择，避免在 JavaFX Application Thread 上写文件。
     */
    public void saveVersionIsolationAsync(boolean fullVersionIsolation) {
        LaunchSettings settings = launchSettings;
        if (settings == null) {
            return;
        }
        boolean previous = settings.fullVersionIsolation();
        settings.setFullVersionIsolation(fullVersionIsolation);
        saveWithRollback(UiText.tr("operation.saveVersionIsolation"),
                () -> services.settings().setVersionIsolationMode(fullVersionIsolation
                        ? VersionIsolationMode.FULL
                        : VersionIsolationMode.NONE),
                () -> {
                    if (settings.fullVersionIsolation() == fullVersionIsolation) {
                        settings.setFullVersionIsolation(previous);
                    }
                });
    }

    public void saveUpdateCheckModeAsync(UpdateCheckMode mode) {
        Objects.requireNonNull(mode, "mode");
        save(UiText.tr("operation.saveUpdateCheckMode"),
                () -> services.settings().setUpdateCheckMode(mode));
    }

    public void saveAutoGameLanguageAsync(boolean enabled) {
        LaunchSettings settings = launchSettings;
        if (settings == null) {
            return;
        }
        boolean previous = settings.autoGameLanguage();
        settings.setAutoGameLanguage(enabled);
        saveWithRollback(UiText.tr("operation.saveAutoGameLanguage"),
                () -> services.settings().setAutoGameLanguage(enabled),
                () -> {
                    if (settings.autoGameLanguage() == enabled) {
                        settings.setAutoGameLanguage(previous);
                    }
                });
    }

    /**
     * 异步保存下载并发数，并立即更新后端下载器。
     */
    public void saveDownloadConcurrencyAsync(int downloadConcurrency) {
        save(UiText.tr("operation.saveDownloadConcurrency"),
                () -> services.downloads().setDownloadConcurrency(downloadConcurrency));
    }

    public void saveDownloadSourceAsync(DownloadSourceMode mode, String customApi) {
        String normalizedApi = customApi == null ? "" : customApi.trim();
        save(UiText.tr("operation.saveDownloadSource"),
                () -> services.downloads().setDownloadSource(mode, normalizedApi),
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
                () -> services.downloads().setArchiveExtractionLimits(
                        maxEntries, maxEntryMiB, maxTotalMiB));
    }

    /**
     * 异步保存主题选择，确保关闭启动器时也能等待写入完成。
     */
    public void saveThemeAsync(String themeId) {
        Objects.requireNonNull(themeId, "themeId");
        save(UiText.tr("operation.saveTheme"),
                () -> services.settings().selectTheme(themeId));
    }

    /**
     * 在设置线程完成语言持久化与重载，成功后把快照切回 JavaFX 线程。
     */
    public AsyncTaskHandle<LanguageSnapshot> switchLanguageAsync(
            LanguageSelectionMode mode, String locale,
            Consumer<LanguageSnapshot> onLoaded, Consumer<String> onError) {
        String operation = UiText.tr("operation.saveLanguage");
        return services.runSettings(operation,
                () -> services.settings().setLanguage(mode, locale),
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
        return services.runSettings(operation,
                () -> services.settings().setLanguageFallback(mode, locale),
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

    public void clearOnSystemMemoryUpdated(Consumer<SystemMemoryInfo> listener) {
        if (onSystemMemoryUpdated == listener) {
            onSystemMemoryUpdated = null;
        }
    }

    public void clearOnSaveFailed(Consumer<String> listener) {
        if (onSaveFailed == listener) {
            onSaveFailed = null;
        }
    }

    public void clearOnSaveSucceeded(Runnable listener) {
        if (onSaveSucceeded == listener) {
            onSaveSucceeded = null;
        }
    }

    private void save(String operation, FrontendServices.IoAction action) {
        save(operation, action, null);
    }

    private void save(String operation, FrontendServices.IoAction action, Runnable onSaved) {
        services.executeSettings(operation, action,
                () -> {
                    notifySaveSucceeded(operation);
                    if (onSaved != null) {
                        onSaved.run();
                    }
                },
                message -> notifySaveFailed(operation, message));
    }

    private void saveWithRollback(String operation, FrontendServices.IoAction action,
                                  Runnable rollback) {
        services.executeSettings(operation, action,
                () -> notifySaveSucceeded(operation),
                message -> {
                    rollback.run();
                    notifySaveFailed(operation, message);
                });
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
        startMemoryMonitor(this);
    }

    public synchronized void startMemoryMonitor(Object owner) {
        memoryMonitorOwner = owner;
        if (memoryMonitorFuture != null && !memoryMonitorFuture.isCancelled()) {
            return;
        }
        memoryMonitorFuture = memoryExecutor.scheduleAtFixedRate(() -> {
            SystemMemoryInfo memory = services.settings().systemMemory();
            Consumer<SystemMemoryInfo> current = onSystemMemoryUpdated;
            if (current != null) {
                Platform.runLater(() -> current.accept(memory));
            }
        }, 0, 500, TimeUnit.MILLISECONDS);
    }

    public synchronized void stopMemoryMonitor() {
        memoryMonitorOwner = null;
        stopMemoryMonitorInternal();
    }

    public synchronized void stopMemoryMonitor(Object owner) {
        if (memoryMonitorOwner != owner) {
            return;
        }
        memoryMonitorOwner = null;
        stopMemoryMonitorInternal();
    }

    private void stopMemoryMonitorInternal() {
        if (memoryMonitorFuture != null) {
            memoryMonitorFuture.cancel(false);
            memoryMonitorFuture = null;
        }
    }

    public void shutdown() {
        stopMemoryMonitor();
        memoryExecutor.shutdownNow();
    }

    public static int normalizeDownloadConcurrency(int concurrency) {
        return Math.max(BackendSettings.MIN_DOWNLOAD_CONCURRENCY,
                Math.min(BackendSettings.MAX_DOWNLOAD_CONCURRENCY, concurrency));
    }

    /**
     * 校验归档限制输入；非法输入返回 {@code null}，由 View 展示统一提示。
     */
    public static ArchiveLimits parseArchiveLimits(String entriesText, String entrySizeText,
                                                   String totalSizeText) {
        try {
            int entries = Integer.parseInt(trim(entriesText));
            long entryMiB = Long.parseLong(trim(entrySizeText));
            long totalMiB = Long.parseLong(trim(totalSizeText));
            if (entries < BackendSettings.MIN_ARCHIVE_MAX_ENTRIES
                    || entries > BackendSettings.MAX_ARCHIVE_MAX_ENTRIES
                    || entryMiB < BackendSettings.MIN_ARCHIVE_SIZE_MIB
                    || entryMiB > BackendSettings.MAX_ARCHIVE_SIZE_MIB
                    || totalMiB < entryMiB
                    || totalMiB > BackendSettings.MAX_ARCHIVE_SIZE_MIB) {
                return null;
            }
            return new ArchiveLimits(entries, entryMiB, totalMiB);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static List<JavaCandidate> sortedJavaCandidates(List<JavaCandidate> candidates) {
        List<JavaCandidate> sorted = new ArrayList<>(candidates);
        sorted.sort(Comparator
                .comparing(JavaCandidate::available).reversed()
                .thenComparing(Comparator.comparingInt(JavaCandidate::majorVersion).reversed())
                .thenComparing(candidate -> candidate.executable().toString()));
        return sorted;
    }

    /**
     * 下拉框只展示未禁用的 Java；排序规则与 Java 管理页一致。
     */
    public static List<JavaCandidate> selectableJavaCandidates(List<JavaCandidate> candidates) {
        return sortedJavaCandidates(candidates.stream()
                .filter(candidate -> !candidate.disabled())
                .toList());
    }

    public static JavaCandidate javaCandidateByPath(List<JavaCandidate> candidates, Path path) {
        if (path == null || candidates == null) {
            return null;
        }
        return candidates.stream()
                .filter(candidate -> samePath(candidate.executable(), path))
                .findFirst()
                .orElse(null);
    }

    public static JavaCandidate preferredJavaCandidate(List<JavaCandidate> candidates, Path path) {
        JavaCandidate saved = javaCandidateByPath(candidates, path);
        if (saved != null) {
            return saved;
        }
        return candidates.stream()
                .filter(JavaCandidate::available)
                .findFirst()
                .orElse(null);
    }

    public static boolean samePath(Path left, Path right) {
        return left != null && right != null
                && left.toAbsolutePath().normalize().equals(right.toAbsolutePath().normalize());
    }

    /**
     * 禁用的 Java 恰好是当前手动选项时，回退到自动选择。
     */
    public static void clearJavaSelectionIfDisabled(LaunchSettings launchSettings,
                                                    Path executable, boolean disabled) {
        if (disabled && samePath(launchSettings.selectedJavaPath(), executable)) {
            launchSettings.setJavaSelectionMode(JavaSelectionMode.AUTO);
            launchSettings.setSelectedJavaPath(null);
        }
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    public record ArchiveLimits(int maxEntries, long maxEntryMiB, long maxTotalMiB) {
    }
}
