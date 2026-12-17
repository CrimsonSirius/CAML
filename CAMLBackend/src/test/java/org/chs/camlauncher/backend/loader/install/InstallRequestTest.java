package org.chs.camlauncher.backend.loader.install;

import org.chs.camlauncher.backend.error.BackendRuntimeException;
import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersion;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstallRequestTest {
    private static final URI URL = URI.create("https://example.invalid/a.jar");

    private static InstallRequest request(LoaderSpec spec) {
        return new InstallRequest("1.20.1", InstanceId.of("test"), Path.of("game"), spec);
    }

    @Test
    void validatesShapeAndJavaAdvice() {
        var vanilla = new LoaderSpec.Vanilla();
        var fabric = new LoaderSpec.Fabric("0.16", Optional.empty());
        var quilt = new LoaderSpec.Quilt("0.25", Optional.empty());
        var forge = new LoaderSpec.Forge(new ForgeVersion("1.20.1", "47", URL),
                Optional.empty());
        var neoForge = new LoaderSpec.NeoForge(new NeoForgeVersion("1.21", "21.0", URL));
        var optiFine = new LoaderSpec.OptiFine(
                new OptiFineVersion("1.20.1", "HD_U", "I6", "a.jar", null, URL));
        var forgeOptiFine = new LoaderSpec.Forge(
                new ForgeVersion("1.20.1", "47.4.26", URL), Optional.of(optiFine.version()));

        assertEquals(InstallJavaAdvice.NONE, vanilla.javaAdvice());
        assertEquals(InstallJavaAdvice.NONE, fabric.javaAdvice());
        assertEquals(InstallJavaAdvice.NONE, quilt.javaAdvice());
        assertEquals(InstallJavaAdvice.FORGE, forge.javaAdvice());
        assertEquals(InstallJavaAdvice.FORGE, neoForge.javaAdvice());
        assertEquals(InstallJavaAdvice.GAME, optiFine.javaAdvice());
        assertEquals(InstallJavaAdvice.FORGE, forgeOptiFine.javaAdvice());

        assertFalse(vanilla.needsJavaAdvice());
        assertFalse(fabric.needsJavaAdvice());
        assertFalse(quilt.needsJavaAdvice());
        assertTrue(forge.needsJavaAdvice());
        assertTrue(neoForge.needsJavaAdvice());
        assertTrue(optiFine.needsJavaAdvice());
        assertFalse(optiFine.usesForgeJavaAdvice());
        assertTrue(forge.usesForgeJavaAdvice());
        assertTrue(neoForge.usesForgeJavaAdvice());
        assertTrue(forgeOptiFine.needsJavaAdvice());
        assertTrue(forgeOptiFine.usesForgeJavaAdvice());
        assertFalse(fabric.usesForgeJavaAdvice());
        assertThrows(IllegalArgumentException.class, () -> new LoaderSpec.Fabric(" ", Optional.empty()));
        assertThrows(NullPointerException.class, () -> new LoaderSpec.Quilt("1", null));
        assertThrows(NullPointerException.class, () -> request(null));
        assertThrows(IllegalArgumentException.class, () -> InstanceId.of("bad/name"));
    }

    @Test
    void checksIdentityBeforeIo() {
        var same = InstanceId.of("1.20.1");
        var dir = Path.of("game");
        assertDoesNotThrow(() -> new InstallRequest("1.20.1", same, dir, new LoaderSpec.Vanilla()));
        var conflict = assertThrows(BackendRuntimeException.class, () ->
                new InstallRequest("1.20.1", same, dir, new LoaderSpec.Fabric("1", Optional.empty())));
        assertEquals("download.setup.nameSameAsLoader", conflict.error().code());
        assertThrows(IllegalArgumentException.class, () -> request(
                new LoaderSpec.NeoForge(new NeoForgeVersion("1.21", "21", URL))));
        assertThrows(IllegalArgumentException.class, () -> request(
                new LoaderSpec.Forge(new ForgeVersion("1.19", "45", URL), Optional.empty())));
    }

    @Test
    void acceptsStandaloneOptiFineAndChecksGameVersion() {
        var optiFine = new OptiFineVersion("1.20.1", "HD_U", "I6", "a.jar", null, URL);
        var spec = new LoaderSpec.OptiFine(optiFine);
        var ok = new InstallRequest("1.20.1", InstanceId.of("my-optifine"), Path.of("game"), spec);
        assertEquals("1.20.1", ok.gameVersion());
        assertThrows(BackendRuntimeException.class, () -> new InstallRequest(
                "1.20.1", InstanceId.of("1.20.1"), Path.of("game"), spec));
        assertThrows(IllegalArgumentException.class, () -> new InstallRequest(
                "1.20.2", InstanceId.of("my-optifine"), Path.of("game"), spec));
        assertThrows(NullPointerException.class, () -> new LoaderSpec.OptiFine(null));
    }

    @Test
    void reusesOptiFineRule() {
        var opti = new OptiFineVersion("1.20.1", "HD_U", "I6", "a.jar", null, URL);
        var ok = new ForgeVersion("1.20.1", "47.4.26", URL);
        var bad = new ForgeVersion("1.20.1", "47.4.27", URL);
        assertTrue(request(new LoaderSpec.Forge(ok, Optional.of(opti))).loader().needsJavaAdvice());
        var error = assertThrows(BackendRuntimeException.class, () ->
                request(new LoaderSpec.Forge(bad, Optional.of(opti))));
        assertEquals("download.setup.optifineForgeConflict", error.error().code());
        var wrong = new OptiFineVersion("1.20.2", "HD_U", "I6", "a.jar", null, URL);
        assertThrows(IllegalArgumentException.class, () ->
                request(new LoaderSpec.Forge(ok, Optional.of(wrong))));
    }
}
