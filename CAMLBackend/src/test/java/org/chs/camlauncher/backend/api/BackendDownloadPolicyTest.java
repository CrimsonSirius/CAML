package org.chs.camlauncher.backend.api;

import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadPolicy;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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

    @Test
    void persistenceFailureLeavesPublishedPolicyUnchanged() throws Exception {
        Path dataDirectory = root.resolve("data-write-failure");
        try (CAMLBackend backend = new CAMLBackend(
                new BackendConfig(dataDirectory, root.resolve("game-write-failure")))) {
            backend.start();
            BackendDownloads downloads = backend.downloads();
            downloads.setDownloadConcurrency(3);
            downloads.setArchiveExtractionLimits(12, 4, 8);
            downloads.setDownloadSource(DownloadSourceMode.CUSTOM, "http://127.0.0.1:9/a");
            DownloadTaskSnapshot before = downloads.captureTaskSnapshot();

            Path settingsFile = dataDirectory.resolve("settings.properties");
            Files.deleteIfExists(settingsFile);
            Files.createDirectory(settingsFile);

            assertThrows(IOException.class, () -> downloads.setDownloadConcurrency(5));
            assertEquals(before.policy(), downloads.captureTaskSnapshot().policy());
            assertThrows(IOException.class,
                    () -> downloads.setArchiveExtractionLimits(20, 6, 12));
            assertEquals(before.policy(), downloads.captureTaskSnapshot().policy());
            assertThrows(IOException.class,
                    () -> downloads.setDownloadSource(DownloadSourceMode.MIRROR, ""));
            assertEquals(before.policy(), downloads.captureTaskSnapshot().policy());
            assertEquals(before.sourceRevision(),
                    downloads.captureTaskSnapshot().sourceRevision());
        }
    }

    @Test
    void invalidValuesAreRejectedWithoutClampingPolicy() throws Exception {
        Path dataDirectory = root.resolve("data-invalid");
        try (CAMLBackend backend = new CAMLBackend(
                new BackendConfig(dataDirectory, root.resolve("game-invalid")))) {
            backend.start();
            BackendDownloads downloads = backend.downloads();
            downloads.setDownloadConcurrency(3);
            downloads.setArchiveExtractionLimits(12, 4, 8);
            DownloadPolicy before = downloads.captureTaskSnapshot().policy();

            assertThrows(IllegalArgumentException.class,
                    () -> downloads.setDownloadConcurrency(0));
            assertEquals(before, downloads.captureTaskSnapshot().policy());
            assertThrows(IllegalArgumentException.class,
                    () -> downloads.setArchiveExtractionLimits(0, 4, 8));
            assertEquals(before, downloads.captureTaskSnapshot().policy());
            assertThrows(IllegalArgumentException.class,
                    () -> downloads.setArchiveExtractionLimits(12, 8, 4));
            assertEquals(before, downloads.captureTaskSnapshot().policy());
        }
    }

    @Test
    void differentBackendsKeepIndependentPolicyStores() throws Exception {
        try (CAMLBackend first = new CAMLBackend(new BackendConfig(
                root.resolve("data-first"), root.resolve("game-first")));
             CAMLBackend second = new CAMLBackend(new BackendConfig(
                     root.resolve("data-second"), root.resolve("game-second")))) {
            first.start();
            second.start();

            first.downloads().setDownloadConcurrency(3);
            first.downloads().setDownloadSource(
                    DownloadSourceMode.CUSTOM, "http://127.0.0.1:9/first");
            second.downloads().setDownloadConcurrency(5);
            second.downloads().setDownloadSource(
                    DownloadSourceMode.CUSTOM, "http://127.0.0.1:9/second");

            assertEquals(3, first.downloads().captureTaskSnapshot().concurrency());
            assertEquals("http://127.0.0.1:9/first",
                    first.downloads().captureTaskSnapshot().policy().customDownloadApi());
            assertEquals(5, second.downloads().captureTaskSnapshot().concurrency());
            assertEquals("http://127.0.0.1:9/second",
                    second.downloads().captureTaskSnapshot().policy().customDownloadApi());
        }
    }

    @Test
    void concurrentBackendsKeepPolicyIsolationWhenOnePersistenceFails() throws Exception {
        Path failingData = root.resolve("data-concurrent-fail");
        Path healthyData = root.resolve("data-concurrent-ok");
        try (CAMLBackend failing = new CAMLBackend(new BackendConfig(
                failingData, root.resolve("game-concurrent-fail")));
             CAMLBackend healthy = new CAMLBackend(new BackendConfig(
                     healthyData, root.resolve("game-concurrent-ok")))) {
            failing.start();
            healthy.start();
            DownloadTaskSnapshot before = failing.downloads().captureTaskSnapshot();
            Path settingsFile = failingData.resolve("settings.properties");
            Files.deleteIfExists(settingsFile);
            Files.createDirectory(settingsFile);

            CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<Void> healthyUpdate = pool.submit(() -> {
                    start.await();
                    healthy.downloads().setDownloadConcurrency(3);
                    healthy.downloads().setDownloadSource(
                            DownloadSourceMode.CUSTOM, "http://127.0.0.1:9/healthy");
                    return null;
                });
                Future<Void> failingUpdate = pool.submit(() -> {
                    start.await();
                    assertThrows(IOException.class,
                            () -> failing.downloads().setDownloadConcurrency(5));
                    return null;
                });
                start.countDown();
                healthyUpdate.get(10, TimeUnit.SECONDS);
                failingUpdate.get(10, TimeUnit.SECONDS);
            } finally {
                pool.shutdownNow();
            }

            assertEquals(before.policy(), failing.downloads().captureTaskSnapshot().policy());
            assertEquals(before.sourceRevision(),
                    failing.downloads().captureTaskSnapshot().sourceRevision());
            assertEquals(3, healthy.downloads().captureTaskSnapshot().concurrency());
            assertEquals("http://127.0.0.1:9/healthy",
                    healthy.downloads().captureTaskSnapshot().policy().customDownloadApi());
            assertEquals(1, healthy.downloads().captureTaskSnapshot().sourceRevision());
        }
    }

    @Test
    void sourceRevisionAdvancesOnlyWhenEffectiveSourceChanges() throws Exception {
        Path dataDirectory = root.resolve("data-revision");
        try (CAMLBackend backend = new CAMLBackend(
                new BackendConfig(dataDirectory, root.resolve("game-revision")))) {
            backend.start();
            BackendDownloads downloads = backend.downloads();
            long initial = downloads.captureTaskSnapshot().sourceRevision();

            downloads.setDownloadConcurrency(3);
            downloads.setArchiveExtractionLimits(12, 4, 8);
            downloads.setDownloadSource(DownloadSourceMode.OFFICIAL, "");
            assertEquals(initial, downloads.captureTaskSnapshot().sourceRevision());

            downloads.setDownloadSource(DownloadSourceMode.CUSTOM, "http://127.0.0.1:9/root");
            long custom = downloads.captureTaskSnapshot().sourceRevision();
            assertEquals(initial + 1, custom);

            downloads.setDownloadSource(DownloadSourceMode.CUSTOM, "http://127.0.0.1:9/root/");
            assertEquals(custom, downloads.captureTaskSnapshot().sourceRevision());

            downloads.setDownloadSource(DownloadSourceMode.CUSTOM, "http://127.0.0.1:9/other");
            assertEquals(custom + 1, downloads.captureTaskSnapshot().sourceRevision());
        }
    }
}
