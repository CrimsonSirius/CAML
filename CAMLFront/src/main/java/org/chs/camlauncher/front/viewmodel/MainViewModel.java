package org.chs.camlauncher.front.viewmodel;

import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.value.ChangeListener;
import org.chs.camlauncher.backend.api.BackendStatus;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.loader.InstallerApproval;
import org.chs.camlauncher.backend.loader.UnverifiedInstaller;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.viewmodel.account.AccountViewModel;
import org.chs.camlauncher.front.viewmodel.download.DownloadsViewModel;
import org.chs.camlauncher.front.viewmodel.home.HomeViewModel;
import org.chs.camlauncher.front.viewmodel.instance.InstancesViewModel;
import org.chs.camlauncher.front.viewmodel.settings.SettingsViewModel;

import java.nio.file.Path;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

public final class MainViewModel implements InstallerApproval {
    private final FrontendServices services;
    private final HomeViewModel homeViewModel;
    private final DownloadsViewModel downloadsViewModel;
    private final SettingsViewModel settingsViewModel;
    private final AccountViewModel accountViewModel;
    private final InstancesViewModel instancesViewModel;
    private final LaunchSettings launchSettings;
    private final ObjectProperty<AppPage> activePage =
            new SimpleObjectProperty<>(this, "activePage", AppPage.HOME);
    private final ObjectProperty<HomeViewModel.GameExitNotice> gameExitNotice =
            new SimpleObjectProperty<>(this, "gameExitNotice");
    private final ObjectProperty<InstallerApprovalRequest> installerApproval =
            new SimpleObjectProperty<>(this, "installerApproval");
    private final Object installerApprovalLock = new Object();
    private final Set<InstallerApprovalRequest> trackedApprovals =
            Collections.newSetFromMap(new IdentityHashMap<>());
    private final ChangeListener<Path> gameDirectoryListener =
            (observable, oldValue, newValue) -> persistGameDirectory(newValue);
    private final ChangeListener<String> selectedInstanceIdListener =
            (observable, oldValue, newValue) -> persistSelectedInstanceId(newValue);
    private volatile boolean shutdown;

    public MainViewModel(CAMLBackend backend, LaunchSettings launchSettings,
                         List<GameLocation> initialGameLocations) {
        services = new FrontendServices(Objects.requireNonNull(backend, "backend"));
        this.launchSettings = Objects.requireNonNull(launchSettings, "launchSettings");
        homeViewModel = new HomeViewModel(services);
        downloadsViewModel = new DownloadsViewModel(services);
        homeViewModel.bindModUpdates(downloadsViewModel);
        settingsViewModel = new SettingsViewModel(services);
        accountViewModel = new AccountViewModel(services);
        instancesViewModel = new InstancesViewModel(
                homeViewModel, accountViewModel, launchSettings, initialGameLocations);
        settingsViewModel.bindLaunchSettings(launchSettings);
        launchSettings.gameDirectoryProperty().addListener(gameDirectoryListener);
        launchSettings.selectedInstanceIdProperty().addListener(selectedInstanceIdListener);
        homeViewModel.attachLaunchSettings(launchSettings);
        downloadsViewModel.bindLaunchSettings(launchSettings);
        downloadsViewModel.setOnInstanceInstalled(this::onInstanceInstalled);
        homeViewModel.setOnGameExited(gameExitNotice::set);
        downloadsViewModel.setInstallerApproval(this);
    }

    public HomeViewModel homeViewModel() {
        return homeViewModel;
    }

    public DownloadsViewModel downloadsViewModel() {
        return downloadsViewModel;
    }

    public SettingsViewModel settingsViewModel() {
        return settingsViewModel;
    }

    public AccountViewModel accountViewModel() {
        return accountViewModel;
    }

    public InstancesViewModel instancesViewModel() {
        return instancesViewModel;
    }

    public LaunchSettings launchSettings() {
        return launchSettings;
    }

    public BackendStatus status() {
        return services.backend().status();
    }

    public ObjectProperty<AppPage> activePageProperty() {
        return activePage;
    }

    public void showPage(AppPage page) {
        activePage.set(Objects.requireNonNull(page, "page"));
    }

    public ObjectProperty<HomeViewModel.GameExitNotice> gameExitNoticeProperty() {
        return gameExitNotice;
    }

    public void dismissGameExit(String sessionId) {
        homeViewModel.dismissGameExit(sessionId);
        HomeViewModel.GameExitNotice current = gameExitNotice.get();
        if (current != null && current.sessionId().equals(sessionId)) {
            gameExitNotice.set(null);
        }
    }

