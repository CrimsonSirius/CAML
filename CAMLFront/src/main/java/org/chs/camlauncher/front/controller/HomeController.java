package org.chs.camlauncher.front.controller;

import javafx.application.Platform;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.instance.content.InstanceDetails;
import org.chs.camlauncher.backend.instance.content.InstanceModUpdate;
import org.chs.camlauncher.backend.instance.layout.GameDirectoryInfo;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.launch.GameLaunch;
import org.chs.camlauncher.backend.launch.GameSessionManager;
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
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 主页控制器：启动游戏、日志/状态回调和实例目录扫描。
 */
public final class HomeController {
    private final ControllerContext context;
    private final Map<String, AsyncTaskHandle<?>> sessionTasks = new ConcurrentHashMap<>();
    private final Map<GameSessionManager.InstanceKey, SessionStatus> sessionStatuses =
            new ConcurrentHashMap<>();
    private final Map<String, JavaCompatibilityCheck> pendingJavaWarnings =
            new ConcurrentHashMap<>();
    private final Deque<GameExitNotice> pendingGameExits = new ArrayDeque<>();
    private final Object sessionStateLock = new Object();
    private Runnable onSessionsChanged;
    private Consumer<LaunchFailureNotice> onLaunchFailed;
    private Consumer<GameExitNotice> onGameExited;
    private Consumer<GameDirectoryInfo> onGameDirectoryInspected;
    private GameExitNotice activeGameExit;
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

    public void setOnSessionsChanged(Runnable onSessionsChanged) {
        this.onSessionsChanged = onSessionsChanged;
    }

    public void setOnLaunchFailed(Consumer<LaunchFailureNotice> onLaunchFailed) {
        this.onLaunchFailed = onLaunchFailed;
    }

    public void setOnGameExited(Consumer<GameExitNotice> onGameExited) {
        this.onGameExited = onGameExited;
        if (activeGameExit != null) {
            onGameExited.accept(activeGameExit);
        } else {
            showNextGameExit();
        }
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
        return startGame(version, username, AccountChoice.OFFLINE, memoryMb, gameDirectory,
                fullVersionIsolation, jvmArguments, false);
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
        Optional<GameSessionManager.Session> session = beginSession(version, gameDirectory);
        return session.map(value -> startGame(value.sessionId(), version, username, accountChoice,
                        memoryMb, gameDirectory, fullVersionIsolation, jvmArguments,
                        allowIncompatibleJava))
                .orElse(null);
    }

    public Optional<GameSessionManager.Session> beginSession(String version, Path gameDirectory) {
        if (version == null || version.isBlank() || gameDirectory == null) {
            return Optional.empty();
        }
        Optional<GameSessionManager.Session> session;
        synchronized (sessionStateLock) {
            session = context.launch().beginSession(version, gameDirectory);
            session.ifPresent(value -> setSessionStatus(
                    value.instance(), UiText.tr("status.starting", version), false));
        }
        session.ifPresent(value -> {
            notifySessionsChanged();
        });
        return session;
    }

    public Optional<GameSessionManager.Session> sessionFor(String version, Path gameDirectory) {
        if (version == null || version.isBlank() || gameDirectory == null) {
            return Optional.empty();
        }
        return context.launch().currentSession(version, gameDirectory);
    }

    public boolean isSessionActive(String sessionId) {
        return context.launch().activeSession(sessionId).isPresent();
    }

