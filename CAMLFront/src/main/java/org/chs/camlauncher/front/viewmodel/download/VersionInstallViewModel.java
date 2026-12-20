package org.chs.camlauncher.front.viewmodel.download;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.instance.name.InstanceNameCheck;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.install.InstallJavaAdvice;
import org.chs.camlauncher.backend.runtime.model.JavaCompatibilityCheck;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.GenerationGuard;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;

import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 版本与加载器安装、安装前 Java 检查和任务编排。
 */
final class VersionInstallViewModel {
    private static final Logger LOGGER = LogManager.getLogger(VersionInstallViewModel.class);

    private final FrontendServices context;
    private final Supplier<LaunchSettings> launchSettings;
    private final BiConsumer<Path, String> onInstanceInstalled;
    private final DownloadTaskRunner runner;
    private final GenerationGuard javaCheckGuard = new GenerationGuard();
    private AsyncTaskHandle<JavaCompatibilityCheck> javaCheckTask;

    VersionInstallViewModel(FrontendServices context, DownloadTaskList tasks,
                            Supplier<LaunchSettings> launchSettings) {
        this(context, tasks, launchSettings, (gameDirectory, instanceId) -> {
        });
    }

    VersionInstallViewModel(FrontendServices context, DownloadTaskList tasks,
                            Supplier<LaunchSettings> launchSettings,
                            BiConsumer<Path, String> onInstanceInstalled) {
        this.context = context;
        this.launchSettings = launchSettings;
        this.onInstanceInstalled = Objects.requireNonNull(
                onInstanceInstalled, "onInstanceInstalled");
        this.runner = new DownloadTaskRunner(tasks);
    }

    AsyncTaskHandle<InstanceNameCheck> checkInstanceName(Path gameDirectory, String instanceId,
                                                         Consumer<InstanceNameCheck> onChecked,
                                                         Consumer<String> onError) {
        return context.runCheck(UiText.tr("operation.checkInstanceName"),
                () -> context.instances().checkInstanceName(gameDirectory, instanceId),
                onChecked, onError);
    }

    void startVersionInstall(InstallRequest request,
                             Consumer<DownloadTask> onStarted,
                             Consumer<JavaCompatibilityCheck> onJavaWarning,
                             Consumer<String> onCheckError) {
        Objects.requireNonNull(request, "request");
        DownloadTaskSnapshot initialSnapshot = context.downloads().captureTaskSnapshot();
        checkInstallJava(request,
                () -> {
                    if (sourceChanged(initialSnapshot)) {
                        if (onCheckError != null) {
                            onCheckError.accept(UiText.tr("download.setup.selectionExpired"));
                        }
                        return;
                    }
                    startVersionInstallNow(request, onStarted);
                },
                check -> {
                    if (sourceChanged(initialSnapshot)) {
                        if (onCheckError != null) {
                            onCheckError.accept(UiText.tr("download.setup.selectionExpired"));
                        }
                        return;
                    }
                    if (onJavaWarning != null) {
                        onJavaWarning.accept(check);
                    }
                },
                onCheckError);
    }

    void checkInstallJava(InstallRequest request,
                          Runnable onCompatible,
                          Consumer<JavaCompatibilityCheck> onWarning,
                          Consumer<String> onCheckError) {
        checkInstallJava(request, onCompatible, onWarning, onCheckError, () -> {
        });
    }

    void checkInstallJava(InstallRequest request,
                          Runnable onCompatible,
                          Consumer<JavaCompatibilityCheck> onWarning,
                          Consumer<String> onCheckError,
                          Runnable onNotSubmitted) {
        Objects.requireNonNull(request, "request");
        cancelJavaCompatibilityCheck();
        InstallJavaAdvice advice = request.loader().javaAdvice();
        if (advice == InstallJavaAdvice.NONE) {
            if (onCompatible != null) {
                onCompatible.run();
            }
            return;
        }
        long generation = javaCheckGuard.next();
        AtomicBoolean settled = new AtomicBoolean(false);
        AsyncTaskHandle<JavaCompatibilityCheck> task = context.runCheck(
                UiText.tr("settings.game.java.checking"),
                () -> context.launch().inspectJavaForLoaderInstall(
                        request.gameVersion(), advice == InstallJavaAdvice.FORGE),
                check -> {
                    if (!javaCheckGuard.isCurrent(generation)) {
                        return;
                    }
                    settled.set(true);
                    javaCheckTask = null;
                    if (check.compatible()) {
                        if (onCompatible != null) {
                            onCompatible.run();
                        }
                    } else if (onWarning != null) {
                        onWarning.accept(check);
                    }
                },
                message -> {
                    if (!javaCheckGuard.isCurrent(generation)) {
                        return;
                    }
                    settled.set(true);
                    javaCheckTask = null;
                    if (onCheckError != null) {
                        onCheckError.accept(message);
                    }
                });
        if (task == null || task.isCancelled()) {
            javaCheckTask = null;
            if (!settled.get()
                    && javaCheckGuard.isCurrent(generation)
                    && onNotSubmitted != null) {
                onNotSubmitted.run();
            }
            return;
        }
        if (!settled.get() && javaCheckGuard.isCurrent(generation)) {
            javaCheckTask = task;
        }
    }

    void startVersionInstallNow(InstallRequest request,
                                Consumer<DownloadTask> onStarted) {
        DownloadTaskSnapshot snapshot = context.downloads().captureTaskSnapshot();
        startVersionInstallNow(request, snapshot, onStarted);
    }

    void startVersionInstallNow(InstallRequest request,
                                DownloadTaskSnapshot snapshot,
                                Consumer<DownloadTask> onStarted) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(snapshot, "snapshot");
        String id = request.instanceId().value();
        LaunchSettings settings = launchSettings.get();
        VersionIsolationMode isolationMode = settings == null || settings.fullVersionIsolation()
                ? VersionIsolationMode.FULL
                : VersionIsolationMode.NONE;
        DownloadTaskRunner.Work<InstalledVersion> work = (telemetry, token) ->
                context.downloads().installInstance(
                        request, isolationMode, snapshot, telemetry, token);
        runner.startManaged(context,
                new DownloadTaskRunner.Spec("download.progress.title", new Object[]{id}, id),
                InstallPresentation.operation(request),
                work,
                installed -> publishInstalled(request, installed),
                null,
                onStarted);
    }

    private void publishInstalled(InstallRequest request, InstalledVersion installed) {
        try {
            LOGGER.info("实例安装完成: {} / {} -> {}", installed.id(),
                    request.gameVersion(), installed.gameDirectory());
        } catch (RuntimeException ignored) {
        }
        try {
            context.sendLog(InstallPresentation.success(request));
        } catch (RuntimeException ignored) {
        }
        try {
            applySelectedVersion(launchSettings.get(), installed);
        } finally {
            onInstanceInstalled.accept(installed.gameDirectory(), installed.id());
        }
    }

    private boolean sourceChanged(DownloadTaskSnapshot initialSnapshot) {
        return context.downloads().captureTaskSnapshot().sourceRevision()
                != initialSnapshot.sourceRevision();
    }

    void cancelJavaCompatibilityCheck() {
        javaCheckGuard.invalidate();
        if (javaCheckTask != null) {
            javaCheckTask.cancel();
            javaCheckTask = null;
        }
    }

    static void applySelectedVersion(LaunchSettings settings, InstalledVersion installed) {
        if (settings != null && settings.gameDirectory() != null
                && settings.gameDirectory().toAbsolutePath().normalize().equals(
                        installed.gameDirectory().toAbsolutePath().normalize())) {
            settings.setSelectedInstanceId(installed.id());
        }
    }
}
