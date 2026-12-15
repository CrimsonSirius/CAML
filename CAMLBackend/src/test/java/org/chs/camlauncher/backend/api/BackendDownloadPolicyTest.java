package org.chs.camlauncher.backend.api;

import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BackendDownloadPolicyTest {
    @TempDir
    Path root;

    @Test
    void publishesOnePolicyWithoutLosingSiblingFields() throws Exception {
        Path dataDirectory = root.resolve("data");
        try (CAMLBackend backend = new CAMLBackend(
                new BackendConfig(dataDirectory, root.resolve("game")))) {
            backend.start();
            BackendDownloads downloads = backend.downloads();
            assertEquals(DownloadSourceMode.OFFICIAL, downloads.downloadSourceMode());

            downloads.setDownloadConcurrency(3);
            downloads.setArchiveExtractionLimits(12, 4, 8);
            downloads.setDownloadSource(DownloadSourceMode.OFFICIAL, "");

            assertEquals(3, downloads.downloadConcurrency());
            assertEquals(12, downloads.archiveMaxEntries());
            assertEquals(4, downloads.archiveMaxEntryMiB());
            assertEquals(8, downloads.archiveMaxTotalMiB());
            assertEquals(DownloadSourceMode.OFFICIAL, downloads.downloadSourceMode());
        }
        SettingsService settings = new SettingsService(dataDirectory);
        assertEquals(3, settings.downloadConcurrency());
        assertEquals(12, settings.archiveMaxEntries());
        assertEquals(DownloadSourceMode.OFFICIAL, settings.downloadSourceMode());
    }
}
