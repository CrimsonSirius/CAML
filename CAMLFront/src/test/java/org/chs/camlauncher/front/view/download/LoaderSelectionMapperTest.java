package org.chs.camlauncher.front.view.download;

import org.chs.camlauncher.backend.loader.fabric.FabricApiVersion;
import org.chs.camlauncher.backend.loader.fabric.FabricLoaderVersion;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersion;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltApiVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltLoaderVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltLoaderVersion;
import org.junit.jupiter.api.Test;

import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LoaderSelectionMapperTest {
    private static final URI URL = URI.create("https://example.invalid/test.jar");
    private final ForgeVersion forge = new ForgeVersion("1.20.1", "47.2.0", URL);
    private final OptiFineVersion opti = new OptiFineVersion("1.20.1", "HD_U", "I6", "a", null, URL);
    private final FabricLoaderVersion fabric = new FabricLoaderVersion("1", true);
    private final FabricApiVersion api = new FabricApiVersion("2", "A", "a", URL, "hash", 1, "");
    private final QuiltApiVersion qapi = new QuiltApiVersion("3", "B", "b", URL, "hash", 1, "");

    @Test
    void keepsComponentIdentity() {
        assertInstanceOf(LoaderSpec.Vanilla.class,
                LoaderSelectionMapper.map(null, null, null, null, null, null, null));
        var a = LoaderSelectionMapper.map(null, fabric, api, null, null, null, null);
        assertSame(api, assertInstanceOf(LoaderSpec.Fabric.class, a).api().orElseThrow());
        var b = LoaderSelectionMapper.map(null, null, null, null, null,
                new QuiltLoaderVersion("4", 0), qapi);
        assertSame(qapi, assertInstanceOf(LoaderSpec.Quilt.class, b).api().orElseThrow());
        var c = LoaderSelectionMapper.map(forge, null, null, opti, null, null, null);
        assertSame(opti, assertInstanceOf(LoaderSpec.Forge.class, c).optiFine().orElseThrow());
        var n = new NeoForgeVersion("1.21", "21.1", URL);
        var d = LoaderSelectionMapper.map(null, null, null, null, n, null, null);
        assertSame(n, assertInstanceOf(LoaderSpec.NeoForge.class, d).version());
    }

    @Test
    void rejectsStaleAndConflictingSelections() {
        assertThrows(IllegalArgumentException.class, () ->
                LoaderSelectionMapper.map(forge, fabric, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class, () ->
                LoaderSelectionMapper.map(null, null, api, null, null, null, null));
        assertThrows(IllegalArgumentException.class, () ->
                LoaderSelectionMapper.map(null, null, null, null, null, null, qapi));
        assertThrows(IllegalArgumentException.class, () ->
                LoaderSelectionMapper.map(null, fabric, null, opti, null, null, null));
        assertThrows(IllegalArgumentException.class, () ->
                LoaderSelectionMapper.map(null, null, null, opti, null,
                        new QuiltLoaderVersion("4", 0), null));
        assertThrows(IllegalArgumentException.class, () ->
                LoaderSelectionMapper.map(null, null, null, opti,
                        new NeoForgeVersion("1.21", "21.1", URL), null, null));
    }

    @Test
    void mapsStandaloneOptiFineWithoutForge() {
        var standalone = LoaderSelectionMapper.map(null, null, null, opti, null, null, null);
        assertSame(opti, assertInstanceOf(LoaderSpec.OptiFine.class, standalone).version());
    }
}
