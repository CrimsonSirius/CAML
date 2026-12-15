package org.chs.camlauncher.backend.io;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;

/**
 * 同目录临时文件与原子文件提交工具。
 *
 * <p>临时文件始终创建在目标同目录且名称唯一，不需要额外进程内锁保护临时文件名；
 * 调用方只需按业务语义保护读-改-写流程。{@link #replace(Path, Path)} 优先使用
 * {@code ATOMIC_MOVE}，平台不支持时降级为带替换的普通移动。</p>
 */
public final class AtomicFiles {
    private static final String TEMP_PREFIX = ".caml-atomic-";
    private static final String TEMP_SUFFIX = ".tmp";

    private AtomicFiles() {
    }

    /**
     * 将源文件移动到目标并替换已有目标。
     */
    public static void replace(Path source, Path target) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(target, "target");
        createParent(target);
        try {
            Files.move(source, target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * 仅当目标不存在时移动源文件；目标已存在时抛出
     * {@link java.nio.file.FileAlreadyExistsException}，绝不覆盖。
     */
    public static void createOnly(Path source, Path target) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(target, "target");
        createParent(target);
        Files.move(source, target);
    }

    public static void writeString(Path target, String content, Charset charset) throws IOException {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(content, "content");
        Objects.requireNonNull(charset, "charset");
        Path parent = targetParent(target);
        Path temporary = Files.createTempFile(parent, TEMP_PREFIX, TEMP_SUFFIX);
        try {
            Files.writeString(temporary, content, charset);
            replace(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public static void writeString(Path target, String content) throws IOException {
        writeString(target, content, StandardCharsets.UTF_8);
    }

    public static void writeBytes(Path target, byte[] content) throws IOException {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(content, "content");
        Path parent = targetParent(target);
        Path temporary = Files.createTempFile(parent, TEMP_PREFIX, TEMP_SUFFIX);
        try {
            Files.write(temporary, content);
            replace(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public static void copyReplacing(Path source, Path target) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(target, "target");
        Path parent = targetParent(target);
        Path temporary = Files.createTempFile(parent, TEMP_PREFIX, TEMP_SUFFIX);
        try {
            Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING);
            replace(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * 从流复制内容并仅当目标不存在时创建；目标已存在时返回 {@code false}，不覆盖原内容。
     */
    public static boolean copyCreateOnly(InputStream source, Path target) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(target, "target");
        Path parent = targetParent(target);
        Path temporary = Files.createTempFile(parent, TEMP_PREFIX, TEMP_SUFFIX);
        try {
            Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING);
            try {
                createOnly(temporary, target);
                return true;
            } catch (FileAlreadyExistsException exists) {
                return false;
            }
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

    private static void createParent(Path target) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
    }
}
