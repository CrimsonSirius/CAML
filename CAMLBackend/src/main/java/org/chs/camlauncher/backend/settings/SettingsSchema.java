package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.download.DownloadConcurrency;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.io.ArchiveExtractionGuard;

/**
 * settings.properties 的键名与默认值。
 */
final class SettingsSchema {
    static final int DEFAULT_MAX_MEMORY_MB = 4096;
    static final int MIN_MAX_MEMORY_MB = 512;
    static final String DEFAULT_JVM_ARGUMENTS = "";
    static final VersionIsolationMode DEFAULT_VERSION_ISOLATION = VersionIsolationMode.FULL;
    static final int MIN_DOWNLOAD_CONCURRENCY = DownloadConcurrency.MIN;
    static final int MAX_DOWNLOAD_CONCURRENCY = DownloadConcurrency.MAX;
    static final int DEFAULT_DOWNLOAD_CONCURRENCY = DownloadConcurrency.DEFAULT;
    static final DownloadSourceMode DEFAULT_DOWNLOAD_SOURCE = DownloadSourceMode.OFFICIAL;
    static final UpdateCheckMode DEFAULT_UPDATE_CHECK_MODE = UpdateCheckMode.AUTO;
    static final int DEFAULT_ARCHIVE_MAX_ENTRIES = ArchiveExtractionGuard.DEFAULT_MAX_ENTRIES;
    static final long DEFAULT_ARCHIVE_MAX_ENTRY_MIB =
            ArchiveExtractionGuard.DEFAULT_MAX_ENTRY_BYTES / (1024L * 1024L);
    static final long DEFAULT_ARCHIVE_MAX_TOTAL_MIB =
            ArchiveExtractionGuard.DEFAULT_MAX_TOTAL_BYTES / (1024L * 1024L);
    static final int MIN_ARCHIVE_MAX_ENTRIES = 1;
    static final int MAX_ARCHIVE_MAX_ENTRIES = 1_000_000;
    static final long MIN_ARCHIVE_SIZE_MIB = 1;
    static final long MAX_ARCHIVE_SIZE_MIB = 1_048_576;

    static final String MAX_MEMORY_KEY = "maxMemoryMb";
    static final String JVM_ARGUMENTS_KEY = "jvmArguments";
    static final String GAME_DIRECTORY_KEY = "gameDirectory";
    static final String GAME_LOCATIONS_KEY = "gameLocations";
    static final String VERSION_ISOLATION_KEY = "versionIsolation";
    static final String DOWNLOAD_CONCURRENCY_KEY = "downloadConcurrency";
    static final String DOWNLOAD_SOURCE_KEY = "downloadSource";
    static final String CUSTOM_DOWNLOAD_API_KEY = "customDownloadApi";
    static final String ARCHIVE_MAX_ENTRIES_KEY = "archiveMaxEntries";
    static final String ARCHIVE_MAX_ENTRY_MIB_KEY = "archiveMaxEntryMiB";
    static final String ARCHIVE_MAX_TOTAL_MIB_KEY = "archiveMaxTotalMiB";
    static final String LAST_LAUNCHED_INSTANCE_KEY = "lastInstanceId";
    static final String JAVA_SELECTION_MODE_KEY = "javaSelectionMode";
    static final String SELECTED_JAVA_PATH_KEY = "selectedJavaPath";
    static final String MANUAL_JAVA_PATHS_KEY = "manualJavaPaths";
    static final String DISABLED_JAVA_PATHS_KEY = "disabledJavaPaths";
    static final String LANGUAGE_MODE_KEY = "languageMode";
    static final String LANGUAGE_KEY = "language";
    static final String LANGUAGE_FALLBACK_MODE_KEY = "languageFallbackMode";
    static final String LANGUAGE_FALLBACK_LOCALE_KEY = "languageFallbackLocale";
    static final String AUTO_GAME_LANGUAGE_KEY = "autoGameLanguage";
    static final String UPDATE_CHECK_MODE_KEY = "updateCheckMode";
    static final String WINDOW_X_KEY = "windowX";
    static final String WINDOW_Y_KEY = "windowY";
    static final String WINDOW_WIDTH_KEY = "windowWidth";
    static final String WINDOW_HEIGHT_KEY = "windowHeight";
    static final String WINDOW_MAXIMIZED_KEY = "windowMaximized";
    static final String DISABLED_MODS_KEY = "disabledMods";
    static final String MOD_STATE_SNAPSHOT_KEY = "modStateSnapshot";
    static final String MOD_STATE_MIGRATION_HISTORY_KEY =
            "modStateMigrationHistory";
    static final String DEFAULT_ACCOUNT_KEY = "defaultAccountId";
    static final String INSTANCE_ACCOUNTS_KEY = "instanceAccounts";
    static final String CLIENT_TOKEN_KEY = "clientToken";
    static final String AUTHLIB_INJECTOR_KEY = "authlibInjectorPath";

    private SettingsSchema() {
    }
}
