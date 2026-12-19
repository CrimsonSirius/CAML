package org.chs.camlauncher.front.model;

import javafx.application.Platform;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.instance.layout.GameDirectoryInfo;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.MainViewModel;
import org.chs.camlauncher.front.viewmodel.home.HomeViewModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DirectoryScanSchedulingTest {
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
    void directoryScanCompletesWhileDownloadQueueIsBlocked() throws Exception {
        Path gameDirectory = Files.createDirectories(tempDirectory.resolve("game-scan"));
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-scan"), gameDirectory))) {
            backend.start();
            FrontendServices services = new FrontendServices(backend);
            CountDownLatch releaseDownloadA = new CountDownLatch(1);
            CountDownLatch downloadAEntered = new CountDownLatch(1);
            CountDownLatch downloadBStarted = new CountDownLatch(1);
            CountDownLatch downloadBDone = new CountDownLatch(1);
            CountDownLatch scanDone = new CountDownLatch(1);
            AtomicBoolean scanOnFxThread = new AtomicBoolean();
            AtomicReference<GameDirectoryInfo> scanInfo = new AtomicReference<>();
            AtomicReference<String> scanError = new AtomicReference<>();
            try {
                services.runDownload("blocked-download-a", () -> {
                    downloadAEntered.countDown();
                    if (!releaseDownloadA.await(15, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting to release download A");
                    }
                    return null;
                }, null, null);
                assertTrue(downloadAEntered.await(5, TimeUnit.SECONDS));

                services.runDownload("queued-download-b", () -> {
                    downloadBStarted.countDown();
                    return null;
                }, ignored -> downloadBDone.countDown(),
                        message -> downloadBDone.countDown());

                services.inspectGameDirectory(gameDirectory, info -> {
                    scanOnFxThread.set(Platform.isFxApplicationThread());
                    scanInfo.set(info);
                    scanDone.countDown();
                }, message -> {
                    scanError.set(message);
                    scanDone.countDown();
                });

                assertTrue(scanDone.await(5, TimeUnit.SECONDS),
                        "目录扫描被下载队列阻塞");
                assertNull(scanError.get());
                assertTrue(scanOnFxThread.get(), "扫描成功回调必须运行在 FX 线程");
                assertEquals(gameDirectory.toAbsolutePath().normalize(),
                        scanInfo.get().directory());
                assertEquals(1, downloadBStarted.getCount(),
                        "下载 B 不应在下载 A 释放前开始");
                assertEquals(1, downloadBDone.getCount());

                releaseDownloadA.countDown();
                assertTrue(downloadBDone.await(10, TimeUnit.SECONDS));
                assertEquals(0, downloadBStarted.getCount());
            } finally {
                releaseDownloadA.countDown();
                services.shutdown();
            }
        }
    }

    @Test
    void directoryScanOnlyReportsCompleteNonStagingInstances() throws Exception {
        Path gameDirectory = tempDirectory.resolve("game-filter");
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-filter"), tempDirectory.resolve("backend-game-filter")))) {
            backend.start();
            Path versions = Files.createDirectories(gameDirectory.resolve("versions"));
            Path complete = Files.createDirectories(versions.resolve("complete"));
            Files.writeString(complete.resolve("complete.json"), "{}");
            Files.createDirectories(versions.resolve("missing-json"));
            Path versionStage = Files.createDirectories(
                    versions.resolve(".caml-version-install-stage"));
            Files.writeString(versionStage.resolve("stage.json"), "{}");
            Path modpackStage = Files.createDirectories(
                    versions.resolve(".caml-modpack-stage-stage"));
            Files.writeString(modpackStage.resolve("stage.json"), "{}");

            FrontendServices services = new FrontendServices(backend);
            try {
                GameDirectoryInfo info = inspectDirectory(services, gameDirectory);
                assertTrue(info.directoryExists());
                assertEquals(gameDirectory.toAbsolutePath().normalize(), info.directory());
                assertEquals(List.of("complete"), info.installedVersions());

                Path missing = tempDirectory.resolve("missing-game-filter");
                GameDirectoryInfo missingInfo = inspectDirectory(services, missing);
                assertFalse(missingInfo.directoryExists());
                assertEquals(missing.toAbsolutePath().normalize(), missingInfo.directory());
                assertTrue(missingInfo.installedVersions().isEmpty());
            } finally {
                services.shutdown();
            }
        }
    }

    @Test
    void nullDirectoryReturnsCancelledHandle() throws Exception {
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-null"), tempDirectory.resolve("game-null")))) {
            backend.start();
            FrontendServices services = new FrontendServices(backend);
            try {
                AtomicBoolean callback = new AtomicBoolean();
                AsyncTaskHandle<GameDirectoryInfo> handle = services.inspectGameDirectory(
                        null,
                        info -> callback.set(true),
                        message -> callback.set(true));
                assertTrue(handle.isCancelled());
                assertFalse(callback.get());
            } finally {
                services.shutdown();
            }
        }
    }

    @Test
    void shutdownRejectsNewDirectoryScans() throws Exception {
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-shutdown"), tempDirectory.resolve("game-shutdown")))) {
            backend.start();
            FrontendServices services = new FrontendServices(backend);
            services.shutdown();
            AtomicBoolean callback = new AtomicBoolean();
            AsyncTaskHandle<GameDirectoryInfo> handle = services.inspectGameDirectory(
                    tempDirectory,
                    info -> callback.set(true),
                    message -> callback.set(true));
            assertTrue(handle.isCancelled());
            assertFalse(callback.get());
        }
    }

    @Test
    void cancelledDirectoryScanDoesNotInvokeStaleSuccessCallback() throws Exception {
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-cancel"), tempDirectory.resolve("game-cancel")))) {
            backend.start();
            FrontendServices services = new FrontendServices(backend);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch finished = new CountDownLatch(1);
            AtomicBoolean callback = new AtomicBoolean();
            try {
                AsyncTaskHandle<Void> handle = services.run(
                        FrontendServices.TaskLane.DIRECTORY_SCAN,
                        "cancelled-directory-scan",
                        () -> {
                            entered.countDown();
                            try {
                                if (!release.await(15, TimeUnit.SECONDS)) {
                                    throw new IOException("timed out waiting to release scan");
                                }
                                return null;
                            } finally {
                                finished.countDown();
                            }
                        },
                        ignored -> callback.set(true),
                        message -> callback.set(true));
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertTrue(handle.cancel());
                release.countDown();
                assertTrue(finished.await(5, TimeUnit.SECONDS));
                onFxThread(() -> null);
                assertFalse(callback.get());
            } finally {
                release.countDown();
                services.shutdown();
            }
        }
    }

    @Test
    void shutdownCancelsRunningAndQueuedDirectoryScans() throws Exception {
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-shutdown-queue"),
                tempDirectory.resolve("game-shutdown-queue")))) {
            backend.start();
            FrontendServices services = new FrontendServices(backend);
            CountDownLatch scanAEntered = new CountDownLatch(1);
            CountDownLatch releaseScanA = new CountDownLatch(1);
            CountDownLatch scanAFinished = new CountDownLatch(1);
            AtomicBoolean scanBRan = new AtomicBoolean();
            AtomicBoolean scanBCallback = new AtomicBoolean();
            try {
                AsyncTaskHandle<Void> scanA = services.run(
                        FrontendServices.TaskLane.DIRECTORY_SCAN,
                        "blocking-scan-a",
                        () -> {
                            scanAEntered.countDown();
                            try {
                                if (!releaseScanA.await(15, TimeUnit.SECONDS)) {
                                    throw new IOException("timed out waiting to release scan A");
                                }
                                return null;
                            } finally {
                                scanAFinished.countDown();
                            }
                        },
                        ignored -> {
                        },
                        message -> {
                        });
                assertTrue(scanAEntered.await(5, TimeUnit.SECONDS));
                AsyncTaskHandle<Void> scanB = services.run(
                        FrontendServices.TaskLane.DIRECTORY_SCAN,
                        "queued-scan-b",
                        () -> {
                            scanBRan.set(true);
                            return null;
                        },
                        ignored -> scanBCallback.set(true),
                        message -> scanBCallback.set(true));

                services.shutdown();

                assertTrue(scanA.isDone());
                assertTrue(scanA.isCancelled());
                assertTrue(scanB.isDone());
                assertTrue(scanB.isCancelled());
                assertFalse(scanBRan.get());
                assertFalse(scanBCallback.get());
                releaseScanA.countDown();
                assertTrue(scanAFinished.await(5, TimeUnit.SECONDS));
            } finally {
                releaseScanA.countDown();
                services.shutdown();
            }
        }
    }

    @Test
    void disposeCancelsQueuedSharedScanAndPreservesState() throws Exception {
        Path gameDirectory = Files.createDirectories(tempDirectory.resolve("game-dispose-queue"));
        Path versions = Files.createDirectories(gameDirectory.resolve("versions"));
        Path oldInstance = Files.createDirectories(versions.resolve("old"));
        Files.writeString(oldInstance.resolve("old.json"), "{}");

        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-dispose-queue"),
                tempDirectory.resolve("backend-dispose-queue")))) {
            backend.start();
            FrontendServices services = new FrontendServices(backend);
            HomeViewModel home = new HomeViewModel(services);
            LaunchSettings settings = new LaunchSettings(
                    2048, gameDirectory, true, "old",
                    JavaSelectionMode.AUTO, null, false, "");
            home.attachLaunchSettings(settings);
            CountDownLatch scanAEntered = new CountDownLatch(1);
            CountDownLatch releaseScanA = new CountDownLatch(1);
            CountDownLatch scanAFinished = new CountDownLatch(1);
            try {
                CountDownLatch initialDone = new CountDownLatch(1);
                AtomicReference<GameDirectoryInfo> initialInfo = new AtomicReference<>();
                onFxThread(() -> {
                    home.inspectHomeDirectory(gameDirectory, info -> {
                        initialInfo.set(info);
                        initialDone.countDown();
                    }, message -> initialDone.countDown());
                    return null;
                });
                assertTrue(initialDone.await(5, TimeUnit.SECONDS));
                assertEquals(List.of("old"), initialInfo.get().installedVersions());
                assertEquals(List.of("old"),
                        home.gameDirectoryInfoProperty().get().installedVersions());

                Path newInstance = Files.createDirectories(versions.resolve("new"));
                Files.writeString(newInstance.resolve("new.json"), "{}");

                services.run(FrontendServices.TaskLane.DIRECTORY_SCAN,
                        "blocking-directory-scan-a",
                        () -> {
                            scanAEntered.countDown();
                            try {
                                if (!releaseScanA.await(15, TimeUnit.SECONDS)) {
                                    throw new IOException("timed out waiting to release scan A");
                                }
                                return null;
                            } finally {
                                scanAFinished.countDown();
                            }
                        }, null, null);
                assertTrue(scanAEntered.await(5, TimeUnit.SECONDS));

                AtomicInteger callbacks = new AtomicInteger();
                AtomicInteger errors = new AtomicInteger();
                AtomicInteger inspected = new AtomicInteger();
                home.setOnGameDirectoryInspected(info -> inspected.incrementAndGet());
                AtomicReference<AsyncTaskHandle<GameDirectoryInfo>> queuedRef =
                        new AtomicReference<>();
                onFxThread(() -> {
                    queuedRef.set(home.inspectHomeDirectory(gameDirectory,
                            info -> callbacks.incrementAndGet(),
                            message -> errors.incrementAndGet()));
                    home.dispose();
                    return null;
                });

                AsyncTaskHandle<GameDirectoryInfo> queued = queuedRef.get();
                assertTrue(queued.isDone());
                assertTrue(queued.isCancelled());
                assertEquals(0, callbacks.get());
                assertEquals(0, errors.get());
                assertEquals(0, inspected.get());
                assertEquals(List.of("old"),
                        home.gameDirectoryInfoProperty().get().installedVersions());
                assertEquals("old", onFxThread(settings::selectedInstanceId));

                releaseScanA.countDown();
                assertTrue(scanAFinished.await(5, TimeUnit.SECONDS));
                onFxThread(() -> null);
                assertTrue(queued.isCancelled());
                assertEquals(0, callbacks.get());
                assertEquals(0, errors.get());
                assertEquals(List.of("old"),
                        home.gameDirectoryInfoProperty().get().installedVersions());
                assertEquals("old", onFxThread(settings::selectedInstanceId));
            } finally {
                releaseScanA.countDown();
                onFxThread(() -> {
                    home.dispose();
                    return null;
                });
                services.shutdown();
            }
        }
    }

    @Test
    void mainViewModelShutdownCancelsSharedDirectoryScan() throws Exception {
        Path gameDirectory = Files.createDirectories(tempDirectory.resolve("game-main-shutdown"));
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-main-shutdown"),
                tempDirectory.resolve("backend-main-shutdown")))) {
            backend.start();
            LaunchSettings settings = new LaunchSettings(
                    2048, gameDirectory, true, "selected-main",
                    JavaSelectionMode.AUTO, null, false, "");
            MainViewModel main = new MainViewModel(backend, settings, List.of());
            AtomicInteger callbacks = new AtomicInteger();
            AtomicInteger errors = new AtomicInteger();
            AtomicReference<AsyncTaskHandle<GameDirectoryInfo>> handleRef =
                    new AtomicReference<>();
            AtomicBoolean shutdown = new AtomicBoolean();
            try {
                onFxThread(() -> {
                    handleRef.set(main.homeViewModel().inspectHomeDirectory(
                            gameDirectory,
                            info -> callbacks.incrementAndGet(),
                            message -> errors.incrementAndGet()));
                    main.shutdown();
                    shutdown.set(true);
                    return null;
                });
                onFxThread(() -> null);

                AsyncTaskHandle<GameDirectoryInfo> handle = handleRef.get();
                assertTrue(handle.isDone());
                assertTrue(handle.isCancelled());
                assertEquals(0, callbacks.get());
                assertEquals(0, errors.get());
                assertNull(main.homeViewModel().gameDirectoryInfoProperty().get());
                assertEquals("selected-main", onFxThread(settings::selectedInstanceId));
            } finally {
                if (!shutdown.get()) {
                    onFxThread(() -> {
                        main.shutdown();
                        return null;
                    });
                }
            }
        }
    }

    private static GameDirectoryInfo inspectDirectory(FrontendServices services, Path directory)
            throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<GameDirectoryInfo> info = new AtomicReference<>();
        AtomicReference<String> error = new AtomicReference<>();
        services.inspectGameDirectory(directory, value -> {
            info.set(value);
            done.countDown();
        }, message -> {
            error.set(message);
            done.countDown();
        });
        assertTrue(done.await(5, TimeUnit.SECONDS), "目录扫描超时");
        assertNull(error.get());
        return info.get();
    }
}
