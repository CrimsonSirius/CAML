package org.chs.camlauncher.front;

import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.application.Application;
import javafx.application.ConditionalFeature;
import javafx.application.Platform;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HeaderBar;
import javafx.scene.layout.Region;
import javafx.scene.paint.Paint;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.util.Duration;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.api.BackendSettings;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.backend.settings.WindowState;
import org.chs.camlauncher.backend.system.SystemMemoryInfo;
import org.chs.camlauncher.backend.theme.ThemeInfo;
import org.chs.camlauncher.front.text.CrashText;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.MainView;
import org.chs.camlauncher.front.view.common.CrashWindow;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.MainViewModel;
import org.chs.camlauncher.language.contract.LanguageFallbackMode;
import org.chs.camlauncher.language.contract.LanguageSelectionMode;
import org.chs.camlauncher.ui.theme.CamlMotion;
import org.chs.camlauncher.ui.theme.CamlTheme;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * JavaFX 应用入口。
 *
 * <p>CAMLFront 只负责界面展示和交互。配置、目录创建、网络和进程操作全部由
 * {@link CAMLBackend} 负责，前端不直接调用文件系统 API。</p>
 */
public final class CAMLApplication extends Application {
    /**
     * {@code init()} 阶段启动失败窗口的最长等待秒数。
     *
     * <p>{@code init()} 必须阻塞到窗口关闭，否则 {@code LauncherImpl} 会立刻 tkExit，
     * 窗口来不及看。但完全无上限又会变成一个关不掉的后台进程，因此留一个兜底。</p>
     */
    private static final int STARTUP_WINDOW_TIMEOUT_SECONDS = 300;

    private CAMLBackend backend;
    private MainViewModel viewModel;
    private MainView view;
    private Scene scene;
    private Stage stage;
    private Logger logger;
    private List<ThemeInfo> themes = List.of();
    private ThemeInfo activeTheme;
    private int savedMaxMemoryMb = BackendSettings.DEFAULT_MAX_MEMORY_MB;
    private SystemMemoryInfo systemMemory;
    private Path gameDirectory;
    private Path defaultGameDirectory;
    private List<GameLocation> gameLocations = List.of();
    private boolean fullVersionIsolation = BackendSettings.DEFAULT_VERSION_ISOLATION
            == VersionIsolationMode.FULL;
    private String jvmArguments = BackendSettings.DEFAULT_JVM_ARGUMENTS;
    private boolean autoGameLanguage = true;
    private JavaSelectionMode javaSelectionMode = JavaSelectionMode.AUTO;
    private Path selectedJavaPath;
    private String lastLaunchedInstanceId = "1.21.4";
    private LanguageSelectionMode languageSelectionMode = LanguageSelectionMode.AUTO;
    private String language = UiText.DEFAULT_LOCALE;
    private LanguageFallbackMode languageFallbackMode = LanguageFallbackMode.KEY;
    private String languageFallbackLocale = UiText.DEFAULT_LOCALE;
    private long languageChangeGeneration;
    private long languageFallbackChangeGeneration;
    private WindowState savedWindowState;
    private FadeTransition themeTransition;
    private FrontendCrash crash;
    private volatile boolean stopping;

    private static Paint backgroundFill(Region region) {
        if (region.getBackground() == null || region.getBackground().getFills().isEmpty()) {
            return null;
        }
        return region.getBackground().getFills().getFirst().getFill();
    }

    private static Screen screenFor(WindowState state) {
        Screen best = null;
        double bestArea = 0;
        for (Screen candidate : Screen.getScreens()) {
            Rectangle2D bounds = candidate.getVisualBounds();
            double width = Math.max(0, Math.min(state.x() + state.width(), bounds.getMaxX())
                    - Math.max(state.x(), bounds.getMinX()));
            double height = Math.max(0, Math.min(state.y() + state.height(), bounds.getMaxY())
                    - Math.max(state.y(), bounds.getMinY()));
            double area = width * height;
            if (area > bestArea) {
                bestArea = area;
                best = candidate;
            }
        }
        return bestArea >= 64 * 64 ? best : null;
    }

