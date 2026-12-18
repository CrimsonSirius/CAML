package org.chs.camlauncher.backend.download;

import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.io.ArchiveExtractionGuard;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DownloadTaskSnapshotTest {
    private static final long MIB = 1024L * 1024L;

    @Test
    void defaultsCombineDefaultPolicyWithOfficialSources() {
        DownloadTaskSnapshot snapshot = DownloadTaskSnapshot.defaults();

        assertEquals(DownloadPolicy.defaults(), snapshot.policy());
        assertEquals(0, snapshot.sourceRevision());
        assertEquals(DownloadSourceMode.OFFICIAL, snapshot.sources().mode());
        assertEquals("", snapshot.sources().customApi());
        assertEquals(DownloadConcurrency.DEFAULT, snapshot.concurrency());
    }

    @Test
    void exposesFieldsAndArchiveLimitBytes() {
        DownloadPolicy policy = new DownloadPolicy(
                4, 12, 3, 7, DownloadSourceMode.CUSTOM,
                "  https://example.invalid/api  ");
        DownloadSourceSnapshot sources = DownloadSourceSnapshot.create(
                policy.sourceMode(), policy.customDownloadApi());

        DownloadTaskSnapshot snapshot = DownloadTaskSnapshot.of(policy, sources, 9);

        assertSame(policy, snapshot.policy());
        assertSame(sources, snapshot.sources());
        assertEquals(9, snapshot.sourceRevision());
        assertEquals(4, snapshot.concurrency());
        assertEquals(3 * MIB, snapshot.policy().archiveMaxEntryBytes());
        assertEquals(7 * MIB, snapshot.policy().archiveMaxTotalBytes());
        assertEquals("https://example.invalid/api", snapshot.sources().customApi());
    }

    @Test
    void rejectsInvalidCombinations() {
        DownloadPolicy official = DownloadPolicy.defaults();
        DownloadSourceSnapshot officialSources = DownloadSourceSnapshot.create(
                DownloadSourceMode.OFFICIAL, "");
        DownloadSourceSnapshot mirrorSources = DownloadSourceSnapshot.create(
                DownloadSourceMode.MIRROR, "");
        DownloadPolicy customA = official.withSource(
                DownloadSourceMode.CUSTOM, "https://a.example");
        DownloadPolicy customB = official.withSource(
                DownloadSourceMode.CUSTOM, "https://b.example");
        DownloadSourceSnapshot customASources = DownloadSourceSnapshot.create(
                DownloadSourceMode.CUSTOM, "https://a.example");

        assertThrows(NullPointerException.class,
                () -> new DownloadTaskSnapshot(null, officialSources, 0));
        assertThrows(NullPointerException.class,
                () -> new DownloadTaskSnapshot(official, null, 0));
        assertThrows(IllegalArgumentException.class,
                () -> DownloadTaskSnapshot.of(official, officialSources, -1));
        assertThrows(IllegalArgumentException.class,
                () -> DownloadTaskSnapshot.of(official, mirrorSources, 0));
        assertThrows(IllegalArgumentException.class,
                () -> DownloadTaskSnapshot.of(customB, customASources, 0));

        DownloadPolicy normalizedCustom = official.withSource(
                DownloadSourceMode.CUSTOM, "  https://a.example  ");
        assertEquals(0, DownloadTaskSnapshot.of(
                normalizedCustom, customASources, 0).sourceRevision());
        assertEquals(customA.customDownloadApi(), normalizedCustom.customDownloadApi());
    }

    @Test
    void acceptsEquivalentNormalizedCustomApiAcrossTrailingSlash() {
        DownloadPolicy policy = DownloadPolicy.defaults().withSource(
                DownloadSourceMode.CUSTOM, "https://mirror.example/");
        DownloadSourceSnapshot sources = DownloadSourceSnapshot.create(
                DownloadSourceMode.CUSTOM, "https://mirror.example");

        DownloadTaskSnapshot snapshot = DownloadTaskSnapshot.of(policy, sources, 3);

        assertEquals(policy, snapshot.policy());
        assertSame(sources, snapshot.sources());
        assertEquals(3, snapshot.sourceRevision());
        assertThrows(IllegalArgumentException.class, () -> DownloadTaskSnapshot.of(
                policy,
                DownloadSourceSnapshot.create(
                        DownloadSourceMode.CUSTOM, "https://other.example"),
                0));
    }

    @Test
    void createsIndependentArchiveGuardsWithUnitConvertedLimits() throws Exception {
        DownloadPolicy policy = new DownloadPolicy(
                2, 10, 1, 2, DownloadSourceMode.OFFICIAL, "");
        DownloadTaskSnapshot snapshot = DownloadTaskSnapshot.of(
                policy,
                DownloadSourceSnapshot.create(policy.sourceMode(), policy.customDownloadApi()),
                0);

        ArchiveExtractionGuard first = snapshot.newArchiveGuard();
        ArchiveExtractionGuard second = snapshot.newArchiveGuard();
        assertNotSame(first, second);

        first.beginEntry();
        first.copy(new ByteArrayInputStream(new byte[(int) MIB]),
                OutputStream.nullOutputStream());
        first.beginEntry();
        first.copy(new ByteArrayInputStream(new byte[(int) MIB]),
                OutputStream.nullOutputStream());
        first.beginEntry();
        assertThrows(IOException.class, () -> first.copy(
                new ByteArrayInputStream(new byte[]{1}), OutputStream.nullOutputStream()));

        second.beginEntry();
        second.copy(new ByteArrayInputStream(new byte[(int) MIB]),
                OutputStream.nullOutputStream());

        ArchiveExtractionGuard entryLimit = DownloadTaskSnapshot.of(
                policy.withArchiveLimits(10, 1, 10),
                DownloadSourceSnapshot.create(policy.sourceMode(), policy.customDownloadApi()),
                0).newArchiveGuard();
        entryLimit.beginEntry();
        assertThrows(IOException.class, () -> entryLimit.copy(
                new ByteArrayInputStream(new byte[(int) MIB + 1]),
                OutputStream.nullOutputStream()));

        ArchiveExtractionGuard countLimit = DownloadTaskSnapshot.of(
                policy.withArchiveLimits(2, 10, 10),
                DownloadSourceSnapshot.create(policy.sourceMode(), policy.customDownloadApi()),
                0).newArchiveGuard();
        countLimit.beginEntry();
        countLimit.beginEntry();
        assertThrows(IOException.class, countLimit::beginEntry);
    }
}
