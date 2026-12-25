package org.chs.camlauncher.backend.launch;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.io.AtomicFiles;
import org.chs.camlauncher.backend.language.contract.LanguageConstants;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/**
 * 首次启动实例时把游戏语言设置为启动器当前语言。
 */
final class GameLanguageInitializer {
    private static final Logger LOGGER = LogManager.getLogger(GameLanguageInitializer.class);
    private static final Pattern LOCALE_PATTERN =
            Pattern.compile("[a-z]{2,3}(?:_[a-z0-9]{2,8})*");
    private static final String OPTIONS_FILE = "options.txt";
    private static final String LANGUAGE_PREFIX = "lang:";
    /**
     * Minecraft 没有对应语言文件的启动器专有 locale，游戏语言回退到默认语言。
     */
    private static final Set<String> NON_GAME_LOCALES = Set.of(
            LanguageConstants.LATIN_LOCALE,
            LanguageConstants.TIBETAN_LOCALE
    );

    private GameLanguageInitializer() {
    }

    static void apply(Path gameDataDirectory, String launcherLocale) {
        apply(gameDataDirectory, launcherLocale, null);
    }

    static void apply(Path gameDataDirectory, String launcherLocale, Path clientJar) {
        Path options = gameDataDirectory.resolve(OPTIONS_FILE).toAbsolutePath().normalize();
        String language = minecraftLanguage(launcherLocale, clientJar);
        try {
            if (Files.isRegularFile(options)) {
                String content = Files.readString(options, StandardCharsets.UTF_8);
                if (hasLanguage(content)) {
                    return;
                }
                String separator = content.isEmpty()
                        || content.endsWith("\n")
                        || content.endsWith("\r")
                        ? ""
                        : System.lineSeparator();
                AtomicFiles.writeString(options, content + separator
                        + LANGUAGE_PREFIX + language + System.lineSeparator(), StandardCharsets.UTF_8);
            } else {
                AtomicFiles.writeString(options,
                        LANGUAGE_PREFIX + language + System.lineSeparator(), StandardCharsets.UTF_8);
            }
            LOGGER.info("首次启动自动设置游戏语言: {} -> {}", launcherLocale, language);
        } catch (IOException e) {
            // 语言初始化失败不能阻止游戏启动。
            LOGGER.warn("无法写入游戏语言设置: {}", options, e);
        }
    }

    static String minecraftLanguage(String launcherLocale) {
        String normalized = launcherLocale == null
                ? ""
                : launcherLocale.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        if ("fn_cn".equals(normalized)) {
            return LanguageConstants.SIMPLIFIED_CHINESE_LOCALE;
        }
        if (NON_GAME_LOCALES.contains(normalized)) {
            return LanguageConstants.DEFAULT_LOCALE;
        }
        if (!LOCALE_PATTERN.matcher(normalized).matches()) {
            return LanguageConstants.DEFAULT_LOCALE;
        }
        return normalized;
    }

    static String minecraftLanguage(String launcherLocale, Path clientJar) {
        String language = minecraftLanguage(launcherLocale);
        String legacyLanguage = legacyLanguageCode(language);
        if (legacyLanguage.equals(language)
                || !clientJarHasLanguage(clientJar, legacyLanguage)) {
            return language;
        }
        return legacyLanguage;
    }

    private static String legacyLanguageCode(String language) {
        int separator = language.indexOf('_');
        if (separator < 0 || separator == language.length() - 1) {
            return language;
        }
        return language.substring(0, separator + 1)
                + language.substring(separator + 1).toUpperCase(Locale.ROOT);
    }

    private static boolean clientJarHasLanguage(Path clientJar, String language) {
        if (clientJar == null || !Files.isRegularFile(clientJar)) {
            return false;
        }
        try (JarFile jar = new JarFile(clientJar.toFile(), false)) {
            return jar.getEntry("lang/" + language + ".lang") != null
                    || jar.getEntry("assets/minecraft/lang/" + language + ".lang") != null;
        } catch (IOException e) {
            LOGGER.warn("无法检查客户端语言资源: {}", clientJar, e);
            return false;
        }
    }

    private static boolean hasLanguage(String content) {
        return content.lines().anyMatch(line -> line.trim().startsWith(LANGUAGE_PREFIX));
    }

}