    private static WindowSizePlanner.WindowGeometry clampToScreen(
            WindowState state, Rectangle2D screen, WindowSizePlanner.WindowMetrics metrics) {
        double width = Math.clamp(state.width(), metrics.minWidth(), screen.getWidth());
        double height = Math.clamp(state.height(), metrics.minHeight(), screen.getHeight());
        double x = Math.clamp(state.x(), screen.getMinX(), screen.getMaxX() - width);
        double y = Math.clamp(state.y(), screen.getMinY(), screen.getMaxY() - height);
        return new WindowSizePlanner.WindowGeometry(x, y, width, height);
    }

    public static void main(String[] args) {
        launch(args);
    }

    @Override
    public void init() throws Exception {
        logger = LogManager.getLogger(CAMLApplication.class);
        crash = new FrontendCrash(new CrashPresenter(), this::appendCrashLog);
        crash.install();
        try {
            initializeBackendAndState();
        } catch (Exception | Error failure) {
            // 启动期失败走不到默认未捕获异常处理器：LauncherImpl 自己 catch 后 tkExit，
            // 之后 Platform.runLater 变成静默丢弃。因此必须在这里主动呈现，
            // 否则打包成 GUI 应用（desktop 的 Terminal=false）时就是"闪一下就没"。
            crash.reportStartupFailure(failure, true);
            closeBackendQuietly();
            throw failure;
        }
    }

    private void initializeBackendAndState() throws Exception {
        // 1. 初始化后端。
        // 注意：目录创建由 backend.start() 内部的 BackendPaths.ensure(...) 完成,
        // 前端不再直接读写文件，符合前后端职责分离要求。
        BackendConfig config = BackendConfig.defaults();
        defaultGameDirectory = config.gameDirectory();
        backend = new CAMLBackend(config);
        backend.start();
        var settingsApi = backend.settings();
        var javaApi = backend.java();

        UiText.initialize(settingsApi.languageService());
        var languageState = settingsApi.languageSnapshot();
        languageSelectionMode = settingsApi.languageSelectionMode();
        language = languageState.activeLocale();
        languageFallbackMode = languageState.fallbackMode();
        languageFallbackLocale = languageState.fallbackLocale();

        try {
            themes = settingsApi.listThemes();
            activeTheme = settingsApi.activeTheme();
        } catch (IOException e) {
            logger.warn("无法加载主题，将使用组件默认结构样式", e);
        }
        try {
            savedMaxMemoryMb = settingsApi.maxMemoryMb();
        } catch (IOException e) {
            logger.warn("无法读取内存设置，使用默认值 {}", BackendSettings.DEFAULT_MAX_MEMORY_MB, e);
        }
        try {
            gameDirectory = settingsApi.savedGameDirectory().orElse(config.gameDirectory());
        } catch (IOException e) {
            gameDirectory = config.gameDirectory();
            logger.warn("无法读取游戏位置设置，使用默认目录 {}", gameDirectory, e);
        }
        try {
            gameLocations = settingsApi.gameLocations(config.gameDirectory());
        } catch (IOException e) {
            gameLocations = List.of(new GameLocation(null, gameDirectory));
            logger.warn("无法读取游戏位置列表，将使用当前游戏位置", e);
        }
        try {
            fullVersionIsolation = settingsApi.versionIsolationMode() == VersionIsolationMode.FULL;
        } catch (IOException e) {
            fullVersionIsolation = BackendSettings.DEFAULT_VERSION_ISOLATION
                    == VersionIsolationMode.FULL;
            logger.warn("无法读取版本隔离设置，使用默认值 {}", BackendSettings.DEFAULT_VERSION_ISOLATION, e);
        }
        try {
            jvmArguments = settingsApi.jvmArguments();
        } catch (IOException e) {
            logger.warn("无法读取 JVM 参数设置，使用默认值", e);
        }
        try {
            autoGameLanguage = settingsApi.autoGameLanguage();
        } catch (IOException e) {
            logger.warn("无法读取自动游戏语言设置，使用默认值 true", e);
        }
        try {
            lastLaunchedInstanceId = settingsApi.lastLaunchedInstanceId()
                    .orElse(lastLaunchedInstanceId);
        } catch (IOException e) {
            logger.warn("无法读取最后启动实例，使用默认实例 {}", lastLaunchedInstanceId, e);
        }
        try {
            javaSelectionMode = javaApi.javaSelectionMode();
            selectedJavaPath = javaApi.selectedJavaPath().orElse(null);
        } catch (IOException e) {
            logger.warn("无法读取 Java 选择设置，使用自动选择", e);
        }
        try {
            savedWindowState = settingsApi.savedWindowState().orElse(null);
        } catch (IOException e) {
            logger.warn("无法读取窗口状态，使用默认窗口位置", e);
        }
        systemMemory = settingsApi.systemMemory();

        logger.info("CAML frontend initialized");
    }

