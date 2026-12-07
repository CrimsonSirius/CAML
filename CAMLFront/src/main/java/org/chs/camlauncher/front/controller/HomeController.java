package org.chs.camlauncher.front.controller;

import javafx.application.Platform;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.instance.content.InstanceDetails;
import org.chs.camlauncher.backend.instance.content.InstanceModUpdate;
import org.chs.camlauncher.backend.instance.layout.GameDirectoryInfo;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.launch.GameLaunch;
import org.chs.camlauncher.backend.launch.LaunchOptions;
import org.chs.camlauncher.backend.launch.process.GameExit;
import org.chs.camlauncher.backend.launch.process.ProcessListener;
import org.chs.camlauncher.backend.mod.model.ModDownloadResult;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.runtime.model.JavaCompatibilityCheck;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.AccountChoice;
import org.chs.camlauncher.front.text.UiText;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 主页控制器：启动游戏、日志/状态回调和实例目录扫描。
 */
public final class HomeController {
    private final ControllerContext context;
    private final AtomicBoolean launchActive = new AtomicBoolean();
    private BiConsumer<String, Boolean> onStatusChanged;
    private Runnable onLaunchFinished;
    private Runnable onGameStarted;
    private Consumer<String> onLaunchFailed;
    private Consumer<GameExitNotice> onGameExited;
    private Consumer<GameDirectoryInfo> onGameDirectoryInspected;
    HomeController(ControllerContext context) {
        this.context = Objects.requireNonNull(context, "context");
    }

    static VersionIsolationMode isolationMode(boolean fullVersionIsolation) {
        return fullVersionIsolation ? VersionIsolationMode.FULL : VersionIsolationMode.NONE;
    }

    public static String exitMessageKey(GameExit exit) {
        return switch (exit.type()) {
            case NORMAL -> "log.gameProcess.exit.normal";
            case USER_STOPPED -> "log.gameProcess.exit.userStopped";
            case JVM_START_FAILED -> "log.gameProcess.exit.jvmStartFailed";
            case GAME_CRASHED -> "log.gameProcess.exit.crashed";
            case PERMISSION_DENIED -> "log.gameProcess.exit.permission";
            case UNKNOWN -> "log.gameProcess.exit.unknown";
        };
    }

    public void setOnLogReceived(Consumer<String> onLogReceived) {
        context.setLogSink(onLogReceived);
    }

    public void setOnStatusChanged(BiConsumer<String, Boolean> onStatusChanged) {
        this.onStatusChanged = onStatusChanged;
    }

    public void setOnLaunchFinished(Runnable onLaunchFinished) {
        this.onLaunchFinished = onLaunchFinished;
    }

    public void setOnGameStarted(Runnable onGameStarted) {
        this.onGameStarted = onGameStarted;
    }

    public void setOnLaunchFailed(Consumer<String> onLaunchFailed) {
        this.onLaunchFailed = onLaunchFailed;
    }

    public void setOnGameExited(Consumer<GameExitNotice> onGameExited) {
        this.onGameExited = onGameExited;
    }

    public void setOnGameDirectoryInspected(Consumer<GameDirectoryInfo> onGameDirectoryInspected) {
        this.onGameDirectoryInspected = onGameDirectoryInspected;
    }

    /**
     * 异步检查 Linux 启动环境；检查结果不参与是否启动游戏的判断。
     */
    public AsyncTaskHandle<Boolean> checkXrandrWarning(
            String version, Path gameDirectory, Consumer<Boolean> onChecked) {
        return context.runCheck(UiText.tr("operation.launchGame", version),
                () -> context.launch().needsXrandrWarning(version, gameDirectory),
                onChecked, null);
    }

    /**
     * 在指定游戏目录启动游戏。
     *
     * <p>这里只负责组装参数和派发后台任务；真正的安装、登录、Java 选择和进程启动
     * 都由 {@code CAMLBackend#launchGame} 在后端完成。</p>
     */
    public AsyncTaskHandle<GameLaunch> startGame(String version, String username, int memoryMb,
                                                 Path gameDirectory, boolean fullVersionIsolation,
                                                 String jvmArguments) {
        return startGame(version, username, AccountChoice.OFFLINE, memoryMb,
                gameDirectory, fullVersionIsolation, jvmArguments);
    }

