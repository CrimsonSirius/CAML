package org.chs.camlauncher.front.view.download;

import org.chs.camlauncher.front.view.common.BackNavigable;
import org.chs.camlauncher.front.view.common.PageLifecycle;
import org.chs.camlauncher.front.view.common.SidebarPage;
import org.chs.camlauncher.front.view.common.ViewSupport;
import org.chs.camlauncher.front.view.common.LaunchSettings;
import org.chs.camlauncher.front.view.content.ModSearchView;
import org.chs.camlauncher.front.view.content.ModDetailView;
import org.chs.camlauncher.front.view.content.ModDownloadLayout;

import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.metadata.model.VersionManifest;
import org.chs.camlauncher.backend.mod.model.ModContentType;
import org.chs.camlauncher.backend.mod.model.ModProjectSummary;
import org.chs.camlauncher.backend.runtime.JavaCompatibilityCheck;
import org.chs.camlauncher.front.UiScale;
import org.chs.camlauncher.front.controller.DownloadsController;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.task.DownloadTelemetry;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.ui.control.CamlPageHost;
import org.chs.camlauncher.ui.control.CamlButton;
import org.chs.camlauncher.ui.control.CamlSelectableText;
import org.chs.camlauncher.ui.control.CamlSideNav;
import org.chs.camlauncher.ui.control.CamlSideNavItem;

import java.util.EnumMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** 下载页：左侧版本类别导航和右侧版本列表/下载设置页。 */
public final class DownloadsView extends HBox implements SidebarPage, PageLifecycle, BackNavigable {
    private final DownloadsController controller;
    private final LaunchSettings launchSettings;
    private final Consumer<Node> showOverlay;
    private final Runnable hideOverlay;
    private final CamlSideNav sidebar;
    private final CamlSideNavItem releaseItem;
    private final CamlSideNavItem snapshotItem;
    private final CamlSideNavItem oldItem;
    private final CamlPageHost contentHost;
    private final Map<VersionCategory, DownloadVersionsView> versionsViews =
            new EnumMap<>(VersionCategory.class);
    private VersionCategory currentCategory = VersionCategory.RELEASE;
    private boolean showingVersionList = true;
    private PageLifecycle activeContentPage;
    private ModSearchView modpacksView;
    private ModSearchView modsView;
    private ModSearchView shadersView;
    private ModSearchView resourcePacksView;
    private ModSearchView mapsView;
    private Runnable backAction;
    private Runnable backStateListener = () -> {
    };
    private AsyncTaskHandle<JavaCompatibilityCheck> javaCheckTask;
    private boolean disposed;

    public DownloadsView(DownloadsController controller, LaunchSettings launchSettings,
                  Consumer<Node> showOverlay, Runnable hideOverlay) {
        this.controller = controller;
        this.launchSettings = launchSettings;
        this.showOverlay = showOverlay;
        this.hideOverlay = hideOverlay;
        sidebar = new CamlSideNav();
        sidebar.getStyleClass().add("app-sidebar");
        sidebar.setMaxHeight(Double.MAX_VALUE);
        // 图示中侧边栏约占窗口宽度的 1/6；宽度按 UI 缩放因子钳制，几何来自 ModDownloadLayout。
        // 内边距和子项间距由 app.css 的 .app-sidebar（em）负责，跟随根字号缩放。
        ViewSupport.onLayoutMetricsChanged(this, this::updateSidebarWidth);

        releaseItem = new CamlSideNavItem(VersionCategory.RELEASE.label());
        snapshotItem = new CamlSideNavItem(VersionCategory.SNAPSHOT.label());
        oldItem = new CamlSideNavItem(VersionCategory.OLD.label());
        CamlSideNavItem modpackItem = new CamlSideNavItem(UiText.tr("modpacks.nav"));
        CamlSideNavItem modItem = new CamlSideNavItem(UiText.tr("mods.nav"));
        CamlSideNavItem shaderItem = new CamlSideNavItem(UiText.tr("shaders.nav"));
        CamlSideNavItem resourcePackItem = new CamlSideNavItem(UiText.tr("resourcepacks.nav"));
        CamlSideNavItem mapItem = new CamlSideNavItem(UiText.tr("maps.nav"));
        sidebar.addSection(UiText.tr("downloads.section.instances"));
        sidebar.addItem(releaseItem);
        sidebar.addItem(snapshotItem);
        sidebar.addItem(oldItem);
        sidebar.addItem(modpackItem);
        sidebar.addSection(UiText.tr("downloads.section.content"));
        sidebar.addItem(modItem);
        sidebar.addItem(shaderItem);
        sidebar.addItem(resourcePackItem);
        sidebar.addItem(mapItem);
        sidebar.select(releaseItem);

        DownloadVersionsView initialView = versionsView(VersionCategory.RELEASE);
        contentHost = new CamlPageHost(initialView);
        activeContentPage = initialView;
        initialView.onShow();
        contentHost.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        VBox.setVgrow(contentHost, Priority.ALWAYS);
        HBox.setHgrow(contentHost, Priority.ALWAYS);

        releaseItem.addEventHandler(ActionEvent.ACTION,
                event -> showVersions(VersionCategory.RELEASE));
        snapshotItem.addEventHandler(ActionEvent.ACTION,
                event -> showVersions(VersionCategory.SNAPSHOT));
        oldItem.addEventHandler(ActionEvent.ACTION,
                event -> showVersions(VersionCategory.OLD));
        modpackItem.addEventHandler(ActionEvent.ACTION, event -> showModpacks());
        modItem.addEventHandler(ActionEvent.ACTION, event -> showMods());
        shaderItem.addEventHandler(ActionEvent.ACTION, event -> showShaders());
        resourcePackItem.addEventHandler(ActionEvent.ACTION, event -> showResourcePacks());
        mapItem.addEventHandler(ActionEvent.ACTION, event -> showMaps());

        getChildren().add(contentHost);
        getStyleClass().add("app-download-page");
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
    }

