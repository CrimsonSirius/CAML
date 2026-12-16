package org.chs.camlauncher.backend.mod.service;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModLoader;
import org.chs.camlauncher.backend.mod.source.ModSourceClient;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 统一 Modrinth 与 CurseForge 的本地 Mod 更新检查。
 */
public final class ModUpdateResolver {
    private static final Logger LOGGER = LogManager.getLogger(ModUpdateResolver.class);

    private final ModSourceClient modrinth;
    private final ModSourceClient curseForge;

    public ModUpdateResolver(ModSourceClient modrinth, ModSourceClient curseForge) {
        this.modrinth = Objects.requireNonNull(modrinth, "modrinth");
        this.curseForge = Objects.requireNonNull(curseForge, "curseForge");
    }

    public Map<Path, ModFile> resolve(List<Path> files, String gameVersion, ModLoader loader)
            throws IOException, InterruptedException {
        if (files == null || files.isEmpty()) {
            return Map.of();
        }
        List<Path> candidates = files.stream().filter(Objects::nonNull).toList();
        if (candidates.isEmpty()) {
            return Map.of();
        }
        Map<Path, ModFile> resolved = new LinkedHashMap<>(
                modrinth.resolveUpdates(candidates, gameVersion, loader));
        List<Path> remaining = candidates.stream()
                .filter(path -> !resolved.containsKey(path))
                .toList();
        if (!remaining.isEmpty() && curseForge.available()) {
            try {
                resolved.putAll(curseForge.resolveUpdates(remaining, gameVersion, loader));
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("CurseForge 更新检查失败，保留 Modrinth 结果", e);
            }
        }
        return Map.copyOf(resolved);
    }
}
