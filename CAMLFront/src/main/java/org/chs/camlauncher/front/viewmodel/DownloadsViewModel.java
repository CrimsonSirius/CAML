package org.chs.camlauncher.front.viewmodel;

import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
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
import org.chs.camlauncher.backend.mod.model.ModProjectSummary;
import org.chs.camlauncher.backend.mod.model.ModSearchPage;
import org.chs.camlauncher.backend.mod.model.ModSearchQuery;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.runtime.model.JavaCompatibilityCheck;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTelemetry;
import org.chs.camlauncher.front.text.UiText;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 下载页 ViewModel：版本/内容元数据、任务列表和安装编排。
 */
public class DownloadsViewModel {
    private static final Logger LOGGER = LogManager.getLogger(DownloadsViewModel.class);

    private final FrontendServices context;
    private final ObservableList<DownloadTask> downloadTasks = FXCollections.observableArrayList();
    private final ObjectProperty<DownloadTask> selectedTask =
            new SimpleObjectProperty<>(this, "selectedTask");
    private final ObjectProperty<DownloadCategory> category =
            new SimpleObjectProperty<>(this, "category", DownloadCategory.RELEASE);
    private volatile LaunchSettings launchSettings;
    private AsyncTaskHandle<JavaCompatibilityCheck> javaCheckTask;

    public DownloadsViewModel(FrontendServices context) {
        this.context = Objects.requireNonNull(context, "context");
    }

    private static String contentOperation(ModContentType type,
                                           String modKey, String shaderKey,
                                           String resourcePackKey, String mapKey,
                                           String modpackKey) {
        return switch (type) {
            case MOD -> modKey;
            case MODPACK -> modpackKey;
            case SHADER -> shaderKey;
            case RESOURCE_PACK -> resourcePackKey;
            case WORLD -> mapKey;
        };
    }

    private static boolean needsJavaAdvice(DownloadRequest request) {
        return request.optiFine() != null
                || request.forge() != null
                || request.neoForge() != null;
    }

    public ObservableList<DownloadTask> downloadTasks() {
        return downloadTasks;
    }

    public ObjectProperty<DownloadTask> selectedTaskProperty() {
        return selectedTask;
    }

    public void selectTask(DownloadTask task) {
        selectedTask.set(task);
    }

    public void clearSelectedTask() {
        selectedTask.set(null);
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

    LaunchSettings boundLaunchSettings() {
        return launchSettings;
    }

    public void setInstallerApproval(InstallerApproval approval) {
        context.downloads().setInstallerApproval(approval);
    }

    public void registerDownloadTask(DownloadTask task) {
        Objects.requireNonNull(task, "task");
        if (!downloadTasks.contains(task)) {
            downloadTasks.add(task);
        }
    }

    public void removeDownloadTask(DownloadTask task) {
        downloadTasks.remove(task);
        if (selectedTask.get() == task) {
            selectedTask.set(null);
        }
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
        String operation = UiText.tr(contentOperation(query.type(),
                "operation.searchMods", "operation.searchShaders",
                "operation.searchResourcePacks", "operation.searchMaps",
                "operation.searchModpacks"), query.text());
        return context.runMetadata(operation,
                () -> context.downloads().searchMods(query), onLoaded, onError);
    }

    public AsyncTaskHandle<ModProjectDetail> fetchModProject(
            ModSource source,
            String projectId,
            Consumer<ModProjectDetail> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchModProject", projectId),
                () -> context.downloads().fetchModProject(source, projectId), onLoaded, onError);
    }

