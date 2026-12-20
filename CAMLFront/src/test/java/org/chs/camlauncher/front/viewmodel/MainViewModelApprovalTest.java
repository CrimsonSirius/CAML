package org.chs.camlauncher.front.viewmodel;

import javafx.application.Platform;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.loader.UnverifiedInstaller;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MainViewModelApprovalTest {
    private static final UnverifiedInstaller APPROVAL_A = new UnverifiedInstaller(
            "Forge", URI.create("https://example.invalid/forge-a.jar"));
    private static final UnverifiedInstaller APPROVAL_B = new UnverifiedInstaller(
            "NeoForge", URI.create("https://example.invalid/neoforge-b.jar"));
    private static final UnverifiedInstaller APPROVAL_C = new UnverifiedInstaller(
            "Fabric", URI.create("https://example.invalid/fabric-c.jar"));

    @TempDir
    Path tempDirectory;

    private UiTextTestScope uiText;

    @BeforeAll
    static void startToolkit() throws Exception {
        FxTestSupport.ensureStarted();
    }

    @AfterEach
    void closeUiText() {
        if (uiText != null) {
            uiText.close();
        }
    }

    @Test
    void queuedApprovalIsNotPublishedAfterWithdrawal() throws Exception {
        Path game = tempDirectory.resolve("game-queued");
        Files.createDirectories(game);
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-queued"), game))) {
            backend.start();
            uiText = UiTextTestScope.adopt(backend.settings().languageService());
            MainViewModel main = createMain(backend, game);
            try {
                CountDownLatch releaseFx = blockFx();
                CompletableFuture<Boolean> decision;
                try {
                    decision = main.confirm(APPROVAL_A);
                    main.withdraw(APPROVAL_A, decision);
                } finally {
                    releaseFx.countDown();
                }
                assertNull(onFxThread(() -> main.installerApprovalProperty().get()));
                assertTrue(decision.isDone());
                assertFalse(decision.getNow(true));
            } finally {
                main.shutdown();
            }
        }
    }

    @Test
    void withdrawalClearsPublishedApproval() throws Exception {
        Path game = tempDirectory.resolve("game-shown");
        Files.createDirectories(game);
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-shown"), game))) {
            backend.start();
            uiText = UiTextTestScope.adopt(backend.settings().languageService());
            MainViewModel main = createMain(backend, game);
            try {
                CompletableFuture<Boolean> decision = main.confirm(APPROVAL_A);
                InstallerApprovalRequest shown = onFxThread(
                        () -> main.installerApprovalProperty().get());
                assertNotNull(shown);
                assertSame(decision, shown.decision());

                main.withdraw(APPROVAL_A, decision);

                assertNull(onFxThread(() -> main.installerApprovalProperty().get()));
                assertTrue(decision.isDone());
                assertFalse(decision.getNow(true));
            } finally {
                main.shutdown();
            }
        }
    }

    @Test
    void lateWithdrawalOfOldApprovalDoesNotClearNewApproval() throws Exception {
        Path game = tempDirectory.resolve("game-late-cleanup");
        Files.createDirectories(game);
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-late-cleanup"), game))) {
            backend.start();
            uiText = UiTextTestScope.adopt(backend.settings().languageService());
            MainViewModel main = createMain(backend, game);
            try {
                CompletableFuture<Boolean> decisionA = main.confirm(APPROVAL_A);
                InstallerApprovalRequest requestA = onFxThread(
                        () -> main.installerApprovalProperty().get());
                assertNotNull(requestA);
                assertSame(decisionA, requestA.decision());

                CountDownLatch releaseFx = blockFx();
                CompletableFuture<Boolean> decisionB;
                try {
                    decisionB = main.confirm(APPROVAL_B);
                    main.withdraw(APPROVAL_A, decisionA);
                } finally {
                    releaseFx.countDown();
                }

                InstallerApprovalRequest current = onFxThread(
                        () -> main.installerApprovalProperty().get());
                assertNotNull(current);
                assertSame(decisionB, current.decision());
                assertFalse(decisionB.isDone());
                assertTrue(decisionA.isDone());
                assertFalse(decisionA.getNow(true));
            } finally {
                main.shutdown();
            }
        }
    }

    @Test
    void lateApprovalOfOldRequestDoesNotAffectNewRequest() throws Exception {
        Path game = tempDirectory.resolve("game-late-approval");
        Files.createDirectories(game);
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-late-approval"), game))) {
            backend.start();
            uiText = UiTextTestScope.adopt(backend.settings().languageService());
            MainViewModel main = createMain(backend, game);
            try {
                CompletableFuture<Boolean> decisionA = main.confirm(APPROVAL_A);
                InstallerApprovalRequest requestA = onFxThread(
                        () -> main.installerApprovalProperty().get());
                assertNotNull(requestA);

                CompletableFuture<Boolean> decisionB = main.confirm(APPROVAL_B);
                InstallerApprovalRequest requestB = onFxThread(
                        () -> main.installerApprovalProperty().get());
                assertNotNull(requestB);
                assertSame(decisionB, requestB.decision());
                assertTrue(decisionA.isDone());
                assertFalse(decisionA.getNow(true));

                onFxThread(() -> {
                    main.completeInstallerApproval(requestA, true);
                    return null;
                });
                assertSame(requestB, onFxThread(
                        () -> main.installerApprovalProperty().get()));
                assertFalse(decisionB.isDone());
                assertFalse(decisionA.getNow(true));

                onFxThread(() -> {
                    main.completeInstallerApproval(requestB, true);
                    return null;
                });
                assertNull(onFxThread(() -> main.installerApprovalProperty().get()));
                assertTrue(decisionB.isDone());
                assertTrue(decisionB.getNow(false));
            } finally {
                main.shutdown();
            }
        }
    }

    @Test
    void shutdownClearsQueuedApproval() throws Exception {
        Path game = tempDirectory.resolve("game-shutdown-queued");
        Files.createDirectories(game);
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-shutdown-queued"), game))) {
            backend.start();
            uiText = UiTextTestScope.adopt(backend.settings().languageService());
            MainViewModel main = createMain(backend, game);
            boolean shutDown = false;
            try {
                CountDownLatch releaseFx = blockFx();
                CompletableFuture<Boolean> decision;
                try {
                    decision = main.confirm(APPROVAL_A);
                    main.shutdown();
                    shutDown = true;
                } finally {
                    releaseFx.countDown();
                }
                assertNull(onFxThread(() -> main.installerApprovalProperty().get()));
                assertTrue(decision.isDone());
                assertFalse(decision.getNow(true));
            } finally {
                if (!shutDown) {
                    main.shutdown();
                }
            }
        }
    }

    @Test
    void withdrawalDuringPreviousCompletionDoesNotPublishNewRequest() throws Exception {
        Path game = tempDirectory.resolve("game-reentrant-withdraw");
        Files.createDirectories(game);
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-reentrant-withdraw"), game))) {
            backend.start();
            uiText = UiTextTestScope.adopt(backend.settings().languageService());
            MainViewModel main = createMain(backend, game);
            try {
                CompletableFuture<Boolean> decisionA = main.confirm(APPROVAL_A);
                InstallerApprovalRequest requestA = onFxThread(
                        () -> main.installerApprovalProperty().get());
                assertNotNull(requestA);
                assertSame(decisionA, requestA.decision());

                AtomicInteger bPublications = new AtomicInteger();
                AtomicInteger totalPublications = new AtomicInteger();
                AtomicReference<CompletableFuture<Boolean>> decisionBRef =
                        new AtomicReference<>();
                onFxThread(() -> {
                    main.installerApprovalProperty().addListener(
                            (observable, oldValue, request) -> {
                                if (request == null) {
                                    return;
                                }
                                totalPublications.incrementAndGet();
                                CompletableFuture<Boolean> decisionB = decisionBRef.get();
                                if (decisionB != null && request.decision() == decisionB) {
                                    bPublications.incrementAndGet();
                                }
                            });
                    CompletableFuture<Boolean> decisionB = main.confirm(APPROVAL_B);
                    decisionBRef.set(decisionB);
                    decisionA.thenRun(() -> main.withdraw(APPROVAL_B, decisionB));
                    return null;
                });

                assertNull(onFxThread(() -> main.installerApprovalProperty().get()));
                CompletableFuture<Boolean> decisionB = decisionBRef.get();
                assertTrue(decisionA.isDone());
                assertFalse(decisionA.getNow(true));
                assertNotNull(decisionB);
                assertTrue(decisionB.isDone());
                assertFalse(decisionB.getNow(true));
                assertEquals(0, bPublications.get());
                assertEquals(0, totalPublications.get());

                CompletableFuture<Boolean> decisionC = main.confirm(APPROVAL_C);
                InstallerApprovalRequest requestC = onFxThread(
                        () -> main.installerApprovalProperty().get());
                assertNotNull(requestC);
                assertSame(decisionC, requestC.decision());
                assertFalse(decisionC.isDone());
                onFxThread(() -> {
                    main.completeInstallerApproval(requestC, true);
                    return null;
                });
                assertTrue(decisionC.isDone());
                assertTrue(decisionC.getNow(false));
                assertNull(onFxThread(() -> main.installerApprovalProperty().get()));
            } finally {
                main.shutdown();
            }
        }
    }

    @Test
    void shutdownDuringPreviousCompletionDoesNotPublishNewRequest() throws Exception {
        Path game = tempDirectory.resolve("game-reentrant-shutdown");
        Files.createDirectories(game);
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-reentrant-shutdown"), game))) {
            backend.start();
            uiText = UiTextTestScope.adopt(backend.settings().languageService());
            MainViewModel main = createMain(backend, game);
            AtomicBoolean shutdownCalled = new AtomicBoolean();
            try {
                CompletableFuture<Boolean> decisionA = main.confirm(APPROVAL_A);
                InstallerApprovalRequest requestA = onFxThread(
                        () -> main.installerApprovalProperty().get());
                assertNotNull(requestA);
                assertSame(decisionA, requestA.decision());

                AtomicInteger bPublications = new AtomicInteger();
                AtomicReference<CompletableFuture<Boolean>> decisionBRef =
                        new AtomicReference<>();
                onFxThread(() -> {
                    main.installerApprovalProperty().addListener(
                            (observable, oldValue, request) -> {
                                CompletableFuture<Boolean> decisionB = decisionBRef.get();
                                if (request != null && decisionB != null
                                        && request.decision() == decisionB) {
                                    bPublications.incrementAndGet();
                                }
                            });
                    CompletableFuture<Boolean> decisionB = main.confirm(APPROVAL_B);
                    decisionBRef.set(decisionB);
                    decisionA.thenRun(() -> {
                        main.shutdown();
                        shutdownCalled.set(true);
                    });
                    return null;
                });

                assertNull(onFxThread(() -> main.installerApprovalProperty().get()));
                CompletableFuture<Boolean> decisionB = decisionBRef.get();
                assertTrue(decisionA.isDone());
                assertFalse(decisionA.getNow(true));
                assertNotNull(decisionB);
                assertTrue(decisionB.isDone());
                assertFalse(decisionB.getNow(true));
                assertEquals(0, bPublications.get());

                CompletableFuture<Boolean> decisionC = main.confirm(APPROVAL_C);
                assertTrue(decisionC.isDone());
                assertFalse(decisionC.getNow(true));
                assertNull(onFxThread(() -> main.installerApprovalProperty().get()));
            } finally {
                if (!shutdownCalled.get()) {
                    main.shutdown();
                }
            }
        }
    }

    private static MainViewModel createMain(CAMLBackend backend, Path game) {
        LaunchSettings settings = new LaunchSettings(
                2048, game, true, "selected", JavaSelectionMode.AUTO,
                null, false, "");
        return new MainViewModel(backend, settings, List.of());
    }

    private static CountDownLatch blockFx() throws InterruptedException {
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Platform.runLater(() -> {
            blocked.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(blocked.await(5, TimeUnit.SECONDS));
        return release;
    }
}
