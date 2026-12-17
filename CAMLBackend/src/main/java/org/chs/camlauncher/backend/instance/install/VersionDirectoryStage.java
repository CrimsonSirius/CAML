package org.chs.camlauncher.backend.instance.install;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.instance.name.InstancePaths;
import org.chs.camlauncher.backend.io.AtomicFiles;
import org.chs.camlauncher.backend.io.DurableFiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * 版本目录的临时 staging，成功后尽力原子移动到最终实例目录。
 */
public final class VersionDirectoryStage implements AutoCloseable {
    private static final Logger LOGGER = LogManager.getLogger(VersionDirectoryStage.class);
    private static final String VERSION_STAGE_PREFIX = ".caml-version-install-";
    private static final String MODPACK_STAGE_PREFIX = ".caml-modpack-stage-";
    private static final String JOURNAL_SUFFIX = ".caml-install";

    private final Path directory;
    private final Path target;
    private final Path journal;
    private boolean committed;

    private VersionDirectoryStage(Path directory, Path target) {
        this.directory = directory;
        this.target = target;
        this.journal = journalPath(directory);
    }

    public static VersionDirectoryStage create(Path gameDirectory, String instanceId)
            throws IOException {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        InstancePaths paths = InstancePaths.of(gameDirectory, instanceId);
        Path versionsDirectory = paths.versionsDirectory();
        Files.createDirectories(versionsDirectory);
        Path target = paths.versionDirectory();
        Path staged = Files.createTempDirectory(versionsDirectory, VERSION_STAGE_PREFIX);
        VersionDirectoryStage stage = new VersionDirectoryStage(staged, target);
        try {
            stage.writeJournal(paths.instanceId().value());
            return stage;
        } catch (IOException | RuntimeException e) {
            stage.close();
            throw e;
        }
    }

    /**
     * 接管调用方已创建（或即将创建）的版本 staging 目录。
     */
    public static VersionDirectoryStage adopt(
            Path gameDirectory, String instanceId, Path stagedDirectory) throws IOException {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Objects.requireNonNull(stagedDirectory, "stagedDirectory");
        InstancePaths paths = InstancePaths.of(gameDirectory, instanceId);
        Path staged = validateStagingDirectory(gameDirectory, instanceId, stagedDirectory);
        Path target = paths.versionDirectory();
        VersionDirectoryStage stage = new VersionDirectoryStage(staged, target);
        try {
            stage.writeJournal(paths.instanceId().value());
            return stage;
        } catch (IOException | RuntimeException e) {
            stage.close();
            throw e;
        }
    }

    static Path validateStagingDirectory(
            Path gameDirectory,
            String instanceId,
            Path stagedDirectory
    ) throws IOException {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Objects.requireNonNull(stagedDirectory, "stagedDirectory");
        InstancePaths paths = InstancePaths.of(gameDirectory, instanceId);
        Path versionsDirectory = paths.versionsDirectory();
        Path staged = stagedDirectory.toAbsolutePath().normalize();
        if (!versionsDirectory.equals(staged.getParent()) || staged.equals(paths.versionDirectory())) {
            throw new IOException("版本 staging 目录无效: " + stagedDirectory);
        }
        return staged;
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted((left, right) -> right.compareTo(left)).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    /**
     * 在无安装任务运行的启动阶段恢复跨资源发布结果。
     *
     * <p>恢复记录存在而目标目录不存在时，安装按失败处理并删除 staging；目标目录已经
     * 发布时保留目标。两种情况下已提交共享库都作为 additive 缓存保留，不回滚。</p>
     */
    public static void recover(Path gameDirectory) throws IOException {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Path versionsDirectory = gameDirectory.toAbsolutePath().normalize().resolve("versions");
        if (!Files.isDirectory(versionsDirectory)) {
            return;
        }
        List<Path> entries;
        try (Stream<Path> paths = Files.list(versionsDirectory)) {
            entries = paths.toList();
        }
        for (Path entry : entries) {
            if (Files.isRegularFile(entry)
                    && entry.getFileName().toString().endsWith(JOURNAL_SUFFIX)) {
                recoverJournal(versionsDirectory, entry);
            }
        }
        for (Path entry : entries) {
            String name = entry.getFileName().toString();
            if (Files.isDirectory(entry)
                    && (name.startsWith(VERSION_STAGE_PREFIX) || name.startsWith(MODPACK_STAGE_PREFIX))
                    && !Files.exists(journalPath(entry))) {
                deleteRecursively(entry);
            }
        }
        DurableFiles.forceDirectory(versionsDirectory);
    }

    private static void recoverJournal(Path versionsDirectory, Path journal) throws IOException {
        String journalName = journal.getFileName().toString();
        String stagedName = journalName.substring(0, journalName.length() - JOURNAL_SUFFIX.length());
        Path staged = versionsDirectory.resolve(stagedName).normalize();
        if (!versionsDirectory.equals(staged.getParent())) {
            throw new IOException("版本安装恢复记录路径越界: " + journal);
        }
        String instance;
        try {
            instance = Files.readString(journal).trim();
        } catch (RuntimeException e) {
            throw new IOException("版本安装恢复记录损坏: " + journal, e);
        }
        InstancePaths paths;
        try {
            paths = InstancePaths.of(versionsDirectory.getParent(), instance);
        } catch (RuntimeException e) {
            throw new IOException("版本安装恢复记录损坏: " + journal, e);
        }
        instance = paths.instanceId().value();
        Path target = paths.versionDirectory();
        boolean published = Files.exists(target);
        deleteRecursively(staged);
        Files.deleteIfExists(journal);
        DurableFiles.forceDirectory(versionsDirectory);
        LOGGER.info("恢复版本安装记录 instance={} published={}", instance, published);
    }

    private static Path journalPath(Path staged) {
        return staged.resolveSibling(staged.getFileName().toString() + JOURNAL_SUFFIX);
    }

    private void writeJournal(String instance) throws IOException {
        DurableFiles.writeStringCreateOnly(journal, instance + "\n");
    }

    public Path directory() {
        return directory;
    }

    public boolean isCommitted() {
        return committed;
    }

    public InstalledVersion commit(InstalledVersion installed) throws IOException {
        Path target = commitDirectory();
        return installed.relocateVersionDirectory(target);
    }

    /**
     * 尽力原子发布 staging 目录并返回最终目录。
     */
    public Path commitDirectory() throws IOException {
        if (committed) {
            throw new IllegalStateException("版本 staging 已提交");
        }
        if (Files.exists(target)) {
            throw new IOException("版本目录已存在: " + target);
        }
        Files.createDirectories(target.getParent());
        AtomicFiles.createOnly(directory, target);
        committed = true;
        DurableFiles.forceDirectory(target.getParent());
        deleteJournal();
        return target;
    }

    Path journalFile() {
        return journal;
    }

    private void deleteJournal() {
        try {
            Files.deleteIfExists(journal);
            DurableFiles.forceDirectory(journal.getParent());
        } catch (IOException e) {
            LOGGER.warn("无法清理版本安装恢复记录，将在下次启动重试: {}", journal, e);
        }
    }

    @Override
    public void close() {
        if (!committed) {
            try {
                deleteRecursively(directory);
            } catch (IOException e) {
                LOGGER.warn("无法清理版本 staging，将在下次启动重试: {}", directory, e);
            }
            if (Files.exists(directory)) {
                return;
            }
        }
        deleteJournal();
    }
}
