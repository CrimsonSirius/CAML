package org.chs.camlauncher.front.viewmodel.home;

import javafx.beans.property.ReadOnlyObjectProperty;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.instance.content.InstanceDetails;
import org.chs.camlauncher.backend.instance.content.InstanceModUpdate;
import org.chs.camlauncher.backend.instance.layout.GameDirectoryInfo;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.launch.GameLaunch;
import org.chs.camlauncher.backend.launch.GameSessionManager;
import org.chs.camlauncher.backend.launch.process.GameExit;
import org.chs.camlauncher.backend.mod.model.ModDownloadResult;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.runtime.model.JavaCompatibilityCheck;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.download.ContentInstallTarget;
import org.chs.camlauncher.front.viewmodel.download.DownloadsViewModel;
import org.chs.camlauncher.front.viewmodel.download.ModUpdateRequest;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * 主页 ViewModel 门面：组合启动会话、游戏目录和实例内容子 ViewModel。
 */
public class HomeViewModel {
    private final FrontendServices context;
    private final GameDirectoryViewModel gameDirectories;
    private final InstanceContentViewModel instanceContent;
    private final LaunchSessionViewModel launchSession;
    private LaunchSettings launchSettings;
    private DownloadsViewModel downloadsViewModel;

    public HomeViewModel(FrontendServices context) {
        this.context = Objects.requireNonNull(context, "context");
        gameDirectories = new GameDirectoryViewModel(context);
        instanceContent = new InstanceContentViewModel(context);
        launchSession = new LaunchSessionViewModel(
                context, () -> gameDirectories.gameDirectoryInfoProperty().get());
    }

    public static VersionIsolationMode isolationMode(boolean fullVersionIsolation) {
        return LaunchSessionViewModel.isolationMode(fullVersionIsolation);
    }

    public static String exitMessageKey(GameExit exit) {
        return LaunchSessionViewModel.exitMessageKey(exit);
    }

    public void setOnLogReceived(Consumer<String> onLogReceived) {
        context.setLogSink(onLogReceived);
    }

    public void setOnSessionsChanged(Runnable onSessionsChanged) {
        launchSession.setOnSessionsChanged(onSessionsChanged);
    }

    public void setOnLaunchFailed(Consumer<LaunchFailureNotice> onLaunchFailed) {
        launchSession.setOnLaunchFailed(onLaunchFailed);
    }

    public void setOnGameExited(Consumer<GameExitNotice> onGameExited) {
        launchSession.setOnGameExited(onGameExited);
    }

    public void setOnGameDirectoryInspected(Consumer<GameDirectoryInfo> onGameDirectoryInspected) {
        gameDirectories.setOnGameDirectoryInspected(onGameDirectoryInspected);
    }

    public void attachLaunchSettings(LaunchSettings launchSettings) {
        this.launchSettings = Objects.requireNonNull(launchSettings, "launchSettings");
        gameDirectories.attachLaunchSettings(launchSettings);
        launchSession.attachLaunchSettings(launchSettings);
    }

    public LaunchSettings launchSettings() {
        return launchSettings;
    }

    public void bindModUpdates(DownloadsViewModel downloadsViewModel) {
        Objects.requireNonNull(downloadsViewModel, "downloadsViewModel");
        if (this.downloadsViewModel != null) {
            throw new IllegalStateException("Mod updates already bound");
        }
        this.downloadsViewModel = downloadsViewModel;
    }

    public boolean hasModUpdateBinding() {
        return downloadsViewModel != null;
    }

    public void setNewestVersionFirst(Comparator<String> newestVersionFirst) {
        gameDirectories.setNewestVersionFirst(newestVersionFirst);
    }

    public void setOnLaunchStarted(Runnable onLaunchStarted) {
        launchSession.setOnLaunchStarted(onLaunchStarted);
    }

    public void setOnXrandrWarning(Runnable onXrandrWarning) {
        launchSession.setOnXrandrWarning(onXrandrWarning);
    }

    public ReadOnlyObjectProperty<GameDirectoryInfo> gameDirectoryInfoProperty() {
        return gameDirectories.gameDirectoryInfoProperty();
    }

