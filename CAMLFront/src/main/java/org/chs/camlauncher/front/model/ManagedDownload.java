package org.chs.camlauncher.front.model;

import javafx.application.Platform;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.text.ErrorText;
import org.chs.camlauncher.front.text.UiText;

import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 一次受管下载提交的执行包装、取消动作和终态交付。
 */
final class ManagedDownload<T> extends DownloadChannel.Entry {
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

    @Override
    FutureTask<Void> futureTask() {
        return futureTask;
    }

    @Override
    boolean managed() {
        return true;
    }

    @Override
    DownloadChannel.Registration checkRegistration() {
        if (state() != DownloadTaskState.QUEUED) {
            return state().isTerminal()
                    ? DownloadChannel.Registration.ALREADY_CANCELLED
                    : DownloadChannel.Registration.REJECTED;
        }
        return DownloadChannel.Registration.REGISTERED;
    }

    DownloadTaskState state() {
        return control.state();
    }

    boolean tryStartControl() {
        return control.tryStart();
    }

    @Override
    boolean tryStart() {
        return tryStartControl();
    }

    private void cancelQueuedFromGate() {
        DownloadTask.CancelResult result = control.cancelQueuedFallback();
        if (result != DownloadTask.CancelResult.IGNORED) {
            handleCancelResult(result);
        } else {
            completeAlreadyTerminal();
        }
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
        cancelForced();
    }

    @Override
    void cancelForShutdown() {
        cancelFromShutdown();
    }

    @Override
    void cancelBeforeStart() {
        cancelForced();
    }

    private void cancelForced() {
        DownloadTask.CancelResult result = null;
        Throwable failure = null;
        try {
            result = control.requestCancel();
        } catch (RuntimeException | Error projectionFailure) {
            failure = projectionFailure;
            try {
                result = recoverCancelAfterProjectionFailure();
            } catch (RuntimeException | Error fallbackFailure) {
                suppressDistinct(projectionFailure, fallbackFailure);
                result = DownloadTask.CancelResult.IGNORED;
            }
        }
        try {
            applyForcedCancelResult(result);
        } catch (RuntimeException | Error cleanupFailure) {
            suppressDistinct(failure, cleanupFailure);
            if (failure == null) {
                failure = cleanupFailure;
            }
        }
        reportUncaught(failure);
    }

    private DownloadTask.CancelResult recoverCancelAfterProjectionFailure() {
        DownloadTaskState state = control.state();
        if (state == DownloadTaskState.QUEUED) {
            DownloadTask.CancelResult fallback = control.cancelQueuedFallback();
            if (fallback != DownloadTask.CancelResult.IGNORED) {
                return fallback;
            }
        }
        if (control.state() == DownloadTaskState.RUNNING) {
            return control.requestCancel();
        }
        return DownloadTask.CancelResult.IGNORED;
    }

    private void applyForcedCancelResult(DownloadTask.CancelResult result) {
        if (result == null || result == DownloadTask.CancelResult.IGNORED) {
            DownloadTaskState state = control.state();
            if (state.isTerminal()) {
                completeAlreadyTerminal();
                return;
            }
            if (state == DownloadTaskState.QUEUED) {
                DownloadTask.CancelResult fallback = control.cancelQueuedFallback();
                if (fallback != DownloadTask.CancelResult.IGNORED) {
                    handleCancelResult(fallback);
                }
            }
            return;
        }
        handleCancelResult(result);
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
        boolean rejected = false;
        Throwable projectionFailure = null;
        try {
            if (control.state() == DownloadTaskState.QUEUED) {
                rejected = control.reject();
            }
        } catch (RuntimeException | Error failure) {
            projectionFailure = failure;
            suppressDistinct(cause, failure);
            try {
                if (control.state() == DownloadTaskState.QUEUED) {
                    rejected = control.rejectFallback();
                }
            } catch (RuntimeException | Error fallbackFailure) {
                suppressDistinct(cause, fallbackFailure);
                suppressDistinct(projectionFailure, fallbackFailure);
            }
        }
        futureTask.cancel(false);
        if (rejected) {
            finishTerminal(TerminalKind.TERMINAL_ONLY, null, null);
        } else if (control.state().isTerminal()) {
            completeAlreadyTerminal();
        }
        reportUncaught(projectionFailure);
    }

    void rejectBeforeStart(RejectedExecutionException cause) {
        boolean rejected = false;
        Throwable projectionFailure = null;
        try {
            if (control.state() == DownloadTaskState.QUEUED) {
                rejected = control.reject();
            }
        } catch (RuntimeException | Error failure) {
            projectionFailure = failure;
            suppressDistinct(cause, failure);
            try {
                if (control.state() == DownloadTaskState.QUEUED) {
                    rejected = control.rejectFallback();
                }
            } catch (RuntimeException | Error fallbackFailure) {
                suppressDistinct(cause, fallbackFailure);
                suppressDistinct(projectionFailure, fallbackFailure);
            }
        }
        futureTask.cancel(false);
        Throwable cleanupFailure = null;
        try {
            if (rejected) {
                services.reportManagedFailure(operation, cause);
                finishTerminal(TerminalKind.FAILED, null, safeUnknownText());
            } else if (control.state().isTerminal()) {
                completeAlreadyTerminal();
            }
        } catch (RuntimeException | Error failure) {
            cleanupFailure = failure;
            suppressDistinct(cause, failure);
        }
        reportUncaught(projectionFailure);
        reportUncaught(cleanupFailure);
    }

