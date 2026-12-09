package org.chs.camlauncher.front.view;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.effect.GaussianBlur;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import org.chs.camlauncher.backend.api.BackendStatus;
import org.chs.camlauncher.backend.loader.UnverifiedInstaller;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.backend.system.SystemMemoryInfo;
import org.chs.camlauncher.backend.theme.ThemeInfo;
import org.chs.camlauncher.front.UiScale;
import org.chs.camlauncher.front.controller.DownloadsController;
import org.chs.camlauncher.front.controller.HomeController;
import org.chs.camlauncher.front.controller.MainController;
import org.chs.camlauncher.front.controller.SettingsController;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.*;
import org.chs.camlauncher.front.view.download.DownloadsView;
import org.chs.camlauncher.front.view.download.VersionCategory;
import org.chs.camlauncher.front.view.home.HomeView;
import org.chs.camlauncher.front.view.instance.InstancesView;
import org.chs.camlauncher.front.view.settings.SettingsView;
import org.chs.camlauncher.front.view.tasks.TasksView;
import org.chs.camlauncher.language.contract.LanguageFallbackMode;
import org.chs.camlauncher.language.contract.LanguageSelectionMode;
import org.chs.camlauncher.ui.control.*;
import org.chs.camlauncher.ui.theme.CamlMetrics;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 应用壳层：顶部导航、页面宿主和底栏。
 *
 * <p>具体页面拆分到 {@link HomeView}、{@link DownloadsView}、{@link TasksView}
 * 和 {@link SettingsView}；实例页当前为空白占位。本类不持有页面内部控件。</p>
 */
public final class MainView extends StackPane {
    private final BorderPane shell = new BorderPane();
    private final StackPane overlayLayer = new StackPane();
    private final Region overlayScrim = new Region();
    private final StackPane overlayContent = new StackPane();
    private final GaussianBlur overlayBlur = new GaussianBlur(12);
    private final Stage stage;
    private final MainController controller;
    private final LaunchSettings launchSettings;
    private final SystemMemoryInfo systemMemory;
    private final BiConsumer<LanguageSelectionMode, String> onLanguageChanged;
    private final BiConsumer<LanguageFallbackMode, String> onLanguageFallbackChanged;
    private final HomeView homeView;
    private final DownloadsView downloadsView;
    private final TasksView tasksView;
    private final InstancesView instancesView;
    private final SettingsView settingsView;
    private final CamlPageHost pageHost;
    private final boolean extendedWindow;
    private final List<GameLocation> gameLocations;
    private Node overlayFocusOwner;
    private CompletableFuture<Boolean> pendingInstallerApproval;
    private CamlTopNav navigation;
    private CamlTopNavItem homeNavItem;
    private CamlTopNavItem downloadsNavItem;
    private CamlTopNavItem tasksNavItem;
    private CamlTopNavItem instancesNavItem;
    private CamlTopNavItem settingsNavItem;
    private Region windowHeader;
    private CamlButton backButton;
    private BackNavigable activeBackPage;
    private PageLifecycle activePage;
    private HomeController.GameExitNotice gameExitNotice;
    private LanguageSelectionMode languageMode;
    private String language;
    private LanguageFallbackMode languageFallbackMode;
    private String languageFallbackLocale;
    private double appliedFontPx = -1;
    private boolean disposed;

    public MainView(Stage stage, MainController controller, int initialMaxMemoryMb,
                    SystemMemoryInfo systemMemory, Path initialGameDirectory,
                    List<GameLocation> initialGameLocations,
                    boolean fullVersionIsolation, String initialSelectedInstance,
                    JavaSelectionMode initialJavaSelectionMode, Path initialJavaPath,
                    boolean initialAutoGameLanguage, String initialJvmArguments,
                    LanguageSelectionMode initialLanguageMode, String initialLanguage,
                    LanguageFallbackMode initialLanguageFallbackMode,
                    String initialLanguageFallbackLocale,
                    BiConsumer<LanguageSelectionMode, String> onLanguageChanged,
                    BiConsumer<LanguageFallbackMode, String> onLanguageFallbackChanged,
                    boolean extendedWindow) {
        this(stage, controller, new LaunchSettings(
                        initialMaxMemoryMb,
                        initialGameDirectory,
                        fullVersionIsolation,
                        initialSelectedInstance,
                        initialJavaSelectionMode,
                        initialJavaPath,
                        initialAutoGameLanguage,
                        initialJvmArguments
                ), systemMemory, initialGameLocations, initialLanguageMode, initialLanguage,
                initialLanguageFallbackMode, initialLanguageFallbackLocale,
                onLanguageChanged, onLanguageFallbackChanged, extendedWindow);
    }

