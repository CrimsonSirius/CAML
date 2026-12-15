package org.chs.camlauncher.backend.download;

import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.io.ArchiveExtractionGuard;

import java.util.Objects;

/**
 * 一次下载配置切换后的不可变策略快照。
 */
public record DownloadPolicy(
        int concurrency,
        int archiveMaxEntries,
        long archiveMaxEntryMiB,
        long archiveMaxTotalMiB,
        DownloadSourceMode sourceMode,
        String customDownloadApi
) {
    private static final long MIB = 1024L * 1024L;

    public DownloadPolicy {
        concurrency = DownloadConcurrency.clamp(concurrency);
        archiveMaxEntries = Math.max(1, archiveMaxEntries);
        archiveMaxEntryMiB = Math.max(1, archiveMaxEntryMiB);
        archiveMaxTotalMiB = Math.max(1, archiveMaxTotalMiB);
        sourceMode = Objects.requireNonNull(sourceMode, "sourceMode");
        customDownloadApi = customDownloadApi == null ? "" : customDownloadApi.trim();
    }

    public static DownloadPolicy defaults() {
        return new DownloadPolicy(
                DownloadConcurrency.DEFAULT,
                ArchiveExtractionGuard.DEFAULT_MAX_ENTRIES,
                ArchiveExtractionGuard.DEFAULT_MAX_ENTRY_BYTES / MIB,
                ArchiveExtractionGuard.DEFAULT_MAX_TOTAL_BYTES / MIB,
                DownloadSourceMode.OFFICIAL,
                ""
        );
    }

    public DownloadPolicy withConcurrency(int value) {
        return new DownloadPolicy(value, archiveMaxEntries, archiveMaxEntryMiB,
                archiveMaxTotalMiB, sourceMode, customDownloadApi);
    }

    public DownloadPolicy withArchiveLimits(int maxEntries, long maxEntryMiB, long maxTotalMiB) {
        return new DownloadPolicy(concurrency, maxEntries, maxEntryMiB, maxTotalMiB,
                sourceMode, customDownloadApi);
    }

    public DownloadPolicy withSource(DownloadSourceMode mode, String customApi) {
        return new DownloadPolicy(concurrency, archiveMaxEntries, archiveMaxEntryMiB,
                archiveMaxTotalMiB, mode, customApi);
    }

    public long archiveMaxEntryBytes() {
        return archiveMaxEntryMiB * MIB;
    }

    public long archiveMaxTotalBytes() {
        return archiveMaxTotalMiB * MIB;
    }
}
