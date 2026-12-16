package org.chs.camlauncher.front.text;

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
 * <p>需要初始化的用例通过 {@link UiTextTestScope} 限定作用域并在结束后恢复，
 * 其余用例继续验证 UiText 未初始化时的兜底文案。</p>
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
        try (UiTextTestScope ignored = UiTextTestScope.initialize(dataDirectory)) {
            assertEquals(UiText.tr("crash.window.title"),
                    CrashText.tr("crash.window.title", "内置中文", "built-in english"));
            assertNotEquals("内置中文",
                    CrashText.tr("crash.window.title", "内置中文", "built-in english"));
        }
    }
}
