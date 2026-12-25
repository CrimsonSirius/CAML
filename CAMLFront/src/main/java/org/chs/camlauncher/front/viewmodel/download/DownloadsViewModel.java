package org.chs.camlauncher.front.viewmodel.download;

import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.collections.ObservableList;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.instance.name.InstanceNameCheck;
import org.chs.camlauncher.backend.loader.InstallerApproval;
import org.chs.camlauncher.backend.loader.fabric.FabricApiVersion;
import org.chs.camlauncher.backend.loader.fabric.FabricLoaderVersion;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersion;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltApiVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltLoaderVersion;
import org.chs.camlauncher.backend.metadata.model.VersionManifest;
import org.chs.camlauncher.backend.mod.model.ModContentType;
import org.chs.camlauncher.backend.mod.model.ModDownloadResult;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModProjectDetail;
import org.chs.camlauncher.backend.mod.model.ModSearchPage;
import org.chs.camlauncher.backend.mod.model.ModSearchQuery;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.runtime.model.JavaCompatibilityCheck;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 下载页 ViewModel：对外组合版本、内容和任务能力。
 */
public class DownloadsViewModel {
    private final FrontendServices context;
    private final DownloadTaskList taskList = new DownloadTaskList();
    private final ObjectProperty<DownloadCategory> category =
            new SimpleObjectProperty<>(this, "category", DownloadCategory.RELEASE);
    private final VersionCatalogViewModel versionCatalog;
    private final VersionInstallViewModel versionInstall;
    private final ContentDownloadViewModel contentDownload;
    private volatile LaunchSettings launchSettings;
    private volatile BiConsumer<Path, String> onInstanceInstalled;

    public DownloadsViewModel(FrontendServices context) {
        this.context = Objects.requireNonNull(context, "context");
        this.versionCatalog = new VersionCatalogViewModel(context);
        this.versionInstall = new VersionInstallViewModel(context, taskList, () -> launchSettings,
                this::notifyInstanceInstalled);
        this.contentDownload = new ContentDownloadViewModel(context, taskList, () -> launchSettings,
                this::notifyInstanceInstalled);
    }

    public ObservableList<DownloadTask> downloadTasks() {
        return taskList.tasks();
    }

    public ObjectProperty<DownloadTask> selectedTaskProperty() {
        return taskList.selectedTaskProperty();
    }

    public void selectTask(DownloadTask task) {
        taskList.select(task);
    }

    public void clearSelectedTask() {
        taskList.clearSelection();
    }

    public void bindLaunchSettings(LaunchSettings launchSettings) {
        this.launchSettings = launchSettings;
    }

    public void setOnInstanceInstalled(BiConsumer<Path, String> listener) {
        this.onInstanceInstalled = listener;
    }

    public DownloadTaskSnapshot captureTaskSnapshot() {
        return context.downloads().captureTaskSnapshot();
    }

    public ObjectProperty<DownloadCategory> categoryProperty() {
        return category;
    }

    public DownloadCategory category() {
        return category.get();
    }

    public void showCategory(DownloadCategory category) {
        this.category.set(category == null ? DownloadCategory.RELEASE : category);
    }

    public LaunchSettings boundLaunchSettings() {
        return launchSettings;
    }

    public void setInstallerApproval(InstallerApproval approval) {
        context.downloads().setInstallerApproval(approval);
    }

    public void registerDownloadTask(DownloadTask task) {
        taskList.register(task);
    }

    public void removeDownloadTask(DownloadTask task) {
        taskList.remove(task);
    }

    public String downloadSourceLabel() {
        DownloadSourceMode mode = context.downloads().downloadSourceMode();
        return switch (mode) {
            case MIRROR -> UiText.tr("download.source.mirror");
            case OFFICIAL -> UiText.tr("download.source.official");
            case CUSTOM -> context.downloads().isValidCustomDownloadApi(
                    context.downloads().customDownloadApi())
                    ? UiText.tr("download.source.custom")
                    : UiText.tr("download.source.official");
        };
    }

