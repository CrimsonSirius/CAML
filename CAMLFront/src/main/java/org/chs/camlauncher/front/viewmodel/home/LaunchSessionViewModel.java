package org.chs.camlauncher.front.viewmodel.home;

import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.instance.layout.GameDirectoryInfo;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.launch.GameLaunch;
import org.chs.camlauncher.backend.launch.GameSessionManager;
import org.chs.camlauncher.backend.launch.LaunchOptions;
import org.chs.camlauncher.backend.launch.process.GameExit;
import org.chs.camlauncher.backend.launch.process.ProcessListener;
import org.chs.camlauncher.backend.runtime.model.JavaCompatibilityCheck;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.AccountChoice;
import org.chs.camlauncher.front.text.ErrorText;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.home.HomeViewModel.GameExitNotice;
import org.chs.camlauncher.front.viewmodel.home.HomeViewModel.HomeLaunchPhase;
import org.chs.camlauncher.front.viewmodel.home.HomeViewModel.JavaWarning;
import org.chs.camlauncher.front.viewmodel.home.HomeViewModel.LaunchFailureNotice;
import org.chs.camlauncher.front.viewmodel.home.HomeViewModel.SessionStatus;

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
import java.util.function.Supplier;

/**
 * 启动会话编排：Java 预检、会话状态、进程事件和游戏退出通知。
 */
final class LaunchSessionViewModel {
    private final FrontendServices context;
    private final Supplier<GameDirectoryInfo> currentGameDirectoryInfo;
    private final Map<String, AsyncTaskHandle<?>> sessionTasks = new ConcurrentHashMap<>();
    private final Map<GameSessionManager.InstanceKey, SessionStatus> sessionStatuses =
            new ConcurrentHashMap<>();
    private final Map<String, JavaCompatibilityCheck> pendingJavaWarnings =
            new ConcurrentHashMap<>();
    private final Map<String, DownloadTaskSnapshot> sessionSnapshots = new ConcurrentHashMap<>();
    private final Deque<GameExitNotice> pendingGameExits = new ArrayDeque<>();
    private final Object sessionStateLock = new Object();
    private Runnable onSessionsChanged;
    private Consumer<LaunchFailureNotice> onLaunchFailed;
    private Consumer<GameExitNotice> onGameExited;
    private GameExitNotice activeGameExit;
    private LaunchSettings launchSettings;
    private Runnable onLaunchStarted = () -> {
    };
    private Runnable onXrandrWarning = () -> {
    };
    private final ObjectProperty<HomeLaunchPhase> launchPhase =
            new SimpleObjectProperty<>(this, "launchPhase", HomeLaunchPhase.IDLE);
    private final ObjectProperty<SessionStatus> currentStatus =
            new SimpleObjectProperty<>(this, "currentStatus");
    private final ObjectProperty<JavaWarning> javaWarning =
            new SimpleObjectProperty<>(this, "javaWarning");

    LaunchSessionViewModel(FrontendServices context,
                           Supplier<GameDirectoryInfo> currentGameDirectoryInfo) {
        this.context = Objects.requireNonNull(context, "context");
        this.currentGameDirectoryInfo = Objects.requireNonNull(
                currentGameDirectoryInfo, "currentGameDirectoryInfo");
    }

    static VersionIsolationMode isolationMode(boolean fullVersionIsolation) {
        return fullVersionIsolation ? VersionIsolationMode.FULL : VersionIsolationMode.NONE;
    }

    static String exitMessageKey(GameExit exit) {
        return switch (exit.type()) {
            case NORMAL -> "log.gameProcess.exit.normal";
            case USER_STOPPED -> "log.gameProcess.exit.userStopped";
            case JVM_START_FAILED -> "log.gameProcess.exit.jvmStartFailed";
            case GAME_CRASHED -> "log.gameProcess.exit.crashed";
            case PERMISSION_DENIED -> "log.gameProcess.exit.permission";
            case UNKNOWN -> "log.gameProcess.exit.unknown";
        };
    }

    void setOnSessionsChanged(Runnable onSessionsChanged) {
        this.onSessionsChanged = onSessionsChanged;
    }

    void setOnLaunchFailed(Consumer<LaunchFailureNotice> onLaunchFailed) {
        this.onLaunchFailed = onLaunchFailed;
    }

    void setOnGameExited(Consumer<GameExitNotice> onGameExited) {
        this.onGameExited = onGameExited;
        if (activeGameExit != null) {
            onGameExited.accept(activeGameExit);
        } else {
            showNextGameExit();
        }
    }

    void attachLaunchSettings(LaunchSettings launchSettings) {
        this.launchSettings = Objects.requireNonNull(launchSettings, "launchSettings");
        syncSessionState();
    }

