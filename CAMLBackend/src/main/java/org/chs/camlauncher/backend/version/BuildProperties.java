package org.chs.camlauncher.backend.version;

import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import java.util.Properties;

/**
 * 读取构建期生成的内置版本资源。
 *
 * <p>资源名固定为 {@code caml-version.properties}，<b>不能</b>复用 Backend 的
 * {@code caml.properties}：安装包把 app 目录下的全部 jar 放进同一个
 * {@code --module-path}，同名资源解析到谁取决于类路径顺序。</p>
 *
 * <p>读取锚点必须是本模块的类：命名（自动）模块的 {@code Class.getResourceAsStream}
 * 只看得到本模块资源，用别的模块的类去读会稳定返回 {@code null}。</p>
 */
final class BuildProperties {
    private static final String RESOURCE = "/caml-version.properties";
    private static final String VERSION_KEY = "caml.version";

    private BuildProperties() {
    }

    /** 读取内置版本号；资源缺失、不可读或缺键时返回空，由调用方回退。 */
    static Optional<String> readVersion() {
        Properties properties = new Properties();
        try (InputStream input = open()) {
            if (input == null) {
                return Optional.empty();
            }
            properties.load(input);
        } catch (IOException | RuntimeException e) {
            // 资源损坏不应影响启动：调用方会回退到 dev 并记录来源。
            return Optional.empty();
        }
        return Optional.ofNullable(properties.getProperty(VERSION_KEY));
    }

    private static InputStream open() {
        InputStream input = BuildProperties.class.getResourceAsStream(RESOURCE);
        if (input != null) {
            return input;
        }
        // 兜底：以类路径方式启动（Gradle run、IDE、单元测试）时的常规查找。
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) {
            loader = BuildProperties.class.getClassLoader();
        }
        return loader.getResourceAsStream(RESOURCE.substring(1));
    }

    /** 资源名，供测试与冒烟校验复用。 */
    static String resourceName() {
        return RESOURCE.substring(1);
    }
}

