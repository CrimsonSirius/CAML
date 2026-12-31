package org.chs.camlauncher.front.model;

import org.chs.camlauncher.front.task.DownloadTaskState;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 统一下载登记、开始裁决与关闭快照，不持有或执行下载任务。
 */
final class DownloadChannel {
    private final Object lock = new Object();
    private final Set<ManagedDownload<?>> activeManagedDownloads = new LinkedHashSet<>();
    private final Set<FrontendServices.LegacyDownloadRun> legacyDownloadRuns = new LinkedHashSet<>();
    private volatile boolean managedDownloadsShutdown;
    private volatile boolean downloadChannelShutdown;

    enum Registration {
        REGISTERED,
        ALREADY_CANCELLED,
        REJECTED
    }

    record ShutdownSnapshot(
            List<ManagedDownload<?>> managed,
            List<FrontendServices.LegacyDownloadRun> legacy) {
        ShutdownSnapshot {
            managed = List.copyOf(managed);
            legacy = List.copyOf(legacy);
        }
    }

    Registration registerManaged(ManagedDownload<?> download) {
        synchronized (lock) {
            if (managedDownloadsShutdown) {
                return Registration.ALREADY_CANCELLED;
            }
            if (download.state() != DownloadTaskState.QUEUED) {
                return download.state().isTerminal()
                        ? Registration.ALREADY_CANCELLED
                        : Registration.REJECTED;
            }
            activeManagedDownloads.add(download);
            return Registration.REGISTERED;
        }
    }

    boolean registerLegacy(FrontendServices.LegacyDownloadRun run) {
        synchronized (lock) {
            if (downloadChannelShutdown) {
                return false;
            }
            legacyDownloadRuns.add(run);
            return true;
        }
    }

    void removeManaged(ManagedDownload<?> download) {
        synchronized (lock) {
            activeManagedDownloads.remove(download);
        }
    }

    void removeLegacy(FrontendServices.LegacyDownloadRun run) {
        synchronized (lock) {
            legacyDownloadRuns.remove(run);
        }
    }

    int activeManagedCount() {
        synchronized (lock) {
            return activeManagedDownloads.size();
        }
    }

    int activeLegacyCount() {
        synchronized (lock) {
            return legacyDownloadRuns.size();
        }
    }

    boolean tryStartManaged(ManagedDownload<?> download) {
        synchronized (lock) {
            if (managedDownloadsShutdown || !activeManagedDownloads.contains(download)) {
                return false;
            }
            return download.tryStartControl();
        }
    }

    boolean tryStartLegacy(FrontendServices.LegacyDownloadRun run) {
        synchronized (lock) {
            if (downloadChannelShutdown || !legacyDownloadRuns.contains(run)) {
                run.denyStart();
                return false;
            }
            return run.tryStart();
        }
    }

    List<ManagedDownload<?>> closeManaged() {
        synchronized (lock) {
            managedDownloadsShutdown = true;
            return List.copyOf(activeManagedDownloads);
        }
    }

    ShutdownSnapshot closeAll() {
        synchronized (lock) {
            downloadChannelShutdown = true;
            managedDownloadsShutdown = true;
            ShutdownSnapshot snapshot = new ShutdownSnapshot(
                    List.copyOf(activeManagedDownloads), List.copyOf(legacyDownloadRuns));
            legacyDownloadRuns.clear();
            return snapshot;
        }
    }

    boolean isManagedDownloadsShutdown() {
        return managedDownloadsShutdown;
    }

    boolean isDownloadChannelShutdown() {
        return downloadChannelShutdown;
    }
}