    @Override
    public Node sidebar() {
        return sidebar;
    }

    public void refreshVersions() {
        if (disposed) {
            return;
        }
        for (DownloadVersionsView view : versionsViews.values()) {
            view.onHide();
            view.dispose();
        }
        versionsViews.clear();
        if (showingVersionList) {
            setBackAction(null);
            setContentPage(versionsView(currentCategory));
        } else if (activeContentPage instanceof DownloadVersionSetupView setupPage) {
            setupPage.refreshLoaderVersions();
        }
    }

    private void showVersionSetupPage(VersionManifest.Version version) {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(() -> showVersions(currentCategory));
        setContentPage(new DownloadVersionSetupView(
                version,
                controller,
                launchSettings,
                this::startDownload
        ));
    }

    private void showVersions(VersionCategory category) {
        setDownloadNavigationVisible(true);
        showingVersionList = true;
        currentCategory = category;
        setBackAction(null);
        setContentPage(versionsView(category));
    }

    public VersionCategory currentCategory() {
        return currentCategory;
    }

    public void showCategory(VersionCategory category) {
        VersionCategory target = category == null ? VersionCategory.RELEASE : category;
        sidebar.select(switch (target) {
            case RELEASE -> releaseItem;
            case SNAPSHOT -> snapshotItem;
            case OLD -> oldItem;
        });
        showVersions(target);
    }

    private void showMods() {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(null);
        if (modsView == null) {
            modsView = new ModSearchView(controller, ModContentType.MOD, this::showModDetail);
        }
        setContentPage(modsView);
    }

    private void showModpacks() {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(null);
        if (modpacksView == null) {
            modpacksView = new ModSearchView(controller, ModContentType.MODPACK,
                    this::showModpackDetail);
        }
        setContentPage(modpacksView);
    }

    private void showShaders() {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(null);
        if (shadersView == null) {
            shadersView = new ModSearchView(controller, ModContentType.SHADER,
                    this::showShaderDetail);
        }
        setContentPage(shadersView);
    }

    private void showResourcePacks() {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(null);
        if (resourcePacksView == null) {
            resourcePacksView = new ModSearchView(controller, ModContentType.RESOURCE_PACK,
                    this::showResourcePackDetail);
        }
        setContentPage(resourcePacksView);
    }

    private void showMaps() {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(null);
        if (mapsView == null) {
            mapsView = new ModSearchView(controller, ModContentType.WORLD, this::showMapDetail);
        }
        setContentPage(mapsView);
    }

    private void showModDetail(ModProjectSummary project) {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(this::showMods);
        setContentPage(new ModDetailView(
                controller,
                launchSettings,
                ModContentType.MOD,
                project
        ));
    }

    private void showModpackDetail(ModProjectSummary project) {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(this::showModpacks);
        setContentPage(new ModDetailView(
                controller,
                launchSettings,
                ModContentType.MODPACK,
                project
        ));
    }

    private void showShaderDetail(ModProjectSummary project) {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(this::showShaders);
        setContentPage(new ModDetailView(
                controller,
                launchSettings,
                ModContentType.SHADER,
                project
        ));
    }

