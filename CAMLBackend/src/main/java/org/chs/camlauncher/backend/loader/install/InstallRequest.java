package org.chs.camlauncher.backend.loader.install;

import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendRuntimeException;
import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.loader.optifine.OptiFineCompatibility;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;

import java.nio.file.Path;
import java.util.Objects;

/** 只包含安装所需的值。整合包传入临时实例 ID。构造期间不访问磁盘。 */
public record InstallRequest(String gameVersion, InstanceId instanceId,
                             Path gameDirectory, LoaderSpec loader) {
    public InstallRequest {
        if (Objects.requireNonNull(gameVersion, "gameVersion").isBlank()) {
            throw new IllegalArgumentException("blank gameVersion");
        }
        Objects.requireNonNull(instanceId, "instanceId");
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Objects.requireNonNull(loader, "loader");
        if (!(loader instanceof LoaderSpec.Vanilla) && instanceId.value().equals(gameVersion)) {
            throw new BackendRuntimeException(BackendError.of("download.setup.nameSameAsLoader"));
        }
        if (loader instanceof LoaderSpec.Forge f) {
            requireSameGame(gameVersion, f.version().gameVersion());
            if (f.optiFine().isPresent()) {
                OptiFineVersion opti = f.optiFine().orElseThrow();
                requireSameGame(gameVersion, opti.gameVersion());
                if (!OptiFineCompatibility.isForgeCompatible(f.version(), opti)) {
                    throw new BackendRuntimeException(
                            OptiFineCompatibility.incompatibleError(f.version(), opti));
                }
            }
        } else if (loader instanceof LoaderSpec.OptiFine o) {
            requireSameGame(gameVersion, o.version().gameVersion());
        } else if (loader instanceof LoaderSpec.NeoForge n) {
            requireSameGame(gameVersion, n.version().gameVersion());
        }
    }

    private static void requireSameGame(String expected, String actual) {
        if (!expected.equals(actual)) {
            throw new IllegalArgumentException("gameVersion mismatch: " + expected + " / " + actual);
        }
    }
}
