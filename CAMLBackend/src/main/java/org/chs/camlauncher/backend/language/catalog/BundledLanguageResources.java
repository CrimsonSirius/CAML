package org.chs.camlauncher.backend.language.catalog;

import java.io.IOException;
import java.io.InputStream;

/**
 * 读取随 CAMLBackend 打包的内置语言资源。
 */
public final class BundledLanguageResources {
    private static final String RESOURCE_ROOT = "/lang/";

    private BundledLanguageResources() {
    }

    /**
     * 读取内置语言文件。
     *
     * <p>lang/*.json 随 CAMLBackend 打包，直接以本类作为定位锚点。
     * jpackage 产物把 app 目录下的全部 jar 放进 --module-path，它们会以命名（自动）模块加载；
     * 命名模块里的 {@code Class.getResourceAsStream} 只能看到本模块的资源，
     * 因此必须从 CAMLBackend 自己的类读取。
     */
    public static byte[] read(String locale) throws IOException {
        String name = RESOURCE_ROOT + locale + ".json";
        try (InputStream input = open(name)) {
            if (input == null) {
                throw new IOException("缺少内置语言资源: " + name);
            }
            return input.readAllBytes();
        }
    }

    private static InputStream open(String name) {
        // 模块内读取：无论在模块路径还是类路径上都能命中本模块的 lang/*.json。
        InputStream input = BundledLanguageResources.class.getResourceAsStream(name);
        if (input != null) {
            return input;
        }
        // 兜底：以类路径方式启动（Gradle run、IDE、单元测试）时的常规查找。
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) {
            loader = BundledLanguageResources.class.getClassLoader();
        }
        return loader.getResourceAsStream(name.substring(1));
    }
}
