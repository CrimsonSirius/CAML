package org.chs.camlauncher.front.viewmodel.download;

import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadTaskRunnerTest {
    @TempDir
    Path dataDirectory;

    private UiTextTestScope uiText;

    @BeforeEach
    void initializeUiText() throws Exception {
        uiText = UiTextTestScope.initialize(dataDirectory);
    }

    @AfterEach
    void restoreUiText() {
        if (uiText != null) {
            uiText.close();
        }
    }

    @Test
    void successCompletesTaskAndRunsCallbacksInOrder() {
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        List<String> events = new ArrayList<>();

        DownloadTask task = runner.start(
                new DownloadTaskRunner.Spec("download.title", new Object[]{"id"}, "id"),
                (telemetry, token, onSuccess, onError) -> {
                    onSuccess.accept("result");
                    return AsyncTaskHandle.cancelled();
                },
                result -> events.add("success:" + result),
                message -> events.add("error:" + message),
                started -> events.add("started"));

        assertTrue(tasks.tasks().contains(task));
        assertTrue(task.snapshot().finished());
        assertEquals(List.of("success:result", "started"), events);
    }

    @Test
    void failureMarksTaskFailedAndForwardsMessage() {
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        List<String> errors = new ArrayList<>();

        DownloadTask task = runner.start(
                new DownloadTaskRunner.Spec("download.title", null, "id"),
                (telemetry, token, onSuccess, onError) -> {
                    onError.accept("boom");
                    return AsyncTaskHandle.cancelled();
                },
                result -> {
                },
                errors::add,
                null);

        assertTrue(task.snapshot().failed());
        assertEquals(List.of("boom"), errors);
    }

    @Test
    void synchronousStartFailureMarksTaskFailedAndDoesNotStart() {
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        AtomicInteger started = new AtomicInteger();
        IllegalStateException failure = new IllegalStateException("submit failed");

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () ->
                runner.start(
                        new DownloadTaskRunner.Spec("download.title", null, "id"),
                        (telemetry, token, onSuccess, onError) -> {
                            throw failure;
                        },
                        result -> {
                        },
                        message -> {
                        },
                        task -> started.incrementAndGet()));

        assertSame(failure, thrown);
        assertEquals(1, tasks.tasks().size());
        DownloadTask task = tasks.tasks().get(0);
        assertTrue(task.snapshot().failed());
        assertFalse(task.isRunning());
        assertEquals(0, started.get());
    }

    @Test
    void startedCallbackFailureLeavesRunningTaskRegistered() {
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        CompletableFuture<String> future = new CompletableFuture<>();
        AsyncTaskHandle<String> running = new AsyncTaskHandle<>(future, future);

        assertThrows(IllegalStateException.class, () ->
                runner.start(
                        new DownloadTaskRunner.Spec("download.title", null, "id"),
                        (telemetry, token, onSuccess, onError) -> running,
                        result -> {
                        },
                        message -> {
                        },
                        task -> {
                            throw new IllegalStateException("progress page failed");
                        }));

        assertEquals(1, tasks.tasks().size());
        DownloadTask task = tasks.tasks().get(0);
        assertTrue(task.isRunning());
        assertFalse(task.snapshot().failed());
        assertFalse(task.snapshot().cancelled());
        assertTrue(task.cancel());
        assertTrue(task.snapshot().cancelled());
    }

    @Test
    void alreadyCancelledHandleMarksTaskCancelledWithoutStartedCallback() {
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        AtomicInteger started = new AtomicInteger();

        DownloadTask task = runner.start(
                new DownloadTaskRunner.Spec("download.title", null, "id"),
                (telemetry, token, onSuccess, onError) -> AsyncTaskHandle.cancelled(),
                result -> {
                },
                message -> {
                },
                ignored -> started.incrementAndGet());

        assertEquals(1, tasks.tasks().size());
        assertTrue(task.snapshot().cancelled());
        assertFalse(task.isRunning());
        assertEquals(0, started.get());
    }

    @Test
    void terminalListenerFailureDoesNotSuppressSuccessCallback() {
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        RuntimeException listenerFailure = new RuntimeException("listener failed");
        AtomicInteger successCalls = new AtomicInteger();

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> runner.start(
                new DownloadTaskRunner.Spec("download.title", null, "id"),
                (telemetry, token, onSuccess, onError) -> {
                    DownloadTask task = tasks.tasks().get(0);
                    task.addListener(() -> {
                        throw listenerFailure;
                    });
                    onSuccess.accept("result");
                    return AsyncTaskHandle.cancelled();
                },
                result -> successCalls.incrementAndGet(),
                message -> {
                },
                null));

        assertSame(listenerFailure, thrown);
        assertEquals(1, successCalls.get());
        assertTrue(tasks.tasks().get(0).snapshot().finished());
    }

    @Test
    void terminalListenerFailureDoesNotSuppressErrorCallback() {
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        RuntimeException listenerFailure = new RuntimeException("listener failed");
        AtomicInteger errorCalls = new AtomicInteger();

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> runner.start(
                new DownloadTaskRunner.Spec("download.title", null, "id"),
                (telemetry, token, onSuccess, onError) -> {
                    DownloadTask task = tasks.tasks().get(0);
                    task.addListener(() -> {
                        throw listenerFailure;
                    });
                    onError.accept("boom");
                    return AsyncTaskHandle.cancelled();
                },
                result -> {
                },
                message -> errorCalls.incrementAndGet(),
                null));

        assertSame(listenerFailure, thrown);
        assertEquals(1, errorCalls.get());
        assertTrue(tasks.tasks().get(0).snapshot().failed());
        assertEquals("boom", tasks.tasks().get(0).snapshot().failureMessage());
    }

    @Test
    void businessCallbackFailureDoesNotRewriteSuccessfulState() {
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        RuntimeException callbackFailure = new RuntimeException("callback failed");

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> runner.start(
                new DownloadTaskRunner.Spec("download.title", null, "id"),
                (telemetry, token, onSuccess, onError) -> {
                    onSuccess.accept("result");
                    return AsyncTaskHandle.cancelled();
                },
                result -> {
                    throw callbackFailure;
                },
                message -> {
                },
                null));

        assertSame(callbackFailure, thrown);
        assertTrue(tasks.tasks().get(0).snapshot().finished());
        assertFalse(tasks.tasks().get(0).snapshot().failed());
    }

    @Test
    void listenerAndBusinessFailuresPreserveBothExceptions() {
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        RuntimeException listenerFailure = new RuntimeException("listener failed");
        IllegalArgumentException callbackFailure =
                new IllegalArgumentException("callback failed");

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> runner.start(
                new DownloadTaskRunner.Spec("download.title", null, "id"),
                (telemetry, token, onSuccess, onError) -> {
                    tasks.tasks().get(0).addListener(() -> {
                        throw listenerFailure;
                    });
                    onSuccess.accept("result");
                    return AsyncTaskHandle.cancelled();
                },
                result -> {
                    throw callbackFailure;
                },
                message -> {
                },
                null));

        assertSame(listenerFailure, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        assertSame(callbackFailure, thrown.getSuppressed()[0]);
        assertTrue(tasks.tasks().get(0).snapshot().finished());
    }

    @Test
    void terminalListenerErrorStillRunsBusinessCallbackAndPropagates() {
        DownloadTaskList tasks = new DownloadTaskList();
        DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
        AssertionError listenerError = new AssertionError("listener failed");
        AtomicInteger successCalls = new AtomicInteger();

        AssertionError thrown = assertThrows(AssertionError.class, () -> runner.start(
                new DownloadTaskRunner.Spec("download.title", null, "id"),
                (telemetry, token, onSuccess, onError) -> {
                    tasks.tasks().get(0).addListener(() -> {
                        throw listenerError;
                    });
                    onSuccess.accept("result");
                    return AsyncTaskHandle.cancelled();
                },
                result -> successCalls.incrementAndGet(),
                message -> {
                },
                null));

        assertSame(listenerError, thrown);
        assertEquals(1, successCalls.get());
        assertTrue(tasks.tasks().get(0).snapshot().finished());
    }
}
