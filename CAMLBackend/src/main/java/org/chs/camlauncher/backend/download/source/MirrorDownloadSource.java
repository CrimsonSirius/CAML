package org.chs.camlauncher.backend.download.source;

import org.chs.camlauncher.backend.download.DownloadUrl;

import java.net.URI;
import java.util.List;
import java.util.Objects;

/**
 * 将 Mojang/加载器地址重写到镜像根地址。
 */
public final class MirrorDownloadSource implements DownloadSource {
    public static final String BMCLAPI_ROOT = "https://bmclapi2.bangbang93.com";

    private final String root;
    private final List<Rule> rules;

    public MirrorDownloadSource(String root) {
        String value = Objects.requireNonNull(root, "root").trim();
        if (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isBlank()) {
            throw new IllegalArgumentException("镜像根地址不能为空");
        }
        this.root = value;
        this.rules = List.of(
                new Rule(URI.create("https://bmclapi2.bangbang93.com"), this.root),
                new Rule(URI.create("https://launchermeta.mojang.com"), this.root),
                new Rule(URI.create("https://piston-meta.mojang.com"), this.root),
                new Rule(URI.create("https://piston-data.mojang.com"), this.root),
                new Rule(URI.create("https://launcher.mojang.com"), this.root),
                new Rule(URI.create("https://libraries.minecraft.net"), this.root + "/libraries"),
                new Rule(URI.create("http://files.minecraftforge.net/maven"), this.root + "/maven"),
                new Rule(URI.create("https://files.minecraftforge.net/maven"), this.root + "/maven"),
                new Rule(URI.create("https://maven.minecraftforge.net"), this.root + "/maven"),
                new Rule(URI.create("https://maven.neoforged.net/releases"), this.root + "/maven"),
                new Rule(URI.create("https://maven.neoforged.net"), this.root + "/maven"),
                new Rule(URI.create("https://maven.fabricmc.net"), this.root + "/maven"),
                new Rule(URI.create("https://meta.fabricmc.net"), this.root + "/fabric-meta"),
                new Rule(URI.create("https://meta.quiltmc.org"), this.root + "/quilt-meta"),
                new Rule(URI.create("https://resources.download.minecraft.net"), this.root + "/assets")
        );
    }

    @Override
    public String name() {
        return "mirror";
    }

    @Override
    public List<URI> candidates(URI original) {
        for (Rule rule : rules) {
            URI rewritten = DownloadUrl.rewritePrefix(original, rule.prefix(), rule.replacement());
            if (rewritten != null) {
                return List.of(rewritten);
            }
        }
        return List.of();
    }

    private record Rule(URI prefix, String replacement) {
    }
}
