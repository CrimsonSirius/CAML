package org.chs.camlauncher.front.viewmodel.settings;

import org.chs.camlauncher.backend.api.BackendSettings;
import org.chs.camlauncher.backend.runtime.model.JavaCandidate;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class SettingsViewModelTest {
    @Test
    void normalizesDownloadConcurrency() {
        assertEquals(BackendSettings.MIN_DOWNLOAD_CONCURRENCY,
                SettingsViewModel.normalizeDownloadConcurrency(-10));
        assertEquals(BackendSettings.MAX_DOWNLOAD_CONCURRENCY,
                SettingsViewModel.normalizeDownloadConcurrency(10_000));
        assertEquals(8, SettingsViewModel.normalizeDownloadConcurrency(8));
    }

    @Test
    void validatesArchiveLimits() {
        SettingsViewModel.ArchiveLimits limits = SettingsViewModel.parseArchiveLimits(
                "100", "8", "16");
        assertNotNull(limits);
        assertEquals(100, limits.maxEntries());
        assertEquals(8, limits.maxEntryMiB());
        assertEquals(16, limits.maxTotalMiB());

        assertNull(SettingsViewModel.parseArchiveLimits("100", "64", "32"));
        assertNull(SettingsViewModel.parseArchiveLimits("not-a-number", "8", "16"));
        assertNull(SettingsViewModel.parseArchiveLimits("0", "8", "16"));
    }

    @Test
    void filtersAndSortsJavaCandidates() {
        JavaCandidate unavailable = candidate("unavailable", false, false, 17);
        JavaCandidate java21 = candidate("java21", true, false, 21);
        JavaCandidate java17 = candidate("java17", true, false, 17);
        JavaCandidate disabled = candidate("disabled", true, true, 24);

        List<JavaCandidate> selectable = SettingsViewModel.selectableJavaCandidates(
                List.of(unavailable, java17, disabled, java21));

        assertEquals(List.of(java21, java17, unavailable), selectable);
    }

    @Test
    void prefersSavedJavaThenFallsBackToAvailableCandidate() {
        JavaCandidate first = candidate("first", true, false, 17);
        JavaCandidate saved = candidate("saved", true, false, 21);
        List<JavaCandidate> candidates = List.of(first, saved);

        assertEquals(saved, SettingsViewModel.preferredJavaCandidate(
                candidates, saved.executable()));
        assertEquals(first, SettingsViewModel.preferredJavaCandidate(
                candidates, Path.of("/missing/java")));
    }

    @Test
    void clearsDisabledJavaSelection() {
        LaunchSettings settings = new LaunchSettings(2048, Path.of("/games"), false,
                "1.21.4", JavaSelectionMode.MANUAL, Path.of("/java/bin/java"), false, "");

        SettingsViewModel.clearJavaSelectionIfDisabled(
                settings, Path.of("/java/bin/java"), true);

        assertEquals(JavaSelectionMode.AUTO, settings.javaSelectionMode());
        assertNull(settings.selectedJavaPath());
    }

    private static JavaCandidate candidate(String name, boolean available, boolean disabled,
                                           int majorVersion) {
        return new JavaCandidate(Path.of("/java", name), Integer.toString(majorVersion),
                majorVersion, "Vendor", "x86_64", 64, true, false, available, disabled);
    }
}
