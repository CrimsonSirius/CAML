package org.chs.camlauncher.backend.modpack;

import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersion;

import java.net.URI;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

final class ModpackInstallRequestMapper {
    private static final Set<String> KEYS = Set.of("minecraft", "fabric-loader", "quilt-loader",
            "forge", "neoforge", "neo-forge");

    private ModpackInstallRequestMapper() {}

    static InstallRequest map(Map<String, String> dependencies, String stagedInstance,
            Path gameDirectory, String displayName) throws BackendException {
        String game = dependencies.get("minecraft");
        if (game == null || game.isBlank()) {
            throw new BackendException(BackendError.of("modpack.error.missingMinecraft"));
        }
        for (String key : dependencies.keySet()) {
            if (!KEYS.contains(key)) {
                throw new BackendException(BackendError.of("modpack.error.unsupportedLoader", key));
            }
        }
        LoaderSpec loader = new LoaderSpec.Vanilla();
        for (var entry : dependencies.entrySet()) {
            String key = entry.getKey();
            if ("minecraft".equals(key)) {
                continue;
            }
            String value = entry.getValue();
            if (!(loader instanceof LoaderSpec.Vanilla) || value == null || value.isBlank()) {
                throw new BackendException(BackendError.of("modpack.error.invalidArchive", displayName));
            }
            try {
                loader = switch (key) {
                    case "fabric-loader" -> new LoaderSpec.Fabric(value, Optional.empty());
                    case "quilt-loader" -> new LoaderSpec.Quilt(value, Optional.empty());
                    case "forge" -> new LoaderSpec.Forge(new ForgeVersion(game, value,
                            forgeInstaller(game, value)), Optional.empty());
                    case "neoforge", "neo-forge" -> new LoaderSpec.NeoForge(
                            new NeoForgeVersion(game, value, neoforgeInstaller(value)));
                    default -> throw new BackendException(
                            BackendError.of("modpack.error.unsupportedLoader", key));
                };
            } catch (IllegalArgumentException e) {
                throw new BackendException(BackendError.of("modpack.error.invalidArchive", displayName), e);
            }
        }
        return new InstallRequest(game, InstanceId.of(stagedInstance), gameDirectory, loader);
    }

    private static URI forgeInstaller(String minecraft, String loader) {
        String full = loader.startsWith(minecraft + "-") ? loader : minecraft + "-" + loader;
        return URI.create("https://maven.minecraftforge.net/net/minecraftforge/forge/"
                + full + "/forge-" + full + "-installer.jar");
    }

    private static URI neoforgeInstaller(String loader) {
        return URI.create("https://maven.neoforged.net/releases/net/neoforged/neoforge/"
                + loader + "/neoforge-" + loader + "-installer.jar");
    }
}
