package org.chs.camlauncher.backend.api;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.auth.AccountService;
import org.chs.camlauncher.backend.auth.injector.AuthlibInjectorService;
import org.chs.camlauncher.backend.auth.store.AccountStore;
import org.chs.camlauncher.backend.auth.store.AuthServerStore;
import org.chs.camlauncher.backend.auth.yggdrasil.AuthServerService;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.config.BackendPaths;
import org.chs.camlauncher.backend.config.SingleInstanceLock;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.plan.AssetDownloadPlanner;
import org.chs.camlauncher.backend.download.plan.DownloadPlanner;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.instance.install.VersionDirectoryStage;
import org.chs.camlauncher.backend.instance.install.VersionInstaller;
import org.chs.camlauncher.backend.json.JsonService;
import org.chs.camlauncher.backend.language.LanguageService;
import org.chs.camlauncher.backend.launch.GameLaunchService;
import org.chs.camlauncher.backend.launch.LaunchCompatibilityService;
import org.chs.camlauncher.backend.launch.LaunchPlanner;
import org.chs.camlauncher.backend.launch.classpath.ClasspathBuilder;
import org.chs.camlauncher.backend.launch.prepare.NativeExtractor;
import org.chs.camlauncher.backend.launch.prepare.VirtualAssetInstaller;
import org.chs.camlauncher.backend.launch.process.ProcessLauncher;
import org.chs.camlauncher.backend.loader.ExternalLoaderInstaller;
import org.chs.camlauncher.backend.loader.InstallerApprovalService;
import org.chs.camlauncher.backend.loader.fabric.FabricInstaller;
import org.chs.camlauncher.backend.loader.fabric.FabricService;
import org.chs.camlauncher.backend.loader.forge.ForgeService;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeService;
import org.chs.camlauncher.backend.loader.optifine.OptiFineInstaller;
import org.chs.camlauncher.backend.loader.optifine.OptiFineService;
import org.chs.camlauncher.backend.loader.quilt.QuiltInstaller;
import org.chs.camlauncher.backend.loader.quilt.QuiltService;
import org.chs.camlauncher.backend.log.LatestLogService;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.VersionManifestService;
import org.chs.camlauncher.backend.mod.service.ModIconService;
import org.chs.camlauncher.backend.mod.service.ModService;
import org.chs.camlauncher.backend.mod.source.CurseForgeClient;
import org.chs.camlauncher.backend.mod.source.ModrinthClient;
import org.chs.camlauncher.backend.modpack.ModpackInstaller;
import org.chs.camlauncher.backend.runtime.install.JavaDownloadService;
import org.chs.camlauncher.backend.runtime.install.ManagedJavaRepository;
import org.chs.camlauncher.backend.runtime.locator.JavaLocator;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.chs.camlauncher.backend.system.*;
import org.chs.camlauncher.backend.theme.ThemeService;
import org.chs.camlauncher.backend.version.VersionInfo;
import org.chs.camlauncher.backend.update.UpdateService;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Objects;

/**
 * 后端组合根：创建领域服务，暴露稳定 facade，并管理生命周期。
 */
public final class CAMLBackend implements AutoCloseable {
    private static final Logger LOGGER = LogManager.getLogger(CAMLBackend.class);

    private final BackendConfig config;
    private final BackendSettings settings;
    private final BackendJava java;
    private final BackendAccounts accounts;
    private final BackendDownloads downloads;
    private final BackendInstances instances;
    private final BackendLaunch launch;
    private final BackendUpdate update;
    private final LatestLogService latestLogService;
    private SingleInstanceLock instanceLock;
    private boolean started;

