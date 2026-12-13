package org.chs.camlauncher.front.viewmodel.settings;

import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.language.LanguageSnapshot;
import org.chs.camlauncher.backend.settings.UpdateCheckMode;
import org.chs.camlauncher.backend.settings.WindowState;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.language.contract.LanguageFallbackMode;
import org.chs.camlauncher.language.contract.LanguageSelectionMode;

import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 设置页的通用持久化：内存、JVM、窗口、更新、下载、主题和语言。
 */
final class GeneralSettingsViewModel {
    private final FrontendServices services;
    private final Supplier<LaunchSettings> launchSettings;
    private final SettingsSaveSupport saves;

    GeneralSettingsViewModel(FrontendServices services, Supplier<LaunchSettings> launchSettings,
                             SettingsSaveSupport saves) {
        this.services = services;
        this.launchSettings = launchSettings;
        this.saves = saves;
    }

    void saveMaxMemoryMbAsync(int maxMemoryMb) {
        LaunchSettings settings = launchSettings.get();
        if (settings == null) {
            return;
        }
        int previous = settings.maxMemoryMb();
        settings.setMaxMemoryMb(maxMemoryMb);
        saves.saveWithRollback(UiText.tr("operation.saveMaxMemory"),
                () -> services.settings().setMaxMemoryMb(maxMemoryMb),
                () -> {
                    if (settings.maxMemoryMb() == maxMemoryMb) {
                        settings.setMaxMemoryMb(previous);
                    }
                });
    }

    AsyncTaskHandle<String> saveJvmArgumentsAsync(
            String arguments, Consumer<String> onSaved, Consumer<String> onError) {
        String normalized = arguments == null ? "" : arguments.trim();
        LaunchSettings settings = launchSettings.get();
        String previous = settings == null ? "" : settings.jvmArguments();
        if (settings != null) {
            settings.setJvmArguments(normalized);
        }
        return services.runSettings(UiText.tr("operation.saveJvmArguments"), () -> {
            services.settings().setJvmArguments(normalized);
            return normalized;
        }, onSaved, message -> {
            if (settings != null && Objects.equals(settings.jvmArguments(), normalized)) {
                settings.setJvmArguments(previous);
            }
            if (onError != null) {
                onError.accept(message);
            }
        });
    }

    void saveWindowStateAsync(WindowState state) {
        Objects.requireNonNull(state, "state");
        services.executeSettings(UiText.tr("operation.saveWindowState"),
                () -> services.settings().saveWindowState(state));
    }

    void saveUpdateCheckModeAsync(UpdateCheckMode mode) {
        Objects.requireNonNull(mode, "mode");
        saves.save(UiText.tr("operation.saveUpdateCheckMode"),
                () -> services.settings().setUpdateCheckMode(mode));
    }

    void saveAutoGameLanguageAsync(boolean enabled) {
        LaunchSettings settings = launchSettings.get();
        if (settings == null) {
            return;
        }
        boolean previous = settings.autoGameLanguage();
        settings.setAutoGameLanguage(enabled);
        saves.saveWithRollback(UiText.tr("operation.saveAutoGameLanguage"),
                () -> services.settings().setAutoGameLanguage(enabled),
                () -> {
                    if (settings.autoGameLanguage() == enabled) {
                        settings.setAutoGameLanguage(previous);
                    }
                });
    }

    void saveDownloadConcurrencyAsync(int downloadConcurrency) {
        saves.save(UiText.tr("operation.saveDownloadConcurrency"),
                () -> services.downloads().setDownloadConcurrency(downloadConcurrency));
    }

    void saveDownloadSourceAsync(DownloadSourceMode mode, String customApi) {
        String normalizedApi = customApi == null ? "" : customApi.trim();
        saves.save(UiText.tr("operation.saveDownloadSource"),
                () -> services.downloads().setDownloadSource(mode, normalizedApi),
                saves::runDownloadSourceSaved);
    }

    void saveArchiveExtractionLimitsAsync(int maxEntries, long maxEntryMiB,
                                          long maxTotalMiB) {
        saves.save(UiText.tr("operation.saveArchiveExtractionLimits"),
                () -> services.downloads().setArchiveExtractionLimits(
                        maxEntries, maxEntryMiB, maxTotalMiB));
    }

    void saveThemeAsync(String themeId) {
        Objects.requireNonNull(themeId, "themeId");
        saves.save(UiText.tr("operation.saveTheme"),
                () -> services.settings().selectTheme(themeId));
    }

    AsyncTaskHandle<LanguageSnapshot> switchLanguageAsync(
            LanguageSelectionMode mode, String locale,
            Consumer<LanguageSnapshot> onLoaded, Consumer<String> onError) {
        String operation = UiText.tr("operation.saveLanguage");
        return services.runSettings(operation,
                () -> services.settings().setLanguage(mode, locale),
                snapshot -> {
                    saves.notifySaveSucceeded(operation);
                    if (onLoaded != null) {
                        onLoaded.accept(snapshot);
                    }
                },
                message -> {
                    saves.notifySaveFailed(operation, message);
                    if (onError != null) {
                        onError.accept(message);
                    }
                });
    }

    AsyncTaskHandle<LanguageSnapshot> switchLanguageFallbackAsync(
            LanguageFallbackMode mode, String locale,
            Consumer<LanguageSnapshot> onLoaded, Consumer<String> onError) {
        String operation = UiText.tr("operation.saveLanguageFallback");
        return services.runSettings(operation,
                () -> services.settings().setLanguageFallback(mode, locale),
                snapshot -> {
                    saves.notifySaveSucceeded(operation);
                    if (onLoaded != null) {
                        onLoaded.accept(snapshot);
                    }
                },
                message -> {
                    saves.notifySaveFailed(operation, message);
                    if (onError != null) {
                        onError.accept(message);
                    }
                });
    }
}
