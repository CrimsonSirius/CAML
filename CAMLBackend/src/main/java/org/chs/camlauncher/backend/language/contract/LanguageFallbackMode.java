package org.chs.camlauncher.backend.language.contract;

/**
 * 翻译缺失时的回退策略。
 */
public enum LanguageFallbackMode {
    SYSTEM,
    DEFAULT,
    KEY,
    CUSTOM
}
