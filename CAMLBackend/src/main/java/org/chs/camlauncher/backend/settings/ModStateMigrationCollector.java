package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.instance.layout.GameDataLayout;
import org.chs.camlauncher.backend.instance.layout.InstanceLayout;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.instance.name.InstancePaths;
import org.chs.camlauncher.backend.io.SafePaths;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.CandidateDirectories;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.DiskState;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.MigrationPlan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 组织已知实例的候选目录并采集实际 Mod 文件状态。
 */
final class ModStateMigrationCollector {
    record KnownInstance(
            Path gameDirectory,
            String instanceId
    ) {
        KnownInstance {
            gameDirectory = normalizeGameDirectory(gameDirectory);
            Objects.requireNonNull(instanceId, "instanceId");
            String validated = InstanceId.of(instanceId).value();
            if (!validated.equals(instanceId)) {
                throw new IllegalArgumentException("实例 ID 必须与校验结果一致: " + instanceId);
            }
        }
    }

    record ObservationSnapshot(
            Map<String, CandidateDirectories> knownInstances,
            Map<ModStateKey, DiskState> observations
    ) {
        ObservationSnapshot {
            knownInstances = copyKnownInstances(knownInstances);
            observations = copyObservations(observations);
        }
    }

    @FunctionalInterface
    interface ModDirectoryObserver {
        Map<ModStateKey, DiskState> observe(Path modsDirectory, Set<String> baseFileNames);
    }

    private final ModDirectoryObserver modDirectoryObserver;
    private final ModStateDiskObserver.AttributesReader attributesReader;

