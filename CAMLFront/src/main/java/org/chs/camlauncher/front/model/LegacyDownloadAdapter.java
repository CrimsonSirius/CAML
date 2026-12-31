package org.chs.camlauncher.front.model;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;

/**
 * 旧下载入口到统一下载通道的适配器，保留 CompletableFuture 逻辑句柄语义。
 */
final class LegacyDownloadAdapter<T> extends DownloadChannel.Entry {
    @FunctionalInterface
    interface FutureTaskFactory {
        FutureTask<Void> create(Runnable runnable);
    }

    private final DownloadChannel channel;
    private final FrontendServices.IoSupplier<T> supplier;
    private final CompletableFuture<T> completion;
    private final CompletionStage<T> afterRemoval;
    private final FutureTask<Void> futureTask;
    private boolean started;
    private boolean startDenied;
    private boolean cancelled;

    LegacyDownloadAdapter(DownloadChannel channel, FrontendServices.IoSupplier<T> supplier,
                          FutureTaskFactory futureTaskFactory) {
        this.channel = Objects.requireNonNull(channel, "channel");
        this.supplier = Objects.requireNonNull(supplier, "supplier");
        this.completion = new CompletableFuture<>();
        this.futureTask = Objects.requireNonNull(
                futureTaskFactory.create(this::run), "futureTask");
        this.afterRemoval = this.completion.whenComplete(
                (value, failure) -> channel.remove(this));
    }

    static FutureTask<Void> newFutureTask(Runnable runnable) {
        return new FutureTask<>(runnable, null);
    }

    CompletableFuture<T> completion() {
        return completion;
    }

    CompletionStage<T> afterRemoval() {
        return afterRemoval;
    }

    @Override
    boolean managed() {
        return false;
    }

    @Override
    FutureTask<Void> futureTask() {
        return futureTask;
    }

    @Override
    DownloadChannel.Registration checkRegistration() {
        return completion.isDone()
                ? DownloadChannel.Registration.ALREADY_CANCELLED
                : DownloadChannel.Registration.REGISTERED;
    }

    @Override
    boolean tryStart() {
        synchronized (this) {
            if (cancelled || startDenied || started) {
                return false;
            }
            started = true;
            return true;
        }
    }

    @Override
    void denyStart() {
        synchronized (this) {
            if (!started) {
                startDenied = true;
            }
        }
    }

    @Override
    void cancelForShutdown() {
        boolean cancelFuture;
        synchronized (this) {
            cancelled = true;
            cancelFuture = !startDenied;
        }
        boolean cancelledCompletion = completion.cancel(false);
        if (cancelledCompletion && cancelFuture) {
            futureTask.cancel(true);
        }
    }

    @Override
    void cancelBeforeStart() {
        synchronized (this) {
            startDenied = true;
            cancelled = true;
        }
        completion.cancel(false);
    }

    @Override
    DownloadChannel.SubmissionResult handleExecutorRejected(
            RejectedExecutionException rejected, boolean closed) {
        cancelBeforeStart();
        return DownloadChannel.SubmissionResult.ALREADY_CANCELLED;
    }

    @Override
    void handleSubmitFailure(Throwable failure) {
        cancelBeforeStart();
    }

    private void run() {
        if (!channel.tryStart(this)) {
            cancelFromGate();
            return;
        }
        FrontendServices.execute(supplier, completion);
    }

    private void cancelFromGate() {
        synchronized (this) {
            startDenied = true;
            cancelled = true;
        }
        completion.cancel(false);
    }
}
