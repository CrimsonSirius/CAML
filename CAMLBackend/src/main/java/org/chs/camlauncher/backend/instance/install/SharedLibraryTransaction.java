package org.chs.camlauncher.backend.instance.install;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.io.DurableFiles;

import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.stream.Stream;

/**
 * 共享 libraries 目录的事务式合并。
 *
 * <p>事务先暂存待合并的库目录，不立即抢占全局写锁；只有 {@link #materialize()}
 * 或 {@link #commit()} 才获取短时写锁并实际写入。这样下载、外部 installer
 * 进程和内容解析都发生在锁外。事务仍使用 journal 和备份保证失败回滚。</p>
 */
public final class SharedLibraryTransaction implements AutoCloseable {
    private static final Logger LOGGER = LogManager.getLogger(SharedLibraryTransaction.class);
    private static final String LOCK_FILE = ".caml-library.lock";
    private static final String TRANSACTION_PREFIX = ".caml-library-backup-";
    private static final String PENDING_PREFIX = ".caml-library-pending-";
    private static final String JOURNAL_FILE = "journal.txt";
    private static final String COMMITTED_FILE = "committed";
    private static final ThreadLocal<Map<Path, SharedLibraryTransaction>> ACTIVE =
            ThreadLocal.withInitial(HashMap::new);

    @FunctionalInterface
    interface PendingLibraryValidator {
        void validate(Path pendingFile) throws IOException;
    }

    private final Path librariesRoot;
    private final SharedLibraryLock libraryLock;
    private final Duration lockTimeout;
    private final List<PendingMerge> pendingMerges = new ArrayList<>();
    private final Map<Path, Change> changes = new LinkedHashMap<>();
    private SharedLibraryLock.WriteHandle writeHandle;
    private Path backupRoot;
    private Path journalFile;
    private Path committedFile;
    private boolean committed;
    private boolean closed;

    private SharedLibraryTransaction(Path librariesRoot, Duration lockTimeout) {
        this.librariesRoot = librariesRoot;
        this.libraryLock = SharedLibraryLock.forRoot(librariesRoot);
        this.lockTimeout = lockTimeout;
    }

    public static SharedLibraryTransaction begin(Path librariesRoot)
            throws IOException, InterruptedException {
        return begin(librariesRoot, InstallationLockSupport.DEFAULT_TIMEOUT);
    }

    public static SharedLibraryTransaction begin(Path librariesRoot, Duration timeout)
            throws IOException, InterruptedException {
        Objects.requireNonNull(librariesRoot, "librariesRoot");
        Objects.requireNonNull(timeout, "timeout");
        Path normalizedRoot = librariesRoot.toAbsolutePath().normalize();
        Files.createDirectories(normalizedRoot);
        if (current(normalizedRoot) != null) {
            throw new IllegalStateException("同一线程已有共享库事务: " + normalizedRoot);
        }
        SharedLibraryTransaction transaction = new SharedLibraryTransaction(normalizedRoot, timeout);
        ACTIVE.get().put(normalizedRoot, transaction);
        return transaction;
    }

    /**
     * 返回当前线程已持有的同一 libraries 事务，没有则为 {@code null}。
     */
    public static SharedLibraryTransaction current(Path librariesRoot) {
        Objects.requireNonNull(librariesRoot, "librariesRoot");
        Map<Path, SharedLibraryTransaction> active = ACTIVE.get();
        SharedLibraryTransaction transaction = active.get(
                librariesRoot.toAbsolutePath().normalize());
        if (active.isEmpty()) {
            ACTIVE.remove();
        }
        return transaction;
    }

    public static void recover(Path librariesRoot) throws IOException, InterruptedException {
        recover(librariesRoot, InstallationLockSupport.DEFAULT_TIMEOUT);
    }

    static void recover(Path librariesRoot, Duration timeout)
            throws IOException, InterruptedException {
        Objects.requireNonNull(librariesRoot, "librariesRoot");
        Path normalizedRoot = librariesRoot.toAbsolutePath().normalize();
        Files.createDirectories(normalizedRoot);
        try (SharedLibraryLock.WriteHandle ignored = SharedLibraryLock.forRoot(normalizedRoot)
                .acquireWrite(timeout)) {
            recoverStaleTransactions(normalizedRoot);
        }
    }