    void setOnLaunchStarted(Runnable onLaunchStarted) {
        this.onLaunchStarted = onLaunchStarted == null ? () -> {
        } : onLaunchStarted;
    }

    void setOnXrandrWarning(Runnable onXrandrWarning) {
        this.onXrandrWarning = onXrandrWarning == null ? () -> {
        } : onXrandrWarning;
    }

    ReadOnlyObjectProperty<HomeLaunchPhase> launchPhaseProperty() {
        return launchPhase;
    }

    ReadOnlyObjectProperty<SessionStatus> currentStatusProperty() {
        return currentStatus;
    }

    ReadOnlyObjectProperty<JavaWarning> javaWarningProperty() {
        return javaWarning;
    }

    public void launchGame(String username) {
        LaunchSettings settings = launchSettings;
        if (settings == null) {
            return;
        }
        Path gameDirectory = settings.gameDirectory();
        String instanceId = settings.selectedInstanceId();
        String accountChoice = settings.selectedAccountChoice();
        String trimmedUsername = username == null ? "" : username.trim();
        boolean offline = accountChoice == null || AccountChoice.OFFLINE.equals(accountChoice);

        if (gameDirectory == null) {
            setCurrentStatus(UiText.tr("home.error.noGameDirectory"), true);
            return;
        }
        GameDirectoryInfo info = currentGameDirectoryInfo.get();
        if (info != null && !info.directoryExists()) {
            setCurrentStatus(UiText.tr("home.error.missingGameDirectory"), true);
            return;
        }
        if (instanceId == null || instanceId.isBlank()) {
            setCurrentStatus(UiText.tr("home.error.noInstance"), true);
            return;
        }
        if (offline && trimmedUsername.isEmpty()) {
            setCurrentStatus(UiText.tr("home.error.noUsername"), true);
            return;
        }
        if (sessionFor(instanceId, gameDirectory).isPresent()) {
            syncSessionState();
            return;
        }

        GameSessionManager.Session session = beginSession(instanceId, gameDirectory).orElse(null);
        if (session == null) {
            syncSessionState();
            return;
        }
        launchPhase.set(HomeLaunchPhase.PREPARING);

        checkJavaCompatibility(session.sessionId(), instanceId, gameDirectory, check -> {
            if (!isSessionActive(session.sessionId())) {
                return;
            }
            if (check.compatible()) {
                startActualLaunch(settings, session, trimmedUsername, accountChoice,
                        gameDirectory, false);
            } else if (check.hasJava()) {
                javaWarning.set(new JavaWarning(
                        session.sessionId(), instanceId, gameDirectory, check));
            } else {
                failSession(session.sessionId(), UiText.tr(
                        "launch.javaRequirementNotFound", check.requiredMajorVersion()));
            }
        }, message -> failSession(session.sessionId(), message));
    }

    public void forceJavaLaunch(String username) {
        JavaWarning warning = javaWarning.get();
        if (warning == null) {
            return;
        }
        javaWarning.set(null);
        clearJavaConfirmation(warning.sessionId());
        if (!isSessionActive(warning.sessionId())) {
            syncSessionState();
            return;
        }
        GameSessionManager.Session session = context.launch()
                .activeSession(warning.sessionId()).orElse(null);
        LaunchSettings settings = launchSettings;
        if (session == null || settings == null) {
            syncSessionState();
            return;
        }
        startActualLaunch(settings, session,
                username == null ? "" : username.trim(),
                settings.selectedAccountChoice(), warning.gameDirectory(), true);
    }

    public void cancelJavaWarning() {
        JavaWarning warning = javaWarning.get();
        javaWarning.set(null);
        if (warning == null) {
            return;
        }
        clearJavaConfirmation(warning.sessionId());
        cancelSession(warning.sessionId());
        syncSessionState();
    }

    /**
     * 页面销毁时把未决的 Java 警告交还给控制器状态，供新页面重建后重新展示。
     */
    public void deferJavaWarning() {
        JavaWarning warning = javaWarning.get();
        javaWarning.set(null);
        if (warning != null) {
            requireJavaConfirmation(warning.sessionId(), warning.check());
        }
    }

    public void syncSessionState() {
        if (launchSettings == null) {
            return;
        }
        String instanceId = launchSettings.selectedInstanceId();
        Path gameDirectory = launchSettings.gameDirectory();
        GameSessionManager.State state = sessionFor(instanceId, gameDirectory)
                .map(GameSessionManager.Session::state)
                .orElse(null);
        launchPhase.set(state == GameSessionManager.State.RUNNING
                ? HomeLaunchPhase.RUNNING
                : state == GameSessionManager.State.STARTING
                || state == GameSessionManager.State.LAUNCHING
                ? HomeLaunchPhase.PREPARING
                : HomeLaunchPhase.IDLE);
        currentStatus.set(statusFor(instanceId, gameDirectory).orElse(null));

        sessionFor(instanceId, gameDirectory).ifPresent(session -> {
            if (session.state() != GameSessionManager.State.STARTING) {
                return;
            }
            JavaWarning current = javaWarning.get();
            if (current != null && current.sessionId().equals(session.sessionId())) {
                return;
            }
            pendingJavaWarning(session.sessionId()).ifPresent(check -> javaWarning.set(
                    new JavaWarning(session.sessionId(), instanceId, gameDirectory, check)));
        });
    }

