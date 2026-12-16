package org.chs.camlauncher.front.text;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UiTextTestScopeTest {
    @Test
    void restoresPreviousProviderAfterNestedScopes(@TempDir Path dataDirectory) throws Exception {
        boolean initiallyInitialized = UiText.isInitialized();
        String initialLocale = initiallyInitialized ? UiText.locale() : null;

        try (UiTextTestScope zh = UiTextTestScope.initialize(dataDirectory.resolve("zh"))) {
            assertEquals("zh_cn", UiText.locale());
            assertEquals("zh_cn", zh.languageService().activeLocale());
            try (UiTextTestScope en = UiTextTestScope.initialize(
                    dataDirectory.resolve("en"), "en_us")) {
                assertEquals("en_us", UiText.locale());
            }
            assertEquals("zh_cn", UiText.locale());
        }

        assertEquals(initiallyInitialized, UiText.isInitialized());
        if (initiallyInitialized) {
            assertEquals(initialLocale, UiText.locale());
        }
    }
}
