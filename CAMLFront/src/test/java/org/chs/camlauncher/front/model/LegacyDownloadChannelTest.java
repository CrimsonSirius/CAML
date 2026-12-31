package org.chs.camlauncher.front.model;

import javafx.application.Platform;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.language.contract.LanguageDescriptor;
import org.chs.camlauncher.backend.language.contract.LanguageTextProvider;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.text.UiTextTestProviderScope;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RunnableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyDownloadChannelTest {
    @TempDir
    Path tempDirectory;

    private final List<FrontendServices> openedServices = new ArrayList<>();
    private CAMLBackend backend;
    private UiTextTestScope uiText;

    @BeforeAll
    static void startToolkit() throws Exception {
        FxTestSupport.ensureStarted();
    }

    @BeforeEach
    void setUp() throws Exception {
        uiText = UiTextTestScope.initialize(tempDirectory.resolve("ui"));
        backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("backend-data"), tempDirectory.resolve("backend-game")));
    }

    @AfterEach
    void tearDown() {
        for (FrontendServices services : openedServices) {
            services.shutdown();
        }
        if (backend != null) {
            backend.close();
        }
        if (uiText != null) {
            uiText.close();
        }
    }

    @Test
    void legacyQueuedTaskCannotStartAfterChannelShutdownGate() throws Exception {
        assertQueuedLegacyTasksCannotStartAfterShutdownGate(1);
    }

    @Test
    void legacyQueuedTaskCannotStartBetweenTwoShutdownCancellations() throws Exception {
        assertQueuedLegacyTasksCannotStartAfterShutdownGate(2);
    }

    @Test
    void legacySubmissionDuringManagedCancellationTranslationIsRejected() throws Exception {
        assertSubmissionClosedDuringManagedCancellationTranslation(false);
    }

    @Test
    void fullShutdownClosesBothSubmissionEntrancesAtomically() throws Exception {
        assertSubmissionClosedDuringManagedCancellationTranslation(true);
    }

    @Test
    void shutdownCompletesQueuedLegacyHandleAsCancelled() throws Exception {
        ExecutorService executor = newTestDownloadExecutor();
        FrontendServices services = openServices(executor);
        CountDownLatch runningEntered = new CountDownLatch(1);
        services.runDownload("legacy-running", () -> {
            runningEntered.countDown();
            try {
                new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                return null;
            } catch (InterruptedException interrupted) {
                throw interrupted;
            }
        }, null, null);
        assertTrue(runningEntered.await(5, TimeUnit.SECONDS));

        AtomicInteger queuedRuns = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AsyncTaskHandle<Void> queued = services.runDownload("legacy-queued", () -> {
            queuedRuns.incrementAndGet();
            return null;
        }, value -> successCalls.incrementAndGet(), message -> errorCalls.incrementAndGet());

        services.shutdown();
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        onFxThread(() -> null);

        assertEquals(0, queuedRuns.get());
        assertEquals(0, successCalls.get());
        assertEquals(0, errorCalls.get());
        assertTrue(queued.isDone());
        assertTrue(queued.isCancelled());
    }

    @Test
    void shutdownCancelsRunningLegacyHandleWithoutLateSuccess() throws Exception {
        ExecutorService executor = newTestDownloadExecutor();
        FrontendServices services = openServices(executor);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AsyncTaskHandle<String> running = services.runDownload("legacy-running-return", () -> {
            entered.countDown();
            try {
                new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                return "unexpected";
            } catch (InterruptedException failure) {
                interrupted.countDown();
                return "late success";
            }
        }, value -> successCalls.incrementAndGet(), message -> errorCalls.incrementAndGet());

        assertTrue(entered.await(5, TimeUnit.SECONDS));
        services.shutdown();
        assertTrue(interrupted.await(5, TimeUnit.SECONDS));
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        onFxThread(() -> null);

        assertEquals(0, successCalls.get());
        assertEquals(0, errorCalls.get());
        assertTrue(running.isDone());
        assertTrue(running.isCancelled());
    }

    @Test
    void shutdownBeforeLegacySubmitReturnsCompletesHandle() throws Exception {
        SubmitPausingExecutor executor = new SubmitPausingExecutor();
        FrontendServices services = openServices(executor);
        CountDownLatch runningEntered = new CountDownLatch(1);
        services.runDownload("legacy-binding-blocker", () -> {
            runningEntered.countDown();
            try {
                new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                return null;
            } catch (InterruptedException interrupted) {
                throw interrupted;
            }
        }, null, null);
        assertTrue(runningEntered.await(5, TimeUnit.SECONDS));

        AtomicInteger queuedRuns = new AtomicInteger();
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AtomicReference<AsyncTaskHandle<Void>> handleRef = new AtomicReference<>();
        AtomicReference<Throwable> submitFailure = new AtomicReference<>();
        executor.pauseAfterNextExecute();
        Thread submitThread = new Thread(() -> {
            try {
                handleRef.set(services.runDownload("legacy-binding-race", () -> {
                    queuedRuns.incrementAndGet();
                    return null;
                }, value -> successCalls.incrementAndGet(), message -> errorCalls.incrementAndGet()));
            } catch (Throwable failure) {
                submitFailure.set(failure);
            }
        }, "legacy-binding-race-submit");
        submitThread.start();
        try {
            assertTrue(executor.submitPaused.await(5, TimeUnit.SECONDS));
            services.shutdown();
        } finally {
            executor.releaseSubmit.countDown();
            submitThread.join(5_000);
            executor.shutdownNow();
        }

        assertNull(submitFailure.get());
        assertFalse(submitThread.isAlive());
        AsyncTaskHandle<Void> handle = handleRef.get();
        assertTrue(handle != null);
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        onFxThread(() -> null);
        assertEquals(0, queuedRuns.get());
        assertEquals(0, successCalls.get());
        assertEquals(0, errorCalls.get());
        assertTrue(handle.isDone());
        assertTrue(handle.isCancelled());
    }

    @Test
    void legacySubmissionExceptionDoesNotLeakRegistration() throws Exception {
        assertLegacySubmissionFailureCleansUp(new IllegalStateException("submit runtime failure"));
        assertLegacySubmissionFailureCleansUp(new AssertionError("submit error"));
    }

    @Test
    void legacySuccessQueuedOnFxIsSuppressedAfterShutdown() throws Exception {
        assertQueuedLegacyCallbackSuppressedAfterShutdown(false);
    }

    @Test
    void legacyFailureQueuedOnFxIsSuppressedAfterShutdown() throws Exception {
        assertQueuedLegacyCallbackSuppressedAfterShutdown(true);
    }

    @Test
    void legacySuccessDuringShutdownDoesNotReachFx() throws Exception {
        assertLegacyCompletionDuringShutdownDoesNotReachFx(false);
    }

    @Test
    void legacyFailureDuringShutdownDoesNotReachFx() throws Exception {
        assertLegacyCompletionDuringShutdownDoesNotReachFx(true);
    }

    @Test
    void managedOnlyShutdownDoesNotSuppressLegacyCallbacks() throws Exception {
        FrontendServices services = openServices();
        services.shutdownManagedDownloads();
        CountDownLatch success = new CountDownLatch(1);
        CountDownLatch error = new CountDownLatch(1);
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();

        AsyncTaskHandle<String> successHandle = services.runDownload(
                "legacy-after-managed-shutdown-success",
                () -> "legacy success",
                value -> {
                    successCalls.incrementAndGet();
                    success.countDown();
                },
                message -> { });
        AsyncTaskHandle<Void> failureHandle = services.runDownload(
                "legacy-after-managed-shutdown-failure",
                () -> {
                    throw new IOException("legacy failure after managed shutdown");
                },
                value -> { },
                message -> {
                    errorCalls.incrementAndGet();
                    error.countDown();
                });

        assertTrue(success.await(5, TimeUnit.SECONDS));
        assertTrue(error.await(5, TimeUnit.SECONDS));
        onFxThread(() -> null);
        assertTrue(successHandle.isDone());
        assertFalse(successHandle.isCancelled());
        assertTrue(failureHandle.isDone());
        assertFalse(failureHandle.isCancelled());
        assertEquals(1, successCalls.get());
        assertEquals(1, errorCalls.get());
    }

    private void assertQueuedLegacyCallbackSuppressedAfterShutdown(boolean fail) throws Exception {
        ExecutorService executor = newTestDownloadExecutor();
        FrontendServices services = openServices(executor);
        CountDownLatch fxBlocked = new CountDownLatch(1);
        CountDownLatch releaseFx = new CountDownLatch(1);
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AsyncTaskHandle<String> handle = null;
        blockFxThread(fxBlocked, releaseFx);
        try {
            assertTrue(fxBlocked.await(5, TimeUnit.SECONDS));
            handle = services.runDownload("legacy-fx-queued", () -> {
                if (fail) {
                    throw new IOException("legacy queued failure");
                }
                return "legacy queued success";
            }, value -> successCalls.incrementAndGet(), message -> errorCalls.incrementAndGet());
            CountDownLatch workerDrained = new CountDownLatch(1);
            executor.execute(workerDrained::countDown);
            assertTrue(workerDrained.await(5, TimeUnit.SECONDS));
            assertTrue(handle.isDone());
            assertFalse(handle.isCancelled());
            services.shutdown();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        } finally {
            releaseFx.countDown();
        }
        onFxThread(() -> null);
        assertTrue(handle != null);
        assertTrue(handle.isDone());
        assertFalse(handle.isCancelled());
        assertEquals(0, successCalls.get());
        assertEquals(0, errorCalls.get());
    }

    private void assertLegacyCompletionDuringShutdownDoesNotReachFx(boolean fail) throws Exception {
        ExecutorService executor = newTestDownloadExecutor();
        FrontendServices services = openServices(executor);
        CountDownLatch businessEntered = new CountDownLatch(1);
        CountDownLatch releaseBusiness = new CountDownLatch(1);
        AtomicInteger successCalls = new AtomicInteger();
        AtomicInteger errorCalls = new AtomicInteger();
        AsyncTaskHandle<String> handle = services.runDownload("legacy-during-shutdown", () -> {
            businessEntered.countDown();
            if (!releaseBusiness.await(30, TimeUnit.SECONDS)) {
                throw new IOException("legacy business timed out");
            }
            if (fail) {
                throw new IOException("legacy failure during shutdown");
            }
            return "legacy success during shutdown";
        }, value -> successCalls.incrementAndGet(), message -> errorCalls.incrementAndGet());
        assertTrue(businessEntered.await(5, TimeUnit.SECONDS));

        DownloadTask.Managed managed = managed("r8b-managed-queued");
        services.submitDownloadTask("r8b-managed-queued", managed.control(), () -> "unexpected",
                value -> { }, message -> { });
        assertEquals(DownloadTaskState.QUEUED, managed.task().state());

        CountDownLatch translationEntered = new CountDownLatch(1);
        CountDownLatch releaseTranslation = new CountDownLatch(1);
        AtomicReference<Throwable> shutdownFailure = new AtomicReference<>();
        Thread shutdownThread = new Thread(() -> {
            try {
                services.shutdown();
            } catch (Throwable failure) {
                shutdownFailure.set(failure);
            }
        }, "r8b-legacy-shutdown");
        try (UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                pausingProvider("download.progress.cancelledHint", translationEntered,
                        releaseTranslation, new AtomicBoolean()))) {
            try {
                shutdownThread.start();
                assertTrue(translationEntered.await(5, TimeUnit.SECONDS));
                releaseBusiness.countDown();
                CountDownLatch workerDrained = new CountDownLatch(1);
                executor.execute(workerDrained::countDown);
                assertTrue(workerDrained.await(5, TimeUnit.SECONDS));
                assertTrue(handle.isDone());
                assertFalse(handle.isCancelled());
            } finally {
                releaseBusiness.countDown();
                releaseTranslation.countDown();
                shutdownThread.join(5_000);
            }
        }

        assertNull(shutdownFailure.get());
        assertFalse(shutdownThread.isAlive());
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        onFxThread(() -> null);
        assertTrue(handle.isDone());
        assertFalse(handle.isCancelled());
        assertEquals(0, successCalls.get());
        assertEquals(0, errorCalls.get());
    }

    private void assertQueuedLegacyTasksCannotStartAfterShutdownGate(int queuedCount) throws Exception {
        PausingCancelExecutor executor = new PausingCancelExecutor();
        FrontendServices services = openServices(executor, executor::newLegacyFutureTask);
        CountDownLatch runningEntered = new CountDownLatch(1);
        CountDownLatch runningExited = new CountDownLatch(1);
        AtomicInteger runningInterrupts = new AtomicInteger();
        services.runDownload("legacy-running", () -> {
            runningEntered.countDown();
            try {
                new CountDownLatch(1).await(30, TimeUnit.SECONDS);
                return null;
            } catch (InterruptedException interrupted) {
                runningInterrupts.incrementAndGet();
                throw interrupted;
            } finally {
                runningExited.countDown();
            }
        }, null, null);
        assertTrue(runningEntered.await(5, TimeUnit.SECONDS));

        AtomicInteger queuedRuns = new AtomicInteger();
        List<AsyncTaskHandle<Void>> handles = new ArrayList<>();
        for (int index = 0; index < queuedCount; index++) {
            handles.add(services.runDownload("legacy-queued-" + index, () -> {
                queuedRuns.incrementAndGet();
                return null;
            }, null, null));
        }

        CountDownLatch sentinel = new CountDownLatch(1);
        AtomicReference<Throwable> shutdownFailure = new AtomicReference<>();
        Thread shutdownThread = new Thread(() -> {
            try {
                services.shutdown();
            } catch (Throwable failure) {
                shutdownFailure.set(failure);
            }
        }, "legacy-shutdown-gate");
        try {
            shutdownThread.start();
            assertTrue(executor.firstCancelEntered.await(5, TimeUnit.SECONDS));
            assertTrue(runningExited.await(5, TimeUnit.SECONDS));
            executor.execute(sentinel::countDown);
            assertTrue(sentinel.await(5, TimeUnit.SECONDS));
            assertEquals(0, queuedRuns.get());
            for (AsyncTaskHandle<Void> handle : handles) {
                assertTrue(handle.isDone());
                assertTrue(handle.isCancelled());
            }
        } finally {
            executor.releaseFirstCancel.countDown();
            shutdownThread.join(5_000);
            executor.shutdownNow();
        }

        assertNull(shutdownFailure.get());
        assertFalse(shutdownThread.isAlive());
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(1, runningInterrupts.get());
        assertEquals(0, queuedRuns.get());
        for (AsyncTaskHandle<Void> handle : handles) {
            assertTrue(handle.isDone());
            assertTrue(handle.isCancelled());
        }
    }

    private void assertSubmissionClosedDuringManagedCancellationTranslation(boolean checkManagedSubmission)
            throws Exception {
        ExecutorService executor = newTestDownloadExecutor();
        FrontendServices services = openServices(executor);
        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        services.runDownload("legacy-blocker", () -> {
            blockerEntered.countDown();
            try {
                if (!releaseBlocker.await(30, TimeUnit.SECONDS)) {
                    throw new IOException("blocker timed out");
                }
                return null;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return null;
            }
        }, null, null);
        assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

        DownloadTask.Managed queued = managed("shutdown-translation-queued");
        services.submitDownloadTask("shutdown-translation-queued", queued.control(), () -> "unexpected",
                value -> { }, message -> { });
        assertEquals(DownloadTaskState.QUEUED, queued.task().state());

        CountDownLatch translationEntered = new CountDownLatch(1);
        CountDownLatch releaseTranslation = new CountDownLatch(1);
        AtomicReference<Throwable> shutdownFailure = new AtomicReference<>();
        Thread shutdownThread = new Thread(() -> {
            try {
                services.shutdown();
            } catch (Throwable failure) {
                shutdownFailure.set(failure);
            }
        }, "full-shutdown-translation-pause");
        AtomicInteger lateLegacyRuns = new AtomicInteger();
        AtomicInteger lateManagedRuns = new AtomicInteger();
        try (UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                pausingProvider("download.progress.cancelledHint", translationEntered,
                        releaseTranslation, new AtomicBoolean()))) {
            try {
                shutdownThread.start();
                assertTrue(translationEntered.await(5, TimeUnit.SECONDS));
                assertTrue(services.isManagedDownloadsShutdown());

                AsyncTaskHandle<Void> lateLegacy = services.runDownload("late-legacy", () -> {
                    lateLegacyRuns.incrementAndGet();
                    return null;
                }, null, null);
                assertTrue(lateLegacy.isDone());
                assertTrue(lateLegacy.isCancelled());

                if (checkManagedSubmission) {
                    DownloadTask.Managed lateManaged = managed("late-managed");
                    FrontendServices.Submission submission = services.submitDownloadTask(
                            "late-managed", lateManaged.control(), () -> {
                                lateManagedRuns.incrementAndGet();
                                return "unexpected";
                            }, value -> { }, message -> { });
                    assertEquals(FrontendServices.Submission.ALREADY_CANCELLED, submission);
                    assertEquals(DownloadTaskState.CANCELLED, lateManaged.task().state());
                }

                releaseBlocker.countDown();
                CountDownLatch sentinel = new CountDownLatch(1);
                executor.execute(sentinel::countDown);
                assertTrue(sentinel.await(5, TimeUnit.SECONDS));
                assertEquals(0, lateLegacyRuns.get());
                assertEquals(0, lateManagedRuns.get());
            } finally {
                releaseBlocker.countDown();
                releaseTranslation.countDown();
                shutdownThread.join(5_000);
            }
        }

        assertNull(shutdownFailure.get());
        assertFalse(shutdownThread.isAlive());
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(DownloadTaskState.CANCELLED, queued.task().state());
        assertEquals(0, services.activeManagedDownloadCount());
        assertEquals(0, lateLegacyRuns.get());
        assertEquals(0, lateManagedRuns.get());
    }

    private void assertLegacySubmissionFailureCleansUp(Throwable failure) throws Exception {
        AbstractExecutorService failingExecutor = new AbstractExecutorService() {
            @Override
            public void shutdown() {
            }

            @Override
            public List<Runnable> shutdownNow() {
                return List.of();
            }

            @Override
            public boolean isShutdown() {
                return false;
            }

            @Override
            public boolean isTerminated() {
                return false;
            }

            @Override
            public boolean awaitTermination(long timeout, TimeUnit unit) {
                return true;
            }

            @Override
            public void execute(Runnable command) {
                if (failure instanceof RuntimeException runtime) {
                    throw runtime;
                }
                if (failure instanceof Error error) {
                    throw error;
                }
                throw new AssertionError(failure);
            }
        };
        FrontendServices services = openServices(failingExecutor);
        Throwable thrown = assertThrows(Throwable.class, () -> services.runDownload("legacy-submit-failure",
                () -> null, null, null));
        assertSame(failure, thrown);
        assertEquals(0, services.activeLegacyDownloadCount());
    }

    private FrontendServices openServices() {
        FrontendServices services = new FrontendServices(backend);
        openedServices.add(services);
        return services;
    }

    private FrontendServices openServices(ExecutorService downloadExecutor) {
        FrontendServices services = new FrontendServices(backend, downloadExecutor);
        openedServices.add(services);
        return services;
    }

    private FrontendServices openServices(ExecutorService downloadExecutor,
                                          LegacyDownloadAdapter.FutureTaskFactory factory) {
        FrontendServices services = new FrontendServices(backend, downloadExecutor, factory);
        openedServices.add(services);
        return services;
    }

    private static DownloadTask.Managed managed(String subject) {
        return DownloadTask.createManaged(
                "download.progress.title", new Object[]{subject}, subject);
    }

    private static void blockFxThread(CountDownLatch blocked, CountDownLatch release) {
        Platform.runLater(() -> {
            blocked.countDown();
            try {
                if (!release.await(30, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("timed out waiting to release JavaFX thread");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private static ExecutorService newTestDownloadExecutor() {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "caml-legacy-download-test-worker");
            thread.setDaemon(true);
            return thread;
        });
    }

    private static LanguageTextProvider pausingProvider(String pausedKey,
                                                         CountDownLatch entered,
                                                         CountDownLatch release,
                                                         AtomicBoolean paused) {
        return uiProvider(key -> {
            if (pausedKey.equals(key) && paused.compareAndSet(false, true)) {
                entered.countDown();
                try {
                    if (!release.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("timed out waiting to release translation");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("translation interrupted", interrupted);
                }
            }
            return "translated-" + key;
        });
    }

    private static LanguageTextProvider uiProvider(Function<String, String> textHandler) {
        return new LanguageTextProvider() {
            @Override
            public String text(String key, Object... args) {
                return textHandler.apply(key);
            }

            @Override
            public String activeLocale() {
                return "zh_cn";
            }

            @Override
            public String requestedLocale() {
                return "zh_cn";
            }

            @Override
            public String defaultLocale() {
                return "en_us";
            }

            @Override
            public List<LanguageDescriptor> availableLanguages() {
                return List.of();
            }

            @Override
            public List<String> availableLocales() {
                return List.of("zh_cn");
            }

            @Override
            public boolean supportsLocale(String locale) {
                return true;
            }

            @Override
            public String normalizeLocale(String locale) {
                return locale;
            }

            @Override
            public String displayName(String locale) {
                return locale;
            }
        };
    }

    private static final class PausingCancelExecutor extends ThreadPoolExecutor {
        private final CountDownLatch firstCancelEntered = new CountDownLatch(1);
        private final CountDownLatch releaseFirstCancel = new CountDownLatch(1);
        private final AtomicInteger successfulCancels = new AtomicInteger();

        private PausingCancelExecutor() {
            super(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), runnable -> {
                Thread thread = new Thread(runnable, "caml-pausing-cancel-worker");
                thread.setDaemon(true);
                return thread;
            });
        }

        private FutureTask<Void> newLegacyFutureTask(Runnable runnable) {
            return new FutureTask<>(runnable, null) {
                @Override
                public boolean cancel(boolean mayInterruptIfRunning) {
                    boolean cancelled = super.cancel(mayInterruptIfRunning);
                    if (cancelled && successfulCancels.incrementAndGet() == 1) {
                        firstCancelEntered.countDown();
                        try {
                            if (!releaseFirstCancel.await(30, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("timed out waiting to release cancel");
                            }
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException("cancel pause interrupted", interrupted);
                        }
                    }
                    return cancelled;
                }
            };
        }

        @Override
        protected <T> RunnableFuture<T> newTaskFor(Runnable runnable, T value) {
            throw new AssertionError("download channel must not use executor.submit");
        }
    }

    private static final class SubmitPausingExecutor extends ThreadPoolExecutor {
        private final CountDownLatch submitPaused = new CountDownLatch(1);
        private final CountDownLatch releaseSubmit = new CountDownLatch(1);
        private final AtomicBoolean pauseNext = new AtomicBoolean();

        private SubmitPausingExecutor() {
            super(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), runnable -> {
                Thread thread = new Thread(runnable, "caml-submit-pausing-worker");
                thread.setDaemon(true);
                return thread;
            });
        }

        private void pauseAfterNextExecute() {
            pauseNext.set(true);
        }

        @Override
        public void execute(Runnable command) {
            super.execute(command);
            if (pauseNext.compareAndSet(true, false)) {
                submitPaused.countDown();
                try {
                    if (!releaseSubmit.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("timed out waiting to release submit");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("submit pause interrupted", interrupted);
                }
            }
        }
    }
}