    public boolean curseForgeConfigured() {
        return context.downloads().curseForgeConfigured();
    }

    public boolean isLoaderSupported(String loader, String gameVersion) {
        return context.downloads().isLoaderSupported(loader, gameVersion);
    }

    public AsyncTaskHandle<ModSearchPage> searchMods(
            ModSearchQuery query,
            Consumer<ModSearchPage> onLoaded,
            Consumer<String> onError) {
        return contentDownload.searchMods(query, onLoaded, onError);
    }

    public AsyncTaskHandle<ModProjectDetail> fetchModProject(
            ModSource source,
            String projectId,
            Consumer<ModProjectDetail> onLoaded,
            Consumer<String> onError) {
        return contentDownload.fetchModProject(source, projectId, onLoaded, onError);
    }

    public AsyncTaskHandle<ModProjectDetail> fetchContentProject(
            ModContentType type,
            ModSource source,
            String projectId,
            Consumer<ModProjectDetail> onLoaded,
            Consumer<String> onError) {
        return contentDownload.fetchContentProject(type, source, projectId, onLoaded, onError);
    }

    public AsyncTaskHandle<byte[]> loadModIcon(
            String iconUrl,
            Consumer<byte[]> onLoaded,
            Consumer<String> onError) {
        return contentDownload.loadModIcon(iconUrl, onLoaded, onError);
    }

    public AsyncTaskHandle<byte[]> retryModIcon(
            String iconUrl,
            long delayMillis,
            Consumer<byte[]> onLoaded,
            Consumer<String> onError) {
        return contentDownload.retryModIcon(iconUrl, delayMillis, onLoaded, onError);
    }

    public AsyncTaskHandle<ModDownloadResult> downloadMod(
            ModFile file,
            Path gameDirectory,
            String instanceId,
            boolean fullVersionIsolation,
            DownloadListener listener,
            DownloadCancellationToken token,
            Consumer<ModDownloadResult> onSuccess,
            Consumer<String> onError) {
        return contentDownload.downloadMod(file, gameDirectory, instanceId,
                fullVersionIsolation, listener, token, onSuccess, onError);
    }

    public AsyncTaskHandle<ModDownloadResult> downloadContent(
            ModContentType type,
            ModFile file,
            Path gameDirectory,
            String instanceId,
            boolean fullVersionIsolation,
            DownloadListener listener,
            DownloadCancellationToken token,
            Consumer<ModDownloadResult> onSuccess,
            Consumer<String> onError) {
        return contentDownload.downloadContent(type, file, gameDirectory, instanceId,
                fullVersionIsolation, listener, token, onSuccess, onError);
    }

    public AsyncTaskHandle<ModDownloadResult> installModpack(
            ModFile file,
            Path gameDirectory,
            String instanceName,
            DownloadListener listener,
            DownloadCancellationToken token,
            Consumer<ModDownloadResult> onSuccess,
            Consumer<String> onError) {
        return contentDownload.installModpack(file, gameDirectory, instanceName,
                listener, token, result -> {
                    notifyInstanceInstalled(gameDirectory, instanceName);
                    if (onSuccess != null) {
                        onSuccess.accept(result);
                    }
                }, onError);
    }

    public AsyncTaskHandle<InstanceNameCheck> checkInstanceName(Path gameDirectory, String instanceId,
                                                                Consumer<InstanceNameCheck> onChecked,
                                                                Consumer<String> onError) {
        return versionInstall.checkInstanceName(gameDirectory, instanceId, onChecked, onError);
    }

    public AsyncTaskHandle<List<VersionManifest.Version>> fetchReleaseVersions(
            Consumer<List<VersionManifest.Version>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchReleaseVersions(onLoaded, onError);
    }

    public AsyncTaskHandle<List<VersionManifest.Version>> fetchReleaseVersions(
            DownloadTaskSnapshot snapshot,
            Consumer<List<VersionManifest.Version>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchReleaseVersions(snapshot, onLoaded, onError);
    }

