package org.chs.camlauncher.backend.update;

/**
 * 启动器更新检查结果。
 */
public record UpdateCheckResult(Status status, String currentVersion, String latestVersion) {
    public UpdateCheckResult {
        if (status == null || currentVersion == null || latestVersion == null) {
            throw new IllegalArgumentException("status, currentVersion and latestVersion must not be null");
        }
    }

    public enum Status {
        UP_TO_DATE,
        UPDATE_AVAILABLE
    }
}