    @Override
    public void start(Stage stage) {
        this.stage = stage;
        try {
            startInterface(stage);
        } catch (Exception | Error failure) {
            // 在 start() 里抛出会让 LauncherImpl 直接 tkExit，连崩溃窗口都显示不出来。
            // 这里改为显示窗口后正常返回，让应用以"只有崩溃窗口"的形态存活；
            // 用户关窗时由 onClose 调用 Platform.exit() 正常退出。
            if (crash == null) {
                throw failure;
            }
            crash.reportStartupFailure(failure, false);
        }
    }

    @SuppressWarnings("deprecation")
    private void startInterface(Stage stage) {
        boolean extendedWindow = Platform.isSupported(ConditionalFeature.EXTENDED_WINDOW);
        if (extendedWindow) {
            stage.initStyle(StageStyle.EXTENDED);
            HeaderBar.setPrefButtonHeight(stage, 0);
        }
        // 2. 组装 Controller 和 View
        LaunchSettings launchSettings = new LaunchSettings(
                savedMaxMemoryMb, gameDirectory, fullVersionIsolation, lastLaunchedInstanceId,
                javaSelectionMode, selectedJavaPath, autoGameLanguage, jvmArguments);
        viewModel = new MainViewModel(backend, launchSettings, gameLocations);
        view = new MainView(
                stage, viewModel, systemMemory, gameLocations,
                languageSelectionMode, language,
                languageFallbackMode, languageFallbackLocale,
                this::changeLanguage, this::changeLanguageFallback, extendedWindow);

        // 3. 优先恢复上次窗口状态；状态失效时按主屏幕可用区域计算默认尺寸。
        Rectangle2D screen = Screen.getPrimary().getVisualBounds();
        WindowSizePlanner.WindowMetrics metrics = WindowSizePlanner.compute(
                screen.getMinX(), screen.getMinY(), screen.getWidth(), screen.getHeight());
        WindowSizePlanner.WindowGeometry window = metrics.window();
        boolean restoreMaximized = false;
        if (savedWindowState != null) {
            Screen restoredScreen = screenFor(savedWindowState);
            if (restoredScreen != null) {
                screen = restoredScreen.getVisualBounds();
                metrics = WindowSizePlanner.compute(
                        screen.getMinX(), screen.getMinY(), screen.getWidth(), screen.getHeight());
                window = clampToScreen(savedWindowState, screen, metrics);
                restoreMaximized = savedWindowState.maximized();
            }
        }

        // 4. 设置场景：结构样式内置，配色来自 <data>/themes/*.css
        Scene scene = new Scene(view, window.width(), window.height());
        this.scene = scene;
        CamlTheme.install(scene);
        if (activeTheme != null) {
            try {
                CamlTheme.applyTheme(scene, activeTheme.file());
            } catch (RuntimeException e) {
                logger.warn("无法应用主题: {}", activeTheme.file(), e);
            }
        }
        view.configureThemes(themes, activeTheme, theme -> switchTheme(scene, theme));

        // 加载全局样式；资源缺失时退化为内联样式，避免影响启动。
        try {
            scene.getStylesheets().add(Objects.requireNonNull(
                    CAMLApplication.class.getResource("/styles/app.css")
            ).toExternalForm());
        } catch (Exception ignored) {
            logger.warn("未找到 /styles/app.css，使用纯内联样式。");
        }

        stage.setTitle("CAML");
        applyStageIcon(stage);
        stage.setMinWidth(metrics.minWidth());
        stage.setMinHeight(metrics.minHeight());
        stage.setScene(scene);
        stage.setWidth(window.width());
        stage.setHeight(window.height());
        stage.setX(window.x());
        stage.setY(window.y());
        stage.show();
        if (restoreMaximized) {
            stage.setMaximized(true);
        }
        applyExtendedWindow(stage, scene, extendedWindow);
        Platform.runLater(view::checkForUpdatesOnStartup);

        logger.info("窗口尺寸 {}x{}（屏幕可用区域 {}x{}）",
                (long) window.width(), (long) window.height(),
                (long) screen.getWidth(), (long) screen.getHeight());
    }