    public boolean holdsWriteLock() {
        return writeHandle != null;
    }

    /**
     * 短时获取写锁并恢复 stale transaction，随后立即释放；不保留写锁。
     */
    public void recoverNow() throws IOException {
        ensureOpen();
        if (writeHandle != null || libraryLock.isReadHeldByCurrentThread()) {
            return;
        }
        SharedLibraryLock.WriteHandle handle;
        try {
            handle = libraryLock.acquireWrite(lockTimeout);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("等待共享库恢复锁时被中断", e);
        }
        try {
            recoverStaleTransactions(librariesRoot);
        } finally {
            handle.close();
        }
    }

    /**
     * 暂存一个库目录；实际写入延迟到 materialize/commit。
     */
    public void merge(Path stagedLibraries) throws IOException {
        ensureOpen();
        Path pending = copyToPending(stagedLibraries);
        if (pending != null) {
            pendingMerges.add(new PendingMerge(pending, true));
        }
    }

    /**
     * 暂存一个由事务拥有的临时库目录；materialize 或 close 后自动删除。
     */
    public void mergeTemporary(Path stagedLibraries) {
        ensureOpen();
        if (stagedLibraries != null) {
            pendingMerges.add(new PendingMerge(
                    stagedLibraries.toAbsolutePath().normalize(), true));
        }
    }

    /**
     * 只登记当前下载计划已接受并验证的预暂存库文件。
     *
     * <p>与 {@link #merge(Path)} 不同，这里不会接收整个目录；路径必须是
     * libraries 根目录下的相对路径，且对应文件必须已经存在于预暂存目录。
     * 每个文件先复制到事务自己的 pending 目录，再对复制完成的副本执行全部
     * 校验回调；任一回调失败都会丢弃整批副本，不会部分登记。</p>
     */
    void mergeSelected(Path stagedLibraries,
                       Map<Path, List<PendingLibraryValidator>> selectedLibraries)
            throws IOException {
        ensureOpen();
        Objects.requireNonNull(stagedLibraries, "stagedLibraries");
        Objects.requireNonNull(selectedLibraries, "selectedLibraries");
        if (selectedLibraries.isEmpty()) {
            return;
        }
        Path sourceRoot = stagedLibraries.toAbsolutePath().normalize();
        if (!Files.isDirectory(sourceRoot)) {
            throw new IOException("预暂存库目录不存在: " + stagedLibraries);
        }
        Map<Path, List<PendingLibraryValidator>> selected = new LinkedHashMap<>();
        for (Map.Entry<Path, List<PendingLibraryValidator>> entry
                : selectedLibraries.entrySet()) {
            Path relative = validateLibraryRelativePath(entry.getKey());
            List<PendingLibraryValidator> validators = Objects.requireNonNull(
                    entry.getValue(), "validators");
            if (validators.isEmpty()) {
                throw new IOException("预暂存库缺少校验约束: " + relative);
            }
            List<PendingLibraryValidator> combined = selected.computeIfAbsent(
                    relative, ignored -> new ArrayList<>());
            for (PendingLibraryValidator validator : validators) {
                combined.add(Objects.requireNonNull(validator, "validator"));
            }
        }
        Path pendingRoot = Files.createTempDirectory(PENDING_PREFIX);
        try {
            for (Map.Entry<Path, List<PendingLibraryValidator>> entry : selected.entrySet()) {
                Path relative = entry.getKey();
                Path destination = librariesRoot.resolve(relative).normalize();
                if (destination.equals(librariesRoot.resolve(LOCK_FILE))) {
                    throw new IOException("预暂存库占用事务内部文件: " + relative);
                }
                Path source = sourceRoot.resolve(relative).normalize();
                if (!source.startsWith(sourceRoot) || !Files.isRegularFile(source)) {
                    throw new IOException("预暂存库文件不存在: " + source);
                }
                Path target = pendingRoot.resolve(relative).normalize();
                if (!target.startsWith(pendingRoot)) {
                    throw new IOException("预暂存库路径越界: " + relative);
                }
                Files.createDirectories(target.getParent());
                Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                for (PendingLibraryValidator validator : entry.getValue()) {
                    validator.validate(target);
                }
            }
            pendingMerges.add(new PendingMerge(pendingRoot, true));
        } catch (IOException | RuntimeException e) {
            try {
                deleteRecursively(pendingRoot);
            } catch (IOException cleanupFailure) {
                e.addSuppressed(cleanupFailure);
            }
            throw e;
        }
    }