    private void startActualLaunch(LaunchSettings settings, GameSessionManager.Session session,
                                   String username, String accountChoice, Path gameDirectory,
                                   boolean allowIncompatibleJava) {
        if (!isSessionActive(session.sessionId())) {
            return;
        }
        onLaunchStarted.run();
        startGame(session.sessionId(), session.instance().instanceId(), username,
                accountChoice, settings.maxMemoryMb(), gameDirectory,
                settings.fullVersionIsolation(), settings.jvmArguments(),
                allowIncompatibleJava);
        checkXrandrWarning(session.instance().instanceId(), gameDirectory, warning -> {
            if (Boolean.TRUE.equals(warning)) {
                onXrandrWarning.run();
            }
        });
    }

    private void setCurrentStatus(String message, boolean error) {
        currentStatus.set(new SessionStatus(message, error));
    }

    /**
     * 异步检查 Linux 启动环境；检查结果不参与是否启动游戏的判断。
     */
    public AsyncTaskHandle<Boolean> checkXrandrWarning(
            String instanceId, Path gameDirectory, Consumer<Boolean> onChecked) {
        return context.runCheck(UiText.tr("operation.launchGame", instanceId),
                () -> context.launch().needsXrandrWarning(instanceId, gameDirectory),
                onChecked, null);
    }

    /**
     * 在指定游戏目录启动游戏。
     *
     * <p>这里只负责组装参数和派发后台任务；真正的安装、登录、Java 选择和进程启动
     * 都由 {@code CAMLBackend#launchGame} 在后端完成。</p>
     */
    public AsyncTaskHandle<GameLaunch> startGame(String instanceId, String username, int memoryMb,
                                                 Path gameDirectory, boolean fullVersionIsolation,
                                                 String jvmArguments) {
        return startGame(instanceId, username, AccountChoice.OFFLINE, memoryMb, gameDirectory,
                fullVersionIsolation, jvmArguments, false);
    }

    /**
     * 按账号选择启动游戏。
     *
     * @param accountChoice {@link AccountChoice#OFFLINE} 使用离线用户名；
     *                      {@link AccountChoice#DEFAULT} 走“实例账号 → 全局账号”。
     *                      其他值作为账号 id 直接使用
     */
    public AsyncTaskHandle<GameLaunch> startGame(String instanceId, String username, String accountChoice,
                                                 int memoryMb, Path gameDirectory,
                                                 boolean fullVersionIsolation, String jvmArguments) {
        return startGame(instanceId, username, accountChoice, memoryMb, gameDirectory,
                fullVersionIsolation, jvmArguments, false);
    }

    public AsyncTaskHandle<GameLaunch> startGame(String instanceId, String username, String accountChoice,
                                                 int memoryMb, Path gameDirectory,
                                                 boolean fullVersionIsolation, String jvmArguments,
                                                 boolean allowIncompatibleJava) {
        Optional<GameSessionManager.Session> session = beginSession(instanceId, gameDirectory);
        return session.map(value -> startGame(value.sessionId(), instanceId, username, accountChoice,
                        memoryMb, gameDirectory, fullVersionIsolation, jvmArguments,
                        allowIncompatibleJava))
                .orElse(null);
    }

    public Optional<GameSessionManager.Session> beginSession(String instanceId, Path gameDirectory) {
        if (instanceId == null || instanceId.isBlank() || gameDirectory == null) {
            return Optional.empty();
        }
        Optional<GameSessionManager.Session> session;
        synchronized (sessionStateLock) {
            session = context.launch().beginSession(instanceId, gameDirectory);
            session.ifPresent(value -> setSessionStatus(
                    value.instance(), UiText.tr("status.starting", instanceId), false));
        }
        session.ifPresent(value -> {
            bindSessionSnapshot(value.sessionId());
            notifySessionsChanged();
        });
        return session;
    }

    DownloadTaskSnapshot sessionSnapshot(String sessionId) {
        return sessionSnapshots.get(sessionId);
    }

    private DownloadTaskSnapshot bindSessionSnapshot(String sessionId) {
        DownloadTaskSnapshot bound = sessionSnapshots.get(sessionId);
        if (bound != null) {
            return bound;
        }
        DownloadTaskSnapshot captured = context.downloads().captureTaskSnapshot();
        DownloadTaskSnapshot existing = sessionSnapshots.putIfAbsent(sessionId, captured);
        return existing != null ? existing : captured;
    }

