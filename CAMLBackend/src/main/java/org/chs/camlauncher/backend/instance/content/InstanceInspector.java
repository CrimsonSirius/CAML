package org.chs.camlauncher.backend.instance.content;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.instance.layout.GameDataLayout;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.instance.name.InstanceNameRules;
import org.chs.camlauncher.backend.io.SafePaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

/**
 * 读取实例实际数据目录、mods 和资源包文件列表。
 */
public final class InstanceInspector {
    private static final Logger LOGGER = LogManager.getLogger(InstanceInspector.class);
    private static final String DISABLED_SUFFIX = ".jar.disabled";
    private static final String RESOURCE_PACK_DISABLED_SUFFIX = ".disabled";
    private static final Set<String> CONTENT_DIRECTORIES =
            Set.of("mods", "resourcepacks", "saves", "crash-reports");

    private InstanceInspector() {
    }

    public static InstanceDetails inspect(Path gameDirectory, String instanceId,
                                          VersionIsolationMode isolationMode,
                                          Set<String> configuredDisabled) throws IOException {
        Path normalizedGameDirectory = Objects.requireNonNull(gameDirectory, "gameDirectory")
                .toAbsolutePath()
                .normalize();
        Objects.requireNonNull(isolationMode, "isolationMode");
        Objects.requireNonNull(configuredDisabled, "configuredDisabled");
        String instance = InstanceNameRules.validate(instanceId);
        Path versionDirectory = SafePaths.resolveChild(
                normalizedGameDirectory.resolve("versions"), instance, "instance id");
        Path dataDirectory = GameDataLayout.resolve(
                normalizedGameDirectory, versionDirectory, isolationMode);
        Path modsDirectory = dataDirectory.resolve("mods");
        Path resourcePacksDirectory = dataDirectory.resolve("resourcepacks");
        Path savesDirectory = dataDirectory.resolve("saves");

        return new InstanceDetails(
                instance,
                versionDirectory,
                dataDirectory,
                modsDirectory,
                scanMods(modsDirectory, configuredDisabled),
                resourcePacksDirectory,
                scanResourcePacks(resourcePacksDirectory),
                savesDirectory,
                scanSaves(savesDirectory)
        );
    }

    /**
     * 解析打开实例文件夹时需要使用的数据目录。
     */
    public static Path dataDirectory(Path gameDirectory, String instanceId,
                                     VersionIsolationMode isolationMode) {
        Path normalizedGameDirectory = Objects.requireNonNull(gameDirectory, "gameDirectory")
                .toAbsolutePath()
                .normalize();
        Objects.requireNonNull(isolationMode, "isolationMode");
        String instance = InstanceNameRules.validate(instanceId);
        Path versionDirectory = SafePaths.resolveChild(
                normalizedGameDirectory.resolve("versions"), instance, "instance id");
        return GameDataLayout.resolve(
                normalizedGameDirectory, versionDirectory, isolationMode);
    }

    /**
     * 解析允许打开的实例内容子目录；拒绝任意路径拼接。
     */
    public static Path contentDirectory(Path gameDirectory, String instanceId,
                                        String directoryName,
                                        VersionIsolationMode isolationMode) {
        if (!CONTENT_DIRECTORIES.contains(directoryName)) {
            throw new IllegalArgumentException(
                    "Unsupported instance content directory: " + directoryName);
        }
        return SafePaths.resolveChild(
                dataDirectory(gameDirectory, instanceId, isolationMode),
                directoryName, "instance content directory");
    }

    /**
     * 解析实例日志目录；目录可能尚不存在，由调用方决定是否创建。
     */
    public static Path logsDirectory(Path gameDirectory, String instanceId,
                                     VersionIsolationMode isolationMode) {
        return SafePaths.resolveChild(
                dataDirectory(gameDirectory, instanceId, isolationMode),
                "logs", "instance logs directory");
    }

    /**
     * 解析本地 Mod 的实际文件路径，兼容 .jar 和 .jar.disabled。
     */
    public static Path modFile(Path gameDirectory, String instanceId, String fileName,
                               VersionIsolationMode isolationMode) {
        String baseName = fileName != null && fileName.endsWith(".disabled")
                ? fileName.substring(0, fileName.length() - ".disabled".length())
                : fileName;
        Path modsDirectory = dataDirectory(gameDirectory, instanceId, isolationMode).resolve("mods");
        Path enabled = SafePaths.resolveChild(modsDirectory, baseName, "mod file");
        if (Files.isRegularFile(enabled)) {
            return enabled;
        }
        return SafePaths.resolveChild(modsDirectory, baseName + ".disabled",
                "disabled mod file");
    }

