package org.chs.camlauncher.front.viewmodel.download;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTelemetry;
import org.chs.camlauncher.front.text.ErrorText;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * 下载任务的统一启动流程：创建、注册、完成/失败、取消挂接和启动回调。
 */
final class DownloadTaskRunner {
    record Spec(String titleKey, Object[] titleArgs, String subject) {
        Spec {
            titleKey = Objects.requireNonNull(titleKey, "titleKey");
            titleArgs = titleArgs == null ? new Object[0] : titleArgs;
            subject = subject == null ? "" : subject;
        }
    }

    @FunctionalInterface
    interface Start<T> {
        AsyncTaskHandle<?> start(DownloadTelemetry telemetry, DownloadCancellationToken token,
                                 Consumer<T> onSuccess, Consumer<String> onError);
    }

    private final DownloadTaskList tasks;

    DownloadTaskRunner(DownloadTaskList tasks) {
        this.tasks = Objects.requireNonNull(tasks, "tasks");
    }

    <T> DownloadTask start(Spec spec, Start<T> start, Consumer<T> onSuccess,
                           Consumer<String> onError, Consumer<DownloadTask> onStarted) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(start, "start");
        DownloadTelemetry telemetry = new DownloadTelemetry();
        DownloadCancellationToken token = new DownloadCancellationToken();
        DownloadTask task = new DownloadTask(
                spec.titleKey(), spec.titleArgs(), spec.subject(), telemetry, token);
        tasks.register(task);

        AsyncTaskHandle<?> running;
        try {
            running = Objects.requireNonNull(start.start(telemetry, token,
                    result -> {
                        task.complete();
                        if (onSuccess != null) {
                            onSuccess.accept(result);
                        }
                    },
                    message -> {
                        task.fail(message);
                        if (onError != null) {
                            onError.accept(message);
                        }
                    }), "running");
        } catch (RuntimeException | Error error) {
            task.fail(ErrorText.translate(error));
            throw error;
        }
        task.attach(running::cancel);
        if (running.isCancelled() && task.isRunning()) {
            task.markCancelled();
            return task;
        }
        if (onStarted != null) {
            onStarted.accept(task);
        }
        return task;
    }
}
