package org.chs.camlauncher.front.view;

import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.effect.GaussianBlur;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import org.chs.camlauncher.backend.api.BackendStatus;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.backend.system.SystemMemoryInfo;
import org.chs.camlauncher.backend.theme.ThemeInfo;
import org.chs.camlauncher.front.UiScale;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.*;
import org.chs.camlauncher.front.view.download.DownloadsView;
import org.chs.camlauncher.front.view.home.HomeView;
import org.chs.camlauncher.front.view.instance.InstancesView;
import org.chs.camlauncher.front.view.settings.SettingsView;
import org.chs.camlauncher.front.view.tasks.TasksView;
import org.chs.camlauncher.front.viewmodel.AppPage;
import org.chs.camlauncher.front.viewmodel.HomeViewModel;
import org.chs.camlauncher.front.viewmodel.InstallerApprovalRequest;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.MainViewModel;
import org.chs.camlauncher.language.contract.LanguageFallbackMode;
import org.chs.camlauncher.language.contract.LanguageSelectionMode;
import org.chs.camlauncher.ui.control.*;
import org.chs.camlauncher.ui.theme.CamlMetrics;

import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 应用壳层：顶部导航、页面宿主和底栏。
 *
 * <p>具体页面拆分到 {@link HomeView}、{@link DownloadsView}、{@link TasksView}、
 * {@link InstancesView} 和 {@link SettingsView}。跨页面状态由 {@link MainViewModel} 持有，
 * 本类只负责页面生命周期、JavaFX 绑定和覆盖层渲染。</p>
 */
public final class MainView extends StackPane {
    private final BorderPane shell = new BorderPane();
    private final StackPane overlayLayer = new StackPane();
    private final Region overlayScrim = new Region();
    private final StackPane overlayContent = new StackPane();
    private final GaussianBlur overlayBlur = new GaussianBlur(12);
    private final Stage stage;
    private final MainViewModel viewModel;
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
    private ChangeListener<AppPage> activePageListener;
    private ChangeListener<HomeViewModel.GameExitNotice> gameExitListener;
    private ChangeListener<InstallerApprovalRequest> installerApprovalListener;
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
    private boolean installerOverlayVisible;
    private boolean gameExitOverlayVisible;
    private LanguageSelectionMode languageMode;
    private String language;
    private LanguageFallbackMode languageFallbackMode;
    private String languageFallbackLocale;
    private double appliedFontPx = -1;
    private boolean disposed;