    public ReadOnlyObjectProperty<HomeLaunchPhase> launchPhaseProperty() {
        return launchSession.launchPhaseProperty();
    }

    public ReadOnlyObjectProperty<SessionStatus> currentStatusProperty() {
        return launchSession.currentStatusProperty();
    }

    public ReadOnlyObjectProperty<JavaWarning> javaWarningProperty() {
        return launchSession.javaWarningProperty();
    }

    public void launchGame(String username) {
        launchSession.launchGame(username);
    }

    public void forceJavaLaunch(String username) {
        launchSession.forceJavaLaunch(username);
    }

    public void cancelJavaWarning() {
        launchSession.cancelJavaWarning();
    }

    public void deferJavaWarning() {
        launchSession.deferJavaWarning();
    }

    public void syncSessionState() {
        launchSession.syncSessionState();
    }

    public AsyncTaskHandle<Boolean> checkXrandrWarning(
            String instanceId, Path gameDirectory, Consumer<Boolean> onChecked) {
        return launchSession.checkXrandrWarning(instanceId, gameDirectory, onChecked);
    }

    public AsyncTaskHandle<GameLaunch> startGame(String instanceId, String username, int memoryMb,
                                                 Path gameDirectory, boolean fullVersionIsolation,
                                                 String jvmArguments) {
        return launchSession.startGame(instanceId, username, memoryMb, gameDirectory,
                fullVersionIsolation, jvmArguments);
    }

    public AsyncTaskHandle<GameLaunch> startGame(String instanceId, String username, String accountChoice,
                                                 int memoryMb, Path gameDirectory,
                                                 boolean fullVersionIsolation, String jvmArguments) {
        return launchSession.startGame(instanceId, username, accountChoice, memoryMb, gameDirectory,
                fullVersionIsolation, jvmArguments);
    }

    public AsyncTaskHandle<GameLaunch> startGame(String instanceId, String username, String accountChoice,
                                                 int memoryMb, Path gameDirectory,
                                                 boolean fullVersionIsolation, String jvmArguments,
                                                 boolean allowIncompatibleJava) {
        return launchSession.startGame(instanceId, username, accountChoice, memoryMb, gameDirectory,
                fullVersionIsolation, jvmArguments, allowIncompatibleJava);
    }

    public Optional<GameSessionManager.Session> beginSession(String instanceId, Path gameDirectory) {
        return launchSession.beginSession(instanceId, gameDirectory);
    }

    public Optional<GameSessionManager.Session> sessionFor(String instanceId, Path gameDirectory) {
        return launchSession.sessionFor(instanceId, gameDirectory);
    }

    public boolean isSessionActive(String sessionId) {
        return launchSession.isSessionActive(sessionId);
    }

    public Optional<SessionStatus> statusFor(String instanceId, Path gameDirectory) {
        return launchSession.statusFor(instanceId, gameDirectory);
    }

    public void requireJavaConfirmation(String sessionId, JavaCompatibilityCheck check) {
        launchSession.requireJavaConfirmation(sessionId, check);
    }

    public Optional<JavaCompatibilityCheck> pendingJavaWarning(String sessionId) {
        return launchSession.pendingJavaWarning(sessionId);
    }

    public void clearJavaConfirmation(String sessionId) {
        launchSession.clearJavaConfirmation(sessionId);
    }

    public AsyncTaskHandle<GameLaunch> startGame(String sessionId, String instanceId, String username,
                                                 String accountChoice, int memoryMb,
                                                 Path gameDirectory, boolean fullVersionIsolation,
                                                 String jvmArguments,
                                                 boolean allowIncompatibleJava) {
        return launchSession.startGame(sessionId, instanceId, username, accountChoice, memoryMb,
                gameDirectory, fullVersionIsolation, jvmArguments, allowIncompatibleJava);
    }

    public AsyncTaskHandle<JavaCompatibilityCheck> checkJavaCompatibility(String sessionId,
            String instanceId, Path gameDirectory,
            Consumer<JavaCompatibilityCheck> onChecked, Consumer<String> onError) {
        return launchSession.checkJavaCompatibility(
                sessionId, instanceId, gameDirectory, onChecked, onError);
    }