    public ObjectProperty<InstallerApprovalRequest> installerApprovalProperty() {
        return installerApproval;
    }

    @Override
    public CompletableFuture<Boolean> confirm(UnverifiedInstaller installer) {
        return requestInstallerApproval(installer);
    }

    @Override
    public void withdraw(UnverifiedInstaller installer, CompletableFuture<Boolean> decision) {
        withdrawInstallerApproval(installer, decision);
    }

    private void persistGameDirectory(Path gameDirectory) {
        if (!shutdown && gameDirectory != null) {
            settingsViewModel.saveGameDirectoryAsync(gameDirectory);
        }
    }

    private void persistSelectedInstanceId(String instanceId) {
        if (!shutdown) {
            settingsViewModel.saveLastInstanceAsync(instanceId);
        }
    }

    private void onInstanceInstalled(Path gameDirectory, String instanceId) {
        if (!shutdown) {
            homeViewModel.onInstanceInstalled(gameDirectory, instanceId);
        }
    }

    private CompletableFuture<Boolean> requestInstallerApproval(UnverifiedInstaller installer) {
        CompletableFuture<Boolean> decision = new CompletableFuture<>();
        InstallerApprovalRequest request = new InstallerApprovalRequest(installer, decision);
        synchronized (installerApprovalLock) {
            if (shutdown) {
                decision.complete(false);
                return decision;
            }
            trackedApprovals.add(request);
        }
        Platform.runLater(() -> publishInstallerApproval(request));
        return decision;
    }

    private boolean mayPublish(InstallerApprovalRequest request) {
        synchronized (installerApprovalLock) {
            return !shutdown && trackedApprovals.contains(request);
        }
    }

    private void publishInstallerApproval(InstallerApprovalRequest request) {
        if (!mayPublish(request)) {
            request.decision().complete(false);
            return;
        }
        InstallerApprovalRequest previous = installerApproval.get();
        if (previous != null && previous != request) {
            synchronized (installerApprovalLock) {
                trackedApprovals.remove(previous);
            }
            previous.decision().complete(false);
        }

        if (!mayPublish(request)) {
            if (previous != null && previous != request) {
                clearInstallerApprovalOnFx(previous);
            }
            request.decision().complete(false);
            return;
        }

        installerApproval.set(request);

        if (!mayPublish(request)) {
            clearInstallerApprovalOnFx(request);
        }
    }

    private void withdrawInstallerApproval(UnverifiedInstaller installer,
                                           CompletableFuture<Boolean> decision) {
        InstallerApprovalRequest withdrawn = null;
        synchronized (installerApprovalLock) {
            for (InstallerApprovalRequest request : trackedApprovals) {
                if (request.decision() == decision
                        && request.installer().equals(installer)) {
                    withdrawn = request;
                    trackedApprovals.remove(request);
                    break;
                }
            }
        }
        if (withdrawn == null) {
            return;
        }
        withdrawn.decision().complete(false);
        InstallerApprovalRequest request = withdrawn;
        if (Platform.isFxApplicationThread()) {
            clearInstallerApprovalOnFx(request);
        } else {
            Platform.runLater(() -> clearInstallerApprovalOnFx(request));
        }
    }

    private void clearInstallerApprovalOnFx(InstallerApprovalRequest request) {
        if (installerApproval.get() == request) {
            installerApproval.set(null);
        }
    }

    public void completeInstallerApproval(InstallerApprovalRequest request, boolean approved) {
        if (installerApproval.get() != request) {
            return;
        }
        installerApproval.set(null);
        synchronized (installerApprovalLock) {
            trackedApprovals.remove(request);
        }
        request.decision().complete(approved);
    }

    public void shutdown() {
        shutdown = true;
        launchSettings.gameDirectoryProperty().removeListener(gameDirectoryListener);
        launchSettings.selectedInstanceIdProperty().removeListener(selectedInstanceIdListener);
        List<InstallerApprovalRequest> tracked;
        synchronized (installerApprovalLock) {
            tracked = List.copyOf(trackedApprovals);
            trackedApprovals.clear();
        }
        InstallerApprovalRequest pending = installerApproval.get();
        installerApproval.set(null);
        for (InstallerApprovalRequest request : tracked) {
            request.decision().complete(false);
        }
        if (pending != null) {
            pending.decision().complete(false);
        }
        homeViewModel.dispose();
        downloadsViewModel.disposeModUpdates();
        settingsViewModel.shutdown();
        services.shutdown();
    }
}