    public CAMLBackend(BackendConfig config) {
        this.config = Objects.requireNonNull(config, "config");

        Core core = createCore(config);
        DownloadSourceProvider sourceProvider = DownloadSourceProvider.defaults();
        DownloadCore downloadCore = createDownloadCore(config, core, sourceProvider);
        InstallerApprovalService installerApprovalService = new InstallerApprovalService();
        LoaderStack loaders = createLoaders(
                config, core, downloadCore, installerApprovalService, sourceProvider);
        LaunchStack launchStack = createLaunchStack(config, core, downloadCore);
        AccountStack accountStack = createAccounts(config, core);

        latestLogService = new LatestLogService(
                config.dataDirectory().resolve("logs").resolve("latest.log"));

        settings = new BackendSettings(
                core.themeService(), core.settingsService(), core.languageService(),
                core.systemMemoryService(), core.systemInfo(), core.deviceInfo(),
                core.projectDependencies());
        java = new BackendJava(
                core.javaLocator(), downloadCore.managedJavaRepository(),
                downloadCore.javaDownloadService(), core.settingsService());
        accounts = new BackendAccounts(
                accountStack.accountService(), accountStack.authlibInjectorService(),
                core.settingsService());
        downloads = new BackendDownloads(
                config.dataDirectory(), core.settingsService(),
                downloadCore.versionManifestService(), downloadCore.downloadPlanner(),
                downloadCore.assetDownloadPlanner(), downloadCore.modService(),
                loaders.modpackInstaller(), downloadCore.modIconService(),
                downloadCore.versionInstaller(), loaders.fabricService(),
                loaders.fabricInstaller(), loaders.forgeService(), loaders.neoForgeService(),
                loaders.quiltService(), loaders.quiltInstaller(), loaders.optiFineService(),
                loaders.optiFineInstaller(), loaders.externalLoaderInstaller(),
                installerApprovalService, sourceProvider);
        instances = new BackendInstances(
                core.settingsService(), core.metadata(), downloadCore.modService());
        launch = new BackendLaunch(
                launchStack.gameLaunchService(), accountStack.accountService(),
                downloadCore.versionInstaller(), launchStack.launchCompatibilityService(),
                core.settingsService(), settings, config.dataDirectory());
        update = new BackendUpdate(new UpdateService(
                config.dataDirectory().resolve("cache").resolve("update.json")));
    }

    private static Core createCore(BackendConfig config) {
        SettingsService settingsService = new SettingsService(config.dataDirectory());
        return new Core(
                new JsonService(),
                new MetadataService(),
                new JavaLocator(config.dataDirectory().resolve("java")),
                new FileDownloader(),
                settingsService,
                new LanguageService(config.dataDirectory(), settingsService),
                new ThemeService(config.dataDirectory()),
                new SystemMemoryService(),
                new SystemInfoService().read(),
                new DeviceInfoService().read(),
                new ProjectDependencyService().dependencies()
        );
    }

    private static DownloadCore createDownloadCore(
            BackendConfig config, Core core, DownloadSourceProvider sourceProvider) {
        VersionManifestService versionManifestService = new VersionManifestService(sourceProvider);
        DownloadPlanner downloadPlanner = new DownloadPlanner(sourceProvider);
        AssetDownloadPlanner assetDownloadPlanner = new AssetDownloadPlanner(sourceProvider);
        ManagedJavaRepository managedJavaRepository =
                new ManagedJavaRepository(config.dataDirectory(), core.javaLocator());
        JavaDownloadService javaDownloadService =
                new JavaDownloadService(managedJavaRepository, core.fileDownloader());
        CurseForgeClient curseForgeClient = new CurseForgeClient();
        ModService modService = new ModService(
                new ModrinthClient(), curseForgeClient, core.fileDownloader());
        ModIconService modIconService = new ModIconService(config.dataDirectory());
        VersionInstaller versionInstaller = new VersionInstaller(
                core.metadata(), versionManifestService, downloadPlanner,
                assetDownloadPlanner, core.fileDownloader());
        return new DownloadCore(
                versionManifestService, downloadPlanner, assetDownloadPlanner,
                managedJavaRepository, javaDownloadService, curseForgeClient,
                modService, modIconService, versionInstaller);
    }

