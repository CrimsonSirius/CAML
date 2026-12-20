package org.chs.camlauncher.front.task;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.front.text.UiText;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 跨页面重建保留的下载任务句柄。
 */
public final class DownloadTask {
    private final String titleKey;
    private final Object[] titleArgs;
    private final String subject;
    private final DownloadTelemetry telemetry;
    private final DownloadCancellationToken token;
    private final DownloadTaskLifecycle lifecycle;
    private final boolean managed;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private volatile BooleanSupplier cancelAction;
    private volatile Control control;
    private boolean terminalNotified;

    public DownloadTask(String titleKey, Object[] titleArgs, String subject,
                        DownloadTelemetry telemetry, DownloadCancellationToken token) {
        this(titleKey, titleArgs, subject, telemetry, token,
                Objects.requireNonNull(telemetry, "telemetry").lifecycle(), false);
    }

    private DownloadTask(String titleKey, Object[] titleArgs, String subject,
                         DownloadTelemetry telemetry, DownloadCancellationToken token,
                         DownloadTaskLifecycle lifecycle, boolean managed) {
        this.titleKey = Objects.requireNonNull(titleKey, "titleKey");
        this.titleArgs = titleArgs == null ? new Object[0] : titleArgs.clone();
        this.subject = subject == null ? "" : subject;
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry");
        this.token = Objects.requireNonNull(token, "token");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.managed = managed;
    }

    public static Managed createManaged(String titleKey, Object[] titleArgs, String subject) {
        DownloadTaskLifecycle lifecycle = new DownloadTaskLifecycle(DownloadTaskState.QUEUED);
        DownloadTelemetry telemetry = new DownloadTelemetry(lifecycle, false);
        DownloadCancellationToken token = new DownloadCancellationToken();
        DownloadTask task = new DownloadTask(
                titleKey, titleArgs, subject, telemetry, token, lifecycle, true);
        Control control = new Control(task, lifecycle, telemetry, token);
        task.control = control;
        return new Managed(task, control);
    }

    public String title() {
        return UiText.tr(titleKey, titleArgs);
    }

    public String subject() {
        return subject;
    }

    public DownloadTelemetry telemetry() {
        return telemetry;
    }

    public DownloadCancellationToken token() {
        if (managed) {
            throw new UnsupportedOperationException(
                    "受管任务不暴露可写取消令牌，请使用 Control.executionToken()");
        }
        return token;
    }

    public boolean isCancellationRequested() {
        return token.isCancelled();
    }

    public DownloadTaskState state() {
        return lifecycle.readState();
    }

    public boolean isQueued() {
        return state() == DownloadTaskState.QUEUED;
    }

    public DownloadTelemetry.Snapshot snapshot() {
        return telemetry.snapshot();
    }

    public boolean isRunning() {
        return state() == DownloadTaskState.RUNNING;
    }

    public boolean isActive() {
        return state().isActive();
    }

    public boolean isCancelling() {
        return state() == DownloadTaskState.CANCELLING;
    }

    public boolean canCancel() {
        return state().canCancel();
    }

    public boolean isTerminal() {
        return state().isTerminal();
    }

    public void attach(BooleanSupplier cancelAction) {
        Objects.requireNonNull(cancelAction, "cancelAction");
        if (managed) {
            throw new UnsupportedOperationException(
                    "受管任务只能通过 Control 绑定取消动作");
        }
        synchronized (lifecycle) {
            if (!lifecycle.readState().isTerminal()) {
                this.cancelAction = cancelAction;
            }
        }
    }

    public boolean cancel() {
        if (managed) {
            return control.cancel();
        }
        BooleanSupplier current;
        synchronized (lifecycle) {
            if (lifecycle.readState().isTerminal()) {
                return false;
            }
            current = cancelAction;
        }
        boolean cancelled = current != null && current.getAsBoolean();
        if (cancelled) {
            markCancelled();
        } else {
            synchronized (lifecycle) {
                if (!lifecycle.readState().isTerminal()) {
                    token.cancel();
                }
            }
        }
        return cancelled;
    }

