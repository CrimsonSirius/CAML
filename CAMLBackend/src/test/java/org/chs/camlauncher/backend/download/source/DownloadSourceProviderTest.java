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

    @Test
    void snapshotRetainsOldStateWhenProviderUpdatesOrReplacesSources() {
        DownloadSourceProvider provider = DownloadSourceProvider.defaults();
        DownloadSourceSnapshot initial = provider.snapshot();

        provider.update(DownloadSourceMode.CUSTOM, "https://mirror.example/root/");
        DownloadSourceSnapshot afterUpdate = provider.snapshot();

        assertEquals(DownloadSourceMode.OFFICIAL, initial.mode());
        assertEquals("", initial.customApi());
        assertEquals(
                List.of(MANIFEST.toString(), BMCLAPI_MANIFEST),
                initial.candidates(MANIFEST).stream().map(URI::toString).toList()
        );
        assertEquals(DownloadSourceMode.CUSTOM, afterUpdate.mode());
        assertEquals("https://mirror.example/root/", afterUpdate.customApi());
        assertEquals("https://mirror.example/root", afterUpdate.mirrorApiRoot());
        assertEquals(DownloadSourceMode.CUSTOM, provider.mode());
        assertEquals("https://mirror.example/root/", provider.customApi());
        assertEquals(
                List.of(
                        "https://mirror.example/root/mc/game/version_manifest_v2.json",
                        MANIFEST.toString()
                ),
                provider.candidates(MANIFEST).stream().map(URI::toString).toList()
        );

        DownloadSource local = fixedSource("local", URI.create("http://127.0.0.1:8080/candidate"));
        provider.replaceSources(List.of(local));

        assertEquals(
                List.of(
                        "https://mirror.example/root/mc/game/version_manifest_v2.json",
                        MANIFEST.toString()
                ),
                afterUpdate.candidates(MANIFEST).stream().map(URI::toString).toList()
        );
        DownloadSourceSnapshot afterReplace = provider.snapshot();
        assertEquals(DownloadSourceMode.CUSTOM, afterReplace.mode());
        assertEquals("https://mirror.example/root/", afterReplace.customApi());
        assertEquals("http://127.0.0.1:8080/candidate",
                provider.candidates(MANIFEST).getFirst().toString());
        assertEquals(afterReplace.candidates(MANIFEST), provider.candidates(MANIFEST));
        assertEquals(List.of(local), afterReplace.sources());
    }

    @Test
    void ofSourcesSupportsInjectedLocalSources() {
        DownloadSource local = fixedSource("local", URI.create("http://127.0.0.1:8080/candidate"));
        DownloadSourceProvider provider = DownloadSourceProvider.ofSources(List.of(local));

        assertEquals(DownloadSourceMode.OFFICIAL, provider.mode());
        assertEquals(List.of(local), provider.snapshot().sources());
        assertEquals("http://127.0.0.1:8080/candidate",
                provider.candidates(MANIFEST).getFirst().toString());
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
