package org.chs.camlauncher.front.text;

import org.chs.camlauncher.backend.language.LanguageService;
import org.chs.camlauncher.backend.language.contract.LanguageSelectionMode;
import org.chs.camlauncher.backend.language.contract.LanguageTextProvider;
import org.chs.camlauncher.backend.settings.SettingsService;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

/**
 * 测试用 UiText 全局状态作用域：初始化语言环境，关闭时恢复进入前的状态。
 */
public final class UiTextTestScope implements AutoCloseable {
    private static final String DEFAULT_TEST_LOCALE = "zh_cn";

    private final LanguageTextProvider previous;
    private final LanguageService languageService;

    private UiTextTestScope(LanguageTextProvider previous, LanguageService languageService) {
        this.previous = previous;
        this.languageService = languageService;
    }

    public static UiTextTestScope initialize(Path dataDirectory) throws IOException {
        return initialize(dataDirectory, DEFAULT_TEST_LOCALE);
    }

    public static UiTextTestScope initialize(Path dataDirectory, String locale) throws IOException {
        Objects.requireNonNull(dataDirectory, "dataDirectory");
        Objects.requireNonNull(locale, "locale");
        LanguageService language = new LanguageService(
                dataDirectory, new SettingsService(dataDirectory));
        language.initialize();
        language.switchLanguage(LanguageSelectionMode.MANUAL, locale);
        return adopt(language);
    }

    public static UiTextTestScope adopt(LanguageService language) {
        Objects.requireNonNull(language, "language");
        return new UiTextTestScope(UiText.replaceProvider(language), language);
    }

    public LanguageService languageService() {
        return languageService;
    }

    @Override
    public void close() {
        UiText.replaceProvider(previous);
    }
}