    ModStateMigrationCollector() {
        this(
                new ModStateDiskObserver()::observe,
                path -> Files.readAttributes(
                        path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
        );
    }

    ModStateMigrationCollector(ModDirectoryObserver modDirectoryObserver) {
        this(
                modDirectoryObserver,
                path -> Files.readAttributes(
                        path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
        );
    }

    ModStateMigrationCollector(
            ModDirectoryObserver modDirectoryObserver,
            ModStateDiskObserver.AttributesReader attributesReader
    ) {
        this.modDirectoryObserver = Objects.requireNonNull(
                modDirectoryObserver, "modDirectoryObserver");
        this.attributesReader = Objects.requireNonNull(attributesReader, "attributesReader");
    }

    ObservationSnapshot collect(
            LegacyModStateCodec.Decoded legacy,
            ModStateSnapshotCodec.Decoded current,
            List<KnownInstance> instances
    ) throws IOException {
        Objects.requireNonNull(legacy, "legacy");
        Objects.requireNonNull(current, "current");
        List<KnownInstance> knownInstances = distinctInstances(instances);

        if (isGloballyBlocked(legacy, current)
                || legacy.status() == LegacyModStateCodec.Status.ABSENT
                || knownInstances.isEmpty()
                || !hasAnyFileName(legacy)) {
            return new ObservationSnapshot(Map.of(), Map.of());
        }

        Map<String, KnownInstance> byInstanceKey = new LinkedHashMap<>();
        for (KnownInstance instance : knownInstances) {
            String key = SettingsCodec.instanceKey(
                    instance.gameDirectory(), instance.instanceId());
            KnownInstance existing = byInstanceKey.putIfAbsent(key, instance);
            if (existing != null && !existing.equals(instance)) {
                throw new IllegalArgumentException("不同实例产生了相同历史实例键");
            }
        }

        Map<String, MatchedInstance> matchedInstances = new LinkedHashMap<>();
        for (Map.Entry<String, KnownInstance> entry : byInstanceKey.entrySet()) {
            List<String> fileNames = legacy.states().get(entry.getKey());
            if (fileNames == null || fileNames.isEmpty()) {
                continue;
            }
            matchedInstances.put(
                    entry.getKey(), new MatchedInstance(entry.getValue(), fileNames));
        }
        if (matchedInstances.isEmpty()) {
            return new ObservationSnapshot(Map.of(), Map.of());
        }

        Map<String, CandidateDirectories> resolvedInstances = new LinkedHashMap<>();
        Map<Path, Set<String>> requestedFiles = new LinkedHashMap<>();
        for (Map.Entry<String, MatchedInstance> entry : matchedInstances.entrySet()) {
            CandidateDirectories candidates = resolveCandidates(entry.getValue().instance());
            resolvedInstances.put(entry.getKey(), candidates);
            for (String fileName : entry.getValue().fileNames()) {
                List<Path> directories = candidates.distinctDirectories();
                if (!isValidBaseFileName(directories, fileName)) {
                    continue;
                }
                for (Path directory : directories) {
                    requestedFiles
                            .computeIfAbsent(directory, ignored -> new LinkedHashSet<>())
                            .add(fileName);
                }
            }
        }

        Map<ModStateKey, DiskState> observations = new LinkedHashMap<>();
        for (Map.Entry<Path, Set<String>> entry : requestedFiles.entrySet()) {
            Set<String> names = Collections.unmodifiableSet(
                    new LinkedHashSet<>(entry.getValue()));
            Map<ModStateKey, DiskState> observed =
                    modDirectoryObserver.observe(entry.getKey(), names);
            if (observed == null) {
                throw new IllegalStateException(
                        "Mod 目录观察返回 null: " + entry.getKey());
            }
            for (Map.Entry<ModStateKey, DiskState> item : observed.entrySet()) {
                ModStateKey key = Objects.requireNonNull(item.getKey(), "observation key");
                DiskState state = Objects.requireNonNull(item.getValue(), "observation state");
                if (observations.putIfAbsent(key, state) != null) {
                    throw new IllegalStateException("重复的 Mod 观察结果: " + key);
                }
            }
        }
        return new ObservationSnapshot(resolvedInstances, observations);
    }

    MigrationPlan plan(
            LegacyModStateCodec.Decoded legacy,
            ModStateSnapshotCodec.Decoded current,
            List<KnownInstance> instances
    ) throws IOException {
        ObservationSnapshot snapshot = collect(legacy, current, instances);
        return ModStateMigrationPlanner.plan(
                legacy,
                current,
                snapshot.knownInstances(),
                snapshot.observations()
        );
    }

    private CandidateDirectories resolveCandidates(KnownInstance instance) throws IOException {
        Path gameDirectory = instance.gameDirectory();
        InstanceLayout layout = InstanceLayout.of(gameDirectory, instance.instanceId());
        InstancePaths paths = layout.paths();
        Path versionDirectory = layout.versionDirectory();

        requireDirectory(gameDirectory, "游戏根目录");
        requireDirectory(paths.versionsDirectory(), "versions 目录");
        requireDirectory(versionDirectory, "实例目录");
        requireRegularFile(paths.versionJson(), "实例版本 JSON");

        boolean modpack = isModpack(versionDirectory);
        VersionIsolationMode sharedMode = modpack
                ? VersionIsolationMode.FULL
                : VersionIsolationMode.NONE;
        Path sharedData = GameDataLayout.resolve(gameDirectory, versionDirectory, sharedMode);
        Path isolatedData = GameDataLayout.resolve(
                gameDirectory, versionDirectory, VersionIsolationMode.FULL);
        Path sharedMods = SafePaths.resolveChild(
                sharedData, "mods", "shared mods directory");
        Path isolatedMods = SafePaths.resolveChild(
                isolatedData, "mods", "isolated mods directory");
        return new CandidateDirectories(sharedMods, isolatedMods);
    }

    private boolean isModpack(Path versionDirectory) throws IOException {
        Path marker = versionDirectory.resolve(GameDataLayout.MODPACK_MARKER_FILE);
        BasicFileAttributes attributes;
        try {
            attributes = attributesReader.readAttributes(marker);
        } catch (NoSuchFileException e) {
            return false;
        } catch (IOException | SecurityException e) {
            throw new IOException("无法读取整合包标记: " + marker, e);
        }
        if (attributes == null) {
            throw new IOException("无法确认整合包标记状态: " + marker);
        }
        if (attributes.isSymbolicLink()) {
            throw new IOException("整合包标记是符号链接: " + marker);
        }
        if (!attributes.isRegularFile()) {
            throw new IOException("整合包标记不是普通文件: " + marker);
        }
        return true;
    }

    private void requireDirectory(Path path, String label) throws IOException {
        BasicFileAttributes attributes = readAttributes(path, label);
        if (attributes.isSymbolicLink()) {
            throw new IOException(label + "是符号链接: " + path);
        }
        if (!attributes.isDirectory()) {
            throw new IOException(label + "不是普通目录: " + path);
        }
    }

    private void requireRegularFile(Path path, String label) throws IOException {
        BasicFileAttributes attributes = readAttributes(path, label);
        if (attributes.isSymbolicLink()) {
            throw new IOException(label + "是符号链接: " + path);
        }
        if (!attributes.isRegularFile()) {
            throw new IOException(label + "不是普通文件: " + path);
        }
    }

    private BasicFileAttributes readAttributes(Path path, String label) throws IOException {
        BasicFileAttributes attributes;
        try {
            attributes = attributesReader.readAttributes(path);
        } catch (IOException | SecurityException e) {
            throw new IOException(label + "不可访问: " + path, e);
        }
        if (attributes == null) {
            throw new IOException(label + "状态无法确认: " + path);
        }
        return attributes;
    }

    private static List<KnownInstance> distinctInstances(List<KnownInstance> instances) {
        Objects.requireNonNull(instances, "instances");
        Set<KnownInstance> distinct = new LinkedHashSet<>();
        for (KnownInstance instance : instances) {
            distinct.add(Objects.requireNonNull(instance, "instance"));
        }
        return List.copyOf(distinct);
    }

    private static boolean isGloballyBlocked(
            LegacyModStateCodec.Decoded legacy,
            ModStateSnapshotCodec.Decoded current
    ) {
        return current.status() == ModStateSnapshotCodec.Status.INVALID
                || current.status() == ModStateSnapshotCodec.Status.UNSUPPORTED_VERSION
                || legacy.status() == LegacyModStateCodec.Status.INVALID
                || legacy.status() == LegacyModStateCodec.Status.PARTIAL;
    }

    private static boolean hasAnyFileName(LegacyModStateCodec.Decoded legacy) {
        for (List<String> fileNames : legacy.states().values()) {
            if (!fileNames.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isValidBaseFileName(List<Path> directories, String fileName) {
        if (fileName == null) {
            return false;
        }
        for (Path directory : directories) {
            try {
                ModStateKey key = ModStateKey.of(directory, fileName);
                if (!key.baseFileName().equals(fileName)) {
                    return false;
                }
            } catch (IllegalArgumentException e) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, CandidateDirectories> copyKnownInstances(
            Map<String, CandidateDirectories> knownInstances
    ) {
        Objects.requireNonNull(knownInstances, "knownInstances");
        Map<String, CandidateDirectories> copied = new LinkedHashMap<>();
        for (Map.Entry<String, CandidateDirectories> entry : knownInstances.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), "known instance key");
            CandidateDirectories value = Objects.requireNonNull(
                    entry.getValue(), "candidate directories");
            copied.put(key, value);
        }
        return Collections.unmodifiableMap(copied);
    }

    private static Map<ModStateKey, DiskState> copyObservations(
            Map<ModStateKey, DiskState> observations
    ) {
        Objects.requireNonNull(observations, "observations");
        Map<ModStateKey, DiskState> copied = new LinkedHashMap<>();
        for (Map.Entry<ModStateKey, DiskState> entry : observations.entrySet()) {
            ModStateKey key = Objects.requireNonNull(entry.getKey(), "observation key");
            DiskState value = Objects.requireNonNull(entry.getValue(), "observation state");
            copied.put(key, value);
        }
        return Collections.unmodifiableMap(copied);
    }

    private static Path normalizeGameDirectory(Path gameDirectory) {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        if (!gameDirectory.isAbsolute()) {
            throw new IllegalArgumentException("gameDirectory 必须是绝对路径");
        }
        Path normalized = gameDirectory.normalize();
        String text = normalized.toString();
        Path reparsed;
        try {
            reparsed = Path.of(text);
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException("gameDirectory 不能无损编码", e);
        }
        if (!reparsed.isAbsolute()
                || !normalized.equals(reparsed)
                || !reparsed.normalize().toString().equals(text)) {
            throw new IllegalArgumentException("gameDirectory 不能无损编码");
        }
        return normalized;
    }

    private record MatchedInstance(
            KnownInstance instance,
            List<String> fileNames
    ) {
        private MatchedInstance {
            Objects.requireNonNull(instance, "instance");
            fileNames = List.copyOf(Objects.requireNonNull(fileNames, "fileNames"));
        }
    }
}