    @SuppressWarnings("deprecation")
    private void applyExtendedWindow(Stage stage, Scene scene, boolean extendedWindow) {
        if (!extendedWindow) {
            return;
        }
        view.applyCss();
        Region header = view.windowHeader();
        Paint fill = backgroundFill(header == null ? view : header);
        if (fill != null) {
            scene.setFill(fill);
        }
        if (header == null) {
            return;
        }
    }

    /**
     * 应用主题，并把选择写入 ~/.caml/theme.txt；非减少动画模式下使用短暂的淡出/淡入。
     */
    private void switchTheme(Scene scene, ThemeInfo theme) {
        if (CamlMotion.reduceMotion() || scene.getRoot() == null) {
            if (themeTransition != null) {
                themeTransition.stop();
                themeTransition = null;
                if (scene.getRoot() != null) {
                    scene.getRoot().setOpacity(1);
                }
            }
            applyTheme(scene, theme);
            return;
        }

        if (themeTransition != null) {
            themeTransition.stop();
            themeTransition = null;
        }
        if (scene.getRoot() instanceof Region region) {
            Paint fill = backgroundFill(region);
            if (fill != null) {
                scene.setFill(fill);
            }
        }
        FadeTransition fadeOut = new FadeTransition(Duration.millis(90), scene.getRoot());
        fadeOut.setToValue(0.6);
        fadeOut.setInterpolator(Interpolator.EASE_IN);
        fadeOut.setOnFinished(event -> {
            if (!applyTheme(scene, theme)) {
                scene.getRoot().setOpacity(1);
                themeTransition = null;
                return;
            }
            if (scene.getRoot() instanceof Region region) {
                region.applyCss();
                Paint fill = backgroundFill(region);
                if (fill != null) {
                    scene.setFill(fill);
                }
            }
            FadeTransition fadeIn = new FadeTransition(Duration.millis(180), scene.getRoot());
            fadeIn.setFromValue(0.6);
            fadeIn.setToValue(1);
            fadeIn.setInterpolator(Interpolator.EASE_OUT);
            fadeIn.setOnFinished(finished -> themeTransition = null);
            themeTransition = fadeIn;
            fadeIn.play();
        });
        themeTransition = fadeOut;
        fadeOut.play();
    }

    private boolean applyTheme(Scene scene, ThemeInfo theme) {
        try {
            CamlTheme.applyTheme(scene, theme.file());
        } catch (RuntimeException e) {
            logger.warn("无法应用主题: {}", theme.file(), e);
            return false;
        }
        activeTheme = theme;

        viewModel.settingsViewModel().saveThemeAsync(theme.id());
        return true;
    }

    private void applyStageIcon(Stage stage) {
        try (var stream = CAMLApplication.class.getResourceAsStream("/icons/caml.png")) {
            if (stream != null) {
                stage.getIcons().add(new Image(stream));
            }
        } catch (IOException | RuntimeException e) {
            logger.warn("无法加载窗口图标", e);
        }
    }

    private void changeLanguage(LanguageSelectionMode mode, String locale) {
        String nextLanguage = locale == null || locale.isBlank() ? language : locale;
        if (mode == languageSelectionMode && nextLanguage.equals(language)) {
            return;
        }
        LanguageSelectionMode previousMode = languageSelectionMode;
        String previousLanguage = language;
        languageSelectionMode = mode;
        language = nextLanguage;
        long generation = ++languageChangeGeneration;
        viewModel.settingsViewModel().switchLanguageAsync(mode, nextLanguage,
                snapshot -> {
                    if (stopping || generation != languageChangeGeneration) {
                        return;
                    }
                    language = snapshot.activeLocale();
                    reloadGameLocationsThen(() -> {
                        if (stopping || generation != languageChangeGeneration) {
                            return;
                        }
                        rebuildView(false);
                    });
                },
                message -> {
                    if (generation == languageChangeGeneration) {
                        languageSelectionMode = previousMode;
                        language = previousLanguage;
                    }
                    logger.warn("切换语言失败: {}", message);
                });
    }

