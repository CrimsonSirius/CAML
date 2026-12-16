package org.chs.camlauncher.front.viewmodel.settings;

import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import org.chs.camlauncher.backend.api.BackendSettings;
import org.chs.camlauncher.backend.api.BackendStatus;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.instance.layout.GameDirectoryInfo;
import org.chs.camlauncher.backend.language.LanguageSnapshot;
import org.chs.camlauncher.backend.runtime.model.JavaCandidate;
import org.chs.camlauncher.backend.runtime.model.JavaDistributionOption;
import org.chs.camlauncher.backend.runtime.model.JavaDownloadOption;
import org.chs.camlauncher.backend.runtime.model.JavaPackageType;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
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
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.backend.language.contract.LanguageFallbackMode;
import org.chs.camlauncher.backend.language.contract.LanguageSelectionMode;
import org.chs.camlauncher.backend.update.UpdateCheckResult;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 设置页 ViewModel：页面状态、后端查询和设置协作类的组合入口。
 *
 * <p>保留后端 facade 的命令方法，并把设置页需要的无副作用校验与 Java 候选选择规则集中到这里。
 * 本类不依赖 Scene/Stage/View。</p>
 */
public class SettingsViewModel {
    private final ObjectProperty<SettingsSection> section =
            new SimpleObjectProperty<>(this, "section", SettingsSection.GAME);
    private final FrontendServices services;
    private final SettingsSaveSupport saves;
    private final SettingsMemoryMonitor memoryMonitor;
    private final JavaSettingsViewModel javaSettings;
    private final GameLocationSettingsViewModel gameLocations;
    private final GeneralSettingsViewModel generalSettings;
    private volatile LaunchSettings launchSettings;

    public SettingsViewModel(FrontendServices services) {
        this.services = Objects.requireNonNull(services, "services");
        this.saves = new SettingsSaveSupport(services);
        this.memoryMonitor = new SettingsMemoryMonitor(services);
        this.javaSettings = new JavaSettingsViewModel(services, () -> launchSettings, saves);
        this.gameLocations = new GameLocationSettingsViewModel(
                services, () -> launchSettings, saves);
        this.generalSettings = new GeneralSettingsViewModel(
                services, () -> launchSettings, saves);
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
        return javaSettings.scanJavaCandidates(onLoaded, onError);
    }

    public AsyncTaskHandle<JavaCandidate> addManualJava(
            Path executable, Consumer<JavaCandidate> onAdded, Consumer<String> onError) {
        return javaSettings.addManualJava(executable, onAdded, onError);
    }

    public AsyncTaskHandle<Void> setJavaDisabled(
            Path executable, boolean disabled, Runnable onDone, Consumer<String> onError) {
        return javaSettings.setJavaDisabled(executable, disabled, onDone, onError);
    }

    public List<JavaDistributionOption> javaDownloadDistributions() {
        return javaSettings.javaDownloadDistributions();
    }

    public AsyncTaskHandle<List<JavaDownloadOption>> listJavaDownloadOptions(
            String distributionId, JavaPackageType packageType,
            Consumer<List<JavaDownloadOption>> onLoaded, Consumer<String> onError) {
        return javaSettings.listJavaDownloadOptions(
                distributionId, packageType, onLoaded, onError);
    }

    public AsyncTaskHandle<JavaCandidate> downloadJava(
            JavaDownloadOption option, String name, DownloadListener listener,
            Consumer<JavaCandidate> onInstalled, Consumer<String> onError) {
        return javaSettings.downloadJava(option, name, listener, onInstalled, onError);
    }

    public AsyncTaskHandle<Void> openJavaFolder(
            Path executable, Runnable onOpened, Consumer<String> onError) {
        return javaSettings.openJavaFolder(executable, onOpened, onError);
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
        javaSettings.saveJavaSelectionAsync(mode, selectedJavaPath);
    }

    public void clearJavaSelectionIfDisabled(Path executable, boolean disabled) {
        javaSettings.clearJavaSelectionIfDisabled(executable, disabled);
    }