    public MainView(Stage stage, MainViewModel viewModel,
                    SystemMemoryInfo systemMemory, List<GameLocation> initialGameLocations,
                    LanguageSelectionMode initialLanguageMode, String initialLanguage,
                    LanguageFallbackMode initialLanguageFallbackMode,
                    String initialLanguageFallbackLocale,
                    BiConsumer<LanguageSelectionMode, String> onLanguageChanged,
                    BiConsumer<LanguageFallbackMode, String> onLanguageFallbackChanged,
                    boolean extendedWindow) {
        this.stage = Objects.requireNonNull(stage, "stage");
        this.viewModel = Objects.requireNonNull(viewModel, "viewModel");
        this.launchSettings = viewModel.launchSettings();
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

        HomeViewModel homeViewModel = viewModel.homeViewModel();
        var downloadsViewModel = viewModel.downloadsViewModel();
        var settingsViewModel = viewModel.settingsViewModel();
        var accountViewModel = viewModel.accountViewModel();
        var instancesViewModel = viewModel.instancesViewModel();
        launchSettings.selectedVersionProperty().addListener((observable, oldValue, newValue) -> {
            settingsViewModel.saveLastInstanceAsync(newValue);
        });

        settingsView = new SettingsView(
                launchSettings,
                settingsViewModel::saveMaxMemoryMbAsync,
                settingsViewModel::saveVersionIsolationAsync,
                systemMemory,
                settingsViewModel,
                accountViewModel,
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
        homeView = new HomeView(homeViewModel, accountViewModel, launchSettings,
                this::showOverlay, this::hideOverlay);
        downloadsView = new DownloadsView(downloadsViewModel, launchSettings,
                this::showOverlay, this::hideOverlay);
        tasksView = new TasksView(downloadsViewModel);
        instancesView = new InstancesView(instancesViewModel, homeViewModel,
                accountViewModel, launchSettings, gameLocations,
                this::showOverlay, this::hideOverlay);
        settingsViewModel.setOnDownloadSourceSaved(downloadsView::refreshVersions);
        pageHost = new CamlPageHost(homeView);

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
        bindViewModelState();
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
        return new MainView(stage, viewModel, systemMemory,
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
        navigation.selectedItemProperty().addListener((observable, oldValue, selected) -> {
            AppPage page = appPageFor(selected);
            if (page != null && page != viewModel.activePageProperty().get()) {
                viewModel.showPage(page);
            }
        });
        return navigation;
    }

    private void bindViewModelState() {
        activePageListener = (observable, oldValue, page) -> showPage(nodeFor(page));
        gameExitListener = (observable, oldValue, notice) -> applyGameExitNotice(notice);
        installerApprovalListener = (observable, oldValue, request) ->
                applyInstallerApproval(request);
        viewModel.activePageProperty().addListener(activePageListener);
        viewModel.gameExitNoticeProperty().addListener(gameExitListener);
        viewModel.installerApprovalProperty().addListener(installerApprovalListener);
        showPage(nodeFor(viewModel.activePageProperty().get()));
        applyGameExitNotice(viewModel.gameExitNoticeProperty().get());
        applyInstallerApproval(viewModel.installerApprovalProperty().get());
    }

    private Node nodeFor(AppPage page) {
        return switch (page == null ? AppPage.HOME : page) {
            case HOME -> homeView;
            case DOWNLOADS -> downloadsView;
            case TASKS -> tasksView;
            case INSTANCES -> instancesView;
            case SETTINGS -> settingsView;
        };
    }

    private AppPage appPageFor(CamlTopNavItem selected) {
        if (selected == homeNavItem) {
            return AppPage.HOME;
        }
        if (selected == downloadsNavItem) {
            return AppPage.DOWNLOADS;
        }
        if (selected == tasksNavItem) {
            return AppPage.TASKS;
        }
        if (selected == instancesNavItem) {
            return AppPage.INSTANCES;
        }
        if (selected == settingsNavItem) {
            return AppPage.SETTINGS;
        }
        return null;
    }

    private void showPage(Node page) {
        CamlTopNavItem navItem = navItemFor(page);
        if (navItem != null && navigation.selectedItemProperty().get() != navItem) {
            navigation.select(navItem);
        }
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

    private CamlTopNavItem navItemFor(Node page) {
        if (page == homeView) {
            return homeNavItem;
        }
        if (page == downloadsView) {
            return downloadsNavItem;
        }
        if (page == tasksView) {
            return tasksNavItem;
        }
        if (page == instancesView) {
            return instancesNavItem;
        }
        if (page == settingsView) {
            return settingsNavItem;
        }
        return null;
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
        BackendStatus backendStatus = viewModel.status();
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
        viewModel.activePageProperty().removeListener(activePageListener);
        viewModel.gameExitNoticeProperty().removeListener(gameExitListener);
        viewModel.installerApprovalProperty().removeListener(installerApprovalListener);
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

    private void applyGameExitNotice(HomeViewModel.GameExitNotice notice) {
        if (disposed || notice == null) {
            if (!disposed && gameExitOverlayVisible) {
                gameExitOverlayVisible = false;
                hideOverlay();
            }
            return;
        }
        gameExitOverlayVisible = true;
        HomeViewModel homeController = viewModel.homeViewModel();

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
        close.setOnAction(event -> viewModel.dismissGameExit(notice.sessionId()));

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

    private void applyInstallerApproval(InstallerApprovalRequest request) {
        if (disposed) {
            return;
        }
        if (request == null) {
            if (installerOverlayVisible) {
                installerOverlayVisible = false;
                hideOverlay();
            }
            return;
        }
        installerOverlayVisible = true;

        Label title = new Label(UiText.tr("loader.installer.unverified.title"));
        title.getStyleClass().add("app-launch-warning-title");

        Label message = new Label(UiText.tr("loader.installer.unverified.message",
                request.installer().loaderName(), request.installer().installerUri()));
        message.getStyleClass().addAll("caml-body-large", "caml-on-surface");
        message.setWrapText(true);

        Label source = new Label(request.installer().installerUri().toString());
        source.getStyleClass().addAll("caml-body-small", "caml-on-surface-muted");
        source.setWrapText(true);

        CamlButton stop = CamlButton.outlined(
                UiText.tr("loader.installer.unverified.stop"));
        stop.setOnAction(event -> viewModel.completeInstallerApproval(request, false));
        CamlButton proceed = CamlButton.filled(
                UiText.tr("loader.installer.unverified.continue"));
        proceed.setOnAction(event -> viewModel.completeInstallerApproval(request, true));

        HBox actions = new HBox(stop, proceed);
        actions.setAlignment(Pos.CENTER_RIGHT);
        actions.getStyleClass().add("app-launch-warning-actions");

        VBox content = new VBox(title, message, source, actions);
        content.getStyleClass().addAll("app-launch-warning-dialog", "app-overlay-blocking");
        content.setMaxHeight(Region.USE_PREF_SIZE);
        showOverlay(content);
        Platform.runLater(stop::requestFocus);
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

}
