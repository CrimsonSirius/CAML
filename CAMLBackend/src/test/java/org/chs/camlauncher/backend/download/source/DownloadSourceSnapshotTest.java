package org.chs.camlauncher.backend.download.source;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DownloadSourceSnapshotTest {
    private static final URI MANIFEST = URI.create(
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
    private static final String BMCLAPI_MANIFEST =
            "https://bmclapi2.bangbang93.com/mc/game/version_manifest_v2.json";

    @Test
    void officialModeUsesOfficialFirstWithMirrorFallback() {
        DownloadSourceSnapshot snapshot = DownloadSourceSnapshot.create(
                DownloadSourceMode.OFFICIAL, "  ");

        assertEquals(DownloadSourceMode.OFFICIAL, snapshot.mode());
        assertEquals("", snapshot.customApi());
        assertEquals(MirrorDownloadSource.BMCLAPI_ROOT, snapshot.mirrorRoot());
        assertNull(snapshot.mirrorApiRoot());
        assertEquals(
                List.of(MANIFEST.toString(), BMCLAPI_MANIFEST),
                snapshot.candidates(MANIFEST).stream().map(URI::toString).toList()
        );
        assertEquals(
                snapshot.candidates(MANIFEST),
                snapshot.candidates(MANIFEST.toString())
        );
    }

    @Test
    void mirrorModeUsesMirrorFirstAndExposesMirrorApiRoot() {
        DownloadSourceSnapshot snapshot = DownloadSourceSnapshot.create(
                DownloadSourceMode.MIRROR, null);

        assertEquals(DownloadSourceMode.MIRROR, snapshot.mode());
        assertEquals("", snapshot.customApi());
        assertEquals(MirrorDownloadSource.BMCLAPI_ROOT, snapshot.mirrorApiRoot());
        assertEquals(
                List.of(BMCLAPI_MANIFEST, MANIFEST.toString()),
                snapshot.candidates(MANIFEST).stream().map(URI::toString).toList()
        );
        assertEquals(
                snapshot.candidates(MANIFEST),
                snapshot.candidates(MANIFEST.toString())
        );
    }

    @Test
    void customModeNormalizesWhitespaceAndTrailingSlash() {
        DownloadSourceSnapshot snapshot = DownloadSourceSnapshot.create(
                DownloadSourceMode.CUSTOM, "  https://mirror.example/root/  ");

        assertEquals(DownloadSourceMode.CUSTOM, snapshot.mode());
        assertEquals("https://mirror.example/root/", snapshot.customApi());
        assertEquals("https://mirror.example/root", snapshot.mirrorRoot());
        assertEquals("https://mirror.example/root", snapshot.mirrorApiRoot());
        assertEquals(
                List.of(
                        "https://mirror.example/root/mc/game/version_manifest_v2.json",
                        MANIFEST.toString()
                ),
                snapshot.candidates(MANIFEST).stream().map(URI::toString).toList()
        );
        assertEquals(
                snapshot.candidates(MANIFEST),
                snapshot.candidates(MANIFEST.toString())
        );
    }

    @Test
    void invalidCustomModeKeepsModeButFallsBackToOfficialPreference() {
        DownloadSourceSnapshot snapshot = DownloadSourceSnapshot.create(
                DownloadSourceMode.CUSTOM, "  not a url  ");

        assertEquals(DownloadSourceMode.CUSTOM, snapshot.mode());
        assertEquals("not a url", snapshot.customApi());
        assertEquals(MirrorDownloadSource.BMCLAPI_ROOT, snapshot.mirrorRoot());
        assertNull(snapshot.mirrorApiRoot());
        assertEquals(
                List.of(MANIFEST.toString(), BMCLAPI_MANIFEST),
                snapshot.candidates(MANIFEST).stream().map(URI::toString).toList()
        );
    }

    @Test
    void customTrailingSlashProducesSameMirrorRootAndCandidates() {
        DownloadSourceSnapshot withoutSlash = DownloadSourceSnapshot.create(
                DownloadSourceMode.CUSTOM, "https://mirror.example");
        DownloadSourceSnapshot withSlash = DownloadSourceSnapshot.create(
                DownloadSourceMode.CUSTOM, "https://mirror.example/");

        assertEquals(withoutSlash.mirrorRoot(), withSlash.mirrorRoot());
        assertEquals(withoutSlash.mirrorApiRoot(), withSlash.mirrorApiRoot());
        assertEquals(withoutSlash.candidates(MANIFEST), withSlash.candidates(MANIFEST));
        assertEquals("https://mirror.example/", withSlash.customApi());
    }

    @Test
    void nullModeDefaultsToOfficial() {
        DownloadSourceSnapshot snapshot = DownloadSourceSnapshot.create(null, null);

        assertEquals(DownloadSourceMode.OFFICIAL, snapshot.mode());
        assertEquals("", snapshot.customApi());
        assertEquals(
                List.of(MANIFEST.toString(), BMCLAPI_MANIFEST),
                snapshot.candidates(MANIFEST).stream().map(URI::toString).toList()
        );
    }

    @Test
    void ofCopiesSourcesAndIgnoresOriginalListChanges() {
        DownloadSource first = fixedSource("first", URI.create("https://one.example/file"));
        DownloadSource second = fixedSource("second", URI.create("https://two.example/file"));
        List<DownloadSource> provided = new ArrayList<>(List.of(first, second));

        DownloadSourceSnapshot snapshot = DownloadSourceSnapshot.of(
                DownloadSourceMode.CUSTOM, "  https://custom.example/  ", provided);
        provided.clear();

        assertEquals(2, snapshot.sources().size());
        assertEquals(List.of("first", "second"),
                snapshot.sources().stream().map(DownloadSource::name).toList());
        assertEquals("https://custom.example", snapshot.mirrorRoot());
        assertEquals(
                List.of(
                        "https://one.example/file",
                        "https://two.example/file",
                        MANIFEST.toString()
                ),
                snapshot.candidates(MANIFEST).stream().map(URI::toString).toList()
        );
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.sources().add(OfficialDownloadSource.INSTANCE));
    }

    private static DownloadSource fixedSource(String name, URI candidate) {
        return new DownloadSource() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public List<URI> candidates(URI original) {
                return List.of(candidate);
            }
        };
    }
}
