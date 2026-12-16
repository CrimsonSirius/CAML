package org.chs.camlauncher.backend.loader.install;

import org.chs.camlauncher.backend.loader.fabric.FabricApiVersion;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersion;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltApiVersion;

import java.util.Objects;
import java.util.Optional;

/** 一次安装的唯一主加载器。附加组件只存在于可接受它的分支。 */
public sealed interface LoaderSpec {
    record Vanilla() implements LoaderSpec {}

    record Fabric(String loaderVersion, Optional<FabricApiVersion> api) implements LoaderSpec {
        public Fabric {
            requireVersion(loaderVersion);
            Objects.requireNonNull(api, "api");
        }
    }

    record Quilt(String loaderVersion, Optional<QuiltApiVersion> api) implements LoaderSpec {
        public Quilt {
            requireVersion(loaderVersion);
            Objects.requireNonNull(api, "api");
        }
    }

    record Forge(ForgeVersion version, Optional<OptiFineVersion> optiFine) implements LoaderSpec {
        public Forge {
            requireVersion(Objects.requireNonNull(version, "version").version());
            Objects.requireNonNull(optiFine, "optiFine");
        }
    }

    record OptiFine(OptiFineVersion version) implements LoaderSpec {
        public OptiFine {
            requireVersion(Objects.requireNonNull(version, "version").version());
        }
    }

    record NeoForge(NeoForgeVersion version) implements LoaderSpec {
        public NeoForge {
            requireVersion(Objects.requireNonNull(version, "version").version());
        }
    }

    private static void requireVersion(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("blank loaderVersion");
        }
    }

    default boolean needsJavaAdvice() {
        return switch (this) {
            case Forge f -> true;
            case NeoForge n -> true;
            case OptiFine o -> true;
            case Fabric f -> false;
            case Quilt q -> false;
            case Vanilla v -> false;
        };
    }

    default boolean usesForgeJavaAdvice() {
        return switch (this) {
            case Forge f -> true;
            case NeoForge n -> true;
            case OptiFine o -> false;
            case Fabric f -> false;
            case Quilt q -> false;
            case Vanilla v -> false;
        };
    }
}
