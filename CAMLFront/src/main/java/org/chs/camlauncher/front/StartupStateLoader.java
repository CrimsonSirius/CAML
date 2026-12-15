package org.chs.camlauncher.front;

import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.api.BackendSettings;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.backend.settings.WindowState;
import org.chs.camlauncher.backend.theme.ThemeInfo;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.backend.language.contract.LanguageSelectionMode;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

final class StartupStateLoader {
    StartupState load(CAMLBackend backend, BackendConfig config, Logger logger) throws Exception {
        backend.start();
        var settingsApi = backend.settings();
        var javaApi = backend.java();
        UiText.initialize(settingsApi.languageService());

        var languageState = settingsApi.languageSnapshot();
        LanguageSelectionMode selectionMode = settingsApi.languageSelectionMode();
        String language = languageState.activeLocale();
        var fallbackMode = languageState.fallbackMode();
        String fallbackLocale = languageState.fallbackLocale();

        List<ThemeInfo> themes = List.of();
        ThemeInfo activeTheme = null;
        try {
            themes = settingsApi.listThemes();
            activeTheme = settingsApi.activeTheme();
        } catch (IOException e) {
            logger.warn("无法加载主题，将使用组件默认结构样式", e);
        }

        int maxMemoryMb = BackendSettings.DEFAULT_MAX_MEMORY_MB;
        try {
            maxMemoryMb = settingsApi.maxMemoryMb();
        } catch (IOException e) {
            logger.warn("无法读取内存设置，使用默认值 {}", BackendSettings.DEFAULT_MAX_MEMORY_MB, e);
        }

        Path gameDirectory = config.gameDirectory();
        try {
            gameDirectory = settingsApi.savedGameDirectory().orElse(config.gameDirectory());
        } catch (IOException e) {
            logger.warn("无法读取游戏位置设置，使用默认目录 {}", gameDirectory, e);
        }

        List<GameLocation> gameLocations;
        try {
            gameLocations = settingsApi.gameLocations(config.gameDirectory());
        } catch (IOException e) {
            gameLocations = List.of(new GameLocation(null, gameDirectory));
            logger.warn("无法读取游戏位置列表，将使用当前游戏位置", e);
        }

        boolean fullVersionIsolation = BackendSettings.DEFAULT_VERSION_ISOLATION
                == VersionIsolationMode.FULL;
        try {
            fullVersionIsolation = settingsApi.versionIsolationMode() == VersionIsolationMode.FULL;
        } catch (IOException e) {
            logger.warn("无法读取版本隔离设置，使用默认值 {}", BackendSettings.DEFAULT_VERSION_ISOLATION, e);
        }

        String jvmArguments = BackendSettings.DEFAULT_JVM_ARGUMENTS;
        try {
            jvmArguments = settingsApi.jvmArguments();
        } catch (IOException e) {
            logger.warn("无法读取 JVM 参数设置，使用默认值", e);
        }

        boolean autoGameLanguage = true;
        try {
            autoGameLanguage = settingsApi.autoGameLanguage();
        } catch (IOException e) {
            logger.warn("无法读取自动游戏语言设置，使用默认值 true", e);
        }

        String lastInstance = "1.21.4";
        try {
            lastInstance = settingsApi.lastLaunchedInstanceId().orElse(lastInstance);
        } catch (IOException e) {
            logger.warn("无法读取最后启动实例，使用默认实例 {}", lastInstance, e);
        }

        JavaSelectionMode javaSelectionMode = JavaSelectionMode.AUTO;
        Path javaPath = null;
        try {
            javaSelectionMode = javaApi.javaSelectionMode();
            javaPath = javaApi.selectedJavaPath().orElse(null);
        } catch (IOException e) {
            logger.warn("无法读取 Java 选择设置，使用自动选择", e);
        }

        WindowState windowState = null;
        try {
            windowState = settingsApi.savedWindowState().orElse(null);
        } catch (IOException e) {
            logger.warn("无法读取窗口状态，使用默认窗口位置", e);
        }

        LaunchSettings launchSettings = new LaunchSettings(
                maxMemoryMb, gameDirectory, fullVersionIsolation, lastInstance,
                javaSelectionMode, javaPath, autoGameLanguage, jvmArguments);
        return new StartupState(
                launchSettings,
                settingsApi.systemMemory(),
                themes,
                activeTheme,
                selectionMode,
                language,
                fallbackMode,
                fallbackLocale,
                config.gameDirectory(),
                gameLocations,
                windowState
        );
    }
}
