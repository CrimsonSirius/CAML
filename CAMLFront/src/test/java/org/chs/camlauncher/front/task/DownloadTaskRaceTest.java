package org.chs.camlauncher.front.task;

import org.chs.camlauncher.backend.language.contract.LanguageDescriptor;
import org.chs.camlauncher.backend.language.contract.LanguageTextProvider;
import org.chs.camlauncher.front.text.UiTextTestProviderScope;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadTaskRaceTest {
    @TempDir
    Path dataDirectory;

    private UiTextTestScope uiText;

    @BeforeEach
    void initializeText() throws Exception {
        uiText = UiTextTestScope.initialize(dataDirectory);
    }

    @AfterEach
    void restoreText() {
        if (uiText != null) {
            uiText.close();
        }
    }

    @Test
    void queuedCancellationRacingStartUsesRunningCancellation() throws Exception {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        DownloadTask.Control control = managed.control();
        AtomicInteger notifications = new AtomicInteger();
        task.addListener(notifications::incrementAndGet);
        CountDownLatch translationEntered = new CountDownLatch(1);
        CountDownLatch releaseTranslation = new CountDownLatch(1);
        AtomicBoolean paused = new AtomicBoolean();
        AtomicReference<DownloadTask.CancelResult> result = new AtomicReference<>();
        AtomicReference<Boolean> started = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<Throwable> startFailure = new AtomicReference<>();

        Thread canceller = new Thread(() -> {
            try {
                result.set(control.requestCancel());
            } catch (Throwable error) {
                failure.set(error);
            }
        }, "download-queued-cancel");
        Thread starter = new Thread(() -> {
            try {
                started.set(control.tryStart());
            } catch (Throwable error) {
                startFailure.set(error);
            }
        }, "download-queued-start");

        try (UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                pausedProvider(translationEntered, releaseTranslation, paused))) {
            try {
                canceller.start();
                assertTrue(translationEntered.await(5, TimeUnit.SECONDS));
                starter.start();
                starter.join(5_000);
                assertFalse(starter.isAlive(), "start must not block on cancellation translation");
                assertNull(startFailure.get());
                assertEquals(Boolean.TRUE, started.get());
                assertEquals(DownloadTaskState.RUNNING, task.state());

                releaseTranslation.countDown();
                canceller.join(5_000);
                assertFalse(canceller.isAlive());
                assertNull(failure.get());
                assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING, result.get());
                assertEquals(DownloadTaskState.CANCELLING, task.state());
                assertTrue(task.isCancellationRequested());
                assertEquals(0, notifications.get());

                assertFalse(control.dispatchTerminalOnce());
                assertTrue(control.tryCancelAfterExit());
                assertEquals(DownloadTaskState.CANCELLED, task.state());
                assertTrue(control.dispatchTerminalOnce());
                assertEquals(1, notifications.get());
            } finally {
                releaseTranslation.countDown();
                canceller.interrupt();
                starter.interrupt();
                canceller.join(5_000);
                starter.join(5_000);
            }
        }
    }

    @Test
    void queuedRejectionCannotFailAlreadyRunningTask() throws Exception {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        DownloadTask.Control control = managed.control();
        AtomicInteger notifications = new AtomicInteger();
        task.addListener(notifications::incrementAndGet);
        CountDownLatch translationEntered = new CountDownLatch(1);
        CountDownLatch releaseTranslation = new CountDownLatch(1);
        AtomicBoolean paused = new AtomicBoolean();
        AtomicReference<Boolean> rejected = new AtomicReference<>();
        AtomicReference<Boolean> started = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<Throwable> startFailure = new AtomicReference<>();

        Thread rejecter = new Thread(() -> {
            try {
                rejected.set(control.reject());
            } catch (Throwable error) {
                failure.set(error);
            }
        }, "download-queued-reject");
        Thread starter = new Thread(() -> {
            try {
                started.set(control.tryStart());
            } catch (Throwable error) {
                startFailure.set(error);
            }
        }, "download-rejected-start");

        try (UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                pausedProvider(translationEntered, releaseTranslation, paused))) {
            try {
                rejecter.start();
                assertTrue(translationEntered.await(5, TimeUnit.SECONDS));
                starter.start();
                starter.join(5_000);
                assertFalse(starter.isAlive(), "start must not block on rejection translation");
                assertNull(startFailure.get());
                assertEquals(Boolean.TRUE, started.get());
                assertEquals(DownloadTaskState.RUNNING, task.state());

                releaseTranslation.countDown();
                rejecter.join(5_000);
                assertFalse(rejecter.isAlive());
                assertNull(failure.get());
                assertEquals(Boolean.FALSE, rejected.get());
                assertEquals(DownloadTaskState.RUNNING, task.state());
                assertEquals("", task.snapshot().failureMessage());
                assertFalse(task.isCancellationRequested());
                assertEquals(0, notifications.get());

                assertTrue(control.tryFail("boom"));
                assertEquals(DownloadTaskState.FAILED, task.state());
                assertTrue(control.dispatchTerminalOnce());
                assertEquals(1, notifications.get());
            } finally {
                releaseTranslation.countDown();
                rejecter.interrupt();
                starter.interrupt();
                rejecter.join(5_000);
                starter.join(5_000);
            }
        }
    }

    @Test
    void cancellationAfterTerminalDoesNotChangeToken() throws Exception {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        DownloadTask.Control control = managed.control();
        AtomicInteger notifications = new AtomicInteger();
        task.addListener(notifications::incrementAndGet);
        CountDownLatch translationEntered = new CountDownLatch(1);
        CountDownLatch releaseTranslation = new CountDownLatch(1);
        AtomicBoolean paused = new AtomicBoolean();
        AtomicInteger translationCalls = new AtomicInteger();
        AtomicReference<DownloadTask.CancelResult> result = new AtomicReference<>();
        AtomicReference<Boolean> started = new AtomicReference<>();
        AtomicReference<Boolean> succeeded = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<Throwable> advanceFailure = new AtomicReference<>();

        Thread canceller = new Thread(() -> {
            try {
                result.set(control.requestCancel());
            } catch (Throwable error) {
                failure.set(error);
            }
        }, "download-terminal-cancel-racer");
        Thread advancer = new Thread(() -> {
            try {
                started.set(control.tryStart());
                if (started.get()) {
                    succeeded.set(control.trySucceed());
                }
            } catch (Throwable error) {
                advanceFailure.set(error);
            }
        }, "download-terminal-advancer");

        try (UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                pausedProvider(translationEntered, releaseTranslation, paused, translationCalls))) {
            try {
                canceller.start();
                assertTrue(translationEntered.await(5, TimeUnit.SECONDS));
                advancer.start();
                advancer.join(5_000);
                assertFalse(advancer.isAlive(), "terminal advancement must not block on translation");
                assertNull(advanceFailure.get());
                assertEquals(Boolean.TRUE, started.get());
                assertEquals(Boolean.TRUE, succeeded.get());
                assertEquals(DownloadTaskState.SUCCEEDED, task.state());
                assertFalse(task.isCancellationRequested());

                releaseTranslation.countDown();
                canceller.join(5_000);
                assertFalse(canceller.isAlive());
                assertNull(failure.get());
                assertEquals(DownloadTask.CancelResult.IGNORED, result.get());
                assertFalse(task.isCancellationRequested());
                assertEquals(DownloadTaskState.SUCCEEDED, task.state());

                int translationsAtTerminal = translationCalls.get();
                assertFalse(task.cancel());
                assertEquals(DownloadTask.CancelResult.IGNORED, control.requestCancel());
                assertFalse(task.isCancellationRequested());
                assertEquals(translationsAtTerminal, translationCalls.get());
                assertEquals(0, notifications.get());

                assertTrue(control.dispatchTerminalOnce());
                assertEquals(1, notifications.get());
                assertFalse(control.dispatchTerminalOnce());
            } finally {
                releaseTranslation.countDown();
                canceller.interrupt();
                advancer.interrupt();
                canceller.join(5_000);
                advancer.join(5_000);
            }
        }
    }

    @Test
    void publicCancelTranslationDoesNotBlockSuccessfulWorker() throws Exception {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        DownloadTask.Control control = managed.control();
        AtomicInteger actionCalls = new AtomicInteger();
        AtomicReference<DownloadTask.CancelResult> actionResult = new AtomicReference<>();
        control.bindCancelAction(result -> {
            actionCalls.incrementAndGet();
            actionResult.set(result);
        });
        CountDownLatch translationEntered = new CountDownLatch(1);
        CountDownLatch releaseTranslation = new CountDownLatch(1);
        AtomicBoolean paused = new AtomicBoolean();
        AtomicReference<Boolean> cancelResult = new AtomicReference<>();
        AtomicReference<Boolean> started = new AtomicReference<>();
        AtomicReference<Boolean> succeeded = new AtomicReference<>();
        AtomicReference<Throwable> cancelFailure = new AtomicReference<>();
        AtomicReference<Throwable> workerFailure = new AtomicReference<>();

        Thread canceller = new Thread(() -> {
            try {
                cancelResult.set(task.cancel());
            } catch (Throwable error) {
                cancelFailure.set(error);
            }
        }, "download-public-cancel");
        Thread worker = new Thread(() -> {
            try {
                started.set(control.tryStart());
                if (started.get()) {
                    succeeded.set(control.trySucceed());
                }
            } catch (Throwable error) {
                workerFailure.set(error);
            }
        }, "download-cancel-worker");

        try (UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                pausedProvider(translationEntered, releaseTranslation, paused))) {
            try {
                canceller.start();
                assertTrue(translationEntered.await(5, TimeUnit.SECONDS));
                worker.start();
                worker.join(5_000);
                assertFalse(worker.isAlive(), "worker must not block on cancel translation");
                assertNull(workerFailure.get());
                assertEquals(Boolean.TRUE, started.get());
                assertEquals(Boolean.TRUE, succeeded.get());
                assertEquals(DownloadTaskState.SUCCEEDED, task.state());

                releaseTranslation.countDown();
                canceller.join(5_000);
                assertFalse(canceller.isAlive());
                assertNull(cancelFailure.get());
                assertEquals(Boolean.FALSE, cancelResult.get());
                assertFalse(task.isCancellationRequested());
                assertEquals(0, actionCalls.get());
                assertNull(actionResult.get());
            } finally {
                releaseTranslation.countDown();
                canceller.interrupt();
                worker.interrupt();
                canceller.join(5_000);
                worker.join(5_000);
            }
        }
    }

    @Test
    void publicCancelRacingStartUsesRunningCancellation() throws Exception {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        DownloadTask.Control control = managed.control();
        AtomicInteger actionCalls = new AtomicInteger();
        AtomicReference<DownloadTask.CancelResult> actionResult = new AtomicReference<>();
        control.bindCancelAction(result -> {
            actionCalls.incrementAndGet();
            actionResult.set(result);
        });
        CountDownLatch translationEntered = new CountDownLatch(1);
        CountDownLatch releaseTranslation = new CountDownLatch(1);
        AtomicBoolean paused = new AtomicBoolean();
        AtomicReference<Boolean> cancelResult = new AtomicReference<>();
        AtomicReference<Boolean> started = new AtomicReference<>();
        AtomicReference<Throwable> cancelFailure = new AtomicReference<>();
        AtomicReference<Throwable> startFailure = new AtomicReference<>();

        Thread canceller = new Thread(() -> {
            try {
                cancelResult.set(task.cancel());
            } catch (Throwable error) {
                cancelFailure.set(error);
            }
        }, "download-public-cancel-running");
        Thread starter = new Thread(() -> {
            try {
                started.set(control.tryStart());
            } catch (Throwable error) {
                startFailure.set(error);
            }
        }, "download-public-cancel-start");

        try (UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                pausedProvider(translationEntered, releaseTranslation, paused))) {
            try {
                canceller.start();
                assertTrue(translationEntered.await(5, TimeUnit.SECONDS));
                starter.start();
                starter.join(5_000);
                assertFalse(starter.isAlive());
                assertNull(startFailure.get());
                assertEquals(Boolean.TRUE, started.get());
                assertEquals(DownloadTaskState.RUNNING, task.state());

                releaseTranslation.countDown();
                canceller.join(5_000);
                assertFalse(canceller.isAlive());
                assertNull(cancelFailure.get());
                assertEquals(Boolean.TRUE, cancelResult.get());
                assertEquals(DownloadTaskState.CANCELLING, task.state());
                assertTrue(task.isCancellationRequested());
                assertEquals(1, actionCalls.get());
                assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING, actionResult.get());
            } finally {
                releaseTranslation.countDown();
                canceller.interrupt();
                starter.interrupt();
                canceller.join(5_000);
                starter.join(5_000);
            }
        }
    }

    @Test
    void publicCancelTranslationDoesNotBlockBinding() throws Exception {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        DownloadTask.Control control = managed.control();
        CountDownLatch translationEntered = new CountDownLatch(1);
        CountDownLatch releaseTranslation = new CountDownLatch(1);
        AtomicBoolean paused = new AtomicBoolean();
        AtomicReference<Boolean> cancelResult = new AtomicReference<>();
        AtomicInteger actionCalls = new AtomicInteger();
        AtomicReference<DownloadTask.CancelResult> actionResult = new AtomicReference<>();
        AtomicReference<Throwable> cancelFailure = new AtomicReference<>();
        AtomicReference<Throwable> bindFailure = new AtomicReference<>();

        Thread canceller = new Thread(() -> {
            try {
                cancelResult.set(task.cancel());
            } catch (Throwable error) {
                cancelFailure.set(error);
            }
        }, "download-public-cancel-bind");
        Thread binder = new Thread(() -> {
            try {
                control.bindCancelAction(result -> {
                    actionCalls.incrementAndGet();
                    actionResult.set(result);
                });
            } catch (Throwable error) {
                bindFailure.set(error);
            }
        }, "download-public-cancel-binder");

        try (UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                pausedProvider(translationEntered, releaseTranslation, paused))) {
            try {
                canceller.start();
                assertTrue(translationEntered.await(5, TimeUnit.SECONDS));
                binder.start();
                binder.join(5_000);
                assertFalse(binder.isAlive(), "binding must not block on cancel translation");
                assertNull(bindFailure.get());
                assertEquals(DownloadTaskState.QUEUED, task.state());

                releaseTranslation.countDown();
                canceller.join(5_000);
                assertFalse(canceller.isAlive());
                assertNull(cancelFailure.get());
                assertEquals(Boolean.TRUE, cancelResult.get());
                assertEquals(DownloadTaskState.CANCELLED, task.state());
                assertEquals(1, actionCalls.get());
                assertEquals(DownloadTask.CancelResult.CANCELLED_BEFORE_START, actionResult.get());
            } finally {
                releaseTranslation.countDown();
                canceller.interrupt();
                binder.interrupt();
                canceller.join(5_000);
                binder.join(5_000);
            }
        }
    }

    @Test
    void publicCancelTranslationErrorPreservesBinding() {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        AtomicInteger actionCalls = new AtomicInteger();
        AtomicReference<DownloadTask.CancelResult> actionResult = new AtomicReference<>();
        managed.control().bindCancelAction(result -> {
            actionCalls.incrementAndGet();
            actionResult.set(result);
        });

        try (UiTextTestProviderScope ignored = UiTextTestProviderScope.install(
                new LanguageTextProvider() {
                    @Override
                    public String text(String key, Object... args) {
                        throw new CancelTranslationError();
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
                })) {
            assertThrows(CancelTranslationError.class, task::cancel);
        }

        assertEquals(DownloadTaskState.QUEUED, task.state());
        assertFalse(task.isCancellationRequested());
        assertEquals(0, actionCalls.get());
        assertTrue(task.cancel());
        assertEquals(DownloadTaskState.CANCELLED, task.state());
        assertEquals(1, actionCalls.get());
        assertEquals(DownloadTask.CancelResult.CANCELLED_BEFORE_START, actionResult.get());
    }

    @Test
    void startAndCancelRaceProducesLegalHistoryAndSingleTerminal() throws Exception {
        for (int iteration = 0; iteration < 100; iteration++) {
            DownloadTask.Managed managed = DownloadTask.createManaged(
                    "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
            DownloadTask task = managed.task();
            DownloadTask.Control control = managed.control();
            AtomicInteger notifications = new AtomicInteger();
            task.addListener(notifications::incrementAndGet);
            AtomicReference<Boolean> started = new AtomicReference<>();
            AtomicReference<DownloadTask.CancelResult> cancelResult = new AtomicReference<>();

            runRace(
                    () -> started.set(control.tryStart()),
                    () -> cancelResult.set(control.requestCancel()));

            assertNotNull(started.get(), "iteration " + iteration);
            assertNotNull(cancelResult.get(), "iteration " + iteration);
            if (started.get()) {
                assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING,
                        cancelResult.get(), "iteration " + iteration);
                assertEquals(DownloadTaskState.CANCELLING, task.state(),
                        "iteration " + iteration);
                assertTrue(control.tryCancelAfterExit(), "iteration " + iteration);
            } else {
                assertEquals(DownloadTask.CancelResult.CANCELLED_BEFORE_START,
                        cancelResult.get(), "iteration " + iteration);
                assertEquals(DownloadTaskState.CANCELLED, task.state(),
                        "iteration " + iteration);
            }
            assertTrue(task.isCancellationRequested(), "iteration " + iteration);
            assertTrue(task.isTerminal(), "iteration " + iteration);
            assertEquals(0, notifications.get(), "iteration " + iteration);
            assertTrue(control.dispatchTerminalOnce(), "iteration " + iteration);
            assertEquals(1, notifications.get(), "iteration " + iteration);
            assertFalse(control.dispatchTerminalOnce(), "iteration " + iteration);
            assertEquals(1, notifications.get(), "iteration " + iteration);
        }
    }

    @Test
    void successFailureAndCancelRaceHasSingleWinnerAndSingleNotification() throws Exception {
        for (int iteration = 0; iteration < 100; iteration++) {
            DownloadTask.Managed managed = DownloadTask.createManaged(
                    "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
            DownloadTask task = managed.task();
            DownloadTask.Control control = managed.control();
            AtomicInteger notifications = new AtomicInteger();
            task.addListener(notifications::incrementAndGet);
            assertTrue(control.tryStart(), "iteration " + iteration);
            AtomicReference<Boolean> succeeded = new AtomicReference<>();
            AtomicReference<Boolean> failed = new AtomicReference<>();
            AtomicReference<DownloadTask.CancelResult> cancelResult = new AtomicReference<>();

            runRace(
                    () -> succeeded.set(control.trySucceed()),
                    () -> failed.set(control.tryFail("race failure")),
                    () -> cancelResult.set(control.requestCancel()));

            assertNotNull(succeeded.get(), "iteration " + iteration);
            assertNotNull(failed.get(), "iteration " + iteration);
            assertNotNull(cancelResult.get(), "iteration " + iteration);
            assertTrue(succeeded.get() ^ failed.get(), "iteration " + iteration);
            if (succeeded.get()) {
                assertEquals(DownloadTaskState.SUCCEEDED, task.state(),
                        "iteration " + iteration);
            } else {
                assertEquals(DownloadTaskState.FAILED, task.state(),
                        "iteration " + iteration);
                assertEquals("race failure", task.snapshot().failureMessage(),
                        "iteration " + iteration);
            }
            if (cancelResult.get() == DownloadTask.CancelResult.SIGNAL_RUNNING) {
                assertTrue(task.isCancellationRequested(), "iteration " + iteration);
            } else {
                assertEquals(DownloadTask.CancelResult.IGNORED, cancelResult.get(),
                        "iteration " + iteration);
                assertFalse(task.isCancellationRequested(), "iteration " + iteration);
            }
            assertTrue(task.isTerminal(), "iteration " + iteration);
            assertEquals(0, notifications.get(), "iteration " + iteration);
            assertTrue(control.dispatchTerminalOnce(), "iteration " + iteration);
            assertEquals(1, notifications.get(), "iteration " + iteration);
            assertFalse(control.dispatchTerminalOnce(), "iteration " + iteration);
            assertEquals(1, notifications.get(), "iteration " + iteration);
        }
    }

    @Test
    void concurrentTerminalDispatchNotifiesOnce() throws Exception {
        DownloadTask.Managed managed = DownloadTask.createManaged(
                "download.progress.title", new Object[]{"1.21.4"}, "1.21.4");
        DownloadTask task = managed.task();
        DownloadTask.Control control = managed.control();
        AtomicInteger notifications = new AtomicInteger();
        task.addListener(notifications::incrementAndGet);
        assertTrue(control.tryStart());
        assertTrue(control.trySucceed());
        AtomicReference<Boolean> first = new AtomicReference<>();
        AtomicReference<Boolean> second = new AtomicReference<>();

        runRace(
                () -> first.set(control.dispatchTerminalOnce()),
                () -> second.set(control.dispatchTerminalOnce()));

        assertNotNull(first.get());
        assertNotNull(second.get());
        assertTrue(first.get() ^ second.get());
        assertEquals(1, notifications.get());
    }

    private static void runRace(Runnable... actions) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(actions.length);
        Thread[] threads = new Thread[actions.length];
        AtomicReference<Throwable> failure = new AtomicReference<>();
        for (int index = 0; index < actions.length; index++) {
            Runnable action = actions[index];
            threads[index] = new Thread(() -> {
                try {
                    barrier.await(5, TimeUnit.SECONDS);
                    action.run();
                } catch (Throwable error) {
                    failure.compareAndSet(null, error);
                }
            }, "download-race-" + index);
        }
        for (Thread thread : threads) {
            thread.start();
        }
        try {
            for (Thread thread : threads) {
                thread.join(5_000);
                assertFalse(thread.isAlive(), "race thread did not finish");
            }
        } finally {
            for (Thread thread : threads) {
                if (thread.isAlive()) {
                    thread.interrupt();
                }
            }
        }
        assertNull(failure.get());
    }

    private static final class CancelTranslationError extends Error {
    }

    private static LanguageTextProvider pausedProvider(CountDownLatch entered,
                                                       CountDownLatch release,
                                                       AtomicBoolean paused) {
        return pausedProvider(entered, release, paused, new AtomicInteger());
    }

    private static LanguageTextProvider pausedProvider(CountDownLatch entered,
                                                       CountDownLatch release,
                                                       AtomicBoolean paused,
                                                       AtomicInteger calls) {
        return new LanguageTextProvider() {
            @Override
            public String text(String key, Object... args) {
                calls.incrementAndGet();
                if (paused.compareAndSet(false, true)) {
                    entered.countDown();
                    try {
                        if (!release.await(30, TimeUnit.SECONDS)) {
                            throw new IllegalStateException(
                                    "timed out waiting to release translation");
                        }
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("translation interrupted", error);
                    }
                }
                return "translated-" + key;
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
}