    public AsyncTaskHandle<List<VersionManifest.Version>> fetchSnapshotVersions(
            Consumer<List<VersionManifest.Version>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchSnapshotVersions(onLoaded, onError);
    }

    public AsyncTaskHandle<List<VersionManifest.Version>> fetchSnapshotVersions(
            DownloadTaskSnapshot snapshot,
            Consumer<List<VersionManifest.Version>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchSnapshotVersions(snapshot, onLoaded, onError);
    }

    public AsyncTaskHandle<List<VersionManifest.Version>> fetchOldVersions(
            Consumer<List<VersionManifest.Version>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchOldVersions(onLoaded, onError);
    }

    public AsyncTaskHandle<List<VersionManifest.Version>> fetchOldVersions(
            DownloadTaskSnapshot snapshot,
            Consumer<List<VersionManifest.Version>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchOldVersions(snapshot, onLoaded, onError);
    }

    public AsyncTaskHandle<List<FabricLoaderVersion>> fetchFabricLoaderVersions(
            String gameVersion,
            Consumer<List<FabricLoaderVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchFabricLoaderVersions(gameVersion, onLoaded, onError);
    }

    public AsyncTaskHandle<List<FabricLoaderVersion>> fetchFabricLoaderVersions(
            String gameVersion,
            DownloadTaskSnapshot snapshot,
            Consumer<List<FabricLoaderVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchFabricLoaderVersions(gameVersion, snapshot, onLoaded, onError);
    }

    public AsyncTaskHandle<List<FabricApiVersion>> fetchFabricApiVersions(
            String gameVersion,
            Consumer<List<FabricApiVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchFabricApiVersions(gameVersion, onLoaded, onError);
    }

    public AsyncTaskHandle<List<FabricApiVersion>> fetchFabricApiVersions(
            String gameVersion,
            DownloadTaskSnapshot snapshot,
            Consumer<List<FabricApiVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchFabricApiVersions(gameVersion, snapshot, onLoaded, onError);
    }

    public AsyncTaskHandle<List<QuiltLoaderVersion>> fetchQuiltLoaderVersions(
            String gameVersion,
            Consumer<List<QuiltLoaderVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchQuiltLoaderVersions(gameVersion, onLoaded, onError);
    }

    public AsyncTaskHandle<List<QuiltLoaderVersion>> fetchQuiltLoaderVersions(
            String gameVersion,
            DownloadTaskSnapshot snapshot,
            Consumer<List<QuiltLoaderVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchQuiltLoaderVersions(gameVersion, snapshot, onLoaded, onError);
    }

    public AsyncTaskHandle<List<QuiltApiVersion>> fetchQuiltApiVersions(
            String gameVersion,
            Consumer<List<QuiltApiVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchQuiltApiVersions(gameVersion, onLoaded, onError);
    }

    public AsyncTaskHandle<List<QuiltApiVersion>> fetchQuiltApiVersions(
            String gameVersion,
            DownloadTaskSnapshot snapshot,
            Consumer<List<QuiltApiVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchQuiltApiVersions(gameVersion, snapshot, onLoaded, onError);
    }

    public AsyncTaskHandle<List<ForgeVersion>> fetchForgeVersions(
            String gameVersion,
            Consumer<List<ForgeVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchForgeVersions(gameVersion, onLoaded, onError);
    }

    public AsyncTaskHandle<List<ForgeVersion>> fetchForgeVersions(
            String gameVersion,
            DownloadTaskSnapshot snapshot,
            Consumer<List<ForgeVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchForgeVersions(gameVersion, snapshot, onLoaded, onError);
    }

    public AsyncTaskHandle<List<NeoForgeVersion>> fetchNeoForgeVersions(
            String gameVersion,
            Consumer<List<NeoForgeVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchNeoForgeVersions(gameVersion, onLoaded, onError);
    }

