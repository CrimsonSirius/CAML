package org.chs.camlauncher.front.view.instance;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import javafx.event.ActionEvent;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.StackPane;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.instance.content.InstanceDetails;
import org.chs.camlauncher.backend.instance.content.InstanceMod;
import org.chs.camlauncher.backend.instance.content.InstanceModUpdate;
import org.chs.camlauncher.backend.instance.install.ModDirectoryLock;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.chs.camlauncher.front.view.common.OverlayOwner;
import org.chs.camlauncher.front.view.common.OverlayService;
import org.chs.camlauncher.front.view.home.HomeView;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.MainViewModel;
import org.chs.camlauncher.front.viewmodel.account.AccountViewModel;
import org.chs.camlauncher.front.viewmodel.download.ContentInstallTarget;
import org.chs.camlauncher.front.viewmodel.download.DownloadsViewModel;
import org.chs.camlauncher.front.viewmodel.download.ModUpdateRequest;
import org.chs.camlauncher.front.viewmodel.home.HomeViewModel;
import org.chs.camlauncher.front.viewmodel.instance.InstancesViewModel;
import org.chs.camlauncher.ui.control.CamlButton;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManageInstancesModUpdateTest {
    @TempDir
    Path tempDirectory;

    private UiTextTestScope uiText;

    @BeforeAll
    static void startToolkit() throws Exception {
        FxTestSupport.ensureStarted();
    }

    @BeforeEach
    void initializeUiText() throws Exception {
        uiText = UiTextTestScope.initialize(tempDirectory.resolve("ui"));
    }

    @AfterEach
    void restoreUiText() {
        if (uiText != null) {
            uiText.close();
        }
    }

    @Test
    void homeViewEntrySubmitsManagedUpdateOnce() throws Exception {
        byte[] content = "home-new".getBytes(StandardCharsets.UTF_8);
        try (TestServer server = new TestServer()) {
            server.serve("/new.jar", content);
            server.start();
            Path game = tempDirectory.resolve("game-home-entry");
            Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
            Files.writeString(game.resolve("versions").resolve("target").resolve("target.json"),
                    "{}");
            Files.writeString(mods.resolve("old.jar"), "old-home");
            ModFile latest = modFile(server.base() + "/new.jar", "new.jar", content);
            InstanceDetails details = realDetails(game, "target", VersionIsolationMode.FULL);
            List<InstanceModUpdate> updates = List.of(updateAvailable("old.jar", latest));
            try (TestEnv env = openEnv("home-entry", game,
                    VersionIsolationMode.FULL, "target")) {
                AtomicReference<HomeView> homeRef = new AtomicReference<>();
                StackPane homeHost = onFxThread(() -> {
                    HomeView view = new HomeView(
                            env.home, env.accounts, env.settings, new NoopOverlayService());
                    homeRef.set(view);
                    return mount(view);
                });
                HomeView homeView = homeRef.get();
                try {
                    ButtonBase manageInstances = onFxThread(() ->
                            findButton(homeView, UiText.tr("home.manageInstances")));
                    onFxThread(() -> {
                        manageInstances.fire();
                        return null;
                    });
                    completeLatestInspect(env, details);
                    onFxThread(() -> {
                        relayout(homeHost);
                        return null;
                    });

                    ButtonBase manageMods = onFxThread(() ->
                            findButton(homeView, UiText.tr("instances.manage.manageMods")));
                    onFxThread(() -> {
                        manageMods.fire();
                        return null;
                    });
                    completeLatestInspect(env, details);
                    completeLatestUpdates(env, updates);
                    onFxThread(() -> {
                        relayout(homeHost);
                        return null;
                    });

                    ButtonBase updateButton = onFxThread(() ->
                            findButton(homeView, UiText.tr("instances.manage.mods.update")));
                    assertFalse(updateButton.isDisabled());
                    onFxThread(() -> {
                        updateButton.fire();
                        return null;
                    });
                    DownloadTask task = awaitSingleDownloadTask(env);
                    awaitTerminal(task);

                    assertEquals(DownloadTaskState.SUCCEEDED, task.state());
                    assertEquals("home-new", Files.readString(mods.resolve("new.jar")));
                    assertFalse(Files.exists(mods.resolve("old.jar")));
                    assertEquals(1, onFxThread(() -> env.downloads.downloadTasks().size()));
                } finally {
                    onFxThread(() -> {
                        homeView.dispose();
                        return null;
                    });
                }
            }
        }
    }

    @Test
    void instancesViewEntrySubmitsManagedUpdateOnce() throws Exception {
        byte[] content = "instances-new".getBytes(StandardCharsets.UTF_8);
        try (TestServer server = new TestServer()) {
            server.serve("/new.jar", content);
            server.start();
            Path game = tempDirectory.resolve("game-instances-entry");
            Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
            Files.writeString(mods.resolve("old.jar"), "old-instances");
            ModFile latest = modFile(server.base() + "/new.jar", "new.jar", content);
            InstanceDetails details = realDetails(game, "target", VersionIsolationMode.FULL);
            List<InstanceModUpdate> updates = List.of(updateAvailable("old.jar", latest));
            try (TestEnv env = openEnv("instances-entry", game,
                    VersionIsolationMode.FULL, "target")) {
                InstancesViewModel instances = new InstancesViewModel(
                        env.home, env.accounts, env.settings, List.of());
                instances.openDetail("target");
                instances.openMods();
                AtomicReference<InstancesView> instancesRef = new AtomicReference<>();
                StackPane instancesHost = onFxThread(() -> {
                    InstancesView view = new InstancesView(
                            instances, env.home, env.accounts, env.settings,
                            List.of(new GameLocation("test", game)), new NoopOverlayService());
                    instancesRef.set(view);
                    return mount(view);
                });
                InstancesView instancesView = instancesRef.get();
                try {
                    completeLatestInspect(env, details);
                    completeLatestUpdates(env, updates);
                    onFxThread(() -> {
                        relayout(instancesHost);
                        return null;
                    });

                    ButtonBase updateButton = onFxThread(() ->
                            findButton(instancesView, UiText.tr("instances.manage.mods.update")));
                    assertFalse(updateButton.isDisabled());
                    onFxThread(() -> {
                        updateButton.fire();
                        return null;
                    });
                    DownloadTask task = awaitSingleDownloadTask(env);
                    awaitTerminal(task);

                    assertEquals(DownloadTaskState.SUCCEEDED, task.state());
                    assertEquals("instances-new", Files.readString(mods.resolve("new.jar")));
                    assertEquals(1, onFxThread(() -> env.downloads.downloadTasks().size()));
                } finally {
                    onFxThread(() -> {
                        instancesView.dispose();
                        return null;
                    });
                }
            }
        }
    }

    @Test
    void queuedUpdateSurvivesPageCloseAndReopenDoesNotResubmit() throws Exception {
        byte[] content = "queue-new".getBytes(StandardCharsets.UTF_8);
        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serve("/new.jar", content);
            server.start();
            Path game = tempDirectory.resolve("game-queued-close");
            Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
            Files.writeString(mods.resolve("old.jar"), "old-queued");
            ModFile latest = modFile(server.base() + "/new.jar", "new.jar", content);
            InstanceDetails details = realDetails(game, "target", VersionIsolationMode.FULL);
            List<InstanceModUpdate> updates = List.of(updateAvailable("old.jar", latest));
            try (TestEnv env = openEnv("queued-close", game,
                    VersionIsolationMode.FULL, "target")) {
                env.services.runDownload("blocker", () -> {
                    blockerEntered.countDown();
                    if (!releaseBlocker.await(15, TimeUnit.SECONDS)) {
                        throw new IOException("blocker timeout");
                    }
                    return null;
                }, null, null);
                assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

                ManageInstancesView view = openView(env, game, "target", details, updates);
                CamlButton oldButton = updateButton(view, "old.jar");
                Label oldStatus = statusLabel(view);
                clickUpdate(view);

                DownloadTask task = awaitSingleDownloadTask(env);
                assertEquals(DownloadTaskState.QUEUED, task.state());
                assertTrue(oldButton.isDisabled());
                assertEquals(0, server.count("/new.jar"));
                AtomicInteger oldButtonWrites = new AtomicInteger();
                AtomicInteger oldStatusWrites = new AtomicInteger();
                onFxThread(() -> {
                    oldButton.disabledProperty().addListener((observable, before, after) ->
                            oldButtonWrites.incrementAndGet());
                    oldStatus.textProperty().addListener((observable, before, after) ->
                            oldStatusWrites.incrementAndGet());
                    view.dispose();
                    return null;
                });

                int inspectBeforeReopen = env.home.inspectRequests.size();
                ManageInstancesView reopened = openView(env, game, "target", details, updates);
                CamlButton reopenedButton = updateButton(reopened, "old.jar");
                assertTrue(reopenedButton.isDisabled());
                assertEquals(1, onFxThread(() -> env.downloads.downloadTasks().size()));
                assertEquals(0, server.count("/new.jar"));
                assertEquals(inspectBeforeReopen + 1, env.home.inspectRequests.size());

                releaseBlocker.countDown();
                awaitTerminal(task);
                assertEquals(DownloadTaskState.SUCCEEDED, task.state());
                assertEquals("queue-new", Files.readString(mods.resolve("new.jar")));
                assertEquals(1, onFxThread(() -> env.downloads.downloadTasks().size()));
                assertEquals(0, oldButtonWrites.get());
                assertEquals(0, oldStatusWrites.get());

                InstanceDetails updatedDetails = realDetails(
                        game, "target", VersionIsolationMode.FULL);
                completeLatestInspect(env, updatedDetails);
                if (!env.home.updateRequests.isEmpty()) {
                    completeLatestUpdates(env, List.of());
                }
                assertEquals(1, onFxThread(() -> env.downloads.downloadTasks().size()));
                assertTrue(updateButton(reopened, "new.jar").isDisabled());
                onFxThread(() -> {
                    reopened.dispose();
                    return null;
                });
            }
        } finally {
            releaseBlocker.countDown();
        }
    }

    @Test
    void runningCancelKeepsButtonDisabledUntilWorkExitAndListenerCleanup() throws Exception {
        byte[] content = "cancel-new".getBytes(StandardCharsets.UTF_8);
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch releaseResponse = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serveBlocked("/new.jar", content, requestStarted, releaseResponse);
            server.start();
            Path game = tempDirectory.resolve("game-cancel");
            Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
            Files.writeString(mods.resolve("old.jar"), "old-cancel");
            ModFile latest = modFile(server.base() + "/new.jar", "new.jar", content);
            InstanceDetails details = realDetails(game, "target", VersionIsolationMode.FULL);
            List<InstanceModUpdate> updates = List.of(updateAvailable("old.jar", latest));
            try (TestEnv env = openEnv("cancel", game,
                    VersionIsolationMode.FULL, "target")) {
                env.services.holdCancellationExit();
                ManageInstancesView view = openView(env, game, "target", details, updates);
                CamlButton button = updateButton(view, "old.jar");
                clickUpdate(view);

                DownloadTask task = awaitSingleDownloadTask(env);
                assertTrue(requestStarted.await(5, TimeUnit.SECONDS) || task.isTerminal());
                if (!task.isTerminal()) {
                    assertEquals(DownloadTaskState.RUNNING, task.state());
                    assertTrue(button.isDisabled());
                    assertTrue(onFxThread(task::cancel));
                    assertEquals(DownloadTaskState.CANCELLING, task.state());
                    assertTrue(button.isDisabled());
                }
                releaseResponse.countDown();
                if (!task.isTerminal()) {
                    assertTrue(env.services.awaitInterrupted());
                    assertEquals(DownloadTaskState.CANCELLING, task.state());
                    assertTrue(button.isDisabled());
                }
                env.services.releaseCancellationExit();
                awaitTerminal(task);

                assertEquals(DownloadTaskState.CANCELLED, task.state());
                assertFalse(button.isDisabled());
                assertEquals(UiText.tr("download.progress.cancelledHint"),
                        statusLabel(view).getText());
                assertEquals(0, taskListenerCount(task));
                assertTrue(updateObservations(view).isEmpty());
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertEquals("old-cancel", Files.readString(mods.resolve("old.jar")));
                onFxThread(() -> {
                    view.dispose();
                    return null;
                });
            } finally {
                releaseResponse.countDown();
            }
        }
    }

    @Test
    void successRefreshesOnceAndRealFailureReportsUpdateFailed() throws Exception {
        byte[] content = "success-new".getBytes(StandardCharsets.UTF_8);
        try (TestServer server = new TestServer()) {
            server.serve("/new.jar", content);
            server.start();
            Path game = tempDirectory.resolve("game-outcomes-view");
            Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
            Files.writeString(mods.resolve("old.jar"), "old-success");
            Files.writeString(mods.resolve("broken.jar"), "old-broken");
            ModFile latest = modFile(server.base() + "/new.jar", "new.jar", content);
            ModFile broken = modFileWithoutUri("broken-latest.jar");
            InstanceDetails details = realDetails(game, "target", VersionIsolationMode.FULL);
            try (TestEnv env = openEnv("outcomes-view", game,
                    VersionIsolationMode.FULL, "target")) {
                ManageInstancesView view = openView(env, game, "target", details,
                        List.of(updateAvailable("old.jar", latest),
                                updateAvailable("broken.jar", broken)));
                assertEquals(1, env.home.inspectRequests.size());
                clickUpdate(view, "old.jar");
                DownloadTask success = awaitSingleDownloadTask(env);
                awaitTerminal(success);

                assertEquals(DownloadTaskState.SUCCEEDED, success.state());
                assertEquals(2, env.home.inspectRequests.size());
                assertEquals(0, taskListenerCount(success));
                assertEquals("success-new", Files.readString(mods.resolve("new.jar")));

                InstanceDetails afterSuccess = realDetails(
                        game, "target", VersionIsolationMode.FULL);
                completeLatestInspect(env, afterSuccess);
                if (!env.home.updateRequests.isEmpty()) {
                    completeLatestUpdates(env, List.of(
                            updateAvailable("broken.jar", broken)));
                }

                clickUpdate(view, "broken.jar");
                DownloadTask failure = awaitLastTask(env);
                awaitTerminal(failure);
                assertEquals(DownloadTaskState.FAILED, failure.state());
                assertEquals(2, env.home.inspectRequests.size());
                assertTrue(statusLabel(view).getText().contains(
                        UiText.tr("instances.manage.mods.updateFailed",
                                failure.snapshot().failureMessage())));
                assertFalse(updateButton(view, "broken.jar").isDisabled());
                assertEquals(0, taskListenerCount(failure));
                assertEquals("old-broken", Files.readString(mods.resolve("broken.jar")));
                onFxThread(() -> {
                    view.dispose();
                    return null;
                });
            }
        }
    }

    @Test
    void unboundHomeViewModelDisablesUpdatesAndShowsExistingError() throws Exception {
        byte[] content = "unbound-new".getBytes(StandardCharsets.UTF_8);
        Path game = tempDirectory.resolve("game-unbound");
        Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
        Files.writeString(mods.resolve("old.jar"), "old-unbound");
        ModFile latest = modFile("http://127.0.0.1:1/new.jar", "new.jar", content);
        InstanceDetails details = realDetails(game, "target", VersionIsolationMode.FULL);
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("unbound-data"), game))) {
            backend.start();
            GatedFrontendServices services = new GatedFrontendServices(backend);
            TestHomeViewModel home = new TestHomeViewModel(services);
            try {
                ManageInstancesView view = onFxThread(() ->
                        new ManageInstancesView(home, game, "target"));
                completeLatestInspect(home, details);
                completeLatestUpdates(home,
                        List.of(updateAvailable("old.jar", latest)));

                assertFalse(home.hasModUpdateBinding());
                ModUpdateRequest request = request(game, "target",
                        VersionIsolationMode.FULL, "old.jar", latest);
                assertTrue(home.activeModUpdate(request).isEmpty());
                assertNull(home.startModUpdate(request));
                assertTrue(updateButton(view, "old.jar").isDisabled());
                assertTrue(statusLabel(view).getText().contains(
                        UiText.tr("instances.manage.mods.updateFailed",
                                UiText.tr("error.unknown"))));
                onFxThread(() -> {
                    view.dispose();
                    return null;
                });
            } finally {
                services.shutdown();
            }
        }
    }

    @Test
    void displayedTargetWinsOverGlobalSettingChangesWithSyncReentry() throws Exception {
        byte[] content = "target-new".getBytes(StandardCharsets.UTF_8);
        try (TestServer server = new TestServer()) {
            server.serve("/new.jar", content);
            server.start();
            Path gameA = tempDirectory.resolve("game-target-a");
            Path gameB = tempDirectory.resolve("game-target-b");
            Path modsA = modsDirectory(gameA, "target", VersionIsolationMode.NONE);
            Files.writeString(modsA.resolve("old.jar"), "old-target");
            ModFile latest = modFile(server.base() + "/new.jar", "new.jar", content);
            InstanceDetails shown = realDetails(gameA, "target", VersionIsolationMode.NONE);
            List<InstanceModUpdate> updates = List.of(updateAvailable("old.jar", latest));
            try (TestEnv env = openEnv("target-wins", gameA,
                    VersionIsolationMode.NONE, "target")) {
                ManageInstancesView view = openView(env, gameA, "target", shown, updates);
                onFxThread(() -> {
                    env.settings.setSelectedInstanceId("other");
                    env.settings.setGameDirectory(gameB);
                    env.settings.setFullVersionIsolation(true);
                    return null;
                });

                CamlButton button = updateButton(view, "old.jar");
                AtomicInteger reentries = new AtomicInteger();
                onFxThread(() -> {
                    button.disabledProperty().addListener((observable, before, after) -> {
                        if (after && reentries.getAndIncrement() == 0) {
                            button.getOnAction().handle(new ActionEvent(button, button));
                        }
                    });
                    return null;
                });
                clickUpdate(view);
                DownloadTask task = awaitSingleDownloadTask(env);
                awaitTerminal(task);

                assertEquals(1, reentries.get());
                assertEquals(1, onFxThread(() -> env.downloads.downloadTasks().size()));
                assertEquals(1, server.count("/new.jar"));
                assertEquals("target-new", Files.readString(modsA.resolve("new.jar")));
                assertFalse(Files.exists(gameB.resolve("mods/new.jar")));
                assertFalse(Files.exists(gameA.resolve("versions/target/mods/new.jar")));
                onFxThread(() -> {
                    view.dispose();
                    return null;
                });
            }
        }
    }

    @Test
    void lateOldInspectAndUpdateListsCannotOverwriteNewGeneration() throws Exception {
        Path game = tempDirectory.resolve("game-generation");
        Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
        Files.writeString(mods.resolve("old.jar"), "old-generation");
        InstanceDetails details = realDetails(game, "target", VersionIsolationMode.FULL);
        ModFile latest = modFile("http://127.0.0.1:1/new.jar", "new.jar",
                "generation".getBytes(StandardCharsets.UTF_8));
        List<InstanceModUpdate> updates = List.of(updateAvailable("old.jar", latest));
        try (TestEnv env = openEnv("generation", game,
                VersionIsolationMode.FULL, "target")) {
            ManageInstancesView view = onFxThread(() ->
                    new ManageInstancesView(env.home, game, "target"));
            onFxThread(() -> {
                invokeLoadInstance(view);
                return null;
            });

            onFxThread(() -> {
                env.home.completeInspect(0, details);
                return null;
            });
            assertTrue(modRows(view).isEmpty());

            completeLatestInspect(env, details);
            int staleUpdateIndex = env.home.updateRequests.size() - 1;
            onFxThread(() -> {
                invokeLoadInstance(view);
                return null;
            });
            onFxThread(() -> {
                env.home.completeUpdates(staleUpdateIndex, updates);
                return null;
            });
            assertTrue(updateButton(view, "old.jar").isDisabled());

            completeLatestInspect(env, details);
            completeLatestUpdates(env, updates);
            assertEquals(1, modRows(view).size());
            assertFalse(updateButton(view, "old.jar").isDisabled());
            onFxThread(() -> {
                view.dispose();
                return null;
            });
        }
    }

    @Test
    void toggleAndIconQueryLifecycleRemainsIndependent() throws Exception {
        Path game = tempDirectory.resolve("game-toggle");
        Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
        Files.writeString(mods.resolve("old.jar"), "old-toggle");
        ModFile latest = modFile("http://127.0.0.1:1/new.jar", "new.jar",
                "toggle".getBytes(StandardCharsets.UTF_8));
        InstanceDetails details = realDetails(game, "target", VersionIsolationMode.FULL);
        try (TestEnv env = openEnv("toggle", game,
                VersionIsolationMode.FULL, "target")) {
            ManageInstancesView view = openView(env, game, "target", details,
                    List.of(updateAvailable("old.jar", latest)));
            assertFalse(updateButton(view, "old.jar").isDisabled());
            assertEquals(1, env.home.iconHandles.size());
            AsyncTaskHandle<byte[]> iconHandle = env.home.iconHandles.getFirst();
            assertFalse(iconHandle.isCancelled());

            ToggleButton toggle = onFxThread(() ->
                    findToggle((Node) readField(view, "modsList")));
            onFxThread(() -> {
                toggle.fire();
                return null;
            });
            assertTrue(env.home.toggleCompleted.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals(1, env.home.setDisabledCalls.get());
            assertFalse(updateButton(view, "old.jar").isDisabled());
            onFxThread(() -> {
                view.dispose();
                return null;
            });
            assertTrue(iconHandle.isCancelled());

            ManageInstancesView pendingView = onFxThread(() ->
                    new ManageInstancesView(env.home, game, "target"));
            completeLatestInspect(env, details);
            AsyncTaskHandle<List<InstanceModUpdate>> pendingCheck =
                    env.home.lastUpdateHandle();
            assertNotNull(pendingCheck);
            assertFalse(pendingCheck.isCancelled());
            onFxThread(() -> {
                pendingView.dispose();
                return null;
            });
            assertTrue(pendingCheck.isCancelled());
        }
    }

    @Test
    void queryUsesFrozenDisplayedTargetWhenConfiguredIsolationChanges() throws Exception {
        Path game = tempDirectory.resolve("game-query-frozen");
        Path rootMods = modsDirectory(game, "target", VersionIsolationMode.NONE);
        Path versionMods = modsDirectory(game, "target", VersionIsolationMode.FULL);
        Files.writeString(rootMods.resolve("old.jar"), "root-old");
        Files.writeString(versionMods.resolve("old.jar"), "version-old");
        ModFile latest = modFile("http://127.0.0.1:1/new.jar", "new.jar",
                "query-frozen".getBytes(StandardCharsets.UTF_8));
        InstanceDetails shown = realDetails(game, "target", VersionIsolationMode.NONE);
        try (TestEnv env = openEnv("query-frozen", game,
                VersionIsolationMode.NONE, "target")) {
            ManageInstancesView view = onFxThread(() ->
                    new ManageInstancesView(env.home, game, "target"));
            onFxThread(() -> {
                env.settings.setFullVersionIsolation(true);
                return null;
            });
            new SettingsService(tempDirectory.resolve("data-query-frozen"))
                    .setVersionIsolationMode(VersionIsolationMode.FULL);

            completeLatestInspect(env, shown);
            ContentInstallTarget expected = new ContentInstallTarget(
                    game, "target", VersionIsolationMode.NONE);
            assertEquals(List.of(expected), env.home.queryTargets);
            assertEquals(List.of(expected), env.home.iconTargets);
            assertEquals(0, env.home.legacyCalls.get());
            completeLatestUpdates(env, List.of(updateAvailable("old.jar", latest)));
            onFxThread(() -> {
                view.dispose();
                return null;
            });
        }
    }

    @Test
    void disposedPageCancelsPendingQueryAndKeepsNoObservers() throws Exception {
        Path game = tempDirectory.resolve("game-dispose-query");
        Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
        Files.writeString(mods.resolve("old.jar"), "old-dispose-query");
        InstanceDetails details = realDetails(game, "target", VersionIsolationMode.FULL);
        ModFile latest = modFile("http://127.0.0.1:1/new.jar", "new.jar",
                "dispose-query".getBytes(StandardCharsets.UTF_8));
        List<InstanceModUpdate> updates = List.of(updateAvailable("old.jar", latest));
        try (TestEnv env = openEnv("dispose-query", game,
                VersionIsolationMode.FULL, "target")) {
            ManageInstancesView view = onFxThread(() ->
                    new ManageInstancesView(env.home, game, "target"));
            completeLatestInspect(env, details);
            assertEquals(1, env.home.updateRequests.size());
            assertNotNull(env.home.lastUpdateHandle());
            CamlButton button = updateButton(view, "old.jar");
            assertTrue(button.isDisabled());
            onFxThread(() -> {
                view.dispose();
                return null;
            });
            assertTrue(env.home.lastUpdateHandle().isCancelled());
            assertTrue(updateObservations(view).isEmpty());
            assertTrue(modRows(view).isEmpty());
            assertTrue(button.isDisabled());
            assertEquals(0, env.home.legacyCalls.get());
        }
    }

    @Test
    void fileOperationsUseDisplayedTargetWhenBackendIsolationChanges() throws Exception {
        Path game = tempDirectory.resolve("game-file-target");
        Path rootMods = modsDirectory(game, "target", VersionIsolationMode.NONE);
        Path versionMods = modsDirectory(game, "target", VersionIsolationMode.FULL);
        Files.writeString(rootMods.resolve("old.jar"), "root-old");
        Files.writeString(versionMods.resolve("old.jar"), "version-old");
        ModFile latest = modFile("http://127.0.0.1:1/new.jar", "new.jar",
                "file-target".getBytes(StandardCharsets.UTF_8));
        InstanceDetails shown = realDetails(game, "target", VersionIsolationMode.NONE);
        ContentInstallTarget expected = new ContentInstallTarget(
                game, "target", VersionIsolationMode.NONE);
        try (TestEnv env = openEnv("file-target", game,
                VersionIsolationMode.NONE, "target")) {
            ManageInstancesView view = openView(env, game, "target", shown,
                    List.of(updateAvailable("old.jar", latest)));
            assertEquals(List.of(expected), env.home.iconTargets);

            new SettingsService(tempDirectory.resolve("data-file-target"))
                    .setVersionIsolationMode(VersionIsolationMode.FULL);
            onFxThread(() -> {
                env.settings.setFullVersionIsolation(true);
                return null;
            });

            ToggleButton toggle = onFxThread(() ->
                    findToggle((Node) readField(view, "modsList")));
            onFxThread(() -> {
                toggle.fire();
                return null;
            });
            assertTrue(env.home.toggleCompleted.await(5, TimeUnit.SECONDS));
            onFxThread(() -> null);
            assertEquals(List.of(expected), env.home.toggleTargets);
            assertFalse(Files.exists(rootMods.resolve("old.jar")));
            assertTrue(Files.isRegularFile(rootMods.resolve("old.jar.disabled")));
            assertEquals("version-old", Files.readString(versionMods.resolve("old.jar")));

            CamlButton openButton = (CamlButton) readField(view, "openFolderButton");
            onFxThread(() -> {
                openButton.fire();
                return null;
            });
            assertEquals(List.of(expected), env.home.openFolderTargets);
            assertEquals(List.of("mods"), env.home.openFolderDirectories);
            assertEquals(0, env.home.legacyCalls.get());
            onFxThread(() -> {
                view.dispose();
                return null;
            });
        }
    }

    @Test
    void reopenAfterUpdateSuccessBeforeInspectReturnsReloadsDetails() throws Exception {
        byte[] content = "reopen-inspect-new".getBytes(StandardCharsets.UTF_8);
        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serve("/new.jar", content);
            server.start();
            Path game = tempDirectory.resolve("game-reopen-inspect");
            Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
            Files.writeString(mods.resolve("old.jar"), "old-reopen-inspect");
            ModFile latest = modFile(server.base() + "/new.jar", "new.jar", content);
            InstanceDetails staleDetails = realDetails(game, "target", VersionIsolationMode.FULL);
            List<InstanceModUpdate> staleUpdates = List.of(updateAvailable("old.jar", latest));
            try (TestEnv env = openEnv("reopen-inspect", game,
                    VersionIsolationMode.FULL, "target")) {
                env.services.runDownload("blocker", () -> {
                    blockerEntered.countDown();
                    if (!releaseBlocker.await(15, TimeUnit.SECONDS)) {
                        throw new IOException("blocker timeout");
                    }
                    return null;
                }, null, null);
                assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

                ManageInstancesView first = openView(env, game, "target",
                        staleDetails, staleUpdates);
                int baselineUpdates = env.home.updateRequests.size();
                clickUpdate(first);
                DownloadTask task = awaitSingleDownloadTask(env);
                assertEquals(DownloadTaskState.QUEUED, task.state());
                onFxThread(() -> {
                    first.dispose();
                    return null;
                });

                ManageInstancesView reopened = onFxThread(() ->
                        new ManageInstancesView(env.home, game, "target"));
                int inspectRequests = env.home.inspectRequests.size();
                releaseBlocker.countDown();
                awaitTerminal(task);
                assertEquals(DownloadTaskState.SUCCEEDED, task.state());

                completeLatestInspect(env, staleDetails);
                assertEquals(inspectRequests + 1, env.home.inspectRequests.size());
                assertEquals(baselineUpdates, env.home.updateRequests.size());
                assertTrue(modRows(reopened).isEmpty());

                InstanceDetails fresh = realDetails(game, "target", VersionIsolationMode.FULL);
                completeLatestInspect(env, fresh);
                completeLatestUpdates(env, List.of());
                assertEquals(1, modRows(reopened).size());
                assertTrue(updateButton(reopened, "new.jar").isDisabled());
                assertEquals(1, onFxThread(() -> env.downloads.downloadTasks().size()));
                assertEquals(1, server.count("/new.jar"));
                onFxThread(() -> {
                    reopened.dispose();
                    return null;
                });
            }
        } finally {
            releaseBlocker.countDown();
        }
    }

    @Test
    void reopenAfterUpdateSuccessBeforeQueryReturnsReloadsDetails() throws Exception {
        byte[] content = "reopen-query-new".getBytes(StandardCharsets.UTF_8);
        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serve("/new.jar", content);
            server.start();
            Path game = tempDirectory.resolve("game-reopen-query");
            Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
            Files.writeString(mods.resolve("old.jar"), "old-reopen-query");
            ModFile latest = modFile(server.base() + "/new.jar", "new.jar", content);
            InstanceDetails staleDetails = realDetails(game, "target", VersionIsolationMode.FULL);
            List<InstanceModUpdate> staleUpdates = List.of(updateAvailable("old.jar", latest));
            try (TestEnv env = openEnv("reopen-query", game,
                    VersionIsolationMode.FULL, "target")) {
                env.services.runDownload("blocker", () -> {
                    blockerEntered.countDown();
                    if (!releaseBlocker.await(15, TimeUnit.SECONDS)) {
                        throw new IOException("blocker timeout");
                    }
                    return null;
                }, null, null);
                assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

                ManageInstancesView first = openView(env, game, "target",
                        staleDetails, staleUpdates);
                int baselineUpdates = env.home.updateRequests.size();
                clickUpdate(first);
                DownloadTask task = awaitSingleDownloadTask(env);
                assertEquals(DownloadTaskState.QUEUED, task.state());
                onFxThread(() -> {
                    first.dispose();
                    return null;
                });

                ManageInstancesView reopened = onFxThread(() ->
                        new ManageInstancesView(env.home, game, "target"));
                completeLatestInspect(env, staleDetails);
                assertEquals(baselineUpdates + 1, env.home.updateRequests.size());
                assertTrue(updateButton(reopened, "old.jar").isDisabled());

                int inspectRequests = env.home.inspectRequests.size();
                releaseBlocker.countDown();
                awaitTerminal(task);
                assertEquals(DownloadTaskState.SUCCEEDED, task.state());

                completeLatestUpdates(env, staleUpdates);
                assertEquals(inspectRequests + 1, env.home.inspectRequests.size());
                assertTrue(updateButton(reopened, "old.jar").isDisabled());

                InstanceDetails fresh = realDetails(game, "target", VersionIsolationMode.FULL);
                completeLatestInspect(env, fresh);
                completeLatestUpdates(env, List.of());
                assertTrue(updateButton(reopened, "new.jar").isDisabled());
                assertEquals(1, onFxThread(() -> env.downloads.downloadTasks().size()));
                assertEquals(1, server.count("/new.jar"));
                onFxThread(() -> {
                    reopened.dispose();
                    return null;
                });
            }
        } finally {
            releaseBlocker.countDown();
        }
    }

    @Test
    void reopenAfterUpdateSuccessBeforeInspectFailureReloadsDetails() throws Exception {
        byte[] content = "inspect-failure-new".getBytes(StandardCharsets.UTF_8);
        try (TestServer server = new TestServer()) {
            server.serve("/new.jar", content);
            server.start();
            Path game = tempDirectory.resolve("game-inspect-failure-reload");
            Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
            Files.writeString(mods.resolve("old.jar"), "old-inspect-failure-reload");
            ModFile latest = modFile(server.base() + "/new.jar", "new.jar", content);
            try (TestEnv env = openEnv("inspect-failure-reload", game,
                    VersionIsolationMode.FULL, "target")) {
                ManageInstancesView view = onFxThread(() ->
                        new ManageInstancesView(env.home, game, "target"));
                assertEquals(1, env.home.inspectRequests.size());
                long generationBefore = env.home.modUpdateGeneration(game, "target");

                ModUpdateRequest request = request(game, "target",
                        VersionIsolationMode.FULL, "old.jar", latest);
                DownloadTask task = onFxThread(() -> env.home.startModUpdate(request));
                assertNotNull(task);
                awaitTerminal(task);
                assertEquals(DownloadTaskState.SUCCEEDED, task.state());
                assertEquals(generationBefore + 1,
                        env.home.modUpdateGeneration(game, "target"));

                onFxThread(() -> {
                    env.home.completeInspectError(0, "obsolete");
                    return null;
                });
                assertEquals(2, env.home.inspectRequests.size());
                assertEquals(UiText.tr("instances.manage.mods.scanning"),
                        statusLabel(view).getText());
                assertFalse(statusLabel(view).getText().contains("obsolete"));

                InstanceDetails fresh = realDetails(
                        game, "target", VersionIsolationMode.FULL);
                completeLatestInspect(env, fresh);
                completeLatestUpdates(env, List.of());
                assertEquals(1, modRows(view).size());
                assertNotNull(modRows(view).get("new.jar"));
                assertNull(modRows(view).get("old.jar"));
                assertTrue(updateButton(view, "new.jar").isDisabled());
                assertEquals(1, onFxThread(() -> env.downloads.downloadTasks().size()));
                assertEquals(1, server.count("/new.jar"));

                onFxThread(() -> {
                    view.dispose();
                    return null;
                });
                assertTrue(updateObservations(view).isEmpty());
                assertTrue(activeModUpdates(env.downloads).isEmpty());
                assertEquals(0, taskListenerCount(task));
            }
        }
    }

    @Test
    void inspectFailureWithoutUpdateGenerationChangeShowsErrorOnce() throws Exception {
        Path game = tempDirectory.resolve("game-inspect-failure");
        Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
        Files.writeString(mods.resolve("old.jar"), "old-inspect-failure");
        try (TestEnv env = openEnv("inspect-failure", game,
                VersionIsolationMode.FULL, "target")) {
            ManageInstancesView view = onFxThread(() ->
                    new ManageInstancesView(env.home, game, "target"));
            assertEquals(1, env.home.inspectRequests.size());

            onFxThread(() -> {
                env.home.completeInspectError(0, "real failure");
                return null;
            });
            assertEquals(1, env.home.inspectRequests.size());
            assertEquals(UiText.tr("instances.manage.mods.scanFailed", "real failure"),
                    statusLabel(view).getText());
            assertTrue(updateObservations(view).isEmpty());
            onFxThread(() -> {
                view.dispose();
                return null;
            });
        }
    }

    @Test
    void lateInspectFailureAfterDisposeDoesNotMutatePage() throws Exception {
        Path game = tempDirectory.resolve("game-inspect-failure-dispose");
        Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
        Files.writeString(mods.resolve("old.jar"), "old-inspect-failure-dispose");
        try (TestEnv env = openEnv("inspect-failure-dispose", game,
                VersionIsolationMode.FULL, "target")) {
            ManageInstancesView view = onFxThread(() ->
                    new ManageInstancesView(env.home, game, "target"));
            String beforeDispose = statusLabel(view).getText();
            onFxThread(() -> {
                view.dispose();
                return null;
            });
            onFxThread(() -> {
                env.home.deliverInspectError(0, "late");
                return null;
            });

            assertEquals(1, env.home.inspectRequests.size());
            assertEquals(beforeDispose, statusLabel(view).getText());
            assertTrue(modRows(view).isEmpty());
            assertTrue(updateObservations(view).isEmpty());
        }
    }

    @Test
    void staleInspectFailureDoesNotInterruptNewerGeneration() throws Exception {
        Path game = tempDirectory.resolve("game-inspect-failure-generation");
        Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
        Files.writeString(mods.resolve("old.jar"), "old-inspect-failure-generation");
        InstanceDetails details = realDetails(game, "target", VersionIsolationMode.FULL);
        try (TestEnv env = openEnv("inspect-failure-generation", game,
                VersionIsolationMode.FULL, "target")) {
            ManageInstancesView view = onFxThread(() ->
                    new ManageInstancesView(env.home, game, "target"));
            onFxThread(() -> {
                invokeLoadInstance(view);
                return null;
            });
            assertEquals(2, env.home.inspectRequests.size());
            String beforeFailure = statusLabel(view).getText();

            onFxThread(() -> {
                env.home.deliverInspectError(0, "stale");
                return null;
            });
            assertEquals(2, env.home.inspectRequests.size());
            assertEquals(beforeFailure, statusLabel(view).getText());

            completeLatestInspect(env, details);
            completeLatestUpdates(env, List.of());
            assertEquals(1, modRows(view).size());
            assertTrue(updateButton(view, "old.jar").isDisabled());
            onFxThread(() -> {
                view.dispose();
                return null;
            });
        }
    }

    @Test
    void failedAndCancelledUpdatesDoNotAdvanceSuccessGeneration() throws Exception {
        Path game = tempDirectory.resolve("game-unsuccessful-generation");
        Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
        Files.writeString(mods.resolve("old.jar"), "old-unsuccessful-generation");
        try (TestEnv env = openEnv("unsuccessful-generation", game,
                VersionIsolationMode.FULL, "target")) {
            long baseline = env.home.modUpdateGeneration(game, "target");
            ModUpdateRequest failedRequest = request(game, "target",
                    VersionIsolationMode.FULL, "old.jar",
                    modFileWithoutUri("failed-new.jar"));
            DownloadTask failed = onFxThread(() ->
                    env.home.startModUpdate(failedRequest));
            assertNotNull(failed);
            awaitTerminal(failed);
            assertEquals(DownloadTaskState.FAILED, failed.state());
            assertEquals(baseline, env.home.modUpdateGeneration(game, "target"));

            CountDownLatch blockerEntered = new CountDownLatch(1);
            CountDownLatch releaseBlocker = new CountDownLatch(1);
            try {
                env.services.runDownload("blocker", () -> {
                    blockerEntered.countDown();
                    if (!releaseBlocker.await(15, TimeUnit.SECONDS)) {
                        throw new IOException("blocker timeout");
                    }
                    return null;
                }, null, null);
                assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

                ModUpdateRequest cancelledRequest = request(game, "target",
                        VersionIsolationMode.FULL, "old.jar",
                        modFileWithoutUri("cancelled-new.jar"));
                DownloadTask cancelled = onFxThread(() ->
                        env.home.startModUpdate(cancelledRequest));
                assertNotNull(cancelled);
                assertEquals(DownloadTaskState.QUEUED, cancelled.state());
                assertTrue(onFxThread(cancelled::cancel));
                awaitTerminal(cancelled);
                assertEquals(DownloadTaskState.CANCELLED, cancelled.state());
                assertEquals(baseline, env.home.modUpdateGeneration(game, "target"));
            } finally {
                releaseBlocker.countDown();
            }
            assertTrue(activeModUpdates(env.downloads).isEmpty());
        }
    }

    @Test
    void mismatchedInstanceDetailsRejectAllOperations() throws Exception {
        Path gameA = tempDirectory.resolve("game-identity-a");
        Path gameB = tempDirectory.resolve("game-identity-b");
        Path versionA = gameA.resolve("versions").resolve("target");
        Files.createDirectories(versionA.resolve("mods"));
        Files.writeString(versionA.resolve("mods/old.jar"), "own");
        Files.createDirectories(gameB.resolve("versions").resolve("target").resolve("mods"));
        Files.writeString(gameB.resolve("versions/target/mods/old.jar"), "other");

        InstanceDetails valid = realDetails(gameA, "target", VersionIsolationMode.FULL);
        InstanceDetails wrongRoot = realDetails(gameB, "target", VersionIsolationMode.FULL);
        InstanceDetails wrongMods = new InstanceDetails(
                valid.instanceId(), valid.versionDirectory(), valid.gameDataDirectory(),
                gameA.resolve("other").resolve("mods"), valid.mods(),
                valid.resourcePacksDirectory(), valid.resourcePacks(),
                valid.savesDirectory(), valid.saves());
        InstanceDetails wrongVersion = new InstanceDetails(
                valid.instanceId(), gameA.resolve("versions").resolve("other"),
                valid.gameDataDirectory(), valid.modsDirectory(), valid.mods(),
                valid.resourcePacksDirectory(), valid.resourcePacks(),
                valid.savesDirectory(), valid.saves());
        InstanceDetails wrongInstance = new InstanceDetails(
                "other", valid.versionDirectory(), valid.gameDataDirectory(),
                valid.modsDirectory(), valid.mods(), valid.resourcePacksDirectory(),
                valid.resourcePacks(), valid.savesDirectory(), valid.saves());

        try (TestEnv env = openEnv("identity", gameA, VersionIsolationMode.FULL, "target")) {
            ManageInstancesView view = onFxThread(() ->
                    new ManageInstancesView(env.home, gameA, "target"));
            completeLatestInspect(env, wrongRoot);
            assertTrue(modRows(view).isEmpty());
            assertTrue(env.home.updateRequests.isEmpty());
            assertTrue(env.home.iconTargets.isEmpty());
            assertTrue(((CamlButton) readField(view, "openFolderButton")).isDisabled());
            assertTrue(statusLabel(view).getText().contains(
                    UiText.tr("instances.manage.mods.scanFailed", UiText.tr("error.unknown"))));

            onFxThread(() -> {
                invokeLoadInstance(view);
                return null;
            });
            completeLatestInspect(env, wrongMods);
            assertTrue(modRows(view).isEmpty());
            assertTrue(env.home.updateRequests.isEmpty());

            onFxThread(() -> {
                invokeLoadInstance(view);
                return null;
            });
            completeLatestInspect(env, wrongVersion);
            assertTrue(modRows(view).isEmpty());
            assertTrue(env.home.updateRequests.isEmpty());

            onFxThread(() -> {
                invokeLoadInstance(view);
                return null;
            });
            completeLatestInspect(env, wrongInstance);
            assertTrue(modRows(view).isEmpty());
            assertTrue(env.home.updateRequests.isEmpty());
            assertEquals(0, env.home.legacyCalls.get());
            onFxThread(() -> {
                view.dispose();
                return null;
            });
        }
    }

    @Test
    void mainShutdownClearsManagedIndexAndCompletedUpdateWritesRealFile() throws Exception {
        byte[] content = "main-new".getBytes(StandardCharsets.UTF_8);
        CountDownLatch runningStarted = new CountDownLatch(1);
        CountDownLatch releaseRunning = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serve("/ok.jar", content);
            server.serveBlocked("/run.jar", "run-content".getBytes(StandardCharsets.UTF_8),
                    runningStarted, releaseRunning);
            server.serve("/queued.jar", "queued-content".getBytes(StandardCharsets.UTF_8));
            server.start();
            Path game = tempDirectory.resolve("game-main");
            Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
            Files.writeString(mods.resolve("old.jar"), "old-main");
            Files.writeString(mods.resolve("old-run.jar"), "old-run");
            Files.writeString(mods.resolve("old-queued.jar"), "old-queued");
            LaunchSettings settings = new LaunchSettings(2048, game, true, "target",
                    JavaSelectionMode.AUTO, null, false, "");
            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                    tempDirectory.resolve("main-data"), game))) {
                backend.start();
                MainViewModel main = new MainViewModel(backend, settings, List.of());
                boolean shutDown = false;
                try {
                    ModUpdateRequest successRequest = request(game, "target",
                            VersionIsolationMode.FULL, "old.jar",
                            modFile(server.base() + "/ok.jar", "new.jar", content));
                    DownloadTask success = onFxThread(() ->
                            main.homeViewModel().startModUpdate(successRequest));
                    assertNotNull(success);
                    awaitTerminal(success);
                    assertEquals(DownloadTaskState.SUCCEEDED, success.state());
                    assertEquals("main-new", Files.readString(mods.resolve("new.jar")));
                    assertEquals(1, onFxThread(() ->
                            main.downloadsViewModel().downloadTasks().size()));

                    ModUpdateRequest runningRequest = request(game, "target",
                            VersionIsolationMode.FULL, "old-run.jar",
                            modFile(server.base() + "/run.jar", "new-run.jar",
                                    "run-content".getBytes(StandardCharsets.UTF_8)));
                    ModUpdateRequest queuedRequest = request(game, "target",
                            VersionIsolationMode.FULL, "old-queued.jar",
                            modFile(server.base() + "/queued.jar", "new-queued.jar",
                                    "queued-content".getBytes(StandardCharsets.UTF_8)));
                    DownloadTask running = onFxThread(() ->
                            main.homeViewModel().startModUpdate(runningRequest));
                    assertTrue(runningStarted.await(5, TimeUnit.SECONDS));
                    DownloadTask queued = onFxThread(() ->
                            main.homeViewModel().startModUpdate(queuedRequest));
                    assertEquals(DownloadTaskState.QUEUED, queued.state());
                    assertEquals(3, onFxThread(() ->
                            main.downloadsViewModel().downloadTasks().size()));

                    main.shutdown();
                    shutDown = true;
                    releaseRunning.countDown();

                    assertEquals(DownloadTaskState.CANCELLED, queued.state());
                    assertTrue(running.state() == DownloadTaskState.CANCELLING
                            || running.state() == DownloadTaskState.CANCELLED);
                    assertTrue(main.homeViewModel().activeModUpdate(runningRequest).isEmpty());
                    assertTrue(main.homeViewModel().activeModUpdate(queuedRequest).isEmpty());
                    assertTrue(activeModUpdates(main.downloadsViewModel()).isEmpty());
                    assertTrue(updateListeners(main.downloadsViewModel()).isEmpty());
                } finally {
                    releaseRunning.countDown();
                    if (!shutDown) {
                        main.shutdown();
                    }
                }
            }
        } finally {
            releaseRunning.countDown();
        }
    }

    @Test
    void c27ClosedUpdatePageDoesNotCancelAndOtherPageEnablesSharedMod() throws Exception {
        byte[] content = "c27-new".getBytes(StandardCharsets.UTF_8);
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch releaseResponse = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serveBlocked("/new.jar", content, requestStarted, releaseResponse);
            server.start();
            Path game = tempDirectory.resolve("game-c27");
            Path mods = Files.createDirectories(game.resolve("mods"));
            Files.writeString(mods.resolve("old.jar"), "c27-old", StandardCharsets.UTF_8);
            Path data = tempDirectory.resolve("data-c27");
            SettingsService settings = new SettingsService(data);
            settings.setVersionIsolationMode(VersionIsolationMode.NONE);
            settings.setModDisabledForDirectory(mods, "old.jar", true);
            ModFile latest = modFile(server.base() + "/new.jar", "new.jar", content);
            ManageInstancesView viewA = null;
            ManageInstancesView viewB = null;
            try (TestEnv env = openEnv("c27", game,
                    VersionIsolationMode.NONE, "A")) {
                InstanceDetails detailsA = env.backend.instances().inspectInstance(game, "A");
                viewA = openView(env, game, "A", detailsA,
                        List.of(updateAvailable("old.jar", latest)));
                clickUpdate(viewA);
                DownloadTask task = awaitSingleDownloadTask(env);
                assertTrue(requestStarted.await(5, TimeUnit.SECONDS));
                assertEquals(DownloadTaskState.RUNNING, task.state());
                disposeOnFx(viewA);
                assertEquals(0, updateObservationCountOnFx(viewA));
                assertFalse(task.isTerminal(), "页面关闭不得取消真实受管更新");

                InstanceDetails detailsB = env.backend.instances().inspectInstance(game, "B");
                viewB = openView(env, game, "B", detailsB, List.of());
                clickToggle(viewB);
                assertTrue(env.home.toggleCompleted.await(5, TimeUnit.SECONDS));
                onFxThread(() -> null);
                assertEquals(1, env.home.setDisabledCalls.get());
                assertEquals("ENABLED", explicitState(data, mods, "old.jar"));
                assertTrue(Files.isRegularFile(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("old.jar.disabled")));

                releaseResponse.countDown();
                awaitTerminal(task);
                assertEquals(DownloadTaskState.FAILED, task.state());
                assertFalse(task.snapshot().failureMessage() == null
                        || task.snapshot().failureMessage().isBlank());
                assertEquals("c27-old",
                        Files.readString(mods.resolve("old.jar"), StandardCharsets.UTF_8));
                assertEquals("ENABLED", explicitState(data, mods, "old.jar"));
                assertNull(explicitState(data, mods, "new.jar"));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar.disabled")));
                assertEquals(List.of("old.jar"), entryNames(mods));
                assertEquals(1, server.count("/new.jar"));
                assertEquals(0, taskListenerCount(task));
                assertEquals(0, activeUpdateCountOnFx(env.downloads));
                assertEquals(0, updateObservationCountOnFx(viewA));
                assertEquals(0, updateObservationCountOnFx(viewB));
                assertEquals(0, lockReferenceCount(mods));
            } finally {
                releaseResponse.countDown();
                disposeOnFx(viewA);
                disposeOnFx(viewB);
            }
        }
    }

    @Test
    void c28RunningUpdateIsRejectedAfterOtherPageDisablesSharedMod() throws Exception {
        byte[] content = "c28-new".getBytes(StandardCharsets.UTF_8);
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch releaseResponse = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serveBlocked("/new.jar", content, requestStarted, releaseResponse);
            server.start();
            Path game = tempDirectory.resolve("game-c28");
            Path mods = Files.createDirectories(game.resolve("mods"));
            Files.writeString(mods.resolve("old.jar"), "c28-old", StandardCharsets.UTF_8);
            Path data = tempDirectory.resolve("data-c28");
            new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);
            ModFile latest = modFile(server.base() + "/new.jar", "new.jar", content);
            ManageInstancesView viewA = null;
            ManageInstancesView viewB = null;
            try (TestEnv env = openEnv("c28", game,
                    VersionIsolationMode.NONE, "A")) {
                InstanceDetails detailsA = env.backend.instances().inspectInstance(game, "A");
                viewA = openView(env, game, "A", detailsA,
                        List.of(updateAvailable("old.jar", latest)));
                clickUpdate(viewA);
                DownloadTask task = awaitSingleDownloadTask(env);
                assertTrue(requestStarted.await(5, TimeUnit.SECONDS));
                assertEquals(DownloadTaskState.RUNNING, task.state());

                InstanceDetails detailsB = env.backend.instances().inspectInstance(game, "B");
                viewB = openView(env, game, "B", detailsB, List.of());
                clickToggle(viewB);
                assertTrue(env.home.toggleCompleted.await(5, TimeUnit.SECONDS));
                onFxThread(() -> null);
                assertTrue(Files.isRegularFile(mods.resolve("old.jar.disabled")));
                assertFalse(Files.exists(mods.resolve("old.jar")));
                assertEquals("DISABLED", explicitState(data, mods, "old.jar"));
                assertFalse(task.isTerminal());

                releaseResponse.countDown();
                awaitTerminal(task);
                assertEquals(DownloadTaskState.FAILED, task.state());
                assertTrue(Files.isRegularFile(mods.resolve("old.jar.disabled")));
                assertEquals("c28-old", Files.readString(
                        mods.resolve("old.jar.disabled"), StandardCharsets.UTF_8));
                assertEquals("DISABLED", explicitState(data, mods, "old.jar"));
                assertFalse(Files.exists(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar.disabled")));
                assertEquals(List.of("old.jar.disabled"), entryNames(mods));
                assertEquals(1, server.count("/new.jar"));
                assertEquals(0, taskListenerCount(task));
                assertEquals(0, activeUpdateCountOnFx(env.downloads));
                assertEquals(0, updateObservationCountOnFx(viewA));
                assertEquals(0, updateObservationCountOnFx(viewB));
                assertEquals(0, lockReferenceCount(mods));
            } finally {
                releaseResponse.countDown();
                disposeOnFx(viewA);
                disposeOnFx(viewB);
            }
        }
    }

    @Test
    void c29QueuedSecondInstanceUpdateDoesNotOverwriteSuccessfulSharedSourceUpdate()
            throws Exception {
        byte[] contentA = "c29-a".getBytes(StandardCharsets.UTF_8);
        byte[] contentB = "c29-b".getBytes(StandardCharsets.UTF_8);
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch releaseResponse = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serveBlocked("/a-new.jar", contentA, requestStarted, releaseResponse);
            server.serve("/b-new.jar", contentB);
            server.start();
            Path game = tempDirectory.resolve("game-c29");
            Path mods = Files.createDirectories(game.resolve("mods"));
            Files.writeString(mods.resolve("old.jar"), "c29-old", StandardCharsets.UTF_8);
            Path data = tempDirectory.resolve("data-c29");
            new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);
            ModFile latestA = modFile(server.base() + "/a-new.jar", "a-new.jar", contentA);
            ModFile latestB = modFile(server.base() + "/b-new.jar", "b-new.jar", contentB);
            ManageInstancesView viewA = null;
            ManageInstancesView viewB = null;
            try (TestEnv env = openEnv("c29", game,
                    VersionIsolationMode.NONE, "A")) {
                InstanceDetails detailsA = env.backend.instances().inspectInstance(game, "A");
                viewA = openView(env, game, "A", detailsA,
                        List.of(updateAvailable("old.jar", latestA)));
                clickUpdate(viewA);
                DownloadTask taskA = awaitSingleDownloadTask(env);
                assertTrue(requestStarted.await(5, TimeUnit.SECONDS));
                assertEquals(DownloadTaskState.RUNNING, taskA.state());
                disposeOnFx(viewA);

                InstanceDetails detailsB = env.backend.instances().inspectInstance(game, "B");
                viewB = openView(env, game, "B", detailsB,
                        List.of(updateAvailable("old.jar", latestB)));
                clickUpdate(viewB);
                DownloadTask taskB = awaitLastTask(env);
                assertEquals(DownloadTaskState.QUEUED, taskB.state(),
                        "单线程 downloadExecutor 下第二个实例任务应排队");
                assertEquals(0, server.count("/b-new.jar"));
                assertEquals(2, activeUpdateCountOnFx(env.downloads));
                assertEquals(List.of("A", "B"), env.home.queryTargets.stream()
                        .map(ContentInstallTarget::instanceId).toList());
                assertEquals(2, env.home.queryTargets.stream().distinct().count());

                releaseResponse.countDown();
                awaitTerminal(taskA);
                awaitTerminal(taskB);
                assertEquals(DownloadTaskState.SUCCEEDED, taskA.state());
                assertEquals(DownloadTaskState.FAILED, taskB.state());
                assertEquals(1, server.count("/a-new.jar"));
                assertEquals(0, server.count("/b-new.jar"));
                assertEquals("c29-a",
                        Files.readString(mods.resolve("a-new.jar"), StandardCharsets.UTF_8));
                assertFalse(Files.exists(mods.resolve("b-new.jar")));
                assertFalse(Files.exists(mods.resolve("old.jar")));
                assertEquals("ENABLED", explicitState(data, mods, "a-new.jar"));
                assertNull(explicitState(data, mods, "b-new.jar"));
                assertNull(explicitState(data, mods, "old.jar"));
                assertEquals(List.of("a-new.jar"), entryNames(mods));
                assertEquals(0, activeUpdateCountOnFx(env.downloads));
                assertEquals(0, updateListenerCountOnFx(env.downloads));
                assertEquals(0, taskListenerCount(taskA));
                assertEquals(0, taskListenerCount(taskB));
                assertEquals(0, updateObservationCountOnFx(viewA));
                assertEquals(0, updateObservationCountOnFx(viewB));
                assertFalse(updateButtonDisabledOnFx(viewB, "old.jar"));
                assertEquals(0, lockReferenceCount(mods));
            } finally {
                releaseResponse.countDown();
                disposeOnFx(viewA);
                disposeOnFx(viewB);
            }
        }
    }

    @Test
    void c30CancelledQueuedSecondInstanceUpdateDoesNotRunOrAffectRunningUpdate()
            throws Exception {
        byte[] contentA = "c30-a".getBytes(StandardCharsets.UTF_8);
        byte[] contentB = "c30-b".getBytes(StandardCharsets.UTF_8);
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch releaseResponse = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serveBlocked("/a-new.jar", contentA, requestStarted, releaseResponse);
            server.serve("/b-new.jar", contentB);
            server.start();
            Path game = tempDirectory.resolve("game-c30");
            Path mods = Files.createDirectories(game.resolve("mods"));
            Files.writeString(mods.resolve("a.jar"), "c30-a-old", StandardCharsets.UTF_8);
            Files.writeString(mods.resolve("old.jar"), "c30-old", StandardCharsets.UTF_8);
            Path data = tempDirectory.resolve("data-c30");
            new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);
            ModFile latestA = modFile(server.base() + "/a-new.jar", "a-new.jar", contentA);
            ModFile latestB = modFile(server.base() + "/b-new.jar", "b-new.jar", contentB);
            ManageInstancesView viewA = null;
            ManageInstancesView viewB = null;
            ManageInstancesView reopenedB = null;
            try (TestEnv env = openEnv("c30", game,
                    VersionIsolationMode.NONE, "A")) {
                InstanceDetails detailsA = env.backend.instances().inspectInstance(game, "A");
                viewA = openView(env, game, "A", detailsA,
                        List.of(updateAvailable("a.jar", latestA)));
                clickUpdate(viewA, "a.jar");
                DownloadTask taskA = awaitSingleDownloadTask(env);
                assertTrue(requestStarted.await(5, TimeUnit.SECONDS));
                assertEquals(DownloadTaskState.RUNNING, taskA.state());
                assertEquals(1, env.services.workInvocationCount(taskA),
                        "A 进入 HTTP 时工作体应恰好调用一次");
                assertFalse(taskA.isCancellationRequested());

                InstanceDetails detailsB = env.backend.instances().inspectInstance(game, "B");
                viewB = openView(env, game, "B", detailsB,
                        List.of(updateAvailable("old.jar", latestB)));
                clickUpdate(viewB);
                DownloadTask taskB = awaitLastTask(env);
                assertEquals(DownloadTaskState.QUEUED, taskB.state());
                assertEquals(0, env.services.workInvocationCount(taskB),
                        "B 排队时工作体不得执行");
                AtomicInteger terminalNotifications = new AtomicInteger();
                Runnable terminalListener = terminalNotifications::incrementAndGet;
                taskB.addListener(terminalListener);
                try {
                    assertTrue(onFxThread(taskB::cancel));
                    assertFalse(onFxThread(taskB::cancel));
                    awaitTerminal(taskB);
                    assertEquals(DownloadTaskState.CANCELLED, taskB.state());
                    assertTrue(taskB.isCancellationRequested());
                    assertFalse(taskA.isCancellationRequested());
                    assertEquals(1, terminalNotifications.get(),
                            "B 的终态监听器应恰好执行一次");
                    assertEquals(0, server.count("/b-new.jar"));
                    assertEquals(0, env.services.workInvocationCount(taskB));
                    assertEquals(1, activeUpdateCountOnFx(env.downloads));
                } finally {
                    taskB.removeListener(terminalListener);
                }
                disposeOnFx(viewB);

                reopenedB = openView(env, game, "B", detailsB,
                        List.of(updateAvailable("old.jar", latestB)));
                assertEquals(2, onFxThread(() -> env.downloads.downloadTasks().size()));
                assertEquals(1, activeUpdateCountOnFx(env.downloads));
                assertEquals(0, server.count("/b-new.jar"));
                assertFalse(updateButtonDisabledOnFx(reopenedB, "old.jar"));

                releaseResponse.countDown();
                awaitTerminal(taskA);
                assertEquals(DownloadTaskState.SUCCEEDED, taskA.state());
                assertFalse(taskA.isCancellationRequested());
                CountDownLatch sentinelDone = new CountDownLatch(1);
                env.services.runDownload("c30-sentinel", () -> null,
                        ignored -> sentinelDone.countDown(), null);
                assertTrue(sentinelDone.await(5, TimeUnit.SECONDS),
                        "同 downloadExecutor 哨兵任务必须在超时内完成");
                assertEquals(0, env.services.workInvocationCount(taskB),
                        "排队位置处理完成后 B 工作体仍不得执行");
                assertEquals(0, server.count("/b-new.jar"));
                assertEquals(1, server.count("/a-new.jar"));
                assertEquals("c30-a",
                        Files.readString(mods.resolve("a-new.jar"), StandardCharsets.UTF_8));
                assertEquals("c30-old",
                        Files.readString(mods.resolve("old.jar"), StandardCharsets.UTF_8));
                assertFalse(Files.exists(mods.resolve("b-new.jar")));
                assertEquals("ENABLED", explicitState(data, mods, "a-new.jar"));
                assertEquals(List.of("a-new.jar", "old.jar"), entryNames(mods));
                assertEquals(0, activeUpdateCountOnFx(env.downloads));
                assertEquals(0, updateListenerCountOnFx(env.downloads));
                assertEquals(0, taskListenerCount(taskA));
                assertEquals(0, taskListenerCount(taskB));
                assertEquals(0, updateObservationCountOnFx(viewA));
                assertEquals(0, updateObservationCountOnFx(reopenedB));
                assertEquals(0, lockReferenceCount(mods));
            } finally {
                releaseResponse.countDown();
                disposeOnFx(viewA);
                disposeOnFx(viewB);
                disposeOnFx(reopenedB);
            }
        }
    }

    @Test
    void c31RetryAfterSharedStateConflictUsesFreshTaskAndEnabledState() throws Exception {
        byte[] content = "c31-new".getBytes(StandardCharsets.UTF_8);
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch releaseResponse = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serveBlocked("/new.jar", content, requestStarted, releaseResponse);
            server.start();
            Path game = tempDirectory.resolve("game-c31");
            Path mods = Files.createDirectories(game.resolve("mods"));
            Files.writeString(mods.resolve("old.jar"), "c31-old", StandardCharsets.UTF_8);
            Path data = tempDirectory.resolve("data-c31");
            SettingsService settings = new SettingsService(data);
            settings.setVersionIsolationMode(VersionIsolationMode.NONE);
            settings.setModDisabledForDirectory(mods, "old.jar", true);
            ModFile latest = modFile(server.base() + "/new.jar", "new.jar", content);
            ManageInstancesView viewA = null;
            ManageInstancesView viewB = null;
            ManageInstancesView retryView = null;
            try (TestEnv env = openEnv("c31", game,
                    VersionIsolationMode.NONE, "A")) {
                InstanceDetails detailsA = env.backend.instances().inspectInstance(game, "A");
                viewA = openView(env, game, "A", detailsA,
                        List.of(updateAvailable("old.jar", latest)));
                clickUpdate(viewA);
                DownloadTask failed = awaitSingleDownloadTask(env);
                assertTrue(requestStarted.await(5, TimeUnit.SECONDS));

                InstanceDetails detailsB = env.backend.instances().inspectInstance(game, "B");
                viewB = openView(env, game, "B", detailsB, List.of());
                clickToggle(viewB);
                assertTrue(env.home.toggleCompleted.await(5, TimeUnit.SECONDS));
                onFxThread(() -> null);
                assertEquals("ENABLED", explicitState(data, mods, "old.jar"));

                releaseResponse.countDown();
                awaitTerminal(failed);
                assertEquals(DownloadTaskState.FAILED, failed.state());
                assertEquals("c31-old",
                        Files.readString(mods.resolve("old.jar"), StandardCharsets.UTF_8));

                InstanceDetails afterFailure = env.backend.instances()
                        .inspectInstance(game, "A");
                retryView = openView(env, game, "A", afterFailure,
                        List.of(updateAvailable("old.jar", latest)));
                clickUpdate(retryView);
                DownloadTask retry = awaitLastTask(env);
                assertTrue(retry != failed, "重试不得复用已终态失败任务");
                awaitTerminal(retry);
                assertEquals(DownloadTaskState.SUCCEEDED, retry.state());
                assertEquals(2, onFxThread(() -> env.downloads.downloadTasks().size()));
                assertEquals(2, server.count("/new.jar"));
                assertEquals("c31-new",
                        Files.readString(mods.resolve("new.jar"), StandardCharsets.UTF_8));
                assertFalse(Files.exists(mods.resolve("new.jar.disabled")));
                assertFalse(Files.exists(mods.resolve("old.jar")));
                assertEquals("ENABLED", explicitState(data, mods, "new.jar"));
                assertNull(explicitState(data, mods, "old.jar"));
                assertEquals(List.of("new.jar"), entryNames(mods));

                InstanceDetails afterRetry = env.backend.instances()
                        .inspectInstance(game, "A");
                completeLatestInspect(env, afterRetry);
                if (!env.home.updateRequests.isEmpty()) {
                    completeLatestUpdates(env, List.of());
                }
                assertTrue(updateButtonDisabledOnFx(retryView, "new.jar"));
                assertEquals(0, activeUpdateCountOnFx(env.downloads));
                assertEquals(0, updateObservationCountOnFx(retryView));
                assertEquals(0, lockReferenceCount(mods));
            } finally {
                releaseResponse.countDown();
                disposeOnFx(viewA);
                disposeOnFx(viewB);
                disposeOnFx(retryView);
            }
        }
    }

    @Test
    void c32FullInstancePagesKeepIndependentModsAndDoNotBlockEachOther() throws Exception {
        byte[] content = "c32-new".getBytes(StandardCharsets.UTF_8);
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch releaseResponse = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serveBlocked("/new.jar", content, requestStarted, releaseResponse);
            server.start();
            Path game = tempDirectory.resolve("game-c32");
            Path modsA = modsDirectory(game, "A", VersionIsolationMode.FULL);
            Path modsB = modsDirectory(game, "B", VersionIsolationMode.FULL);
            Path data = tempDirectory.resolve("data-c32");
            Files.writeString(game.resolve("versions/A/A.json"), "{}", StandardCharsets.UTF_8);
            Files.writeString(game.resolve("versions/B/B.json"), "{}", StandardCharsets.UTF_8);
            Files.writeString(modsA.resolve("old.jar"), "c32-a-old", StandardCharsets.UTF_8);
            Files.writeString(modsB.resolve("old.jar"), "c32-b-old", StandardCharsets.UTF_8);
            ModFile latest = modFile(server.base() + "/new.jar", "new.jar", content);
            ManageInstancesView viewA = null;
            ManageInstancesView viewB = null;
            try (TestEnv env = openEnv("c32", game,
                    VersionIsolationMode.FULL, "A")) {
                InstanceDetails detailsA = env.backend.instances().inspectInstance(game, "A");
                InstanceDetails detailsB = env.backend.instances().inspectInstance(game, "B");
                viewA = openView(env, game, "A", detailsA,
                        List.of(updateAvailable("old.jar", latest)));
                viewB = openView(env, game, "B", detailsB, List.of());
                clickUpdate(viewA);
                DownloadTask task = awaitSingleDownloadTask(env);
                assertTrue(requestStarted.await(5, TimeUnit.SECONDS));
                assertEquals(DownloadTaskState.RUNNING, task.state());

                clickToggle(viewB);
                assertTrue(env.home.toggleCompleted.await(5, TimeUnit.SECONDS));
                onFxThread(() -> null);
                assertTrue(Files.isRegularFile(modsB.resolve("old.jar.disabled")));
                assertFalse(Files.exists(modsB.resolve("old.jar")));
                assertEquals("c32-b-old", Files.readString(
                        modsB.resolve("old.jar.disabled"), StandardCharsets.UTF_8));
                assertTrue(Files.isRegularFile(modsA.resolve("old.jar")));
                assertFalse(task.isTerminal(), "FULL 实例 B 的启停不得被实例 A 阻塞");

                releaseResponse.countDown();
                awaitTerminal(task);
                assertEquals(DownloadTaskState.SUCCEEDED, task.state());
                assertEquals("c32-new",
                        Files.readString(modsA.resolve("new.jar"), StandardCharsets.UTF_8));
                assertFalse(Files.exists(modsA.resolve("old.jar")));
                assertEquals(List.of("new.jar"), entryNames(modsA));
                assertEquals(List.of("old.jar.disabled"), entryNames(modsB));
                assertEquals("c32-b-old", Files.readString(
                        modsB.resolve("old.jar.disabled"), StandardCharsets.UTF_8));
                InstanceDetails finalA = env.backend.instances().inspectInstance(game, "A");
                InstanceDetails finalB = env.backend.instances().inspectInstance(game, "B");
                assertEquals(List.of("new.jar"), finalA.mods().stream()
                        .map(InstanceMod::fileName).toList());
                assertEquals(List.of("old.jar"), finalB.mods().stream()
                        .map(InstanceMod::fileName).toList());
                assertFalse(finalB.mods().getFirst().enabled());
                assertTrue(finalA.mods().getFirst().enabled());
                assertEquals(0, lockReferenceCount(modsA));
                assertEquals(0, lockReferenceCount(modsB));
                assertEquals(0, activeUpdateCountOnFx(env.downloads));
                assertEquals(0, taskListenerCount(task));
                assertEquals(1, server.count("/new.jar"));
            } finally {
                releaseResponse.countDown();
                disposeOnFx(viewA);
                disposeOnFx(viewB);
            }
        }
    }

    @Test
    void c33DisposedPageKeepsNoObserversAndOtherPageTracksLateCompletion() throws Exception {
        byte[] content = "c33-new".getBytes(StandardCharsets.UTF_8);
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch releaseResponse = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serveBlocked("/new.jar", content, requestStarted, releaseResponse);
            server.start();
            Path game = tempDirectory.resolve("game-c33");
            Path mods = modsDirectory(game, "target", VersionIsolationMode.FULL);
            Files.writeString(mods.resolve("old.jar"), "c33-old", StandardCharsets.UTF_8);
            ModFile latest = modFile(server.base() + "/new.jar", "new.jar", content);
            ManageInstancesView view1 = null;
            ManageInstancesView view2 = null;
            try (TestEnv env = openEnv("c33", game,
                    VersionIsolationMode.FULL, "target")) {
                InstanceDetails details = env.backend.instances()
                        .inspectInstance(game, "target");
                List<InstanceModUpdate> updates =
                        List.of(updateAvailable("old.jar", latest));
                view1 = openView(env, game, "target", details, updates);
                clickUpdate(view1);
                DownloadTask task = awaitSingleDownloadTask(env);
                assertTrue(requestStarted.await(5, TimeUnit.SECONDS));
                assertEquals(DownloadTaskState.RUNNING, task.state());

                view2 = openView(env, game, "target", details, updates);
                assertEquals(1, updateObservationCountOnFx(view2));
                assertTrue(updateButtonDisabledOnFx(view2, "old.jar"));
                CamlButton disposedButton = updateButtonOnFx(view1, "old.jar");
                disposeOnFx(view1);
                String statusAfterDispose = statusTextOnFx(view1);
                boolean disposedButtonState = buttonDisabledOnFx(disposedButton);
                assertEquals(0, updateObservationCountOnFx(view1));
                assertFalse(task.isTerminal());
                assertEquals(1, updateObservationCountOnFx(view2));
                assertEquals(2, taskListenerCount(task));

                releaseResponse.countDown();
                awaitTerminal(task);
                assertEquals(DownloadTaskState.SUCCEEDED, task.state());
                InstanceDetails after = env.backend.instances()
                        .inspectInstance(game, "target");
                completeLatestInspect(env, after);
                if (!env.home.updateRequests.isEmpty()) {
                    completeLatestUpdates(env, List.of());
                }
                assertEquals(statusAfterDispose, statusTextOnFx(view1));
                assertEquals(disposedButtonState, buttonDisabledOnFx(disposedButton));
                assertEquals(0, updateObservationCountOnFx(view2));
                assertEquals(0, taskListenerCount(task));
                assertEquals(0, activeUpdateCountOnFx(env.downloads));
                assertEquals("c33-new",
                        Files.readString(mods.resolve("new.jar"), StandardCharsets.UTF_8));
                assertFalse(Files.exists(mods.resolve("old.jar")));
                assertEquals(0, lockReferenceCount(mods));
            } finally {
                releaseResponse.countDown();
                disposeOnFx(view1);
                disposeOnFx(view2);
            }
        }
    }

    private TestEnv openEnv(String name, Path game, VersionIsolationMode mode,
                            String selectedInstance) throws Exception {
        LaunchSettings settings = new LaunchSettings(
                2048, game, mode == VersionIsolationMode.FULL, selectedInstance,
                JavaSelectionMode.AUTO, null, false, "");
        CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-" + name), game));
        backend.start();
        GatedFrontendServices services = new GatedFrontendServices(backend);
        DownloadsViewModel downloads = new DownloadsViewModel(services);
        TestHomeViewModel home = new TestHomeViewModel(services);
        home.attachLaunchSettings(settings);
        downloads.bindLaunchSettings(settings);
        home.bindModUpdates(downloads);
        AccountViewModel accounts = new AccountViewModel(services);
        return new TestEnv(backend, services, downloads, home, accounts, settings);
    }

    private ManageInstancesView openView(TestEnv env, Path game, String instance,
                                         InstanceDetails details,
                                         List<InstanceModUpdate> updates) throws Exception {
        ManageInstancesView view = onFxThread(() ->
                new ManageInstancesView(env.home, game, instance));
        completeLatestInspect(env, details);
        if (!env.home.updateRequests.isEmpty()) {
            completeLatestUpdates(env, updates);
        }
        return view;
    }

    private static void completeLatestInspect(TestEnv env, InstanceDetails details)
            throws Exception {
        onFxThread(() -> {
            assertFalse(env.home.inspectRequests.isEmpty());
            env.home.completeInspect(env.home.inspectRequests.size() - 1, details);
            return null;
        });
    }

    private static void completeLatestInspect(TestHomeViewModel home, InstanceDetails details)
            throws Exception {
        onFxThread(() -> {
            assertFalse(home.inspectRequests.isEmpty());
            home.completeInspect(home.inspectRequests.size() - 1, details);
            return null;
        });
    }

    private static void completeLatestUpdates(TestEnv env, List<InstanceModUpdate> updates)
            throws Exception {
        onFxThread(() -> {
            assertFalse(env.home.updateRequests.isEmpty());
            env.home.completeUpdates(env.home.updateRequests.size() - 1, updates);
            return null;
        });
    }

    private static void completeLatestUpdates(TestHomeViewModel home,
                                              List<InstanceModUpdate> updates) throws Exception {
        onFxThread(() -> {
            assertFalse(home.updateRequests.isEmpty());
            home.completeUpdates(home.updateRequests.size() - 1, updates);
            return null;
        });
    }

    private static void clickUpdate(ManageInstancesView view) throws Exception {
        clickUpdate(view, "old.jar");
    }

    private static void clickUpdate(ManageInstancesView view, String fileName) throws Exception {
        onFxThread(() -> {
            CamlButton button = updateButton(view, fileName);
            assertFalse(button.isDisabled());
            button.fire();
            return null;
        });
    }

    private static DownloadTask awaitSingleDownloadTask(TestEnv env) throws Exception {
        DownloadTask task = onFxThread(() -> env.downloads.downloadTasks().getLast());
        assertNotNull(task);
        return task;
    }

    private static DownloadTask awaitLastTask(TestEnv env) throws Exception {
        DownloadTask task = onFxThread(() -> env.downloads.downloadTasks().getLast());
        assertNotNull(task);
        return task;
    }

    private static void awaitTerminal(DownloadTask task) throws Exception {
        CountDownLatch terminal = new CountDownLatch(1);
        Runnable signal = terminal::countDown;
        task.addListener(signal);
        if (task.isTerminal() && Boolean.TRUE.equals(readField(task, "terminalNotified"))) {
            signal.run();
        }
        try {
            assertTrue(terminal.await(30, TimeUnit.SECONDS),
                    () -> "task terminal timeout: " + task.snapshot());
        } finally {
            task.removeListener(signal);
        }
        onFxThread(() -> null);
    }

    private static InstanceDetails realDetails(Path game, String instance,
                                               VersionIsolationMode mode) throws IOException {
        Path version = game.resolve("versions").resolve(instance)
                .toAbsolutePath().normalize();
        Path data = mode == VersionIsolationMode.FULL
                ? version
                : game.toAbsolutePath().normalize();
        Path modsDirectory = data.resolve("mods");
        List<InstanceMod> mods = new ArrayList<>();
        if (Files.isDirectory(modsDirectory)) {
            try (var entries = Files.list(modsDirectory)) {
                for (Path path : entries.filter(Files::isRegularFile).sorted().toList()) {
                    String name = path.getFileName().toString();
                    if (!name.endsWith(".jar") && !name.endsWith(".jar.disabled")) {
                        continue;
                    }
                    boolean enabled = name.endsWith(".jar");
                    String base = enabled ? name : name.substring(0, name.length() - 9);
                    mods.add(new InstanceMod(base, "1.0", Files.size(path), enabled));
                }
            }
        }
        return new InstanceDetails(
                instance,
                version,
                data,
                modsDirectory,
                mods,
                data.resolve("resourcepacks"),
                List.of(),
                data.resolve("saves"),
                List.of());
    }

    private static Path modsDirectory(Path game, String instance, VersionIsolationMode mode)
            throws IOException {
        Path data = mode == VersionIsolationMode.FULL
                ? game.resolve("versions").resolve(instance)
                : game;
        return Files.createDirectories(data.resolve("mods"));
    }

    private static ModUpdateRequest request(Path game, String instance,
                                            VersionIsolationMode mode,
                                            String currentFileName, ModFile latestFile) {
        return new ModUpdateRequest(
                new ContentInstallTarget(game, instance, mode),
                currentFileName,
                latestFile);
    }

    private static InstanceModUpdate updateAvailable(String fileName, ModFile latestFile) {
        return new InstanceModUpdate(fileName, "1.0", "2.0", true, latestFile, null);
    }

    private static ModFile modFile(String url, String fileName, byte[] content) {
        return new ModFile(
                ModSource.MODRINTH,
                "project",
                "version",
                "Test Mod",
                "2.0",
                fileName,
                List.of(URI.create(url)),
                sha1(content),
                "",
                content.length,
                List.of("1.21.4"),
                List.of("fabric"),
                List.of(),
                "",
                1L);
    }

    private static ModFile modFileWithoutUri(String fileName) {
        return new ModFile(
                ModSource.MODRINTH,
                "project",
                "version",
                "Broken Mod",
                "2.0",
                fileName,
                List.of(),
                "0000000000000000000000000000000000000000",
                "",
                0L,
                List.of("1.21.4"),
                List.of("fabric"),
                List.of(),
                "",
                1L);
    }

    private static String sha1(byte[] content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            return HexFormat.of().formatHex(digest.digest(content));
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    private static void clickToggle(ManageInstancesView view) throws Exception {
        onFxThread(() -> {
            ToggleButton toggle = findToggle((Node) readField(view, "modsList"));
            assertNotNull(toggle, "missing mod toggle");
            toggle.fire();
            return null;
        });
    }

    private static void disposeOnFx(ManageInstancesView view) throws Exception {
        if (view != null) {
            onFxThread(() -> {
                view.dispose();
                return null;
            });
        }
    }

    private static List<String> entryNames(Path directory) throws IOException {
        try (var entries = Files.list(directory)) {
            return entries.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    private static String explicitState(Path data, Path modsDirectory, String baseFileName)
            throws IOException {
        Properties properties = new Properties();
        Path settingsFile = data.resolve("settings.properties");
        if (!Files.exists(settingsFile)) {
            return null;
        }
        try (InputStream input = Files.newInputStream(settingsFile)) {
            properties.load(input);
        }
        String raw = properties.getProperty("modStateSnapshot");
        if (raw == null || raw.isBlank()) {
            return null;
        }
        Matcher entry = Pattern.compile(
                "\\{\"modsDirectory\":\"(?:[^\"\\\\]|\\\\.)*\","
                        + "\"baseFileName\":\"([^\"]+)\",\"state\":\"([^\"]+)\"\\}")
                .matcher(raw);
        while (entry.find()) {
            if (baseFileName.equals(entry.group(1))) {
                return entry.group(2);
            }
        }
        return null;
    }

    private static int lockReferenceCount(Path modsDirectory) {
        try {
            Method method = ModDirectoryLock.class.getDeclaredMethod(
                    "referenceCount", Path.class);
            method.setAccessible(true);
            return (Integer) method.invoke(null, modsDirectory);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("无法查询 ModDirectoryLock 引用计数", failure);
        }
    }

    private static CamlButton updateButton(ManageInstancesView view, String fileName) {
        Object row = modRows(view).get(fileName);
        assertNotNull(row, "missing mod row " + fileName);
        return (CamlButton) invokeMethod(row, "updateButton");
    }

    private static CamlButton updateButtonOnFx(ManageInstancesView view, String fileName)
            throws Exception {
        return onFxThread(() -> updateButton(view, fileName));
    }

    private static boolean updateButtonDisabledOnFx(ManageInstancesView view, String fileName)
            throws Exception {
        return onFxThread(() -> updateButton(view, fileName).isDisabled());
    }

    private static boolean buttonDisabledOnFx(ButtonBase button) throws Exception {
        return onFxThread(button::isDisabled);
    }

    private static String statusTextOnFx(ManageInstancesView view) throws Exception {
        return onFxThread(() -> statusLabel(view).getText());
    }

    private static int updateObservationCountOnFx(ManageInstancesView view) throws Exception {
        return onFxThread(() -> updateObservations(view).size());
    }

    private static int activeUpdateCountOnFx(DownloadsViewModel viewModel) throws Exception {
        return onFxThread(() -> activeModUpdates(viewModel).size());
    }

    private static int updateListenerCountOnFx(DownloadsViewModel viewModel) throws Exception {
        return onFxThread(() -> updateListeners(viewModel).size());
    }

    private static Label statusLabel(ManageInstancesView view) {
        return (Label) readField(view, "statusLabel");
    }

    private static Map<?, ?> modRows(ManageInstancesView view) {
        return (Map<?, ?>) readField(view, "modRows");
    }

    private static Map<?, ?> updateObservations(ManageInstancesView view) {
        return (Map<?, ?>) readField(view, "updateObservations");
    }

    private static Map<?, ?> activeModUpdates(DownloadsViewModel viewModel) {
        return (Map<?, ?>) readField(contentDownload(viewModel), "activeModUpdates");
    }

    private static Map<?, ?> updateListeners(DownloadsViewModel viewModel) {
        return (Map<?, ?>) readField(contentDownload(viewModel), "modUpdateListeners");
    }

    private static Object contentDownload(DownloadsViewModel viewModel) {
        return readField(viewModel, "contentDownload");
    }

    private static int taskListenerCount(DownloadTask task) {
        Object listeners = readField(task, "listeners");
        return listeners instanceof Collection<?> collection ? collection.size() : -1;
    }

    private static void invokeLoadInstance(ManageInstancesView view) {
        try {
            Method method = ManageInstancesView.class.getDeclaredMethod("loadInstance");
            method.setAccessible(true);
            method.invoke(view);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private static Object invokeMethod(Object target, String name) {
        try {
            Method method = target.getClass().getDeclaredMethod(name);
            method.setAccessible(true);
            return method.invoke(target);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private static Object readField(Object target, String name) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private static ButtonBase findButton(Node root, String text) {
        if (root instanceof ButtonBase button && text.equals(button.getText())) {
            return button;
        }
        if (root instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                ButtonBase found = findButton(child, text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static StackPane mount(Node node) {
        StackPane host = new StackPane(node);
        new Scene(host, 1000, 800);
        relayout(host);
        return host;
    }

    private static void relayout(Parent host) {
        host.applyCss();
        host.layout();
    }

    private static ToggleButton findToggle(Node root) {
        if (root instanceof ToggleButton toggle) {
            return toggle;
        }
        if (root instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                ToggleButton found = findToggle(child);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static final class TestEnv implements AutoCloseable {
        private final CAMLBackend backend;
        private final GatedFrontendServices services;
        private final DownloadsViewModel downloads;
        private final TestHomeViewModel home;
        private final AccountViewModel accounts;
        private final LaunchSettings settings;
        private boolean closed;

        private TestEnv(CAMLBackend backend, GatedFrontendServices services,
                        DownloadsViewModel downloads, TestHomeViewModel home,
                        AccountViewModel accounts, LaunchSettings settings) {
            this.backend = backend;
            this.services = services;
            this.downloads = downloads;
            this.home = home;
            this.accounts = accounts;
            this.settings = settings;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            services.releaseCancellationExit();
            downloads.disposeModUpdates();
            services.shutdown();
            backend.close();
        }
    }

    private static final class GatedFrontendServices extends FrontendServices {
        private final AtomicBoolean gate = new AtomicBoolean();
        private final CountDownLatch interrupted = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final Map<DownloadTask, AtomicInteger> workCalls = new IdentityHashMap<>();

        private GatedFrontendServices(CAMLBackend backend) {
            super(backend);
        }

        private void holdCancellationExit() {
            gate.set(true);
        }

        private boolean awaitInterrupted() throws InterruptedException {
            return interrupted.await(5, TimeUnit.SECONDS);
        }

        private void releaseCancellationExit() {
            release.countDown();
        }

        private void recordWorkInvocation(DownloadTask task) {
            synchronized (workCalls) {
                workCalls.computeIfAbsent(task, ignored -> new AtomicInteger()).incrementAndGet();
            }
        }

        private int workInvocationCount(DownloadTask task) {
            synchronized (workCalls) {
                AtomicInteger count = workCalls.get(task);
                return count == null ? 0 : count.get();
            }
        }

        @Override
        public <T> DownloadTask startManagedDownload(
                DownloadTask.Managed managed, String operation, IoSupplier<T> supplier,
                Consumer<T> onSuccess, Consumer<String> onError,
                Consumer<DownloadTask> onStarted, Consumer<DownloadTask> register) {
            DownloadTask task = managed.task();
            IoSupplier<T> effective = supplier;
            if (gate.get()) {
                IoSupplier<T> delegate = supplier;
                effective = () -> {
                    recordWorkInvocation(task);
                    try {
                        return delegate.get();
                    } catch (InterruptedException failure) {
                        holdAfterInterrupt(failure);
                        throw failure;
                    } catch (CancellationException failure) {
                        holdAfterInterrupt(failure);
                        throw failure;
                    }
                };
            } else {
                IoSupplier<T> delegate = supplier;
                effective = () -> {
                    recordWorkInvocation(task);
                    return delegate.get();
                };
            }
            return super.startManagedDownload(managed, operation, effective,
                    onSuccess, onError, onStarted, register);
        }

        private void holdAfterInterrupt(Throwable failure) {
            interrupted.countDown();
            boolean restore = Thread.interrupted() || failure instanceof InterruptedException;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            try {
                while (true) {
                    try {
                        long remaining = deadline - System.nanoTime();
                        if (remaining <= 0 || release.await(remaining, TimeUnit.NANOSECONDS)) {
                            return;
                        }
                    } catch (InterruptedException further) {
                        restore = true;
                        failure.addSuppressed(further);
                    }
                }
            } finally {
                if (restore) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private static final class TestHomeViewModel extends HomeViewModel {
        private final List<PendingInspect> inspectRequests = new ArrayList<>();
        private final List<PendingUpdates> updateRequests = new ArrayList<>();
        private final List<AsyncTaskHandle<byte[]>> iconHandles = new ArrayList<>();
        private final List<ContentInstallTarget> queryTargets = new ArrayList<>();
        private final List<ContentInstallTarget> iconTargets = new ArrayList<>();
        private final List<ContentInstallTarget> toggleTargets = new ArrayList<>();
        private final List<ContentInstallTarget> openFolderTargets = new ArrayList<>();
        private final List<String> openFolderDirectories = new ArrayList<>();
        private final AtomicInteger legacyCalls = new AtomicInteger();
        private final AtomicInteger setDisabledCalls = new AtomicInteger();
        private final CountDownLatch toggleCompleted = new CountDownLatch(1);

        private TestHomeViewModel(FrontendServices services) {
            super(services);
        }

        @Override
        public AsyncTaskHandle<InstanceDetails> inspectInstance(
                Path gameDirectory, String instanceId,
                Consumer<InstanceDetails> callback, Consumer<String> onError) {
            CompletableFuture<InstanceDetails> completion = new CompletableFuture<>();
            AsyncTaskHandle<InstanceDetails> handle =
                    new AsyncTaskHandle<>(completion, completion);
            inspectRequests.add(new PendingInspect(handle, completion, callback, onError));
            return handle;
        }

        @Override
        public AsyncTaskHandle<List<InstanceModUpdate>> checkInstanceModUpdates(
                Path gameDirectory, String instanceId,
                Consumer<List<InstanceModUpdate>> onLoaded, Consumer<String> onError) {
            legacyCalls.incrementAndGet();
            throw new AssertionError("ManageInstancesView must use the explicit target query entry");
        }

        @Override
        public AsyncTaskHandle<List<InstanceModUpdate>> checkInstanceModUpdates(
                ContentInstallTarget target,
                Consumer<List<InstanceModUpdate>> onLoaded, Consumer<String> onError) {
            queryTargets.add(target);
            CompletableFuture<List<InstanceModUpdate>> completion = new CompletableFuture<>();
            AsyncTaskHandle<List<InstanceModUpdate>> handle =
                    new AsyncTaskHandle<>(completion, completion);
            updateRequests.add(new PendingUpdates(target, handle, completion, onLoaded, onError));
            return handle;
        }

        @Override
        public AsyncTaskHandle<byte[]> loadInstanceModIcon(
                Path gameDirectory, String instanceId, String fileName,
                Consumer<byte[]> onLoaded, Consumer<String> onError) {
            legacyCalls.incrementAndGet();
            throw new AssertionError("ManageInstancesView must use the explicit icon target entry");
        }

        @Override
        public AsyncTaskHandle<byte[]> loadInstanceModIcon(
                ContentInstallTarget target, String fileName,
                Consumer<byte[]> onLoaded, Consumer<String> onError) {
            iconTargets.add(target);
            CompletableFuture<byte[]> completion = new CompletableFuture<>();
            AsyncTaskHandle<byte[]> handle = new AsyncTaskHandle<>(completion, completion);
            iconHandles.add(handle);
            return handle;
        }

        @Override
        public AsyncTaskHandle<Void> setModDisabled(
                Path gameDirectory, String instanceId, String fileName, boolean disabled,
                Runnable onSuccess, Consumer<String> onError) {
            legacyCalls.incrementAndGet();
            throw new AssertionError("ManageInstancesView must use the explicit toggle target entry");
        }

        @Override
        public AsyncTaskHandle<Void> setModDisabled(
                ContentInstallTarget target, String fileName, boolean disabled,
                Runnable onSuccess, Consumer<String> onError) {
            toggleTargets.add(target);
            setDisabledCalls.incrementAndGet();
            return super.setModDisabled(target, fileName, disabled,
                    () -> {
                        if (onSuccess != null) {
                            onSuccess.run();
                        }
                        toggleCompleted.countDown();
                    },
                    message -> {
                        if (onError != null) {
                            onError.accept(message);
                        }
                        toggleCompleted.countDown();
                    });
        }

        @Override
        public AsyncTaskHandle<Void> openInstanceContentFolder(
                Path gameDirectory, String instanceId, String directoryName,
                Runnable onOpened, Consumer<String> onError) {
            legacyCalls.incrementAndGet();
            throw new AssertionError("ManageInstancesView must use the explicit folder target entry");
        }

        @Override
        public AsyncTaskHandle<Void> openInstanceContentFolder(
                ContentInstallTarget target, String directoryName,
                Runnable onOpened, Consumer<String> onError) {
            openFolderTargets.add(target);
            openFolderDirectories.add(directoryName);
            CompletableFuture<Void> completion = new CompletableFuture<>();
            AsyncTaskHandle<Void> handle = new AsyncTaskHandle<>(completion, completion);
            completion.complete(null);
            if (onOpened != null) {
                onOpened.run();
            }
            return handle;
        }

        private void completeInspect(int index, InstanceDetails details) {
            PendingInspect pending = inspectRequests.get(index);
            if (pending.handle.isCancelled()) {
                return;
            }
            pending.completion.complete(details);
            pending.callback.accept(details);
        }

        private void completeInspectError(int index, String message) {
            PendingInspect pending = inspectRequests.get(index);
            if (pending.handle.isCancelled()) {
                return;
            }
            pending.completion.completeExceptionally(new IOException(message));
            pending.onError.accept(message);
        }

        private void deliverInspectError(int index, String message) {
            inspectRequests.get(index).onError.accept(message);
        }

        private void completeUpdates(int index, List<InstanceModUpdate> updates) {
            PendingUpdates pending = updateRequests.get(index);
            if (pending.handle.isCancelled()) {
                return;
            }
            pending.completion.complete(updates);
            pending.callback.accept(updates);
        }

        private AsyncTaskHandle<List<InstanceModUpdate>> lastUpdateHandle() {
            if (updateRequests.isEmpty()) {
                return null;
            }
            return updateRequests.getLast().handle;
        }
    }

    private record PendingInspect(
            AsyncTaskHandle<InstanceDetails> handle,
            CompletableFuture<InstanceDetails> completion,
            Consumer<InstanceDetails> callback,
            Consumer<String> onError
    ) {
    }

    private record PendingUpdates(
            ContentInstallTarget target,
            AsyncTaskHandle<List<InstanceModUpdate>> handle,
            CompletableFuture<List<InstanceModUpdate>> completion,
            Consumer<List<InstanceModUpdate>> callback,
            Consumer<String> onError
    ) {
    }

    private static final class NoopOverlayService implements OverlayService {
        @Override
        public void show(OverlayOwner owner, Node content, boolean blocking) {
        }

        @Override
        public void dismiss(OverlayOwner owner) {
        }

        @Override
        public void dismissTop() {
        }
    }

    @FunctionalInterface
    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private static final class TestServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "manage-mod-update-test-http");
            thread.setDaemon(true);
            return thread;
        });
        private final List<String> requests = new CopyOnWriteArrayList<>();
        private boolean started;

        private TestServer() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
        }

        private void serve(String path, byte[] body) {
            serve(path, exchange -> respond(exchange, body));
        }

        private void serve(String path, Handler handler) {
            server.createContext(path, exchange -> {
                requests.add(exchange.getRequestURI().getPath());
                handler.handle(exchange);
            });
        }

        private void serveBlocked(String path, byte[] body,
                                  CountDownLatch started, CountDownLatch release) {
            serve(path, exchange -> {
                started.countDown();
                try {
                    if (!release.await(15, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting to release response");
                    }
                    respond(exchange, body);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    exchange.close();
                } catch (IOException error) {
                    exchange.close();
                }
            });
        }

        private void start() {
            server.start();
            started = true;
        }

        private String base() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private int count(String path) {
            return (int) requests.stream().filter(path::equals).count();
        }

        @Override
        public void close() {
            if (started) {
                server.stop(0);
            }
            executor.shutdownNow();
        }
    }

    private static void respond(HttpExchange exchange, byte[] body) throws IOException {
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }
}