    private static LoaderStack createLoaders(
            BackendConfig config, Core core, DownloadCore downloadCore,
            InstallerApprovalService installerApprovalService,
            DownloadSourceProvider sourceProvider) {
        FabricService fabricService = new FabricService(sourceProvider);
        FabricInstaller fabricInstaller = new FabricInstaller(
                downloadCore.versionInstaller(), fabricService, core.fileDownloader(),
                VersionManifestService.DEFAULT_MANIFEST_URI, manifestCache(config), sourceProvider);
        ForgeService forgeService = new ForgeService(sourceProvider);
        NeoForgeService neoForgeService = new NeoForgeService(sourceProvider);
        QuiltService quiltService = new QuiltService(sourceProvider);
        QuiltInstaller quiltInstaller = new QuiltInstaller(
                downloadCore.versionInstaller(), quiltService, core.fileDownloader(),
                VersionManifestService.DEFAULT_MANIFEST_URI, manifestCache(config), sourceProvider);
        OptiFineService optiFineService = new OptiFineService(sourceProvider);
        ExternalLoaderInstaller externalLoaderInstaller = new ExternalLoaderInstaller(
                downloadCore.versionInstaller(), core.javaLocator(), core.fileDownloader(),
                core.metadata(), VersionManifestService.DEFAULT_MANIFEST_URI, manifestCache(config),
                installerApprovalService, sourceProvider);
        ModpackInstaller modpackInstaller = new ModpackInstaller(
                downloadCore.versionInstaller(), fabricInstaller, quiltInstaller,
                externalLoaderInstaller, core.fileDownloader(), downloadCore.curseForgeClient(),
                VersionManifestService.DEFAULT_MANIFEST_URI, manifestCache(config));
        OptiFineInstaller optiFineInstaller = new OptiFineInstaller(
                downloadCore.versionInstaller(), externalLoaderInstaller, core.javaLocator(),
                core.fileDownloader(), VersionManifestService.DEFAULT_MANIFEST_URI,
                manifestCache(config), optiFineService, installerApprovalService, sourceProvider);
        return new LoaderStack(
                fabricService, fabricInstaller, forgeService, neoForgeService,
                quiltService, quiltInstaller, optiFineService, externalLoaderInstaller,
                modpackInstaller, optiFineInstaller);
    }

    private static LaunchStack createLaunchStack(
            BackendConfig config, Core core, DownloadCore downloadCore) {
        LaunchCompatibilityService launchCompatibilityService =
                new LaunchCompatibilityService(core.metadata());
        LaunchPlanner launchPlanner = new LaunchPlanner();
        ClasspathBuilder classpathBuilder = new ClasspathBuilder();
        NativeExtractor nativeExtractor = new NativeExtractor();
        VirtualAssetInstaller virtualAssetInstaller = new VirtualAssetInstaller();
        ProcessLauncher processLauncher = new ProcessLauncher();
        GameLaunchService gameLaunchService = new GameLaunchService(
                VersionManifestService.DEFAULT_MANIFEST_URI, manifestCache(config),
                downloadCore.versionInstaller(), core.javaLocator(), launchPlanner,
                classpathBuilder, nativeExtractor, virtualAssetInstaller, processLauncher);
        return new LaunchStack(launchCompatibilityService, gameLaunchService);
    }

    private static AccountStack createAccounts(BackendConfig config, Core core) {
        AccountStore accountStore = new AccountStore(config.dataDirectory(), core.json());
        AuthServerService authServerService = new AuthServerService(
                new AuthServerStore(config.dataDirectory(), core.json()));
        AuthlibInjectorService authlibInjectorService = new AuthlibInjectorService(
                config.dataDirectory(), core.fileDownloader());
        AccountService accountService = new AccountService(
                accountStore, authServerService, authlibInjectorService, core.settingsService());
        return new AccountStack(accountService, authlibInjectorService);
    }

    private static java.nio.file.Path manifestCache(BackendConfig config) {
        return config.dataDirectory().resolve("cache").resolve("version_manifest_v2.json");
    }