    public AsyncTaskHandle<ModProjectDetail> fetchContentProject(
            ModContentType type,
            ModSource source,
            String projectId,
            Consumer<ModProjectDetail> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr(contentOperation(type,
                        "operation.fetchModProject", "operation.fetchShaderProject",
                        "operation.fetchResourcePackProject", "operation.fetchMapProject",
                        "operation.fetchModpackProject"), projectId),
                () -> context.downloads().fetchModProject(source, projectId), onLoaded, onError);
    }

    public AsyncTaskHandle<byte[]> loadModIcon(
            String iconUrl,
            Consumer<byte[]> onLoaded,
            Consumer<String> onError) {
        return context.runIcon(UiText.tr("operation.loadModIcon"),
                () -> context.downloads().loadModIcon(iconUrl), onLoaded, onError);
    }

    public AsyncTaskHandle<byte[]> retryModIcon(
            String iconUrl,
            long delayMillis,
            Consumer<byte[]> onLoaded,
            Consumer<String> onError) {
        return context.runIconRetry(UiText.tr("operation.loadModIcon"), delayMillis,
                () -> context.downloads().loadModIcon(iconUrl), onLoaded, onError);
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
        return context.runDownload(UiText.tr("operation.downloadMod", file.name()),
                () -> context.downloads().downloadMod(
                        file,
                        gameDirectory,
                        instanceId,
                        fullVersionIsolation
                                ? VersionIsolationMode.FULL
                                : VersionIsolationMode.NONE,
                        listener,
                        token
                ),
                onSuccess,
                onError);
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
        return context.runDownload(UiText.tr(contentOperation(type,
                        "operation.downloadMod", "operation.downloadShader",
                        "operation.downloadResourcePack", "operation.downloadMap",
                        "operation.installModpack"), file.name()),
                () -> context.downloads().downloadContent(
                        type,
                        file,
                        gameDirectory,
                        instanceId,
                        fullVersionIsolation
                                ? VersionIsolationMode.FULL
                                : VersionIsolationMode.NONE,
                        listener,
                        token
                ),
                onSuccess,
                onError);
    }

    public AsyncTaskHandle<ModDownloadResult> installModpack(
            ModFile file,
            Path gameDirectory,
            String instanceName,
            DownloadListener listener,
            DownloadCancellationToken token,
            Consumer<ModDownloadResult> onSuccess,
            Consumer<String> onError) {
        return context.runDownload(
                UiText.tr("operation.installModpack", file.name()),
                () -> context.downloads().installModpack(
                        file, gameDirectory, instanceName, listener, token),
                onSuccess,
                onError);
    }

    public AsyncTaskHandle<InstanceNameCheck> checkInstanceName(Path gameDirectory, String instanceId,
                                                                Consumer<InstanceNameCheck> onChecked,
                                                                Consumer<String> onError) {
        return context.runCheck(UiText.tr("operation.checkInstanceName"),
                () -> context.instances().checkInstanceName(gameDirectory, instanceId),
                onChecked, onError);
    }

    public AsyncTaskHandle<List<VersionManifest.Version>> fetchReleaseVersions(
            Consumer<List<VersionManifest.Version>> onLoaded,
            Consumer<String> onError) {
        return fetchVersions(UiText.tr("download.category.release"),
                VersionManifest::releasesNewestFirst, onLoaded, onError);
    }

    public AsyncTaskHandle<List<VersionManifest.Version>> fetchSnapshotVersions(
            Consumer<List<VersionManifest.Version>> onLoaded,
            Consumer<String> onError) {
        return fetchVersions(UiText.tr("download.category.snapshot"),
                VersionManifest::snapshotsNewestFirst, onLoaded, onError);
    }

    public AsyncTaskHandle<List<VersionManifest.Version>> fetchOldVersions(
            Consumer<List<VersionManifest.Version>> onLoaded,
            Consumer<String> onError) {
        return fetchVersions(UiText.tr("download.category.old"),
                VersionManifest::oldVersionsNewestFirst, onLoaded, onError);
    }

    private AsyncTaskHandle<List<VersionManifest.Version>> fetchVersions(
            String category,
            Function<VersionManifest, List<VersionManifest.Version>> selector,
            Consumer<List<VersionManifest.Version>> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchVersionList", category),
                () -> selector.apply(context.downloads().fetchVersionManifest()),
                onLoaded,
                onError);
    }

    public AsyncTaskHandle<InstalledVersion> downloadVersion(
            String versionId,
            String instanceId,
            Path gameDirectory,
            DownloadListener listener,
            DownloadCancellationToken token,
            Runnable onSuccess,
            Consumer<String> onError) {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        return context.runDownload(UiText.tr("operation.installVanilla", instanceId),
                () -> context.downloads().installVersion(
                        versionId, instanceId, gameDirectory, listener, token),
                installed -> {
                    LOGGER.info("官方原版实例安装完成: {} / {} -> {}",
                            instanceId, versionId, installed.gameDirectory());
                    context.sendLog(UiText.tr("log.download.installed.vanilla", instanceId, versionId));
                    onSuccess.run();
                },
                onError);
    }

    public AsyncTaskHandle<List<FabricLoaderVersion>> fetchFabricLoaderVersions(
            String gameVersion,
            Consumer<List<FabricLoaderVersion>> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchFabricLoader"),
                () -> context.downloads().fetchFabricLoaderVersions(gameVersion),
                onLoaded, onError);
    }

    public AsyncTaskHandle<List<FabricApiVersion>> fetchFabricApiVersions(
            String gameVersion,
            Consumer<List<FabricApiVersion>> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchFabricApi"),
                () -> context.downloads().fetchFabricApiVersions(gameVersion),
                onLoaded, onError);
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
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        return context.runDownload(UiText.tr("operation.installFabric", instanceId),
                () -> context.downloads().installFabricVersion(
                        gameVersion,
                        instanceId,
                        loaderVersion,
                        apiVersion,
                        gameDirectory,
                        listener,
                        token
                ),
                installed -> {
                    LOGGER.info("Fabric 实例安装完成: {} / {} -> {}",
                            instanceId, loaderVersion, installed.gameDirectory());
                    context.sendLog(UiText.tr("log.download.installed.fabric",
                            instanceId, loaderVersion));
                    onSuccess.run();
                },
                onError);
    }

    public AsyncTaskHandle<List<QuiltLoaderVersion>> fetchQuiltLoaderVersions(
            String gameVersion,
            Consumer<List<QuiltLoaderVersion>> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchQuiltLoader"),
                () -> context.downloads().fetchQuiltLoaderVersions(gameVersion),
                onLoaded, onError);
    }

    public AsyncTaskHandle<List<QuiltApiVersion>> fetchQuiltApiVersions(
            String gameVersion,
            Consumer<List<QuiltApiVersion>> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchQuiltApi"),
                () -> context.downloads().fetchQuiltApiVersions(gameVersion),
                onLoaded, onError);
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
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        return context.runDownload(UiText.tr("operation.installQuilt", instanceId),
                () -> context.downloads().installQuiltVersion(
                        gameVersion,
                        instanceId,
                        loaderVersion,
                        apiVersion,
                        gameDirectory,
                        listener,
                        token
                ),
                installed -> {
                    LOGGER.info("Quilt 实例安装完成: {} / {} -> {}",
                            instanceId, loaderVersion, installed.gameDirectory());
                    context.sendLog(UiText.tr("log.download.installed.quilt",
                            instanceId, loaderVersion));
                    onSuccess.run();
                },
                onError);
    }

    public AsyncTaskHandle<List<ForgeVersion>> fetchForgeVersions(
            String gameVersion,
            Consumer<List<ForgeVersion>> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchForge"),
                () -> context.downloads().fetchForgeVersions(gameVersion),
                onLoaded, onError);
    }

    public AsyncTaskHandle<List<NeoForgeVersion>> fetchNeoForgeVersions(
            String gameVersion,
            Consumer<List<NeoForgeVersion>> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchNeoForge"),
                () -> context.downloads().fetchNeoForgeVersions(gameVersion),
                onLoaded, onError);
    }

    public AsyncTaskHandle<List<OptiFineVersion>> fetchOptiFineVersions(
            String gameVersion,
            Consumer<List<OptiFineVersion>> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchOptiFine"),
                () -> context.downloads().fetchOptiFineVersions(gameVersion),
                onLoaded, onError);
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
        return downloadExternalLoaderVersion("Forge", instanceId, gameDirectory,
                () -> context.downloads().installForgeVersion(gameVersion, instanceId, version,
                        gameDirectory, listener, token),
                onSuccess, onError);
    }

    public AsyncTaskHandle<JavaCompatibilityCheck> inspectJavaForInstall(
            String gameVersion,
            boolean forgeLike,
            Consumer<JavaCompatibilityCheck> onLoaded,
            Consumer<String> onError) {
        return context.runCheck(UiText.tr("settings.game.java.checking"),
                () -> context.launch().inspectJavaForLoaderInstall(gameVersion, forgeLike),
                onLoaded, onError);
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
        return downloadExternalLoaderVersion("NeoForge", instanceId, gameDirectory,
                () -> context.downloads().installNeoForgeVersion(gameVersion, instanceId, version,
                        gameDirectory, listener, token),
                onSuccess, onError);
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
        return downloadExternalLoaderVersion("Forge + OptiFine", instanceId, gameDirectory,
                () -> context.downloads().installForgeOptiFineVersion(
                        gameVersion, instanceId, forgeVersion, optiFineVersion,
                        gameDirectory, listener, token),
                onSuccess, onError);
    }

    public void startVersionInstall(DownloadRequest request,
                                    Consumer<DownloadTask> onStarted,
                                    Consumer<JavaCompatibilityCheck> onJavaWarning,
                                    Consumer<String> onCheckError) {
        Objects.requireNonNull(request, "request");
        if (!needsJavaAdvice(request)) {
            startVersionInstallNow(request, onStarted);
            return;
        }
        if (javaCheckTask != null && !javaCheckTask.isDone()) {
            return;
        }
        javaCheckTask = inspectJavaForInstall(request.version().id(), true,
                check -> {
                    javaCheckTask = null;
                    if (check.compatible()) {
                        startVersionInstallNow(request, onStarted);
                    } else if (onJavaWarning != null) {
                        onJavaWarning.accept(check);
                    }
                },
                message -> {
                    javaCheckTask = null;
                    if (onCheckError != null) {
                        onCheckError.accept(message);
                    }
                });
    }

    public void startVersionInstallNow(DownloadRequest request,
                                       Consumer<DownloadTask> onStarted) {
        DownloadTelemetry telemetry = new DownloadTelemetry();
        DownloadCancellationToken token = new DownloadCancellationToken();
        DownloadTask task = new DownloadTask(
                "download.progress.title",
                new Object[]{request.instanceId()},
                request.instanceId(),
                telemetry,
                token
        );
        registerDownloadTask(task);
        Runnable onSuccess = () -> {
            task.complete();
            applySelectedVersion(request.instanceId());
        };
        Consumer<String> onError = task::fail;

        AsyncTaskHandle<?> running;
        if (request.optiFine() != null) {
            running = downloadForgeOptiFineVersion(request.version().id(), request.instanceId(),
                    request.forge(), request.optiFine(), request.gameDirectory(),
                    telemetry, token, onSuccess, onError);
        } else if (request.forge() != null) {
            running = downloadForgeVersion(request.version().id(), request.instanceId(),
                    request.forge(), request.gameDirectory(), telemetry, token, onSuccess, onError);
        } else if (request.fabricLoader() != null) {
            running = downloadFabricVersion(request.version().id(), request.instanceId(),
                    request.fabricLoader().version(), request.fabricApi(), request.gameDirectory(),
                    telemetry, token, onSuccess, onError);
        } else if (request.quiltLoader() != null) {
            running = downloadQuiltVersion(request.version().id(), request.instanceId(),
                    request.quiltLoader().version(), request.quiltApi(), request.gameDirectory(),
                    telemetry, token, onSuccess, onError);
        } else if (request.neoForge() != null) {
            running = downloadNeoForgeVersion(request.version().id(), request.instanceId(),
                    request.neoForge(), request.gameDirectory(), telemetry, token, onSuccess, onError);
        } else {
            running = downloadVersion(request.version().id(), request.instanceId(),
                    request.gameDirectory(), telemetry, token, onSuccess, onError);
        }
        task.attach(running::cancel);
        if (onStarted != null) {
            onStarted.accept(task);
        }
    }

    public DownloadTask startContentInstall(ModContentType type, ModFile file, String instanceId,
                                            Consumer<ModDownloadResult> onSuccess,
                                            Consumer<String> onError) {
        LaunchSettings settings = launchSettings;
        if (settings == null || settings.gameDirectory() == null) {
            if (onError != null) {
                onError.accept(UiText.tr("mods.detail.noGameDirectory"));
            }
            return null;
        }
        DownloadTelemetry telemetry = new DownloadTelemetry();
        DownloadCancellationToken token = new DownloadCancellationToken();
        String titleKey = switch (type) {
            case MOD -> "operation.downloadMod";
            case MODPACK -> "operation.installModpack";
            case SHADER -> "operation.downloadShader";
            case RESOURCE_PACK -> "operation.downloadResourcePack";
            case WORLD -> "operation.downloadMap";
        };
        DownloadTask task = new DownloadTask(
                titleKey,
                new Object[]{file.name()},
                file.name(),
                telemetry,
                token
        );
        registerDownloadTask(task);
        boolean modpack = type == ModContentType.MODPACK;
        Consumer<ModDownloadResult> success = result -> {
            task.complete();
            if (modpack) {
                applySelectedVersion(instanceId);
            }
            if (onSuccess != null) {
                onSuccess.accept(result);
            }
        };
        Consumer<String> failure = message -> {
            task.fail(message);
            if (onError != null) {
                onError.accept(message);
            }
        };
        AsyncTaskHandle<ModDownloadResult> running = modpack
                ? installModpack(file, settings.gameDirectory(), instanceId,
                telemetry, token, success, failure)
                : downloadContent(type, file, settings.gameDirectory(), instanceId,
                settings.fullVersionIsolation(), telemetry, token, success, failure);
        task.attach(running::cancel);
        return task;
    }

    public void cancelJavaCompatibilityCheck() {
        if (javaCheckTask != null) {
            javaCheckTask.cancel();
            javaCheckTask = null;
        }
    }

    private void applySelectedVersion(String instanceId) {
        LaunchSettings settings = launchSettings;
        if (settings != null) {
            settings.setSelectedVersion(instanceId);
        }
    }

    private AsyncTaskHandle<InstalledVersion> downloadExternalLoaderVersion(
            String loaderName,
            String instanceId,
            Path gameDirectory,
            LoaderInstallSupplier supplier,
            Runnable onSuccess,
            Consumer<String> onError) {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        return context.runDownload(UiText.tr("operation.installLoader", loaderName, instanceId),
                supplier::install,
                installed -> {
                    LOGGER.info("{} 实例安装完成: {}", loaderName, instanceId);
                    context.sendLog(UiText.tr("log.download.installed.loader", loaderName, instanceId));
                    onSuccess.run();
                },
                onError);
    }

    @FunctionalInterface
    private interface LoaderInstallSupplier {
        InstalledVersion install() throws IOException, InterruptedException;
    }
}
