package org.chs.camlauncher.backend.loader.fabric;

import org.chs.camlauncher.backend.loader.LoaderVersion;

/**
 * Fabric Loader 的一个可安装版本。
 */
public record FabricLoaderVersion(String version, boolean stable) implements LoaderVersion {
}