    private MainView(Stage stage, MainController controller, LaunchSettings launchSettings,
                     SystemMemoryInfo systemMemory, List<GameLocation> initialGameLocations,
                     LanguageSelectionMode initialLanguageMode,
                     String initialLanguage,
                     LanguageFallbackMode initialLanguageFallbackMode,
                     String initialLanguageFallbackLocale,
                     BiConsumer<LanguageSelectionMode, String> onLanguageChanged,
                     BiConsumer<LanguageFallbackMode, String> onLanguageFallbackChanged,
                     boolean extendedWindow) {
        this.stage = Objects.requireNonNull(stage, "stage");
        this.controller = Objects.requireNonNull(controller, "controller");
        this.launchSettings = Objects.requireNonNull(launchSettings, "launchSettings");
        this.systemMemory = Objects.requireNonNull(systemMemory, "systemMemory");
        this.gameLocations = initialGameLocations == null
                ? List.of()
                : List.copyOf(initialGameLocations);
        this.onLanguageChanged = Objects.requireNonNull(onLanguageChanged, "onLanguageChanged");
        this.onLanguageFallbackChanged = Objects.requireNonNull(
                onLanguageFallbackChanged, "onLanguageFallbackChanged");
        this.languageMode = initialLanguageMode == null
                ? LanguageSelectionMode.AUTO
                : initialLanguageMode;
        this.language = initialLanguage == null ? UiText.DEFAULT_LOCALE : initialLanguage;
        this.languageFallbackMode = initialLanguageFallbackMode == null
                ? LanguageFallbackMode.KEY
                : initialLanguageFallbackMode;
        this.languageFallbackLocale = initialLanguageFallbackLocale == null
                ? UiText.DEFAULT_LOCALE
                : initialLanguageFallbackLocale;
        this.extendedWindow = extendedWindow;
        getStyleClass().add("app-root");

        HomeController homeController = controller.homeController();
        DownloadsController downloadsController = controller.downloadsController();
        SettingsController settingsController = controller.settingsController();
        launchSettings.selectedVersionProperty().addListener((observable, oldValue, newValue) -> {
            settingsController.saveLastInstanceAsync(newValue);
        });

        settingsView = new SettingsView(
                launchSettings,
                settingsController::saveMaxMemoryMbAsync,
                settingsController::saveVersionIsolationAsync,
                systemMemory,
                settingsController,
                controller.accountController(),
                languageMode,
                language,
                languageFallbackMode,
                languageFallbackLocale,
                (mode, locale) -> {
                    this.languageMode = mode;
                    this.language = locale == null ? UiText.DEFAULT_LOCALE : locale;
                    this.onLanguageChanged.accept(mode, this.language);
                },
                (mode, locale) -> {
                    this.languageFallbackMode = mode;
                    this.languageFallbackLocale = locale == null
                            ? UiText.DEFAULT_LOCALE
                            : locale;
                    this.onLanguageFallbackChanged.accept(mode, this.languageFallbackLocale);
                },
                this::showOverlay,
                this::hideOverlay
        );
        homeView = new HomeView(homeController, controller.accountController(), launchSettings,
                this::showOverlay, this::hideOverlay);
        downloadsView = new DownloadsView(downloadsController, launchSettings,
                this::showOverlay, this::hideOverlay);
        downloadsController.setInstallerApproval(this::requestInstallerApproval);
        tasksView = new TasksView(downloadsController);
        instancesView = new InstancesView(settingsController, controller.homeController(),
                controller.accountController(), launchSettings, gameLocations,
                this::showOverlay, this::hideOverlay);
        settingsController.setOnDownloadSourceSaved(downloadsView::refreshVersions);
        pageHost = new CamlPageHost(homeView);
        activePage = homeView;
        homeView.onShow();

        shell.setTop(buildTopBar());
        bindBackNavigation(homeView);
        shell.setCenter(pageHost);
        shell.setBottom(buildFooter());
        overlayScrim.getStyleClass().add("app-overlay-scrim");
        overlayScrim.setPickOnBounds(true);
        overlayScrim.setOnMouseClicked(event -> {
            if (!hasBlockingOverlay()) {
                hideOverlay();
            }
        });
        overlayContent.getStyleClass().add("app-overlay-content");
        overlayLayer.getStyleClass().add("app-overlay");
        overlayLayer.getChildren().addAll(overlayScrim, overlayContent);
        overlayLayer.setVisible(false);
        overlayLayer.setManaged(false);
        getChildren().addAll(shell, overlayLayer);
        homeController.setOnGameExited(this::showGameExitOverlay);

        // 根节点字号决定整个界面的缩放：CSS 中的 em 全部按根字号换算，
        // 需要代码计算的几何（模组页、工作区分栏）读取同一个 UiScale 因子。
        ViewSupport.onLayoutMetricsChanged(this, this::updateUiScale);
    }

