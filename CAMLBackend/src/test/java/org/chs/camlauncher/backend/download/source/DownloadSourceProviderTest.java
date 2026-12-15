package org.chs.camlauncher.backend.download.source;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class DownloadSourceProviderTest {
    private static final URI MANIFEST = URI.create(
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
    private static final String BMCLAPI_MANIFEST =
            "https://bmclapi2.bangbang93.com/mc/game/version_manifest_v2.json";

    @Test
    void defaultsToOfficialFirstWithMirrorFallback() {
        DownloadSourceProvider provider = DownloadSourceProvider.defaults();

        assertEquals(DownloadSourceMode.OFFICIAL, provider.mode());
        assertEquals(
                List.of(MANIFEST.toString(), BMCLAPI_MANIFEST),
                provider.candidates(MANIFEST).stream().map(URI::toString).toList()
        );
        assertNull(provider.mirrorApiRoot());
    }

    @Test
    void mirrorModePrefersMirrorAndFallsBackToOfficial() {
        DownloadSourceProvider provider = new DownloadSourceProvider(DownloadSourceMode.MIRROR, "");

        assertEquals(
                List.of(BMCLAPI_MANIFEST, MANIFEST.toString()),
                provider.candidates(MANIFEST).stream().map(URI::toString).toList()
        );
        assertEquals(MirrorDownloadSource.BMCLAPI_ROOT, provider.mirrorApiRoot());
    }

    @Test
    void customModeUsesCustomRootAndFallsBackToOfficial() {
        DownloadSourceProvider provider = new DownloadSourceProvider(
                DownloadSourceMode.CUSTOM, "https://mirror.example/root/");

        assertEquals(
                List.of(
                        "https://mirror.example/root/mc/game/version_manifest_v2.json",
                        MANIFEST.toString()
                ),
                provider.candidates(MANIFEST).stream().map(URI::toString).toList()
        );
        assertEquals("https://mirror.example/root", provider.mirrorApiRoot());
    }

    @Test
    void invalidCustomModeFallsBackToOfficialPreference() {
        DownloadSourceProvider provider = new DownloadSourceProvider(
                DownloadSourceMode.CUSTOM, "not a url");

        assertEquals(DownloadSourceMode.CUSTOM, provider.mode());
        assertEquals(
                List.of(MANIFEST.toString(), BMCLAPI_MANIFEST),
                provider.candidates(MANIFEST).stream().map(URI::toString).toList()
        );
        assertNull(provider.mirrorApiRoot());
    }

    @Test
    void updateAtomicallySwitchesBetweenOfficialAndMirrorPreference() {
        DownloadSourceProvider provider = DownloadSourceProvider.defaults();

        provider.update(DownloadSourceMode.MIRROR, "");
        assertEquals(BMCLAPI_MANIFEST, provider.candidates(MANIFEST).getFirst().toString());

        provider.update(DownloadSourceMode.OFFICIAL, "");
        assertEquals(MANIFEST.toString(), provider.candidates(MANIFEST).getFirst().toString());
    }
}
