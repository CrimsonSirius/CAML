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

import static org.junit.jupiter.api.Assertions.assertEquals;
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
}
