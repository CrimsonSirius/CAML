package org.chs.camlauncher.front.task;

/**
 * 下载任务状态转换表的唯一规则来源。
 */
final class DownloadTaskTransitions {
    private DownloadTaskTransitions() {
    }

    static boolean allows(DownloadTaskState from, DownloadTaskState to) {
        if (from == null || to == null || from == to) {
            return false;
        }
        return switch (from) {
            case QUEUED -> to == DownloadTaskState.RUNNING
                    || to == DownloadTaskState.CANCELLED
                    || to == DownloadTaskState.FAILED;
            case RUNNING -> to == DownloadTaskState.SUCCEEDED
                    || to == DownloadTaskState.FAILED
                    || to == DownloadTaskState.CANCELLING
                    || to == DownloadTaskState.CANCELLED;
            case CANCELLING -> to == DownloadTaskState.CANCELLED
                    || to == DownloadTaskState.SUCCEEDED
                    || to == DownloadTaskState.FAILED;
            case SUCCEEDED, FAILED, CANCELLED -> false;
        };
    }
}
