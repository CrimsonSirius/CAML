package org.chs.camlauncher.front.view.settings;

import javafx.animation.FadeTransition;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import org.chs.camlauncher.backend.system.SystemMemoryInfo;
import org.chs.camlauncher.backend.theme.ThemeInfo;
import org.chs.camlauncher.front.UiScale;
import org.chs.camlauncher.front.controller.AccountController;
import org.chs.camlauncher.front.controller.SettingsController;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.*;
import org.chs.camlauncher.front.view.content.ModDownloadLayout;
import org.chs.camlauncher.language.contract.LanguageFallbackMode;
import org.chs.camlauncher.language.contract.LanguageSelectionMode;
import org.chs.camlauncher.ui.control.CamlIcon;
import org.chs.camlauncher.ui.control.CamlSideNav;
import org.chs.camlauncher.ui.control.CamlSideNavItem;
import org.chs.camlauncher.ui.theme.CamlMotion;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * 设置页：左侧子导航，右侧游戏/下载/账号/外观/启动器/关于内容。
 */
public final class SettingsView extends VBox implements SidebarPage, PageLifecycle {
    private final GameSettingsView gameSettings;
    private final JavaManagementView javaManagement;
    private final DownloadSettingsView downloadSettings;
    private final LauncherSettingsView launcherSettings;
    private final LauncherUpdateSettingsView launcherUpdateSettings;
    private final AccountSettingsView accountSettings;
    private final AboutSettingsView aboutSettings;
    private final SettingsController controller;
    private final CamlSideNav sideNav;
    private final CamlSideNavItem gameItem;
    private final CamlSideNavItem javaItem;
    private final CamlSideNavItem downloadItem;
    private final CamlSideNavItem launcherItem;
    private final CamlSideNavItem launcherUpdateItem;
    private final CamlSideNavItem accountItem;
    private final CamlSideNavItem aboutItem;
    private final ScrollPane contentScroll = new ScrollPane();
    private final Label saveErrorLabel = new Label();
    private final StackPane contentHost;
    private final Runnable hideOverlay;
    private Node currentContent;
    private Section currentSection = Section.GAME;
    private FadeTransition contentTransition;
    private boolean focusLanguageWhenContentReady;
    private boolean focusFallbackLanguageWhenContentReady;
    public SettingsView(LaunchSettings launchSettings, IntConsumer onMemoryChanged,
                        Consumer<Boolean> onVersionIsolationChanged,
                        SystemMemoryInfo systemMemory, SettingsController controller,
                        AccountController accountController,
                        LanguageSelectionMode initialLanguageMode, String initialLanguage,
                        LanguageFallbackMode initialFallbackMode, String initialFallbackLocale,
                        BiConsumer<LanguageSelectionMode, String> onLanguageChanged,
                        BiConsumer<LanguageFallbackMode, String> onLanguageFallbackChanged,
                        Consumer<Node> showOverlay, Runnable hideOverlay) {
        this.controller = controller;
        this.hideOverlay = hideOverlay;
        gameSettings = new GameSettingsView(
                launchSettings, onMemoryChanged, onVersionIsolationChanged, systemMemory, controller);
        controller.setOnSystemMemoryUpdated(gameSettings::updateSystemMemory);
        javaManagement = new JavaManagementView(
                controller, launchSettings, gameSettings.javaSettings()::setCandidates,
                controller.systemInfo().isLinux(), showOverlay, hideOverlay);
        downloadSettings = new DownloadSettingsView(
                controller.downloadConcurrency(),
                controller::saveDownloadConcurrencyAsync,
                controller.downloadSourceMode(),
                controller.customDownloadApi(),
                controller::saveDownloadSourceAsync,
                controller.archiveMaxEntries(),
                controller.archiveMaxEntryMiB(),
                controller.archiveMaxTotalMiB(),
                controller::saveArchiveExtractionLimitsAsync
        );
        accountSettings = new AccountSettingsView(accountController);
        launcherSettings = new LauncherSettingsView(
                initialLanguageMode, initialLanguage,
                initialFallbackMode, initialFallbackLocale,
                onLanguageChanged, onLanguageFallbackChanged);
        launcherUpdateSettings = new LauncherUpdateSettingsView(
                controller.updateCheckMode(),
                controller::saveUpdateCheckModeAsync,
                controller::openProjectWebsite,
                (onChecked, onError) -> controller.checkForUpdate(onChecked, onError),
                showOverlay,
                hideOverlay);
        aboutSettings = new AboutSettingsView(
                controller.backendStatus(), controller.systemInfo(), controller.deviceInfo(),
                controller.projectDependencies(),
                launchSettings.gameDirectoryProperty());

        sideNav = new CamlSideNav();
        sideNav.getStyleClass().add("app-settings-sidebar");
        sideNav.setMaxHeight(Double.MAX_VALUE);
        ViewSupport.onLayoutMetricsChanged(this, this::updateSidebarWidth);
        gameItem = new CamlSideNavItem(
                new CamlIcon(CamlIcon.Glyph.SETTINGS, 20),
                UiText.tr("settings.section.game"));
        javaItem = new CamlSideNavItem(
                new CamlIcon(CamlIcon.Glyph.JAVA, 20),
                UiText.tr("settings.section.java"));
        downloadItem = new CamlSideNavItem(
                new CamlIcon(CamlIcon.Glyph.DOWNLOAD, 20),
                UiText.tr("settings.section.download"));
        accountItem = new CamlSideNavItem(
                new CamlIcon(CamlIcon.Glyph.ACCOUNT, 20),
                UiText.tr("settings.section.account"));
        launcherItem = new CamlSideNavItem(
                new CamlIcon(CamlIcon.Glyph.APPEARANCE, 20),
                UiText.tr("settings.section.appearance"));
        launcherUpdateItem = new CamlSideNavItem(
                new CamlIcon(CamlIcon.Glyph.PLAY, 20),
                UiText.tr("settings.section.launcher"));
        aboutItem = new CamlSideNavItem(
                new CamlIcon(CamlIcon.Glyph.INFO, 20),
                UiText.tr("settings.section.about"));
        sideNav.addItem(gameItem);
        sideNav.addItem(javaItem);
        sideNav.addItem(downloadItem);
        sideNav.addItem(accountItem);
        sideNav.addItem(launcherItem);
        sideNav.addItem(launcherUpdateItem);
        sideNav.addItem(aboutItem);
        sideNav.select(gameItem);

        contentScroll.setFitToWidth(true);
        contentScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        contentScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        contentScroll.getStyleClass().add("app-settings-scroll");
        contentScroll.setContent(gameSettings);
        currentContent = gameSettings;

        saveErrorLabel.getStyleClass().addAll("caml-body-small", "app-settings-save-error");
        saveErrorLabel.setWrapText(true);
        saveErrorLabel.setMaxWidth(Double.MAX_VALUE);
        saveErrorLabel.setVisible(false);
        saveErrorLabel.setManaged(false);
        VBox contentColumn = new VBox(saveErrorLabel, contentScroll);
        contentColumn.getStyleClass().add("app-settings-content-column");
        VBox.setVgrow(contentScroll, Priority.ALWAYS);

        contentHost = new StackPane(contentColumn);
        contentHost.getStyleClass().add("app-settings-content-host");
        contentHost.setAlignment(Pos.TOP_LEFT);
        contentHost.setMaxHeight(Double.MAX_VALUE);
        // 内容列宽度跟随滚动视口并铺满可用宽度；各设置视图显式允许横向拉伸。
        contentScroll.viewportBoundsProperty().addListener((observable, oldValue, newValue) -> {
            double innerWidth = Math.max(0, newValue.getWidth());
            gameSettings.setPrefWidth(innerWidth);
            javaManagement.setPrefWidth(innerWidth);
            downloadSettings.setPrefWidth(innerWidth);
            accountSettings.setPrefWidth(innerWidth);
            launcherSettings.setPrefWidth(innerWidth);
            launcherUpdateSettings.setPrefWidth(innerWidth);
            aboutSettings.setPrefWidth(innerWidth);
        });
        sideNav.selectedItemProperty().addListener((observable, oldValue, selected) -> {
            if (selected == aboutItem) {
                currentSection = Section.ABOUT;
                showContent(aboutSettings);
            } else if (selected == javaItem) {
                currentSection = Section.JAVA;
                javaManagement.onShow();
                showContent(javaManagement);
            } else if (selected == launcherItem) {
                currentSection = Section.APPEARANCE;
                showContent(launcherSettings);
            } else if (selected == launcherUpdateItem) {
                currentSection = Section.LAUNCHER;
                showContent(launcherUpdateSettings);
            } else if (selected == downloadItem) {
                currentSection = Section.DOWNLOAD;
                showContent(downloadSettings);
            } else if (selected == accountItem) {
                currentSection = Section.ACCOUNT;
                showContent(accountSettings);
            } else {
                currentSection = Section.GAME;
                showContent(gameSettings);
            }
        });

        setAlignment(Pos.TOP_LEFT);
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        getStyleClass().add("app-settings-page");
        VBox.setVgrow(contentHost, Priority.ALWAYS);
        getChildren().add(contentHost);
        controller.setOnSaveFailed(this::showSaveError);
        controller.setOnSaveSucceeded(this::clearSaveError);
    }

