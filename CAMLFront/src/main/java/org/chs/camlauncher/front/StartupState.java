package org.chs.camlauncher.front;

import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.backend.settings.WindowState;
import org.chs.camlauncher.backend.system.SystemMemoryInfo;
import org.chs.camlauncher.backend.theme.ThemeInfo;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.backend.language.contract.LanguageFallbackMode;
import org.chs.camlauncher.backend.language.contract.LanguageSelectionMode;

import java.nio.file.Path;
import java.util.List;

record StartupState(
        LaunchSettings launchSettings,
        SystemMemoryInfo systemMemory,
        List<ThemeInfo> themes,
        ThemeInfo activeTheme,
        LanguageSelectionMode languageSelectionMode,
        String language,
        LanguageFallbackMode languageFallbackMode,
        String languageFallbackLocale,
        Path defaultGameDirectory,
        List<GameLocation> gameLocations,
        WindowState savedWindowState
) {
    StartupState {
        themes = List.copyOf(themes);
        gameLocations = List.copyOf(gameLocations);
    }
}