    public void start() {
        if (started) {
            return;
        }

        try {
            BackendPaths.ensure(config);
            instanceLock = SingleInstanceLock.tryAcquire(config.dataDirectory())
                    .orElseThrow(() -> new IOException("CAML 已在运行"));
            settings.ensureThemes();
            latestLogService.start();
            settings.initializeLanguage();
            settings.initializeAutoGameLanguage();
            settings.initializeUpdateCheckMode();
            downloads.initialize();
            java.initialize();
            accounts.initialize();
            for (var gameDirectory : settings.knownGameDirectories(config.gameDirectory())) {
                VersionDirectoryStage.recover(gameDirectory);
            }
        } catch (IOException e) {
            closeInstanceLock();
            LOGGER.error("后端初始化失败，无法准备目录、主题、日志、语言或设置", e);
            throw new UncheckedIOException("Failed to prepare CAML directories", e);
        } catch (RuntimeException e) {
            // 任何 RuntimeException 也必须归还单实例锁：否则 started 仍是 false，
            // 而锁还握着，同一实例或下一个实例重试时会误报“CAML 已在运行”。
            closeInstanceLock();
            LOGGER.error("后端初始化失败，无法准备目录、主题、日志、语言或设置", e);
            throw e;
        }

        started = true;
        LOGGER.info("CAML backend {} started", VersionInfo.version());
        LOGGER.info("Version source: {}", VersionInfo.source().logName());
        LOGGER.info("Data directory: {}", config.dataDirectory());
        LOGGER.info("Game directory: {}", config.gameDirectory());
        LOGGER.info("Themes directory: {}", settings.themesDirectory());
    }

    public BackendStatus status() {
        return new BackendStatus(
                started, VersionInfo.version(), config.dataDirectory(), config.gameDirectory());
    }

    public void appendUiLog(String line) {
        latestLogService.append(line);
    }

    public void markUiFailure() {
        latestLogService.markFailure();
    }

    public BackendSettings settings() {
        return settings;
    }

    public BackendJava java() {
        return java;
    }

    public BackendAccounts accounts() {
        return accounts;
    }

    public BackendDownloads downloads() {
        return downloads;
    }

    public BackendInstances instances() {
        return instances;
    }

    public BackendLaunch launch() {
        return launch;
    }

    public BackendUpdate update() {
        return update;
    }

    @Override
    public void close() {
        if (started) {
            started = false;
            LOGGER.info("CAML backend stopped");
        }
        latestLogService.close();
        closeInstanceLock();
    }

    private void closeInstanceLock() {
        if (instanceLock == null) {
            return;
        }
        try {
            instanceLock.close();
        } catch (IOException e) {
            LOGGER.warn("释放单实例锁失败", e);
        } finally {
            instanceLock = null;
        }
    }

    /**
     * 共享基础设施单例：由域工厂按需取用，避免重复构造（如 FileDownloader 双实例会带来双份线程池）。
     */
    private record Core(
            JsonService json,
            MetadataService metadata,
            JavaLocator javaLocator,
            FileDownloader fileDownloader,
            SettingsService settingsService,
            LanguageService languageService,
            ThemeService themeService,
            SystemMemoryService systemMemoryService,
            SystemInfo systemInfo,
            DeviceInfo deviceInfo,
            List<ProjectDependency> projectDependencies
    ) {
    }

    /**
     * 下载与内容基础栈：版本安装、下载计划、Mod/图标与 Java 托管仓库。
     */
    private record DownloadCore(
            VersionManifestService versionManifestService,
            DownloadPlanner downloadPlanner,
            AssetDownloadPlanner assetDownloadPlanner,
            ManagedJavaRepository managedJavaRepository,
            JavaDownloadService javaDownloadService,
            CurseForgeClient curseForgeClient,
            ModService modService,
            ModIconService modIconService,
            VersionInstaller versionInstaller
    ) {
    }

    /**
     * 加载器安装栈：Fabric/Quilt/Forge/NeoForge/OptiFine 与整合包。
     */
    private record LoaderStack(
            FabricService fabricService,
            FabricInstaller fabricInstaller,
            ForgeService forgeService,
            NeoForgeService neoForgeService,
            QuiltService quiltService,
            QuiltInstaller quiltInstaller,
            OptiFineService optiFineService,
            ExternalLoaderInstaller externalLoaderInstaller,
            ModpackInstaller modpackInstaller,
            OptiFineInstaller optiFineInstaller
    ) {
    }

    /**
     * 启动栈：启动计划、兼容修复与游戏启动服务。
     */
    private record LaunchStack(
            LaunchCompatibilityService launchCompatibilityService,
            GameLaunchService gameLaunchService
    ) {
    }

    /**
     * 账号栈：账号服务与 authlib-injector。
     */
    private record AccountStack(
            AccountService accountService,
            AuthlibInjectorService authlibInjectorService
    ) {
    }
}
