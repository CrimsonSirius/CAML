package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.download.source.DownloadSourceMode;

import java.io.IOException;
import java.util.Objects;

/**
 * 下载并发、下载源和压缩包解压限制。
 */
final class DownloadSettingsRepository {
    private final SettingsStore store;

    DownloadSettingsRepository(SettingsStore store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    int downloadConcurrency() throws IOException {
        String raw = store.load().getProperty(SettingsSchema.DOWNLOAD_CONCURRENCY_KEY);
        if (raw == null) {
            return SettingsSchema.DEFAULT_DOWNLOAD_CONCURRENCY;
        }
        try {
            int value = Integer.parseInt(raw.trim());
            return value >= SettingsSchema.MIN_DOWNLOAD_CONCURRENCY
                    && value <= SettingsSchema.MAX_DOWNLOAD_CONCURRENCY
                    ? value : SettingsSchema.DEFAULT_DOWNLOAD_CONCURRENCY;
        } catch (NumberFormatException ignored) {
            return SettingsSchema.DEFAULT_DOWNLOAD_CONCURRENCY;
        }
    }

    void setDownloadConcurrency(int value) throws IOException {
        if (value < SettingsSchema.MIN_DOWNLOAD_CONCURRENCY
                || value > SettingsSchema.MAX_DOWNLOAD_CONCURRENCY) {
            throw new IllegalArgumentException(
                    "下载并发数必须在 " + SettingsSchema.MIN_DOWNLOAD_CONCURRENCY + " 到 "
                            + SettingsSchema.MAX_DOWNLOAD_CONCURRENCY + " 之间");
        }
        store.update(properties -> properties.setProperty(
                SettingsSchema.DOWNLOAD_CONCURRENCY_KEY, Integer.toString(value)));
    }

    int archiveMaxEntries() throws IOException {
        return SettingsCodec.parseArchiveEntries(
                store.load().getProperty(SettingsSchema.ARCHIVE_MAX_ENTRIES_KEY));
    }

    long archiveMaxEntryMiB() throws IOException {
        return SettingsCodec.parseArchiveSize(
                store.load().getProperty(SettingsSchema.ARCHIVE_MAX_ENTRY_MIB_KEY),
                SettingsSchema.DEFAULT_ARCHIVE_MAX_ENTRY_MIB);
    }

    long archiveMaxTotalMiB() throws IOException {
        return SettingsCodec.parseArchiveSize(
                store.load().getProperty(SettingsSchema.ARCHIVE_MAX_TOTAL_MIB_KEY),
                SettingsSchema.DEFAULT_ARCHIVE_MAX_TOTAL_MIB);
    }

    void setArchiveExtractionLimits(int maxEntries, long maxEntryMiB, long maxTotalMiB)
            throws IOException {
        if (maxEntries < SettingsSchema.MIN_ARCHIVE_MAX_ENTRIES
                || maxEntries > SettingsSchema.MAX_ARCHIVE_MAX_ENTRIES) {
            throw new IllegalArgumentException("压缩包条目上限超出范围");
        }
        if (maxEntryMiB < SettingsSchema.MIN_ARCHIVE_SIZE_MIB
                || maxEntryMiB > SettingsSchema.MAX_ARCHIVE_SIZE_MIB
                || maxTotalMiB < SettingsSchema.MIN_ARCHIVE_SIZE_MIB
                || maxTotalMiB > SettingsSchema.MAX_ARCHIVE_SIZE_MIB
                || maxTotalMiB < maxEntryMiB) {
            throw new IllegalArgumentException("压缩包大小限制超出范围");
        }
        store.update(properties -> {
            properties.setProperty(
                    SettingsSchema.ARCHIVE_MAX_ENTRIES_KEY, Integer.toString(maxEntries));
            properties.setProperty(
                    SettingsSchema.ARCHIVE_MAX_ENTRY_MIB_KEY, Long.toString(maxEntryMiB));
            properties.setProperty(
                    SettingsSchema.ARCHIVE_MAX_TOTAL_MIB_KEY, Long.toString(maxTotalMiB));
        });
    }

    DownloadSourceMode downloadSourceMode() throws IOException {
        return DownloadSourceMode.fromStored(
                store.load().getProperty(SettingsSchema.DOWNLOAD_SOURCE_KEY));
    }

    String customDownloadApi() throws IOException {
        String value = store.load().getProperty(SettingsSchema.CUSTOM_DOWNLOAD_API_KEY);
        return value == null ? "" : value.trim();
    }

    void setDownloadSource(DownloadSourceMode mode, String customApi) throws IOException {
        Objects.requireNonNull(mode, "mode");
        store.update(properties -> {
            properties.setProperty(SettingsSchema.DOWNLOAD_SOURCE_KEY, mode.storedName());
            properties.setProperty(SettingsSchema.CUSTOM_DOWNLOAD_API_KEY,
                    customApi == null ? "" : customApi.trim());
        });
    }
}