    public void markCancelled() {
        ensureDirectTerminalWriteAllowed();
        if (telemetry.tryMarkCancelled()) {
            token.cancel();
            dispatchTerminalOnce();
        }
    }

    public void complete() {
        ensureDirectTerminalWriteAllowed();
        if (telemetry.tryMarkCompleted()) {
            dispatchTerminalOnce();
        }
    }

    public void fail(String message) {
        ensureDirectTerminalWriteAllowed();
        if (telemetry.tryMarkFailed(message)) {
            dispatchTerminalOnce();
        }
    }

    public void addListener(Runnable listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    boolean dispatchTerminalOnce() {
        List<Runnable> snapshot;
        synchronized (lifecycle) {
            if (terminalNotified || !lifecycle.readState().isTerminal()) {
                return false;
            }
            terminalNotified = true;
            cancelAction = null;
            snapshot = List.copyOf(listeners);
        }
        notifyListeners(snapshot);
        return true;
    }

    private void ensureDirectTerminalWriteAllowed() {
        if (managed) {
            throw new UnsupportedOperationException(
                    "受管下载任务必须通过 DownloadTask.Control 更新终态");
        }
    }

    private static void notifyListeners(List<Runnable> snapshot) {
        RuntimeException firstRuntime = null;
        Error firstError = null;
        for (Runnable listener : snapshot) {
            try {
                listener.run();
            } catch (RuntimeException error) {
                if (firstError != null) {
                    suppressDistinct(firstError, error);
                } else if (firstRuntime == null) {
                    firstRuntime = error;
                } else {
                    suppressDistinct(firstRuntime, error);
                }
            } catch (Error error) {
                if (firstError == null) {
                    firstError = error;
                    if (firstRuntime != null) {
                        suppressDistinct(firstError, firstRuntime);
                        firstRuntime = null;
                    }
                } else {
                    suppressDistinct(firstError, error);
                }
            }
        }
        if (firstError != null) {
            throw firstError;
        }
        if (firstRuntime != null) {
            throw firstRuntime;
        }
    }

    private static void suppressDistinct(Throwable primary, Throwable secondary) {
        if (primary != null && secondary != null && primary != secondary) {
            primary.addSuppressed(secondary);
        }
    }

    public enum CancelResult {
        CANCELLED_BEFORE_START,
        SIGNAL_RUNNING,
        IGNORED
    }

    public static final class Control {
        private final DownloadTask task;
        private final DownloadTaskLifecycle lifecycle;
        private final DownloadTelemetry telemetry;
        private final DownloadCancellationToken token;
        private Consumer<CancelResult> cancelAction;
        private boolean cancelActionBound;
        private boolean lateCancelSignalPending;

        private Control(DownloadTask task, DownloadTaskLifecycle lifecycle,
                        DownloadTelemetry telemetry, DownloadCancellationToken token) {
            this.task = task;
            this.lifecycle = lifecycle;
            this.telemetry = telemetry;
            this.token = token;
        }

        public DownloadTaskState state() {
            return lifecycle.readState();
        }

        public boolean tryStart() {
            return telemetry.tryTransitionAndProjectFrom(
                    DownloadTaskState.QUEUED, DownloadTaskState.RUNNING, null, null);
        }

        public CancelResult requestCancel() {
            return transitionCancel(false).result();
        }

        public DownloadCancellationToken executionToken() {
            return token;
        }

        private CancelStep transitionCancel(boolean claimAction) {
            DownloadTaskState observed = lifecycle.readState();
            if (observed != DownloadTaskState.QUEUED
                    && observed != DownloadTaskState.RUNNING) {
                return CancelStep.IGNORED;
            }
            String cancelledStage = observed == DownloadTaskState.QUEUED
                    ? telemetry.cancelledStageLabel()
                    : null;

            synchronized (lifecycle) {
                DownloadTaskState actual = lifecycle.readState();
                if (actual == DownloadTaskState.QUEUED) {
                    if (!telemetry.tryTransitionAndProjectFrom(
                            DownloadTaskState.QUEUED, DownloadTaskState.CANCELLED,
                            null, cancelledStage)) {
                        return CancelStep.IGNORED;
                    }
                    token.cancel();
                    Consumer<CancelResult> action = null;
                    if (claimAction) {
                        action = cancelAction;
                        cancelAction = null;
                    }
                    clearCancelReferencesLocked();
                    return new CancelStep(CancelResult.CANCELLED_BEFORE_START, action);
                } else if (actual == DownloadTaskState.RUNNING) {
                    if (!telemetry.tryTransitionAndProjectFrom(
                            DownloadTaskState.RUNNING, DownloadTaskState.CANCELLING,
                            null, null)) {
                        return CancelStep.IGNORED;
                    }
                    token.cancel();
                    Consumer<CancelResult> action = null;
                    if (claimAction) {
                        action = cancelAction;
                        cancelAction = null;
                        if (action == null) {
                            lateCancelSignalPending = true;
                        } else {
                            lateCancelSignalPending = false;
                        }
                    }
                    return new CancelStep(CancelResult.SIGNAL_RUNNING, action);
                }
                return CancelStep.IGNORED;
            }
        }

        public boolean trySucceed() {
            if (!isExecutionActive(lifecycle.readState())) {
                return false;
            }
            String stageLabel = telemetry.completedStageLabel();
            boolean changed;
            synchronized (lifecycle) {
                DownloadTaskState actual = lifecycle.readState();
                if (!isExecutionActive(actual)) {
                    return false;
                }
                changed = telemetry.tryTransitionAndProjectFrom(
                        actual, DownloadTaskState.SUCCEEDED, null, stageLabel);
                if (changed) {
                    clearCancelReferencesLocked();
                }
            }
            return changed;
        }

        public boolean trySucceedFallback() {
            synchronized (lifecycle) {
                DownloadTaskState actual = lifecycle.readState();
                if (!isExecutionActive(actual)) {
                    return false;
                }
                boolean changed = telemetry.tryTransitionAndProjectFallback(
                        actual, DownloadTaskState.SUCCEEDED, null);
                if (changed) {
                    clearCancelReferencesLocked();
                }
                return changed;
            }
        }

        public boolean tryFail(String message) {
            if (!isFailureWritable(lifecycle.readState())) {
                return false;
            }
            String resolvedFailure = DownloadTelemetry.failureText(message);
            String stageLabel = telemetry.failedStageLabel();
            boolean changed;
            synchronized (lifecycle) {
                DownloadTaskState actual = lifecycle.readState();
                if (!isFailureWritable(actual)) {
                    return false;
                }
                changed = telemetry.tryTransitionAndProjectFrom(
                        actual, DownloadTaskState.FAILED, resolvedFailure, stageLabel);
                if (changed) {
                    clearCancelReferencesLocked();
                }
            }
            return changed;
        }

        public boolean tryFailFallback(String message) {
            synchronized (lifecycle) {
                DownloadTaskState actual = lifecycle.readState();
                if (!isFailureWritable(actual)) {
                    return false;
                }
                boolean changed = telemetry.tryTransitionAndProjectFallback(
                        actual, DownloadTaskState.FAILED, message);
                if (changed) {
                    clearCancelReferencesLocked();
                }
                return changed;
            }
        }

        public boolean tryCancelAfterExit() {
            if (!isExecutionActive(lifecycle.readState())) {
                return false;
            }
            String stageLabel = telemetry.cancelledStageLabel();
            boolean changed;
            synchronized (lifecycle) {
                DownloadTaskState actual = lifecycle.readState();
                if (!isExecutionActive(actual)) {
                    return false;
                }
                changed = telemetry.tryTransitionAndProjectFrom(
                        actual, DownloadTaskState.CANCELLED, null, stageLabel);
                if (changed) {
                    clearCancelReferencesLocked();
                }
            }
            return changed;
        }

        public boolean tryCancelAfterExitFallback() {
            synchronized (lifecycle) {
                DownloadTaskState actual = lifecycle.readState();
                if (!isExecutionActive(actual)) {
                    return false;
                }
                boolean changed = telemetry.tryTransitionAndProjectFallback(
                        actual, DownloadTaskState.CANCELLED, null);
                if (changed) {
                    clearCancelReferencesLocked();
                }
                return changed;
            }
        }

        public boolean reject() {
            if (lifecycle.readState() != DownloadTaskState.QUEUED) {
                return false;
            }
            String resolvedFailure = DownloadTelemetry.failureText(null);
            String stageLabel = telemetry.failedStageLabel();
            boolean changed;
            synchronized (lifecycle) {
                if (lifecycle.readState() != DownloadTaskState.QUEUED) {
                    return false;
                }
                changed = telemetry.tryTransitionAndProjectFrom(
                        DownloadTaskState.QUEUED, DownloadTaskState.FAILED,
                        resolvedFailure, stageLabel);
                if (changed) {
                    clearCancelReferencesLocked();
                }
            }
            return changed;
        }

        public boolean rejectFallback() {
            synchronized (lifecycle) {
                if (lifecycle.readState() != DownloadTaskState.QUEUED) {
                    return false;
                }
                boolean changed = telemetry.tryTransitionAndProjectFallback(
                        DownloadTaskState.QUEUED, DownloadTaskState.FAILED, null);
                if (changed) {
                    clearCancelReferencesLocked();
                }
                return changed;
            }
        }

        public CancelResult cancelQueuedFallback() {
            synchronized (lifecycle) {
                if (lifecycle.readState() != DownloadTaskState.QUEUED) {
                    return CancelResult.IGNORED;
                }
                if (!telemetry.tryTransitionAndProjectFallback(
                        DownloadTaskState.QUEUED, DownloadTaskState.CANCELLED, null)) {
                    return CancelResult.IGNORED;
                }
                token.cancel();
                clearCancelReferencesLocked();
                return CancelResult.CANCELLED_BEFORE_START;
            }
        }

        public boolean dispatchTerminalOnce() {
            return task.dispatchTerminalOnce();
        }

        public void bindCancelAction(Consumer<CancelResult> action) {
            Objects.requireNonNull(action, "cancelAction");
            CancelResult lateResult = null;
            synchronized (lifecycle) {
                if (cancelActionBound) {
                    throw new IllegalStateException(
                            "受管任务只能绑定一次取消动作");
                }
                DownloadTaskState state = lifecycle.readState();
                if (state.isTerminal()) {
                    return;
                }
                cancelActionBound = true;
                if (state == DownloadTaskState.CANCELLING) {
                    cancelAction = null;
                    if (lateCancelSignalPending) {
                        lateCancelSignalPending = false;
                        lateResult = CancelResult.SIGNAL_RUNNING;
                    }
                } else {
                    cancelAction = action;
                }
            }
            if (lateResult != null) {
                action.accept(lateResult);
            }
        }

        boolean cancel() {
            CancelStep step = transitionCancel(true);
            if (step.result() == CancelResult.IGNORED) {
                return false;
            }
            if (step.action() != null) {
                step.action().accept(step.result());
            }
            return true;
        }

        private void clearCancelReferencesLocked() {
            cancelAction = null;
            lateCancelSignalPending = false;
        }

        private static boolean isExecutionActive(DownloadTaskState state) {
            return state == DownloadTaskState.RUNNING
                    || state == DownloadTaskState.CANCELLING;
        }

        private static boolean isFailureWritable(DownloadTaskState state) {
            return state == DownloadTaskState.QUEUED
                    || state == DownloadTaskState.RUNNING
                    || state == DownloadTaskState.CANCELLING;
        }

        private record CancelStep(CancelResult result, Consumer<CancelResult> action) {
            private static final CancelStep IGNORED =
                    new CancelStep(CancelResult.IGNORED, null);
        }
    }

    public record Managed(DownloadTask task, Control control) {
        public Managed {
            Objects.requireNonNull(task, "task");
            Objects.requireNonNull(control, "control");
        }
    }
}
