package org.chs.camlauncher.backend.download;

import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DownloadPolicyTest {
    @Test
    void normalizesValuesAndPreservesOtherFieldsOnUpdate() {
        DownloadPolicy defaults = DownloadPolicy.defaults();
        assertEquals(DownloadSourceMode.OFFICIAL, defaults.sourceMode());
        DownloadPolicy updated = defaults
                .withConcurrency(Integer.MAX_VALUE)
                .withArchiveLimits(12, 4, 8)
                .withSource(DownloadSourceMode.CUSTOM, "  https://example.invalid/api  ");

        assertEquals(DownloadConcurrency.MAX, updated.concurrency());
        assertEquals(12, updated.archiveMaxEntries());
        assertEquals(4, updated.archiveMaxEntryMiB());
        assertEquals(8, updated.archiveMaxTotalMiB());
        assertEquals(4L * 1024L * 1024L, updated.archiveMaxEntryBytes());
        assertEquals(8L * 1024L * 1024L, updated.archiveMaxTotalBytes());
        assertEquals(DownloadSourceMode.CUSTOM, updated.sourceMode());
        assertEquals("https://example.invalid/api", updated.customDownloadApi());
    }
}
