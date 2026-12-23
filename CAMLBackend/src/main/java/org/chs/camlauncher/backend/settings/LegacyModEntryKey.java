package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.instance.content.ContentFileResolver;

import java.util.Locale;
import java.util.Objects;

/**
 * 旧 disabledMods 中一条历史记录的身份。
 */
record LegacyModEntryKey(
        String legacyInstanceKey,
        String legacyFileName
) {
    LegacyModEntryKey {
        Objects.requireNonNull(legacyInstanceKey, "legacyInstanceKey");
        Objects.requireNonNull(legacyFileName, "legacyFileName");
        validateLegacyInstanceKey(legacyInstanceKey);
        validateLegacyFileName(legacyFileName);
    }

    private static void validateLegacyInstanceKey(String value) {
        if (value.isEmpty() || value.isBlank()) {
            throw new IllegalArgumentException("历史实例键不能为空");
        }
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("历史实例键不能包含 NUL");
        }
        requirePairedSurrogates(value, "历史实例键");
    }

    private static void validateLegacyFileName(String value) {
        if (value.isEmpty() || value.isBlank()) {
            throw new IllegalArgumentException("历史文件名不能为空");
        }
        if (!value.equals(value.strip())) {
            throw new IllegalArgumentException("历史文件名不能包含首尾空白");
        }
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("历史文件名不能包含 NUL");
        }
        requirePairedSurrogates(value, "历史文件名");
        if (value.indexOf('/') >= 0 || value.indexOf('\\') >= 0) {
            throw new IllegalArgumentException("历史文件名不能包含目录分隔符");
        }
        if (value.length() >= 2
                && value.charAt(1) == ':'
                && isAsciiDriveLetter(value.charAt(0))) {
            throw new IllegalArgumentException("历史文件名不能是 Windows 盘符路径");
        }
        for (int index = 0; index < value.length(); index++) {
            if (Character.isISOControl(value.charAt(index))) {
                throw new IllegalArgumentException("历史文件名不能包含控制字符");
            }
        }
        if (ContentFileResolver.isDisabled(value)) {
            throw new IllegalArgumentException("历史文件名不能包含禁用后缀");
        }
        if (!value.toLowerCase(Locale.ROOT).endsWith(".jar")) {
            throw new IllegalArgumentException("历史文件名不是有效的 Mod jar");
        }
    }

    private static boolean isAsciiDriveLetter(char c) {
        return (c >= 'A' && c <= 'Z')
                || (c >= 'a' && c <= 'z');
    }

    private static void requirePairedSurrogates(String value, String label) {
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (Character.isHighSurrogate(character)) {
                if (index + 1 >= value.length()
                        || !Character.isLowSurrogate(value.charAt(index + 1))) {
                    throw new IllegalArgumentException(label + "包含未配对的高代理项");
                }
                index++;
            } else if (Character.isLowSurrogate(character)) {
                throw new IllegalArgumentException(label + "包含未配对的低代理项");
            }
        }
    }
}
