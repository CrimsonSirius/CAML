package org.chs.camlauncher.backend.launch;

import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.backend.language.contract.LanguageConstants;

import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;

/**
 * 一次启动请求的不可变上下文。
 *
 * <p>Java 选择、游戏语言和会话标识都属于具体请求，不能保存在启动服务上，
 * 否则并发启动不同实例时会互相覆盖。</p>
 */
public record LaunchContext(
        String sessionId,
        JavaSelectionMode javaSelectionMode,
        Path selectedJavaPath,
        boolean autoGameLanguage,
        String launcherLocale
) {
    public LaunchContext {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId");
        }
        Objects.requireNonNull(javaSelectionMode, "javaSelectionMode");
        selectedJavaPath = selectedJavaPath == null
                ? null
                : selectedJavaPath.toAbsolutePath().normalize();
        launcherLocale = launcherLocale == null || launcherLocale.isBlank()
                ? LanguageConstants.DEFAULT_LOCALE
                : launcherLocale;
    }

    public static LaunchContext defaults() {
        return new LaunchContext(newSessionId(), JavaSelectionMode.AUTO, null, false,
                LanguageConstants.DEFAULT_LOCALE);
    }

    public static String newSessionId() {
        return UUID.randomUUID().toString();
    }
}
