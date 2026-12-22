package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.instance.content.ContentFileResolver;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;

/**
 * 按实际 mods 目录与不含禁用后缀的基础文件名标识 Mod 状态。
 */
record ModStateKey(
        Path modsDirectory,
        String baseFileName
) {
    ModStateKey {
        modsDirectory = Objects.requireNonNull(modsDirectory, "modsDirectory")
                .toAbsolutePath()
                .normalize();
        Objects.requireNonNull(baseFileName, "baseFileName");
        if (baseFileName.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("基础文件名不能包含 NUL");
        }
        String normalizedName = baseFileName.trim();
        if (normalizedName.isEmpty()) {
            throw new IllegalArgumentException("基础文件名不能为空");
        }
        normalizedName = ContentFileResolver.baseName(normalizedName);
        if (normalizedName.isBlank()) {
            throw new IllegalArgumentException("基础文件名不能为空");
        }
        if (!normalizedName.toLowerCase(Locale.ROOT).endsWith(".jar")) {
            throw new IllegalArgumentException("不是有效的 Mod jar: " + baseFileName);
        }
        ContentFileResolver.enabledPath(modsDirectory, normalizedName, "mod file");
        baseFileName = normalizedName;
    }

    static ModStateKey of(Path modsDirectory, String fileName) {
        return new ModStateKey(modsDirectory, fileName);
    }
}
