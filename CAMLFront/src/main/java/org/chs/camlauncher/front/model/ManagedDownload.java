package org.chs.camlauncher.front.model;

import javafx.application.Platform;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.text.ErrorText;
import org.chs.camlauncher.front.text.UiText;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 一次受管下载提交的执行包装、取消动作和终态交付。
 */
final class ManagedDownload<T> {
    private static final String FALLBACK_UNKNOWN_ERROR = "Unknown error";

    private final FrontendServices services;
    private final String operation;
    private final DownloadTask.Control control;
    private final FrontendServices.IoSupplier<T> supplier;
    private final Consumer<T> onSuccess;
    private final Consumer<String> onError;
    private final FutureTask<Void> futureTask;
    private final AtomicBoolean cancellationHandled = new AtomicBoolean();
    private final AtomicBoolean terminalDeliveryScheduled = new AtomicBoolean();

    ManagedDownload(FrontendServices services, String operation, DownloadTask.Control control,
                    FrontendServices.IoSupplier<T> supplier, Consumer<T> onSuccess,
                    Consumer<String> onError) {
        this.services = Objects.requireNonNull(services, "services");
        this.operation = operation == null ? "" : operation;
        this.control = Objects.requireNonNull(control, "control");
        this.supplier = Objects.requireNonNull(supplier, "supplier");
        this.onSuccess = onSuccess;
        this.onError = onError;
        this.futureTask = new FutureTask<>(this::runWork, null);
    }

    FutureTask<Void> futureTask() {
        return futureTask;
    }

    DownloadTaskState state() {
        return control.state();
    }

    void handleCancelResult(DownloadTask.CancelResult result) {
        if (result == null || result == DownloadTask.CancelResult.IGNORED) {
            return;
        }
        if (!cancellationHandled.compareAndSet(false, true)) {
            return;
        }
        switch (result) {
            case CANCELLED_BEFORE_START -> {
                futureTask.cancel(false);
                finishTerminal(TerminalKind.CANCELLED, null, null);
            }
            case SIGNAL_RUNNING -> futureTask.cancel(true);
            case IGNORED -> {
            }
        }
    }

    void cancelFromShutdown() {
        handleCancelResult(control.requestCancel());
    }

    void cancelBeforeStart() {
        DownloadTask.CancelResult result = control.requestCancel();
        if (result == DownloadTask.CancelResult.IGNORED) {
            completeAlreadyTerminal();
        } else {
            handleCancelResult(result);
        }
    }

    void completeAlreadyTerminal() {
        DownloadTaskState state = control.state();
        if (!state.isTerminal()) {
            return;
        }
        futureTask.cancel(false);
        if (state == DownloadTaskState.CANCELLED) {
            finishTerminal(TerminalKind.CANCELLED, null, null);
        } else {
            finishTerminal(TerminalKind.TERMINAL_ONLY, null, null);
        }
    }

    void failBeforeSubmit(Throwable cause) {
        try {
            boolean rejected = false;
            if (control.state() == DownloadTaskState.QUEUED) {
                rejected = control.reject();
            }
            futureTask.cancel(false);
            if (rejected) {
                finishTerminal(TerminalKind.TERMINAL_ONLY, null, null);
            } else if (control.state().isTerminal()) {
                completeAlreadyTerminal();
            }
        } catch (RuntimeException | Error cleanupFailure) {
            if (cause != null && cleanupFailure != cause) {
                cause.addSuppressed(cleanupFailure);
            }
        }
    }

    void rejectBeforeStart(RejectedExecutionException cause) {
        boolean rejected = false;
        try {
            if (control.state() == DownloadTaskState.QUEUED) {
                rejected = control.reject();
            }
        } catch (RuntimeException | Error failure) {
            if (failure != cause) {
                cause.addSuppressed(failure);
            }
        }
        futureTask.cancel(false);
        if (rejected) {
            services.reportManagedFailure(operation, cause);
            finishTerminal(TerminalKind.FAILED, null, safeUnknownText());
        } else if (control.state().isTerminal()) {
            completeAlreadyTerminal();
        }
    }

    private Void runWork() {
        if (!control.tryStart()) {
            return null;
        }
        DownloadCancellationToken token = control.executionToken();
        try {
            if (token.isCancelled()) {
                finishCancelled();
                return null;
            }
            T value;
            try {
                value = supplier.get();
            } catch (Throwable failure) {
                boolean cancelled = isCancellationFailure(failure, token);
                if (containsInterrupted(failure)) {
                    Thread.currentThread().interrupt();
                }
                if (cancelled) {
                    finishCancelled();
                } else if (failure instanceof Error error) {
                    finishError(error);
                } else {
                    finishFailed(failure);
                }
                return null;
            }
            if (control.trySucceed()) {
                finishTerminal(TerminalKind.SUCCEEDED, value, null);
            }
            return null;
        } finally {
            if (token.isCancelled()) {
                Thread.interrupted();
            }
        }
    }

