package org.chs.camlauncher.front.viewmodel.download;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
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
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 内容搜索、详情、图标与 Mod/资源包下载。
 */
final class ContentDownloadViewModel {
    private final FrontendServices context;
    private final Supplier<LaunchSettings> launchSettings;
    private final BiConsumer<Path, String> onInstanceInstalled;
    private final DownloadTaskRunner runner;
    private final Map<ModUpdateKey, DownloadTask> activeModUpdates = new HashMap<>();
    private final Map<DownloadTask, Runnable> modUpdateListeners = new IdentityHashMap<>();
    private final Set<ModUpdateKey> submittingModUpdates = new HashSet<>();
    private final Map<ContentInstallTarget, Long> modUpdateGenerations = new HashMap<>();

    ContentDownloadViewModel(FrontendServices context, DownloadTaskList tasks,
                             Supplier<LaunchSettings> launchSettings) {
        this(context, tasks, launchSettings, (gameDirectory, instanceId) -> {
        });
    }

    ContentDownloadViewModel(FrontendServices context, DownloadTaskList tasks,
                             Supplier<LaunchSettings> launchSettings,
                             BiConsumer<Path, String> onInstanceInstalled) {
        this.context = context;
        this.launchSettings = launchSettings;
        this.onInstanceInstalled = Objects.requireNonNull(
                onInstanceInstalled, "onInstanceInstalled");
        this.runner = new DownloadTaskRunner(tasks);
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
        DownloadTaskSnapshot snapshot = context.downloads().captureTaskSnapshot();
        return downloadMod(file, gameDirectory, instanceId, fullVersionIsolation,
                snapshot, listener, token, onSuccess, onError);
    }

