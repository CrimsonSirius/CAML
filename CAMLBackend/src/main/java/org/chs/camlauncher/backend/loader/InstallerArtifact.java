package org.chs.camlauncher.backend.loader;

import org.chs.camlauncher.backend.download.DownloadValidator;

import java.net.URI;
import java.util.Objects;

/**
 * 外部 installer 的下载描述：名称、地址、可选 SHA-1 与内容校验器。
 */
public record InstallerArtifact(
        String loaderName,
        URI uri,
        String sha1,
        DownloadValidator validator
) {
    public InstallerArtifact {
        Objects.requireNonNull(loaderName, "loaderName");
        Objects.requireNonNull(uri, "uri");
        Objects.requireNonNull(validator, "validator");
        if (loaderName.isBlank()) {
            throw new IllegalArgumentException("loaderName must not be blank");
        }
    }
}
