package org.chs.camlauncher.backend.runtime.locator;

import java.nio.file.Path;

/**
 * CAML 托管 Java 仓库的目录约定。
 */
public final class ManagedJavaLayout {
    public static final String STAGING_DIRECTORY = ".tmp";

    private ManagedJavaLayout() {
    }

    public static boolean isStagingPath(Path repositoryRoot, Path path) {
        if (repositoryRoot == null || path == null) {
            return false;
        }
        Path root = repositoryRoot.toAbsolutePath().normalize();
        Path normalized = path.toAbsolutePath().normalize();
        if (!normalized.startsWith(root)) {
            return false;
        }
        for (Path part : root.relativize(normalized)) {
            if (STAGING_DIRECTORY.equals(part.toString())) {
                return true;
            }
        }
        return false;
    }
}
