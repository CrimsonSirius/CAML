package org.chs.camlauncher.front.viewmodel.home;

import javafx.application.Platform;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.instance.layout.GameDirectoryInfo;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameDirectoryScanTest {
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
    void lateSuccessFromPreviousDirectoryDoesNotOverwriteCurrentScan() throws Exception {
        Path directoryA = tempDirectory.resolve("dir-a-late-success");
        Path directoryB = tempDirectory.resolve("dir-b-late-success");
        try (TestEnv env = openEnv("late-success", directoryA, "selected-a")) {
            AtomicInteger callbackA = new AtomicInteger();
            AtomicInteger callbackErrorsA = new AtomicInteger();
            AtomicInteger inspected = new AtomicInteger();
            env.home.setOnGameDirectoryInspected(info -> inspected.incrementAndGet());
            env.home.inspectHomeDirectory(directoryA,
                    info -> callbackA.incrementAndGet(),
                    message -> callbackErrorsA.incrementAndGet());
            ControlledScan scanA = env.services.scan(0);
            assertEquals(directoryA.toAbsolutePath().normalize(), scanA.directory());

            onFxThread(() -> {
                env.settings.setGameDirectory(directoryB);
                env.settings.setSelectedInstanceId("selected-b");
                env.home.inspectGameDirectory(directoryB);
                return null;
            });
            ControlledScan scanB = env.services.scan(1);
            assertEquals(directoryB.toAbsolutePath().normalize(), scanB.directory());
            onFxThread(() -> {
                scanB.succeed(info(directoryB, true, "selected-b"));
                return null;
            });
            assertEquals(directoryB.toAbsolutePath().normalize(),
                    env.home.gameDirectoryInfoProperty().get().directory());
            assertEquals("selected-b", onFxThread(env.settings::selectedInstanceId));
            assertEquals(0, callbackA.get());
            assertEquals(1, inspected.get());

            onFxThread(() -> {
                scanA.succeed(info(directoryA, true, "old-a"));
                return null;
            });
            assertEquals(directoryB.toAbsolutePath().normalize(),
                    env.home.gameDirectoryInfoProperty().get().directory());
            assertEquals("selected-b", onFxThread(env.settings::selectedInstanceId));
            assertEquals(0, callbackA.get());
            assertEquals(0, callbackErrorsA.get());
            assertEquals(1, inspected.get());
            assertEquals(2, env.services.scanCount());
        }
    }

    @Test
    void lateFailureFromPreviousDirectoryDoesNotOverwriteCurrentState() throws Exception {
        Path directoryA = tempDirectory.resolve("dir-a-late-failure");
        Path directoryB = tempDirectory.resolve("dir-b-late-failure");
        try (TestEnv env = openEnv("late-failure", directoryA, "selected-a")) {
            AtomicInteger callbackA = new AtomicInteger();
            AtomicInteger errorA = new AtomicInteger();
            env.home.inspectHomeDirectory(directoryA,
                    info -> callbackA.incrementAndGet(),
                    message -> errorA.incrementAndGet());
            ControlledScan scanA = env.services.scan(0);

            onFxThread(() -> {
                env.settings.setGameDirectory(directoryB);
                env.settings.setSelectedInstanceId("selected-b");
                env.home.inspectGameDirectory(directoryB);
                return null;
            });
            ControlledScan scanB = env.services.scan(1);
            onFxThread(() -> {
                scanB.succeed(info(directoryB, true, "selected-b"));
                return null;
            });

            onFxThread(() -> {
                scanA.fail("stale failure");
                return null;
            });
            assertEquals(directoryB.toAbsolutePath().normalize(),
                    env.home.gameDirectoryInfoProperty().get().directory());
            assertEquals("selected-b", onFxThread(env.settings::selectedInstanceId));
            assertEquals(0, callbackA.get());
            assertEquals(0, errorA.get());
        }
    }

    @Test
    void oldScanWithoutNewInstanceKeepsSelectionAndRefreshesOnce() throws Exception {
        Path directory = tempDirectory.resolve("dir-install-race");
        try (TestEnv env = openEnv("install-race", directory, "old")) {
            AtomicInteger callbacks = new AtomicInteger();
            AtomicInteger errors = new AtomicInteger();
            AtomicInteger inspected = new AtomicInteger();
            env.home.setOnGameDirectoryInspected(info -> inspected.incrementAndGet());
            env.home.inspectHomeDirectory(directory,
                    info -> callbacks.incrementAndGet(),
                    message -> errors.incrementAndGet());
            ControlledScan oldScan = env.services.scan(0);

            onFxThread(() -> {
                env.settings.setSelectedInstanceId("new-pack");
                return null;
            });
            onFxThread(() -> {
                oldScan.succeed(info(directory, true, "old"));
                return null;
            });
            assertEquals("new-pack", onFxThread(env.settings::selectedInstanceId));
            assertNull(env.home.gameDirectoryInfoProperty().get());
            assertEquals(0, callbacks.get());
            assertEquals(0, inspected.get());
            assertEquals(2, env.services.scanCount());

            ControlledScan refreshedScan = env.services.scan(1);
            assertEquals(directory.toAbsolutePath().normalize(), refreshedScan.directory());
            onFxThread(() -> {
                refreshedScan.succeed(info(directory, true, "new-pack", "old"));
                return null;
            });
            assertEquals(List.of("new-pack", "old"),
                    env.home.gameDirectoryInfoProperty().get().installedVersions());
            assertEquals("new-pack", onFxThread(env.settings::selectedInstanceId));
            assertEquals(1, callbacks.get());
            assertEquals(1, inspected.get());
            assertEquals(0, errors.get());
            assertEquals(2, env.services.scanCount());
        }
    }

    @Test
    void manualSelectionDuringScanIsPreserved() throws Exception {
        Path directory = tempDirectory.resolve("dir-manual-selection");
        try (TestEnv env = openEnv("manual-selection", directory, "first")) {
            AtomicInteger callbacks = new AtomicInteger();
            AsyncTaskHandle<GameDirectoryInfo> handle = env.home.inspectHomeDirectory(directory,
                    info -> callbacks.incrementAndGet(),
                    message -> {
                    });
            ControlledScan scan = env.services.scan(0);
            onFxThread(() -> {
                env.settings.setSelectedInstanceId("manual");
                return null;
            });
            onFxThread(() -> {
                scan.succeed(info(directory, true, "first", "manual"));
                return null;
            });
            assertEquals("manual", onFxThread(env.settings::selectedInstanceId));
            assertEquals(1, callbacks.get());
            assertEquals(1, env.services.scanCount());
            assertTrue(handle.isDone());
            assertFalse(handle.isCancelled());
        }
    }

    @Test
    void logicalHandleCancelsAutomaticRescan() throws Exception {
        Path directory = tempDirectory.resolve("dir-cancel-rescan");
        try (TestEnv env = openEnv("cancel-rescan", directory, "old")) {
            AtomicInteger callbacks = new AtomicInteger();
            AtomicInteger errors = new AtomicInteger();
            AsyncTaskHandle<GameDirectoryInfo> handle = env.home.inspectHomeDirectory(
                    directory,
                    info -> callbacks.incrementAndGet(),
                    message -> errors.incrementAndGet());
            ControlledScan firstScan = env.services.scan(0);

            onFxThread(() -> {
                env.settings.setSelectedInstanceId("new-pack");
                return null;
            });
            onFxThread(() -> {
                firstScan.succeed(info(directory, true, "old"));
                return null;
            });
            assertEquals(2, env.services.scanCount());
            assertFalse(handle.isDone());
            assertFalse(handle.isCancelled());

            ControlledScan refreshedScan = env.services.scan(1);
            assertTrue(onFxThread(handle::cancel));
            assertTrue(handle.isDone());
            assertTrue(handle.isCancelled());
            onFxThread(() -> {
                refreshedScan.succeed(info(directory, true, "new-pack"));
                return null;
            });
            assertEquals(0, callbacks.get());
            assertEquals(0, errors.get());
            assertNull(env.home.gameDirectoryInfoProperty().get());
            assertEquals("new-pack", onFxThread(env.settings::selectedInstanceId));
            assertEquals(2, env.services.scanCount());
        }
    }

    @Test
    void automaticRescanIsLimitedToOnePerLogicalRequest() throws Exception {
        Path directory = tempDirectory.resolve("dir-refresh-limit");
        try (TestEnv env = openEnv("refresh-limit", directory, "initial")) {
            AtomicInteger callbacks = new AtomicInteger();
            AtomicInteger errors = new AtomicInteger();
            AsyncTaskHandle<GameDirectoryInfo> handle = env.home.inspectHomeDirectory(
                    directory,
                    info -> callbacks.incrementAndGet(),
                    message -> errors.incrementAndGet());
            ControlledScan firstScan = env.services.scan(0);
            onFxThread(() -> {
                env.settings.setSelectedInstanceId("s1");
                env.settings.setSelectedInstanceId("s2");
                env.settings.setSelectedInstanceId("s3");
                env.settings.setSelectedInstanceId("s4");
                return null;
            });
            onFxThread(() -> {
                firstScan.succeed(info(directory, true, "old"));
                return null;
            });
            assertEquals(2, env.services.scanCount());
            assertFalse(handle.isDone());

            ControlledScan refreshedScan = env.services.scan(1);
            onFxThread(() -> {
                env.settings.setSelectedInstanceId("s5");
                env.settings.setSelectedInstanceId("s6");
                env.settings.setSelectedInstanceId("s7");
                env.settings.setSelectedInstanceId("s8");
                return null;
            });
            onFxThread(() -> {
                refreshedScan.succeed(info(directory, true, "old"));
                return null;
            });
            assertEquals(2, env.services.scanCount());
            assertEquals(1, callbacks.get());
            assertEquals(0, errors.get());
            assertEquals("s8", onFxThread(env.settings::selectedInstanceId));
            assertTrue(handle.isDone());
            assertFalse(handle.isCancelled());
            assertEquals(List.of("old"),
                    env.home.gameDirectoryInfoProperty().get().installedVersions());
        }
    }

    @Test
    void failedScanCompletesLogicalHandleWithoutRefresh() throws Exception {
        Path directory = tempDirectory.resolve("dir-scan-failure");
        try (TestEnv env = openEnv("scan-failure", directory, "selected-a")) {
            AtomicInteger callbacks = new AtomicInteger();
            AtomicInteger errors = new AtomicInteger();
            AsyncTaskHandle<GameDirectoryInfo> handle = env.home.inspectHomeDirectory(
                    directory,
                    info -> callbacks.incrementAndGet(),
                    message -> errors.incrementAndGet());
            ControlledScan scan = env.services.scan(0);
            onFxThread(() -> {
                scan.fail("scan failed");
                return null;
            });
            assertTrue(handle.isDone());
            assertFalse(handle.isCancelled());
            assertEquals(0, callbacks.get());
            assertEquals(1, errors.get());
            assertEquals(1, env.services.scanCount());
            assertNull(env.home.gameDirectoryInfoProperty().get());
            assertEquals("selected-a", onFxThread(env.settings::selectedInstanceId));
        }
    }

    @Test
    void rejectedScanCompletesLogicalHandleAsCancelled() throws Exception {
        Path directory = tempDirectory.resolve("dir-scan-rejected");
        try (TestEnv env = openEnv("scan-rejected", directory, "selected-a")) {
            AtomicInteger callbacks = new AtomicInteger();
            AtomicInteger errors = new AtomicInteger();
            env.services.rejectNextScan();
            AsyncTaskHandle<GameDirectoryInfo> handle = env.home.inspectHomeDirectory(
                    directory,
                    info -> callbacks.incrementAndGet(),
                    message -> errors.incrementAndGet());
            assertTrue(handle.isDone());
            assertTrue(handle.isCancelled());
            assertEquals(0, callbacks.get());
            assertEquals(0, errors.get());
            assertNull(env.home.gameDirectoryInfoProperty().get());
            assertEquals("selected-a", onFxThread(env.settings::selectedInstanceId));
        }
    }

    @Test
    void directoryChangeWithoutNewScanInvalidatesOldResult() throws Exception {
        Path directoryA = tempDirectory.resolve("dir-a-no-rescan");
        Path directoryB = tempDirectory.resolve("dir-b-no-rescan");
        try (TestEnv env = openEnv("no-rescan", directoryA, "selected-a")) {
            AtomicInteger callbacks = new AtomicInteger();
            env.home.inspectHomeDirectory(directoryA,
                    info -> callbacks.incrementAndGet(),
                    message -> {
                    });
            ControlledScan scanA = env.services.scan(0);
            onFxThread(() -> {
                env.settings.setGameDirectory(directoryB);
                env.settings.setSelectedInstanceId("selected-b");
                return null;
            });
            onFxThread(() -> {
                scanA.succeed(info(directoryA, true, "other"));
                return null;
            });
            assertNull(env.home.gameDirectoryInfoProperty().get());
            assertEquals("selected-b", onFxThread(env.settings::selectedInstanceId));
            assertEquals(0, callbacks.get());
            assertEquals(1, env.services.scanCount());
        }
    }

    @Test
    void normalizedEquivalentDirectoryIsAccepted() throws Exception {
        Path directory = tempDirectory.resolve("dir-normalized");
        Path equivalent = directory.resolve("nested").resolve("..");
        try (TestEnv env = openEnv("normalized", directory, "selected-a")) {
            AtomicInteger callbacks = new AtomicInteger();
            env.home.inspectHomeDirectory(equivalent,
                    info -> callbacks.incrementAndGet(),
                    message -> {
                    });
            ControlledScan scan = env.services.scan(0);
            onFxThread(() -> {
                scan.succeed(info(directory, true, "normalized-instance"));
                return null;
            });
            assertEquals(directory.toAbsolutePath().normalize(),
                    env.home.gameDirectoryInfoProperty().get().directory());
            assertEquals("normalized-instance", onFxThread(env.settings::selectedInstanceId));
            assertEquals(1, callbacks.get());
        }
    }

    @Test
    void previewOfOtherDirectoryStillDeliversResultWithoutChangingSharedState() throws Exception {
        Path currentDirectory = tempDirectory.resolve("dir-current");
        Path previewDirectory = tempDirectory.resolve("dir-preview");
        try (TestEnv env = openEnv("preview", currentDirectory, "selected-a")) {
            AtomicInteger callbacks = new AtomicInteger();
            env.home.inspectGameDirectory(previewDirectory,
                    info -> callbacks.incrementAndGet(),
                    message -> {
                    });
            ControlledScan scan = env.services.scan(0);
            onFxThread(() -> {
                scan.succeed(info(previewDirectory, true, "preview-instance"));
                return null;
            });
            assertEquals(1, callbacks.get());
            assertNull(env.home.gameDirectoryInfoProperty().get());
            assertEquals("selected-a", onFxThread(env.settings::selectedInstanceId));
        }
    }

    @Test
    void cancelledScanDoesNotInvokeStaleCallback() throws Exception {
        Path directory = tempDirectory.resolve("dir-cancelled");
        try (TestEnv env = openEnv("cancelled", directory, "selected-a")) {
            AtomicInteger callbacks = new AtomicInteger();
            AtomicInteger errors = new AtomicInteger();
            AsyncTaskHandle<GameDirectoryInfo> handle = env.home.inspectHomeDirectory(
                    directory,
                    info -> callbacks.incrementAndGet(),
                    message -> errors.incrementAndGet());
            ControlledScan scan = env.services.scan(0);
            assertTrue(onFxThread(handle::cancel));
            onFxThread(() -> {
                scan.succeed(info(directory, true, "stale-instance"));
                return null;
            });
            assertEquals(0, callbacks.get());
            assertEquals(0, errors.get());
            assertNull(env.home.gameDirectoryInfoProperty().get());
        }
    }

    @Test
    void queuedSuccessCallbackAfterDisposeDoesNotUpdateState() throws Exception {
        Path directory = tempDirectory.resolve("dir-dispose-queued-callback");
        try (TestEnv env = openEnv("dispose-queued", directory, "selected-a")) {
            AtomicInteger callbacks = new AtomicInteger();
            AtomicInteger errors = new AtomicInteger();
            AtomicInteger inspected = new AtomicInteger();
            env.home.setOnGameDirectoryInspected(info -> inspected.incrementAndGet());
            AtomicReference<AsyncTaskHandle<GameDirectoryInfo>> handleRef = new AtomicReference<>();
            onFxThread(() -> {
                handleRef.set(env.home.inspectHomeDirectory(directory,
                        info -> callbacks.incrementAndGet(),
                        message -> errors.incrementAndGet()));
                ControlledScan scan = env.services.scan(0);
                scan.queueSuccess(info(directory, true, "late-instance"));
                env.home.dispose();
                return null;
            });
            onFxThread(() -> null);

            AsyncTaskHandle<GameDirectoryInfo> handle = handleRef.get();
            assertTrue(handle.isDone());
            assertTrue(handle.isCancelled());
            assertEquals(0, callbacks.get());
            assertEquals(0, errors.get());
            assertEquals(0, inspected.get());
            assertNull(env.home.gameDirectoryInfoProperty().get());
            assertEquals("selected-a", onFxThread(env.settings::selectedInstanceId));
        }
    }

    @Test
    void disposeCancelsAutomaticRescanAndIgnoresLateResult() throws Exception {
        Path directory = tempDirectory.resolve("dir-dispose-rescan");
        try (TestEnv env = openEnv("dispose-rescan", directory, "old")) {
            AtomicInteger callbacks = new AtomicInteger();
            AtomicInteger errors = new AtomicInteger();
            AsyncTaskHandle<GameDirectoryInfo> handle = env.home.inspectHomeDirectory(
                    directory,
                    info -> callbacks.incrementAndGet(),
                    message -> errors.incrementAndGet());
            ControlledScan firstScan = env.services.scan(0);
            onFxThread(() -> {
                env.settings.setSelectedInstanceId("new-pack");
                return null;
            });
            onFxThread(() -> {
                firstScan.succeed(info(directory, true, "old"));
                return null;
            });
            assertEquals(2, env.services.scanCount());
            ControlledScan refreshedScan = env.services.scan(1);
            assertFalse(handle.isDone());

            onFxThread(() -> {
                env.home.dispose();
                return null;
            });

            assertTrue(handle.isDone());
            assertTrue(handle.isCancelled());
            assertTrue(refreshedScan.handle().isDone());
            assertTrue(refreshedScan.handle().isCancelled());

            AsyncTaskHandle<GameDirectoryInfo> rejected = onFxThread(
                    () -> env.home.inspectHomeDirectory(directory,
                            info -> callbacks.incrementAndGet(),
                            message -> errors.incrementAndGet()));
            assertTrue(rejected.isDone());
            assertTrue(rejected.isCancelled());
            assertEquals(2, env.services.scanCount());

            onFxThread(() -> {
                refreshedScan.succeed(info(directory, true, "new-pack"));
                return null;
            });
            assertEquals(0, callbacks.get());
            assertEquals(0, errors.get());
            assertNull(env.home.gameDirectoryInfoProperty().get());
            assertEquals("new-pack", onFxThread(env.settings::selectedInstanceId));
            assertEquals(2, env.services.scanCount());
        }
    }

    @Test
    void disposeIsIdempotentAndBlocksNewSharedScans() throws Exception {
        Path directory = tempDirectory.resolve("dir-dispose-once");
        try (TestEnv env = openEnv("dispose-once", directory, "selected-a")) {
            AtomicInteger callbacks = new AtomicInteger();
            AtomicInteger errors = new AtomicInteger();
            AsyncTaskHandle<GameDirectoryInfo> handle = env.home.inspectHomeDirectory(
                    directory,
                    info -> callbacks.incrementAndGet(),
                    message -> errors.incrementAndGet());
            ControlledScan scan = env.services.scan(0);

            onFxThread(() -> {
                env.home.dispose();
                env.home.dispose();
                return null;
            });
            assertTrue(handle.isDone());
            assertTrue(handle.isCancelled());
            assertTrue(scan.handle().isCancelled());

            AsyncTaskHandle<GameDirectoryInfo> afterDispose = onFxThread(
                    () -> env.home.inspectHomeDirectory(directory,
                            info -> callbacks.incrementAndGet(),
                            message -> errors.incrementAndGet()));
            assertTrue(afterDispose.isDone());
            assertTrue(afterDispose.isCancelled());

            onFxThread(() -> {
                env.home.onInstanceInstalled(directory, "new-instance");
                return null;
            });
            assertEquals(1, env.services.scanCount());
            assertEquals(0, callbacks.get());
            assertEquals(0, errors.get());
            assertNull(env.home.gameDirectoryInfoProperty().get());
            assertEquals("selected-a", onFxThread(env.settings::selectedInstanceId));
        }
    }

    @Test
    void propertyListenerDisposeStopsSelectionUpdateAndNotification() throws Exception {
        Path directory = tempDirectory.resolve("dir-listener-dispose");
        try (TestEnv env = openEnv("listener-dispose", directory, "selected-a")) {
            AtomicInteger callbacks = new AtomicInteger();
            AtomicInteger errors = new AtomicInteger();
            AtomicInteger inspected = new AtomicInteger();
            AtomicBoolean disposeOnce = new AtomicBoolean(true);
            env.home.setOnGameDirectoryInspected(info -> inspected.incrementAndGet());
            AsyncTaskHandle<GameDirectoryInfo> handle = env.home.inspectHomeDirectory(
                    directory,
                    info -> callbacks.incrementAndGet(),
                    message -> errors.incrementAndGet());
            ControlledScan scan = env.services.scan(0);
            onFxThread(() -> {
                env.home.gameDirectoryInfoProperty().addListener(
                        (observable, oldValue, newValue) -> {
                            if (newValue != null && disposeOnce.compareAndSet(true, false)) {
                                env.home.dispose();
                            }
                        });
                scan.succeed(info(directory, true, "new-instance"));
                return null;
            });

            assertTrue(handle.isDone());
            assertTrue(handle.isCancelled());
            assertEquals("selected-a", onFxThread(env.settings::selectedInstanceId));
            assertEquals(0, inspected.get());
            assertEquals(0, callbacks.get());
            assertEquals(0, errors.get());
            assertNotNull(env.home.gameDirectoryInfoProperty().get());
        }
    }

    @Test
    void propertyListenerDirectorySwitchDoesNotOverwriteNewSelection() throws Exception {
        Path directoryA = tempDirectory.resolve("dir-listener-switch-a");
        Path directoryB = tempDirectory.resolve("dir-listener-switch-b");
        try (TestEnv env = openEnv("listener-switch", directoryA, "A-selected")) {
            AtomicInteger oldCallbacks = new AtomicInteger();
            AtomicInteger newCallbacks = new AtomicInteger();
            AtomicInteger newErrors = new AtomicInteger();
            AtomicInteger inspected = new AtomicInteger();
            AtomicBoolean switchOnce = new AtomicBoolean(true);
            AtomicReference<AsyncTaskHandle<GameDirectoryInfo>> newHandleRef =
                    new AtomicReference<>();
            env.home.setOnGameDirectoryInspected(info -> inspected.incrementAndGet());
            AsyncTaskHandle<GameDirectoryInfo> oldHandle = env.home.inspectHomeDirectory(
                    directoryA,
                    info -> oldCallbacks.incrementAndGet(),
                    message -> {
                    });
            ControlledScan scanA = env.services.scan(0);
            onFxThread(() -> {
                env.home.gameDirectoryInfoProperty().addListener(
                        (observable, oldValue, newValue) -> {
                            if (newValue != null && switchOnce.compareAndSet(true, false)) {
                                env.settings.setGameDirectory(directoryB);
                                env.settings.setSelectedInstanceId("B-selected");
                                newHandleRef.set(env.home.inspectHomeDirectory(directoryB,
                                        info -> newCallbacks.incrementAndGet(),
                                        message -> newErrors.incrementAndGet()));
                            }
                        });
                scanA.succeed(info(directoryA, true, "A-instance"));
                return null;
            });

            assertTrue(oldHandle.isDone());
            assertTrue(oldHandle.isCancelled());
            assertEquals(2, env.services.scanCount());
            assertEquals("B-selected", onFxThread(env.settings::selectedInstanceId));
            assertEquals(0, oldCallbacks.get());
            assertEquals(0, inspected.get());

            ControlledScan scanB = env.services.scan(1);
            onFxThread(() -> {
                scanB.succeed(info(directoryB, true, "B-selected"));
                return null;
            });
            AsyncTaskHandle<GameDirectoryInfo> newHandle = newHandleRef.get();
            assertTrue(newHandle.isDone());
            assertFalse(newHandle.isCancelled());
            assertEquals("B-selected", onFxThread(env.settings::selectedInstanceId));
            assertEquals(directoryB.toAbsolutePath().normalize(),
                    env.home.gameDirectoryInfoProperty().get().directory());
            assertEquals(1, inspected.get());
            assertEquals(0, oldCallbacks.get());
            assertEquals(1, newCallbacks.get());
            assertEquals(0, newErrors.get());
        }
    }

    @Test
    void successCallbackExceptionTerminatesLogicalOperation() throws Exception {
        Path directory = tempDirectory.resolve("dir-callback-exception");
        try (TestEnv env = openEnv("callback-exception", directory, "selected-a")) {
            AtomicInteger errors = new AtomicInteger();
            AsyncTaskHandle<GameDirectoryInfo> handle = env.home.inspectHomeDirectory(
                    directory,
                    info -> {
                        throw new IllegalArgumentException("callback boom");
                    },
                    message -> errors.incrementAndGet());
            ControlledScan scan = env.services.scan(0);
            Throwable failure = onFxThreadCapture(
                    () -> scan.succeed(info(directory, true, "instance")));
            assertInstanceOf(IllegalArgumentException.class, failure);
            assertEquals("callback boom", failure.getMessage());
            assertTrue(handle.isDone());
            assertFalse(handle.isCancelled());
            assertEquals(0, errors.get());

            AtomicInteger nextCallbacks = new AtomicInteger();
            AsyncTaskHandle<GameDirectoryInfo> next = env.home.inspectHomeDirectory(
                    directory,
                    info -> nextCallbacks.incrementAndGet(),
                    message -> errors.incrementAndGet());
            ControlledScan nextScan = env.services.scan(1);
            Throwable nextFailure = onFxThreadCapture(
                    () -> nextScan.succeed(info(directory, true, "instance")));
            assertNull(nextFailure);
            assertTrue(next.isDone());
            assertFalse(next.isCancelled());
            assertEquals(1, nextCallbacks.get());
        }
    }

    @Test
    void errorCallbackExceptionTerminatesLogicalOperation() throws Exception {
        Path directory = tempDirectory.resolve("dir-error-callback-exception");
        try (TestEnv env = openEnv("error-callback-exception", directory, "selected-a")) {
            AtomicInteger callbacks = new AtomicInteger();
            AtomicInteger errors = new AtomicInteger();
            AsyncTaskHandle<GameDirectoryInfo> handle = env.home.inspectHomeDirectory(
                    directory,
                    info -> callbacks.incrementAndGet(),
                    message -> {
                        errors.incrementAndGet();
                        throw new IllegalStateException("error boom");
                    });
            ControlledScan scan = env.services.scan(0);
            Throwable failure = onFxThreadCapture(() -> scan.fail("scan failed"));
            assertInstanceOf(IllegalStateException.class, failure);
            assertEquals("error boom", failure.getMessage());
            assertTrue(handle.isDone());
            assertFalse(handle.isCancelled());
            assertEquals(0, callbacks.get());
            assertEquals(1, errors.get());
            assertNull(env.home.gameDirectoryInfoProperty().get());

            AtomicInteger nextCallbacks = new AtomicInteger();
            AtomicInteger nextErrors = new AtomicInteger();
            AsyncTaskHandle<GameDirectoryInfo> next = env.home.inspectHomeDirectory(
                    directory,
                    info -> nextCallbacks.incrementAndGet(),
                    message -> nextErrors.incrementAndGet());
            ControlledScan nextScan = env.services.scan(1);
            assertNull(onFxThreadCapture(
                    () -> nextScan.succeed(info(directory, true, "instance"))));
            assertTrue(next.isDone());
            assertFalse(next.isCancelled());
            assertEquals(1, nextCallbacks.get());
            assertEquals(0, nextErrors.get());
        }
    }

    @Test
    void inspectedNotificationExceptionTerminatesLogicalOperation() throws Exception {
        Path directory = tempDirectory.resolve("dir-inspected-exception");
        try (TestEnv env = openEnv("inspected-exception", directory, "selected-a")) {
            AtomicInteger inspected = new AtomicInteger();
            AtomicInteger callbacks = new AtomicInteger();
            AtomicInteger errors = new AtomicInteger();
            env.home.setOnGameDirectoryInspected(info -> {
                inspected.incrementAndGet();
                throw new IllegalStateException("inspected boom");
            });
            AsyncTaskHandle<GameDirectoryInfo> handle = env.home.inspectHomeDirectory(
                    directory,
                    info -> callbacks.incrementAndGet(),
                    message -> errors.incrementAndGet());
            ControlledScan scan = env.services.scan(0);
            Throwable failure = onFxThreadCapture(
                    () -> scan.succeed(info(directory, true, "instance")));
            assertInstanceOf(IllegalStateException.class, failure);
            assertEquals("inspected boom", failure.getMessage());
            assertTrue(handle.isDone());
            assertFalse(handle.isCancelled());
            assertEquals(1, inspected.get());
            assertEquals(0, callbacks.get());
            assertEquals(0, errors.get());
            assertNotNull(env.home.gameDirectoryInfoProperty().get());

            env.home.setOnGameDirectoryInspected(info -> {
            });
            AsyncTaskHandle<GameDirectoryInfo> next = env.home.inspectHomeDirectory(
                    directory,
                    info -> callbacks.incrementAndGet(),
                    message -> errors.incrementAndGet());
            ControlledScan nextScan = env.services.scan(1);
            assertNull(onFxThreadCapture(
                    () -> nextScan.succeed(info(directory, true, "instance"))));
            assertTrue(next.isDone());
            assertEquals(1, callbacks.get());
        }
    }

    @Test
    void inspectedCallbackTriggeringNewScanIsNotClearedByException() throws Exception {
        Path directory = tempDirectory.resolve("dir-inspected-new-scan");
        try (TestEnv env = openEnv("inspected-new-scan", directory, "instance")) {
            AtomicInteger callbacks = new AtomicInteger();
            AtomicInteger newCallbacks = new AtomicInteger();
            env.home.setOnGameDirectoryInspected(info -> {
                env.home.inspectHomeDirectory(directory,
                        newInfo -> newCallbacks.incrementAndGet(),
                        message -> {
                        });
                throw new IllegalStateException("inspected boom");
            });
            AsyncTaskHandle<GameDirectoryInfo> oldHandle = env.home.inspectHomeDirectory(
                    directory,
                    info -> callbacks.incrementAndGet(),
                    message -> {
                    });
            ControlledScan first = env.services.scan(0);
            Throwable failure = onFxThreadCapture(
                    () -> first.succeed(info(directory, true, "instance")));
            assertInstanceOf(IllegalStateException.class, failure);
            assertTrue(oldHandle.isDone());
            assertTrue(oldHandle.isCancelled());
            assertEquals(2, env.services.scanCount());

            env.home.setOnGameDirectoryInspected(info -> {
            });
            ControlledScan second = env.services.scan(1);
            assertNull(onFxThreadCapture(
                    () -> second.succeed(info(directory, true, "instance", "other"))));
            assertEquals("instance", onFxThread(env.settings::selectedInstanceId));
            assertEquals(0, callbacks.get());
            assertEquals(1, newCallbacks.get());
            assertEquals(List.of("instance", "other"),
                    env.home.gameDirectoryInfoProperty().get().installedVersions());
        }
    }

    private TestEnv openEnv(String name, Path gameDirectory, String selectedInstanceId)
            throws Exception {
        CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-" + name), tempDirectory.resolve("backend-" + name)));
        backend.start();
        ControlledServices services = new ControlledServices(backend);
        HomeViewModel home = new HomeViewModel(services);
        LaunchSettings settings = new LaunchSettings(
                2048, gameDirectory, true, selectedInstanceId,
                JavaSelectionMode.AUTO, null, false, "");
        home.attachLaunchSettings(settings);
        return new TestEnv(backend, services, home, settings);
    }

    private static GameDirectoryInfo info(Path directory, boolean exists, String... versions) {
        return new GameDirectoryInfo(directory.toAbsolutePath().normalize(), exists, List.of(versions));
    }

    private static Throwable onFxThreadCapture(Runnable action) throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                action.run();
            } catch (Throwable error) {
                failure.set(error);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS), "JavaFX 回调超时");
        return failure.get();
    }

    private static final class TestEnv implements AutoCloseable {
        private final CAMLBackend backend;
        private final ControlledServices services;
        private final HomeViewModel home;
        private final LaunchSettings settings;

        private TestEnv(CAMLBackend backend, ControlledServices services,
                        HomeViewModel home, LaunchSettings settings) {
            this.backend = backend;
            this.services = services;
            this.home = home;
            this.settings = settings;
        }

        @Override
        public void close() {
            services.shutdown();
            backend.close();
        }
    }

    private static final class ControlledServices extends FrontendServices {
        private final List<ControlledScan> scans = new CopyOnWriteArrayList<>();
        private volatile boolean rejectNextScan;

        private ControlledServices(CAMLBackend backend) {
            super(backend);
        }

        @Override
        public AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(
                Path directory, Consumer<GameDirectoryInfo> callback, Consumer<String> onError) {
            if (rejectNextScan) {
                rejectNextScan = false;
                return AsyncTaskHandle.cancelled();
            }
            ControlledScan scan = new ControlledScan(directory, callback, onError);
            scans.add(scan);
            return scan.handle();
        }

        private void rejectNextScan() {
            rejectNextScan = true;
        }

        private ControlledScan scan(int index) {
            return scans.get(index);
        }

        private int scanCount() {
            return scans.size();
        }
    }

    private static final class ControlledScan {
        private final Path directory;
        private final Consumer<GameDirectoryInfo> callback;
        private final Consumer<String> onError;
        private final CompletableFuture<GameDirectoryInfo> completion = new CompletableFuture<>();
        private final AsyncTaskHandle<GameDirectoryInfo> handle =
                new AsyncTaskHandle<>(completion, completion);

        private ControlledScan(Path directory, Consumer<GameDirectoryInfo> callback,
                               Consumer<String> onError) {
            this.directory = directory == null ? null : directory.toAbsolutePath().normalize();
            this.callback = callback;
            this.onError = onError;
        }

        private Path directory() {
            return directory;
        }

        private AsyncTaskHandle<GameDirectoryInfo> handle() {
            return handle;
        }

        private void succeed(GameDirectoryInfo info) {
            if (handle.isCancelled() || completion.isDone()) {
                return;
            }
            completion.complete(info);
            if (callback != null) {
                callback.accept(info);
            }
        }

        private void queueSuccess(GameDirectoryInfo info) {
            if (handle.isCancelled() || completion.isDone()) {
                return;
            }
            completion.complete(info);
            if (callback != null) {
                Platform.runLater(() -> callback.accept(info));
            }
        }

        private void fail(String message) {
            if (handle.isCancelled() || completion.isDone()) {
                return;
            }
            completion.completeExceptionally(new IOException(message));
            if (onError != null) {
                onError.accept(message);
            }
        }
    }
}