    static boolean blocksOverlayDismissal(Node node) {
        return node.getStyleClass().contains("app-overlay-blocking");
    }

    /**
     * 使用当前共享状态重建视图，用于语言切换后立即刷新全部文案。
     */
    public MainView recreate(List<GameLocation> currentGameLocations) {
        return new MainView(stage, controller, launchSettings.copy(), systemMemory,
                currentGameLocations,
                languageMode, language, languageFallbackMode, languageFallbackLocale,
                onLanguageChanged, onLanguageFallbackChanged, extendedWindow);
    }

    public List<GameLocation> localGameLocations() {
        return instancesView.gameLocations();
    }

    @SuppressWarnings("deprecation")
    private Region buildTopBar() {
        backButton = CamlButton.text("");
        backButton.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        backButton.setGraphic(new CamlIcon(CamlIcon.Glyph.BACK, 22));
        backButton.getStyleClass().add("app-top-back-button");
        backButton.setAccessibleText(UiText.tr("common.back"));
        backButton.setTooltip(new Tooltip(UiText.tr("common.back")));
        backButton.setDisable(true);
        backButton.setOnAction(event -> navigateBack());

        CamlTopBar bar = new CamlTopBar(backButton);
        bar.getStyleClass().add("app-top-bar");
        bar.addNavigation(buildTopNavigation());
        if (!extendedWindow) {
            return bar;
        }

        HeaderBar header = new HeaderBar();
        header.getStyleClass().add("app-window-header");
        header.setCenter(bar);
        HeaderBar.setAlignment(bar, Pos.CENTER_LEFT);
        HeaderBar.setDragType(bar, HeaderDragType.DRAGGABLE_SUBTREE);
        HeaderBar.setDragType(navigation, HeaderDragType.NONE);
        header.setTrailing(new CamlWindowControls(
                stage,
                UiText.tr("window.minimize"),
                UiText.tr("window.maximize"),
                UiText.tr("window.restore"),
                UiText.tr("window.close")
        ));
        windowHeader = header;
        return header;
    }

    private CamlTopNav buildTopNavigation() {
        navigation = new CamlTopNav();
        navigation.getStyleClass().add("app-top-nav");
        homeNavItem = navigation.addItem(
                new CamlIcon(CamlIcon.Glyph.HOME), UiText.tr("nav.home"));
        downloadsNavItem = navigation.addItem(
                new CamlIcon(CamlIcon.Glyph.DOWNLOAD), UiText.tr("nav.downloads"));
        tasksNavItem = navigation.addItem(
                new CamlIcon(CamlIcon.Glyph.TASKS), UiText.tr("nav.tasks"));
        instancesNavItem = navigation.addItem(
                new CamlIcon(CamlIcon.Glyph.GRID), UiText.tr("nav.instances"));
        settingsNavItem = navigation.addItem(
                new CamlIcon(CamlIcon.Glyph.SETTINGS), UiText.tr("nav.settings"));
        navigation.select(homeNavItem);
        navigation.selectedItemProperty().addListener((observable, oldValue, selected) -> {
            if (selected == homeNavItem) {
                showPage(homeView);
            } else if (selected == downloadsNavItem) {
                showPage(downloadsView);
            } else if (selected == tasksNavItem) {
                showPage(tasksView);
            } else if (selected == instancesNavItem) {
                showPage(instancesView);
            } else if (selected == settingsNavItem) {
                showPage(settingsView);
            }
        });
        return navigation;
    }

