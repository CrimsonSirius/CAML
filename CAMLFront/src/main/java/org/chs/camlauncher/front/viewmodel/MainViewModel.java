package org.chs.camlauncher.front.viewmodel;

import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.value.ChangeListener;
import org.chs.camlauncher.backend.api.BackendStatus;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.loader.UnverifiedInstaller;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.viewmodel.account.AccountViewModel;
import org.chs.camlauncher.front.viewmodel.download.DownloadsViewModel;
import org.chs.camlauncher.front.viewmodel.home.HomeViewModel;
import org.chs.camlauncher.front.viewmodel.instance.InstancesViewModel;
import org.chs.camlauncher.front.viewmodel.settings.SettingsViewModel;

import java.util.List;
import java.util.Objects;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

public final class MainViewModel {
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
        downloadsViewModel.setInstallerApproval(this::requestInstallerApproval);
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
        Platform.runLater(() -> {
            if (shutdown) {
                decision.complete(false);
                return;
            }
            InstallerApprovalRequest previous = installerApproval.get();
            if (previous != null) {
                previous.decision().complete(false);
            }
            installerApproval.set(new InstallerApprovalRequest(installer, decision));
        });
        return decision;
    }

    public void completeInstallerApproval(InstallerApprovalRequest request, boolean approved) {
        if (installerApproval.get() != request) {
            return;
        }
        installerApproval.set(null);
        request.decision().complete(approved);
    }

    public void shutdown() {
        shutdown = true;
        launchSettings.gameDirectoryProperty().removeListener(gameDirectoryListener);
        launchSettings.selectedInstanceIdProperty().removeListener(selectedInstanceIdListener);
        InstallerApprovalRequest pending = installerApproval.get();
        installerApproval.set(null);
        if (pending != null) {
            pending.decision().complete(false);
        }
        homeViewModel.dispose();
        settingsViewModel.shutdown();
        services.shutdown();
    }
}
