package org.chs.camlauncher.backend.loader;

import java.net.URI;
import java.util.Objects;

/**
 * 无可用 SHA-1 的外部安装器。前端需要在执行前显式确认。
 */
public record UnverifiedInstaller(String loaderName, URI installerUri) {
    public UnverifiedInstaller {
        Objects.requireNonNull(loaderName, "loaderName");
        Objects.requireNonNull(installerUri, "installerUri");
        if (loaderName.isBlank()) {
            throw new IllegalArgumentException("loaderName must not be blank");
        }
    }
}