    private static List<InstanceMod> scanMods(Path modsDirectory,
                                              Set<String> configuredDisabled) throws IOException {
        if (!Files.isDirectory(modsDirectory)) {
            return List.of();
        }

        List<InstanceMod> mods = new ArrayList<>();
        try (Stream<Path> entries = Files.list(modsDirectory)) {
            entries.filter(Files::isRegularFile).forEach(path -> {
                String fileName = path.getFileName().toString();
                String lowerName = fileName.toLowerCase(Locale.ROOT);
                boolean suffixDisabled = lowerName.endsWith(DISABLED_SUFFIX);
                if (!lowerName.endsWith(".jar") && !suffixDisabled) {
                    return;
                }
                String baseName = suffixDisabled
                        ? fileName.substring(0, fileName.length() - ".disabled".length())
                        : fileName;
                boolean disabled = suffixDisabled || configuredDisabled.contains(baseName);
                try {
                    mods.add(new InstanceMod(baseName,
                            InstanceModMetadataService.version(path), Files.size(path), !disabled));
                } catch (IOException e) {
                    LOGGER.warn("无法读取 Mod 文件大小: {}", path, e);
                }
            });
        }
        mods.sort(Comparator.comparing(InstanceMod::fileName, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(mods);
    }

    private static List<InstanceResourcePack> scanResourcePacks(Path resourcePacksDirectory)
            throws IOException {
        if (!Files.isDirectory(resourcePacksDirectory)) {
            return List.of();
        }

        List<InstanceResourcePack> resourcePacks = new ArrayList<>();
        try (Stream<Path> entries = Files.list(resourcePacksDirectory)) {
            entries.forEach(path -> {
                String fileName = path.getFileName().toString();
                String lowerName = fileName.toLowerCase(Locale.ROOT);
                boolean suffixDisabled = lowerName.endsWith(RESOURCE_PACK_DISABLED_SUFFIX);
                String baseName = suffixDisabled
                        ? fileName.substring(0,
                        fileName.length() - RESOURCE_PACK_DISABLED_SUFFIX.length())
                        : fileName;
                boolean directory = Files.isDirectory(path);
                if (directory) {
                    if (!Files.isRegularFile(path.resolve("pack.mcmeta"))) {
                        return;
                    }
                } else if (!lowerName.endsWith(".zip")
                        && !lowerName.endsWith(".zip" + RESOURCE_PACK_DISABLED_SUFFIX)) {
                    return;
                }
                try {
                    resourcePacks.add(new InstanceResourcePack(
                            baseName,
                            InstanceResourcePackMetadataService.version(path),
                            Files.size(path),
                            !suffixDisabled));
                } catch (IOException e) {
                    LOGGER.warn("无法读取资源包文件大小: {}", path, e);
                }
            });
        }
        resourcePacks.sort(Comparator.comparing(
                InstanceResourcePack::fileName, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(resourcePacks);
    }

    private static List<InstanceSave> scanSaves(Path savesDirectory) throws IOException {
        if (!Files.isDirectory(savesDirectory)) {
            return List.of();
        }

        List<InstanceSave> saves = new ArrayList<>();
        try (Stream<Path> entries = Files.list(savesDirectory)) {
            entries.filter(Files::isDirectory)
                    .filter(path -> !path.getFileName().toString().startsWith("."))
                    .filter(path -> Files.isRegularFile(path.resolve("level.dat")))
                    .forEach(path -> {
                        String folderName = path.getFileName().toString();
                        String displayName = folderName;
                        Path nameFile = path.resolve("levelname.txt");
                        if (Files.isRegularFile(nameFile)) {
                            try {
                                String storedName = Files.readString(
                                        nameFile, StandardCharsets.UTF_8).trim();
                                if (!storedName.isBlank()) {
                                    displayName = storedName;
                                }
                            } catch (IOException e) {
                                LOGGER.warn("无法读取存档名称: {}", nameFile, e);
                            }
                        }
                        saves.add(new InstanceSave(folderName, displayName));
                    });
        }
        saves.sort(Comparator.comparing(InstanceSave::displayName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(InstanceSave::folderName, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(saves);
    }
}