    @Override
    DownloadChannel.SubmissionResult handleExecutorRejected(
            RejectedExecutionException rejected, boolean closed) {
        if (closed) {
            cancelBeforeStart();
            return DownloadChannel.SubmissionResult.ALREADY_CANCELLED;
        }
        rejectBeforeStart(rejected);
        return DownloadChannel.SubmissionResult.REJECTED;
    }

    @Override
    void handleSubmitFailure(Throwable primary) {
        try {
            failBeforeSubmit(primary);
        } catch (RuntimeException | Error cleanupFailure) {
            suppressDistinct(primary, cleanupFailure);
        }
    }

    private Void runWork() {
        if (!services.tryStartManagedDownload(this)) {
            if (control.state() == DownloadTaskState.QUEUED) {
                cancelQueuedFromGate();
            } else {
                completeAlreadyTerminal();
            }
            return null;
        }
        DownloadCancellationToken token = control.executionToken();
        try {
            if (token.isCancelled()) {
                finishCancelled(null);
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
                    finishCancelled(failure);
                } else if (failure instanceof Error error) {
                    finishError(error);
                } else {
                    finishFailed(failure);
                }
                return null;
            }
            finishSucceeded(value);
            return null;
        } finally {
            if (token.isCancelled()) {
                Thread.interrupted();
            }
        }
    }

    private void finishSucceeded(T value) {
        try {
            if (control.trySucceed()) {
                finishTerminal(TerminalKind.SUCCEEDED, value, null);
            }
        } catch (RuntimeException | Error projectionFailure) {
            boolean transitioned = false;
            try {
                transitioned = control.trySucceedFallback();
            } catch (RuntimeException | Error fallbackFailure) {
                suppressDistinct(projectionFailure, fallbackFailure);
            }
            DownloadTaskState state = control.state();
            if (transitioned || state == DownloadTaskState.SUCCEEDED) {
                finishTerminal(TerminalKind.SUCCEEDED, value, null);
            } else if (state.isTerminal()) {
                completeAlreadyTerminal();
            }
            reportUncaught(projectionFailure);
        }
    }

    private void finishCancelled(Throwable cancellationFailure) {
        try {
            if (control.tryCancelAfterExit()) {
                finishTerminal(TerminalKind.CANCELLED, null, null);
            }
        } catch (RuntimeException | Error projectionFailure) {
            suppressDistinct(projectionFailure, cancellationFailure);
            boolean transitioned = false;
            try {
                transitioned = control.tryCancelAfterExitFallback();
            } catch (RuntimeException | Error fallbackFailure) {
                suppressDistinct(projectionFailure, fallbackFailure);
            }
            DownloadTaskState state = control.state();
            if (transitioned || state == DownloadTaskState.CANCELLED) {
                finishTerminal(TerminalKind.CANCELLED, null, null);
            } else if (state.isTerminal()) {
                completeAlreadyTerminal();
            }
            reportUncaught(projectionFailure);
        }
    }

    private void finishFailed(Throwable failure) {
        String message = safeErrorText(failure);
        boolean transitioned;
        try {
            transitioned = control.tryFail(message);
        } catch (RuntimeException | Error projectionFailure) {
            suppressDistinct(failure, projectionFailure);
            boolean fallbackTransitioned = false;
            try {
                fallbackTransitioned = control.tryFailFallback(message);
            } catch (RuntimeException | Error fallbackFailure) {
                suppressDistinct(failure, fallbackFailure);
                suppressDistinct(projectionFailure, fallbackFailure);
            }
            if (fallbackTransitioned) {
                services.reportManagedFailure(operation, failure);
                finishTerminal(TerminalKind.FAILED, null, message);
            } else if (control.state().isTerminal()) {
                completeAlreadyTerminal();
            }
            reportUncaught(projectionFailure);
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
            suppressDistinct(error, projectionFailure);
            try {
                transitioned = control.tryFailFallback(message);
            } catch (RuntimeException | Error fallbackFailure) {
                suppressDistinct(error, fallbackFailure);
                suppressDistinct(projectionFailure, fallbackFailure);
            }
        }
        if (transitioned) {
            finishTerminal(TerminalKind.FAILED, null, message);
        } else if (control.state().isTerminal()) {
            completeAlreadyTerminal();
        }
        reportUncaught(error);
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
        boolean cancellationRequested = token.isCancelled()
                || control.state() == DownloadTaskState.CANCELLING;
        if (!cancellationRequested) {
            return false;
        }
        if (failure instanceof InterruptedException) {
            return true;
        }
        return failure.getClass() == IOException.class
                && failure.getCause() instanceof InterruptedException
                && Thread.currentThread().isInterrupted();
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

    static void suppressDistinct(Throwable primary, Throwable secondary) {
        if (primary == null || secondary == null || primary == secondary) {
            return;
        }
        for (Throwable suppressed : primary.getSuppressed()) {
            if (suppressed == secondary) {
                return;
            }
        }
        primary.addSuppressed(secondary);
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
            suppressDistinct(firstError, second);
            throw firstError;
        }
        if (second instanceof Error secondError) {
            suppressDistinct(secondError, first);
            throw secondError;
        }
        suppressDistinct(first, second);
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