    public void failSession(String sessionId, String message) {
        launchSession.failSession(sessionId, message);
    }

    public void cancelSession(String sessionId) {
        launchSession.cancelSession(sessionId);
    }

    public AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(Path directory) {
        return gameDirectories.inspectGameDirectory(directory);
    }

    public AsyncTaskHandle<GameDirectoryInfo> inspectHomeDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback, Consumer<String> onError) {
        return gameDirectories.inspectHomeDirectory(directory, callback, onError);
    }

    public void onInstanceInstalled(Path gameDirectory, String instanceId) {
        gameDirectories.onInstanceInstalled(gameDirectory, instanceId);
    }

    public AsyncTaskHandle<GameLocation> addGameLocation(
            Path gameDirectory, String displayName,
            Consumer<GameLocation> onSaved, Consumer<String> onError) {
        return gameDirectories.addGameLocation(gameDirectory, displayName, onSaved, onError);
    }

    public AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback) {
        return gameDirectories.inspectGameDirectory(directory, callback);
    }

    public AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(
            Path directory, Consumer<GameDirectoryInfo> callback, Consumer<String> onError) {
        return gameDirectories.inspectGameDirectory(directory, callback, onError);
    }

    public AsyncTaskHandle<InstanceDetails> inspectInstance(
            Path gameDirectory, String instanceId,
            Consumer<InstanceDetails> callback, Consumer<String> onError) {
        return instanceContent.inspectInstance(gameDirectory, instanceId, callback, onError);
    }

    public AsyncTaskHandle<Void> openInstanceFolder(
            Path gameDirectory, String instanceId,
            Runnable onOpened, Consumer<String> onError) {
        return instanceContent.openInstanceFolder(gameDirectory, instanceId, onOpened, onError);
    }

    public AsyncTaskHandle<Void> openInstanceContentFolder(
            Path gameDirectory, String instanceId, String directoryName,
            Runnable onOpened, Consumer<String> onError) {
        return instanceContent.openInstanceContentFolder(
                gameDirectory, instanceId, directoryName, onOpened, onError);
    }

    public AsyncTaskHandle<Void> openInstanceContentFolder(
            ContentInstallTarget target, String directoryName,
            Runnable onOpened, Consumer<String> onError) {
        return instanceContent.openInstanceContentFolder(
                target, directoryName, onOpened, onError);
    }

    public AsyncTaskHandle<Void> openGameDataLogsFolder(
            Path gameDataDirectory,
            Runnable onOpened, Consumer<String> onError) {
        return instanceContent.openGameDataLogsFolder(gameDataDirectory, onOpened, onError);
    }

    public AsyncTaskHandle<Void> openGameDataCrashReportsFolder(
            Path gameDataDirectory,
            Runnable onOpened, Consumer<String> onError) {
        return instanceContent.openGameDataCrashReportsFolder(
                gameDataDirectory, onOpened, onError);
    }

    public AsyncTaskHandle<Void> openLauncherLog(
            Runnable onOpened, Consumer<String> onError) {
        return instanceContent.openLauncherLog(onOpened, onError);
    }

    public AsyncTaskHandle<byte[]> loadInstanceModIcon(
            Path gameDirectory, String instanceId, String fileName,
            Consumer<byte[]> onLoaded, Consumer<String> onError) {
        return instanceContent.loadInstanceModIcon(
                gameDirectory, instanceId, fileName, onLoaded, onError);
    }

    public AsyncTaskHandle<byte[]> loadInstanceModIcon(
            ContentInstallTarget target, String fileName,
            Consumer<byte[]> onLoaded, Consumer<String> onError) {
        return instanceContent.loadInstanceModIcon(
                target, fileName, onLoaded, onError);
    }

    public AsyncTaskHandle<Void> setModDisabled(
            Path gameDirectory, String instanceId, String fileName, boolean disabled,
            Runnable onSuccess, Consumer<String> onError) {
        return instanceContent.setModDisabled(
                gameDirectory, instanceId, fileName, disabled, onSuccess, onError);
    }

    public AsyncTaskHandle<Void> setModDisabled(
            ContentInstallTarget target, String fileName, boolean disabled,
            Runnable onSuccess, Consumer<String> onError) {
        return instanceContent.setModDisabled(
                target, fileName, disabled, onSuccess, onError);
    }

    public AsyncTaskHandle<Void> setResourcePackDisabled(
            Path gameDirectory, String instanceId, String fileName, boolean disabled,
            Runnable onSuccess, Consumer<String> onError) {
        return instanceContent.setResourcePackDisabled(
                gameDirectory, instanceId, fileName, disabled, onSuccess, onError);
    }

    public AsyncTaskHandle<List<InstanceModUpdate>> checkInstanceModUpdates(
            Path gameDirectory, String instanceId,
            Consumer<List<InstanceModUpdate>> onLoaded, Consumer<String> onError) {
        return instanceContent.checkInstanceModUpdates(
                gameDirectory, instanceId, onLoaded, onError);
    }

    public AsyncTaskHandle<List<InstanceModUpdate>> checkInstanceModUpdates(
            ContentInstallTarget target,
            Consumer<List<InstanceModUpdate>> onLoaded, Consumer<String> onError) {
        return instanceContent.checkInstanceModUpdates(target, onLoaded, onError);
    }

    /**
     * 保留旧实例 Mod 更新兼容入口。
     *
     * <p>该入口返回 {@link AsyncTaskHandle}，不登记可见 {@link DownloadTask}；正式管理页面
     * 应优先使用 {@link #startModUpdate(ModUpdateRequest)}。此兼容链不接收
     * {@link DownloadCancellationToken}，后端旧重载会在实例锁内读取当前配置隔离模式并创建内部令牌；
     * 显式目录、实例、当前文件名、目标文件和监听器参数保持原契约，不捕获
     * {@link org.chs.camlauncher.backend.download.DownloadTaskSnapshot}。调用方可通过返回句柄的
     * {@link AsyncTaskHandle#cancel()} 尽力中断执行并抑制后续回调。</p>
     */
    public AsyncTaskHandle<ModDownloadResult> updateInstanceMod(
            Path gameDirectory, String instanceId, String currentFileName, ModFile latestFile,
            DownloadListener listener,
            Consumer<ModDownloadResult> onSuccess, Consumer<String> onError) {
        return instanceContent.updateInstanceMod(
                gameDirectory, instanceId, currentFileName, latestFile,
                listener, onSuccess, onError);
    }

    public DownloadTask startModUpdate(ModUpdateRequest request) {
        Objects.requireNonNull(request, "request");
        DownloadsViewModel bound = downloadsViewModel;
        return bound == null ? null : bound.startModUpdate(request);
    }

    public Optional<DownloadTask> activeModUpdate(ModUpdateRequest request) {
        Objects.requireNonNull(request, "request");
        DownloadsViewModel bound = downloadsViewModel;
        return bound == null ? Optional.empty() : bound.activeModUpdate(request);
    }

    public Optional<DownloadTask> activeModUpdate(ContentInstallTarget target,
                                                  String currentFileName) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(currentFileName, "currentFileName");
        DownloadsViewModel bound = downloadsViewModel;
        return bound == null
                ? Optional.empty()
                : bound.activeModUpdate(target, currentFileName);
    }

    public long modUpdateGeneration(Path gameDirectory, String instanceId) {
        DownloadsViewModel bound = downloadsViewModel;
        return bound == null ? 0L : bound.modUpdateGeneration(gameDirectory, instanceId);
    }

    public void dismissGameExit(String sessionId) {
        launchSession.dismissGameExit(sessionId);
    }

    public void dispose() {
        gameDirectories.dispose();
        launchSession.dispose();
    }

    public enum HomeLaunchPhase {
        IDLE,
        PREPARING,
        RUNNING
    }

    public record JavaWarning(String sessionId, String instanceId, Path gameDirectory,
                              JavaCompatibilityCheck check) {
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
}
