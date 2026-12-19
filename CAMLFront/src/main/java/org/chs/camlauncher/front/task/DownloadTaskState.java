package org.chs.camlauncher.front.task;

/**
 * 下载任务的前端生命周期状态。
 */
public enum DownloadTaskState {
    QUEUED,
    RUNNING,
    CANCELLING,
    SUCCEEDED,
    FAILED,
    CANCELLED;

    public boolean isActive() {
        return this == QUEUED || this == RUNNING || this == CANCELLING;
    }

    public boolean isRunning() {
        return this == RUNNING;
    }

    public boolean isTerminal() {
        return this == SUCCEEDED || this == FAILED || this == CANCELLED;
    }

    public boolean canCancel() {
        return this == QUEUED || this == RUNNING;
    }
}