    public Optional<SessionStatus> statusFor(String version, Path gameDirectory) {
        if (version == null || version.isBlank() || gameDirectory == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(sessionStatuses.get(
                new GameSessionManager.InstanceKey(gameDirectory, version)));
    }

    public void requireJavaConfirmation(String sessionId, JavaCompatibilityCheck check) {
        if (!isSessionActive(sessionId)) {
            return;
        }
        pendingJavaWarnings.put(sessionId, check);
        notifySessionsChanged();
    }

    public Optional<JavaCompatibilityCheck> pendingJavaWarning(String sessionId) {
        return Optional.ofNullable(pendingJavaWarnings.get(sessionId));
    }

    public void clearJavaConfirmation(String sessionId) {
        pendingJavaWarnings.remove(sessionId);
    }

    public AsyncTaskHandle<GameLaunch> startGame(String sessionId, String version, String username,
                                                 String accountChoice, int memoryMb,
                                                 Path gameDirectory, boolean fullVersionIsolation,
                                                 String jvmArguments,
                                                 boolean allowIncompatibleJava) {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Optional<GameSessionManager.Session> active = context.launch().activeSession(sessionId);
        if (active.isEmpty()
                || active.get().state() != GameSessionManager.State.STARTING
                || !active.get().instance().instanceId().equals(version)
                || !active.get().instance().gameDirectory().equals(
                gameDirectory.toAbsolutePath().normalize())) {
            return null;
        }
        GameSessionManager.Session session = active.get();
        LaunchOptions options = new LaunchOptions(
                null, memoryMb, null, null, false,
                context.settings().parseJvmArguments(jvmArguments), List.of(), Map.of()
        );

        DownloadListener downloadListener = new ThrottledDownloadLogger(logPrefix(session));
        ProcessListener processListener = createProcessListener(session);
        VersionIsolationMode isolationMode = isolationMode(fullVersionIsolation);

        AsyncTaskHandle<GameLaunch> task = context.runLaunch(
                UiText.tr("operation.launchGame", version),
                () -> launch(session, version, gameDirectory, username, accountChoice,
                        options, isolationMode, allowIncompatibleJava,
                        downloadListener, processListener),
                launch -> handleLaunchSuccess(session, launch),
                message -> failSession(session.sessionId(), message));
        if (task != null) {
            sessionTasks.put(sessionId, task);
        }
        return task;
    }

    private GameLaunch launch(GameSessionManager.Session session,
                              String version, Path gameDirectory, String username,
                              String accountChoice, LaunchOptions options,
                              VersionIsolationMode isolationMode,
                              boolean allowIncompatibleJava,
                              DownloadListener downloadListener,
                              ProcessListener processListener)
            throws IOException, InterruptedException {
        if (accountChoice == null || AccountChoice.OFFLINE.equals(accountChoice)) {
            return context.launch().launchGame(session.sessionId(),
                    version, gameDirectory, username, options,
                    isolationMode, allowIncompatibleJava, downloadListener, processListener);
        }
        String accountId = AccountChoice.DEFAULT.equals(accountChoice) ? null : accountChoice;
        return context.launch().launchGameWithAccount(session.sessionId(),
                version, gameDirectory, accountId,
                options, isolationMode, allowIncompatibleJava, downloadListener, processListener);
    }

    public AsyncTaskHandle<JavaCompatibilityCheck> checkJavaCompatibility(String sessionId,
            String version, Path gameDirectory,
            Consumer<JavaCompatibilityCheck> onChecked, Consumer<String> onError) {
        if (!isSessionActive(sessionId)) {
            return null;
        }
        AsyncTaskHandle<JavaCompatibilityCheck> task = context.runLaunchCheck(
                UiText.tr("operation.launchGame", version),
                () -> context.launch().checkJavaCompatibility(version, gameDirectory),
                onChecked, onError);
        if (task != null) {
            sessionTasks.put(sessionId, task);
        }
        return task;
    }

    private ProcessListener createProcessListener(GameSessionManager.Session session) {
        return new ProcessListener() {
            @Override
            public void onLog(String line, boolean error) {
            }

            @Override
            public void onLog(String sessionId, String line, boolean error) {
                if (!session.sessionId().equals(sessionId)) {
                    return;
                }
                context.sendLog(logPrefix(session) + (error ? "[ERR] " : "") + line);
            }

            @Override
            public void onExit(String sessionId, GameExit exit, Path gameDataDirectory) {
                if (session.sessionId().equals(sessionId)) {
                    handleProcessExit(session, exit, gameDataDirectory);
                }
            }
        };
    }

    private void handleLaunchSuccess(GameSessionManager.Session session, GameLaunch launch) {
        synchronized (sessionStateLock) {
            if (!session.sessionId().equals(launch.sessionId())
                    || context.launch().activeSession(session.sessionId())
                    .filter(current -> current.state() == GameSessionManager.State.RUNNING)
                    .isEmpty()) {
                return;
            }
            setSessionStatus(session.instance(), UiText.tr("status.started"), false);
        }
        sessionTasks.remove(session.sessionId());
        saveLastLaunchedInstance(session.instance().instanceId());
        notifySessionsChanged();
    }

    private void handleProcessExit(GameSessionManager.Session session, GameExit exit,
                                   Path gameDataDirectory) {
        Optional<GameSessionManager.Session> finished;
        synchronized (sessionStateLock) {
            finished = latestTerminal(session, GameSessionManager.State.EXITED);
            if (finished.isPresent()) {
                setSessionStatus(session.instance(),
                        UiText.tr(exitMessageKey(exit), exit.exitCode()), exit.isFailure());
            }
        }
        if (finished.isEmpty()) {
            return;
        }
        pendingJavaWarnings.remove(session.sessionId());
        sessionTasks.remove(session.sessionId());
        String message = UiText.tr(exitMessageKey(exit), exit.exitCode());
        if (exit.isFailure()) {
            context.markFailure();
        }
        context.sendLog(logPrefix(session) + message);
        for (var finding : exit.crashAnalysis().findings()) {
            context.sendLog(logPrefix(session) + UiText.tr("crash.analysis.finding",
                    UiText.tr(finding.code(), finding.args().toArray())));
        }
        notifySessionsChanged();
        if (exit.isFailure()) {
            notifyGameExited(new GameExitNotice(
                    session.sessionId(), exit, session.instance().instanceId(),
                    gameDataDirectory, message));
        }
    }

    public void failSession(String sessionId, String message) {
        Optional<GameSessionManager.Session> finished;
        synchronized (sessionStateLock) {
            finished = context.launch().failSession(sessionId)
                    .filter(session -> isLatest(session));
            finished.ifPresent(session -> setSessionStatus(session.instance(), message, true));
        }
        if (finished.isEmpty()) {
            return;
        }
        pendingJavaWarnings.remove(sessionId);
        AsyncTaskHandle<?> task = sessionTasks.remove(sessionId);
        if (task != null) {
            task.cancel();
        }
        GameSessionManager.Session session = finished.get();
        context.sendLog(logPrefix(session) + message);
        notifySessionsChanged();
        notifyLaunchFailed(new LaunchFailureNotice(
                session.sessionId(), session.instance().instanceId(),
                session.instance().gameDirectory(), message));
    }

    public void cancelSession(String sessionId) {
        Optional<GameSessionManager.Session> finished;
        synchronized (sessionStateLock) {
            finished = context.launch().cancelSession(sessionId);
        }
        if (finished.isEmpty()) {
            return;
        }
        pendingJavaWarnings.remove(sessionId);
        AsyncTaskHandle<?> task = sessionTasks.remove(sessionId);
        if (task != null) {
            task.cancel();
        }
        notifySessionsChanged();
    }

    private Optional<GameSessionManager.Session> latestTerminal(
            GameSessionManager.Session session, GameSessionManager.State state) {
        return context.launch().session(session.sessionId())
                .filter(current -> current.state() == state)
                .filter(this::isLatest);
    }

    private boolean isLatest(GameSessionManager.Session session) {
        return context.launch().latestSession(
                        session.instance().instanceId(), session.instance().gameDirectory())
                .map(latest -> latest.sessionId().equals(session.sessionId()))
                .orElse(false);
    }

    private void setSessionStatus(GameSessionManager.InstanceKey instance,
                                  String message, boolean error) {
        sessionStatuses.put(instance, new SessionStatus(message, error));
    }

    private static String logPrefix(GameSessionManager.Session session) {
        return "[" + session.instance().instanceId() + "][" + session.sessionId() + "] ";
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

    public AsyncTaskHandle<Void> openGameDataLogsFolder(
            Path gameDataDirectory,
            Runnable onOpened, Consumer<String> onError) {
        if (gameDataDirectory == null) {
            return null;
        }
        return context.runJava(UiText.tr("operation.openInstanceLogsFolder"), () -> {
            context.instances().openGameDataLogsFolder(gameDataDirectory);
            return null;
        }, ignored -> {
            if (onOpened != null) {
                onOpened.run();
            }
        }, onError);
    }

    public AsyncTaskHandle<Void> openGameDataCrashReportsFolder(
            Path gameDataDirectory,
            Runnable onOpened, Consumer<String> onError) {
        if (gameDataDirectory == null) {
            return null;
        }
        return context.runJava(UiText.tr("operation.openInstanceCrashReportsFolder"), () -> {
            context.instances().openGameDataCrashReportsFolder(gameDataDirectory);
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

    private void notifySessionsChanged() {
        Runnable listener = onSessionsChanged;
        if (listener != null) {
            Platform.runLater(listener);
        }
    }

    private void notifyLaunchFailed(LaunchFailureNotice notice) {
        if (onLaunchFailed != null) {
            Platform.runLater(() -> onLaunchFailed.accept(notice));
        }
    }

    private void notifyGameExited(GameExitNotice notice) {
        Platform.runLater(() -> {
            pendingGameExits.addLast(notice);
            showNextGameExit();
        });
    }

    public void dismissGameExit(String sessionId) {
        if (activeGameExit == null || !activeGameExit.sessionId().equals(sessionId)) {
            return;
        }
        activeGameExit = null;
        showNextGameExit();
    }

    private void showNextGameExit() {
        if (activeGameExit != null || onGameExited == null) {
            return;
        }
        GameExitNotice next = pendingGameExits.pollFirst();
        if (next != null) {
            activeGameExit = next;
            onGameExited.accept(next);
        }
    }

    public record SessionStatus(String message, boolean error) {
    }

    public record LaunchFailureNotice(String sessionId, String instanceId, Path gameDirectory,
                                      String message) {
    }

    /**
     * @param sessionId 产生退出事件的会话；用于阻止旧会话覆盖新会话状态。
     * @param gameDataDirectory 本次启动实际使用的数据目录；不要用当前隔离设置重新解析。
     */
    public record GameExitNotice(String sessionId, GameExit exit, String instanceId,
                                 Path gameDataDirectory, String message) {
        public GameExitNotice(GameExit exit, String instanceId, Path gameDataDirectory,
                              String message) {
            this("", exit, instanceId, gameDataDirectory, message);
        }
    }

    /**
     * 下载进度节流器，避免把每个 8KB 写入都刷进日志框。
     */
    private final class ThrottledDownloadLogger implements DownloadListener {
        private final String prefix;
        private String lastLabel;
        private int lastPercent = -1;

        private ThrottledDownloadLogger(String prefix) {
            this.prefix = prefix;
        }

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
                context.sendLog(prefix + UiText.tr("log.download.progress",
                        progress.label(), progress.downloaded(), progress.total()));
            } else {
                context.sendLog(prefix + UiText.tr("log.download.progressNoTotal",
                        progress.label(), progress.downloaded()));
            }
        }
    }
}