    private void showResourcePackDetail(ModProjectSummary project) {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(this::showResourcePacks);
        setContentPage(new ModDetailView(
                controller,
                launchSettings,
                ModContentType.RESOURCE_PACK,
                project
        ));
    }

    private void showMapDetail(ModProjectSummary project) {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(this::showMaps);
        setContentPage(new ModDetailView(
                controller,
                launchSettings,
                ModContentType.WORLD,
                project
        ));
    }

    private void startDownload(DownloadRequest request) {
        if (!needsJavaAdvice(request)) {
            startDownloadNow(request);
            return;
        }
        if (javaCheckTask != null && !javaCheckTask.isDone()) {
            return;
        }
        javaCheckTask = controller.inspectJavaForInstall(request.version().id(), true,
                check -> {
                    javaCheckTask = null;
                    if (check.compatible()) {
                        startDownloadNow(request);
                    } else {
                        showInstallJavaWarning(check, () -> startDownloadNow(request));
                    }
                },
                message -> {
                    javaCheckTask = null;
                    showInstallJavaFailure(message, () -> startDownloadNow(request));
                });
    }

    private static boolean needsJavaAdvice(DownloadRequest request) {
        return request.optiFine() != null
                || request.forge() != null
                || request.neoForge() != null;
    }

    private void showInstallJavaWarning(JavaCompatibilityCheck check, Runnable forceInstall) {
        String adviceText = check.advice().stream()
                .map(advice -> UiText.tr(advice.code(), advice.args().toArray()))
                .collect(Collectors.joining("\n"));
        showInstallJavaPrompt(
                UiText.tr("launch.warning.java.message",
                        check.requiredMajorVersion(), check.selectedMajorVersion()),
                adviceText,
                forceInstall);
    }

    private void showInstallJavaFailure(String message, Runnable forceInstall) {
        showInstallJavaPrompt(message, "", forceInstall);
    }

    private void showInstallJavaPrompt(String messageText, String adviceText,
                                       Runnable forceInstall) {
        Label title = new Label(UiText.tr("launch.warning.java.title"));
        title.getStyleClass().add("app-launch-warning-title");

        Label message = new Label(messageText);
        message.getStyleClass().addAll("caml-body-large", "caml-on-surface");
        message.setWrapText(true);

        VBox content = new VBox(title, message);
        content.getStyleClass().addAll("app-launch-warning-dialog", "app-overlay-blocking");
        if (!adviceText.isBlank()) {
            CamlSelectableText advice = new CamlSelectableText(adviceText);
            advice.setMaxWidth(Double.MAX_VALUE);
            advice.getStyleClass().add("app-launch-warning-commands");
            content.getChildren().add(advice);
        }

        CamlButton stop = CamlButton.outlined(UiText.tr("launch.warning.java.stop"));
        stop.setOnAction(event -> hideOverlay.run());
        CamlButton force = CamlButton.filled(UiText.tr("launch.warning.java.forceInstall"));
        force.setOnAction(event -> {
            hideOverlay.run();
            forceInstall.run();
        });
        HBox actions = new HBox(stop, force);
        actions.setAlignment(Pos.CENTER_RIGHT);
        actions.getStyleClass().add("app-launch-warning-actions");
        content.getChildren().add(actions);
        content.setMaxHeight(Region.USE_PREF_SIZE);
        showOverlay.accept(content);
        Platform.runLater(stop::requestFocus);
    }

    private void startDownloadNow(DownloadRequest request) {
        DownloadTelemetry telemetry = new DownloadTelemetry();
        DownloadCancellationToken token = new DownloadCancellationToken();
        DownloadTask downloadTask = new DownloadTask(
                "download.progress.title",
                new Object[]{request.instanceId()},
                request.instanceId(),
                telemetry,
                token
        );
        controller.registerDownloadTask(downloadTask);
        DownloadProgressView previousProgress =
                activeContentPage instanceof DownloadProgressView page ? page : null;
        DownloadProgressView page = new DownloadProgressView(
                request,
                downloadTask
        );
        setDownloadNavigationVisible(false);
        showingVersionList = false;
        setBackAction(this::backFromProgress);
        setContentPage(page);
        if (previousProgress != null && previousProgress != page) {
            previousProgress.dispose();
        }

        Runnable onSuccess = () -> {
            downloadTask.complete();
            launchSettings.setSelectedVersion(request.instanceId());
            page.refreshNow();
        };
        Consumer<String> onError = message -> {
            downloadTask.fail(message);
            page.refreshNow();
        };

        AsyncTaskHandle<?> task;
        if (request.optiFine() != null) {
            task = controller.downloadForgeOptiFineVersion(request.version().id(), request.instanceId(),
                    request.forge(), request.optiFine(), request.gameDirectory(),
                    telemetry, token, onSuccess, onError);
        } else if (request.forge() != null) {
            task = controller.downloadForgeVersion(request.version().id(), request.instanceId(),
                    request.forge(), request.gameDirectory(), telemetry, token, onSuccess, onError);
        } else if (request.fabricLoader() != null) {
            task = controller.downloadFabricVersion(request.version().id(), request.instanceId(),
                    request.fabricLoader().version(), request.fabricApi(), request.gameDirectory(),
                    telemetry, token, onSuccess, onError);
        } else if (request.quiltLoader() != null) {
            task = controller.downloadQuiltVersion(request.version().id(), request.instanceId(),
                    request.quiltLoader().version(), request.quiltApi(), request.gameDirectory(),
                    telemetry, token, onSuccess, onError);
        } else if (request.neoForge() != null) {
            task = controller.downloadNeoForgeVersion(request.version().id(), request.instanceId(),
                    request.neoForge(), request.gameDirectory(), telemetry, token, onSuccess, onError);
        } else {
            task = controller.downloadVersion(request.version().id(), request.instanceId(),
                    request.gameDirectory(), telemetry, token, onSuccess, onError);
        }
        downloadTask.attach(task::cancel);
    }