    void dispose() {
        sessionSnapshots.clear();
    }

    public Optional<GameSessionManager.Session> sessionFor(String instanceId, Path gameDirectory) {
        if (instanceId == null || instanceId.isBlank() || gameDirectory == null) {
            return Optional.empty();
        }
        return context.launch().currentSession(instanceId, gameDirectory);
    }

    public boolean isSessionActive(String sessionId) {
        return context.launch().activeSession(sessionId).isPresent();
    }

    public Optional<SessionStatus> statusFor(String instanceId, Path gameDirectory) {
        if (instanceId == null || instanceId.isBlank() || gameDirectory == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(sessionStatuses.get(
                new GameSessionManager.InstanceKey(gameDirectory, instanceId)));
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

    public AsyncTaskHandle<GameLaunch> startGame(String sessionId, String instanceId, String username,
                                                 String accountChoice, int memoryMb,
                                                 Path gameDirectory, boolean fullVersionIsolation,
                                                 String jvmArguments,
                                                 boolean allowIncompatibleJava) {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Optional<GameSessionManager.Session> active = context.launch().activeSession(sessionId);
        if (active.isEmpty()
                || active.get().state() != GameSessionManager.State.STARTING
                || !active.get().instance().instanceId().equals(instanceId)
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
        DownloadTaskSnapshot snapshot = bindSessionSnapshot(sessionId);

        AsyncTaskHandle<GameLaunch> task = context.runLaunch(
                UiText.tr("operation.launchGame", instanceId),
                () -> launch(session, instanceId, gameDirectory, username, accountChoice,
                        options, isolationMode, snapshot, allowIncompatibleJava,
                        downloadListener, processListener),
                launch -> handleLaunchSuccess(session, launch),
                message -> failSession(session.sessionId(), message));
        if (task != null) {
            sessionTasks.put(sessionId, task);
        }
        return task;
    }

    private GameLaunch launch(GameSessionManager.Session session,
                              String instanceId, Path gameDirectory, String username,
                              String accountChoice, LaunchOptions options,
                              VersionIsolationMode isolationMode,
                              DownloadTaskSnapshot snapshot,
                              boolean allowIncompatibleJava,
                              DownloadListener downloadListener,
                              ProcessListener processListener)
            throws IOException, InterruptedException {
        if (accountChoice == null || AccountChoice.OFFLINE.equals(accountChoice)) {
            return context.launch().launchGame(session.sessionId(),
                    instanceId, gameDirectory, username, options,
                    isolationMode, allowIncompatibleJava, snapshot,
                    downloadListener, processListener);
        }
        String accountId = AccountChoice.DEFAULT.equals(accountChoice) ? null : accountChoice;
        return context.launch().launchGameWithAccount(session.sessionId(),
                instanceId, gameDirectory, accountId,
                options, isolationMode, allowIncompatibleJava, snapshot,
                downloadListener, processListener);
    }

    public AsyncTaskHandle<JavaCompatibilityCheck> checkJavaCompatibility(String sessionId,
            String instanceId, Path gameDirectory,
            Consumer<JavaCompatibilityCheck> onChecked, Consumer<String> onError) {
        if (!isSessionActive(sessionId)) {
            return null;
        }
        DownloadTaskSnapshot snapshot = bindSessionSnapshot(sessionId);
        AsyncTaskHandle<JavaCompatibilityCheck> task = context.runLaunchCheck(
                UiText.tr("operation.launchGame", instanceId),
                () -> context.launch().checkJavaCompatibility(instanceId, gameDirectory, snapshot),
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
        sessionSnapshots.remove(session.sessionId());
        sessionTasks.remove(session.sessionId());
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
        sessionSnapshots.remove(session.sessionId());
        pendingJavaWarnings.remove(session.sessionId());
        sessionTasks.remove(session.sessionId());
        String message = UiText.tr(exitMessageKey(exit), exit.exitCode());
        if (exit.isFailure()) {
            context.markFailure();
        }
        context.sendLog(logPrefix(session) + message);
        for (var finding : exit.crashAnalysis().findings()) {
            context.sendLog(logPrefix(session) + UiText.tr("crash.analysis.finding",
                    ErrorText.translateCode(finding.code(), finding.args().toArray())));
        }
        notifySessionsChanged();
        if (exit.isFailure()) {
            notifyGameExited(new GameExitNotice(
                    session.sessionId(), exit, session.instance().instanceId(),
                    gameDataDirectory, message));
        }
    }

    public void failSession(String sessionId, String message) {
        sessionSnapshots.remove(sessionId);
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
        sessionSnapshots.remove(sessionId);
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
