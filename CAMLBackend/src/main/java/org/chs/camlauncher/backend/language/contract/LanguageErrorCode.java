package org.chs.camlauncher.backend.language.contract;

/**
 * 语言加载与切换的稳定错误码。
 */
public enum LanguageErrorCode {
    BOOTSTRAP_FAILED,
    LOCALE_INVALID,
    LOCALE_NOT_SUPPORTED,
    FILE_NOT_FOUND,
    FILE_READ_FAILED,
    FILE_WRITE_FAILED,
    JSON_INVALID,
    KEY_MISSING,
    PLACEHOLDER_INVALID
}
