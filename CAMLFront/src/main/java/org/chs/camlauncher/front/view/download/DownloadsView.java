package org.chs.camlauncher.front.view.download;

import javafx.event.ActionEvent;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.metadata.model.VersionManifest;
import org.chs.camlauncher.backend.mod.model.ModContentType;
import org.chs.camlauncher.backend.mod.model.ModProjectSummary;
import org.chs.camlauncher.backend.runtime.model.JavaCompatibilityCheck;
import org.chs.camlauncher.front.UiScale;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.text.ErrorText;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.*;
import org.chs.camlauncher.front.view.common.JavaWarningContent;
import org.chs.camlauncher.front.view.content.ModDetailView;
import org.chs.camlauncher.front.view.content.ModDownloadLayout;
import org.chs.camlauncher.front.view.content.ModSearchView;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.content.ContentDetailViewModel;
import org.chs.camlauncher.front.viewmodel.content.ContentSearchViewModel;
import org.chs.camlauncher.front.viewmodel.download.DownloadCategory;
import org.chs.camlauncher.front.viewmodel.download.DownloadsViewModel;
import org.chs.camlauncher.ui.control.*;

import java.util.EnumMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 下载页：左侧版本类别导航和右侧版本列表/下载设置页。
 */
public final class DownloadsView extends HBox implements SidebarPage, PageLifecycle, BackNavigable {
    private static final Logger LOGGER = LogManager.getLogger(DownloadsView.class);

    private final DownloadsViewModel viewModel;
    private final LaunchSettings launchSettings;
    private final OverlayService overlays;
    private final CamlSideNav sidebar;
    private final ViewScope scope = new ViewScope();
    private final CamlSideNavItem releaseItem;
    private final CamlSideNavItem snapshotItem;
    private final CamlSideNavItem oldItem;
    private final CamlPageHost contentHost;
    private final Map<DownloadCategory, DownloadVersionsView> versionsViews =
            new EnumMap<>(DownloadCategory.class);
    private boolean showingVersionList = true;
    private final PageNavigator<Node> contentNavigator;
    private ModSearchView modpacksView;
    private ModSearchView modsView;
    private ModSearchView shadersView;
    private ModSearchView resourcePacksView;
    private ModSearchView mapsView;
    private final BackNavigationSupport backNavigation = new BackNavigationSupport();
    private boolean disposed;
    private PendingInstallConfirmation checkingConfirmation;
    private PendingInstallConfirmation warningConfirmation;

