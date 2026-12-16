package org.chs.camlauncher.backend.loader.forge;

import java.net.URI;
import java.util.Objects;

/**
 * 统一 Forge 版本号规范化与安装器 Maven 坐标构建。
 */
public final class ForgeVersionFactory {
    public static final String DEFAULT_MAVEN_BASE =
            "https://maven.minecraftforge.net/net/minecraftforge/forge/";

    private final String mavenBase;

    public ForgeVersionFactory() {
        this(DEFAULT_MAVEN_BASE);
    }

    public ForgeVersionFactory(String mavenBase) {
        String normalized = Objects.requireNonNull(mavenBase, "mavenBase");
        this.mavenBase = normalized.endsWith("/") ? normalized : normalized + "/";
    }

    public ForgeVersion create(String gameVersion, String version) {
        Objects.requireNonNull(gameVersion, "gameVersion");
        String normalized = ForgeVersion.normalizeVersion(
                gameVersion, Objects.requireNonNull(version, "version"));
        String fullVersion = gameVersion + "-" + normalized;
        return new ForgeVersion(gameVersion, normalized,
                URI.create(mavenBase + fullVersion + "/forge-" + fullVersion + "-installer.jar"));
    }
}
