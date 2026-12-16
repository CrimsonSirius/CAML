package org.chs.camlauncher.backend.instance.content;

import org.chs.camlauncher.backend.instance.VersionInheritanceResolver;
import org.chs.camlauncher.backend.instance.name.InstancePaths;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.model.Library;
import org.chs.camlauncher.backend.metadata.model.VersionInfo;
import org.chs.camlauncher.backend.mod.model.ModLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 从实例版本 JSON 和 inheritsFrom 链解析 MC 版本与加载器。
 */
public final class InstanceEnvironmentResolver {
    private InstanceEnvironmentResolver() {
    }

    public static InstanceEnvironment resolve(Path gameDirectory, String instanceId,
                                              MetadataService metadata) throws IOException {
        InstancePaths paths = InstancePaths.of(gameDirectory, instanceId);
        Path versionJson = paths.versionJson();
        if (!Files.isRegularFile(versionJson)) {
            return new InstanceEnvironment(paths.instanceId().value(), null);
        }

        VersionInfo root = metadata.readVersionInfo(versionJson);
        VersionInheritanceResolver.VersionChain chain = new VersionInheritanceResolver(metadata)
                .readChain(root, paths.gameDirectory());
        String gameVersion = root.id();
        ModLoader loader = detectLoader(root);
        for (int index = 1; index < chain.versions().size(); index++) {
            VersionInfo current = chain.versions().get(index);
            gameVersion = current.id();
            if (loader == null) {
                loader = detectLoader(current);
            }
        }
        if (chain.missingParentId() != null) {
            gameVersion = chain.missingParentId();
        }
        return new InstanceEnvironment(gameVersion, loader);
    }

    private static ModLoader detectLoader(VersionInfo version) {
        String libraries = version.libraries().stream()
                .map(Library::name)
                .filter(Objects::nonNull)
                .map(name -> name.toLowerCase(Locale.ROOT))
                .collect(Collectors.joining("\n"));
        String mainClass = version.mainClass() == null
                ? ""
                : version.mainClass().toLowerCase(Locale.ROOT);

        if (libraries.contains("fabric-loader") || mainClass.contains("fabricmc")) {
            return ModLoader.FABRIC;
        }
        if (libraries.contains("quilt-loader") || mainClass.contains("quiltmc")) {
            return ModLoader.QUILT;
        }
        if (libraries.contains("neoforge") || mainClass.contains("neoforge")) {
            return ModLoader.NEOFORGE;
        }
        if (libraries.contains("minecraftforge") || mainClass.contains("minecraftforge")) {
            return ModLoader.FORGE;
        }
        return null;
    }
}
