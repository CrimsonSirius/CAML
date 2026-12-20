package org.chs.camlauncher.front.view;

import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.launch.process.GameExit;
import org.chs.camlauncher.backend.launch.process.GameExitType;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.backend.loader.UnverifiedInstaller;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.backend.system.SystemMemoryInfo;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.viewmodel.home.HomeViewModel;
import org.chs.camlauncher.front.viewmodel.AppPage;
import org.chs.camlauncher.front.viewmodel.download.DownloadCategory;
import org.chs.camlauncher.front.viewmodel.InstallerApprovalRequest;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.MainViewModel;
import org.chs.camlauncher.front.viewmodel.settings.SettingsSection;
import org.chs.camlauncher.backend.language.contract.LanguageFallbackMode;
import org.chs.camlauncher.backend.language.contract.LanguageSelectionMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MainViewOverlayTest {
    private static final UnverifiedInstaller APPROVAL_A = new UnverifiedInstaller(
            "Forge", URI.create("https://example.invalid/forge-a.jar"));
    private static final UnverifiedInstaller APPROVAL_B = new UnverifiedInstaller(
            "NeoForge", URI.create("https://example.invalid/neoforge-b.jar"));

    @TempDir
    Path tempDirectory;

    private UiTextTestScope uiText;

    @AfterEach
    void restoreUiText() {
        if (uiText != null) {
            uiText.close();
        }
    }

    @Test
    void blockingOverlayCannotBeDismissedByScrimClick() {
        VBox warning = new VBox();
        warning.getStyleClass().add("app-overlay-blocking");
        VBox nonBlocking = new VBox();

        assertTrue(MainView.blocksOverlayDismissal(warning));
        assertFalse(MainView.blocksOverlayDismissal(nonBlocking));
    }

    @Test
    void restoresCrashOverlayAfterViewRecreation() throws Exception {
        FxTestSupport.ensureStarted();
        Path dataDirectory = tempDirectory.resolve("data");
        Path gameDirectory = tempDirectory.resolve("game");
        Files.createDirectories(gameDirectory);
        try (CAMLBackend backend = new CAMLBackend(
                new BackendConfig(dataDirectory, gameDirectory))) {
            backend.start();
            uiText = UiTextTestScope.adopt(backend.settings().languageService());
            onFxThread(() -> {
                LaunchSettings launchSettings = new LaunchSettings(
                        2048, gameDirectory, true, "1.21.4", null, null, true, "");
                MainViewModel viewModel = new MainViewModel(backend, launchSettings,
                        List.of(new GameLocation("测试实例", gameDirectory)));
                MainView previous = createMainView(viewModel, gameDirectory);
                Scene scene = new Scene(previous, 1280, 800);
                viewModel.gameExitNoticeProperty().set(new HomeViewModel.GameExitNotice(
                        "session-1",
                        new GameExit(1, GameExitType.GAME_CRASHED),
                        "1.21.4", gameDirectory, "游戏崩溃"));

                MainView recreated = recreate(previous, scene, gameDirectory);

                assertNotNull(recreated.lookup(".app-launch-warning-dialog"));
                assertTrue(recreated.lookup(".app-overlay").isVisible());

                FlowPane actions = (FlowPane) recreated.lookup(".app-launch-warning-actions");
                ((Button) actions.getChildren().getLast()).fire();
                MainView afterClose = recreate(recreated, scene, gameDirectory);
                assertFalse(afterClose.lookup(".app-overlay").isVisible());
                afterClose.dispose();
                viewModel.shutdown();
                return null;
            });
        }
    }

    @Test
    void restoresShellStateAndInstallerApprovalAfterRecreation() throws Exception {
        FxTestSupport.ensureStarted();
        Path dataDirectory = tempDirectory.resolve("data");
        Path gameDirectory = tempDirectory.resolve("game");
        Files.createDirectories(gameDirectory);
        try (CAMLBackend backend = new CAMLBackend(
                new BackendConfig(dataDirectory, gameDirectory))) {
            backend.start();
            uiText = UiTextTestScope.adopt(backend.settings().languageService());
            onFxThread(() -> {
                LaunchSettings launchSettings = new LaunchSettings(
                        2048, gameDirectory, true, "1.21.4", null, null, true, "");
                MainViewModel viewModel = new MainViewModel(backend, launchSettings,
                        List.of(new GameLocation("测试实例", gameDirectory)));
                viewModel.showPage(AppPage.SETTINGS);
                viewModel.settingsViewModel().showSection(SettingsSection.ACCOUNT);
                viewModel.downloadsViewModel().showCategory(DownloadCategory.OLD);
                CompletableFuture<Boolean> decision = new CompletableFuture<>();
                viewModel.installerApprovalProperty().set(new InstallerApprovalRequest(
                        new UnverifiedInstaller("Forge", URI.create("https://example.invalid/forge.jar")),
                        decision));
                MainView previous = createMainView(viewModel, gameDirectory);
                Scene scene = new Scene(previous, 1280, 800);

                MainView recreated = recreate(previous, scene, gameDirectory);

                assertTrue(recreated.lookup(".app-launch-warning-dialog") != null);
                HBox actions = (HBox) recreated.lookup(".app-launch-warning-actions");
                ((Button) actions.getChildren().getLast()).fire();
                assertTrue(decision.join());
                assertTrue(viewModel.installerApprovalProperty().get() == null);
                assertTrue(viewModel.activePageProperty().get() == AppPage.SETTINGS);
                assertTrue(viewModel.settingsViewModel().section() == SettingsSection.ACCOUNT);
                assertTrue(viewModel.downloadsViewModel().category() == DownloadCategory.OLD);
                recreated.dispose();
                viewModel.shutdown();
                return null;
            });
        }
    }

    @Test
    void installerApprovalOverlayDismissesWhenTaskCancelled() throws Exception {
        FxTestSupport.ensureStarted();
        Path dataDirectory = tempDirectory.resolve("data-cancel-approval");
        Path gameDirectory = tempDirectory.resolve("game-cancel-approval");
        Files.createDirectories(gameDirectory);
        try (CAMLBackend backend = new CAMLBackend(
                new BackendConfig(dataDirectory, gameDirectory))) {
            backend.start();
            uiText = UiTextTestScope.adopt(backend.settings().languageService());
            MainViewModel viewModel = onFxThread(() -> {
                LaunchSettings launchSettings = new LaunchSettings(
                        2048, gameDirectory, true, "1.21.4", null, null, true, "");
                return new MainViewModel(backend, launchSettings,
                        List.of(new GameLocation("测试实例", gameDirectory)));
            });
            AtomicReference<MainView> viewRef = new AtomicReference<>();
            AtomicReference<InstallerApprovalRequest> approvalRef = new AtomicReference<>();
            AtomicReference<DownloadTask> taskRef = new AtomicReference<>();
            CountDownLatch shown = new CountDownLatch(1);
            CountDownLatch cleared = new CountDownLatch(1);
            try {
                onFxThread(() -> {
                    MainView view = createMainView(viewModel, gameDirectory);
                    viewRef.set(view);
                    new Scene(view, 1280, 800);
                    viewModel.installerApprovalProperty().addListener(
                            (observable, oldValue, request) -> {
                                if (request != null) {
                                    approvalRef.set(request);
                                    shown.countDown();
                                } else if (oldValue != null) {
                                    cleared.countDown();
                                }
                            });
                    OptiFineVersion optiFine = new OptiFineVersion(
                            "1.21.5", "HD_U", "I6", "OptiFine_1.21.5_HD_U_I6.jar",
                            null, URI.create("http://127.0.0.1:9/optifine.jar"));
                    InstallRequest request = new InstallRequest(
                            "1.21.5", InstanceId.of("of-ui-cancel"), gameDirectory,
                            new LoaderSpec.OptiFine(optiFine));
                    viewModel.downloadsViewModel().startVersionInstallNow(request,
                            taskRef::set);
                    return null;
                });

                assertTrue(shown.await(10, TimeUnit.SECONDS));
                InstallerApprovalRequest approval = approvalRef.get();
                assertNotNull(approval);
                assertTrue(onFxThread(() -> viewRef.get().lookup(".app-overlay").isVisible()));
                assertTrue(onFxThread(() -> taskRef.get() != null && taskRef.get().isActive()));

                assertTrue(onFxThread(() -> taskRef.get().cancel()));
                assertTrue(cleared.await(10, TimeUnit.SECONDS));
                onFxThread(() -> null);
                assertNull(onFxThread(() -> viewModel.installerApprovalProperty().get()));
                assertFalse(onFxThread(() -> viewRef.get().lookup(".app-overlay").isVisible()));
                assertTrue(approval.decision().isDone());
                assertFalse(approval.decision().getNow(true));
            } finally {
                onFxThread(() -> {
                    if (viewRef.get() != null) {
                        viewRef.get().dispose();
                    }
                    return null;
                });
                viewModel.shutdown();
            }
        }
    }

    @Test
    void oldApprovalButtonDoesNotDismissOrCompleteNewApproval() throws Exception {
        FxTestSupport.ensureStarted();
        Path dataDirectory = tempDirectory.resolve("data-old-button");
        Path gameDirectory = tempDirectory.resolve("game-old-button");
        Files.createDirectories(gameDirectory);
        try (CAMLBackend backend = new CAMLBackend(
                new BackendConfig(dataDirectory, gameDirectory))) {
            backend.start();
            uiText = UiTextTestScope.adopt(backend.settings().languageService());
            onFxThread(() -> {
                LaunchSettings launchSettings = new LaunchSettings(
                        2048, gameDirectory, true, "1.21.4", null, null, true, "");
                MainViewModel viewModel = new MainViewModel(backend, launchSettings,
                        List.of(new GameLocation("测试实例", gameDirectory)));
                MainView view = createMainView(viewModel, gameDirectory);
                new Scene(view, 1280, 800);
                try {
                    CompletableFuture<Boolean> decisionA = new CompletableFuture<>();
                    InstallerApprovalRequest requestA = new InstallerApprovalRequest(
                            new UnverifiedInstaller("Forge",
                                    URI.create("https://example.invalid/forge-a.jar")),
                            decisionA);
                    viewModel.installerApprovalProperty().set(requestA);
                    HBox actionsA = (HBox) view.lookup(".app-launch-warning-actions");
                    assertNotNull(actionsA);
                    Button oldProceed = (Button) actionsA.getChildren().getLast();

                    CompletableFuture<Boolean> decisionB = new CompletableFuture<>();
                    InstallerApprovalRequest requestB = new InstallerApprovalRequest(
                            new UnverifiedInstaller("NeoForge",
                                    URI.create("https://example.invalid/neoforge-b.jar")),
                            decisionB);
                    viewModel.installerApprovalProperty().set(requestB);

                    oldProceed.fire();

                    assertSame(requestB, viewModel.installerApprovalProperty().get());
                    assertTrue(view.lookup(".app-overlay").isVisible());
                    assertFalse(decisionA.isDone());
                    assertFalse(decisionB.isDone());

                    HBox actionsB = (HBox) view.lookup(".app-launch-warning-actions");
                    assertNotNull(actionsB);
                    ((Button) actionsB.getChildren().getLast()).fire();

                    assertNull(viewModel.installerApprovalProperty().get());
                    assertTrue(decisionB.isDone());
                    assertTrue(decisionB.getNow(false));
                    assertFalse(view.lookup(".app-overlay").isVisible());
                } finally {
                    view.dispose();
                    viewModel.shutdown();
                }
                return null;
            });
        }
    }

    @Test
    void withdrawDuringReplacementDoesNotLeaveApprovalOverlay() throws Exception {
        FxTestSupport.ensureStarted();
        Path dataDirectory = tempDirectory.resolve("data-reentrant-overlay");
        Path gameDirectory = tempDirectory.resolve("game-reentrant-overlay");
        Files.createDirectories(gameDirectory);
        try (CAMLBackend backend = new CAMLBackend(
                new BackendConfig(dataDirectory, gameDirectory))) {
            backend.start();
            uiText = UiTextTestScope.adopt(backend.settings().languageService());
            MainViewModel viewModel = onFxThread(() -> {
                LaunchSettings launchSettings = new LaunchSettings(
                        2048, gameDirectory, true, "1.21.4", null, null, true, "");
                return new MainViewModel(backend, launchSettings,
                        List.of(new GameLocation("测试实例", gameDirectory)));
            });
            AtomicReference<MainView> viewRef = new AtomicReference<>();
            try {
                CompletableFuture<Boolean> decisionA = viewModel.confirm(APPROVAL_A);
                AtomicInteger bPublications = new AtomicInteger();
                AtomicReference<CompletableFuture<Boolean>> decisionBRef =
                        new AtomicReference<>();
                Button oldProceed = onFxThread(() -> {
                    MainView view = createMainView(viewModel, gameDirectory);
                    viewRef.set(view);
                    new Scene(view, 1280, 800);
                    InstallerApprovalRequest shown =
                            viewModel.installerApprovalProperty().get();
                    assertNotNull(shown);
                    assertSame(decisionA, shown.decision());
                    assertTrue(view.lookup(".app-overlay").isVisible());
                    HBox actions = (HBox) view.lookup(".app-launch-warning-actions");
                    assertNotNull(actions);
                    return (Button) actions.getChildren().getLast();
                });

                onFxThread(() -> {
                    viewModel.installerApprovalProperty().addListener(
                            (observable, oldValue, request) -> {
                                CompletableFuture<Boolean> decisionB = decisionBRef.get();
                                if (request != null && decisionB != null
                                        && request.decision() == decisionB) {
                                    bPublications.incrementAndGet();
                                }
                            });
                    CompletableFuture<Boolean> decisionB =
                            viewModel.confirm(APPROVAL_B);
                    decisionBRef.set(decisionB);
                    decisionA.thenRun(() ->
                            viewModel.withdraw(APPROVAL_B, decisionB));
                    return null;
                });

                assertNull(onFxThread(() -> viewModel.installerApprovalProperty().get()));
                assertFalse(onFxThread(() ->
                        viewRef.get().lookup(".app-overlay").isVisible()));
                CompletableFuture<Boolean> decisionB = decisionBRef.get();
                assertTrue(decisionA.isDone());
                assertFalse(decisionA.getNow(true));
                assertNotNull(decisionB);
                assertTrue(decisionB.isDone());
                assertFalse(decisionB.getNow(true));
                assertEquals(0, bPublications.get());

                onFxThread(() -> {
                    oldProceed.fire();
                    return null;
                });
                assertNull(onFxThread(() -> viewModel.installerApprovalProperty().get()));
                assertFalse(onFxThread(() ->
                        viewRef.get().lookup(".app-overlay").isVisible()));
            } finally {
                onFxThread(() -> {
                    if (viewRef.get() != null) {
                        viewRef.get().dispose();
                    }
                    return null;
                });
                viewModel.shutdown();
            }
        }
    }

    private static MainView recreate(MainView previous, Scene scene, Path gameDirectory) {
        MainView recreated = previous.recreate(List.of(
                new GameLocation("测试实例", gameDirectory)));
        previous.dispose();
        scene.setRoot(recreated);
        return recreated;
    }

    private static MainView createMainView(MainViewModel viewModel, Path gameDirectory) {
        return new MainView(
                new Stage(), viewModel, new SystemMemoryInfo(8192, 4096),
                List.of(new GameLocation("测试实例", gameDirectory)),
                LanguageSelectionMode.MANUAL, "zh_cn",
                LanguageFallbackMode.KEY, UiText.DEFAULT_LOCALE,
                (mode, locale) -> {
                }, (mode, locale) -> {
                }, false);
    }
}
