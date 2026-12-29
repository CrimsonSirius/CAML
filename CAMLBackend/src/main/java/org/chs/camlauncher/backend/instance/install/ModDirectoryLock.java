package org.chs.camlauncher.backend.instance.install;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 同一 JVM 内按实际 Mod 目录协调写事务；目录不存在时也使用规范化路径作为稳定身份。
 */
public final class ModDirectoryLock implements AutoCloseable {
    private static final Object REGISTRY_LOCK = new Object();
    private static final Map<Path, LockEntry> REGISTRY = new HashMap<>();
    private static final long POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(50);

    private final Path key;
    private final LockEntry entry;
    private final Thread ownerThread;
    private final AtomicBoolean closed = new AtomicBoolean();

    private ModDirectoryLock(Path key, LockEntry entry) {
        this.key = key;
        this.entry = entry;
        this.ownerThread = Thread.currentThread();
    }

    public static ModDirectoryLock acquire(Path modsDirectory)
            throws IOException, InterruptedException {
        return acquireInternal(
                modsDirectory, InstallationLockSupport.DEFAULT_TIMEOUT, null);
    }

    public static ModDirectoryLock acquire(Path modsDirectory, Duration timeout)
            throws IOException, InterruptedException {
        return acquireInternal(modsDirectory, timeout, null);
    }

    public static ModDirectoryLock acquire(
            Path modsDirectory,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(token, "token");
        return acquireInternal(
                modsDirectory, InstallationLockSupport.DEFAULT_TIMEOUT, token);
    }

    public static ModDirectoryLock acquire(
            Path modsDirectory,
            Duration timeout,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(token, "token");
        return acquireInternal(modsDirectory, timeout, token);
    }

    private static ModDirectoryLock acquireInternal(
            Path modsDirectory,
            Duration timeout,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        Path normalized = normalize(modsDirectory);
        Duration actualTimeout = validateTimeout(timeout);
        if (token != null) {
            token.throwIfCancelled();
        }

        LockEntry entry;
        synchronized (REGISTRY_LOCK) {
            entry = REGISTRY.get(normalized);
            if (entry == null) {
                entry = new LockEntry();
                REGISTRY.put(normalized, entry);
            }
            entry.references++;
        }

        long timeoutNanos = toNanosSaturated(actualTimeout);
        long startNanos = System.nanoTime();
        boolean locked = false;
        try {
            while (true) {
                if (token != null) {
                    token.throwIfCancelled();
                }
                long elapsed = System.nanoTime() - startNanos;
                long remaining = timeoutNanos - elapsed;
                if (remaining < 0) {
                    remaining = 0;
                }
                boolean acquired;
                try {
                    acquired = entry.lock.tryLock(
                            Math.min(remaining, POLL_NANOS), TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
                if (acquired) {
                    locked = true;
                    break;
                }
                if (timeoutNanos - (System.nanoTime() - startNanos) <= 0) {
                    throw new InstallationLockTimeoutException(
                            "Mod 目录锁", normalized.toString(), actualTimeout);
                }
            }
            if (token != null) {
                token.throwIfCancelled();
            }
            return new ModDirectoryLock(normalized, entry);
        } catch (InterruptedException | IOException | RuntimeException | Error failure) {
            if (locked) {
                entry.lock.unlock();
            }
            releaseReference(normalized, entry);
            throw failure;
        }
    }

    @Override
    public void close() {
        if (closed.get()) {
            return;
        }
        if (Thread.currentThread() != ownerThread) {
            throw new IllegalStateException("Mod 目录锁只能由持有线程关闭");
        }
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        try {
            entry.lock.unlock();
        } finally {
            releaseReference(key, entry);
        }
    }

    static int referenceCount(Path modsDirectory) {
        Path normalized = normalize(modsDirectory);
        synchronized (REGISTRY_LOCK) {
            LockEntry entry = REGISTRY.get(normalized);
            return entry == null ? 0 : entry.references;
        }
    }

    static int entryCount() {
        synchronized (REGISTRY_LOCK) {
            return REGISTRY.size();
        }
    }

    private static Path normalize(Path modsDirectory) {
        return Objects.requireNonNull(modsDirectory, "modsDirectory")
                .toAbsolutePath()
                .normalize();
    }

    private static Duration validateTimeout(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative()) {
            throw new IllegalArgumentException("lock timeout must not be negative");
        }
        return timeout;
    }

    private static long toNanosSaturated(Duration timeout) {
        try {
            return timeout.toNanos();
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    private static void releaseReference(Path key, LockEntry entry) {
        synchronized (REGISTRY_LOCK) {
            entry.references--;
            if (entry.references == 0 && REGISTRY.get(key) == entry) {
                REGISTRY.remove(key);
            }
        }
    }

    private static final class LockEntry {
        private final ReentrantLock lock = new ReentrantLock();
        private int references;
    }
}
