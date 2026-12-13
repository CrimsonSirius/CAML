package org.chs.camlauncher.front.viewmodel.download;

import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.collections.ObservableList;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.name.InstanceNameCheck;
import org.chs.camlauncher.backend.loader.InstallerApproval;
import org.chs.camlauncher.backend.loader.fabric.FabricApiVersion;
import org.chs.camlauncher.backend.loader.fabric.FabricLoaderVersion;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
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

    public DownloadsViewModel(FrontendServices context) {
        this.context = Objects.requireNonNull(context, "context");
        this.versionCatalog = new VersionCatalogViewModel(context);
        this.versionInstall = new VersionInstallViewModel(context, taskList, () -> launchSettings);
        this.contentDownload = new ContentDownloadViewModel(context, taskList, () -> launchSettings);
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
                listener, token, onSuccess, onError);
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

    public AsyncTaskHandle<List<VersionManifest.Version>> fetchSnapshotVersions(
            Consumer<List<VersionManifest.Version>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchSnapshotVersions(onLoaded, onError);
    }

    public AsyncTaskHandle<List<VersionManifest.Version>> fetchOldVersions(
            Consumer<List<VersionManifest.Version>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchOldVersions(onLoaded, onError);
    }

    public AsyncTaskHandle<InstalledVersion> downloadVersion(
            String versionId,
            String instanceId,
            Path gameDirectory,
            DownloadListener listener,
            DownloadCancellationToken token,
            Runnable onSuccess,
            Consumer<String> onError) {
        return versionInstall.downloadVersion(versionId, instanceId, gameDirectory,
                listener, token, onSuccess, onError);
    }

    public AsyncTaskHandle<List<FabricLoaderVersion>> fetchFabricLoaderVersions(
            String gameVersion,
            Consumer<List<FabricLoaderVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchFabricLoaderVersions(gameVersion, onLoaded, onError);
    }

    public AsyncTaskHandle<List<FabricApiVersion>> fetchFabricApiVersions(
            String gameVersion,
            Consumer<List<FabricApiVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchFabricApiVersions(gameVersion, onLoaded, onError);
    }

    public AsyncTaskHandle<InstalledVersion> downloadFabricVersion(
            String gameVersion,
            String instanceId,
            String loaderVersion,
            FabricApiVersion apiVersion,
            Path gameDirectory,
            DownloadListener listener,
            DownloadCancellationToken token,
            Runnable onSuccess,
            Consumer<String> onError) {
        return versionInstall.downloadFabricVersion(gameVersion, instanceId, loaderVersion,
                apiVersion, gameDirectory, listener, token, onSuccess, onError);
    }

    public AsyncTaskHandle<List<QuiltLoaderVersion>> fetchQuiltLoaderVersions(
            String gameVersion,
            Consumer<List<QuiltLoaderVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchQuiltLoaderVersions(gameVersion, onLoaded, onError);
    }

    public AsyncTaskHandle<List<QuiltApiVersion>> fetchQuiltApiVersions(
            String gameVersion,
            Consumer<List<QuiltApiVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchQuiltApiVersions(gameVersion, onLoaded, onError);
    }

    public AsyncTaskHandle<InstalledVersion> downloadQuiltVersion(
            String gameVersion,
            String instanceId,
            String loaderVersion,
            QuiltApiVersion apiVersion,
            Path gameDirectory,
            DownloadListener listener,
            DownloadCancellationToken token,
            Runnable onSuccess,
            Consumer<String> onError) {
        return versionInstall.downloadQuiltVersion(gameVersion, instanceId, loaderVersion,
                apiVersion, gameDirectory, listener, token, onSuccess, onError);
    }

    public AsyncTaskHandle<List<ForgeVersion>> fetchForgeVersions(
            String gameVersion,
            Consumer<List<ForgeVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchForgeVersions(gameVersion, onLoaded, onError);
    }

    public AsyncTaskHandle<List<NeoForgeVersion>> fetchNeoForgeVersions(
            String gameVersion,
            Consumer<List<NeoForgeVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchNeoForgeVersions(gameVersion, onLoaded, onError);
    }

    public AsyncTaskHandle<List<OptiFineVersion>> fetchOptiFineVersions(
            String gameVersion,
            Consumer<List<OptiFineVersion>> onLoaded,
            Consumer<String> onError) {
        return versionCatalog.fetchOptiFineVersions(gameVersion, onLoaded, onError);
    }

    public AsyncTaskHandle<InstalledVersion> downloadForgeVersion(
            String gameVersion,
            String instanceId,
            ForgeVersion version,
            Path gameDirectory,
            DownloadListener listener,
            DownloadCancellationToken token,
            Runnable onSuccess,
            Consumer<String> onError) {
        return versionInstall.downloadForgeVersion(gameVersion, instanceId, version,
                gameDirectory, listener, token, onSuccess, onError);
    }

    public AsyncTaskHandle<JavaCompatibilityCheck> inspectJavaForInstall(
            String gameVersion,
            boolean forgeLike,
            Consumer<JavaCompatibilityCheck> onLoaded,
            Consumer<String> onError) {
        return versionInstall.inspectJavaForInstall(gameVersion, forgeLike, onLoaded, onError);
    }

    public AsyncTaskHandle<InstalledVersion> downloadNeoForgeVersion(
            String gameVersion,
            String instanceId,
            NeoForgeVersion version,
            Path gameDirectory,
            DownloadListener listener,
            DownloadCancellationToken token,
            Runnable onSuccess,
            Consumer<String> onError) {
        return versionInstall.downloadNeoForgeVersion(gameVersion, instanceId, version,
                gameDirectory, listener, token, onSuccess, onError);
    }

    public AsyncTaskHandle<InstalledVersion> downloadForgeOptiFineVersion(
            String gameVersion,
            String instanceId,
            ForgeVersion forgeVersion,
            OptiFineVersion optiFineVersion,
            Path gameDirectory,
            DownloadListener listener,
            DownloadCancellationToken token,
            Runnable onSuccess,
            Consumer<String> onError) {
        return versionInstall.downloadForgeOptiFineVersion(gameVersion, instanceId,
                forgeVersion, optiFineVersion, gameDirectory, listener, token, onSuccess, onError);
    }

    public void startVersionInstall(DownloadRequest request,
                                    Consumer<DownloadTask> onStarted,
                                    Consumer<JavaCompatibilityCheck> onJavaWarning,
                                    Consumer<String> onCheckError) {
        versionInstall.startVersionInstall(request, onStarted, onJavaWarning, onCheckError);
    }

    public void startVersionInstallNow(DownloadRequest request,
                                       Consumer<DownloadTask> onStarted) {
        versionInstall.startVersionInstallNow(request, onStarted);
    }

    public DownloadTask startContentInstall(ModContentType type, ModFile file, String instanceId,
                                            Consumer<ModDownloadResult> onSuccess,
                                            Consumer<String> onError) {
        return contentDownload.startContentInstall(type, file, instanceId, onSuccess, onError);
    }

    public void cancelJavaCompatibilityCheck() {
        versionInstall.cancelJavaCompatibilityCheck();
    }
}