    /**
     * 查询当前事务中最终会覆盖到目标路径的暂存库文件。
     *
     * <p>按登记顺序倒查，确保返回的是 materialize 时最后生效的版本；较新的
     * 暂存文件即使内容校验不通过，也不会回退到更早的待合并版本。</p>
     */
    Path pendingLibraryFile(Path destination) throws IOException {
        ensureOpen();
        if (current(librariesRoot) != this) {
            throw new IllegalStateException("只能查询当前活动的共享库事务: " + librariesRoot);
        }
        Objects.requireNonNull(destination, "destination");
        Path normalized = destination.toAbsolutePath().normalize();
        if (!normalized.startsWith(librariesRoot)
                || normalized.equals(librariesRoot.resolve(LOCK_FILE))) {
            return null;
        }
        Path relative = librariesRoot.relativize(normalized);
        if (relative.getNameCount() == 0 || relative.isAbsolute()
                || relative.startsWith("..")) {
            return null;
        }
        for (int index = pendingMerges.size() - 1; index >= 0; index--) {
            Path pendingRoot = pendingMerges.get(index).path().toAbsolutePath().normalize();
            Path candidate = pendingRoot.resolve(relative).normalize();
            if (candidate.startsWith(pendingRoot) && Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 获取写锁并应用所有暂存合并；供调用方在最终校验前显式调用。
     */
    public void materialize() throws IOException {
        ensureOpen();
        if (pendingMerges.isEmpty()) {
            return;
        }
        ensureWriteLock();
        List<PendingMerge> merges = new ArrayList<>(pendingMerges);
        try {
            for (PendingMerge merge : merges) {
                mergeIntoLibraries(merge.path());
            }
            pendingMerges.clear();
        } finally {
            for (PendingMerge merge : merges) {
                if (merge.deleteAfterMaterialize()) {
                    deleteRecursively(merge.path());
                }
            }
        }
    }

    /**
     * 在调用方直接写入目标文件前登记回滚信息。
     *
     * <p>这条路径会立即获取写锁；正式安装流程应优先把文件下载到 staging 后
     * 使用 {@link #merge(Path)}，避免下载期间占用共享库写锁。</p>
     */
    public void track(Path destination) throws IOException {
        ensureOpen();
        Objects.requireNonNull(destination, "destination");
        ensureWriteLock();
        recordTrackedChange(destination);
    }

    /**
     * 标记事务成功；会先 materialize 暂存变更，再持久化 committed 标记。
     */
    public void commit() throws IOException {
        ensureOpen();
        materialize();
        ensureWriteLock();
        DurableFiles.writeStringCreateOnly(committedFile, "committed\n");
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
        if (writeHandle != null) {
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
                writeHandle.close();
            } catch (IOException e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            } finally {
                writeHandle = null;
            }
        }
        cleanupPendingTemporaries();
        removeActive();
        if (failure != null) {
            throw failure;
        }
    }

    private void ensureWriteLock() throws IOException {
        if (writeHandle != null) {
            return;
        }
        if (libraryLock.isReadHeldByCurrentThread()) {
            throw new IllegalStateException("持有共享库读租约时不能获取写锁");
        }
        SharedLibraryLock.WriteHandle acquired;
        try {
            acquired = libraryLock.acquireWrite(lockTimeout);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("等待共享库写锁时被中断", e);
        }
        try {
            recoverStaleTransactions(librariesRoot);
            Path backup = Files.createTempDirectory(librariesRoot, TRANSACTION_PREFIX);
            writeHandle = acquired;
            backupRoot = backup;
            journalFile = backup.resolve(JOURNAL_FILE);
            committedFile = backup.resolve(COMMITTED_FILE);
        } catch (IOException | RuntimeException e) {
            try {
                acquired.close();
            } catch (IOException closeFailure) {
                e.addSuppressed(closeFailure);
            }
            throw e;
        }
    }

    private void mergeIntoLibraries(Path stagedLibraries) throws IOException {
        if (!Files.isDirectory(stagedLibraries)) {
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
            if (Files.isRegularFile(destination) && Files.mismatch(source, destination) == -1) {
                continue;
            }

            recordChange(destination);
            DurableFiles.copyReplacing(source, destination);
        }
    }

    private void recordTrackedChange(Path destination) throws IOException {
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
            DurableFiles.copyReplacing(destination, backup);
        }
        appendJournal(exists ? "R\t" + relative : "C\t" + relative);
        changes.put(destination, new Change(destination, backup));
    }

    private void cleanupPendingTemporaries() {
        for (PendingMerge merge : pendingMerges) {
            if (merge.deleteAfterMaterialize()) {
                try {
                    deleteRecursively(merge.path());
                } catch (IOException e) {
                    LOGGER.warn("无法清理临时库目录: {}", merge.path(), e);
                }
            }
        }
        pendingMerges.clear();
    }

    private Path copyToPending(Path stagedLibraries) throws IOException {
        if (stagedLibraries == null || !Files.isDirectory(stagedLibraries)) {
            return null;
        }
        Path sourceRoot = stagedLibraries.toAbsolutePath().normalize();
        Path pendingRoot = Files.createTempDirectory(PENDING_PREFIX);
        try (Stream<Path> paths = Files.walk(sourceRoot)) {
            for (Path source : paths.filter(Files::isRegularFile).toList()) {
                Path relative = sourceRoot.relativize(source);
                Path destination = pendingRoot.resolve(relative).normalize();
                if (!destination.startsWith(pendingRoot)) {
                    throw new IOException("库 staging 路径越界: " + source);
                }
                Files.createDirectories(destination.getParent());
                Files.copy(source, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            try {
                deleteRecursively(pendingRoot);
            } catch (IOException cleanupFailure) {
                e.addSuppressed(cleanupFailure);
            }
            throw e;
        }
        return pendingRoot;
    }

    private static Path validateLibraryRelativePath(Path relativePath) throws IOException {
        Objects.requireNonNull(relativePath, "relativePath");
        if (relativePath.isAbsolute() || relativePath.toString().isBlank()) {
            throw new IOException("预暂存库路径必须为相对路径: " + relativePath);
        }
        Path normalized = relativePath.normalize();
        if (normalized.getNameCount() == 0 || normalized.startsWith("..")) {
            throw new IOException("预暂存库路径越界: " + relativePath);
        }
        return normalized;
    }

    private void removeActive() {
        Map<Path, SharedLibraryTransaction> active = ACTIVE.get();
        if (active.get(librariesRoot) == this) {
            active.remove(librariesRoot);
        }
        if (active.isEmpty()) {
            ACTIVE.remove();
        }
    }

    private void rollbackChanges() throws IOException {
        IOException failure = null;
        List<Change> ordered = new ArrayList<>(changes.values());
        for (int index = ordered.size() - 1; index >= 0; index--) {
            Change change = ordered.get(index);
            try {
                if (change.backup() == null) {
                    Files.deleteIfExists(change.destination());
                    DurableFiles.forceDirectory(change.destination().getParent());
                } else {
                    DurableFiles.copyReplacing(change.backup(), change.destination());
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
        DurableFiles.forceFile(journalFile);
        DurableFiles.forceDirectory(backupRoot);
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
        DurableFiles.forceDirectory(librariesRoot);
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
            case 'C' -> {
                Files.deleteIfExists(destination);
                DurableFiles.forceDirectory(destination.getParent());
            }
            case 'R' -> {
                Path backup = backupRoot.resolve(relative).normalize();
                if (!backup.startsWith(backupRoot) || !Files.isRegularFile(backup)) {
                    throw new IOException("共享库事务 journal 缺少备份: " + line);
                }
                DurableFiles.copyReplacing(backup, destination);
            }
            default -> throw new IOException("共享库事务 journal 动作未知: " + line);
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

    void abandonWithoutCleanupForTest() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        if (writeHandle != null) {
            writeHandle.close();
            writeHandle = null;
        }
        removeActive();
    }

    private record Change(Path destination, Path backup) {
    }

    private record PendingMerge(Path path, boolean deleteAfterMaterialize) {
    }
}
