package org.chs.camlauncher.backend.smoke;

import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.metadata.model.JavaVersion;
import org.chs.camlauncher.backend.metadata.model.VersionInfo;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RealClientSmokePlanTest {
    @Test
    void allExpandsToVanillaAndEverySupportedLoader() {
        assertEquals(List.of("vanilla", "fabric", "quilt", "forge", "neoforge", "optifine"),
                RealClientSmokeMain.parseLoaders("all"));
        assertEquals(List.of("vanilla", "fabric"),
                RealClientSmokeMain.parseLoaders("VANILLA, fabric, fabric"));
        assertEquals(List.of("forge-optifine"),
                RealClientSmokeMain.parseLoaders("forge-optifine"));
    }

    @Test
    void rejectsInvalidLoaderLists() {
        assertThrows(IllegalArgumentException.class,
                () -> RealClientSmokeMain.parseLoaders("all,fabric"));
        assertThrows(IllegalArgumentException.class,
                () -> RealClientSmokeMain.parseLoaders(" "));
        assertThrows(IllegalArgumentException.class,
                () -> RealClientSmokeMain.parseLoaders("unknown"));
    }

    @Test
    void loaderAvailabilityCoversSnapshotsAndOldVersions() {
        assertTrue(RealClientSmokeMain.supportsLoader("vanilla", "b1.7.3"));
        assertTrue(RealClientSmokeMain.supportsLoader("vanilla", "18w43b"));
        assertFalse(RealClientSmokeMain.supportsLoader("fabric", "1.13.2"));
        assertTrue(RealClientSmokeMain.supportsLoader("fabric", "18w43b"));
        assertFalse(RealClientSmokeMain.supportsLoader("quilt", "1.14.3"));
        assertTrue(RealClientSmokeMain.supportsLoader("quilt", "19w36a"));
        assertFalse(RealClientSmokeMain.supportsLoader("neoforge", "1.20"));
        assertTrue(RealClientSmokeMain.supportsLoader("neoforge", "1.20.1"));
        assertTrue(RealClientSmokeMain.supportsLoader("neoforge", "26.1-snapshot-1"));
        assertFalse(RealClientSmokeMain.supportsLoader("forge", "1.0"));
        assertTrue(RealClientSmokeMain.supportsLoader("forge", "1.1"));
        assertTrue(RealClientSmokeMain.supportsLoader("forge-optifine", "1.20.1"));
        assertFalse(RealClientSmokeMain.supportsLoader("forge-optifine", "18w43b"));
        assertTrue(RealClientSmokeMain.supportsLoader("optifine", "1.7.2"));
        assertFalse(RealClientSmokeMain.supportsLoader("optifine", "18w43b"));
    }

    @Test
    void instanceAndLogPartsStayFilesystemSafe() {
        assertEquals("1_14_Pre-Release_1",
                RealClientSmokeMain.safeVersionPart("1.14 Pre-Release 1"));
        assertEquals("26_4-snapshot-10",
                RealClientSmokeMain.safeVersionPart("26.4-snapshot-10"));
        assertEquals("b1_7_3", RealClientSmokeMain.safeVersionPart("b1.7.3"));
    }

    @Test
    void gameJavaFollowsManifestAndDefaultsToEight() {
        assertEquals(8, RealClientSmokeMain.gameJavaMajor(installedWithJava(8)));
        assertEquals(16, RealClientSmokeMain.gameJavaMajor(installedWithJava(16)));
        assertEquals(17, RealClientSmokeMain.gameJavaMajor(installedWithJava(17)));
        assertEquals(21, RealClientSmokeMain.gameJavaMajor(installedWithJava(21)));
        assertEquals(25, RealClientSmokeMain.gameJavaMajor(installedWithJava(25)));
        assertEquals(8, RealClientSmokeMain.gameJavaMajor(installedWithJava(null)));
    }

    @Test
    void recognizesLegacyAndModernForgeLoaderOutput() {
        assertTrue(RealClientSmokeMain.loaderStarted("forge",
                "[main/INFO]: Forge Mod Loader version 7.10.99.99 for Minecraft 1.7.10 loading"));
        assertTrue(RealClientSmokeMain.loaderStarted("forge",
                "ModLauncher running: args [--username, CAMLSmoke]"));
        assertFalse(RealClientSmokeMain.loaderStarted("forge", "Sound engine started"));
        assertTrue(RealClientSmokeMain.loaderStarted("neoforge",
                "ModLauncher running: args [--username, CAMLSmoke]"));
        assertFalse(RealClientSmokeMain.loaderStarted("neoforge",
                "Forge Mod Loader version 7.10.99.99 for Minecraft 1.7.10 loading"));
        assertTrue(RealClientSmokeMain.loaderStarted("forge-optifine",
                "Forge Mod Loader version 7.10.99.99 for Minecraft 1.7.10 loading"));
    }

    private static InstalledVersion installedWithJava(Integer major) {
        JavaVersion javaVersion = major == null ? null : new JavaVersion("test", major);
        VersionInfo manifest = new VersionInfo(
                "test", "release", null, null, null, null, null, null, null,
                javaVersion, null, null, null, null, null, null, null);
        Path game = Path.of("game");
        return new InstalledVersion("test", manifest, game, game.resolve("versions/test"),
                game.resolve("versions/test/test.json"), null, game.resolve("libraries"),
                game.resolve("assets"), null);
    }
}
