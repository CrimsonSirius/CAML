package org.chs.camlauncher.front.controller;

import org.chs.camlauncher.front.task.AsyncTaskHandle;

import javafx.application.Platform;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.api.BackendAccounts;
import org.chs.camlauncher.backend.api.BackendDownloads;
import org.chs.camlauncher.backend.api.BackendInstances;
import org.chs.camlauncher.backend.api.BackendJava;
import org.chs.camlauncher.backend.api.BackendLaunch;
import org.chs.camlauncher.backend.api.BackendSettings;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.instance.GameDirectoryInfo;
import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendErrorCarrier;
import org.chs.camlauncher.front.text.UiText;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 控制器共享的后端、I/O 线程和 UI 回调。
 *
 * <p>页面控制器只通过这里访问后端，保证所有阻塞操作都离开 JavaFX 线程，
 * 并把结果统一切回 UI 线程。</p>
 */
final class ControllerContext {
    private static final Logger LOGGER = LogManager.getLogger(ControllerContext.class);

    private final CAMLBackend backend;
    private final ExecutorService downloadExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "caml-download-worker");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService settingsExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "caml-settings-worker");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService checkExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "caml-check-worker");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService metadataExecutor = Executors.newFixedThreadPool(6, runnable -> {
        Thread thread = new Thread(runnable, "caml-metadata-worker");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService iconExecutor = Executors.newFixedThreadPool(8, runnable -> {
        Thread thread = new Thread(runnable, "caml-mod-icon-worker");
        thread.setDaemon(true);
        return thread;
    });
    private final ScheduledExecutorService iconRetryExecutor =
            Executors.newScheduledThreadPool(4, runnable -> {
                Thread thread = new Thread(runnable, "caml-mod-icon-retry");
                thread.setDaemon(true);
                return thread;
            });
    private final ExecutorService javaExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "caml-java-worker");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService launchExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "caml-launch-worker");
        thread.setDaemon(true);
        return thread;
    });

    private volatile Consumer<String> logSink;

    ControllerContext(CAMLBackend backend) {
        this.backend = Objects.requireNonNull(backend, "backend");
    }

    CAMLBackend backend() {
        return backend;
    }

    BackendSettings settings() {
        return backend.settings();
    }

    BackendJava java() {
        return backend.java();
    }

    BackendAccounts accounts() {
        return backend.accounts();
    }

    BackendDownloads downloads() {
        return backend.downloads();
    }

    BackendInstances instances() {
        return backend.instances();
    }

    BackendLaunch launch() {
        return backend.launch();
    }

    void setLogSink(Consumer<String> logSink) {
        this.logSink = logSink;
    }

    void sendLog(String log) {
        backend.appendUiLog(log);
        Consumer<String> current = logSink;
        if (current != null) {
            Platform.runLater(() -> current.accept(log));
        }
    }

    void markFailure() {
        backend.markUiFailure();
    }

    <T> AsyncTaskHandle<T> runDownload(String operation, IoSupplier<T> supplier,
                                 Consumer<T> onSuccess, Consumer<String> onError) {
        return submit(operation, downloadExecutor, supplier, onSuccess, onError,
                false, FailureMode.REPORT);
    }

    <T> AsyncTaskHandle<T> runCheck(String operation, IoSupplier<T> supplier,
                              Consumer<T> onSuccess, Consumer<String> onError) {
        return submit(operation, checkExecutor, supplier, onSuccess, onError,
                false, FailureMode.REPORT);
    }

    <T> AsyncTaskHandle<T> runMetadata(String operation, IoSupplier<T> supplier,
                                 Consumer<T> onSuccess, Consumer<String> onError) {
        return submit(operation, metadataExecutor, supplier, onSuccess, onError,
                false, FailureMode.REPORT);
    }

    <T> AsyncTaskHandle<T> runIcon(String operation, IoSupplier<T> supplier,
                             Consumer<T> onSuccess, Consumer<String> onError) {
        return submit(operation, iconExecutor, supplier, onSuccess, onError,
                false, FailureMode.LOG_WARN);
    }

    /** 图标重试使用独立线程池，不占用正常图标下载的 8 个并发槽。 */
    <T> AsyncTaskHandle<T> runIconRetry(String operation, long delayMillis, IoSupplier<T> supplier,
                                  Consumer<T> onSuccess, Consumer<String> onError) {
        Objects.requireNonNull(supplier, "supplier");
        CompletableFuture<T> completion = new CompletableFuture<>();
        ScheduledFuture<?> running;
        try {
            running = iconRetryExecutor.schedule(
                    () -> execute(supplier, completion),
                    Math.max(0, delayMillis),
                    TimeUnit.MILLISECONDS
            );
        } catch (RejectedExecutionException e) {
            return cancelledTask();
        }
        return newTask(operation, completion, running, onSuccess, onError,
                false, FailureMode.LOG_DEBUG);
    }

    <T> AsyncTaskHandle<T> runJava(String operation, IoSupplier<T> supplier,
                             Consumer<T> onSuccess, Consumer<String> onError) {
        return submit(operation, javaExecutor, supplier, onSuccess, onError,
                false, FailureMode.REPORT);
    }

    <T> AsyncTaskHandle<T> runSettings(String operation, IoSupplier<T> supplier,
                                 Consumer<T> onSuccess, Consumer<String> onError) {
        return submit(operation, settingsExecutor, supplier, onSuccess, onError,
                false, FailureMode.REPORT);
    }

    <T> AsyncTaskHandle<T> runLaunch(String operation, IoSupplier<T> supplier,
                               Consumer<T> onSuccess, Consumer<String> onError) {
        return submit(operation, launchExecutor, supplier, onSuccess, onError,
                true, FailureMode.REPORT);
    }

    private <T> AsyncTaskHandle<T> submit(String operation, ExecutorService executor,
                                    IoSupplier<T> supplier, Consumer<T> onSuccess,
                                    Consumer<String> onError, boolean fatal,
                                    FailureMode failureMode) {
        Objects.requireNonNull(supplier, "supplier");
        CompletableFuture<T> completion = new CompletableFuture<>();
        Future<?> running;
        try {
            running = executor.submit(() -> execute(supplier, completion));
        } catch (RejectedExecutionException e) {
            // 应用退出时线程池已经 shutdownNow()，此时仍可能有 Platform.runLater 回调进来。
            // 按“已取消”处理，避免把 RejectedExecutionException 抛到 JavaFX 线程上。
            return cancelledTask();
        }
        return newTask(operation, completion, running, onSuccess, onError, fatal, failureMode);
    }

    private <T> AsyncTaskHandle<T> newTask(String operation, CompletableFuture<T> completion,
                                     Future<?> running, Consumer<T> onSuccess,
                                     Consumer<String> onError, boolean fatal,
                                     FailureMode failureMode) {
        AsyncTaskHandle<T> task = new AsyncTaskHandle<>(completion, running);
        completion.whenComplete((value, failure) -> {
            if (task.isCancelled()) {
                return;
            }
            if (failure != null) {
                handleFailure(operation, failure, fatal, failureMode, task, onError);
            } else if (onSuccess != null) {
                Platform.runLater(() -> {
                    if (!task.isCancelled()) {
                        onSuccess.accept(value);
                    }
                });
            }
        });
        return task;
    }

    private <T> void handleFailure(String operation, Throwable failure, boolean fatal,
                                   FailureMode failureMode, AsyncTaskHandle<T> task,
                                   Consumer<String> onError) {
        switch (failureMode) {
            case REPORT -> {
                Consumer<String> guardedError = onError == null
                        ? null
                        : message -> {
                            if (!task.isCancelled()) {
                                onError.accept(message);
                            }
                        };
                reportError(operation, failure, fatal, guardedError);
            }
            case LOG_WARN -> {
                Throwable root = unwrap(failure);
                if (!(root instanceof CancellationException)) {
                    LOGGER.warn("{}失败: {}", operation, root.toString());
                }
                notifyError(task, root, onError);
            }
            case LOG_DEBUG -> {
                Throwable root = unwrap(failure);
                if (!(root instanceof CancellationException)) {
                    LOGGER.debug("{}失败", operation, root);
                }
                notifyError(task, root, onError);
            }
        }
    }

    private static <T> void notifyError(AsyncTaskHandle<T> task, Throwable root,
                                        Consumer<String> onError) {
        if (onError == null || root instanceof CancellationException) {
            return;
        }
        String message = userMessage(root);
        Platform.runLater(() -> {
            if (!task.isCancelled()) {
                onError.accept(message);
            }
        });
    }

    private static <T> void execute(IoSupplier<T> supplier, CompletableFuture<T> completion) {
        try {
            completion.complete(supplier.get());
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            completion.completeExceptionally(e);
        } catch (RuntimeException | Error e) {
            completion.completeExceptionally(e);
        }
    }

    private static <T> AsyncTaskHandle<T> cancelledTask() {
        CompletableFuture<T> completion = new CompletableFuture<>();
        completion.cancel(false);
        return new AsyncTaskHandle<>(completion, completion);
    }

    void executeSettings(String operation, IoAction task) {
        executeSettings(operation, task, null, null);
    }

    void executeSettings(String operation, IoAction task,
                         Runnable onSuccess, Consumer<String> onError) {
        try {
            settingsExecutor.execute(() -> {
                try {
                    task.run();
                    if (onSuccess != null) {
                        Platform.runLater(onSuccess);
                    }
                } catch (IOException | RuntimeException e) {
                    reportError(operation, e, false, onError);
                }
            });
        } catch (RejectedExecutionException ignored) {
            // 应用正在退出，不再接受新的持久化任务。
        }
    }

    /** 目录扫描统一走后端，结果始终在 JavaFX 线程回调。 */
    AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(Path directory,
                                                      Consumer<GameDirectoryInfo> callback) {
        return inspectGameDirectory(directory, callback, null);
    }

    AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(Path directory,
                                                      Consumer<GameDirectoryInfo> callback,
                                                      Consumer<String> onError) {
        if (directory == null) {
            return null;
        }

        return runDownload(UiText.tr("operation.inspectGameDirectory"),
                () -> instances().inspectGameDirectory(directory), callback, onError);
    }

    AsyncTaskHandle<Boolean> checkDirectory(Path directory, Consumer<Boolean> callback,
                                      Consumer<String> onError) {
        if (directory == null) {
            return null;
        }
        return runCheck(UiText.tr("operation.inspectGameDirectory"),
                () -> settings().directoryExists(directory), callback, onError);
    }

    /** 统一错误动作：记录日志、写入 UI 日志，并把可读消息切回 JavaFX 线程。 */
    void reportError(String operation, Throwable cause, Consumer<String> onError) {
        reportError(operation, cause, false, onError);
    }

    void reportError(String operation, Throwable cause, boolean fatal, Consumer<String> onError) {
        Throwable root = unwrap(cause);
        if (root instanceof CancellationException) {
            return;
        }
        String message = userMessage(root);
        LOGGER.warn("{}失败", operation, root);
        if (fatal) {
            markFailure();
        }
        sendLog(UiText.tr("log.error.operationFailed", operation, message));
        if (onError != null) {
            Platform.runLater(() -> onError.accept(message));
        }
    }

    private static Throwable unwrap(Throwable cause) {
        Throwable current = cause;
        while ((current instanceof CompletionException
                || current instanceof java.util.concurrent.ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private static String userMessage(Throwable cause) {
        BackendError error = backendError(cause);
        return error == null
                ? UiText.tr("error.unknown")
                : UiText.tr(error.code(), error.args().toArray());
    }

    private static BackendError backendError(Throwable cause) {
        Throwable current = cause;
        while (current != null) {
            if (current instanceof BackendErrorCarrier carrier) {
                return carrier.error();
            }
            Throwable next = current.getCause();
            if (next == current) {
                break;
            }
            current = next;
        }
        return null;
    }

    void shutdown() {
        downloadExecutor.shutdownNow();
        checkExecutor.shutdownNow();
        metadataExecutor.shutdownNow();
        iconExecutor.shutdownNow();
        iconRetryExecutor.shutdownNow();
        javaExecutor.shutdownNow();
        launchExecutor.shutdownNow();
        settingsExecutor.shutdown();
        try {
            if (!settingsExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                settingsExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            settingsExecutor.shutdownNow();
        }
    }

    @FunctionalInterface
    interface IoSupplier<T> {
        T get() throws IOException, InterruptedException;
    }

    @FunctionalInterface
    interface IoAction {
        void run() throws IOException;
    }

    private enum FailureMode {
        REPORT,
        LOG_WARN,
        LOG_DEBUG
    }
}
