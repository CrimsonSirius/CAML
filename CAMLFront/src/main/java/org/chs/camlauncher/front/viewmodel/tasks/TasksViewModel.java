package org.chs.camlauncher.front.viewmodel.tasks;

import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.collections.ObservableList;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.viewmodel.download.DownloadsViewModel;

import java.util.Objects;

/**
 * 任务中心状态：任务列表由下载 ViewModel 持有，这里只维护当前选中的任务。
 */
public final class TasksViewModel {
    private final ObservableList<DownloadTask> tasks;
    private final ObjectProperty<DownloadTask> selectedTask;

    public TasksViewModel(DownloadsViewModel downloads) {
        this(downloads.downloadTasks(), downloads.selectedTaskProperty());
    }

    public TasksViewModel(ObservableList<DownloadTask> tasks) {
        this(tasks, new SimpleObjectProperty<>());
    }

    private TasksViewModel(ObservableList<DownloadTask> tasks,
                           ObjectProperty<DownloadTask> selectedTask) {
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        Objects.requireNonNull(selectedTask, "selectedTask");
        this.selectedTask = selectedTask;
    }

    public ObservableList<DownloadTask> tasks() {
        return tasks;
    }

    public ObjectProperty<DownloadTask> selectedTaskProperty() {
        return selectedTask;
    }

    public DownloadTask selectedTask() {
        return selectedTask.get();
    }

    public void selectTask(DownloadTask task) {
        selectedTask.set(task);
    }

    public void clearSelection() {
        selectedTask.set(null);
    }
}
