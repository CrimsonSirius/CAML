package org.chs.camlauncher.front.view.download;

import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendRuntimeException;
import org.chs.camlauncher.backend.loader.fabric.FabricApiVersion;
import org.chs.camlauncher.backend.loader.fabric.FabricLoaderVersion;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersion;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltApiVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltLoaderVersion;

import java.util.Optional;

/** 可空值只在控件快照边界出现，不保存第二份选择状态。 */
final class LoaderSelectionMapper {
    private LoaderSelectionMapper() {}

    static LoaderSpec map(ForgeVersion forge, FabricLoaderVersion fabric, FabricApiVersion fabricApi,
            OptiFineVersion optiFine, NeoForgeVersion neoForge, QuiltLoaderVersion quilt,
            QuiltApiVersion quiltApi) {
        int count = (forge == null ? 0 : 1) + (fabric == null ? 0 : 1)
                + (neoForge == null ? 0 : 1) + (quilt == null ? 0 : 1);
        if (optiFine != null && forge == null) {
            throw new BackendRuntimeException(BackendError.of("download.setup.optifineRequiresForge"));
        }
        if (count > 1 || (fabricApi != null && fabric == null) || (quiltApi != null && quilt == null)) {
            throw new IllegalArgumentException("inconsistent loader selection");
        }
        if (forge != null) {
            return new LoaderSpec.Forge(forge, Optional.ofNullable(optiFine));
        }
        if (fabric != null) {
            return new LoaderSpec.Fabric(fabric.version(), Optional.ofNullable(fabricApi));
        }
        if (quilt != null) {
            return new LoaderSpec.Quilt(quilt.version(), Optional.ofNullable(quiltApi));
        }
        if (neoForge != null) {
            return new LoaderSpec.NeoForge(neoForge);
        }
        return new LoaderSpec.Vanilla();
    }
}
