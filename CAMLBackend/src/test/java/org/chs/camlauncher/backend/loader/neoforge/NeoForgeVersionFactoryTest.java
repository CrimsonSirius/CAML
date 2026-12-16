package org.chs.camlauncher.backend.loader.neoforge;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NeoForgeVersionFactoryTest {
    private static final String LEGACY_BASE =
            "https://maven.neoforged.net/releases/net/neoforged/forge/";
    private static final String MODERN_BASE =
            "https://maven.neoforged.net/releases/net/neoforged/neoforge/";

    @Test
    void buildsLegacyCoordinatesAndNormalizesVersion() {
        var factory = new NeoForgeVersionFactory();
        for (String raw : new String[]{"47.1.106", "1.20.1-47.1.106", "1.20.1-forge-47.1.106"}) {
            var version = factory.create("1.20.1", raw);
            assertEquals("1.20.1", version.gameVersion());
            assertEquals("47.1.106", version.version());
            assertEquals("neoforge-47.1.106", version.versionId());
            assertEquals(LEGACY_BASE + "1.20.1-47.1.106/forge-1.20.1-47.1.106-installer.jar",
                    version.installerUri().toString());
        }

        var apiVersion = factory.create("1.20.1", "1.20.1-47.1.106", "1.20.1-forge-47.1.106");
        assertEquals("47.1.106", apiVersion.version());
        assertEquals(LEGACY_BASE + "1.20.1-47.1.106/forge-1.20.1-47.1.106-installer.jar",
                apiVersion.installerUri().toString());
    }

    @Test
    void buildsModernCoordinatesAndKeepsConfiguredMavenBase() {
        var version = new NeoForgeVersionFactory().create("1.21", "21.0.1");
        assertEquals("1.21", version.gameVersion());
        assertEquals("21.0.1", version.version());
        assertEquals("neoforge-21.0.1", version.versionId());
        assertEquals(MODERN_BASE + "21.0.1/neoforge-21.0.1-installer.jar",
                version.installerUri().toString());

        var configured = new NeoForgeVersionFactory("http://127.0.0.1:8080/custom");
        assertEquals("http://127.0.0.1:8080/custom/21.0.1/neoforge-21.0.1-installer.jar",
                configured.create("1.21", "21.0.1").installerUri().toString());
        assertEquals(LEGACY_BASE + "1.20.1-47.1.106/forge-1.20.1-47.1.106-installer.jar",
                configured.create("1.20.1", "47.1.106").installerUri().toString());
    }

    @Test
    void filtersMetadataVersionsByGameVersion() {
        assertTrue(NeoForgeVersionFactory.isLegacy("1.20.1"));
        assertFalse(NeoForgeVersionFactory.isLegacy("1.20.2"));

        assertTrue(NeoForgeVersionFactory.matchesMetadataVersion("1.20.1", "1.20.1-47.1.106"));
        assertTrue(NeoForgeVersionFactory.matchesMetadataVersion("1.20.1", "47.1.106"));
        assertFalse(NeoForgeVersionFactory.matchesMetadataVersion(
                "1.20.1", "1.20.1-47.1.106-installer"));

        assertTrue(NeoForgeVersionFactory.matchesMetadataVersion("1.20", "20.0.1"));
        assertTrue(NeoForgeVersionFactory.matchesMetadataVersion("1.20.2", "20.2.86"));
        assertFalse(NeoForgeVersionFactory.matchesMetadataVersion("1.20.2", "20.1.0"));
        assertTrue(NeoForgeVersionFactory.matchesMetadataVersion("1.21", "21.0.1"));
        assertFalse(NeoForgeVersionFactory.matchesMetadataVersion("1.21", "21.1.0"));
        assertTrue(NeoForgeVersionFactory.matchesMetadataVersion("1.21.1", "21.1.265"));
        assertFalse(NeoForgeVersionFactory.matchesMetadataVersion(
                "1.21.1", "21.1.265-installer"));
    }
}
