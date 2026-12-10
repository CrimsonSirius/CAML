package org.chs.camlauncher.backend.instance.install;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

final class InstallationLockSupport {
    static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(5);
    private static final long RETRY_NANOS = TimeUnit.MILLISECONDS.toNanos(25);

    private InstallationLockSupport() {
    }

    static void acquireProcessLock(ReentrantLock lock, Duration timeout,
                                   String lockName, String target)
            throws IOException, InterruptedException {
        Objects.requireNonNull(lock, "lock");
        Duration actualTimeout = validateTimeout(timeout);
        if (!lock.tryLock(actualTimeout.toNanos(), TimeUnit.NANOSECONDS)) {
            throw new InstallationLockTimeoutException(lockName, target, actualTimeout);
        }
    }

    static FileLock acquireFileLock(FileChannel channel, Duration timeout,
                                    String lockName, String target)
            throws IOException, InterruptedException {
        return acquireFileLock(channel, timeout, lockName, target, false);
    }

    static FileLock acquireSharedFileLock(FileChannel channel, Duration timeout,
                                          String lockName, String target)
            throws IOException, InterruptedException {
        return acquireFileLock(channel, timeout, lockName, target, true);
    }

    private static FileLock acquireFileLock(FileChannel channel, Duration timeout,
                                            String lockName, String target, boolean shared)
            throws IOException, InterruptedException {
        Objects.requireNonNull(channel, "channel");
        Duration actualTimeout = validateTimeout(timeout);
        long deadline = System.nanoTime() + actualTimeout.toNanos();
        while (true) {
            FileLock lock = tryFileLock(channel, shared);
            if (lock != null) {
                return lock;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new InstallationLockTimeoutException(lockName, target, actualTimeout);
            }
            try {
                TimeUnit.NANOSECONDS.sleep(Math.min(remaining, RETRY_NANOS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw e;
            }
        }
    }

    private static FileLock tryFileLock(FileChannel channel, boolean shared) throws IOException {
        try {
            return shared
                    ? channel.tryLock(0, Long.MAX_VALUE, true)
                    : channel.tryLock();
        } catch (OverlappingFileLockException e) {
            return null;
        }
    }

    private static Duration validateTimeout(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative()) {
            throw new IllegalArgumentException("lock timeout must not be negative");
        }
        return timeout;
    }
}