    private void showPage(Node page) {
        if (activePage != null) {
            activePage.onHide();
        }
        Node sidebar = page instanceof SidebarPage sidebarPage ? sidebarPage.sidebar() : null;
        pageHost.setPage(page, sidebar);
        activePage = page instanceof PageLifecycle lifecycle ? lifecycle : null;
        if (activePage != null) {
            activePage.onShow();
        }
        bindBackNavigation(page);
    }

    private void bindBackNavigation(Node page) {
        if (activeBackPage != null) {
            activeBackPage.setBackStateListener(null);
        }
        activeBackPage = page instanceof BackNavigable back ? back : null;
        if (activeBackPage != null) {
            activeBackPage.setBackStateListener(this::updateBackButtonState);
        }
        updateBackButtonState();
    }

    private void updateBackButtonState() {
        if (backButton != null) {
            backButton.setDisable(activeBackPage == null || !activeBackPage.canGoBack());
        }
    }

    private void navigateBack() {
        if (activeBackPage != null && activeBackPage.canGoBack()) {
            activeBackPage.goBack();
        }
    }

    private Label buildFooter() {
        BackendStatus backendStatus = controller.status();
        Label footer = new Label(UiText.tr("footer.status",
                backendStatus.version(),
                backendStatus.ready()
                        ? UiText.tr("footer.backend.ready")
                        : UiText.tr("footer.backend.notReady"),
                backendStatus.dataDirectory()));
        footer.getStyleClass().addAll("caml-body-small", "app-footer-bar");
        footer.setWrapText(true);
        footer.setMaxWidth(Double.MAX_VALUE);
        return footer;
    }

    /**
     * 填充设置页的主题选择器；应用入口负责实际加载 CSS 并持久化。
     */
    public void configureThemes(List<ThemeInfo> themes, ThemeInfo active, Consumer<ThemeInfo> onSelected) {
        settingsView.configureThemes(themes, active, onSelected);
    }

    /**
     * 提交所有仍处于防抖窗口内的设置修改。
     */
    public void flushPendingSettings() {
        settingsView.flushPendingSettings();
    }

    public State snapshotState() {
        CamlTopNavItem selected = navigation.selectedItemProperty().get();
        Page page = selected == downloadsNavItem
                ? Page.DOWNLOADS
                : selected == tasksNavItem ? Page.TASKS
                : selected == instancesNavItem ? Page.INSTANCES
                : selected == settingsNavItem ? Page.SETTINGS : Page.HOME;
        return new State(page, settingsView.currentSection(), downloadsView.currentCategory(),
                tasksView.currentTask(), gameExitNotice);
    }

    public void restoreState(State state) {
        State target = state == null
                ? new State(Page.HOME, SettingsView.Section.GAME, VersionCategory.RELEASE,
                        null, null)
                : state;
        navigation.select(switch (target.page) {
            case HOME -> homeNavItem;
            case DOWNLOADS -> downloadsNavItem;
            case TASKS -> tasksNavItem;
            case INSTANCES -> instancesNavItem;
            case SETTINGS -> settingsNavItem;
        });
        settingsView.showSection(target.settingsSection);
        downloadsView.showCategory(target.downloadCategory);
        if (target.task != null) {
            tasksView.showTask(target.task);
        } else {
            tasksView.showList();
        }
        if (target.gameExitNotice != null) {
            showGameExitOverlay(target.gameExitNotice);
        }
    }

    /**
     * 扩展窗口模式下返回承载系统按钮和 CAML 顶栏的 HeaderBar。
     */
    public Region windowHeader() {
        return windowHeader;
    }

    /**
     * 语言重建后把焦点交回设置页，避免焦点落回顶栏第一个导航胶囊。
     */
    public void focusAfterRebuild(boolean fallbackChange) {
        if (activePage == settingsView) {
            settingsView.focusLanguageSetting(fallbackChange);
        }
    }

    public void checkForUpdatesOnStartup() {
        settingsView.checkForUpdatesOnStartup();
    }

    public void dispose() {
        disposed = true;
        cancelInstallerApproval();
        if (activeBackPage != null) {
            activeBackPage.setBackStateListener(null);
            activeBackPage = null;
        }
        if (activePage != null) {
            activePage.onHide();
            activePage = null;
        }
        homeView.dispose();
        downloadsView.dispose();
        tasksView.dispose();
        instancesView.dispose();
        settingsView.dispose();
    }

