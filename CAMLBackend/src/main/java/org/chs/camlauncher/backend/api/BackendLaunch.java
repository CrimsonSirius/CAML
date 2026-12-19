package org.chs.camlauncher.backend.api;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.auth.AccountService;
import org.chs.camlauncher.backend.auth.AuthError;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadPolicyStore;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.install.VersionInstaller;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.launch.*;
import org.chs.camlauncher.backend.launch.process.ProcessListener;
import org.chs.camlauncher.backend.metadata.VersionManifestService;
import org.chs.camlauncher.backend.runtime.model.JavaCompatibilityCheck;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.chs.camlauncher.backend.system.FileOpener;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 启动前检查、启动计划和游戏进程入口。
 */
public final class BackendLaunch {
    private static final Logger LOGGER = LogManager.getLogger(BackendLaunch.class);

    private final GameLaunchService gameLaunchService;
    private final AccountService accountService;
    private final VersionInstaller versionInstaller;
    private final LaunchCompatibilityService launchCompatibilityService;
    private final SettingsService settingsService;
    private final BackendSettings settings;
    private final Path dataDirectory;
    private final DownloadPolicyStore policyStore;

    BackendLaunch(
            GameLaunchService gameLaunchService,
            AccountService accountService,
            VersionInstaller versionInstaller,
            LaunchCompatibilityService launchCompatibilityService,
            SettingsService settingsService,
            BackendSettings settings,
            Path dataDirectory,
            DownloadPolicyStore policyStore
    ) {
        this.gameLaunchService = Objects.requireNonNull(gameLaunchService, "gameLaunchService");
        this.accountService = Objects.requireNonNull(accountService, "accountService");
        this.versionInstaller = Objects.requireNonNull(versionInstaller, "versionInstaller");
        this.launchCompatibilityService = Objects.requireNonNull(
                launchCompatibilityService, "launchCompatibilityService");
        this.settingsService = Objects.requireNonNull(settingsService, "settingsService");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.dataDirectory = Objects.requireNonNull(dataDirectory, "dataDirectory");
        this.policyStore = Objects.requireNonNull(policyStore, "policyStore");
    }

    public boolean needsXrandrWarning(String instanceId, Path gameDirectory) {
        return needsXrandrWarning(instanceId, gameDirectory, LaunchOptions.defaults());
    }

    public boolean needsXrandrWarning(String instanceId, Path gameDirectory, LaunchOptions options) {
        LaunchOptions actual = options == null ? LaunchOptions.defaults() : options;
        try {
            return launchCompatibilityService.needsXrandrWarning(
                    gameDirectory, instanceId, actual.environmentVariables());
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("无法完成 Linux 启动环境预检: {}", instanceId, e);
            return false;
        }
    }

    public void openLauncherLog() throws IOException {
        FileOpener.open(dataDirectory.resolve("logs").resolve("latest.log"));
    }

    public Optional<GameSessionManager.Session> beginSession(String instanceId, Path gameDirectory) {
        return gameLaunchService.beginSession(instanceId, gameDirectory);
    }

    public Optional<GameSessionManager.Session> activeSession(String sessionId) {
        return gameLaunchService.activeSession(sessionId);
    }

    public Optional<GameSessionManager.Session> session(String sessionId) {
        return gameLaunchService.session(sessionId);
    }

    public Optional<GameSessionManager.Session> currentSession(String instanceId, Path gameDirectory) {
        return gameLaunchService.currentSession(instanceId, gameDirectory);
    }

    public Optional<GameSessionManager.Session> latestSession(String instanceId, Path gameDirectory) {
        return gameLaunchService.latestSession(instanceId, gameDirectory);
    }

    public List<GameSessionManager.Session> activeSessions() {
        return gameLaunchService.activeSessions();
    }

    public Optional<GameSessionManager.Session> failSession(String sessionId) {
        return gameLaunchService.failSession(sessionId);
    }

    public Optional<GameSessionManager.Session> cancelSession(String sessionId) {
        return gameLaunchService.cancelSession(sessionId);
    }

    public Optional<GameSessionManager.Session> stopSession(String sessionId) {
        return gameLaunchService.stopSession(sessionId);
    }

    public GameLaunch launchGame(
            String instanceId,
            Path gameDirectory,
            String username,
            LaunchOptions options,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launchGame(LaunchContext.newSessionId(), instanceId, gameDirectory, username, options,
                settingsService.versionIsolationMode(), downloadListener, processListener);
    }

    public GameLaunch launchGame(
            String sessionId,
            String instanceId,
            Path gameDirectory,
            String username,
            LaunchOptions options,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launchGame(sessionId, instanceId, gameDirectory, username, options,
                settingsService.versionIsolationMode(), downloadListener, processListener);
    }

    public GameLaunch launchGame(
            String instanceId,
            Path gameDirectory,
            String username,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launchGame(LaunchContext.newSessionId(), instanceId, gameDirectory, username, options,
                isolationMode, false, downloadListener, processListener);
    }

    public GameLaunch launchGame(
            String sessionId,
            String instanceId,
            Path gameDirectory,
            String username,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launchGame(sessionId, instanceId, gameDirectory, username, options, isolationMode,
                false, downloadListener, processListener);
    }

    public GameLaunch launchGame(
            String instanceId,
            Path gameDirectory,
            String username,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            boolean allowIncompatibleJava,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launchGame(LaunchContext.newSessionId(), instanceId, gameDirectory, username, options,
                isolationMode, allowIncompatibleJava, downloadListener, processListener);
    }

