package org.chs.camlauncher.front.text;

import org.chs.camlauncher.backend.language.LanguageService;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 崩溃界面文案的兜底行为。
 *
 * <p>注意 {@link UiText#initialize} 是全局一次性状态，无法重置，因此这里不去断言
 * "未初始化"这条路径，而是选择对两种状态都成立、结果恒定的用例：缺失键与
 * 已初始化后的正式键。</p>
 */
class CrashTextTest {
    private static final String MISSING_KEY = "crash.window.absentInEveryLocale";

    @TempDir
    Path dataDirectory;

    private Locale originalLocale;

    @BeforeEach
    void rememberLocale() {
        originalLocale = Locale.getDefault();
    }

    @AfterEach
    void restoreLocale() {
        Locale.setDefault(originalLocale);
    }

    @Test
    void prefersChineseFollowsSystemLocale() {
        Locale.setDefault(Locale.SIMPLIFIED_CHINESE);
        assertTrue(CrashText.prefersChinese());

        Locale.setDefault(Locale.US);
        assertFalse(CrashText.prefersChinese());
    }

    @Test
    void missingKeyFallsBackToChineseWhenSystemLocaleIsChinese() {
        Locale.setDefault(Locale.SIMPLIFIED_CHINESE);

        assertEquals("失败：boom",
                CrashText.tr(MISSING_KEY, "失败：%s", "Failed: %s", "boom"));
    }

    @Test
    void missingKeyFallsBackToEnglishOtherwise() {
        Locale.setDefault(Locale.US);

        // 语言表里明确没有这个键：无论 UiText 是否初始化，都必须走兜底文案，
        // 而不是把键名原样显示给用户。
        assertEquals("Failed: boom",
                CrashText.tr(MISSING_KEY, "失败：%s", "Failed: %s", "boom"));
    }

    @Test
    void malformedTemplateDoesNotThrow() {
        Locale.setDefault(Locale.US);

        // 模板没有占位符却传了参数：必须原样返回，不能让崩溃界面再抛异常。
        assertEquals("no placeholder",
                CrashText.tr(MISSING_KEY, "no placeholder", "no placeholder", "extra"));
    }

    @Test
    void initializedLanguageTableWinsOverFallback() throws Exception {
        SettingsService settings = new SettingsService(dataDirectory);
        LanguageService language = new LanguageService(dataDirectory, settings);
        language.initialize();
        UiText.initialize(language);

        assertEquals(UiText.tr("crash.window.title"),
                CrashText.tr("crash.window.title", "内置中文", "built-in english"));
        assertNotEquals("内置中文",
                CrashText.tr("crash.window.title", "内置中文", "built-in english"));
    }
}