    /**
     * 按账号选择启动游戏。
     *
     * @param accountChoice {@link AccountChoice#OFFLINE} 使用离线用户名；
     *                      {@link AccountChoice#DEFAULT} 走“实例账号 → 全局账号”。
     *                      其他值作为账号 id 直接使用
     */
    public AsyncTaskHandle<GameLaunch> startGame(String version, String username, String accountChoice,
                                                 int memoryMb, Path gameDirectory,
                                                 boolean fullVersionIsolation, String jvmArguments) {
        return startGame(version, username, accountChoice, memoryMb, gameDirectory,
                fullVersionIsolation, jvmArguments, false);
    }

    public AsyncTaskHandle<GameLaunch> startGame(String version, String username, String accountChoice,
                                                 int memoryMb, Path gameDirectory,
                                                 boolean fullVersionIsolation, String jvmArguments,
                                                 boolean allowIncompatibleJava) {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        LaunchOptions options = new LaunchOptions(
                null, memoryMb, null, null, false,
                context.settings().parseJvmArguments(jvmArguments), List.of(), Map.of()
        );

        DownloadListener downloadListener = new ThrottledDownloadLogger();
        ProcessListener processListener = createProcessListener(version, gameDirectory);
        VersionIsolationMode isolationMode = isolationMode(fullVersionIsolation);

        launchActive.set(true);
        sendStatus(UiText.tr("status.starting", version), false);
        return context.runLaunch(UiText.tr("operation.launchGame", version),
                () -> launch(version, gameDirectory, username, accountChoice,
                        options, isolationMode, allowIncompatibleJava,
                        downloadListener, processListener),
                launch -> {
                    saveLastLaunchedInstance(version);
                    if (!launchActive.get()) {
                        return;
                    }
                    sendStatus(UiText.tr("status.started"), false);
                    notifyGameStarted();
                },
                message -> {
                    launchActive.set(false);
                    sendStatus(UiText.tr("status.launchFailedDetail", message), true);
                    notifyLaunchFinished();
                    notifyLaunchFailed(message);
                });
    }

    private GameLaunch launch(String version, Path gameDirectory, String username,
                              String accountChoice, LaunchOptions options,
                              VersionIsolationMode isolationMode,
                              boolean allowIncompatibleJava,
                              DownloadListener downloadListener,
                              ProcessListener processListener)
            throws IOException, InterruptedException {
        if (accountChoice == null || AccountChoice.OFFLINE.equals(accountChoice)) {
            return context.launch().launchGame(version, gameDirectory, username, options,
                    isolationMode, allowIncompatibleJava, downloadListener, processListener);
        }
        String accountId = AccountChoice.DEFAULT.equals(accountChoice) ? null : accountChoice;
        return context.launch().launchGameWithAccount(version, gameDirectory, accountId,
                options, isolationMode, allowIncompatibleJava, downloadListener, processListener);
    }

    public AsyncTaskHandle<JavaCompatibilityCheck> checkJavaCompatibility(
            String version, Path gameDirectory,
            Consumer<JavaCompatibilityCheck> onChecked, Consumer<String> onError) {
        return context.runCheck(UiText.tr("operation.launchGame", version),
                () -> context.launch().checkJavaCompatibility(version, gameDirectory),
                onChecked, onError);
    }

    private ProcessListener createProcessListener(String version, Path gameDirectory) {
        return new ProcessListener() {
            @Override
            public void onLog(String line, boolean error) {
                context.sendLog(error ? "[ERR] " + line : line);
            }

            @Override
            public void onExit(GameExit exit) {
                launchActive.set(false);
                String message = UiText.tr(exitMessageKey(exit), exit.exitCode());
                if (exit.isFailure()) {
                    context.markFailure();
                }
                context.sendLog(message);
                for (var finding : exit.crashAnalysis().findings()) {
                    context.sendLog(UiText.tr("crash.analysis.finding",
                            UiText.tr(finding.code(), finding.args().toArray())));
                }
                sendStatus(message, exit.isFailure());
                if (exit.isFailure()) {
                    notifyGameExited(new GameExitNotice(exit, version, gameDirectory, message));
                }
                notifyLaunchFinished();
            }
        };
    }