    private void showOverlay(Node content) {
        if (!overlayLayer.isVisible() && getScene() != null) {
            overlayFocusOwner = getScene().getFocusOwner();
        }
        overlayContent.getChildren().setAll(content);
        shell.setEffect(overlayBlur);
        overlayLayer.setVisible(true);
        overlayLayer.setManaged(true);
    }

    void showGameExitOverlay(HomeController.GameExitNotice notice) {
        if (disposed) {
            return;
        }
        gameExitNotice = notice;
        HomeController homeController = controller.homeController();

        Label title = new Label(UiText.tr("crash.exit.title"));
        title.getStyleClass().add("app-launch-warning-title");

        Label instance = new Label(UiText.tr("crash.exit.instance", notice.instanceId())
                + " · " + notice.sessionId());
        instance.getStyleClass().addAll("caml-body-small", "caml-on-surface-muted");

        Label message = new Label(notice.message());
        message.getStyleClass().addAll("caml-body-large", "caml-on-surface");
        message.setWrapText(true);

        Label analysisTitle = new Label(UiText.tr("crash.exit.analysisTitle"));
        analysisTitle.getStyleClass().add("caml-title-small");

        String findingsText = notice.exit().crashAnalysis().findings().stream()
                .map(finding -> UiText.tr(finding.code(), finding.args().toArray()))
                .collect(java.util.stream.Collectors.joining("\n"));
        Label findings = new Label(findingsText.isBlank()
                ? UiText.tr("crash.exit.noFindings")
                : findingsText);
        findings.getStyleClass().addAll("caml-body-medium", "caml-on-surface");
        findings.setWrapText(true);

        Label status = new Label();
        status.getStyleClass().addAll("caml-body-small", "field-hint-error");
        status.setWrapText(true);

        CamlButton openGameLogs = CamlButton.filled(UiText.tr("crash.exit.openLogs"));
        openGameLogs.setOnAction(event -> {
            openGameLogs.setDisable(true);
            status.setText("");
            homeController.openGameDataLogsFolder(
                    notice.gameDataDirectory(),
                    () -> openGameLogs.setDisable(false), failure -> {
                        openGameLogs.setDisable(false);
                        status.setText(UiText.tr("crash.exit.openLogsFailed", failure));
                    });
        });

        CamlButton openCrashReports = CamlButton.outlined(
                UiText.tr("crash.exit.openCrashReports"));
        openCrashReports.setOnAction(event -> {
            openCrashReports.setDisable(true);
            status.setText("");
            homeController.openGameDataCrashReportsFolder(
                    notice.gameDataDirectory(),
                    () -> openCrashReports.setDisable(false), failure -> {
                        openCrashReports.setDisable(false);
                        status.setText(UiText.tr(
                                "crash.exit.openCrashReportsFailed", failure));
                    });
        });

        CamlButton openLauncherLog = CamlButton.outlined(
                UiText.tr("crash.exit.openLauncherLog"));
        openLauncherLog.setOnAction(event -> {
            openLauncherLog.setDisable(true);
            status.setText("");
            homeController.openLauncherLog(() -> openLauncherLog.setDisable(false), failure -> {
                openLauncherLog.setDisable(false);
                status.setText(UiText.tr("crash.exit.openLauncherLogFailed", failure));
            });
        });

        CamlButton close = CamlButton.outlined(UiText.tr("common.close"));
        close.setOnAction(event -> {
            gameExitNotice = null;
            homeController.dismissGameExit(notice.sessionId());
            hideOverlay();
        });

        FlowPane actions = new FlowPane();
        actions.setHgap(8);
        actions.setVgap(8);
        actions.setAlignment(Pos.CENTER_RIGHT);
        actions.getStyleClass().add("app-launch-warning-actions");
        actions.getChildren().addAll(openGameLogs, openCrashReports, openLauncherLog, close);

        VBox dialog = new VBox(title, instance, message, analysisTitle, findings, status, actions);
        dialog.getStyleClass().addAll("app-launch-warning-dialog", "app-overlay-blocking");
        dialog.setMaxHeight(Region.USE_PREF_SIZE);
        showOverlay(dialog);
        Platform.runLater(close::requestFocus);
    }

    private CompletableFuture<Boolean> requestInstallerApproval(UnverifiedInstaller installer) {
        CompletableFuture<Boolean> decision = new CompletableFuture<>();
        Platform.runLater(() -> {
            if (disposed) {
                decision.complete(false);
                return;
            }
            showInstallerApprovalDialog(installer, decision);
        });
        return decision;
    }

