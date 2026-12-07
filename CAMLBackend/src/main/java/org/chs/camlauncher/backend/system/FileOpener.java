package org.chs.camlauncher.backend.system;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 使用系统默认程序打开单个文件，不依赖 JavaFX。
 */
public final class FileOpener {
    private static final Logger LOGGER = LogManager.getLogger(FileOpener.class);

    private FileOpener() {
    }

    public static void open(Path file) throws IOException {
        Path normalized = Objects.requireNonNull(file, "file")
                .toAbsolutePath()
                .normalize();
        if (!Files.isRegularFile(normalized)) {
            throw new IOException("文件不存在: " + normalized);
        }

        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        List<String> command;
        if (osName.contains("win")) {
            command = List.of("cmd.exe", "/c", "start", "", normalized.toString());
        } else if (osName.contains("mac")) {
            command = List.of("open", normalized.toString());
        } else {
            command = List.of("xdg-open", normalized.toString());
        }

        new ProcessBuilder(command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        LOGGER.info("已打开文件: {}", normalized);
    }
}
