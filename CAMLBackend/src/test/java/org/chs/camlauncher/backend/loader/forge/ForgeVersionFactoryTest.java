package org.chs.camlauncher.backend.loader.forge;

import org.junit.jupiter.api.Test;

import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class ForgeVersionFactoryTest {
    private static final String DEFAULT_INSTALLER =
            "https://maven.minecraftforge.net/net/minecraftforge/forge/"
                    + "1.20.1-47.4.27/forge-1.20.1-47.4.27-installer.jar";

    @Test
    void normalizesShortAndFullVersionsToEquivalentObjects() {
        var factory = new ForgeVersionFactory();
        ForgeVersion shortVersion = factory.create("1.20.1", "47.4.27");
        ForgeVersion fullVersion = factory.create("1.20.1", "1.20.1-47.4.27");

        assertEquals("1.20.1", shortVersion.gameVersion());
        assertEquals("47.4.27", shortVersion.version());
        assertEquals("47.4.27", fullVersion.version());
        assertEquals("1.20.1-forge-47.4.27", shortVersion.versionId());
        assertEquals("1.20.1-forge-47.4.27", fullVersion.versionId());
        assertEquals(DEFAULT_INSTALLER, shortVersion.installerUri().toString());
        assertEquals(DEFAULT_INSTALLER, fullVersion.installerUri().toString());
        assertEquals(shortVersion, fullVersion);
        assertEquals(shortVersion.hashCode(), fullVersion.hashCode());

        ForgeVersion direct = new ForgeVersion("1.20.1", "1.20.1-47.4.27",
                URI.create(DEFAULT_INSTALLER));
        assertEquals(shortVersion, direct);
        assertEquals("47.4.27", direct.version());
    }

    @Test
    void onlyStripsExactGameVersionPrefix() {
        var factory = new ForgeVersionFactory();

        assertEquals("1.20.1-47.4.27", factory.create("1.20", "1.20.1-47.4.27").version());
        assertEquals("47.4.27", factory.create("1.20.1", "1.20.1-47.4.27").version());
        assertEquals("1.21-47.4.27", factory.create("1.20.1", "1.21-47.4.27").version());
        assertEquals("forge-47.4.27", factory.create("1.20.1", "forge-47.4.27").version());
        assertNotEquals(factory.create("1.20.1", "47.4.27"),
                factory.create("1.20.1", "1.21-47.4.27"));
    }

    @Test
    void keepsConfiguredMavenBase() {
        var factory = new ForgeVersionFactory("http://127.0.0.1:8080/forge");
        ForgeVersion version = factory.create("1.20.1", "1.20.1-47.4.27");

        assertEquals("http://127.0.0.1:8080/forge/1.20.1-47.4.27/"
                        + "forge-1.20.1-47.4.27-installer.jar",
                version.installerUri().toString());
        assertEquals("47.4.27", version.version());
    }

    @Test
    void buildsLegacyMavenCoordinatesWithSuffixedGameVersion() {
        var factory = new ForgeVersionFactory();
        ForgeVersion version = factory.create("1.7.10", "1.7.10-10.13.4.1614-1.7.10");

        assertEquals("10.13.4.1614-1.7.10", version.version());
        assertEquals("1.7.10-forge-10.13.4.1614-1.7.10", version.versionId());
        assertEquals("https://maven.minecraftforge.net/net/minecraftforge/forge/"
                        + "1.7.10-10.13.4.1614-1.7.10/"
                        + "forge-1.7.10-10.13.4.1614-1.7.10-installer.jar",
                version.installerUri().toString());
    }

    @Test
    void buildsClassicForge164And189MavenCoordinates() {
        var factory = new ForgeVersionFactory();

        ForgeVersion forge164 = factory.create("1.6.4", "9.11.1.965");
        assertEquals("9.11.1.965", forge164.version());
        assertEquals("https://maven.minecraftforge.net/net/minecraftforge/forge/"
                        + "1.6.4-9.11.1.965/forge-1.6.4-9.11.1.965-installer.jar",
                forge164.installerUri().toString());

        ForgeVersion forge189 = factory.create("1.8.9", "1.8.9-11.15.1.2318-1.8.9");
        assertEquals("11.15.1.2318-1.8.9", forge189.version());
        assertEquals("https://maven.minecraftforge.net/net/minecraftforge/forge/"
                        + "1.8.9-11.15.1.2318-1.8.9/"
                        + "forge-1.8.9-11.15.1.2318-1.8.9-installer.jar",
                forge189.installerUri().toString());
    }
}
