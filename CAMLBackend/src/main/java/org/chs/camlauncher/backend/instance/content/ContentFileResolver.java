package org.chs.camlauncher.backend.instance.content;

import org.chs.camlauncher.backend.io.SafePaths;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * 实例内容文件的启用/禁用命名与路径解析。
 */
public final class ContentFileResolver {
    private static final String DISABLED_SUFFIX = ".disabled";

    private ContentFileResolver() {
    }

    public static boolean isDisabled(String fileName) {
        return fileName != null && fileName.toLowerCase(Locale.ROOT).endsWith(DISABLED_SUFFIX);
    }

    public static String baseName(String fileName) {
        if (!isDisabled(fileName)) {
            return fileName;
        }
        return fileName.substring(0, fileName.length() - DISABLED_SUFFIX.length());
    }

    public static String disabledName(String baseName) {
        return baseName + DISABLED_SUFFIX;
    }

    public static Path enabledPath(Path directory, String baseName, String label) {
        return SafePaths.resolveChild(directory, baseName, label);
    }

    public static Path disabledPath(Path directory, String baseName, String label) {
        return SafePaths.resolveChild(directory, disabledName(baseName), label);
    }

    /**
     * 查找已禁用的实际文件/目录；兼容扫描阶段识别到的大小写变体后缀。
     */
    public static Path findDisabled(
            Path directory,
            String baseName,
            boolean includeDirectories,
            String label
    ) {
        Path disabled = disabledPath(directory, baseName, label);
        if (matches(disabled, includeDirectories)) {
            return disabled;
        }
        if (!Files.isDirectory(directory)) {
            return null;
        }
        try (Stream<Path> entries = Files.list(directory)) {
            return entries
                    .filter(path -> matches(path, includeDirectories))
                    .filter(path -> isDisabled(path.getFileName().toString()))
                    .filter(path -> baseName(path.getFileName().toString()).equals(baseName))
                    .findFirst()
                    .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 解析本地 Mod 的实际文件路径，兼容 .jar 和 .jar.disabled。
     */
    public static Path resolveModFile(Path modsDirectory, String fileName) {
        String baseName = baseName(fileName);
        Path enabled = SafePaths.resolveChild(modsDirectory, baseName, "mod file");
        if (Files.isRegularFile(enabled)) {
            return enabled;
        }
        Path disabled = disabledPath(modsDirectory, baseName, "disabled mod file");
        if (Files.isRegularFile(disabled)) {
            return disabled;
        }
        Path actual = findDisabled(modsDirectory, baseName, false, "disabled mod file");
        return actual != null ? actual : disabled;
    }

    private static boolean matches(Path path, boolean includeDirectories) {
        return Files.isRegularFile(path) || includeDirectories && Files.isDirectory(path);
    }
}
