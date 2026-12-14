package org.chs.camlauncher.front.viewmodel.download;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.name.InstanceNameCheck;
import org.chs.camlauncher.backend.loader.fabric.FabricApiVersion;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersion;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltApiVersion;
import org.chs.camlauncher.backend.runtime.model.JavaCompatibilityCheck;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.GenerationGuard;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 版本与加载器安装、安装前 Java 检查和任务编排。
 */
final class VersionInstallViewModel {
    private static final Logger LOGGER = LogManager.getLogger(VersionInstallViewModel.class);

    private final FrontendServices context;
    private final Supplier<LaunchSettings> launchSettings;
    private final DownloadTaskRunner runner;
    private final GenerationGuard javaCheckGuard = new GenerationGuard();
    private AsyncTaskHandle<JavaCompatibilityCheck> javaCheckTask;

    VersionInstallViewModel(FrontendServices context, DownloadTaskList tasks,
                            Supplier<LaunchSettings> launchSettings) {
        this.context = context;
        this.launchSettings = launchSettings;
        this.runner = new DownloadTaskRunner(tasks);
    }

    private static boolean needsJavaAdvice(DownloadRequest request) {
        return request.optiFine() != null
                || request.forge() != null
                || request.neoForge() != null;
    }

    AsyncTaskHandle<InstanceNameCheck> checkInstanceName(Path gameDirectory, String instanceId,
                                                         Consumer<InstanceNameCheck> onChecked,
                                                         Consumer<String> onError) {
        return context.runCheck(UiText.tr("operation.checkInstanceName"),
                () -> context.instances().checkInstanceName(gameDirectory, instanceId),
                onChecked, onError);
    }

    AsyncTaskHandle<InstalledVersion> downloadVersion(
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

    AsyncTaskHandle<InstalledVersion> downloadFabricVersion(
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

    AsyncTaskHandle<InstalledVersion> downloadQuiltVersion(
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

    AsyncTaskHandle<InstalledVersion> downloadForgeVersion(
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

    AsyncTaskHandle<JavaCompatibilityCheck> inspectJavaForInstall(
            String gameVersion,
            boolean forgeLike,
            Consumer<JavaCompatibilityCheck> onLoaded,
            Consumer<String> onError) {
        return context.runCheck(UiText.tr("settings.game.java.checking"),
                () -> context.launch().inspectJavaForLoaderInstall(gameVersion, forgeLike),
                onLoaded, onError);
    }

    AsyncTaskHandle<InstalledVersion> downloadNeoForgeVersion(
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

    AsyncTaskHandle<InstalledVersion> downloadForgeOptiFineVersion(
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

    void startVersionInstall(DownloadRequest request,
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
        long generation = javaCheckGuard.next();
        javaCheckTask = inspectJavaForInstall(request.version().id(), true,
                check -> {
                    if (!javaCheckGuard.isCurrent(generation)) {
                        return;
                    }
                    javaCheckTask = null;
                    if (check.compatible()) {
                        startVersionInstallNow(request, onStarted);
                    } else if (onJavaWarning != null) {
                        onJavaWarning.accept(check);
                    }
                },
                message -> {
                    if (!javaCheckGuard.isCurrent(generation)) {
                        return;
                    }
                    javaCheckTask = null;
                    if (onCheckError != null) {
                        onCheckError.accept(message);
                    }
                });
    }

    void startVersionInstallNow(DownloadRequest request,
                                Consumer<DownloadTask> onStarted) {
        DownloadTaskRunner.Start<InstalledVersion> starter =
                (telemetry, token, success, failure) -> {
                    Runnable done = () -> success.accept(null);
                    if (request.optiFine() != null) {
                        return downloadForgeOptiFineVersion(request.version().id(),
                                request.instanceId(), request.forge(), request.optiFine(),
                                request.gameDirectory(), telemetry, token, done, failure);
                    }
                    if (request.forge() != null) {
                        return downloadForgeVersion(request.version().id(), request.instanceId(),
                                request.forge(), request.gameDirectory(), telemetry, token,
                                done, failure);
                    }
                    if (request.fabricLoader() != null) {
                        return downloadFabricVersion(request.version().id(), request.instanceId(),
                                request.fabricLoader().version(), request.fabricApi(),
                                request.gameDirectory(), telemetry, token, done, failure);
                    }
                    if (request.quiltLoader() != null) {
                        return downloadQuiltVersion(request.version().id(), request.instanceId(),
                                request.quiltLoader().version(), request.quiltApi(),
                                request.gameDirectory(), telemetry, token, done, failure);
                    }
                    if (request.neoForge() != null) {
                        return downloadNeoForgeVersion(request.version().id(), request.instanceId(),
                                request.neoForge(), request.gameDirectory(), telemetry, token,
                                done, failure);
                    }
                    return downloadVersion(request.version().id(), request.instanceId(),
                            request.gameDirectory(), telemetry, token, done, failure);
                };
        runner.start(new DownloadTaskRunner.Spec(
                        "download.progress.title",
                        new Object[]{request.instanceId()},
                        request.instanceId()),
                starter,
                ignored -> applySelectedVersion(request.instanceId()),
                null,
                onStarted);
    }

    void cancelJavaCompatibilityCheck() {
        javaCheckGuard.invalidate();
        if (javaCheckTask != null) {
            javaCheckTask.cancel();
            javaCheckTask = null;
        }
    }

    private void applySelectedVersion(String instanceId) {
        LaunchSettings settings = launchSettings.get();
        if (settings != null) {
            settings.setSelectedInstanceId(instanceId);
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
