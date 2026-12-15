package org.chs.camlauncher.backend.io;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

/**
 * 关键事务文件的持久化辅助：写入或复制后 force，再提交目标并 force 文件和父目录。
 *
 * <p>目录 fsync 在不同平台支持不一致，失败只记录 debug 日志，不阻断流程。</p>
 */
public final class DurableFiles {
    private static final Logger LOGGER = LogManager.getLogger(DurableFiles.class);
    private static final String TEMP_PREFIX = ".caml-durable-";
    private static final String TEMP_SUFFIX = ".part";

    private DurableFiles() {
    }

    public static void forceFile(Path file) throws IOException {
        Objects.requireNonNull(file, "file");
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
    }

    public static void forceDirectory(Path directory) {
        if (directory == null) {
            return;
        }
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (IOException e) {
            LOGGER.debug("无法 fsync 目录 {}（当前平台可能不支持）", directory, e);
        }
    }

    public static void copyReplacing(Path source, Path target) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(target, "target");
        Path parent = targetParent(target);
        Path temporary = Files.createTempFile(parent, TEMP_PREFIX, TEMP_SUFFIX);
        try {
            Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING);
            forceFile(temporary);
            AtomicFiles.replace(temporary, target);
            forceFile(target);
            forceDirectory(parent);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public static void writeStringCreateOnly(Path target, String content) throws IOException {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(content, "content");
        Path parent = targetParent(target);
        Path temporary = Files.createTempFile(parent, TEMP_PREFIX, TEMP_SUFFIX);
        try {
            Files.writeString(temporary, content, StandardCharsets.UTF_8);
            forceFile(temporary);
            AtomicFiles.createOnly(temporary, target);
            forceFile(target);
            forceDirectory(parent);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static Path targetParent(Path target) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        if (parent == null) {
            throw new IOException("目标路径没有父目录: " + target);
        }
        Files.createDirectories(parent);
        return parent;
    }
}
