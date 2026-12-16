package org.chs.camlauncher.backend.loader.optifine;

import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.version.VersionOrder;

import java.util.Objects;

/**
 * OptiFine 与 Forge 版本组合的已知兼容性规则。
 */
public final class OptiFineCompatibility {
    private OptiFineCompatibility() {
    }

    public static boolean isForgeCompatible(ForgeVersion forge, OptiFineVersion optiFine) {
        Objects.requireNonNull(forge, "forge");
        Objects.requireNonNull(optiFine, "optiFine");
        if (!"1.20.1".equals(optiFine.gameVersion())
                || !optiFine.version().startsWith("HD_U_I6")) {
            return true;
        }
        return VersionOrder.NUMERIC_DOTTED.compare(forge.version(), "47.4.27") < 0;
    }

    public static BackendError incompatibleError(ForgeVersion forge, OptiFineVersion optiFine) {
        return BackendError.of(
                "download.setup.optifineForgeConflict",
                forge.version(),
                optiFine.version(),
                "47.4.26"
        );
    }
}