    private void saveLastLaunchedInstance(String version) {
        context.executeSettings(
                UiText.tr("operation.saveLastInstance"),
                () -> context.settings().setLastLaunchedInstanceId(version)
        );
    }

    public AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(Path directory) {
        return inspectGameDirectory(directory, onGameDirectoryInspected);
    }

    public AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback) {
        return context.inspectGameDirectory(directory, callback);
    }

    public AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback, Consumer<String> onError) {
        return context.inspectGameDirectory(directory, callback, onError);
    }

    public AsyncTaskHandle<InstanceDetails> inspectInstance(
            Path gameDirectory, String instanceId,
            Consumer<InstanceDetails> callback, Consumer<String> onError) {
        if (gameDirectory == null) {
            return null;
        }
        return context.runCheck(UiText.tr("operation.inspectInstance"),
                () -> context.instances().inspectInstance(gameDirectory, instanceId),
                callback, onError);
    }

    public AsyncTaskHandle<Void> openInstanceFolder(
            Path gameDirectory, String instanceId,
            Runnable onOpened, Consumer<String> onError) {
        if (gameDirectory == null) {
            return null;
        }
        return context.runJava(UiText.tr("operation.openInstanceFolder"), () -> {
            context.instances().openInstanceFolder(gameDirectory, instanceId);
            return null;
        }, ignored -> {
            if (onOpened != null) {
                onOpened.run();
            }
        }, onError);
    }

    public AsyncTaskHandle<Void> openInstanceContentFolder(
            Path gameDirectory, String instanceId, String directoryName,
            Runnable onOpened, Consumer<String> onError) {
        if (gameDirectory == null) {
            return null;
        }
        return context.runJava(UiText.tr("operation.openInstanceContentFolder"), () -> {
            context.instances().openInstanceContentFolder(
                    gameDirectory, instanceId, directoryName);
            return null;
        }, ignored -> {
            if (onOpened != null) {
                onOpened.run();
            }
        }, onError);
    }

    public AsyncTaskHandle<Void> openInstanceLogsFolder(
            Path gameDirectory, String instanceId,
            Runnable onOpened, Consumer<String> onError) {
        if (gameDirectory == null || instanceId == null || instanceId.isBlank()) {
            return null;
        }
        return context.runJava(UiText.tr("operation.openInstanceLogsFolder"), () -> {
            context.instances().openInstanceLogsFolder(gameDirectory, instanceId);
            return null;
        }, ignored -> {
            if (onOpened != null) {
                onOpened.run();
            }
        }, onError);
    }

    public AsyncTaskHandle<Void> openInstanceCrashReportsFolder(
            Path gameDirectory, String instanceId,
            Runnable onOpened, Consumer<String> onError) {
        if (gameDirectory == null || instanceId == null || instanceId.isBlank()) {
            return null;
        }
        return context.runJava(UiText.tr("operation.openInstanceCrashReportsFolder"), () -> {
            context.instances().openInstanceContentFolder(
                    gameDirectory, instanceId, "crash-reports");
            return null;
        }, ignored -> {
            if (onOpened != null) {
                onOpened.run();
            }
        }, onError);
    }

    public AsyncTaskHandle<Void> openLauncherLog(
            Runnable onOpened, Consumer<String> onError) {
        return context.runJava(UiText.tr("operation.openLauncherLog"), () -> {
            context.launch().openLauncherLog();
            return null;
        }, ignored -> {
            if (onOpened != null) {
                onOpened.run();
            }
        }, onError);
    }

    public AsyncTaskHandle<byte[]> loadInstanceModIcon(
            Path gameDirectory, String instanceId, String fileName,
            Consumer<byte[]> onLoaded, Consumer<String> onError) {
        if (gameDirectory == null) {
            return null;
        }
        return context.runIcon(UiText.tr("operation.loadInstanceModIcon"),
                () -> context.instances().loadInstanceModIcon(gameDirectory, instanceId, fileName),
                onLoaded, onError);
    }

    public AsyncTaskHandle<Void> setModDisabled(
            Path gameDirectory, String instanceId, String fileName, boolean disabled,
            Runnable onSuccess, Consumer<String> onError) {
        if (gameDirectory == null) {
            return null;
        }
        return context.runSettings(UiText.tr("operation.setModDisabled"), () -> {
            context.instances().setModDisabled(gameDirectory, instanceId, fileName, disabled);
            return null;
        }, ignored -> {
            if (onSuccess != null) {
                onSuccess.run();
            }
        }, onError);
    }

    public AsyncTaskHandle<Void> setResourcePackDisabled(
            Path gameDirectory, String instanceId, String fileName, boolean disabled,
            Runnable onSuccess, Consumer<String> onError) {
        if (gameDirectory == null) {
            return null;
        }
        return context.runSettings(UiText.tr("operation.setResourcePackDisabled"), () -> {
            context.instances().setResourcePackDisabled(
                    gameDirectory, instanceId, fileName, disabled);
            return null;
        }, ignored -> {
            if (onSuccess != null) {
                onSuccess.run();
            }
        }, onError);
    }

    public AsyncTaskHandle<List<InstanceModUpdate>> checkInstanceModUpdates(
            Path gameDirectory, String instanceId,
            Consumer<List<InstanceModUpdate>> onLoaded, Consumer<String> onError) {
        if (gameDirectory == null) {
            return null;
        }
        return context.runMetadata(UiText.tr("operation.checkModUpdates"),
                () -> context.instances().checkInstanceModUpdates(gameDirectory, instanceId),
                onLoaded, onError);
    }

    public AsyncTaskHandle<ModDownloadResult> updateInstanceMod(
            Path gameDirectory, String instanceId, String currentFileName, ModFile latestFile,
            DownloadListener listener,
            Consumer<ModDownloadResult> onSuccess, Consumer<String> onError) {
        return context.runDownload(UiText.tr("operation.updateMod", currentFileName),
                () -> context.instances().updateInstanceMod(
                        gameDirectory, instanceId, currentFileName, latestFile, listener),
                onSuccess, onError);
    }

    private void notifyLaunchFinished() {
        if (onLaunchFinished != null) {
            Platform.runLater(onLaunchFinished);
        }
    }

    private void notifyGameStarted() {
        if (onGameStarted != null) {
            Platform.runLater(onGameStarted);
        }
    }

    private void notifyLaunchFailed(String message) {
        if (onLaunchFailed != null) {
            Platform.runLater(() -> onLaunchFailed.accept(message));
        }
    }

    private void notifyGameExited(GameExitNotice notice) {
        if (onGameExited != null) {
            Platform.runLater(() -> onGameExited.accept(notice));
        }
    }

    private void sendStatus(String status, boolean error) {
        if (onStatusChanged != null) {
            Platform.runLater(() -> onStatusChanged.accept(status, error));
        }
    }

    public record GameExitNotice(GameExit exit, String instanceId, Path gameDirectory,
                                 String message) {
    }

    /**
     * 下载进度节流器，避免把每个 8KB 写入都刷进日志框。
     */
    private final class ThrottledDownloadLogger implements DownloadListener {
        private String lastLabel;
        private int lastPercent = -1;

        @Override
        public synchronized void onProgress(DownloadProgress progress) {
            boolean finished = progress.total() > 0 && progress.downloaded() >= progress.total();
            boolean labelChanged = lastLabel == null || !lastLabel.equals(progress.label());

            if (labelChanged) {
                lastLabel = progress.label();
                lastPercent = -1;
            } else if (!finished) {
                int percent = progress.total() > 0
                        ? (int) (progress.downloaded() * 100 / progress.total())
                        : -1;
                if (percent < 0 || percent < lastPercent + 10) {
                    return;
                }
                lastPercent = percent;
            }

            if (progress.total() > 0) {
                context.sendLog(UiText.tr("log.download.progress",
                        progress.label(), progress.downloaded(), progress.total()));
            } else {
                context.sendLog(UiText.tr("log.download.progressNoTotal",
                        progress.label(), progress.downloaded()));
            }
        }
    }
}