    public AsyncTaskHandle<List<NeoForgeVersion>> fetchNeoForgeVersions(
            String gameVersion,
            DownloadTaskSnapshot snapshot,
            Consumer<List<NeoForgeVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchNeoForgeVersions(gameVersion, snapshot, onLoaded, onError);
    }

    public AsyncTaskHandle<List<OptiFineVersion>> fetchOptiFineVersions(
            String gameVersion,
            Consumer<List<OptiFineVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchOptiFineVersions(gameVersion, onLoaded, onError);
    }

    public AsyncTaskHandle<List<OptiFineVersion>> fetchOptiFineVersions(
            String gameVersion,
            DownloadTaskSnapshot snapshot,
            Consumer<List<OptiFineVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchOptiFineVersions(gameVersion, snapshot, onLoaded, onError);
    }

    public void startVersionInstall(InstallRequest request,
                                    Consumer<DownloadTask> onStarted,
                                    Consumer<JavaCompatibilityCheck> onJavaWarning,
                                    Consumer<String> onCheckError) {
        versionInstall.startVersionInstall(request, onStarted, onJavaWarning, onCheckError);
    }

    public void startVersionInstallNow(InstallRequest request,
                                       Consumer<DownloadTask> onStarted) {
        versionInstall.startVersionInstallNow(request, onStarted);
    }

    public void checkInstallJava(InstallRequest request,
                                 Runnable onCompatible,
                                 Consumer<JavaCompatibilityCheck> onWarning,
                                 Consumer<String> onCheckError) {
        checkInstallJava(request, onCompatible, onWarning, onCheckError, () -> {
        });
    }

    public void checkInstallJava(InstallRequest request,
                                 Runnable onCompatible,
                                 Consumer<JavaCompatibilityCheck> onWarning,
                                 Consumer<String> onCheckError,
                                 Runnable onNotSubmitted) {
        versionInstall.checkInstallJava(request, onCompatible, onWarning, onCheckError,
                onNotSubmitted);
    }

    public void startVersionInstallNow(InstallRequest request,
                                       DownloadTaskSnapshot snapshot,
                                       Consumer<DownloadTask> onStarted) {
        versionInstall.startVersionInstallNow(request, snapshot, onStarted);
    }

    public DownloadTask startContentInstall(ModContentType type, ModFile file, String instanceId,
                                            Consumer<ModDownloadResult> onSuccess,
                                            Consumer<String> onError) {
        return contentDownload.startContentInstall(type, file, instanceId, onSuccess, onError);
    }

    public DownloadTask startContentInstallAtTarget(ModContentType type, ModFile file,
                                                    ContentInstallTarget target,
                                                    Consumer<ModDownloadResult> onSuccess,
                                                    Consumer<String> onError) {
        return contentDownload.startContentInstallAtTarget(
                type, file, target, onSuccess, onError);
    }

    public DownloadTask startModUpdate(ModUpdateRequest request) {
        return contentDownload.startModUpdate(request);
    }

    public Optional<DownloadTask> activeModUpdate(ModUpdateRequest request) {
        return contentDownload.activeModUpdate(request);
    }

    public Optional<DownloadTask> activeModUpdate(ContentInstallTarget target,
                                                  String currentFileName) {
        return contentDownload.activeModUpdate(target, currentFileName);
    }

    public long modUpdateGeneration(Path gameDirectory, String instanceId) {
        return contentDownload.modUpdateGeneration(gameDirectory, instanceId);
    }

    public void disposeModUpdates() {
        contentDownload.disposeModUpdates();
    }

    public void cancelJavaCompatibilityCheck() {
        versionInstall.cancelJavaCompatibilityCheck();
    }

    private void notifyInstanceInstalled(Path gameDirectory, String instanceId) {
        BiConsumer<Path, String> listener = onInstanceInstalled;
        if (listener != null) {
            listener.accept(gameDirectory, instanceId);
        }
    }
}