    public GameLaunch launchGame(
            String sessionId,
            String instanceId,
            Path gameDirectory,
            String username,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            boolean allowIncompatibleJava,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launchGame(sessionId, instanceId, gameDirectory, username, options,
                isolationMode, allowIncompatibleJava, captureTaskSnapshot(),
                downloadListener, processListener);
    }

    public GameLaunch launchGame(
            String sessionId,
            String instanceId,
            Path gameDirectory,
            String username,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            DownloadTaskSnapshot snapshot,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launchGame(sessionId, instanceId, gameDirectory, username, options,
                isolationMode, false, snapshot, downloadListener, processListener);
    }

    public GameLaunch launchGame(
            String sessionId,
            String instanceId,
            Path gameDirectory,
            String username,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            boolean allowIncompatibleJava,
            DownloadTaskSnapshot snapshot,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return gameLaunchService.launch(
                launchContext(sessionId),
                instanceId,
                gameDirectory,
                username,
                options,
                isolationMode,
                allowIncompatibleJava,
                Objects.requireNonNull(snapshot, "snapshot"),
                downloadListener, processListener);
    }

    public GameLaunch launchGameWithAccount(
            String instanceId,
            Path gameDirectory,
            String accountId,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launchGameWithAccount(LaunchContext.newSessionId(), instanceId, gameDirectory,
                accountId, options, isolationMode, false, downloadListener, processListener);
    }

    public GameLaunch launchGameWithAccount(
            String sessionId,
            String instanceId,
            Path gameDirectory,
            String accountId,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launchGameWithAccount(sessionId, instanceId, gameDirectory, accountId, options,
                isolationMode, false, downloadListener, processListener);
    }

    public GameLaunch launchGameWithAccount(
            String instanceId,
            Path gameDirectory,
            String accountId,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            boolean allowIncompatibleJava,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launchGameWithAccount(LaunchContext.newSessionId(), instanceId, gameDirectory,
                accountId, options, isolationMode, allowIncompatibleJava,
                downloadListener, processListener);
    }

    public GameLaunch launchGameWithAccount(
            String sessionId,
            String instanceId,
            Path gameDirectory,
            String accountId,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            boolean allowIncompatibleJava,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        DownloadTaskSnapshot snapshot = captureTaskSnapshot();
        return launchGameWithAccount(sessionId, instanceId, gameDirectory, accountId, options,
                isolationMode, allowIncompatibleJava, snapshot, downloadListener, processListener);
    }

    public GameLaunch launchGameWithAccount(
            String sessionId,
            String instanceId,
            Path gameDirectory,
            String accountId,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            DownloadTaskSnapshot snapshot,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launchGameWithAccount(sessionId, instanceId, gameDirectory, accountId, options,
                isolationMode, false, snapshot, downloadListener, processListener);
    }

    public GameLaunch launchGameWithAccount(
            String sessionId,
            String instanceId,
            Path gameDirectory,
            String accountId,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            boolean allowIncompatibleJava,
            DownloadTaskSnapshot snapshot,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(snapshot, "snapshot");
        AccountService.ResolvedAccount resolved = accountId == null
                ? accountService.resolve(gameDirectory, instanceId)
                : accountService.resolveById(accountId);
        if (resolved == null) {
            throw AuthError.exception(AuthError.NO_ACCOUNT);
        }
        return gameLaunchService.launch(
                launchContext(sessionId),
                instanceId,
                gameDirectory,
                resolved.session(),
                resolved.injector(),
                options,
                isolationMode,
                allowIncompatibleJava,
                snapshot,
                downloadListener,
                processListener
        );
    }

    public JavaCompatibilityCheck checkJavaCompatibility(String instanceId, Path gameDirectory)
            throws IOException, InterruptedException {
        return checkJavaCompatibility(instanceId, gameDirectory, captureTaskSnapshot());
    }

    public JavaCompatibilityCheck checkJavaCompatibility(String instanceId, Path gameDirectory,
            DownloadTaskSnapshot snapshot) throws IOException, InterruptedException {
        Objects.requireNonNull(snapshot, "snapshot");
        InstalledVersion installed = versionInstaller.install(
                instanceId,
                instanceId,
                gameDirectory,
                VersionManifestService.DEFAULT_MANIFEST_URI,
                dataDirectory.resolve("cache").resolve("version_manifest_v2.json"),
                snapshot,
                DownloadListener.NONE,
                new DownloadCancellationToken()
        );
        return gameLaunchService.inspectJava(
                installed, launchContext(LaunchContext.newSessionId()));
    }

    public JavaCompatibilityCheck inspectJavaForLoaderInstall(String gameVersion, boolean forgeLike)
            throws IOException {
        return gameLaunchService.inspectJavaForLoaderInstall(
                gameVersion, forgeLike, launchContext(LaunchContext.newSessionId()));
    }

    private LaunchContext launchContext(String sessionId) {
        try {
            return new LaunchContext(
                    sessionId,
                    settingsService.javaSelectionMode(),
                    settingsService.selectedJavaPath().orElse(null),
                    settings.autoGameLanguageValue(),
                    settings.languageService().activeLocale()
            );
        } catch (IOException e) {
            LOGGER.warn("无法读取启动 Java 选择设置，本次请求使用自动选择", e);
            return new LaunchContext(
                    sessionId,
                    JavaSelectionMode.AUTO,
                    null,
                    settings.autoGameLanguageValue(),
                    settings.languageService().activeLocale()
            );
        }
    }

    private DownloadTaskSnapshot captureTaskSnapshot() {
        return policyStore.capture();
    }
}