    private void changeLanguageFallback(LanguageFallbackMode mode, String locale) {
        String nextLocale = UiText.normalizeLocale(locale);
        if (mode == languageFallbackMode && nextLocale.equals(languageFallbackLocale)) {
            return;
        }
        LanguageFallbackMode previousMode = languageFallbackMode;
        String previousLocale = languageFallbackLocale;
        languageFallbackMode = mode;
        languageFallbackLocale = nextLocale;
        long generation = ++languageFallbackChangeGeneration;
        viewModel.settingsViewModel().switchLanguageFallbackAsync(mode, nextLocale,
                snapshot -> {
                    if (stopping || generation != languageFallbackChangeGeneration) {
                        return;
                    }
                    languageFallbackLocale = snapshot.fallbackLocale();
                    reloadGameLocationsThen(() -> {
                        if (stopping || generation != languageFallbackChangeGeneration) {
                            return;
                        }
                        rebuildView(true);
                    });
                },
                message -> {
                    if (generation == languageFallbackChangeGeneration) {
                        languageFallbackMode = previousMode;
                        languageFallbackLocale = previousLocale;
                    }
                    logger.warn("设置语言回退失败: {}", message);
                });
    }

    private void rebuildView(boolean fallbackChange) {
        if (view == null || scene == null) {
            return;
        }
        MainView previous = view;
        view = previous.recreate(gameLocations);
        view.configureThemes(themes, activeTheme, theme -> switchTheme(scene, theme));
        previous.flushPendingSettings();
        previous.dispose();
        CamlTheme.markRoot(view);
        scene.setRoot(view);
        // 根容器接管重建期间的程序化焦点，避免焦点瞬间落到“主页”胶囊上。
        view.requestFocus();
        CamlTheme.install(scene);
        view.focusAfterRebuild(fallbackChange);
    }

    private void reloadGameLocationsThen(Runnable continuation) {
        if (defaultGameDirectory == null) {
            continuation.run();
            return;
        }
        viewModel.settingsViewModel().loadGameLocationsAsync(defaultGameDirectory,
                locations -> {
                    if (stopping) {
                        return;
                    }
                    gameLocations = locations;
                    continuation.run();
                },
                message -> {
                    logger.warn("刷新游戏位置列表失败: {}", message);
                    if (stopping) {
                        return;
                    }
                    if (view != null) {
                        gameLocations = view.localGameLocations();
                    }
                    continuation.run();
                });
    }

    @Override
    public void stop() {
        stopping = true;
        // 清理分五段并各自兜底：任何一段抛异常都不能让后面的段跳过，
        // 尤其是 backend.close()——它负责释放单实例锁。否则用户会遇到
        // "关了窗口但进程还在 / 下次启动提示 CAML 已在运行"。
        runQuietly("停止主题过渡", () -> {
            if (themeTransition != null) {
                themeTransition.stop();
                themeTransition = null;
            }
        });
        runQuietly("保存窗口状态", () -> {
            if (stage != null && viewModel != null) {
                viewModel.settingsViewModel().saveWindowStateAsync(new WindowState(
                        stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight(),
                        stage.isMaximized()));
            }
        });
        runQuietly("冲刷界面设置", () -> {
            if (view != null) {
                view.flushPendingSettings();
                view.dispose();
            }
        });
        runQuietly("关闭 ViewModel 与线程池", () -> {
            if (viewModel != null) {
                viewModel.shutdown();
            }
        });
        runQuietly("关闭后端", this::closeBackendQuietly);
        if (logger != null) {
            logger.info("CAML frontend stopped");
        }
    }

    private void runQuietly(String action, Runnable task) {
        try {
            task.run();
        } catch (RuntimeException | Error failure) {
            if (logger != null) {
                logger.warn("{}失败", action, failure);
            }
        }
    }