    private void showInstallerApprovalDialog(UnverifiedInstaller installer,
                                             CompletableFuture<Boolean> decision) {
        synchronized (this) {
            if (pendingInstallerApproval != null && !pendingInstallerApproval.isDone()) {
                pendingInstallerApproval.complete(false);
            }
            pendingInstallerApproval = decision;
        }

        Label title = new Label(UiText.tr("loader.installer.unverified.title"));
        title.getStyleClass().add("app-launch-warning-title");

        Label message = new Label(UiText.tr("loader.installer.unverified.message",
                installer.loaderName(), installer.installerUri()));
        message.getStyleClass().addAll("caml-body-large", "caml-on-surface");
        message.setWrapText(true);

        Label source = new Label(installer.installerUri().toString());
        source.getStyleClass().addAll("caml-body-small", "caml-on-surface-muted");
        source.setWrapText(true);

        CamlButton stop = CamlButton.outlined(
                UiText.tr("loader.installer.unverified.stop"));
        stop.setOnAction(event -> finishInstallerApproval(decision, false));
        CamlButton proceed = CamlButton.filled(
                UiText.tr("loader.installer.unverified.continue"));
        proceed.setOnAction(event -> finishInstallerApproval(decision, true));

        HBox actions = new HBox(stop, proceed);
        actions.setAlignment(Pos.CENTER_RIGHT);
        actions.getStyleClass().add("app-launch-warning-actions");

        VBox content = new VBox(title, message, source, actions);
        content.getStyleClass().addAll("app-launch-warning-dialog", "app-overlay-blocking");
        content.setMaxHeight(Region.USE_PREF_SIZE);
        showOverlay(content);
        Platform.runLater(stop::requestFocus);
    }

    private void finishInstallerApproval(CompletableFuture<Boolean> decision, boolean approved) {
        synchronized (this) {
            if (pendingInstallerApproval != decision) {
                return;
            }
            pendingInstallerApproval = null;
        }
        hideOverlay();
        decision.complete(approved);
    }

    private void cancelInstallerApproval() {
        CompletableFuture<Boolean> decision;
        synchronized (this) {
            decision = pendingInstallerApproval;
            pendingInstallerApproval = null;
        }
        if (decision != null) {
            decision.complete(false);
        }
    }

    private void hideOverlay() {
        boolean wasVisible = overlayLayer.isVisible();
        Node restoreFocus = overlayFocusOwner;
        overlayFocusOwner = null;
        overlayLayer.setVisible(false);
        overlayLayer.setManaged(false);
        shell.setEffect(null);
        overlayContent.getChildren().clear();
        if (wasVisible) {
            FocusSupport.restoreFocus(restoreFocus, pageHost);
        }
    }

    private boolean hasBlockingOverlay() {
        return overlayContent.getChildren().stream()
                .anyMatch(MainView::blocksOverlayDismissal);
    }

    /**
     * 按窗口尺寸更新根字号。
     *
     * <p>只在字号真正变化时写入内联样式，避免每次窗口拖动都触发整棵场景的 CSS 重算。</p>
     */
    private void updateUiScale() {
        double width = getWidth();
        double height = getHeight();
        if (width <= 0 || height <= 0) {
            return;
        }
        double fontPx = UiScale.baseFontPx(UiScale.factor(width, height));
        if (fontPx == appliedFontPx) {
            return;
        }
        appliedFontPx = fontPx;
        CamlMetrics.setScale(fontPx / UiScale.BASE_FONT_PX);
        setStyle("-fx-font-size: " + (int) fontPx + "px;");
    }

    private enum Page {
        HOME,
        DOWNLOADS,
        TASKS,
        INSTANCES,
        SETTINGS
    }

    public static final class State {
        private final Page page;
        private final SettingsView.Section settingsSection;
        private final VersionCategory downloadCategory;
        private final DownloadTask task;
        private final HomeController.GameExitNotice gameExitNotice;

        private State(Page page, SettingsView.Section settingsSection,
                      VersionCategory downloadCategory, DownloadTask task,
                      HomeController.GameExitNotice gameExitNotice) {
            this.page = page;
            this.settingsSection = settingsSection;
            this.downloadCategory = downloadCategory;
            this.task = task;
            this.gameExitNotice = gameExitNotice;
        }
    }

}