    private void backFromProgress() {
        DownloadProgressView page = activeContentPage instanceof DownloadProgressView current
                ? current
                : null;
        showVersions(currentCategory);
        if (page != null && page != activeContentPage) {
            page.dispose();
        }
    }

    private void setContentPage(Node next) {
        if (disposed) {
            return;
        }
        PageLifecycle previous = activeContentPage;
        if (previous != null) {
            previous.onHide();
        }
        contentHost.setPage(next);
        if (previous != null
                && !(previous instanceof DownloadVersionsView)
                && !(previous instanceof ModSearchView)
                && !(previous instanceof DownloadProgressView)) {
            previous.dispose();
        }
        activeContentPage = next instanceof PageLifecycle lifecycle ? lifecycle : null;
        if (activeContentPage != null) {
            activeContentPage.onShow();
        }
        backStateListener.run();
    }

    private void setBackAction(Runnable action) {
        backAction = action;
        backStateListener.run();
    }

    @Override
    public boolean canGoBack() {
        return backAction != null;
    }

    @Override
    public void goBack() {
        if (backAction != null) {
            backAction.run();
        }
    }

    @Override
    public void setBackStateListener(Runnable listener) {
        backStateListener = listener == null ? () -> {
        } : listener;
        backStateListener.run();
    }

    @Override
    public void onShow() {
        if (activeContentPage != null) {
            activeContentPage.onShow();
        }
    }

    @Override
    public void onHide() {
        if (activeContentPage != null) {
            activeContentPage.onHide();
        }
    }

    @Override
    public void dispose() {
        disposed = true;
        if (javaCheckTask != null) {
            javaCheckTask.cancel();
            javaCheckTask = null;
        }
        if (activeContentPage != null) {
            activeContentPage.onHide();
            activeContentPage.dispose();
            activeContentPage = null;
        }
        for (DownloadVersionsView view : versionsViews.values()) {
            view.dispose();
        }
        versionsViews.clear();
        if (modsView != null) {
            modsView.dispose();
            modsView = null;
        }
        if (modpacksView != null) {
            modpacksView.dispose();
            modpacksView = null;
        }
        if (shadersView != null) {
            shadersView.dispose();
            shadersView = null;
        }
        if (resourcePacksView != null) {
            resourcePacksView.dispose();
            resourcePacksView = null;
        }
        if (mapsView != null) {
            mapsView.dispose();
            mapsView = null;
        }
    }

    private void setDownloadNavigationVisible(boolean visible) {
        sidebar.setVisible(visible);
        sidebar.setManaged(visible);
    }

    private DownloadVersionsView versionsView(VersionCategory category) {
        return versionsViews.computeIfAbsent(category,
                key -> new DownloadVersionsView(controller, key, this::showVersionSetupPage));
    }

    private void updateSidebarWidth() {
        Scene scene = getScene();
        double width = scene == null ? getWidth() : scene.getWidth();
        double factor = ViewSupport.uiFactor(this);
        double sidebarWidth = width <= 0
                ? UiScale.size(ModDownloadLayout.SIDEBAR_MIN_WIDTH, factor)
                : ModDownloadLayout.sidebarWidth(width, factor);
        sidebar.setMinWidth(sidebarWidth);
        sidebar.setPrefWidth(sidebarWidth);
        sidebar.setMaxWidth(sidebarWidth);
    }
}
