package org.chs.camlauncher.backend.instance.install;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * 共享 libraries 目录的事务式合并。
 *
 * <p>安装器生成的库先通过 {@link #merge(Path)} 写入目标目录；如果调用方在关闭前
 * 没有 {@link #commit()}，已替换的库会从备份恢复，新库会删除。事务同时持有
 * JVM 内锁和文件锁，避免多个安装器并发修改同一个 libraries 目录。</p>
 */
public final class SharedLibraryTransaction implements AutoCloseable {
    private static final Logger LOGGER = LogManager.getLogger(SharedLibraryTransaction.class);
    private static final String LOCK_FILE = ".caml-library.lock";
    private static final String TRANSACTION_PREFIX = ".caml-library-backup-";
    private static final String JOURNAL_FILE = "journal.txt";
    private static final String COMMITTED_FILE = "committed";
    private static final Map<Path, ReentrantLock> PROCESS_LOCKS = new ConcurrentHashMap<>();
    private static final ThreadLocal<Map<Path, SharedLibraryTransaction>> ACTIVE =
            new ThreadLocal<>();

    private final Path librariesRoot;
    private final Path backupRoot;
    private final ReentrantLock processLock;
    private final FileChannel lockChannel;
    private final FileLock fileLock;
    private final Path journalFile;
    private final Path committedFile;
    private final Map<Path, Change> changes = new LinkedHashMap<>();
    private boolean committed;
    private boolean closed;

    private SharedLibraryTransaction(Path librariesRoot, ReentrantLock processLock,
                                     FileChannel lockChannel, FileLock fileLock) throws IOException {
        this.librariesRoot = librariesRoot;
        this.processLock = processLock;
        this.lockChannel = lockChannel;
        this.fileLock = fileLock;
        this.backupRoot = Files.createTempDirectory(librariesRoot, TRANSACTION_PREFIX);
        this.journalFile = backupRoot.resolve(JOURNAL_FILE);
        this.committedFile = backupRoot.resolve(COMMITTED_FILE);
    }

    public static SharedLibraryTransaction begin(Path librariesRoot)
            throws IOException, InterruptedException {
        return begin(librariesRoot, InstallationLockSupport.DEFAULT_TIMEOUT);
    }

    public static SharedLibraryTransaction begin(Path librariesRoot, Duration timeout)
            throws IOException, InterruptedException {
        Objects.requireNonNull(librariesRoot, "librariesRoot");
        Path normalizedRoot = librariesRoot.toAbsolutePath().normalize();
        Files.createDirectories(normalizedRoot);
        if (current(normalizedRoot) != null) {
            throw new IllegalStateException("同一线程已有共享库事务: " + normalizedRoot);
        }

        ReentrantLock processLock = PROCESS_LOCKS.computeIfAbsent(
                normalizedRoot, ignored -> new ReentrantLock());
        InstallationLockSupport.acquireProcessLock(
                processLock, timeout, "共享库事务锁", normalizedRoot.toString());
        FileChannel channel = null;
        try {
            channel = FileChannel.open(
                    normalizedRoot.resolve(LOCK_FILE),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE
            );
            FileLock lock = InstallationLockSupport.acquireFileLock(
                    channel, timeout, "共享库事务文件锁", normalizedRoot.toString());
            recoverStaleTransactions(normalizedRoot);
            SharedLibraryTransaction transaction = new SharedLibraryTransaction(
                    normalizedRoot, processLock, channel, lock);
            Map<Path, SharedLibraryTransaction> active = ACTIVE.get();
            if (active == null) {
                active = new HashMap<>();
                ACTIVE.set(active);
            }
            active.put(normalizedRoot, transaction);
            return transaction;
        } catch (IOException | RuntimeException | InterruptedException e) {
            if (channel != null) {
                try {
                    channel.close();
                } catch (IOException closeFailure) {
                    e.addSuppressed(closeFailure);
                }
            }
            processLock.unlock();
            throw e;
        }
    }

    /**
     * 返回当前线程已持有的同一 libraries 事务，没有则为 {@code null}。
     */
    public static SharedLibraryTransaction current(Path librariesRoot) {
        Objects.requireNonNull(librariesRoot, "librariesRoot");
        Map<Path, SharedLibraryTransaction> active = ACTIVE.get();
        if (active == null) {
            return null;
        }
        SharedLibraryTransaction transaction = active.get(librariesRoot.toAbsolutePath().normalize());
        if (active.isEmpty()) {
            ACTIVE.remove();
        }
        return transaction;
    }

    private static void recoverStaleTransactions(Path librariesRoot) throws IOException {
        List<Path> stale;
        try (Stream<Path> paths = Files.list(librariesRoot)) {
            stale = paths.filter(Files::isDirectory)
                    .filter(path -> path.getFileName().toString().startsWith(TRANSACTION_PREFIX))
                    .toList();
        }
        for (Path backupRoot : stale) {
            if (Files.isRegularFile(backupRoot.resolve(COMMITTED_FILE))) {
                deleteRecursively(backupRoot);
                continue;
            }
            Path journal = backupRoot.resolve(JOURNAL_FILE);
            if (Files.isRegularFile(journal)) {
                List<String> lines = Files.readAllLines(journal);
                for (int index = lines.size() - 1; index >= 0; index--) {
                    recoverEntry(librariesRoot, backupRoot, lines.get(index));
                }
            }
            deleteRecursively(backupRoot);
        }
    }

    private static void recoverEntry(Path librariesRoot, Path backupRoot, String line)
            throws IOException {
        if (line == null || line.length() < 3 || line.charAt(1) != '\t') {
            throw new IOException("共享库事务 journal 损坏: " + backupRoot);
        }
        Path relative = Path.of(line.substring(2));
        Path destination = librariesRoot.resolve(relative).normalize();
        if (!destination.startsWith(librariesRoot)) {
            throw new IOException("共享库事务 journal 路径越界: " + line);
        }
        switch (line.charAt(0)) {
            case 'C' -> Files.deleteIfExists(destination);
            case 'R' -> {
                Path backup = backupRoot.resolve(relative).normalize();
                if (!backup.startsWith(backupRoot) || !Files.isRegularFile(backup)) {
                    throw new IOException("共享库事务 journal 缺少备份: " + line);
                }
                Files.createDirectories(destination.getParent());
                Path temporary = Files.createTempFile(
                        destination.getParent(), ".caml-library-recover-", ".part");
                try {
                    Files.copy(backup, temporary, StandardCopyOption.REPLACE_EXISTING);
                    move(temporary, destination);
                } finally {
                    Files.deleteIfExists(temporary);
                }
            }
            default -> throw new IOException("共享库事务 journal 动作未知: " + line);
        }
    }

    private static void move(Path source, Path target) throws IOException {
        try {
            Files.move(source, target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    /**
     * 把 stagedLibraries 中的文件合并到目标 libraries，并按原内容记录回滚信息。
     */
    public void merge(Path stagedLibraries) throws IOException {
        ensureOpen();
        if (stagedLibraries == null || !Files.isDirectory(stagedLibraries)) {
            return;
        }

        Path sourceRoot = stagedLibraries.toAbsolutePath().normalize();
        List<Path> files;
        try (Stream<Path> paths = Files.walk(sourceRoot)) {
            files = paths.filter(Files::isRegularFile)
                    .sorted(Comparator.comparing(path -> sourceRoot.relativize(path).toString()))
                    .toList();
        }

        for (Path source : files) {
            Path relative = sourceRoot.relativize(source);
            Path destination = librariesRoot.resolve(relative).normalize();
            if (!destination.startsWith(librariesRoot)) {
                throw new IOException("安装器库路径越界: " + source);
            }
            if (destination.equals(librariesRoot.resolve(LOCK_FILE))
                    || destination.startsWith(backupRoot)) {
                throw new IOException("安装器库路径占用事务内部文件: " + source);
            }
            if (Files.isDirectory(destination)) {
                throw new IOException("安装器库目标不是文件: " + destination);
            }

            boolean exists = Files.isRegularFile(destination);
            if (exists && Files.mismatch(source, destination) == -1) {
                continue;
            }

            recordChange(destination);

            Files.createDirectories(destination.getParent());
            Path temporary = Files.createTempFile(
                    destination.getParent(), ".caml-library-", ".part");
            try {
                Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING);
                move(temporary, destination);
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
    }

    /**
     * 在调用方直接写入目标文件前登记回滚信息。
     *
     * <p>版本安装器会把下载计划中的库直接写到最终路径；先登记再下载，
     * 可以让这些写入与 {@link #merge(Path)} 共用同一份 journal 和回滚语义。</p>
     */
    public void track(Path destination) throws IOException {
        ensureOpen();
        Objects.requireNonNull(destination, "destination");
        Path normalized = destination.toAbsolutePath().normalize();
        if (!normalized.startsWith(librariesRoot)) {
            throw new IOException("共享库事务目标越界: " + destination);
        }
        if (normalized.equals(librariesRoot.resolve(LOCK_FILE))
                || normalized.startsWith(backupRoot)) {
            throw new IOException("共享库事务目标占用内部文件: " + destination);
        }
        if (Files.isDirectory(normalized)) {
            throw new IOException("共享库事务目标不是文件: " + destination);
        }
        recordChange(normalized);
    }

    private void recordChange(Path destination) throws IOException {
        if (changes.containsKey(destination)) {
            return;
        }
        Path relative = librariesRoot.relativize(destination);
        boolean exists = Files.isRegularFile(destination);
        Path backup = exists ? backupRoot.resolve(relative).normalize() : null;
        if (backup != null) {
            ensureWithinBackup(backup);
            Files.createDirectories(backup.getParent());
            Files.copy(destination, backup, StandardCopyOption.REPLACE_EXISTING);
        }
        appendJournal(exists ? "R\t" + relative : "C\t" + relative);
        changes.put(destination, new Change(destination, backup));
    }

    /**
     * 标记事务成功；实际清理和锁释放发生在 {@link #close()}。
     */
    public void commit() throws IOException {
        ensureOpen();
        Files.writeString(committedFile, "committed\n", StandardOpenOption.CREATE_NEW);
        committed = true;
    }

    @Override
    public void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;

        IOException failure = null;
        boolean rolledBack = false;
        if (!committed) {
            try {
                rollbackChanges();
                rolledBack = true;
            } catch (IOException e) {
                failure = e;
            }
        }
        if (committed || rolledBack) {
            try {
                deleteRecursively(backupRoot);
            } catch (IOException e) {
                LOGGER.warn("无法清理共享库事务备份: {}", backupRoot, e);
            }
        } else {
            LOGGER.warn("共享库回滚未完成，保留备份用于恢复: {}", backupRoot);
        }
        try {
            fileLock.release();
        } catch (IOException e) {
            failure = recordReleaseFailure(failure, e);
        }
        try {
            lockChannel.close();
        } catch (IOException e) {
            failure = recordReleaseFailure(failure, e);
        }
        processLock.unlock();
        removeActive();
        if (failure != null) {
            throw failure;
        }
    }

    private void removeActive() {
        Map<Path, SharedLibraryTransaction> active = ACTIVE.get();
        if (active == null) {
            return;
        }
        if (active.get(librariesRoot) == this) {
            active.remove(librariesRoot);
            if (active.isEmpty()) {
                ACTIVE.remove();
            }
        }
    }

    private IOException recordReleaseFailure(IOException failure, IOException releaseFailure) {
        if (!committed && failure == null) {
            return releaseFailure;
        }
        LOGGER.warn("释放共享库事务锁失败: {}", librariesRoot, releaseFailure);
        return failure;
    }

    private void rollbackChanges() throws IOException {
        IOException failure = null;
        List<Change> ordered = new ArrayList<>(changes.values());
        for (int index = ordered.size() - 1; index >= 0; index--) {
            Change change = ordered.get(index);
            try {
                if (change.backup() == null) {
                    Files.deleteIfExists(change.destination());
                } else {
                    Path temporary = Files.createTempFile(
                            change.destination().getParent(), ".caml-library-restore-", ".part");
                    try {
                        Files.copy(change.backup(), temporary, StandardCopyOption.REPLACE_EXISTING);
                        move(temporary, change.destination());
                    } finally {
                        Files.deleteIfExists(temporary);
                    }
                }
            } catch (IOException e) {
                LOGGER.error("回滚共享库失败: {}", change.destination(), e);
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private void ensureOpen() {
        if (closed || committed) {
            throw new IllegalStateException("共享库事务已提交或关闭");
        }
    }

    private void ensureWithinBackup(Path path) throws IOException {
        if (!path.startsWith(backupRoot)) {
            throw new IOException("共享库备份路径越界: " + path);
        }
    }

    private void appendJournal(String line) throws IOException {
        Files.writeString(journalFile, line + "\n",
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    void abandonWithoutCleanupForTest() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        try {
            fileLock.release();
        } finally {
            lockChannel.close();
            processLock.unlock();
            removeActive();
        }
    }

    private record Change(Path destination, Path backup) {
    }
}