    public DownloadsView(DownloadsViewModel viewModel, LaunchSettings launchSettings,
                         OverlayService overlays) {
        this.viewModel = viewModel;
        this.launchSettings = launchSettings;
        viewModel.bindLaunchSettings(launchSettings);
        this.overlays = overlays;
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
        contentNavigator = new PageNavigator<>(contentHost::setPage);
        contentNavigator.show(initialView, PageNavigator.Retention.CACHE);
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
            contentNavigator.forget(view);
        }
        versionsViews.clear();
        if (showingVersionList) {
            backNavigation.setBackAction(null);
            setContentPage(versionsView(currentCategory()));
        } else if (contentNavigator.current() instanceof DownloadVersionSetupView setupPage) {
            setupPage.refreshLoaderVersions();
        }
    }

    private void showVersionSetupPage(VersionManifest.Version version) {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        backNavigation.setBackAction(() -> showVersions(currentCategory()));
        setContentPage(new DownloadVersionSetupView(
                version,
                viewModel,
                launchSettings,
                this::beginInstallConfirmation,
                this::invalidateInstallConfirmation
        ));
    }

    private void showVersions(DownloadCategory category) {
        setDownloadNavigationVisible(true);
        showingVersionList = true;
        viewModel.showCategory(category);
        backNavigation.setBackAction(null);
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
        backNavigation.setBackAction(null);
        if (modsView == null) {
            modsView = new ModSearchView(
                    new ContentSearchViewModel(viewModel, ModContentType.MOD), this::showModDetail);
        }
        setContentPage(modsView);
    }

    private void showModpacks() {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        backNavigation.setBackAction(null);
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
        backNavigation.setBackAction(null);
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
        backNavigation.setBackAction(null);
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
        backNavigation.setBackAction(null);
        if (mapsView == null) {
            mapsView = new ModSearchView(
                    new ContentSearchViewModel(viewModel, ModContentType.WORLD), this::showMapDetail);
        }
        setContentPage(mapsView);
    }

    private void showModDetail(ModProjectSummary project) {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        backNavigation.setBackAction(this::showMods);
        setContentPage(new ModDetailView(
                new ContentDetailViewModel(viewModel, ModContentType.MOD, project)));
    }

    private void showModpackDetail(ModProjectSummary project) {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        backNavigation.setBackAction(this::showModpacks);
        setContentPage(new ModDetailView(
                new ContentDetailViewModel(viewModel, ModContentType.MODPACK, project)));
    }

    private void showShaderDetail(ModProjectSummary project) {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        backNavigation.setBackAction(this::showShaders);
        setContentPage(new ModDetailView(
                new ContentDetailViewModel(viewModel, ModContentType.SHADER, project)));
    }

    private void showResourcePackDetail(ModProjectSummary project) {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        backNavigation.setBackAction(this::showResourcePacks);
        setContentPage(new ModDetailView(
                new ContentDetailViewModel(viewModel, ModContentType.RESOURCE_PACK, project)));
    }

    private void showMapDetail(ModProjectSummary project) {
        setDownloadNavigationVisible(true);
        showingVersionList = false;
        backNavigation.setBackAction(this::showMaps);
        setContentPage(new ModDetailView(
                new ContentDetailViewModel(viewModel, ModContentType.WORLD, project)));
    }

    private void beginInstallConfirmation(PendingInstallConfirmation confirmation) {
        if (disposed) {
            cancelInstallConfirmation(null, confirmation);
            return;
        }
        DownloadVersionSetupView page = contentNavigator.current()
                instanceof DownloadVersionSetupView current ? current : null;
        if (page == null) {
            cancelInstallConfirmation(null, confirmation);
            return;
        }
        if (contentNavigator.current() != page
                || !page.isConfirmationCurrent(confirmation)) {
            cancelInstallConfirmation(page, confirmation);
            return;
        }
        DownloadTaskSnapshot snapshot = viewModel.captureTaskSnapshot();
        if (!page.validateConfirmation(confirmation, snapshot)) {
            rejectConfirmation(page, confirmation, snapshot);
            return;
        }
        checkingConfirmation = confirmation;
        viewModel.checkInstallJava(confirmation.request(),
                scope.live(() -> onInstallCheckCompatible(page, confirmation)),
                scope.live(check -> onInstallCheckWarning(page, confirmation, check)),
                scope.live(message -> onInstallCheckFailure(page, confirmation, message)),
                scope.live(() -> onInstallCheckNotSubmitted(page, confirmation)));
    }

    private void onInstallCheckCompatible(DownloadVersionSetupView page,
                                          PendingInstallConfirmation confirmation) {
        clearCheckingConfirmation(confirmation);
        submitConfirmedInstall(page, confirmation);
    }

    private void onInstallCheckWarning(DownloadVersionSetupView page,
                                       PendingInstallConfirmation confirmation,
                                       JavaCompatibilityCheck check) {
        clearCheckingConfirmation(confirmation);
        showInstallWarning(page, confirmation, check);
    }

    private void onInstallCheckFailure(DownloadVersionSetupView page,
                                       PendingInstallConfirmation confirmation,
                                       String message) {
        clearCheckingConfirmation(confirmation);
        showInstallCheckFailure(page, confirmation, message);
    }

    private void onInstallCheckNotSubmitted(DownloadVersionSetupView page,
                                            PendingInstallConfirmation confirmation) {
        cancelInstallConfirmation(page, confirmation);
        clearCheckingConfirmation(confirmation);
    }

    private void clearCheckingConfirmation(PendingInstallConfirmation confirmation) {
        if (checkingConfirmation == confirmation) {
            checkingConfirmation = null;
        }
    }

    private void invalidateInstallConfirmation(PendingInstallConfirmation confirmation) {
        if (confirmation == null) {
            return;
        }
        boolean dismissWarning = warningConfirmation == confirmation;
        boolean cancelCheck = checkingConfirmation == confirmation;
        if (dismissWarning) {
            warningConfirmation = null;
        }
        if (cancelCheck) {
            checkingConfirmation = null;
            viewModel.cancelJavaCompatibilityCheck();
        }
        if (dismissWarning) {
            overlays.dismiss(OverlayOwner.DOWNLOAD_JAVA_WARNING);
        }
    }

    private void rejectConfirmation(DownloadVersionSetupView page,
                                    PendingInstallConfirmation confirmation,
                                    DownloadTaskSnapshot snapshot) {
        boolean sourceMismatch = confirmation.sourceRevision() != snapshot.sourceRevision();
        cancelInstallConfirmation(page, confirmation);
        if (sourceMismatch && page != null) {
            page.showSelectionExpired();
        }
    }

    private void showInstallWarning(DownloadVersionSetupView page,
                                    PendingInstallConfirmation confirmation,
                                    JavaCompatibilityCheck check) {
        if (!prepareConfirmationPrompt(page, confirmation)) {
            return;
        }
        String adviceText = check.advice().stream()
                .map(advice -> ErrorText.translateCode(advice.code(), advice.args().toArray()))
                .collect(Collectors.joining("\n"));
        showInstallPrompt(page, confirmation,
                UiText.tr("launch.warning.java.message",
                        check.requiredMajorVersion(), check.selectedMajorVersion()),
                adviceText);
    }

    private void showInstallCheckFailure(DownloadVersionSetupView page,
                                         PendingInstallConfirmation confirmation,
                                         String message) {
        if (!prepareConfirmationPrompt(page, confirmation)) {
            return;
        }
        showInstallPrompt(page, confirmation, message, "");
    }

    private boolean prepareConfirmationPrompt(DownloadVersionSetupView page,
                                              PendingInstallConfirmation confirmation) {
        if (disposed
                || contentNavigator.current() != page
                || !page.isConfirmationCurrent(confirmation)) {
            cancelInstallConfirmation(page, confirmation);
            return false;
        }
        DownloadTaskSnapshot snapshot = viewModel.captureTaskSnapshot();
        if (!page.validateConfirmation(confirmation, snapshot)) {
            rejectConfirmation(page, confirmation, snapshot);
            return false;
        }
        if (!confirmation.awaitConfirmation()) {
            return false;
        }
        warningConfirmation = confirmation;
        return true;
    }

    private void showInstallPrompt(DownloadVersionSetupView page,
                                   PendingInstallConfirmation confirmation,
                                   String messageText, String adviceText) {
        Node content = JavaWarningContent.create(messageText, adviceText,
                "launch.warning.java.stop", "launch.warning.java.forceInstall",
                () -> cancelInstallConfirmation(page, confirmation),
                () -> submitConfirmedInstall(page, confirmation));
        overlays.show(OverlayOwner.DOWNLOAD_JAVA_WARNING, content, true);
    }

    private void submitConfirmedInstall(DownloadVersionSetupView page,
                                        PendingInstallConfirmation confirmation) {
        if (disposed) {
            confirmation.cancel();
            return;
        }
        if (contentNavigator.current() != page) {
            cancelInstallConfirmation(page, confirmation);
            return;
        }
        if (!page.isConfirmationCurrent(confirmation)) {
            dismissWarning(confirmation);
            return;
        }
        DownloadTaskSnapshot snapshot = viewModel.captureTaskSnapshot();
        if (!page.validateConfirmation(confirmation, snapshot)) {
            rejectConfirmation(page, confirmation, snapshot);
            return;
        }
        if (!confirmation.tryClaimSubmission()) {
            dismissWarning(confirmation);
            return;
        }
        InstallRequest request = confirmation.request();
        dismissWarning(confirmation);
        page.finishConfirmation(confirmation);
        try {
            viewModel.startVersionInstallNow(request, snapshot,
                    task -> showDownloadProgress(request, task));
        } catch (RuntimeException error) {
            LOGGER.warn("提交安装任务失败: {}", request.instanceId().value(), error);
            if (!disposed && contentNavigator.current() == page) {
                page.showInstallError(ErrorText.translate(error));
            }
        }
    }

    private void cancelInstallConfirmation(DownloadVersionSetupView page,
                                           PendingInstallConfirmation confirmation) {
        if (confirmation == null) {
            return;
        }
        dismissWarning(confirmation);
        if (checkingConfirmation == confirmation) {
            checkingConfirmation = null;
            viewModel.cancelJavaCompatibilityCheck();
        }
        if (page != null) {
            page.cancelConfirmation(confirmation);
        } else {
            confirmation.cancel();
        }
    }

    private void dismissWarning(PendingInstallConfirmation confirmation) {
        if (warningConfirmation == confirmation) {
            warningConfirmation = null;
            overlays.dismiss(OverlayOwner.DOWNLOAD_JAVA_WARNING);
        }
    }

    private void showDownloadProgress(InstallRequest request, DownloadTask downloadTask) {
        if (disposed) {
            return;
        }
        DownloadProgressView page = new DownloadProgressView(
                request,
                downloadTask
        );
        setDownloadNavigationVisible(false);
        showingVersionList = false;
        backNavigation.setBackAction(this::backFromProgress);
        setContentPage(page);
    }

    private void backFromProgress() {
        showVersions(currentCategory());
    }

    private void setContentPage(Node next) {
        if (disposed) {
            return;
        }
        contentNavigator.show(next, retentionFor(next));
        backNavigation.notifyStateChanged();
    }

    private static PageNavigator.Retention retentionFor(Node page) {
        return page instanceof DownloadVersionsView || page instanceof ModSearchView
                ? PageNavigator.Retention.CACHE
                : PageNavigator.Retention.DISPOSE;
    }

    @Override
    public boolean canGoBack() {
        return backNavigation.canGoBack();
    }

    @Override
    public void goBack() {
        backNavigation.goBack();
    }

    @Override
    public void setBackStateListener(Runnable listener) {
        backNavigation.setBackStateListener(listener);
    }

    @Override
    public void onShow() {
        contentNavigator.resume();
    }

    @Override
    public void onHide() {
        contentNavigator.hide();
    }

    @Override
    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        checkingConfirmation = null;
        warningConfirmation = null;
        overlays.dismiss(OverlayOwner.DOWNLOAD_JAVA_WARNING);
        scope.close();
        viewModel.cancelJavaCompatibilityCheck();
        contentNavigator.dispose();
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
