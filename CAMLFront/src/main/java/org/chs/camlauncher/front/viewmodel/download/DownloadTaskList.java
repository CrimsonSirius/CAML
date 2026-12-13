package org.chs.camlauncher.front.viewmodel.download;

import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import org.chs.camlauncher.front.task.DownloadTask;

import java.util.Objects;

/**
 * 下载任务列表及其选中项。
 */
final class DownloadTaskList {
    private final ObservableList<DownloadTask> tasks = FXCollections.observableArrayList();
    private final ObjectProperty<DownloadTask> selectedTask =
            new SimpleObjectProperty<>(this, "selectedTask");

    ObservableList<DownloadTask> tasks() {
        return tasks;
    }

    ObjectProperty<DownloadTask> selectedTaskProperty() {
        return selectedTask;
    }

    void select(DownloadTask task) {
        selectedTask.set(task);
    }

    void clearSelection() {
        selectedTask.set(null);
    }

    void register(DownloadTask task) {
        Objects.requireNonNull(task, "task");
        if (!tasks.contains(task)) {
            tasks.add(task);
        }
    }

    void remove(DownloadTask task) {
        tasks.remove(task);
        if (selectedTask.get() == task) {
            selectedTask.set(null);
        }
    }
}