    public AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback) {
        return gameLocations.inspectGameDirectory(directory, callback);
    }

    public AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback, Consumer<String> onError) {
        return gameLocations.inspectGameDirectory(directory, callback, onError);
    }

    public AsyncTaskHandle<Boolean> checkDirectory(
            Path directory, Consumer<Boolean> callback, Consumer<String> onError) {
        return gameLocations.checkDirectory(directory, callback, onError);
    }

    public void saveMaxMemoryMbAsync(int maxMemoryMb) {
        generalSettings.saveMaxMemoryMbAsync(maxMemoryMb);
    }

    public AsyncTaskHandle<String> saveJvmArgumentsAsync(
            String arguments, Consumer<String> onSaved, Consumer<String> onError) {
        return generalSettings.saveJvmArgumentsAsync(arguments, onSaved, onError);
    }

    public void saveGameDirectoryAsync(Path gameDirectory) {
        gameLocations.saveGameDirectoryAsync(gameDirectory);
    }

    public void saveGameDirectoryAsync(Path gameDirectory, Runnable onSaved) {
        gameLocations.saveGameDirectoryAsync(gameDirectory, onSaved);
    }

    public void saveLastInstanceAsync(String instanceId) {
        gameLocations.saveLastInstanceAsync(instanceId);
    }

    public AsyncTaskHandle<GameLocation> addGameLocationAsync(
            Path gameDirectory, String displayName,
            Consumer<GameLocation> onSaved, Consumer<String> onError) {
        return gameLocations.addGameLocationAsync(gameDirectory, displayName, onSaved, onError);
    }

    public AsyncTaskHandle<List<GameLocation>> loadGameLocationsAsync(
            Path defaultDirectory, Consumer<List<GameLocation>> onLoaded,
            Consumer<String> onError) {
        return gameLocations.loadGameLocationsAsync(defaultDirectory, onLoaded, onError);
    }

    public void saveWindowStateAsync(WindowState state) {
        generalSettings.saveWindowStateAsync(state);
    }

    public void saveVersionIsolationAsync(boolean fullVersionIsolation) {
        gameLocations.saveVersionIsolationAsync(fullVersionIsolation);
    }

    public void saveUpdateCheckModeAsync(UpdateCheckMode mode) {
        generalSettings.saveUpdateCheckModeAsync(mode);
    }

    public void saveAutoGameLanguageAsync(boolean enabled) {
        generalSettings.saveAutoGameLanguageAsync(enabled);
    }

    public void saveDownloadConcurrencyAsync(int downloadConcurrency) {
        generalSettings.saveDownloadConcurrencyAsync(downloadConcurrency);
    }

    public void saveDownloadSourceAsync(DownloadSourceMode mode, String customApi) {
        generalSettings.saveDownloadSourceAsync(mode, customApi);
    }

    public void saveArchiveExtractionLimitsAsync(int maxEntries, long maxEntryMiB,
                                                 long maxTotalMiB) {
        generalSettings.saveArchiveExtractionLimitsAsync(maxEntries, maxEntryMiB, maxTotalMiB);
    }

    public void saveThemeAsync(String themeId) {
        generalSettings.saveThemeAsync(themeId);
    }

    public AsyncTaskHandle<LanguageSnapshot> switchLanguageAsync(
            LanguageSelectionMode mode, String locale,
            Consumer<LanguageSnapshot> onLoaded, Consumer<String> onError) {
        return generalSettings.switchLanguageAsync(mode, locale, onLoaded, onError);
    }

    public AsyncTaskHandle<LanguageSnapshot> switchLanguageFallbackAsync(
            LanguageFallbackMode mode, String locale,
            Consumer<LanguageSnapshot> onLoaded, Consumer<String> onError) {
        return generalSettings.switchLanguageFallbackAsync(mode, locale, onLoaded, onError);
    }

    public void setOnDownloadSourceSaved(Runnable listener) {
        generalSettings.setOnDownloadSourceSaved(listener);
    }

    public void setOnSaveFailed(Consumer<String> listener) {
        saves.setOnSaveFailed(listener);
    }

    public void setOnSaveSucceeded(Runnable listener) {
        saves.setOnSaveSucceeded(listener);
    }

    public void clearOnSystemMemoryUpdated(Consumer<SystemMemoryInfo> listener) {
        memoryMonitor.clearOnSystemMemoryUpdated(listener);
    }

    public void clearOnSaveFailed(Consumer<String> listener) {
        saves.clearOnSaveFailed(listener);
    }

    public void clearOnSaveSucceeded(Runnable listener) {
        saves.clearOnSaveSucceeded(listener);
    }

    public void setOnSystemMemoryUpdated(Consumer<SystemMemoryInfo> listener) {
        memoryMonitor.setOnSystemMemoryUpdated(listener);
    }

    public synchronized void startMemoryMonitor() {
        memoryMonitor.start(this);
    }

    public synchronized void startMemoryMonitor(Object owner) {
        memoryMonitor.start(owner);
    }

    public synchronized void stopMemoryMonitor() {
        memoryMonitor.stop();
    }

    public synchronized void stopMemoryMonitor(Object owner) {
        memoryMonitor.stop(owner);
    }

    public void shutdown() {
        memoryMonitor.shutdown();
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
