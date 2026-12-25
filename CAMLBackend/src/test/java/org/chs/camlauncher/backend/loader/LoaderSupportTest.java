package org.chs.camlauncher.backend.loader;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoaderSupportTest {
    @Test
    void fabricRequires114OrSnapshot18w43b() {
        assertFalse(supported(LoaderSupport.Kind.FABRIC_LOADER, "1.13.2"));
        assertTrue(supported(LoaderSupport.Kind.FABRIC_LOADER, "1.14"));
        assertTrue(supported(LoaderSupport.Kind.FABRIC_LOADER, "1.14 Pre-Release 1"));
        assertFalse(supported(LoaderSupport.Kind.FABRIC_LOADER, "18w43a"));
        assertTrue(supported(LoaderSupport.Kind.FABRIC_LOADER, "18w43b"));
        assertTrue(supported(LoaderSupport.Kind.FABRIC_LOADER, "26.4-snapshot-10"));
        assertFalse(supported(LoaderSupport.Kind.FABRIC_LOADER, "b1.7.3"));
    }

    @Test
    void fabricApiRequires114OrSnapshot18w49a() {
        assertFalse(supported(LoaderSupport.Kind.FABRIC_API, "1.13.2"));
        assertTrue(supported(LoaderSupport.Kind.FABRIC_API, "1.14"));
        assertTrue(supported(LoaderSupport.Kind.FABRIC_API, "1.14-pre1"));
        assertFalse(supported(LoaderSupport.Kind.FABRIC_API, "18w43b"));
        assertTrue(supported(LoaderSupport.Kind.FABRIC_API, "18w49a"));
        assertTrue(supported(LoaderSupport.Kind.FABRIC_API, "26.4-snapshot-10"));
    }

    @Test
    void quiltRequires1144OrSnapshot19w36a() {
        assertFalse(supported(LoaderSupport.Kind.QUILT_LOADER, "1.14.3"));
        assertTrue(supported(LoaderSupport.Kind.QUILT_LOADER, "1.14.4"));
        assertFalse(supported(LoaderSupport.Kind.QUILT_LOADER, "1.14.4-pre7"));
        assertTrue(supported(LoaderSupport.Kind.QUILT_LOADER, "1.15-pre1"));
        assertFalse(supported(LoaderSupport.Kind.QUILT_LOADER, "19w35a"));
        assertTrue(supported(LoaderSupport.Kind.QUILT_LOADER, "19w36a"));
        assertTrue(supported(LoaderSupport.Kind.QUILT_LOADER, "26.4-snapshot-10"));
    }

    @Test
    void quiltApiRequires1182OrSnapshot22w24a() {
        assertFalse(supported(LoaderSupport.Kind.QUILT_API, "1.18.1"));
        assertTrue(supported(LoaderSupport.Kind.QUILT_API, "1.18.2"));
        assertTrue(supported(LoaderSupport.Kind.QUILT_API, "1.19.1-pre1"));
        assertFalse(supported(LoaderSupport.Kind.QUILT_API, "22w18a"));
        assertTrue(supported(LoaderSupport.Kind.QUILT_API, "22w24a"));
    }

    @Test
    void forgeRequires152AndReleaseVersionsOnly() {
        assertFalse(supported(LoaderSupport.Kind.FORGE, "1.0"));
        assertFalse(supported(LoaderSupport.Kind.FORGE, "1.1"));
        assertFalse(supported(LoaderSupport.Kind.FORGE, "1.5.1"));
        assertTrue(supported(LoaderSupport.Kind.FORGE, "1.5.2"));
        assertTrue(supported(LoaderSupport.Kind.FORGE, "1.20.1"));
        assertFalse(supported(LoaderSupport.Kind.FORGE, "1.5.2-pre1"));
        assertFalse(supported(LoaderSupport.Kind.FORGE, "18w43b"));
        assertFalse(supported(LoaderSupport.Kind.FORGE, "26.4-snapshot-10"));
    }

    @Test
    void neoforgeRequires1201ButAllowsNewSnapshotLines() {
        assertFalse(supported(LoaderSupport.Kind.NEOFORGE, "1.20"));
        assertTrue(supported(LoaderSupport.Kind.NEOFORGE, "1.20.1"));
        assertTrue(supported(LoaderSupport.Kind.NEOFORGE, "1.20.2"));
        assertFalse(supported(LoaderSupport.Kind.NEOFORGE, "1.20.1-pre1"));
        assertFalse(supported(LoaderSupport.Kind.NEOFORGE, "23w13a"));
        assertTrue(supported(LoaderSupport.Kind.NEOFORGE, "26.1-snapshot-1"));
        assertTrue(supported(LoaderSupport.Kind.NEOFORGE, "26.1-pre-3"));
    }

    @Test
    void optifineRequires172AndReleaseVersionsOnly() {
        assertFalse(supported(LoaderSupport.Kind.OPTIFINE, "1.6.4"));
        assertTrue(supported(LoaderSupport.Kind.OPTIFINE, "1.7.2"));
        assertTrue(supported(LoaderSupport.Kind.OPTIFINE, "1.8"));
        assertTrue(supported(LoaderSupport.Kind.OPTIFINE, "1.20.1"));
        assertFalse(supported(LoaderSupport.Kind.OPTIFINE, "18w43b"));
        assertFalse(supported(LoaderSupport.Kind.OPTIFINE, "26.4-snapshot-10"));
    }

    @Test
    void oldVersionsAreUnsupportedByEveryLoader() {
        for (LoaderSupport.Kind kind : LoaderSupport.Kind.values()) {
            assertFalse(supported(kind, "a1.0.15"), kind.name());
            assertFalse(supported(kind, "b1.7.3"), kind.name());
            assertFalse(supported(kind, "c0.30_01c"), kind.name());
            assertFalse(supported(kind, "rd-132211"), kind.name());
        }
    }

    @Test
    void specialHistoricalAndUnrecognizedNumericVersionsAreUnsupported() {
        List<String> versions = List.of(
                "1.RV-Pre1",
                "3D Shareware v1.34",
                "20w14infinite",
                "22w13oneblockatatime",
                "23w13a_or_b",
                "24w14potato",
                "1.20.1garbage",
                "1garbage"
        );
        for (LoaderSupport.Kind kind : LoaderSupport.Kind.values()) {
            for (String version : versions) {
                assertFalse(supported(kind, version), kind.name() + " " + version);
            }
        }
    }

    private static boolean supported(LoaderSupport.Kind kind, String gameVersion) {
        return LoaderSupport.isSupported(kind, gameVersion);
    }
}
