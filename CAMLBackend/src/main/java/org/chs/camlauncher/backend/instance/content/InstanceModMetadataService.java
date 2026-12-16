package org.chs.camlauncher.backend.instance.content;

import java.nio.file.Path;

/**
 * 从本地 mod jar 读取版本号。
 */
public final class InstanceModMetadataService {
    private InstanceModMetadataService() {
    }

    public static String version(Path jar) {
        return ModMetadataReader.read(jar).version();
    }
}