    public void configureThemes(List<ThemeInfo> themes, ThemeInfo active, Consumer<ThemeInfo> onSelected) {
        launcherSettings.configureThemes(themes, active, onSelected);
    }

    public void flushPendingSettings() {
        gameSettings.flushPendingSave();
        downloadSettings.flushPendingSaves();
    }

    public void showSection(Section section) {
        Section target = section == null ? Section.GAME : section;
        sideNav.select(switch (target) {
            case GAME -> gameItem;
            case JAVA -> javaItem;
            case DOWNLOAD -> downloadItem;
            case ACCOUNT -> accountItem;
            case APPEARANCE -> launcherItem;
            case LAUNCHER -> launcherUpdateItem;
            case ABOUT -> aboutItem;
        });
    }

    public void checkForUpdatesOnStartup() {
        launcherUpdateSettings.checkForUpdatesOnStartup();
    }

    public void focusLanguageSetting(boolean fallbackChange) {
        focusFallbackLanguageWhenContentReady = fallbackChange;
        if (currentContent == launcherSettings) {
            Platform.runLater(this::requestLanguageFocus);
        } else {
            focusLanguageWhenContentReady = true;
        }
    }

    public Section currentSection() {
        return currentSection;
    }

    @Override
    public CamlSideNav sidebar() {
        return sideNav;
    }

