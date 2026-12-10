package org.chs.camlauncher.backend.instance.install;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * 同一 libraries 目录的进程内读写锁与跨进程共享/独占文件锁。
 */
final class SharedLibraryLock {
    private static final String LOCK_FILE = ".caml-library.lock";
    private static final Map<Path, SharedLibraryLock> LOCKS = new ConcurrentHashMap<>();

    private final Path librariesRoot;
    private final Path lockFile;
    private final ReentrantReadWriteLock processLock = new ReentrantReadWriteLock(true);
    private final Object readerMonitor = new Object();
    private int readers;
    private FileChannel readerChannel;
    private FileLock readerFileLock;

    private SharedLibraryLock(Path librariesRoot) {
        this.librariesRoot = librariesRoot;
        this.lockFile = librariesRoot.resolve(LOCK_FILE);
    }

    static SharedLibraryLock forRoot(Path librariesRoot) {
        Path normalized = Objects.requireNonNull(librariesRoot, "librariesRoot")
                .toAbsolutePath()
                .normalize();
        return LOCKS.computeIfAbsent(normalized, SharedLibraryLock::new);
    }

    WriteHandle acquireWrite(Duration timeout) throws IOException, InterruptedException {
        long deadline = deadline(timeout);
        acquireProcessLock(processLock.writeLock(), timeout,
                "共享库写租约", librariesRoot.toString());
        FileChannel channel = null;
        try {
            channel = FileChannel.open(lockFile,
                    StandardOpenOption.CREATE, StandardOpenOption.READ,
                    StandardOpenOption.WRITE);
            FileLock lock = InstallationLockSupport.acquireFileLock(
                    channel, remaining(deadline), "共享库写租约文件", librariesRoot.toString());
            return new WriteHandle(this, channel, lock);
        } catch (IOException | InterruptedException | RuntimeException e) {
            closeQuietly(channel, e);
            processLock.writeLock().unlock();
            throw e;
        }
    }

    ReadHandle acquireRead(Duration timeout) throws IOException, InterruptedException {
        long deadline = deadline(timeout);
        acquireProcessLock(processLock.readLock(), timeout,
                "共享库读租约", librariesRoot.toString());
        synchronized (readerMonitor) {
            try {
                if (readers == 0) {
                    readerChannel = FileChannel.open(lockFile,
                            StandardOpenOption.CREATE, StandardOpenOption.READ,
                            StandardOpenOption.WRITE);
                    readerFileLock = InstallationLockSupport.acquireSharedFileLock(
                            readerChannel, remaining(deadline),
                            "共享库读租约文件", librariesRoot.toString());
                }
                readers++;
                return new ReadHandle(this);
            } catch (IOException | InterruptedException | RuntimeException e) {
                closeQuietly(readerChannel, e);
                readerChannel = null;
                readerFileLock = null;
                processLock.readLock().unlock();
                throw e;
            }
        }
    }

    boolean isReadHeldByCurrentThread() {
        return processLock.getReadHoldCount() > 0;
    }

    private static long deadline(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative()) {
            throw new IllegalArgumentException("lock timeout must not be negative");
        }
        return System.nanoTime() + timeout.toNanos();
    }

    private static Duration remaining(long deadline) {
        long remaining = deadline - System.nanoTime();
        return remaining <= 0 ? Duration.ZERO : Duration.ofNanos(remaining);
    }

    private static void acquireProcessLock(java.util.concurrent.locks.Lock lock,
                                           Duration timeout,
                                           String lockName, String target)
            throws IOException, InterruptedException {
        if (!lock.tryLock(timeout.toNanos(), TimeUnit.NANOSECONDS)) {
            throw new InstallationLockTimeoutException(lockName, target, timeout);
        }
    }

    private void releaseRead() throws IOException {
        IOException failure = null;
        synchronized (readerMonitor) {
            readers--;
            if (readers == 0) {
                try {
                    if (readerFileLock != null) {
                        readerFileLock.release();
                    }
                } catch (IOException e) {
                    failure = e;
                }
                try {
                    if (readerChannel != null) {
                        readerChannel.close();
                    }
                } catch (IOException e) {
                    if (failure == null) {
                        failure = e;
                    } else {
                        failure.addSuppressed(e);
                    }
                } finally {
                    readerFileLock = null;
                    readerChannel = null;
                }
            }
        }
        processLock.readLock().unlock();
        if (failure != null) {
            throw failure;
        }
    }

    private static void closeQuietly(FileChannel channel, Throwable original) {
        if (channel == null) {
            return;
        }
        try {
            channel.close();
        } catch (IOException e) {
            original.addSuppressed(e);
        }
    }

    static final class ReadHandle implements AutoCloseable {
        private final SharedLibraryLock owner;
        private boolean closed;

        private ReadHandle(SharedLibraryLock owner) {
            this.owner = owner;
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            owner.releaseRead();
        }
    }

    static final class WriteHandle implements AutoCloseable {
        private final SharedLibraryLock owner;
        private final FileChannel channel;
        private final FileLock fileLock;
        private boolean closed;

        private WriteHandle(SharedLibraryLock owner, FileChannel channel, FileLock fileLock) {
            this.owner = owner;
            this.channel = channel;
            this.fileLock = fileLock;
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            IOException failure = null;
            try {
                fileLock.release();
            } catch (IOException e) {
                failure = e;
            }
            try {
                channel.close();
            } catch (IOException e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            } finally {
                owner.processLock.writeLock().unlock();
            }
            if (failure != null) {
                throw failure;
            }
        }
    }
}
