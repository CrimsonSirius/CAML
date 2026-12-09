package org.chs.camlauncher.backend.instance.install;

import java.io.IOException;
import java.time.Duration;
import java.util.Objects;

/**
 * 安装协调锁等待超时；携带锁类型和目标，便于日志与界面诊断。
 */
public final class InstallationLockTimeoutException extends IOException {
    private final String lockName;
    private final String target;
    private final Duration timeout;

    InstallationLockTimeoutException(String lockName, String target, Duration timeout) {
        super(lockName + "等待超时（target=" + target + ", timeout=" + timeout.toMillis() + "ms）");
        this.lockName = Objects.requireNonNull(lockName, "lockName");
        this.target = Objects.requireNonNull(target, "target");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
    }

    public String lockName() {
        return lockName;
    }

    public String target() {
        return target;
    }

    public Duration timeout() {
        return timeout;
    }
}
