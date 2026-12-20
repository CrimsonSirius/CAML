package org.chs.camlauncher.front.task;

/**
 * 单个下载任务唯一的生命周期状态与失败信息存储。
 */
final class DownloadTaskLifecycle {
    private DownloadTaskState state;
    private String failureMessage = "";

    DownloadTaskLifecycle(DownloadTaskState initialState) {
        if (initialState != DownloadTaskState.QUEUED
                && initialState != DownloadTaskState.RUNNING) {
            throw new IllegalArgumentException(
                    "Initial download task state must be QUEUED or RUNNING: " + initialState);
        }
        this.state = initialState;
    }

    synchronized DownloadTaskState readState() {
        return state;
    }

    synchronized String failureMessage() {
        return failureMessage;
    }

    synchronized boolean tryTransition(DownloadTaskState target, String failureMessage) {
        return tryTransitionFrom(state, target, failureMessage);
    }

    synchronized boolean tryTransitionFrom(DownloadTaskState expectedSource,
                                           DownloadTaskState target,
                                           String failureMessage) {
        if (state != expectedSource || !DownloadTaskTransitions.allows(state, target)) {
            return false;
        }
        state = target;
        if (target == DownloadTaskState.FAILED
                && (this.failureMessage == null || this.failureMessage.isBlank())
                && failureMessage != null
                && !failureMessage.isBlank()) {
            this.failureMessage = failureMessage;
        }
        return true;
    }
}