    private void finishCancelled() {
        if (control.tryCancelAfterExit()) {
            finishTerminal(TerminalKind.CANCELLED, null, null);
        }
    }

    private void finishFailed(Throwable failure) {
        String message = safeErrorText(failure);
        boolean transitioned;
        try {
            transitioned = control.tryFail(message);
        } catch (RuntimeException | Error projectionFailure) {
            if (failure != null && projectionFailure != failure) {
                failure.addSuppressed(projectionFailure);
            }
            return;
        }
        if (!transitioned) {
            return;
        }
        services.reportManagedFailure(operation, failure);
        finishTerminal(TerminalKind.FAILED, null, message);
    }

    private void finishError(Error error) {
        String message = safeErrorText(error);
        boolean transitioned = false;
        try {
            transitioned = control.tryFail(message);
        } catch (RuntimeException | Error projectionFailure) {
            if (projectionFailure != error) {
                error.addSuppressed(projectionFailure);
            }
        }
        if (transitioned) {
            finishTerminal(TerminalKind.FAILED, null, message);
        }
        Thread thread = Thread.currentThread();
        Thread.UncaughtExceptionHandler handler = thread.getUncaughtExceptionHandler();
        if (handler != null) {
            handler.uncaughtException(thread, error);
        }
    }

    private void finishTerminal(TerminalKind kind, T value, String failureMessage) {
        if (!terminalDeliveryScheduled.compareAndSet(false, true)) {
            return;
        }
        services.removeActiveManagedDownload(this);
        Runnable delivery = () -> deliver(kind, value, failureMessage);
        if (Platform.isFxApplicationThread()) {
            delivery.run();
            return;
        }
        try {
            Platform.runLater(delivery);
        } catch (IllegalStateException toolkitUnavailable) {
            Thread thread = Thread.currentThread();
            Thread.UncaughtExceptionHandler handler = thread.getUncaughtExceptionHandler();
            if (handler != null) {
                handler.uncaughtException(thread, toolkitUnavailable);
            }
        }
    }

    private void deliver(TerminalKind kind, T value, String failureMessage) {
        if (services.isManagedDownloadsShutdown()) {
            return;
        }
        Throwable listenerFailure = runGuarded(control::dispatchTerminalOnce);
        Throwable businessFailure = switch (kind) {
            case SUCCEEDED -> onSuccess == null ? null : runGuarded(() -> onSuccess.accept(value));
            case FAILED -> onError == null ? null : runGuarded(() -> onError.accept(failureMessage));
            case CANCELLED, TERMINAL_ONLY -> null;
        };
        rethrowCombined(listenerFailure, businessFailure);
    }

    private boolean isCancellationFailure(Throwable failure, DownloadCancellationToken token) {
        if (failure == null || failure instanceof Error) {
            return false;
        }
        if (failure instanceof CancellationException) {
            return true;
        }
        return failure instanceof InterruptedException
                && (token.isCancelled() || control.state() == DownloadTaskState.CANCELLING);
    }

    private static boolean containsInterrupted(Throwable failure) {
        Throwable current = failure;
        int depth = 0;
        while (current != null && depth++ < 32) {
            if (current instanceof InterruptedException) {
                return true;
            }
            Throwable cause = current.getCause();
            if (cause == current) {
                break;
            }
            current = cause;
        }
        return false;
    }

    private static Throwable runGuarded(Runnable action) {
        try {
            action.run();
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

    private static String safeErrorText(Throwable failure) {
        try {
            String translated = ErrorText.translate(failure);
            if (translated != null && !translated.isBlank()) {
                return translated;
            }
        } catch (RuntimeException | Error ignored) {
            // 翻译失败不能阻止失败终态与回调。
        }
        if (failure != null) {
            String message = failure.getMessage();
            if (message != null && !message.isBlank()) {
                return message;
            }
        }
        return safeUnknownText();
    }

    private static String safeUnknownText() {
        try {
            String translated = UiText.tr("download.stage.unknownError");
            if (translated != null && !translated.isBlank()) {
                return translated;
            }
        } catch (RuntimeException | Error ignored) {
            // 使用回退文本。
        }
        return FALLBACK_UNKNOWN_ERROR;
    }

    private enum TerminalKind {
        SUCCEEDED,
        FAILED,
        CANCELLED,
        TERMINAL_ONLY
    }
}
