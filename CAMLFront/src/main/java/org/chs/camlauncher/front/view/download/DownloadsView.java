package org.chs.camlauncher.front.view.download;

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
import org.chs.camlauncher.backend.metadata.model.VersionManifest;
import org.chs.camlauncher.backend.mod.model.ModContentType;
import org.chs.camlauncher.backend.mod.model.ModProjectSummary;
import org.chs.camlauncher.backend.runtime.model.JavaCompatibilityCheck;
import org.chs.camlauncher.front.UiScale;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.*;
import org.chs.camlauncher.front.view.content.ModDetailView;
import org.chs.camlauncher.front.view.content.ModDownloadLayout;
import org.chs.camlauncher.front.view.content.ModSearchView;
import org.chs.camlauncher.front.viewmodel.content.ContentDetailViewModel;
import org.chs.camlauncher.front.viewmodel.content.ContentSearchViewModel;
import org.chs.camlauncher.front.viewmodel.download.DownloadCategory;
import org.chs.camlauncher.front.viewmodel.download.DownloadRequest;
import org.chs.camlauncher.front.viewmodel.download.DownloadsViewModel;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.ui.control.*;

import java.util.EnumMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * 下载页：左侧版本类别导航和右侧版本列表/下载设置页。
 */
public final class DownloadsView extends HBox implements SidebarPage, PageLifecycle, BackNavigable {
    private final DownloadsViewModel viewModel;
    private final LaunchSettings launchSettings;
    private final Consumer<Node> showOverlay;
    private final Runnable hideOverlay;
    private final CamlSideNav sidebar;
    private final CamlSideNavItem releaseItem;
    private final CamlSideNavItem snapshotItem;
    private final CamlSideNavItem oldItem;
    private final CamlPageHost contentHost;
    private final Map<DownloadCategory, DownloadVersionsView> versionsViews =
            new EnumMap<>(DownloadCategory.class);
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
    private boolean disposed;