    private void updateSidebarWidth() {
        Scene scene = getScene();
        double width = scene == null ? getWidth() : scene.getWidth();
        double factor = ViewSupport.uiFactor(this);
        double sidebarWidth = width <= 0
                ? UiScale.size(ModDownloadLayout.SIDEBAR_MIN_WIDTH, factor)
                : ModDownloadLayout.sidebarWidth(width, factor);
        sideNav.setMinWidth(sidebarWidth);
        sideNav.setPrefWidth(sidebarWidth);
        sideNav.setMaxWidth(sidebarWidth);
    }

    @Override
    public void onShow() {
        controller.startMemoryMonitor();
        if (currentContent == accountSettings) {
            accountSettings.reload();
        }
    }

    @Override
    public void onHide() {
        controller.stopMemoryMonitor();
    }

    @Override
    public void dispose() {
        controller.stopMemoryMonitor();
        if (contentTransition != null) {
            contentTransition.stop();
            contentTransition = null;
        }
        focusLanguageWhenContentReady = false;
        hideOverlay.run();
        javaManagement.dispose();
    }

    private void showContent(Node next) {
        if (currentContent == next) {
            return;
        }
        boolean focusBeforeOverlay = FocusSupport.containsFocus(currentContent, getScene());
        hideOverlay.run();
        final boolean focusInsideContent = focusBeforeOverlay
                || FocusSupport.containsFocus(currentContent, getScene());
        if (next != launcherSettings) {
            focusLanguageWhenContentReady = false;
        }
        if (CamlMotion.reduceMotion()) {
            setContent(next);
            if (focusInsideContent) {
                FocusSupport.focusFirst(next, contentHost);
            }
            return;
        }

        if (contentTransition != null) {
            contentTransition.stop();
        }
        contentScroll.setOpacity(1);
        FadeTransition fadeOut = new FadeTransition(Duration.millis(80), contentScroll);
        fadeOut.setToValue(0);
        fadeOut.setOnFinished(event -> {
            setContent(next);
            if (focusInsideContent) {
                FocusSupport.focusFirst(next, contentHost);
            }
            contentScroll.setOpacity(0);
            contentTransition = new FadeTransition(Duration.millis(180), contentScroll);
            contentTransition.setFromValue(0);
            contentTransition.setToValue(1);
            contentTransition.play();
        });
        contentTransition = fadeOut;
        fadeOut.play();
    }

    private void setContent(Node next) {
        currentContent = next;
        next.setOpacity(1);
        contentScroll.setContent(next);
        contentScroll.setVvalue(0);
        if (focusLanguageWhenContentReady) {
            focusLanguageWhenContentReady = false;
            if (next == launcherSettings) {
                Platform.runLater(this::requestLanguageFocus);
            }
        }
    }

    private void requestLanguageFocus() {
        launcherSettings.focusLanguageSetting(focusFallbackLanguageWhenContentReady);
    }

    private void showSaveError(String message) {
        saveErrorLabel.setText(message == null ? "" : message);
        saveErrorLabel.setVisible(true);
        saveErrorLabel.setManaged(true);
    }

    private void clearSaveError() {
        saveErrorLabel.setVisible(false);
        saveErrorLabel.setManaged(false);
    }

    public enum Section {
        GAME,
        JAVA,
        DOWNLOAD,
        ACCOUNT,
        APPEARANCE,
        LAUNCHER,
        ABOUT
    }
}