    private AsyncTaskHandle<ModDownloadResult> downloadMod(
            ModFile file,
            Path gameDirectory,
            String instanceId,
            boolean fullVersionIsolation,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token,
            Consumer<ModDownloadResult> onSuccess,
            Consumer<String> onError) {
        VersionIsolationMode isolationMode = fullVersionIsolation
                ? VersionIsolationMode.FULL
                : VersionIsolationMode.NONE;
        return context.runDownload(UiText.tr("operation.downloadMod", file.name()),
                () -> context.downloads().downloadMod(
                        file,
                        gameDirectory,
                        instanceId,
                        isolationMode,
                        snapshot,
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
        DownloadTaskSnapshot snapshot = context.downloads().captureTaskSnapshot();
        return downloadContent(type, file, gameDirectory, instanceId, fullVersionIsolation,
                snapshot, listener, token, onSuccess, onError);
    }

    private AsyncTaskHandle<ModDownloadResult> downloadContent(
            ModContentType type,
            ModFile file,
            Path gameDirectory,
            String instanceId,
            boolean fullVersionIsolation,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token,
            Consumer<ModDownloadResult> onSuccess,
            Consumer<String> onError) {
        VersionIsolationMode isolationMode = fullVersionIsolation
                ? VersionIsolationMode.FULL
                : VersionIsolationMode.NONE;
        return context.runDownload(UiText.tr(contentOperation(type,
                        "operation.downloadMod", "operation.downloadShader",
                        "operation.downloadResourcePack", "operation.downloadMap",
                        "operation.installModpack"), file.name()),
                () -> downloadContentNow(type, file, gameDirectory, instanceId,
                        isolationMode, snapshot, listener, token),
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
        DownloadTaskSnapshot snapshot = context.downloads().captureTaskSnapshot();
        return installModpack(file, gameDirectory, instanceName, snapshot,
                listener, token, onSuccess, onError);
    }

    private AsyncTaskHandle<ModDownloadResult> installModpack(
            ModFile file,
            Path gameDirectory,
            String instanceName,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token,
            Consumer<ModDownloadResult> onSuccess,
            Consumer<String> onError) {
        return context.runDownload(
                UiText.tr("operation.installModpack", file.name()),
                () -> installModpackNow(file, gameDirectory, instanceName, snapshot,
                        listener, token),
                onSuccess,
                onError);
    }

    private ModDownloadResult downloadContentNow(
            ModContentType type,
            ModFile file,
            Path gameDirectory,
            String instanceId,
            VersionIsolationMode isolationMode,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token) throws IOException, InterruptedException {
        return context.downloads().downloadContent(type, file, gameDirectory, instanceId,
                isolationMode, snapshot, listener, token);
    }

    private ModDownloadResult installModpackNow(
            ModFile file,
            Path gameDirectory,
            String instanceName,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token) throws IOException, InterruptedException {
        return context.downloads().installModpack(
                file, gameDirectory, instanceName, snapshot, listener, token);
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
        VersionIsolationMode isolationMode = type == ModContentType.MODPACK
                || settings.fullVersionIsolation()
                ? VersionIsolationMode.FULL
                : VersionIsolationMode.NONE;
        if (instanceId == null || instanceId.trim().isBlank()) {
            return startContentInstallWork(type, file, settings.gameDirectory(),
                    instanceId == null ? null : "", isolationMode, onSuccess, onError);
        }
        ContentInstallTarget target = new ContentInstallTarget(
                settings.gameDirectory(), instanceId, isolationMode);
        return startContentInstallAtTarget(type, file, target, onSuccess, onError);
    }

    DownloadTask startContentInstallAtTarget(ModContentType type, ModFile file,
                                             ContentInstallTarget target,
                                             Consumer<ModDownloadResult> onSuccess,
                                             Consumer<String> onError) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(target, "target");
        return startContentInstallWork(type, file, target.gameDirectory(),
                target.instanceId(), target.isolationMode(), onSuccess, onError);
    }

    private DownloadTask startContentInstallWork(ModContentType type, ModFile file,
                                                 Path gameDirectory, String instanceId,
                                                 VersionIsolationMode isolationMode,
                                                 Consumer<ModDownloadResult> onSuccess,
                                                 Consumer<String> onError) {
        String titleKey = contentOperation(type,
                "operation.downloadMod", "operation.downloadShader",
                "operation.downloadResourcePack", "operation.downloadMap",
                "operation.installModpack");
        boolean modpack = type == ModContentType.MODPACK;
        DownloadTaskSnapshot snapshot = context.downloads().captureTaskSnapshot();
        DownloadTaskRunner.Work<ModDownloadResult> work = modpack
                ? (listener, token) -> installModpackNow(
                        file, gameDirectory, instanceId, snapshot, listener, token)
                : (listener, token) -> downloadContentNow(
                        type, file, gameDirectory, instanceId, isolationMode, snapshot,
                        listener, token);
        return runner.startManaged(context,
                new DownloadTaskRunner.Spec(
                        titleKey, new Object[]{file.name()}, file.name()),
                UiText.tr(titleKey, file.name()),
                work,
                result -> publishContentSuccess(
                        modpack, gameDirectory, instanceId, result, onSuccess),
                onError,
                null);
    }

    DownloadTask startModUpdate(ModUpdateRequest request) {
        Objects.requireNonNull(request, "request");
        ModUpdateKey key = new ModUpdateKey(request.target(), request.currentFileName());
        DownloadTask active = activeModUpdates.get(key);
        if (active != null) {
            if (!active.isTerminal()) {
                return active;
            }
            clearModUpdate(key, active);
        }
        if (!submittingModUpdates.add(key)) {
            return null;
        }
        try {
            ContentInstallTarget target = request.target();
            String currentFileName = request.currentFileName();
            String titleKey = "operation.updateMod";
            DownloadTaskRunner.Spec spec = new DownloadTaskRunner.Spec(
                    titleKey, new Object[]{currentFileName}, currentFileName);
            DownloadTaskRunner.Work<ModDownloadResult> work = (listener, token) ->
                    context.instances().updateInstanceMod(
                            target.gameDirectory(),
                            target.instanceId(),
                            currentFileName,
                            request.latestFile(),
                            target.isolationMode(),
                            listener,
                            token);
            DownloadTask task = runner.startManaged(
                    context, spec, UiText.tr(titleKey, currentFileName), work,
                    null, null, null);
            registerModUpdate(key, task);
            return task;
        } finally {
            submittingModUpdates.remove(key);
        }
    }

    Optional<DownloadTask> activeModUpdate(ModUpdateRequest request) {
        Objects.requireNonNull(request, "request");
        return activeModUpdate(request.target(), request.currentFileName());
    }

    Optional<DownloadTask> activeModUpdate(ContentInstallTarget target,
                                           String currentFileName) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(currentFileName, "currentFileName");
        if (currentFileName.isBlank()) {
            return Optional.empty();
        }
        ModUpdateKey key = new ModUpdateKey(target, currentFileName);
        DownloadTask task = activeModUpdates.get(key);
        if (task == null) {
            return Optional.empty();
        }
        if (task.isTerminal()) {
            clearModUpdate(key, task);
            return Optional.empty();
        }
        return Optional.of(task);
    }

    long modUpdateGeneration(Path gameDirectory, String instanceId) {
        if (gameDirectory == null || instanceId == null || instanceId.isBlank()) {
            return 0L;
        }
        long none = modUpdateGenerations.getOrDefault(new ContentInstallTarget(
                gameDirectory, instanceId, VersionIsolationMode.NONE), 0L);
        long full = modUpdateGenerations.getOrDefault(new ContentInstallTarget(
                gameDirectory, instanceId, VersionIsolationMode.FULL), 0L);
        return none + full;
    }

    void disposeModUpdates() {
        List<Map.Entry<DownloadTask, Runnable>> listeners =
                new ArrayList<>(modUpdateListeners.entrySet());
        for (Map.Entry<DownloadTask, Runnable> entry : listeners) {
            entry.getKey().removeListener(entry.getValue());
        }
        modUpdateListeners.clear();
        activeModUpdates.clear();
        modUpdateGenerations.clear();
    }

    private void registerModUpdate(ModUpdateKey key, DownloadTask task) {
        if (task == null) {
            return;
        }
        activeModUpdates.put(key, task);
        Runnable listener = new Runnable() {
            @Override
            public void run() {
                clearModUpdate(key, task, this);
            }
        };
        modUpdateListeners.put(task, listener);
        task.addListener(listener);
        if (task.isTerminal()) {
            clearModUpdate(key, task, listener);
        }
    }

    private void clearModUpdate(ModUpdateKey key, DownloadTask task) {
        clearModUpdate(key, task, modUpdateListeners.get(task));
    }

    private void clearModUpdate(ModUpdateKey key, DownloadTask task, Runnable listener) {
        boolean removed = activeModUpdates.remove(key, task);
        if (listener != null && modUpdateListeners.remove(task, listener)) {
            task.removeListener(listener);
        }
        if (removed && task.state() == DownloadTaskState.SUCCEEDED) {
            modUpdateGenerations.merge(key.target(), 1L, Long::sum);
        }
    }

    private record ModUpdateKey(ContentInstallTarget target, String currentFileName) {
    }

    private void publishContentSuccess(boolean modpack,
                                       Path gameDirectory,
                                       String instanceId,
                                       ModDownloadResult result,
                                       Consumer<ModDownloadResult> onSuccess) {
        Throwable failure = null;
        if (modpack) {
            failure = runSuccessStep(failure,
                    () -> applySelectedVersion(gameDirectory, instanceId));
            failure = runSuccessStep(failure,
                    () -> onInstanceInstalled.accept(gameDirectory, instanceId));
        }
        if (onSuccess != null) {
            failure = runSuccessStep(failure, () -> onSuccess.accept(result));
        }
        rethrowCombined(failure);
    }

    private static Throwable runSuccessStep(Throwable first, Runnable action) {
        try {
            action.run();
            return first;
        } catch (RuntimeException | Error next) {
            return combineFailure(first, next);
        }
    }

    private static Throwable combineFailure(Throwable first, Throwable next) {
        if (first == null || first == next) {
            return next;
        }
        if (first instanceof Error firstError) {
            suppressDistinct(firstError, next);
            return firstError;
        }
        if (next instanceof Error nextError) {
            suppressDistinct(nextError, first);
            return nextError;
        }
        suppressDistinct(first, next);
        return first;
    }

    private static void suppressDistinct(Throwable primary, Throwable secondary) {
        if (primary == null || secondary == null || primary == secondary) {
            return;
        }
        for (Throwable suppressed : primary.getSuppressed()) {
            if (suppressed == secondary) {
                return;
            }
        }
        primary.addSuppressed(secondary);
    }

    private static void rethrowCombined(Throwable failure) {
        if (failure == null) {
            return;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        throw (RuntimeException) failure;
    }

    private void applySelectedVersion(Path installedGameDirectory, String instanceId) {
        LaunchSettings settings = launchSettings.get();
        if (settings == null) {
            return;
        }
        Path currentGameDirectory = settings.gameDirectory();
        if (currentGameDirectory == null) {
            return;
        }
        if (currentGameDirectory.toAbsolutePath().normalize()
                .equals(installedGameDirectory.toAbsolutePath().normalize())) {
            settings.setSelectedInstanceId(instanceId);
        }
    }
}
