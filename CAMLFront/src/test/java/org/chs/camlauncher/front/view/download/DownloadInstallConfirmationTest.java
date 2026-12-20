package org.chs.camlauncher.front.view.download;

import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ListView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.StackPane;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadPolicy;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.loader.fabric.FabricApiVersion;
import org.chs.camlauncher.backend.loader.fabric.FabricLoaderVersion;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersion;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltApiVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltLoaderVersion;
import org.chs.camlauncher.backend.metadata.model.VersionManifest;
import org.chs.camlauncher.backend.runtime.model.JavaCompatibilityCheck;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.backend.runtime.model.JavaVersionAdvice;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.text.ErrorText;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.chs.camlauncher.front.view.common.OverlayController;
import org.chs.camlauncher.front.view.common.OverlayOwner;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.download.DownloadsViewModel;
import org.chs.camlauncher.ui.control.CamlComboBox;
import org.chs.camlauncher.ui.control.CamlTextField;
import org.chs.camlauncher.ui.theme.CamlTheme;
import org.chs.camlauncher.ui.theme.CamlMotion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.chs.camlauncher.front.view.FxTestSupport.addStylesheet;
import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadInstallConfirmationTest {
    private static final URI URL = URI.create("https://example.invalid/test.jar");

    @TempDir
    Path tempDirectory;

    private UiTextTestScope uiText;
    private boolean previousReduceMotion;

    @BeforeAll
    static void startToolkit() throws Exception {
        FxTestSupport.ensureStarted();
    }

    @BeforeEach
    void initializeUiText() throws Exception {
        previousReduceMotion = CamlMotion.reduceMotion();
        CamlMotion.setReduceMotion(true);
        uiText = UiTextTestScope.initialize(tempDirectory.resolve("ui"));
    }

    @AfterEach
    void restoreUiText() {
        CamlMotion.setReduceMotion(previousReduceMotion);
        if (uiText != null) {
            uiText.close();
        }
    }

    @Test
    void t01JavaCompatibleSubmitsOnce() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t01"))) {
            onFxThread(() -> {
                h.launchSettings.setFullVersionIsolation(false);
                return null;
            });
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            assertEquals(1, h.services.javaChecks.size());
            h.completeJavaCheck(0, compatibleCheck());

            h.assertOneTask();
            Submission submission = h.viewModel.submissions.get(0);
            assertInstanceOf(LoaderSpec.Forge.class, submission.request().loader());
            assertEquals(VersionIsolationMode.NONE, submission.isolationMode());
            assertSame(h.viewModel.currentSnapshot, submission.snapshot());
            assertTrue(h.progressVisible());
        }
    }

    @Test
    void t02JavaWarningContinueSubmitsOnce() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t02"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.completeJavaCheck(0, warningCheck());
            assertTrue(h.overlayPresent());

            h.fireWarningAction();

            h.assertOneTask();
            assertFalse(h.overlayPresent());
            assertInstanceOf(LoaderSpec.Forge.class,
                    h.viewModel.submissions.get(0).request().loader());
        }
    }

    @Test
    void t03JavaWarningCancelSubmitsNothing() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t03"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.completeJavaCheck(0, warningCheck());
            assertTrue(h.overlayPresent());

            h.fireWarningStop();

            h.assertNoTask();
            assertNotNull(h.currentSetupPage());
        }
    }

    @Test
    void t04JavaCheckFailureContinueSubmitsOnce() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t04"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.failJavaCheck(0, "java check failed");
            assertTrue(h.overlayPresent());

            h.fireWarningAction();

            h.assertOneTask();
            assertFalse(h.overlayPresent());
        }
    }

    @Test
    void t05JavaCheckFailureCancelSubmitsNothing() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t05"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.failJavaCheck(0, "java check failed");
            assertTrue(h.overlayPresent());

            h.fireWarningStop();

            h.assertNoTask();
            assertNotNull(h.currentSetupPage());
        }
    }

    @Test
    void t06SourceChangeDuringPrecheckSubmitsNothing() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t06"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.viewModel.currentSnapshot = snapshot(2, 4);
            h.refreshVersions();
            h.completeJavaCheck(0, compatibleCheck());

            h.assertNoTask();
            assertNotNull(h.currentSetupPage());
        }
    }

    @Test
    void t07ReturnToListThenSourceChangeSubmitsNothing() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t07"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.goBack();
            assertNull(h.currentSetupPage());

            h.viewModel.currentSnapshot = snapshot(2, 4);
            h.refreshVersions();
            h.completeJavaCheck(0, compatibleCheck());

            h.assertNoTask();
            assertNull(h.currentSetupPage());
        }
    }

    @Test
    void t08BackendSourceChangeWithoutFxRefreshRejectsOldLoader() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t08"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.viewModel.currentSnapshot = snapshot(2, 4);
            h.clickDownload(page);

            h.assertNoTask();
            assertEquals(0, h.services.javaChecks.size());
            assertEquals(UiText.tr("download.setup.selectionExpired"),
                    onFxThread(page::statusText));
            assertNotNull(h.currentSetupPage());
        }
    }

    @Test
    void t09SourceChangeAfterWarningThenContinueSubmitsNothing() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t09"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.completeJavaCheck(0, warningCheck());
            assertTrue(h.overlayPresent());

            h.viewModel.currentSnapshot = snapshot(2, 4);
            h.fireWarningAction();

            h.assertNoTask();
            assertFalse(h.overlayPresent());
            assertEquals(UiText.tr("download.setup.selectionExpired"),
                    onFxThread(page::statusText));
        }
    }

    @Test
    void t10LoaderQueryRevisionDifferentFromSubmitRevisionSubmitsNothing() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t10"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.viewModel.currentSnapshot = snapshot(2, 4);
            h.completeJavaCheck(0, compatibleCheck());

            h.assertNoTask();
            assertEquals(UiText.tr("download.setup.selectionExpired"),
                    onFxThread(page::statusText));
            assertNotNull(h.currentSetupPage());
        }
    }

    @Test
    void t11ClearOptiFineDuringPrecheckSubmitsNothing() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t11"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectOptiFine(page);
            h.clickDownload(page);
            h.clearLoader(page, "download-loader-optifine");
            h.completeJavaCheck(0, compatibleCheck());

            h.assertNoTask();
        }
    }

    @Test
    void t12SwitchLoaderDuringPrecheckSubmitsNothing() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t12"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.selectLoader(page, "download-loader-fabric", h.viewModel.fabricVersion);
            h.completeJavaCheck(0, compatibleCheck());

            h.assertNoTask();
            assertInstanceOf(LoaderSpec.Fabric.class,
                    onFxThread(() -> page.loaderSelectors().selectedLoader()));
        }
    }

    @Test
    void t13RenameThenCompatibleSubmitsNothing() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t13"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.setInstanceName(page, "renamed");
            h.completeJavaCheck(0, compatibleCheck());

            h.assertNoTask();
        }
    }

    @Test
    void t14RenameThenWarningContinueSubmitsNothing() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t14"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.completeJavaCheck(0, warningCheck());
            Button oldContinue = h.warningButton(forceText());
            assertTrue(h.overlayPresent());

            h.setInstanceName(page, "renamed");
            assertFalse(h.overlayPresent());
            onFxThread(() -> {
                oldContinue.fire();
                return null;
            });

            h.assertNoTask();
        }
    }

    @Test
    void t15RenameBackBeforeRecheckSubmitsNothing() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t15"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            String forgeName = h.viewModel.forgeVersion.versionId();
            h.clickDownload(page);
            onFxThread(() -> {
                CamlTextField field = textField(page);
                field.setText("renamed");
                field.setText(forgeName);
                return null;
            });
            assertEquals("", onFxThread(() -> page.instanceNameField().availableName()));
            assertTrue(onFxThread(() -> downloadButton(page).isDisabled()));
            h.completeJavaCheck(0, compatibleCheck());

            h.assertNoTask();
        }
    }

    @Test
    void t16ChangeGameDirectoryThenCompatibleSubmitsNothing() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t16"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            Path other = Files.createDirectories(tempDirectory.resolve("t16-other-game"));
            onFxThread(() -> {
                h.launchSettings.setGameDirectory(other);
                return null;
            });
            h.completeJavaCheck(0, compatibleCheck());

            h.assertNoTask();
        }
    }

    @Test
    void t17ChangeGameDirectoryThenWarningContinueSubmitsNothing() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t17"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.completeJavaCheck(0, warningCheck());
            Button oldContinue = h.warningButton(forceText());
            Path other = Files.createDirectories(tempDirectory.resolve("t17-other-game"));
            onFxThread(() -> {
                h.launchSettings.setGameDirectory(other);
                return null;
            });
            assertFalse(h.overlayPresent());
            onFxThread(() -> {
                oldContinue.fire();
                return null;
            });

            h.assertNoTask();
        }
    }

    @Test
    void t18SameSourceRefreshClearsSelectionAndSubmitsNothing() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t18"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.refreshVersions();
            h.completeJavaCheck(0, compatibleCheck());

            h.assertNoTask();
            assertInstanceOf(LoaderSpec.Vanilla.class,
                    onFxThread(() -> page.loaderSelectors().selectedLoader()));
        }
    }

    @Test
    void t19ReturnToListThenCompatibleSubmitsNothing() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t19"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.goBack();
            h.completeJavaCheck(0, compatibleCheck());

            h.assertNoTask();
            assertNull(h.currentSetupPage());
        }
    }

    @Test
    void t20RepeatedDownloadClickThenConfirmSubmitsOnce() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t20"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            onFxThread(() -> {
                downloadButton(page).fire();
                downloadButton(page).fire();
                return null;
            });
            assertEquals(1, h.services.javaChecks.size());
            h.completeJavaCheck(0, warningCheck());
            h.fireWarningAction();

            h.assertOneTask();
            assertInstanceOf(LoaderSpec.Forge.class,
                    h.viewModel.submissions.get(0).request().loader());
        }
    }

    @Test
    void t21SameContinueActionTwiceSubmitsOnce() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t21"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.completeJavaCheck(0, warningCheck());
            Button continueButton = h.warningButton(forceText());
            onFxThread(() -> {
                continueButton.fire();
                continueButton.fire();
                return null;
            });

            h.assertOneTask();
        }
    }

    @Test
    void t22OptiFinePrecheckThenVanillaSubmitsOnlyVanilla() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t22"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectOptiFine(page);
            h.clickDownload(page);
            h.clearLoader(page, "download-loader-optifine");
            h.awaitNameAvailable(page, "1.20.1");
            h.clickDownload(page);
            h.completeJavaCheck(0, compatibleCheck());

            h.assertOneTask();
            assertInstanceOf(LoaderSpec.Vanilla.class,
                    h.viewModel.submissions.get(0).request().loader());
            assertFalse(h.overlayPresent());
        }
    }

    @Test
    void t23LateOldPrecheckCannotReplaceNewOperation() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t23"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.setInstanceName(page, "second");
            h.awaitNameAvailable(page, "second");
            h.clickDownload(page);
            assertEquals(2, h.services.javaChecks.size());
            h.completeJavaCheck(1, compatibleCheck());
            h.completeJavaCheck(0, compatibleCheck());

            h.assertOneTask();
            Submission submission = h.viewModel.submissions.get(0);
            assertEquals("second", submission.request().instanceId().value());
            assertInstanceOf(LoaderSpec.Forge.class, submission.request().loader());
            assertFalse(h.overlayPresent());
        }
    }

    @Test
    void t24ConcurrencyChangeDuringPrecheckUsesNewValue() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t24"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.viewModel.currentSnapshot = snapshot(1, 8);
            h.completeJavaCheck(0, compatibleCheck());

            h.assertOneTask();
            assertEquals(8, h.viewModel.submissions.get(0).snapshot().concurrency());
        }
    }

    @Test
    void t25ConcurrencyChangeAfterEnqueueKeepsSubmissionValue() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t25"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.viewModel.currentSnapshot = snapshot(1, 4);
            h.clickDownload(page);
            h.completeJavaCheck(0, compatibleCheck());
            h.viewModel.currentSnapshot = snapshot(1, 9);

            h.assertOneTask();
            assertEquals(4, h.viewModel.submissions.get(0).snapshot().concurrency());
        }
    }

    @Test
    void t26PageDisposeThenLateCheckResultSubmitsNothing() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t26"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            onFxThread(() -> {
                h.view.dispose();
                return null;
            });
            h.completeJavaCheck(0, compatibleCheck());

            h.assertNoTask();
        }
    }

    @Test
    void t27CancelWarningThenReinstallSubmitsOnce() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t27"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.completeJavaCheck(0, warningCheck());
            h.fireWarningStop();
            h.assertNoTask();

            h.clickDownload(page);
            assertEquals(2, h.services.javaChecks.size());
            h.completeJavaCheck(1, compatibleCheck());

            h.assertOneTask();
            assertInstanceOf(LoaderSpec.Forge.class,
                    h.viewModel.submissions.get(0).request().loader());
        }
    }

    @Test
    void t28SourceRefreshWhileTaskRegisteredKeepsTask() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("t28"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.clickDownload(page);
            h.completeJavaCheck(0, compatibleCheck());
            h.assertOneTask();
            DownloadTask task = h.viewModel.downloadTasks().get(0);
            assertTrue(task.isQueued());
            assertTrue(task.isActive());
            assertFalse(task.isRunning());

            h.viewModel.currentSnapshot = snapshot(2, 4);
            h.refreshVersions();
            h.refreshVersions();

            assertEquals(1, h.viewModel.downloadTasks().size());
            assertSame(task, h.viewModel.downloadTasks().get(0));
            assertTrue(task.isQueued());
            assertTrue(task.isActive());
            assertFalse(task.isRunning());
            assertEquals(1, h.services.downloadCalls);
            assertEquals(1, h.viewModel.submissions.size());
            assertTrue(h.progressVisible());
        }
    }

    @Test
    void r5LegacyFourArgumentConstructorAllowsRepeatedSubmission() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("r5"))) {
            AtomicInteger callbacks = new AtomicInteger();
            DownloadVersionSetupView page = onFxThread(() -> {
                DownloadVersionSetupView created = new DownloadVersionSetupView(
                        h.viewModel.version, h.viewModel, h.launchSettings,
                        request -> callbacks.incrementAndGet());
                StackPane host = new StackPane(created);
                Scene scene = new Scene(host, 900, 700);
                host.applyCss();
                host.layout();
                return created;
            });
            h.awaitNameAvailable(page, "1.20.1");

            onFxThread(() -> {
                downloadButton(page).fire();
                downloadButton(page).fire();
                return null;
            });

            assertEquals(2, callbacks.get());
            onFxThread(() -> {
                page.dispose();
                return null;
            });
        }
    }

    @Test
    void r7CancelledJavaCheckAllowsRetryWithoutWarning() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("r7"))) {
            DownloadVersionSetupView page = h.openReadySetupPage();
            h.selectForge(page);
            h.services.rejectNextJavaCheck = true;

            h.clickDownload(page);
            assertEquals(1, h.services.javaCheckAttempts);
            assertEquals(0, h.services.javaChecks.size());
            h.assertNoTask();
            assertFalse(onFxThread(() -> downloadButton(page).isDisabled()));

            h.clickDownload(page);
            assertEquals(2, h.services.javaCheckAttempts);
            assertEquals(1, h.services.javaChecks.size());
            h.completeJavaCheck(0, compatibleCheck());

            h.assertOneTask();
            assertFalse(h.overlayPresent());
        }
    }

    private static JavaCompatibilityCheck compatibleCheck() {
        return new JavaCompatibilityCheck(21, 21, Path.of("java"), true, List.of());
    }

    private static JavaCompatibilityCheck warningCheck() {
        return new JavaCompatibilityCheck(21, 17, Path.of("java"), false,
                List.of(JavaVersionAdvice.of("launch.javaAdvice.modded")));
    }

    private static String forceText() {
        return UiText.tr("launch.warning.java.forceInstall");
    }

    private static String stopText() {
        return UiText.tr("launch.warning.java.stop");
    }

    private record Submission(InstallRequest request, DownloadTaskSnapshot snapshot,
                             VersionIsolationMode isolationMode) {
    }

    private static DownloadTaskSnapshot snapshot(long sourceRevision, int concurrency) {
        return DownloadTaskSnapshot.of(
                DownloadPolicy.defaults().withConcurrency(concurrency),
                DownloadSourceSnapshot.create(DownloadSourceMode.OFFICIAL, ""),
                sourceRevision);
    }

    private static final class TestDownloadsViewModel extends DownloadsViewModel {
        private final VersionManifest.Version version = new VersionManifest.Version(
                "1.20.1", "release", URL.toString(),
                "2026-01-01T00:00:00+00:00", "2026-01-01T00:00:00+00:00",
                "0123456789abcdef0123456789abcdef01234567", 1);
        final FabricLoaderVersion fabricVersion = new FabricLoaderVersion("0.16.10", true);
        final FabricApiVersion fabricApiVersion =
                new FabricApiVersion("0.100.0", "Fabric API", "0.100.0", URL, "hash", 1, "");
        final ForgeVersion forgeVersion = new ForgeVersion("1.20.1", "47.2.0", URL);
        final OptiFineVersion optiFineVersion = new OptiFineVersion(
                "1.20.1", "HD_U", "I6", "OptiFine_1.20.1_HD_U_I6.jar", null, URL);
        final NeoForgeVersion neoForgeVersion =
                new NeoForgeVersion("1.20.1", "21.0.1", URL);
        final QuiltLoaderVersion quiltVersion = new QuiltLoaderVersion("0.25.0", 0);
        final QuiltApiVersion quiltApiVersion =
                new QuiltApiVersion("0.25.0", "Quilt API", "0.25.0", URL, "hash", 1, "");
        final List<Submission> submissions = new CopyOnWriteArrayList<>();
        DownloadTaskSnapshot currentSnapshot = snapshot(1, 4);
        int captureCalls;

        TestDownloadsViewModel(FrontendServices context) {
            super(context);
        }

        @Override
        public DownloadTaskSnapshot captureTaskSnapshot() {
            captureCalls++;
            return currentSnapshot;
        }

        @Override
        public void startVersionInstallNow(InstallRequest request,
                                           DownloadTaskSnapshot snapshot,
                                           Consumer<DownloadTask> onStarted) {
            DownloadTaskSnapshot actual = snapshot;
            VersionIsolationMode isolationMode = boundLaunchSettings() == null
                    || boundLaunchSettings().fullVersionIsolation()
                    ? VersionIsolationMode.FULL
                    : VersionIsolationMode.NONE;
            submissions.add(new Submission(request, actual, isolationMode));
            super.startVersionInstallNow(request, actual, onStarted);
        }

        @Override
        public AsyncTaskHandle<List<VersionManifest.Version>> fetchReleaseVersions(
                Consumer<List<VersionManifest.Version>> onLoaded,
                Consumer<String> onError) {
            onLoaded.accept(List.of(version));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<VersionManifest.Version>> fetchReleaseVersions(
                DownloadTaskSnapshot snapshot,
                Consumer<List<VersionManifest.Version>> onLoaded,
                Consumer<String> onError) {
            return fetchReleaseVersions(onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<VersionManifest.Version>> fetchSnapshotVersions(
                Consumer<List<VersionManifest.Version>> onLoaded,
                Consumer<String> onError) {
            onLoaded.accept(List.of());
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<VersionManifest.Version>> fetchSnapshotVersions(
                DownloadTaskSnapshot snapshot,
                Consumer<List<VersionManifest.Version>> onLoaded,
                Consumer<String> onError) {
            return fetchSnapshotVersions(onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<VersionManifest.Version>> fetchOldVersions(
                Consumer<List<VersionManifest.Version>> onLoaded,
                Consumer<String> onError) {
            onLoaded.accept(List.of());
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<VersionManifest.Version>> fetchOldVersions(
                DownloadTaskSnapshot snapshot,
                Consumer<List<VersionManifest.Version>> onLoaded,
                Consumer<String> onError) {
            return fetchOldVersions(onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<FabricLoaderVersion>> fetchFabricLoaderVersions(
                String gameVersion, Consumer<List<FabricLoaderVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchFabricLoaderVersions(gameVersion, captureTaskSnapshot(),
                    onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<FabricLoaderVersion>> fetchFabricLoaderVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<FabricLoaderVersion>> onLoaded, Consumer<String> onError) {
            onLoaded.accept(List.of(fabricVersion));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<FabricApiVersion>> fetchFabricApiVersions(
                String gameVersion, Consumer<List<FabricApiVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchFabricApiVersions(gameVersion, captureTaskSnapshot(), onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<FabricApiVersion>> fetchFabricApiVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<FabricApiVersion>> onLoaded, Consumer<String> onError) {
            onLoaded.accept(List.of(fabricApiVersion));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<ForgeVersion>> fetchForgeVersions(
                String gameVersion, Consumer<List<ForgeVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchForgeVersions(gameVersion, captureTaskSnapshot(), onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<ForgeVersion>> fetchForgeVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<ForgeVersion>> onLoaded, Consumer<String> onError) {
            onLoaded.accept(List.of(forgeVersion));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<NeoForgeVersion>> fetchNeoForgeVersions(
                String gameVersion, Consumer<List<NeoForgeVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchNeoForgeVersions(gameVersion, captureTaskSnapshot(), onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<NeoForgeVersion>> fetchNeoForgeVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<NeoForgeVersion>> onLoaded, Consumer<String> onError) {
            onLoaded.accept(List.of(neoForgeVersion));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<OptiFineVersion>> fetchOptiFineVersions(
                String gameVersion, Consumer<List<OptiFineVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchOptiFineVersions(gameVersion, captureTaskSnapshot(), onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<OptiFineVersion>> fetchOptiFineVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<OptiFineVersion>> onLoaded, Consumer<String> onError) {
            onLoaded.accept(List.of(optiFineVersion));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<QuiltLoaderVersion>> fetchQuiltLoaderVersions(
                String gameVersion, Consumer<List<QuiltLoaderVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchQuiltLoaderVersions(gameVersion, captureTaskSnapshot(),
                    onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<QuiltLoaderVersion>> fetchQuiltLoaderVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<QuiltLoaderVersion>> onLoaded, Consumer<String> onError) {
            onLoaded.accept(List.of(quiltVersion));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<QuiltApiVersion>> fetchQuiltApiVersions(
                String gameVersion, Consumer<List<QuiltApiVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchQuiltApiVersions(gameVersion, captureTaskSnapshot(), onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<QuiltApiVersion>> fetchQuiltApiVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<QuiltApiVersion>> onLoaded, Consumer<String> onError) {
            onLoaded.accept(List.of(quiltApiVersion));
            return completed();
        }

        private static <T> AsyncTaskHandle<T> completed() {
            CompletableFuture<T> future = CompletableFuture.completedFuture(null);
            return new AsyncTaskHandle<>(future, future);
        }
    }

    private static final class ControlledFrontendServices extends FrontendServices {
        private final List<JavaCheckCall> javaChecks = new CopyOnWriteArrayList<>();
        private final BlockingQueue<String> instanceNameChecks = new LinkedBlockingQueue<>();
        private volatile int downloadCalls;
        private volatile int javaCheckAttempts;
        private volatile boolean rejectNextJavaCheck;

        private ControlledFrontendServices(CAMLBackend backend) {
            super(backend);
        }

        @Override
        public <T> AsyncTaskHandle<T> runCheck(String operation, IoSupplier<T> supplier,
                Consumer<T> onSuccess, Consumer<String> onError) {
            if (UiText.tr("operation.checkInstanceName").equals(operation)) {
                CompletableFuture<T> future = new CompletableFuture<>();
                try {
                    T value = supplier.get();
                    future.complete(value);
                    if (onSuccess != null) {
                        onSuccess.accept(value);
                    }
                    instanceNameChecks.add(operation);
                } catch (IOException | InterruptedException | RuntimeException error) {
                    if (error instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    future.completeExceptionally(error);
                    if (onError != null) {
                        onError.accept(ErrorText.translate(error));
                    }
                }
                return new AsyncTaskHandle<>(future, future);
            }
            javaCheckAttempts++;
            if (rejectNextJavaCheck) {
                rejectNextJavaCheck = false;
                return AsyncTaskHandle.cancelled();
            }
            CompletableFuture<T> future = new CompletableFuture<>();
            @SuppressWarnings("unchecked")
            Consumer<Object> success = value -> {
                if (onSuccess != null) {
                    onSuccess.accept((T) value);
                }
            };
            javaChecks.add(new JavaCheckCall(success, onError));
            return new AsyncTaskHandle<>(future, future);
        }

        @Override
        public <T> DownloadTask startManagedDownload(
                DownloadTask.Managed managed, String operation, IoSupplier<T> supplier,
                Consumer<T> onSuccess, Consumer<String> onError,
                Consumer<DownloadTask> onStarted, Consumer<DownloadTask> register) {
            downloadCalls++;
            DownloadTask task = managed.task();
            register.accept(task);
            if (onStarted != null) {
                onStarted.accept(task);
            }
            return task;
        }
    }

    private record JavaCheckCall(Consumer<Object> onSuccess, Consumer<String> onError) {
        private void completeSuccess(JavaCompatibilityCheck check) {
            onSuccess.accept(check);
        }

        private void completeFailure(String message) {
            onError.accept(message);
        }
    }

    private static final class Harness implements AutoCloseable {
        private final CAMLBackend backend;
        private final ControlledFrontendServices services;
        private final TestDownloadsViewModel viewModel;
        private final LaunchSettings launchSettings;
        private final OverlayController overlays = new OverlayController();
        private final DownloadsView view;

        private Harness(Path root) throws Exception {
            Path data = root.resolve("data");
            Path game = Files.createDirectories(root.resolve("game"));
            backend = new CAMLBackend(new BackendConfig(data, game));
            backend.start();
            services = new ControlledFrontendServices(backend);
            viewModel = new TestDownloadsViewModel(services);
            launchSettings = new LaunchSettings(
                    2048, game, true, "instance",
                    JavaSelectionMode.AUTO, null, false, "");
            view = onFxThread(() -> {
                DownloadsView created = new DownloadsView(viewModel, launchSettings, overlays);
                StackPane host = new StackPane(created);
                Scene scene = new Scene(host, 1000, 800);
                CamlTheme.install(scene);
                addStylesheet(scene, "/themes/coffee.css");
                addStylesheet(scene, "/styles/app.css");
                host.applyCss();
                host.layout();
                return created;
            });
        }

        private DownloadVersionSetupView openReadySetupPage() throws Exception {
            DownloadVersionSetupView page = openSetupPage();
            awaitNameAvailable(page, "1.20.1");
            return page;
        }

        @SuppressWarnings("unchecked")
        private DownloadVersionSetupView openSetupPage() throws Exception {
            return onFxThread(() -> {
                ListView<VersionManifest.Version> list =
                        (ListView<VersionManifest.Version>) view.lookup(
                                ".app-download-version-list");
                assertNotNull(list, "版本列表未创建");
                assertFalse(list.getItems().isEmpty(), "版本列表为空");
                list.getSelectionModel().select(0);
                list.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER,
                        false, false, false, false));
                view.applyCss();
                view.layout();
                DownloadVersionSetupView page =
                        (DownloadVersionSetupView) view.lookup(".app-download-setup-page");
                assertNotNull(page, "下载设置页未创建");
                return page;
            });
        }

        private void awaitNameAvailable(DownloadVersionSetupView page, String expected)
                throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (System.nanoTime() < deadline) {
                String available = onFxThread(() -> page.instanceNameField().availableName());
                if (expected.equals(available)) {
                    return;
                }
                long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (remaining <= 0) {
                    break;
                }
                if (services.instanceNameChecks.poll(remaining, TimeUnit.MILLISECONDS) == null) {
                    break;
                }
            }
            String actual = onFxThread(() -> page.instanceNameField().availableName());
            assertEquals(expected, actual, "实例名称未完成重新校验");
        }

        private void selectForge(DownloadVersionSetupView page) throws Exception {
            selectLoader(page, "download-loader-forge", viewModel.forgeVersion);
            awaitNameAvailable(page, viewModel.forgeVersion.versionId());
        }

        private void selectOptiFine(DownloadVersionSetupView page) throws Exception {
            selectLoader(page, "download-loader-optifine", viewModel.optiFineVersion);
            awaitNameAvailable(page, "1.20.1-OptiFine-" + viewModel.optiFineVersion.version());
        }

        private <T> void selectLoader(DownloadVersionSetupView page, String id, T value)
                throws Exception {
            onFxThread(() -> {
                CamlComboBox<T> combo = combo(page, id);
                combo.setValue(value);
                return null;
            });
        }

        private void clearLoader(DownloadVersionSetupView page, String id) throws Exception {
            onFxThread(() -> {
                Button clear = (Button) page.lookup("#" + id + "-clear");
                assertNotNull(clear, id + " 清除按钮不存在");
                clear.fire();
                return null;
            });
        }

        private void setInstanceName(DownloadVersionSetupView page, String name) throws Exception {
            onFxThread(() -> {
                textField(page).setText(name);
                return null;
            });
        }

        private void clickDownload(DownloadVersionSetupView page) throws Exception {
            onFxThread(() -> {
                Button button = downloadButton(page);
                assertFalse(button.isDisabled(), "下载按钮仍处于禁用状态");
                button.fire();
                return null;
            });
        }

        private void completeJavaCheck(int index, JavaCompatibilityCheck check) throws Exception {
            onFxThread(() -> {
                services.javaChecks.get(index).completeSuccess(check);
                return null;
            });
        }

        private void failJavaCheck(int index, String message) throws Exception {
            onFxThread(() -> {
                services.javaChecks.get(index).completeFailure(message);
                return null;
            });
        }

        private void refreshVersions() throws Exception {
            onFxThread(() -> {
                view.refreshVersions();
                return null;
            });
        }

        private void goBack() throws Exception {
            onFxThread(() -> {
                view.goBack();
                return null;
            });
        }

        private boolean overlayPresent() throws Exception {
            return onFxThread(() -> overlays.contains(OverlayOwner.DOWNLOAD_JAVA_WARNING));
        }

        private boolean progressVisible() throws Exception {
            return onFxThread(() -> view.lookup(".app-download-progress-page") != null);
        }

        private DownloadVersionSetupView currentSetupPage() throws Exception {
            return onFxThread(() ->
                    (DownloadVersionSetupView) view.lookup(".app-download-setup-page"));
        }

        private Button warningButton(String text) throws Exception {
            return onFxThread(() -> {
                assertTrue(overlays.contains(OverlayOwner.DOWNLOAD_JAVA_WARNING),
                        "警告遮罩不存在");
                Button button = findButton(overlays.top().content(), text);
                assertNotNull(button, "未找到按钮: " + text);
                return button;
            });
        }

        private void fireWarningAction() throws Exception {
            fireWarningButton(forceText());
        }

        private void fireWarningStop() throws Exception {
            fireWarningButton(stopText());
        }

        private void fireWarningButton(String text) throws Exception {
            onFxThread(() -> {
                Button button = findButton(overlays.top().content(), text);
                assertNotNull(button, "未找到按钮: " + text);
                button.fire();
                return null;
            });
        }

        private void assertNoTask() throws Exception {
            assertEquals(0, viewModel.downloadTasks().size());
            assertEquals(0, services.downloadCalls);
            assertTrue(viewModel.submissions.isEmpty());
            assertFalse(overlayPresent());
            assertFalse(progressVisible());
        }

        private void assertOneTask() throws Exception {
            assertEquals(1, viewModel.downloadTasks().size());
            assertEquals(1, services.downloadCalls);
            assertEquals(1, viewModel.submissions.size());
        }

        @Override
        public void close() throws Exception {
            onFxThread(() -> {
                view.dispose();
                return null;
            });
            services.shutdown();
            backend.close();
        }
    }

    private static CamlTextField textField(DownloadVersionSetupView page) {
        return (CamlTextField) page.instanceNameField().input().getChildren().get(0);
    }

    private static Button downloadButton(DownloadVersionSetupView page) {
        Button button = (Button) page.lookup(".app-download-primary-button");
        assertNotNull(button, "下载按钮不存在");
        return button;
    }

    @SuppressWarnings("unchecked")
    private static <T> CamlComboBox<T> combo(Node root, String id) {
        CamlComboBox<T> combo = (CamlComboBox<T>) root.lookup("#" + id);
        assertNotNull(combo, id);
        return combo;
    }

    private static Button findButton(Node node, String text) {
        if (node instanceof Button button && text.equals(button.getText())) {
            return button;
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                Button found = findButton(child, text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}
