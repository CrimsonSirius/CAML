package org.chs.camlauncher.front.model;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;

/**
 * 统一下载登记、物理提交、开始裁决与关闭快照。
 */
final class DownloadChannel {
    private final ExecutorService executor;
    private final Object lock = new Object();
    private final LinkedHashSet<Entry> activeEntries = new LinkedHashSet<>();
    private volatile boolean managedDownloadsShutdown;
    private volatile boolean downloadChannelShutdown;

    DownloadChannel(ExecutorService executor) {
        this.executor = Objects.requireNonNull(executor, "executor");
    }

    enum Registration {
        REGISTERED,
        ALREADY_CANCELLED,
        REJECTED
    }

    enum SubmissionResult {
        ACCEPTED,
        REJECTED,
        ALREADY_CANCELLED
    }

    record ShutdownSnapshot(List<Entry> managed, List<Entry> legacy) {
        ShutdownSnapshot {
            managed = List.copyOf(managed);
            legacy = List.copyOf(legacy);
        }
    }

    abstract static class Entry {
        abstract boolean managed();

        abstract FutureTask<Void> futureTask();

        abstract Registration checkRegistration();

        abstract boolean tryStart();

        void denyStart() {
        }

        abstract void cancelForShutdown();

        abstract void cancelBeforeStart();

        abstract SubmissionResult handleExecutorRejected(
                RejectedExecutionException rejected, boolean closed);

        abstract void handleSubmitFailure(Throwable failure);
    }

    SubmissionResult submit(Entry entry) {
        Registration registration;
        synchronized (lock) {
            boolean closed = entry.managed()
                    ? managedDownloadsShutdown
                    : downloadChannelShutdown;
            if (closed) {
                registration = Registration.ALREADY_CANCELLED;
            } else {
                registration = entry.checkRegistration();
                if (registration == Registration.REGISTERED) {
                    activeEntries.add(entry);
                }
            }
        }
        if (registration == Registration.ALREADY_CANCELLED) {
            entry.cancelBeforeStart();
            return SubmissionResult.ALREADY_CANCELLED;
        }
        if (registration == Registration.REJECTED) {
            return SubmissionResult.REJECTED;
        }
        try {
            executor.execute(entry.futureTask());
            return SubmissionResult.ACCEPTED;
        } catch (RejectedExecutionException rejected) {
            remove(entry);
            boolean closed = entry.managed()
                    ? managedDownloadsShutdown
                    : downloadChannelShutdown;
            return entry.handleExecutorRejected(rejected, closed);
        } catch (RuntimeException | Error failure) {
            remove(entry);
            try {
                entry.handleSubmitFailure(failure);
            } catch (RuntimeException | Error cleanupFailure) {
                ManagedDownload.suppressDistinct(failure, cleanupFailure);
            }
            throw failure;
        }
    }

    void remove(Entry entry) {
        synchronized (lock) {
            activeEntries.remove(entry);
        }
    }

    int activeManagedCount() {
        synchronized (lock) {
            int count = 0;
            for (Entry entry : activeEntries) {
                if (entry.managed()) {
                    count++;
                }
            }
            return count;
        }
    }

    int activeLegacyCount() {
        synchronized (lock) {
            int count = 0;
            for (Entry entry : activeEntries) {
                if (!entry.managed()) {
                    count++;
                }
            }
            return count;
        }
    }

    boolean tryStart(Entry entry) {
        synchronized (lock) {
            boolean closed = entry.managed()
                    ? managedDownloadsShutdown
                    : downloadChannelShutdown;
            if (closed || !activeEntries.contains(entry)) {
                if (!entry.managed()) {
                    entry.denyStart();
                }
                return false;
            }
            return entry.tryStart();
        }
    }

    List<Entry> closeManaged() {
        synchronized (lock) {
            managedDownloadsShutdown = true;
            List<Entry> managed = new ArrayList<>();
            for (Entry entry : activeEntries) {
                if (entry.managed()) {
                    managed.add(entry);
                }
            }
            return List.copyOf(managed);
        }
    }

    ShutdownSnapshot closeAll() {
        synchronized (lock) {
            downloadChannelShutdown = true;
            managedDownloadsShutdown = true;
            List<Entry> managed = new ArrayList<>();
            List<Entry> legacy = new ArrayList<>();
            for (Entry entry : activeEntries) {
                if (entry.managed()) {
                    managed.add(entry);
                } else {
                    legacy.add(entry);
                }
            }
            for (Entry entry : legacy) {
                activeEntries.remove(entry);
            }
            return new ShutdownSnapshot(managed, legacy);
        }
    }

    boolean isManagedDownloadsShutdown() {
        return managedDownloadsShutdown;
    }

    boolean isDownloadChannelShutdown() {
        return downloadChannelShutdown;
    }
}
