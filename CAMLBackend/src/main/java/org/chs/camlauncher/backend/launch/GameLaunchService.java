package org.chs.camlauncher.backend.launch;

import org.chs.camlauncher.backend.auth.AuthSession;
import org.chs.camlauncher.backend.auth.OfflineAccount;
import org.chs.camlauncher.backend.auth.injector.AuthlibInjector;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.install.InstallationCoordinator;
import org.chs.camlauncher.backend.instance.install.SharedLibraryReadLease;
import org.chs.camlauncher.backend.instance.install.VersionInstaller;
import org.chs.camlauncher.backend.instance.layout.GameDataLayout;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.launch.classpath.ClasspathBuilder;
import org.chs.camlauncher.backend.launch.patch.NeoForge262VulkanFix;
import org.chs.camlauncher.backend.launch.prepare.NativeExtractor;
import org.chs.camlauncher.backend.launch.prepare.VirtualAssetInstaller;
import org.chs.camlauncher.backend.launch.process.GameProcess;
import org.chs.camlauncher.backend.launch.process.GameExit;
import org.chs.camlauncher.backend.launch.process.GameExitEnricher;
import org.chs.camlauncher.backend.launch.process.ProcessLauncher;
import org.chs.camlauncher.backend.launch.process.ProcessListener;
import org.chs.camlauncher.backend.runtime.advisor.JavaVersionAdvisor;
import org.chs.camlauncher.backend.runtime.advisor.JavaRuntimeSelector;
import org.chs.camlauncher.backend.runtime.locator.JavaLocator;
import org.chs.camlauncher.backend.runtime.model.*;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public final class GameLaunchService {
    private final URI manifestUri;
    private final Path manifestCacheFile;
    private final VersionInstaller versionInstaller;
    private final JavaLocator javaLocator;
    private final LaunchPlanner launchPlanner;
    private final ClasspathBuilder classpathBuilder;
    private final NativeExtractor nativeExtractor;
    private final VirtualAssetInstaller virtualAssetInstaller;
    private final ProcessLauncher processLauncher;
    private final GameSessionManager gameSessions = new GameSessionManager();
    private final Map<String, GameProcess> processesBySession = new ConcurrentHashMap<>();

    public GameLaunchService(
            URI manifestUri,
            Path manifestCacheFile,
            VersionInstaller versionInstaller,
            JavaLocator javaLocator,
            LaunchPlanner launchPlanner,
            ClasspathBuilder classpathBuilder,
            NativeExtractor nativeExtractor,
            VirtualAssetInstaller virtualAssetInstaller,
            ProcessLauncher processLauncher
    ) {
        this.manifestUri = Objects.requireNonNull(manifestUri, "manifestUri");
        this.manifestCacheFile = Objects.requireNonNull(manifestCacheFile, "manifestCacheFile");
        this.versionInstaller = Objects.requireNonNull(versionInstaller, "versionInstaller");
        this.javaLocator = Objects.requireNonNull(javaLocator, "javaLocator");
        this.launchPlanner = Objects.requireNonNull(launchPlanner, "launchPlanner");
        this.classpathBuilder = Objects.requireNonNull(classpathBuilder, "classpathBuilder");
        this.nativeExtractor = Objects.requireNonNull(nativeExtractor, "nativeExtractor");
        this.virtualAssetInstaller = Objects.requireNonNull(virtualAssetInstaller, "virtualAssetInstaller");
        this.processLauncher = Objects.requireNonNull(processLauncher, "processLauncher");
    }

    private static LaunchException javaRequirementNotFound(JavaRequirement requirement) {
        return new LaunchException(
                LaunchFailure.EXECUTABLE_NOT_FOUND,
                BackendError.of("launch.javaRequirementNotFound", requirement.majorVersion()),
                null
        );
    }

    /**
     * 使用指定游戏目录启动游戏。
     *
     * <p>目录由前端选择，但安装、登录、Java 选择、natives 解压和进程启动都在后端完成。</p>
     */
    public GameLaunch launch(
            String instanceId,
            Path gameDirectory,
            String username,
            LaunchOptions options,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launch(LaunchContext.defaults(), instanceId, gameDirectory, username, options,
                VersionIsolationMode.FULL, downloadListener, processListener);
    }

    public GameLaunch launch(
            LaunchContext context,
            String instanceId,
            Path gameDirectory,
            String username,
            LaunchOptions options,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launch(
                context,
                instanceId,
                gameDirectory,
                username,
                options,
                VersionIsolationMode.FULL,
                downloadListener,
                processListener
        );
    }

    /**
     * 使用指定游戏目录和隔离策略启动游戏。
     */
    public GameLaunch launch(
            String instanceId,
            Path gameDirectory,
            String username,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launch(LaunchContext.defaults(), instanceId, gameDirectory, username, options,
                isolationMode, false, downloadListener, processListener);
    }

    public GameLaunch launch(
            LaunchContext context,
            String instanceId,
            Path gameDirectory,
            String username,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launch(context, instanceId, gameDirectory, username, options, isolationMode,
                false, downloadListener, processListener);
    }

    public GameLaunch launch(
            String instanceId,
            Path gameDirectory,
            String username,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            boolean allowIncompatibleJava,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launch(LaunchContext.defaults(), instanceId, gameDirectory, username, options,
                isolationMode, allowIncompatibleJava, downloadListener, processListener);
    }

    public GameLaunch launch(
            LaunchContext context,
            String instanceId,
            Path gameDirectory,
            String username,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            boolean allowIncompatibleJava,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launch(context, instanceId, gameDirectory, new OfflineAccount(username).login(),
                Optional.empty(), options, isolationMode, allowIncompatibleJava,
                downloadListener, processListener);
    }

    public GameLaunch launch(
            LaunchContext context,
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
        Objects.requireNonNull(snapshot, "snapshot");
        return launch(context, instanceId, gameDirectory, new OfflineAccount(username).login(),
                Optional.empty(), options, isolationMode, allowIncompatibleJava, snapshot,
                downloadListener, processListener);
    }

    /**
     * 使用已经解析好的账号启动游戏。
     *
     * <p>{@code injector} 非空时会在 JVM 参数中注入 authlib-injector，
     * 登录本身由调用方（{@code AccountService}）完成；这里只负责启动编排。</p>
     */
    public GameLaunch launch(
            String instanceId,
            Path gameDirectory,
            AuthSession auth,
            Optional<AuthlibInjector> injector,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launch(LaunchContext.defaults(), instanceId, gameDirectory, auth, injector,
                options, isolationMode, false, downloadListener, processListener);
    }

    public GameLaunch launch(
            LaunchContext context,
            String instanceId,
            Path gameDirectory,
            AuthSession auth,
            Optional<AuthlibInjector> injector,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launch(context, instanceId, gameDirectory, auth, injector, options, isolationMode,
                false, downloadListener, processListener);
    }

    public GameLaunch launch(
            String instanceId,
            Path gameDirectory,
            AuthSession auth,
            Optional<AuthlibInjector> injector,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            boolean allowIncompatibleJava,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launch(LaunchContext.defaults(), instanceId, gameDirectory, auth, injector,
                options, isolationMode, allowIncompatibleJava, downloadListener, processListener);
    }

    public GameLaunch launch(
            LaunchContext context,
            String instanceId,
            Path gameDirectory,
            AuthSession auth,
            Optional<AuthlibInjector> injector,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            boolean allowIncompatibleJava,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        return launchInternal(context, instanceId, gameDirectory, auth, injector, options,
                isolationMode, allowIncompatibleJava, null, downloadListener, processListener);
    }

    public GameLaunch launch(
            LaunchContext context,
            String instanceId,
            Path gameDirectory,
            AuthSession auth,
            Optional<AuthlibInjector> injector,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            boolean allowIncompatibleJava,
            DownloadTaskSnapshot snapshot,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(snapshot, "snapshot");
        return launchInternal(context, instanceId, gameDirectory, auth, injector, options,
                isolationMode, allowIncompatibleJava, snapshot, downloadListener, processListener);
    }

    private GameLaunch launchInternal(
            LaunchContext context,
            String instanceId,
            Path gameDirectory,
            AuthSession auth,
            Optional<AuthlibInjector> injector,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            boolean allowIncompatibleJava,
            DownloadTaskSnapshot snapshot,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Objects.requireNonNull(auth, "auth");
        Objects.requireNonNull(isolationMode, "isolationMode");
        gameSessions.claim(context.sessionId(), instanceId, gameDirectory)
                .orElseThrow(() -> new BackendException(
                        BackendError.of("launch.sessionAlreadyActive", instanceId)));
        try {
            GameLaunch launch = InstallationCoordinator.withInstance(gameDirectory, instanceId, () ->
                    launchLocked(
                            context,
                            instanceId,
                            gameDirectory,
                            auth,
                            injector,
                            options,
                            isolationMode,
                            allowIncompatibleJava,
                            snapshot,
                            downloadListener,
                            withSessionTracking(context.sessionId(), processListener)
                    ));
            if (!gameSessions.markRunning(context.sessionId()) && launch.process().isAlive()) {
                launch.process().stop();
                throw new InterruptedException("Game launch cancelled");
            }
            return launch;
        } catch (IOException | InterruptedException | RuntimeException | Error e) {
            gameSessions.failLaunch(context.sessionId());
            throw e;
        }
    }

    public Optional<GameSessionManager.Session> beginSession(String instanceId, Path gameDirectory) {
        return gameSessions.begin(instanceId, gameDirectory);
    }

    public Optional<GameSessionManager.Session> activeSession(String sessionId) {
        return gameSessions.active(sessionId);
    }

    public Optional<GameSessionManager.Session> session(String sessionId) {
        return gameSessions.session(sessionId);
    }

    public Optional<GameSessionManager.Session> currentSession(String instanceId, Path gameDirectory) {
        return gameSessions.current(instanceId, gameDirectory);
    }

    public Optional<GameSessionManager.Session> latestSession(String instanceId, Path gameDirectory) {
        return gameSessions.latest(instanceId, gameDirectory);
    }

    public List<GameSessionManager.Session> activeSessions() {
        return gameSessions.activeSessions();
    }

    public Optional<GameSessionManager.Session> failSession(String sessionId) {
        return gameSessions.fail(sessionId);
    }

    public Optional<GameSessionManager.Session> cancelSession(String sessionId) {
        return stopSession(sessionId);
    }

    public Optional<GameSessionManager.Session> stopSession(String sessionId) {
        Optional<GameSessionManager.Session> active = gameSessions.active(sessionId);
        if (active.isEmpty()) {
            return Optional.empty();
        }
        if (active.get().state() != GameSessionManager.State.RUNNING) {
            return gameSessions.cancel(sessionId);
        }
        GameProcess process = processesBySession.remove(sessionId);
        if (process != null && process.isAlive()) {
            process.stop();
        }
        return gameSessions.exit(sessionId);
    }

    private GameLaunch launchLocked(
            LaunchContext context,
            String instanceId,
            Path gameDirectory,
            AuthSession auth,
            Optional<AuthlibInjector> injector,
            LaunchOptions options,
            VersionIsolationMode isolationMode,
            boolean allowIncompatibleJava,
            DownloadTaskSnapshot snapshot,
            DownloadListener downloadListener,
            ProcessListener processListener
    ) throws IOException, InterruptedException {
        InstalledVersion installed = snapshot == null
                ? versionInstaller.install(
                        instanceId,
                        gameDirectory,
                        manifestUri,
                        manifestCacheFile,
                        downloadListener)
                : versionInstaller.install(
                        instanceId,
                        instanceId,
                        gameDirectory,
                        manifestUri,
                        manifestCacheFile,
                        snapshot,
                        downloadListener,
                        new DownloadCancellationToken());

        try (SharedLibraryReadLease ignored = SharedLibraryReadLease.acquire(
                gameDirectory.resolve("libraries"))) {
            JavaRuntime java = selectJava(installed, context);

            Path gameDataDirectory = GameDataLayout.resolveForInstance(
                    installed.gameDirectory(),
                    installed.versionDirectory(),
                    isolationMode
            );
            if (context.autoGameLanguage()) {
                GameLanguageInitializer.apply(gameDataDirectory, context.launcherLocale(),
                        installed.clientJar());
            }
            NeoForge262VulkanFix.apply(installed.manifest(), gameDataDirectory);

            LaunchPlan plan = launchPlanner.create(
                    installed,
                    auth,
                    java,
                    options,
                    gameDataDirectory,
                    allowIncompatibleJava
            ).withInjector(injector);

            plan = virtualAssetInstaller.prepare(plan);
            nativeExtractor.extract(plan);
            List<Path> classpath = classpathBuilder.build(plan);
            Instant startedAt = Instant.now();
            GameProcess process = processLauncher.launch(
                    plan, classpath,
                    withSessionAndGameDataDirectory(
                            context.sessionId(), processListener, plan.gameDirectory(), startedAt));
            registerProcess(context.sessionId(), process);

            return new GameLaunch(context.sessionId(), installed, plan, java, classpath, process);
        }
    }

    private void registerProcess(String sessionId, GameProcess process) {
        processesBySession.put(sessionId, process);
        if (!process.isAlive()) {
            processesBySession.remove(sessionId, process);
        }
    }

    private static ProcessListener withSessionAndGameDataDirectory(String sessionId,
                                                                   ProcessListener listener,
                                                                   Path gameDataDirectory,
                                                                   Instant startedAt) {
        ProcessListener actual = listener == null ? ProcessListener.NONE : listener;
        return new ProcessListener() {
            @Override
            public void onLog(String line, boolean error) {
                actual.onLog(sessionId, line, error);
            }

            @Override
            public void onExit(GameExit exit) {
                actual.onExit(
                        sessionId,
                        GameExitEnricher.apply(exit, gameDataDirectory, startedAt),
                        gameDataDirectory);
            }
        };
    }

    private ProcessListener withSessionTracking(String sessionId, ProcessListener listener) {
        ProcessListener actual = listener == null ? ProcessListener.NONE : listener;
        return new ProcessListener() {
            @Override
            public void onLog(String line, boolean error) {
                actual.onLog(sessionId, line, error);
            }

            @Override
            public void onLog(String callbackSessionId, String line, boolean error) {
                actual.onLog(callbackSessionId, line, error);
            }

            @Override
            public void onExit(String callbackSessionId, GameExit exit, Path gameDataDirectory) {
                processesBySession.remove(callbackSessionId);
                gameSessions.exit(callbackSessionId);
                actual.onExit(callbackSessionId, exit, gameDataDirectory);
            }
        };
    }

    public JavaCompatibilityCheck inspectJava(InstalledVersion installed) throws LaunchException {
        return inspectJava(installed, LaunchContext.defaults());
    }

    public JavaCompatibilityCheck inspectJava(InstalledVersion installed, LaunchContext context)
            throws LaunchException {
        JavaVersionAdvisor.Assessment assessment = JavaVersionAdvisor.assess(installed.manifest());
        return inspectJava(JavaRequirement.from(installed.manifest()), assessment, context);
    }

    public JavaCompatibilityCheck inspectJavaForLoaderInstall(String gameVersion, boolean forgeLike)
            throws LaunchException {
        return inspectJavaForLoaderInstall(gameVersion, forgeLike, LaunchContext.defaults());
    }

    public JavaCompatibilityCheck inspectJavaForLoaderInstall(
            String gameVersion, boolean forgeLike, LaunchContext context) throws LaunchException {
        JavaVersionAdvisor.Assessment assessment =
                JavaVersionAdvisor.assess(gameVersion, forgeLike);
        return inspectJava(JavaVersionAdvisor.requirementFor(assessment), assessment, context);
    }

    private JavaCompatibilityCheck inspectJava(JavaRequirement requirement,
                                               JavaVersionAdvisor.Assessment assessment,
                                               LaunchContext context)
            throws LaunchException {
        JavaRuntime runtime = resolveJava(requirement, assessment, context);
        List<JavaVersionAdvice> advice = JavaVersionAdvisor.evaluate(
                assessment, runtime);
        return new JavaCompatibilityCheck(
                assessment.recommendedMajorVersion(),
                runtime,
                advice.isEmpty(),
                advice
        );
    }

    private JavaRuntime selectJava(InstalledVersion installed, LaunchContext context)
            throws LaunchException {
        JavaVersionAdvisor.Assessment assessment = JavaVersionAdvisor.assess(installed.manifest());
        return resolveJava(JavaRequirement.from(installed.manifest()), assessment, context);
    }

    private JavaRuntime resolveJava(JavaRequirement requirement,
                                    JavaVersionAdvisor.Assessment assessment,
                                    LaunchContext context)
            throws LaunchException {
        if (context.javaSelectionMode() == JavaSelectionMode.MANUAL) {
            Path path = context.selectedJavaPath();
            if (path == null) {
                throw new LaunchException(
                        LaunchFailure.EXECUTABLE_NOT_FOUND,
                        BackendError.of("launch.manualJavaNotConfigured"),
                        null
                );
            }
            JavaRuntime runtime = javaLocator.inspect(path).orElseThrow(() -> new LaunchException(
                    LaunchFailure.EXECUTABLE_NOT_FOUND,
                    BackendError.of("launch.manualJavaUnavailable", path),
                    null
            ));
            return runtime;
        }

        return JavaRuntimeSelector.selectBest(
                        javaLocator.discover(), requirement, assessment)
                .or(() -> javaLocator.findClosest(requirement))
                .orElseThrow(() -> javaRequirementNotFound(requirement));
    }
}