    public DownloadsView(DownloadsViewModel viewModel, LaunchSettings launchSettings,
                         Consumer<Node> showOverlay, Runnable hideOverlay) {
        this.viewModel = viewModel;
        this.launchSettings = launchSettings;
        viewModel.bindLaunchSettings(launchSettings);
        this.showOverlay = showOverlay;
        this.hideOverlay = hideOverlay;
        sidebar = new CamlSideNav();
        sidebar.getStyleClass().add("app-sidebar");
        sidebar.setMaxHeight(Double.MAX_VALUE);
        // 图示中侧边栏约占窗口宽度的 1/6；宽度按 UI 缩放因子钳制，几何来自 ModDownloadLayout。
        // 内边距和子项间距由 app.css 的 .app-sidebar（em）负责，跟随根字号缩放。
        ViewSupport.onLayoutMetricsChanged(this, this::updateSidebarWidth);

        releaseItem = new CamlSideNavItem(DownloadCategory.RELEASE.label());
        snapshotItem = new CamlSideNavItem(DownloadCategory.SNAPSHOT.label());
        oldItem = new CamlSideNavItem(DownloadCategory.OLD.label());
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
        DownloadCategory initialCategory = viewModel.category();
        sidebar.select(navItem(initialCategory));

        DownloadVersionsView initialView = versionsView(initialCategory);
        contentHost = new CamlPageHost(initialView);
        activeContentPage = initialView;
        initialView.onShow();
        contentHost.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        VBox.setVgrow(contentHost, Priority.ALWAYS);
        HBox.setHgrow(contentHost, Priority.ALWAYS);

        releaseItem.addEventHandler(ActionEvent.ACTION,
                event -> showVersions(DownloadCategory.RELEASE));
        snapshotItem.addEventHandler(ActionEvent.ACTION,
                event -> showVersions(DownloadCategory.SNAPSHOT));
        oldItem.addEventHandler(ActionEvent.ACTION,
                event -> showVersions(DownloadCategory.OLD));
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
            setContentPage(versionsView(currentCategory()));
        } else if (activeContentPage instanceof DownloadVersionSetupView setupPage) {
            setupPage.refreshLoaderVersions();
        }
    }

    private void showVersionSetupPage(VersionManifest.Version version) {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(() -> showVersions(currentCategory()));
        setContentPage(new DownloadVersionSetupView(
                version,
                viewModel,
                launchSettings,
                this::startDownload
        ));
    }

    private void showVersions(DownloadCategory category) {
        setDownloadNavigationVisible(true);
        showingVersionList = true;
        viewModel.showCategory(category);
        setBackAction(null);
        setContentPage(versionsView(category));
    }

    public DownloadCategory currentCategory() {
        return viewModel.category();
    }

    public void showCategory(DownloadCategory category) {
        DownloadCategory target = category == null ? DownloadCategory.RELEASE : category;
        viewModel.showCategory(target);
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
            modsView = new ModSearchView(
                    new ContentSearchViewModel(viewModel, ModContentType.MOD), this::showModDetail);
        }
        setContentPage(modsView);
    }

    private void showModpacks() {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(null);
        if (modpacksView == null) {
            modpacksView = new ModSearchView(
                    new ContentSearchViewModel(viewModel, ModContentType.MODPACK),
                    this::showModpackDetail);
        }
        setContentPage(modpacksView);
    }

    private void showShaders() {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(null);
        if (shadersView == null) {
            shadersView = new ModSearchView(
                    new ContentSearchViewModel(viewModel, ModContentType.SHADER),
                    this::showShaderDetail);
        }
        setContentPage(shadersView);
    }

    private void showResourcePacks() {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(null);
        if (resourcePacksView == null) {
            resourcePacksView = new ModSearchView(
                    new ContentSearchViewModel(viewModel, ModContentType.RESOURCE_PACK),
                    this::showResourcePackDetail);
        }
        setContentPage(resourcePacksView);
    }

    private void showMaps() {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(null);
        if (mapsView == null) {
            mapsView = new ModSearchView(
                    new ContentSearchViewModel(viewModel, ModContentType.WORLD), this::showMapDetail);
        }
        setContentPage(mapsView);
    }

    private void showModDetail(ModProjectSummary project) {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(this::showMods);
        setContentPage(new ModDetailView(
                new ContentDetailViewModel(viewModel, ModContentType.MOD, project)));
    }

    private void showModpackDetail(ModProjectSummary project) {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(this::showModpacks);
        setContentPage(new ModDetailView(
                new ContentDetailViewModel(viewModel, ModContentType.MODPACK, project)));
    }

    private void showShaderDetail(ModProjectSummary project) {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(this::showShaders);
        setContentPage(new ModDetailView(
                new ContentDetailViewModel(viewModel, ModContentType.SHADER, project)));
    }

    private void showResourcePackDetail(ModProjectSummary project) {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(this::showResourcePacks);
        setContentPage(new ModDetailView(
                new ContentDetailViewModel(viewModel, ModContentType.RESOURCE_PACK, project)));
    }

    private void showMapDetail(ModProjectSummary project) {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        setBackAction(this::showMaps);
        setContentPage(new ModDetailView(
                new ContentDetailViewModel(viewModel, ModContentType.WORLD, project)));
    }

    private void startDownload(DownloadRequest request) {
        viewModel.startVersionInstall(request,
                task -> showDownloadProgress(request, task),
                check -> {
                    if (!disposed) {
                        showInstallJavaWarning(check,
                                () -> viewModel.startVersionInstallNow(request,
                                        task -> showDownloadProgress(request, task)));
                    }
                },
                message -> {
                    if (!disposed) {
                        showInstallJavaFailure(message,
                                () -> viewModel.startVersionInstallNow(request,
                                        task -> showDownloadProgress(request, task)));
                    }
                });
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

    private void showDownloadProgress(DownloadRequest request, DownloadTask downloadTask) {
        if (disposed) {
            return;
        }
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
    }

    private void backFromProgress() {
        DownloadProgressView page = activeContentPage instanceof DownloadProgressView current
                ? current
                : null;
        showVersions(currentCategory());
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
        viewModel.cancelJavaCompatibilityCheck();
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

    private CamlSideNavItem navItem(DownloadCategory category) {
        return switch (category == null ? DownloadCategory.RELEASE : category) {
            case RELEASE -> releaseItem;
            case SNAPSHOT -> snapshotItem;
            case OLD -> oldItem;
        };
    }

    private DownloadVersionsView versionsView(DownloadCategory category) {
        return versionsViews.computeIfAbsent(category,
                key -> new DownloadVersionsView(viewModel, key, this::showVersionSetupPage));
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
