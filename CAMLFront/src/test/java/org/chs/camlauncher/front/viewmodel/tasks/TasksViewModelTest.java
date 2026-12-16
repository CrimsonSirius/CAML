package org.chs.camlauncher.front.viewmodel.tasks;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTelemetry;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class TasksViewModelTest {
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
    void keepsSelectionInViewModelAndClearsIt() {
        ObservableList<DownloadTask> tasks = FXCollections.observableArrayList();
        TasksViewModel viewModel = new TasksViewModel(tasks);
        DownloadTask task = new DownloadTask(
                "operation.downloadMod", new Object[]{"sodium.jar"}, "sodium.jar",
                new DownloadTelemetry(), new DownloadCancellationToken());
        tasks.add(task);

        viewModel.selectTask(task);

        assertSame(task, viewModel.selectedTask());
        assertSame(task, viewModel.selectedTaskProperty().get());
        assertSame(tasks, viewModel.tasks());

        viewModel.clearSelection();

        assertNull(viewModel.selectedTask());
    }
}
