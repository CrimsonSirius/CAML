package org.chs.camlauncher.backend.modpack;

import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModpackInstallRequestMapperTest {
    private static InstallRequest map(Map<String, String> deps) throws BackendException {
        return ModpackInstallRequestMapper.map(deps, ".caml-modpack-stage-test", Path.of("game"), "a.zip");
    }

    @Test
    void mapsStagedIdentityAndProfiles() throws Exception {
        var v = map(Map.of("minecraft", "1.20.1"));
        assertEquals(".caml-modpack-stage-test", v.instanceId().value());
        assertInstanceOf(LoaderSpec.Vanilla.class, v.loader());
        var f = map(Map.of("minecraft", "1.20.1", "fabric-loader", "0.16"));
        assertTrue(assertInstanceOf(LoaderSpec.Fabric.class, f.loader()).api().isEmpty());
        var q = map(Map.of("minecraft", "1.20.1", "quilt-loader", "0.25"));
        assertTrue(assertInstanceOf(LoaderSpec.Quilt.class, q.loader()).api().isEmpty());
    }

    @Test
    void keepsMavenUrisAndAliases() throws Exception {
        for (String forge : new String[]{"47.2.0", "1.20.1-47.2.0"}) {
            var r = map(Map.of("minecraft", "1.20.1", "forge", forge));
            var f = assertInstanceOf(LoaderSpec.Forge.class, r.loader());
            assertEquals("https://maven.minecraftforge.net/net/minecraftforge/forge/"
                    + "1.20.1-47.2.0/forge-1.20.1-47.2.0-installer.jar", f.version().installerUri().toString());
        }
        for (String key : new String[]{"neoforge", "neo-forge"}) {
            var r = map(Map.of("minecraft", "1.21", key, "21.0.1"));
            var n = assertInstanceOf(LoaderSpec.NeoForge.class, r.loader());
            assertEquals("https://maven.neoforged.net/releases/net/neoforged/neoforge/"
                    + "21.0.1/neoforge-21.0.1-installer.jar", n.version().installerUri().toString());
        }
    }

    @Test
    void mapsLegacyNeoForge1201ToForgeCoordinates() throws Exception {
        for (String key : new String[]{"neoforge", "neo-forge"}) {
            for (String loader : new String[]{"47.1.106", "1.20.1-47.1.106"}) {
                var r = map(Map.of("minecraft", "1.20.1", key, loader));
                var n = assertInstanceOf(LoaderSpec.NeoForge.class, r.loader());
                assertEquals("47.1.106", n.version().version());
                assertEquals("neoforge-47.1.106", n.version().versionId());
                assertEquals("https://maven.neoforged.net/releases/net/neoforged/forge/"
                        + "1.20.1-47.1.106/forge-1.20.1-47.1.106-installer.jar",
                        n.version().installerUri().toString());
            }
        }
    }

    @Test
    void mapsForgeShortAndFullVersionsToEquivalentSpecs() throws Exception {
        var shortRequest = map(Map.of("minecraft", "1.20.1", "forge", "47.4.27"));
        var fullRequest = map(Map.of("minecraft", "1.20.1", "forge", "1.20.1-47.4.27"));

        var shortForge = assertInstanceOf(LoaderSpec.Forge.class, shortRequest.loader());
        var fullForge = assertInstanceOf(LoaderSpec.Forge.class, fullRequest.loader());
        assertEquals("47.4.27", shortForge.version().version());
        assertEquals("47.4.27", fullForge.version().version());
        assertEquals("1.20.1-forge-47.4.27", shortForge.version().versionId());
        assertEquals("1.20.1-forge-47.4.27", fullForge.version().versionId());
        assertEquals("https://maven.minecraftforge.net/net/minecraftforge/forge/"
                        + "1.20.1-47.4.27/forge-1.20.1-47.4.27-installer.jar",
                fullForge.version().installerUri().toString());
        assertEquals(shortForge.version(), fullForge.version());
        assertEquals(shortForge, fullForge);
        assertEquals(shortRequest, fullRequest);
    }

    @Test
    void rejectsAmbiguousOrMissingInputs() {
        assertEquals("modpack.error.missingMinecraft",
                assertThrows(BackendException.class, () -> map(Map.of())).error().code());
        assertEquals("modpack.error.unsupportedLoader", assertThrows(BackendException.class,
                () -> map(Map.of("minecraft", "1", "other", "2"))).error().code());
        for (var deps : java.util.List.of(Map.of("minecraft", "1", "forge", " "),
                Map.of("minecraft", "1", "forge", "2", "fabric-loader", "3"),
                Map.of("minecraft", "1", "neoforge", "2", "neo-forge", "2"))) {
            assertEquals("modpack.error.invalidArchive",
                    assertThrows(BackendException.class, () -> map(deps)).error().code());
        }
    }
}
