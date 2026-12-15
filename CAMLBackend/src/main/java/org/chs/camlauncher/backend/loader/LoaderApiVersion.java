package org.chs.camlauncher.backend.loader;

import java.net.URI;

/**
 * Fabric API 与 Quilted Fabric API 版本共有的安装字段。
 */
public interface LoaderApiVersion {
    String name();

    String filename();

    URI downloadUri();

    String sha1();

    long size();
}
