package org.chs.camlauncher.version.update;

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
        UPDATE_AVAILABLE,
        /**
         * 本次检查被跳过：版本来自 {@code -Dcaml.version} 诊断覆盖，与远端发布版本不可比。
         *
         * <p>此时 {@code latestVersion} 与 {@code currentVersion} 相同，调用方不应据此提示更新。</p>
         */
        SKIPPED
    }
}
