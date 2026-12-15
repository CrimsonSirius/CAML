package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.language.contract.LanguageFallbackMode;
import org.chs.camlauncher.backend.language.contract.LanguageSelectionMode;

import java.io.IOException;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * 启动器语言、回退策略和游戏自动语言。
 */
final class LanguageSettingsRepository {
    private final SettingsStore store;

    LanguageSettingsRepository(SettingsStore store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    LanguageSelectionMode languageSelectionMode() throws IOException {
        String value = store.load().getProperty(SettingsSchema.LANGUAGE_MODE_KEY);
        return value != null && "manual".equalsIgnoreCase(value.trim())
                ? LanguageSelectionMode.MANUAL
                : LanguageSelectionMode.AUTO;
    }

    Optional<String> language() throws IOException {
        String raw = store.load().getProperty(SettingsSchema.LANGUAGE_KEY);
        return raw == null || raw.isBlank() ? Optional.empty() : Optional.of(raw.trim());
    }

    void setLanguage(LanguageSelectionMode mode, String locale) throws IOException {
        Objects.requireNonNull(mode, "mode");
        String value = locale == null
                ? ""
                : locale.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        store.update(properties -> {
            properties.setProperty(
                    SettingsSchema.LANGUAGE_MODE_KEY, mode.name().toLowerCase(Locale.ROOT));
            if (value.isEmpty()) {
                properties.remove(SettingsSchema.LANGUAGE_KEY);
            } else {
                properties.setProperty(SettingsSchema.LANGUAGE_KEY, value);
            }
        });
    }

    LanguageFallbackMode languageFallbackMode() throws IOException {
        String value = store.load().getProperty(SettingsSchema.LANGUAGE_FALLBACK_MODE_KEY);
        if (value == null) {
            return LanguageFallbackMode.KEY;
        }
        try {
            String normalized = value.trim().toUpperCase(Locale.ROOT);
            return "AUTO".equals(normalized)
                    ? LanguageFallbackMode.SYSTEM
                    : LanguageFallbackMode.valueOf(normalized);
        } catch (IllegalArgumentException e) {
            return LanguageFallbackMode.KEY;
        }
    }

    Optional<String> languageFallbackLocale() throws IOException {
        String raw = store.load().getProperty(SettingsSchema.LANGUAGE_FALLBACK_LOCALE_KEY);
        return raw == null || raw.isBlank() ? Optional.empty() : Optional.of(raw.trim());
    }

    void setLanguageFallback(LanguageFallbackMode mode, String locale) throws IOException {
        Objects.requireNonNull(mode, "mode");
        String value = locale == null
                ? ""
                : locale.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        store.update(properties -> {
            properties.setProperty(SettingsSchema.LANGUAGE_FALLBACK_MODE_KEY,
                    mode.name().toLowerCase(Locale.ROOT));
            if (value.isEmpty()) {
                properties.remove(SettingsSchema.LANGUAGE_FALLBACK_LOCALE_KEY);
            } else {
                properties.setProperty(SettingsSchema.LANGUAGE_FALLBACK_LOCALE_KEY, value);
            }
        });
    }

    boolean autoGameLanguage() throws IOException {
        String raw = store.load().getProperty(SettingsSchema.AUTO_GAME_LANGUAGE_KEY);
        return raw == null || !"false".equalsIgnoreCase(raw.trim());
    }

    void setAutoGameLanguage(boolean enabled) throws IOException {
        store.update(properties -> properties.setProperty(
                SettingsSchema.AUTO_GAME_LANGUAGE_KEY, Boolean.toString(enabled)));
    }
}
