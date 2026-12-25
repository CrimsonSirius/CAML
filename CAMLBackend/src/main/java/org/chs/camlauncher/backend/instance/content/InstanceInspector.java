package org.chs.camlauncher.backend.instance.content;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.instance.layout.InstanceLayout;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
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
    private static final Set<String> CONTENT_DIRECTORIES =
            Set.of("mods", "resourcepacks", "saves", "crash-reports");

    private InstanceInspector() {
    }

    /**
     * 按实际 mods 目录读取配置层禁用文件名。
     *
     * <p>实现方必须使用与本次扫描相同的规范化实例 ID 查询历史键，且不得在查询中
     * 对历史键或历史文件名做模糊匹配。</p>
     */
    @FunctionalInterface
    public interface DisabledModsLookup {
        Set<String> forDirectory(Path modsDirectory) throws IOException;
    }

    public static InstanceDetails inspect(Path gameDirectory, String instanceId,
                                          VersionIsolationMode isolationMode,
                                          Set<String> configuredDisabled) throws IOException {
        Path normalizedGameDirectory = Objects.requireNonNull(gameDirectory, "gameDirectory")
                .toAbsolutePath()
                .normalize();
        Objects.requireNonNull(isolationMode, "isolationMode");
        Objects.requireNonNull(configuredDisabled, "configuredDisabled");
        return inspectWithModState(
                normalizedGameDirectory,
                instanceId,
                isolationMode,
                ignored -> configuredDisabled);
    }

    /**
     * 读取实例实际数据目录并扫描内容，同时按实际 mods 目录解析配置层禁用状态。
     *
     * <p>调用方必须先使用 {@code InstanceNameRules} 或 {@code InstanceId} 获得校验后的
     * 实例 ID，并在目录布局、扫描和 {@link DisabledModsLookup} 查询中使用同一个值。</p>
     */
    public static InstanceDetails inspectWithModState(
            Path gameDirectory,
            String instanceId,
            VersionIsolationMode isolationMode,
            DisabledModsLookup lookup
    ) throws IOException {
        Path normalizedGameDirectory = Objects.requireNonNull(gameDirectory, "gameDirectory")
                .toAbsolutePath()
                .normalize();
        Objects.requireNonNull(isolationMode, "isolationMode");
        Objects.requireNonNull(lookup, "lookup");
        InstanceLayout layout = InstanceLayout.of(normalizedGameDirectory, instanceId);
        Path versionDirectory = layout.versionDirectory();
        Path dataDirectory = layout.gameDataDirectory(isolationMode);
        Path modsDirectory = dataDirectory.resolve("mods");
        Path resourcePacksDirectory = dataDirectory.resolve("resourcepacks");
        Path savesDirectory = dataDirectory.resolve("saves");
        Set<String> configuredDisabled = Objects.requireNonNull(
                lookup.forDirectory(modsDirectory), "configuredDisabled");

        return new InstanceDetails(
                layout.instanceId().value(),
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
        Objects.requireNonNull(isolationMode, "isolationMode");
        return InstanceLayout.of(gameDirectory, instanceId).gameDataDirectory(isolationMode);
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
        return InstanceLayout.of(gameDirectory, instanceId)
                .contentDirectory(directoryName, isolationMode);
    }

    /**
     * 解析实例日志目录；目录可能尚不存在，由调用方决定是否创建。
     */
    public static Path logsDirectory(Path gameDirectory, String instanceId,
                                     VersionIsolationMode isolationMode) {
        InstanceLayout layout = InstanceLayout.of(gameDirectory, instanceId);
        return SafePaths.resolveChild(
                layout.gameDataDirectory(isolationMode), "logs", "instance logs directory");
    }

    /**
     * 解析本地 Mod 的实际文件路径，兼容 .jar 和 .jar.disabled。
     */
    public static Path modFile(Path gameDirectory, String instanceId, String fileName,
                               VersionIsolationMode isolationMode) {
        Path modsDirectory = dataDirectory(gameDirectory, instanceId, isolationMode).resolve("mods");
        return ContentFileResolver.resolveModFile(modsDirectory, fileName);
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
                boolean suffixDisabled = ContentFileResolver.isDisabled(fileName);
                String baseName = ContentFileResolver.baseName(fileName);
                if (!baseName.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                    return;
                }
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
                boolean suffixDisabled = ContentFileResolver.isDisabled(fileName);
                String baseName = ContentFileResolver.baseName(fileName);
                boolean directory = Files.isDirectory(path);
                if (directory) {
                    if (!Files.isRegularFile(path.resolve("pack.mcmeta"))) {
                        return;
                    }
                } else if (!baseName.toLowerCase(Locale.ROOT).endsWith(".zip")) {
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