    private void closeBackendQuietly() {
        if (backend == null) {
            return;
        }
        try {
            backend.close();
        } catch (RuntimeException failure) {
            if (logger != null) {
                logger.warn("关闭后端失败", failure);
            }
        }
    }

    private void appendCrashLog(String line) {
        if (backend == null) {
            return;
        }
        try {
            // 后端日志服务未启动或已关闭时 append() 会自行忽略，这里只需防止异常外溢。
            backend.appendUiLog(line);
        } catch (RuntimeException ignored) {
            // 写日志失败不能反过来影响崩溃处理。
        }
    }

    private void copyToClipboard(String text) {
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
    }

    /** 启动器日志位置；只用于在崩溃窗口里给用户指路。 */
    private String launcherLogPath() {
        try {
            return BackendConfig.defaults().dataDirectory()
                    .resolve("logs").resolve("latest.log").toString();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /**
     * 显示崩溃窗口。{@code runtime} 为 {@code true} 时是运行期异常，
     * 关窗后应用继续可用；为 {@code false} 时是启动期失败，只有退出一个出口。
     */
    private void presentCrashWindow(Throwable error, boolean runtime, Runnable onClose, Runnable onQuit) {
        String logPath = launcherLogPath();
        CrashWindow.Content content = new CrashWindow.Content(
                CrashText.tr("crash.window.title",
                        "CAML 遇到问题", "CAML ran into a problem"),
                runtime
                        ? CrashText.tr("crash.window.intro.runtime",
                        "启动器遇到未处理的错误。可以关闭此窗口继续使用，"
                                + "但相关操作可能没有完成。",
                        "The launcher hit an unhandled error. You can close this window and"
                                + " keep using it, but the related action may not have finished.")
                        : CrashText.tr("crash.window.intro.startup",
                        "启动器启动失败，无法继续运行。请查看下面的详细信息，"
                                + "或退出启动器后重试。",
                        "The launcher failed to start and cannot continue. Check the details"
                                + " below, or quit and try again."),
                FrontendCrash.describe(error),
                CrashText.tr("crash.window.detailsTitle", "错误详情", "Error details"),
                FrontendCrash.details(error),
                CrashText.tr("crash.window.copy", "复制详情", "Copy details"),
                runtime ? CrashText.tr("common.close", "关闭", "Close") : null,
                CrashText.tr("crash.window.quit", "退出启动器", "Quit launcher"),
                logPath == null
                        ? null
                        : CrashText.tr("crash.window.logPath", "日志文件：%s", "Log file: %s", logPath));

        CrashWindow window = CrashWindow.create(content,
                runtime && stage != null && stage.isShowing() ? stage : null,
                runtime, onClose, onQuit, this::copyToClipboard);
        window.show();
    }

    /** 启动失败窗口的三个阶段差异都在这里收口。 */
    private final class CrashPresenter implements FrontendCrash.Presenter {
        @Override
        public void showUnhandled(Throwable error) {
            if (stopping) {
                return;
            }
            // runLater 的异常本来就发生在 FX 线程；只有游离工作线程才需要切线程。
            if (Platform.isFxApplicationThread()) {
                showRuntimeCrash(error);
                return;
            }
            Platform.runLater(() -> {
                if (!stopping) {
                    showRuntimeCrash(error);
                }
            });
        }

        private void showRuntimeCrash(Throwable error) {
            presentCrashWindow(error, true, () -> {
            }, () -> {
            });
        }

        @Override
        public void showStartupFailure(Throwable error, boolean waitForClose) {
            // 启动失败时屏幕上只有这一个窗口：必须关掉隐式退出，
            // 否则关闭它会在 init() 还阻塞时拆掉工具包，等待方永远等不到释放。
            Platform.setImplicitExit(false);
            Runnable quit = Platform::exit;
            if (!waitForClose) {
                presentCrashWindow(error, false, quit, quit);
                return;
            }
            CountDownLatch closed = new CountDownLatch(1);
            Platform.runLater(() -> presentCrashWindow(error, false,
                    closed::countDown, closed::countDown));
            try {
                if (!closed.await(STARTUP_WINDOW_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    if (logger != null) {
                        logger.warn("启动失败窗口等待超时（{} 秒），直接退出",
                                STARTUP_WINDOW_TIMEOUT_SECONDS);
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
