package org.chs.camlauncher.front.viewmodel.download;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.mod.model.ModContentType;
import org.chs.camlauncher.backend.mod.model.ModDownloadResult;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModProjectDetail;
import org.chs.camlauncher.backend.mod.model.ModSearchPage;
import org.chs.camlauncher.backend.mod.model.ModSearchQuery;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTelemetry;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;

import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 内容搜索、详情、图标与 Mod/资源包下载。
 */
final class ContentDownloadViewModel {
    private final FrontendServices context;
    private final DownloadTaskList tasks;
    private final Supplier<LaunchSettings> launchSettings;

    ContentDownloadViewModel(FrontendServices context, DownloadTaskList tasks,
                             Supplier<LaunchSettings> launchSettings) {
        this.context = context;
        this.tasks = tasks;
        this.launchSettings = launchSettings;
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

    AsyncTaskHandle<ModSearchPage> searchMods(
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

    AsyncTaskHandle<ModProjectDetail> fetchModProject(
            ModSource source,
            String projectId,
            Consumer<ModProjectDetail> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchModProject", projectId),
                () -> context.downloads().fetchModProject(source, projectId), onLoaded, onError);
    }

    AsyncTaskHandle<ModProjectDetail> fetchContentProject(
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

    AsyncTaskHandle<byte[]> loadModIcon(
            String iconUrl,
            Consumer<byte[]> onLoaded,
            Consumer<String> onError) {
        return context.runIcon(UiText.tr("operation.loadModIcon"),
                () -> context.downloads().loadModIcon(iconUrl), onLoaded, onError);
    }

    AsyncTaskHandle<byte[]> retryModIcon(
            String iconUrl,
            long delayMillis,
            Consumer<byte[]> onLoaded,
            Consumer<String> onError) {
        return context.runIconRetry(UiText.tr("operation.loadModIcon"), delayMillis,
                () -> context.downloads().loadModIcon(iconUrl), onLoaded, onError);
    }

    AsyncTaskHandle<ModDownloadResult> downloadMod(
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

    AsyncTaskHandle<ModDownloadResult> downloadContent(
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

    AsyncTaskHandle<ModDownloadResult> installModpack(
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

    DownloadTask startContentInstall(ModContentType type, ModFile file, String instanceId,
                                     Consumer<ModDownloadResult> onSuccess,
                                     Consumer<String> onError) {
        LaunchSettings settings = launchSettings.get();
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
        tasks.register(task);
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

    private void applySelectedVersion(String instanceId) {
        LaunchSettings settings = launchSettings.get();
        if (settings != null) {
            settings.setSelectedInstanceId(instanceId);
        }
    }
}
