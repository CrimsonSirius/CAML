package org.chs.camlauncher.front.viewmodel.download;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTelemetry;
import org.chs.camlauncher.front.text.ErrorText;

import java.io.IOException;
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

    @FunctionalInterface
    interface Work<T> {
        T run(DownloadListener listener, DownloadCancellationToken token)
                throws IOException, InterruptedException;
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
                        completeAndRun(task,
                                onSuccess == null ? null : () -> onSuccess.accept(result));
                    },
                    message -> {
                        failAndRun(task, message,
                                onError == null ? null : () -> onError.accept(message));
                    }), "running");
        } catch (RuntimeException | Error error) {
            try {
                task.fail(ErrorText.translate(error));
            } catch (RuntimeException | Error cleanupFailure) {
                if (cleanupFailure != error) {
                    error.addSuppressed(cleanupFailure);
                }
            }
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

    <T> DownloadTask startManaged(FrontendServices services, Spec spec, String operation,
                                  Work<T> work, Consumer<T> onSuccess, Consumer<String> onError,
                                  Consumer<DownloadTask> onStarted) {
        Objects.requireNonNull(services, "services");
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(work, "work");
        DownloadTask.Managed managed = DownloadTask.createManaged(
                spec.titleKey(), spec.titleArgs(), spec.subject());
        FrontendServices.IoSupplier<T> supplier = () -> work.run(
                managed.task().telemetry(), managed.control().executionToken());
        return services.startManagedDownload(
                managed, operation, supplier, onSuccess, onError, onStarted, tasks::register);
    }

    private static void completeAndRun(DownloadTask task, Runnable businessCallback) {
        Throwable terminalFailure = runTerminalWrite(task::complete);
        Throwable callbackFailure = runCallback(businessCallback);
        rethrowCombined(terminalFailure, callbackFailure);
    }

    private static void failAndRun(DownloadTask task, String message, Runnable businessCallback) {
        Throwable terminalFailure = runTerminalWrite(() -> task.fail(message));
        Throwable callbackFailure = runCallback(businessCallback);
        rethrowCombined(terminalFailure, callbackFailure);
    }

    private static Throwable runTerminalWrite(Runnable write) {
        try {
            write.run();
            return null;
        } catch (RuntimeException | Error failure) {
            return failure;
        }
    }

    private static Throwable runCallback(Runnable callback) {
        if (callback == null) {
            return null;
        }
        try {
            callback.run();
            return null;
        } catch (RuntimeException | Error failure) {
            return failure;
        }
    }

    private static void rethrowCombined(Throwable first, Throwable second) {
        if (first == null) {
            rethrow(second);
            return;
        }
        if (second == null) {
            rethrow(first);
            return;
        }
        if (first == second) {
            rethrow(first);
            return;
        }
        if (first instanceof Error firstError) {
            firstError.addSuppressed(second);
            throw firstError;
        }
        if (second instanceof Error secondError) {
            secondError.addSuppressed(first);
            throw secondError;
        }
        first.addSuppressed(second);
        throw (RuntimeException) first;
    }

    private static void rethrow(Throwable failure) {
        if (failure instanceof Error error) {
            throw error;
        }
        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
    }
}
