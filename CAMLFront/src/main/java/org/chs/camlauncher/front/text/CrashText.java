package org.chs.camlauncher.front.text;

import java.util.Locale;

/**
 * 崩溃界面的文案取值：优先走后端语言表，语言表尚未就绪时退回内置文案。
 *
 * <p>{@code Application.init()} 阶段崩溃时 {@link UiText} 很可能还没有初始化，
 * 它的 {@code requireProvider()} 会抛 {@code IllegalStateException}；后端语言服务也可能
 * 在崩溃时正处于半初始化状态。崩溃界面本身不能因此再失败一次，所以这里必须自带兜底，
 * 而不是直接调用 {@link UiText#tr(String, Object...)}。</p>
 */
public final class CrashText {
    private CrashText() {
    }

    /**
     * 取一条崩溃界面文案。
     *
     * @param key 语言表键
     * @param zh  中文兜底（含格式化占位符）
     * @param en  英文兜底（含格式化占位符）
     * @param args 格式化参数
     */
    public static String tr(String key, String zh, String en, Object... args) {
        if (UiText.isInitialized()) {
            try {
                String text = UiText.tr(key, args);
                // 渲染器对缺失键的处理是原样返回键名：那比兜底文案更难读，所以也走兜底。
                if (!key.equals(text)) {
                    return text;
                }
            } catch (RuntimeException | LinkageError unavailable) {
                // 语言服务正处于半初始化状态：退回内置文案。
            }
        }
        return fallback(zh, en, args);
    }

    private static String fallback(String zh, String en, Object... args) {
        String template = prefersChinese() ? zh : en;
        try {
            return String.format(Locale.ROOT, template, args);
        } catch (RuntimeException malformed) {
            // 模板与参数不匹配时宁可少格式化，也不能让崩溃界面再抛异常。
            return template;
        }
    }

    /** 系统默认语言是否为中文；仅用于选择兜底文案。 */
    static boolean prefersChinese() {
        String language = Locale.getDefault().getLanguage();
        return language.startsWith("zh");
    }
}
