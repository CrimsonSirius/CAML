package org.chs.camlauncher.backend.instance.install;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;

/**
 * 共享 libraries 目录的读租约；允许多个游戏准备并发读取，阻塞写事务。
 */
public final class SharedLibraryReadLease implements AutoCloseable {
    private final SharedLibraryLock.ReadHandle handle;
    private boolean closed;

    private SharedLibraryReadLease(SharedLibraryLock.ReadHandle handle) {
        this.handle = handle;
    }

    public static SharedLibraryReadLease acquire(Path librariesRoot)
            throws IOException, InterruptedException {
        return acquire(librariesRoot, InstallationLockSupport.DEFAULT_TIMEOUT);
    }

    public static SharedLibraryReadLease acquire(Path librariesRoot, Duration timeout)
            throws IOException, InterruptedException {
        Objects.requireNonNull(librariesRoot, "librariesRoot");
        Files.createDirectories(librariesRoot);
        return new SharedLibraryReadLease(SharedLibraryLock.forRoot(librariesRoot)
                .acquireRead(timeout));
    }

    @Override
    public void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        handle.close();
    }
}
