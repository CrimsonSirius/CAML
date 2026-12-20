package org.chs.camlauncher.front.model;

import javafx.application.Platform;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.api.*;
import org.chs.camlauncher.backend.instance.layout.GameDirectoryInfo;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.text.ErrorText;
import org.chs.camlauncher.front.text.UiText;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * 控制器共享的后端、I/O 线程和 UI 回调。
 *
 * <p>页面控制器只通过这里访问后端，保证所有阻塞操作都离开 JavaFX 线程，
 * 并把结果统一切回 UI 线程。</p>
 */
public class FrontendServices {
    private static final Logger LOGGER = LogManager.getLogger(FrontendServices.class);

    private final CAMLBackend backend;
    private final ExecutorService downloadExecutor;
    private final ExecutorService directoryScanExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "caml-directory-scan-worker");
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
    private final ExecutorService launchExecutor = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "caml-launch-worker");
        thread.setDaemon(true);
        return thread;
    });

    private volatile Consumer<String> logSink;
    private final Object directoryScanLock = new Object();
    private final Set<AsyncTaskHandle<?>> directoryScanTasks = ConcurrentHashMap.newKeySet();
    private boolean directoryScanShutdown;
    // 下载通道统一登记锁；锁顺序为 downloadChannelLock -> DownloadTask.lifecycle，
    // 禁止反向嵌套，锁内只做登记与状态裁决，不调用翻译、回调或外部任务。
    private final Object downloadChannelLock = new Object();
    private final Set<ManagedDownload<?>> activeManagedDownloads = new LinkedHashSet<>();
    private final Set<LegacyDownloadRun> legacyDownloadRuns = new LinkedHashSet<>();
    private volatile boolean managedDownloadsShutdown;
    private volatile boolean downloadChannelShutdown;

    public FrontendServices(CAMLBackend backend) {
        this(backend, newDownloadExecutor());
    }

    FrontendServices(CAMLBackend backend, ExecutorService downloadExecutor) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.downloadExecutor = Objects.requireNonNull(downloadExecutor, "downloadExecutor");
    }

    private static ExecutorService newDownloadExecutor() {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "caml-download-worker");
            thread.setDaemon(true);
            return thread;
        });
    }

    private static <T> void notifyError(AsyncTaskHandle<T> task, Throwable root,
                                        Consumer<String> onError) {
        if (onError == null || root instanceof CancellationException) {
            return;
        }
        String message = ErrorText.translate(root);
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

    private static Throwable unwrap(Throwable cause) {
        Throwable current = cause;
        while ((current instanceof CompletionException
                || current instanceof java.util.concurrent.ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    public CAMLBackend backend() {
        return backend;
    }

    public BackendSettings settings() {
        return backend.settings();
    }

    public BackendJava java() {
        return backend.java();
    }

    public BackendAccounts accounts() {
        return backend.accounts();
    }

    public BackendDownloads downloads() {
        return backend.downloads();
    }

    public BackendInstances instances() {
        return backend.instances();
    }

    public BackendLaunch launch() {
        return backend.launch();
    }

    public BackendUpdate update() {
        return backend.update();
    }

    public void setLogSink(Consumer<String> logSink) {
        this.logSink = logSink;
    }

    public void sendLog(String log) {
        backend.appendUiLog(log);
        Consumer<String> current = logSink;
        if (current != null) {
            Platform.runLater(() -> current.accept(log));
        }
    }

    public void markFailure() {
        backend.markUiFailure();
    }

    public <T> AsyncTaskHandle<T> runDownload(String operation, IoSupplier<T> supplier,
                                       Consumer<T> onSuccess, Consumer<String> onError) {
        return run(TaskLane.DOWNLOAD, operation, supplier, onSuccess, onError);
    }

    public <T> Submission submitDownloadTask(String operation, DownloadTask.Control control,
                                             IoSupplier<T> supplier,
                                             Consumer<T> onSuccess,
                                             Consumer<String> onError) {
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(control, "control");
        Objects.requireNonNull(supplier, "supplier");
        ManagedDownload<T> download = createManagedDownload(
                operation, control, supplier, onSuccess, onError);
        return submitManagedDownload(download);
    }

    public <T> DownloadTask startManagedDownload(
            DownloadTask.Managed managed, String operation, IoSupplier<T> supplier,
            Consumer<T> onSuccess, Consumer<String> onError,
            Consumer<DownloadTask> onStarted, Consumer<DownloadTask> register) {
        Objects.requireNonNull(managed, "managed");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(supplier, "supplier");
        Objects.requireNonNull(register, "register");
        DownloadTask task = managed.task();
        DownloadTask.Control control = managed.control();
        ManagedDownload<T> download = createManagedDownload(
                operation, control, supplier, onSuccess, onError);
        try {
            register.accept(task);
        } catch (RuntimeException | Error error) {
            failBeforeSubmitPreserving(download, error);
            throw error;
        }
        if (control.state().isTerminal()) {
            download.completeAlreadyTerminal();
            return task;
        }
        Submission submission = submitManagedDownload(download);
        if (submission == Submission.ACCEPTED && onStarted != null) {
            onStarted.accept(task);
        }
        return task;
    }

    private <T> ManagedDownload<T> createManagedDownload(
            String operation, DownloadTask.Control control, IoSupplier<T> supplier,
            Consumer<T> onSuccess, Consumer<String> onError) {
        ManagedDownload<T> download = new ManagedDownload<>(
                this, operation, control, supplier, onSuccess, onError);
        control.bindCancelAction(download::handleCancelResult);
        return download;
    }

    private <T> Submission submitManagedDownload(ManagedDownload<T> download) {
        Submission blocked = null;
        synchronized (downloadChannelLock) {
            if (managedDownloadsShutdown) {
                blocked = Submission.ALREADY_CANCELLED;
            } else if (download.state() != DownloadTaskState.QUEUED) {
                blocked = download.state().isTerminal()
                        ? Submission.ALREADY_CANCELLED
                        : Submission.REJECTED;
            } else {
                activeManagedDownloads.add(download);
            }
        }
        if (blocked != null) {
            if (blocked == Submission.ALREADY_CANCELLED) {
                download.cancelBeforeStart();
            }
            return blocked;
        }
        try {
            downloadExecutor.execute(download.futureTask());
            return Submission.ACCEPTED;
        } catch (RejectedExecutionException rejected) {
            removeActiveManagedDownload(download);
            if (isManagedDownloadsShutdown()) {
                download.cancelBeforeStart();
                return Submission.ALREADY_CANCELLED;
            }
            download.rejectBeforeStart(rejected);
            return Submission.REJECTED;
        } catch (RuntimeException | Error error) {
            removeActiveManagedDownload(download);
            failBeforeSubmitPreserving(download, error);
            throw error;
        }
    }

    public void shutdownManagedDownloads() {
        List<ManagedDownload<?>> active;
        synchronized (downloadChannelLock) {
            managedDownloadsShutdown = true;
            active = List.copyOf(activeManagedDownloads);
        }
        cancelManagedDownloads(active);
    }

    boolean tryStartManagedDownload(ManagedDownload<?> download) {
        synchronized (downloadChannelLock) {
            if (managedDownloadsShutdown || !activeManagedDownloads.contains(download)) {
                return false;
            }
            return download.tryStartControl();
        }
    }

    void removeActiveManagedDownload(ManagedDownload<?> download) {
        synchronized (downloadChannelLock) {
            activeManagedDownloads.remove(download);
        }
    }

    boolean isManagedDownloadsShutdown() {
        return managedDownloadsShutdown;
    }

    public int activeManagedDownloadCount() {
        synchronized (downloadChannelLock) {
            return activeManagedDownloads.size();
        }
    }

    void reportManagedFailure(String operation, Throwable cause) {
        if (cause == null) {
            return;
        }
        try {
            Throwable root = unwrap(cause);
            String message = ErrorText.translate(root);
            LOGGER.warn("{}失败", operation, root);
            sendLog(UiText.tr("log.error.operationFailed", operation, message));
        } catch (RuntimeException | Error reportingFailure) {
            ManagedDownload.suppressDistinct(cause, reportingFailure);
        }
    }

    public <T> AsyncTaskHandle<T> runCheck(String operation, IoSupplier<T> supplier,
                                    Consumer<T> onSuccess, Consumer<String> onError) {
        return run(TaskLane.CHECK, operation, supplier, onSuccess, onError);
    }

    public <T> AsyncTaskHandle<T> runMetadata(String operation, IoSupplier<T> supplier,
                                       Consumer<T> onSuccess, Consumer<String> onError) {
        return run(TaskLane.METADATA, operation, supplier, onSuccess, onError);
    }

    public <T> AsyncTaskHandle<T> runIcon(String operation, IoSupplier<T> supplier,
                                   Consumer<T> onSuccess, Consumer<String> onError) {
        return run(TaskLane.ICON, operation, supplier, onSuccess, onError);
    }

    /**
     * 图标重试使用独立线程池，不占用正常图标下载的 8 个并发槽。
     */
    public <T> AsyncTaskHandle<T> runIconRetry(String operation, long delayMillis, IoSupplier<T> supplier,
                                        Consumer<T> onSuccess, Consumer<String> onError) {
        return submitScheduled(operation, delayMillis, supplier, onSuccess, onError);
    }

    private <T> AsyncTaskHandle<T> submitScheduled(String operation, long delayMillis,
                                                   IoSupplier<T> supplier,
                                                   Consumer<T> onSuccess,
                                                   Consumer<String> onError) {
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
            return AsyncTaskHandle.cancelled();
        }
        return newTask(operation, completion, running, onSuccess, onError,
                false, FailureMode.LOG_DEBUG);
    }

    public <T> AsyncTaskHandle<T> runJava(String operation, IoSupplier<T> supplier,
                                   Consumer<T> onSuccess, Consumer<String> onError) {
        return run(TaskLane.JAVA, operation, supplier, onSuccess, onError);
    }

    public <T> AsyncTaskHandle<T> runSettings(String operation, IoSupplier<T> supplier,
                                       Consumer<T> onSuccess, Consumer<String> onError) {
        return run(TaskLane.SETTINGS, operation, supplier, onSuccess, onError);
    }

    public <T> AsyncTaskHandle<T> runLaunch(String operation, IoSupplier<T> supplier,
                                     Consumer<T> onSuccess, Consumer<String> onError) {
        return run(TaskLane.LAUNCH, operation, supplier, onSuccess, onError);
    }

    public <T> AsyncTaskHandle<T> runLaunchCheck(String operation, IoSupplier<T> supplier,
                                          Consumer<T> onSuccess, Consumer<String> onError) {
        return run(TaskLane.LAUNCH_CHECK, operation, supplier, onSuccess, onError);
    }

    public <T> AsyncTaskHandle<T> run(TaskLane lane, String operation, IoSupplier<T> supplier,
                                      Consumer<T> onSuccess, Consumer<String> onError) {
        Objects.requireNonNull(lane, "lane");
        ExecutorService executor = switch (lane) {
            case DOWNLOAD -> downloadExecutor;
            case DIRECTORY_SCAN -> directoryScanExecutor;
            case CHECK -> checkExecutor;
            case METADATA -> metadataExecutor;
            case ICON -> iconExecutor;
            case JAVA -> javaExecutor;
            case SETTINGS -> settingsExecutor;
            case LAUNCH, LAUNCH_CHECK -> launchExecutor;
        };
        if (lane == TaskLane.DIRECTORY_SCAN) {
            return submitDirectoryScan(operation, supplier, onSuccess, onError);
        }
        if (lane == TaskLane.DOWNLOAD) {
            return submitLegacyDownload(operation, supplier, onSuccess, onError,
                    lane.fatal, lane.failureMode);
        }
        return submit(operation, executor, supplier, onSuccess, onError,
                lane.fatal, lane.failureMode);
    }

    private <T> AsyncTaskHandle<T> submitLegacyDownload(String operation,
                                                        IoSupplier<T> supplier,
                                                        Consumer<T> onSuccess,
                                                        Consumer<String> onError,
                                                        boolean fatal,
                                                        FailureMode failureMode) {
        Objects.requireNonNull(supplier, "supplier");
        CompletableFuture<T> completion = new CompletableFuture<>();
        LegacyDownloadRun run = new LegacyDownloadRun(
                this, () -> execute(supplier, completion), completion);
        synchronized (downloadChannelLock) {
            if (downloadChannelShutdown) {
                return AsyncTaskHandle.cancelled();
            }
            legacyDownloadRuns.add(run);
        }
        Future<?> running;
        try {
            running = downloadExecutor.submit(run);
        } catch (RejectedExecutionException e) {
            unregisterLegacyDownload(run);
            run.cancelBeforeStart();
            return AsyncTaskHandle.cancelled();
        } catch (RuntimeException | Error failure) {
            unregisterLegacyDownload(run);
            run.cancelBeforeStart();
            throw failure;
        }
        run.attachFuture(running);
        AsyncTaskHandle<T> task = newTask(
                operation,
                completion,
                running,
                whileDownloadChannelOpen(onSuccess),
                whileDownloadChannelOpen(onError),
                fatal,
                failureMode);
        completion.whenComplete((value, failure) -> unregisterLegacyDownload(run));
        return task;
    }

    private <T> Consumer<T> whileDownloadChannelOpen(Consumer<T> callback) {
        if (callback == null) {
            return null;
        }
        return value -> {
            if (!downloadChannelShutdown) {
                callback.accept(value);
            }
        };
    }

    private boolean tryStartLegacyDownload(LegacyDownloadRun run) {
        synchronized (downloadChannelLock) {
            if (downloadChannelShutdown || !legacyDownloadRuns.contains(run)) {
                run.denyStart();
                return false;
            }
            return run.tryStart();
        }
    }

    private void unregisterLegacyDownload(LegacyDownloadRun run) {
        synchronized (downloadChannelLock) {
            legacyDownloadRuns.remove(run);
        }
    }

    private <T> AsyncTaskHandle<T> submitDirectoryScan(String operation, IoSupplier<T> supplier,
                                                       Consumer<T> onSuccess,
                                                       Consumer<String> onError) {
        synchronized (directoryScanLock) {
            if (directoryScanShutdown) {
                return AsyncTaskHandle.cancelled();
            }
            return submit(operation, directoryScanExecutor, supplier, onSuccess, onError,
                    TaskLane.DIRECTORY_SCAN.fatal, TaskLane.DIRECTORY_SCAN.failureMode, true);
        }
    }

    private <T> AsyncTaskHandle<T> submit(String operation, ExecutorService executor,
                                          IoSupplier<T> supplier, Consumer<T> onSuccess,
                                          Consumer<String> onError, boolean fatal,
                                          FailureMode failureMode) {
        return submit(operation, executor, supplier, onSuccess, onError, fatal, failureMode,
                false);
    }

    private <T> AsyncTaskHandle<T> submit(String operation, ExecutorService executor,
                                          IoSupplier<T> supplier, Consumer<T> onSuccess,
                                          Consumer<String> onError, boolean fatal,
                                          FailureMode failureMode, boolean trackDirectoryScan) {
        Objects.requireNonNull(supplier, "supplier");
        CompletableFuture<T> completion = new CompletableFuture<>();
        Future<?> running;
        try {
            running = executor.submit(() -> execute(supplier, completion));
        } catch (RejectedExecutionException e) {
            // 应用退出时线程池已经 shutdownNow()，此时仍可能有 Platform.runLater 回调进来。
            // 按“已取消”处理，避免把 RejectedExecutionException 抛到 JavaFX 线程上。
            return AsyncTaskHandle.cancelled();
        }
        AsyncTaskHandle<T> task = newTask(operation, completion, running, onSuccess, onError,
                fatal, failureMode);
        if (trackDirectoryScan) {
            directoryScanTasks.add(task);
            completion.whenComplete((value, failure) -> directoryScanTasks.remove(task));
        }
        return task;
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

    public AsyncTaskHandle<Void> executeSettings(String operation, IoAction task) {
        return executeSettings(operation, task, null, null);
    }

    public AsyncTaskHandle<Void> executeSettings(String operation, IoAction task,
                                                 Runnable onSuccess, Consumer<String> onError) {
        Objects.requireNonNull(task, "task");
        return runSettings(operation, () -> {
            task.run();
            return null;
        }, ignored -> {
            if (onSuccess != null) {
                onSuccess.run();
            }
        }, onError);
    }

    /**
     * 目录扫描统一走后端，结果始终在 JavaFX 线程回调。
     */
    public AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(Path directory,
                                                            Consumer<GameDirectoryInfo> callback) {
        return inspectGameDirectory(directory, callback, null);
    }

    public AsyncTaskHandle<GameDirectoryInfo> inspectGameDirectory(Path directory,
                                                            Consumer<GameDirectoryInfo> callback,
                                                            Consumer<String> onError) {
        if (directory == null) {
            return AsyncTaskHandle.cancelled();
        }

        return run(TaskLane.DIRECTORY_SCAN, UiText.tr("operation.inspectGameDirectory"),
                () -> instances().inspectGameDirectory(directory), callback, onError);
    }

    public AsyncTaskHandle<Boolean> checkDirectory(Path directory, Consumer<Boolean> callback,
                                            Consumer<String> onError) {
        if (directory == null) {
            return AsyncTaskHandle.cancelled();
        }
        return runCheck(UiText.tr("operation.inspectGameDirectory"),
                () -> settings().directoryExists(directory), callback, onError);
    }

    /**
     * 统一错误动作：记录日志、写入 UI 日志，并把可读消息切回 JavaFX 线程。
     */
    public void reportError(String operation, Throwable cause, Consumer<String> onError) {
        reportError(operation, cause, false, onError);
    }

    public void reportError(String operation, Throwable cause, boolean fatal, Consumer<String> onError) {
        Throwable root = unwrap(cause);
        if (root instanceof CancellationException) {
            return;
        }
        String message = ErrorText.translate(root);
        LOGGER.warn("{}失败", operation, root);
        if (fatal) {
            markFailure();
        }
        sendLog(UiText.tr("log.error.operationFailed", operation, message));
        if (onError != null) {
            Platform.runLater(() -> onError.accept(message));
        }
    }

    public void shutdown() {
        shutdownDownloadChannel();
        shutdownDirectoryScans();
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

    private void shutdownDownloadChannel() {
        List<ManagedDownload<?>> managed;
        List<LegacyDownloadRun> legacy;
        synchronized (downloadChannelLock) {
            downloadChannelShutdown = true;
            managedDownloadsShutdown = true;
            managed = List.copyOf(activeManagedDownloads);
            legacy = List.copyOf(legacyDownloadRuns);
            legacyDownloadRuns.clear();
        }
        try {
            cancelManagedDownloads(managed);
            for (LegacyDownloadRun run : legacy) {
                try {
                    run.cancelFromShutdown();
                } catch (RuntimeException | Error failure) {
                    reportUncaught(failure);
                }
            }
        } finally {
            downloadExecutor.shutdown();
        }
    }

    private static void cancelManagedDownloads(List<ManagedDownload<?>> downloads) {
        for (ManagedDownload<?> download : downloads) {
            try {
                download.cancelFromShutdown();
            } catch (RuntimeException | Error failure) {
                reportUncaught(failure);
            }
        }
    }

    private static void failBeforeSubmitPreserving(ManagedDownload<?> download, Throwable primary) {
        try {
            download.failBeforeSubmit(primary);
        } catch (RuntimeException | Error cleanupFailure) {
            ManagedDownload.suppressDistinct(primary, cleanupFailure);
        }
    }

    private static void reportUncaught(Throwable failure) {
        if (failure == null) {
            return;
        }
        Thread thread = Thread.currentThread();
        Thread.UncaughtExceptionHandler handler = thread.getUncaughtExceptionHandler();
        if (handler != null) {
            handler.uncaughtException(thread, failure);
        }
    }

    private void shutdownDirectoryScans() {
        synchronized (directoryScanLock) {
            directoryScanShutdown = true;
            for (AsyncTaskHandle<?> task : List.copyOf(directoryScanTasks)) {
                task.cancel();
            }
            directoryScanTasks.clear();
            directoryScanExecutor.shutdownNow();
        }
    }

    private enum FailureMode {
        REPORT,
        LOG_WARN,
        LOG_DEBUG
    }

    private static final class LegacyDownloadRun implements Runnable {
        private final FrontendServices services;
        private final Runnable action;
        private final CompletableFuture<?> completion;
        private boolean cancelled;
        private boolean startDenied;
        private boolean started;
        private boolean futureCancelRequested;
        private Future<?> future;

        private LegacyDownloadRun(FrontendServices services, Runnable action,
                                  CompletableFuture<?> completion) {
            this.services = Objects.requireNonNull(services, "services");
            this.action = Objects.requireNonNull(action, "action");
            this.completion = Objects.requireNonNull(completion, "completion");
        }

        @Override
        public void run() {
            if (!services.tryStartLegacyDownload(this)) {
                cancelFromGate();
                return;
            }
            action.run();
        }

        private boolean tryStart() {
            synchronized (this) {
                if (cancelled || startDenied || started) {
                    return false;
                }
                started = true;
                return true;
            }
        }

        private void denyStart() {
            synchronized (this) {
                if (!started) {
                    startDenied = true;
                }
            }
        }

        private void cancelFromGate() {
            synchronized (this) {
                startDenied = true;
                cancelled = true;
            }
            completion.cancel(false);
        }

        private void attachFuture(Future<?> future) {
            Future<?> cancelImmediately = null;
            synchronized (this) {
                this.future = future;
                if (cancelled && !startDenied && !futureCancelRequested) {
                    futureCancelRequested = true;
                    cancelImmediately = future;
                }
            }
            if (cancelImmediately != null) {
                cancelImmediately.cancel(true);
            }
        }

        private void cancelFromShutdown() {
            Future<?> toCancel = null;
            synchronized (this) {
                cancelled = true;
                if (!startDenied && future != null && !futureCancelRequested) {
                    futureCancelRequested = true;
                    toCancel = future;
                }
            }
            completion.cancel(false);
            if (toCancel != null) {
                toCancel.cancel(true);
            }
        }

        private void cancelBeforeStart() {
            synchronized (this) {
                startDenied = true;
                cancelled = true;
            }
            completion.cancel(false);
        }
    }

    public enum TaskLane {
        DOWNLOAD(FailureMode.REPORT, false),
        DIRECTORY_SCAN(FailureMode.REPORT, false),
        CHECK(FailureMode.REPORT, false),
        METADATA(FailureMode.REPORT, false),
        ICON(FailureMode.LOG_WARN, false),
        JAVA(FailureMode.REPORT, false),
        SETTINGS(FailureMode.REPORT, false),
        LAUNCH(FailureMode.REPORT, true),
        LAUNCH_CHECK(FailureMode.REPORT, false);

        private final FailureMode failureMode;
        private final boolean fatal;

        TaskLane(FailureMode failureMode, boolean fatal) {
            this.failureMode = failureMode;
            this.fatal = fatal;
        }
    }

    public enum Submission {
        ACCEPTED,
        REJECTED,
        ALREADY_CANCELLED
    }

    @FunctionalInterface
    public interface IoSupplier<T> {
        T get() throws IOException, InterruptedException;
    }

    @FunctionalInterface
    public interface IoAction {
        void run() throws IOException;
    }
}
