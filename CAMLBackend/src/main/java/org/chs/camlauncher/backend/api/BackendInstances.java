package org.chs.camlauncher.backend.api;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.instance.content.*;
import org.chs.camlauncher.backend.instance.install.InstanceInstallLock;
import org.chs.camlauncher.backend.instance.layout.GameDirectoryInfo;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.instance.name.InstanceNameCheck;
import org.chs.camlauncher.backend.instance.name.InstanceNameRules;
import org.chs.camlauncher.backend.io.AtomicFiles;
import org.chs.camlauncher.backend.io.SafePaths;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.mod.model.DownloadedFile;
import org.chs.camlauncher.backend.mod.model.ModDownloadResult;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.service.ModService;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.chs.camlauncher.backend.system.DirectoryOpener;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.stream.Stream;

/**
 * 游戏目录探测、实例内容和 Mod/资源包管理入口。
 */
public final class BackendInstances {
    private static final Logger LOGGER = LogManager.getLogger(BackendInstances.class);

    private final SettingsService settingsService;
    private final MetadataService metadata;
    private final ModService modService;

    BackendInstances(SettingsService settingsService, MetadataService metadata, ModService modService) {
        this.settingsService = Objects.requireNonNull(settingsService, "settingsService");
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        this.modService = Objects.requireNonNull(modService, "modService");
    }

    private static boolean isStagingInstance(String name) {
        return name.startsWith(".caml-version-install-")
                || name.startsWith(".caml-modpack-stage-");
    }

    private VersionIsolationMode configuredIsolation() throws IOException {
        return settingsService.versionIsolationMode();
    }

    private static String displayVersion(String version) {
        return version == null || version.isBlank() ? "?" : version;
    }

    private static boolean sameVersion(String current, String latest, String latestSha1, String hash) {
        if (latestSha1 != null && !latestSha1.isBlank()
                && latestSha1.equalsIgnoreCase(hash)) {
            return true;
        }
        if (current == null || current.isBlank()) {
            return false;
        }
        return latest != null && current.equalsIgnoreCase(latest);
    }

    private static String normalizeModFileName(String fileName) {
        String value = Objects.requireNonNull(fileName, "fileName").trim();
        value = ContentFileResolver.baseName(value);
        if (!value.toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
            throw new IllegalArgumentException("不是有效的 Mod jar: " + fileName);
        }
        return value;
    }

    private static String normalizeResourcePackFileName(String fileName) {
        String value = Objects.requireNonNull(fileName, "fileName").trim();
        value = ContentFileResolver.baseName(value);
        if (value.isBlank()) {
            throw new IllegalArgumentException("资源包文件名不能为空");
        }
        return value;
    }

    private static Map<Path, Path> backupCandidates(List<Path> candidates, Path backupDirectory)
            throws IOException {
        Files.createDirectories(backupDirectory);
        Map<Path, Path> backups = new LinkedHashMap<>();
        int index = 0;
        for (Path candidate : candidates) {
            if (!Files.isRegularFile(candidate)) {
                continue;
            }
            Path backup = backupDirectory.resolve(index++ + "-" + candidate.getFileName());
            Files.copy(candidate, backup, StandardCopyOption.REPLACE_EXISTING);
            backups.put(candidate, backup);
        }
        return backups;
    }

    private static boolean rollbackCandidates(List<Path> candidates, Map<Path, Path> backups,
                                              Throwable failure) {
        boolean complete = true;
        for (Path candidate : candidates) {
            if (backups.containsKey(candidate)) {
                continue;
            }
            try {
                Files.deleteIfExists(candidate);
            } catch (IOException | RuntimeException e) {
                complete = false;
                failure.addSuppressed(e);
            }
        }
        for (Map.Entry<Path, Path> backup : backups.entrySet()) {
            try {
                AtomicFiles.replace(backup.getValue(), backup.getKey());
            } catch (IOException | RuntimeException e) {
                complete = false;
                failure.addSuppressed(e);
            }
        }
        return complete;
    }

    private static void deleteOtherCandidates(List<Path> candidates, Path target) throws IOException {
        for (Path candidate : candidates) {
            if (candidate.equals(target)) {
                continue;
            }
            Files.deleteIfExists(candidate);
        }
    }

    private static void deleteRecursivelyQuietly(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException | RuntimeException ignored) {
                    // 不影响已经提交的更新结果。
                }
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("无法清理 Mod 更新临时目录: {}", root, e);
        }
    }

    public InstanceNameCheck checkInstanceName(Path gameDirectory, String instanceId) {
        return InstanceNameRules.check(gameDirectory, instanceId);
    }

    public GameDirectoryInfo inspectGameDirectory(Path directory) {
        Objects.requireNonNull(directory, "directory");
        Path normalized = directory.toAbsolutePath().normalize();
        if (!Files.isDirectory(normalized)) {
            return new GameDirectoryInfo(normalized, false, List.of());
        }

        Path versionsDirectory = normalized.resolve("versions");
        if (!Files.isDirectory(versionsDirectory)) {
            return new GameDirectoryInfo(normalized, true, List.of());
        }

        List<String> versions;
        try (Stream<Path> entries = Files.list(versionsDirectory)) {
            List<Path> installed = entries
                    .filter(Files::isDirectory)
                    .filter(entry -> !isStagingInstance(entry.getFileName().toString()))
                    .filter(entry -> Files.isRegularFile(
                            entry.resolve(entry.getFileName().toString() + ".json")))
                    .toList();
            versions = installed.stream()
                    .map(entry -> entry.getFileName().toString())
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to inspect game directory: " + normalized, e);
        }
        return new GameDirectoryInfo(normalized, true, versions);
    }

    public InstanceDetails inspectInstance(Path gameDirectory, String instanceId) throws IOException {
        return inspectInstance(gameDirectory, instanceId,
                configuredIsolation());
    }

    private InstanceDetails inspectInstance(Path gameDirectory, String instanceId,
                                            VersionIsolationMode isolationMode) throws IOException {
        String instance = InstanceNameRules.validate(instanceId);
        Set<String> disabled = settingsService.disabledMods(gameDirectory, instance);
        return InstanceInspector.inspect(gameDirectory, instance, isolationMode, disabled);
    }

    public void openInstanceFolder(Path gameDirectory, String instanceId) throws IOException {
        DirectoryOpener.open(InstanceInspector.dataDirectory(
                gameDirectory, instanceId, configuredIsolation()));
    }

    public void openInstanceContentFolder(Path gameDirectory, String instanceId,
                                          String directoryName) throws IOException {
        openInstanceContentFolder(gameDirectory, instanceId, directoryName,
                configuredIsolation());
    }

    public void openInstanceContentFolder(Path gameDirectory, String instanceId,
                                          String directoryName,
                                          VersionIsolationMode isolationMode) throws IOException {
        Objects.requireNonNull(isolationMode, "isolationMode");
        Path directory = InstanceInspector.contentDirectory(
                gameDirectory, instanceId, directoryName, isolationMode);
        Files.createDirectories(directory);
        DirectoryOpener.open(directory);
    }

    public void openGameDataLogsFolder(Path gameDataDirectory) throws IOException {
        openGameDataChild(gameDataDirectory, "logs", "game logs directory");
    }

    public void openGameDataCrashReportsFolder(Path gameDataDirectory) throws IOException {
        openGameDataChild(gameDataDirectory, "crash-reports", "crash reports directory");
    }

    private static void openGameDataChild(Path gameDataDirectory, String child,
                                          String label) throws IOException {
        Path normalized = Objects.requireNonNull(gameDataDirectory, "gameDataDirectory")
                .toAbsolutePath()
                .normalize();
        Path directory = SafePaths.resolveChild(normalized, child, label);
        Files.createDirectories(directory);
        DirectoryOpener.open(directory);
    }

    public void setModDisabled(Path gameDirectory, String instanceId, String fileName,
                               boolean disabled) throws IOException, InterruptedException {
        Path normalizedGameDirectory = Objects.requireNonNull(gameDirectory, "gameDirectory")
                .toAbsolutePath()
                .normalize();
        String instance = InstanceNameRules.validate(instanceId);
        try (InstanceInstallLock ignored = InstanceInstallLock.acquire(
                normalizedGameDirectory, instance)) {
            VersionIsolationMode isolationMode = configuredIsolation();
            setModDisabledLocked(normalizedGameDirectory, instance, fileName, disabled,
                    isolationMode);
        }
    }

    public void setModDisabled(Path gameDirectory, String instanceId, String fileName,
                               boolean disabled, VersionIsolationMode isolationMode)
            throws IOException, InterruptedException {
        Objects.requireNonNull(isolationMode, "isolationMode");
        Path normalizedGameDirectory = Objects.requireNonNull(gameDirectory, "gameDirectory")
                .toAbsolutePath()
                .normalize();
        String instance = InstanceNameRules.validate(instanceId);
        try (InstanceInstallLock ignored = InstanceInstallLock.acquire(
                normalizedGameDirectory, instance)) {
            setModDisabledLocked(normalizedGameDirectory, instance, fileName, disabled,
                    isolationMode);
        }
    }

    private void setModDisabledLocked(Path normalizedGameDirectory, String instance,
                                      String fileName, boolean disabled,
                                      VersionIsolationMode isolationMode)
            throws IOException, InterruptedException {
        String baseName = normalizeModFileName(fileName);
        Path modsDirectory = InstanceInspector.dataDirectory(
                        normalizedGameDirectory, instance, isolationMode)
                .resolve("mods");
        Path enabledPath = ContentFileResolver.enabledPath(modsDirectory, baseName, "mod file");
        Path disabledPath = ContentFileResolver.disabledPath(
                modsDirectory, baseName, "disabled mod file");
        Path disabledExisting = ContentFileResolver.findDisabled(
                modsDirectory, baseName, false, "disabled mod file");
        boolean enabledExists = Files.isRegularFile(enabledPath);
        boolean disabledExists = disabledExisting != null;

        boolean moved = false;
        Path source = disabled ? enabledPath : disabledExisting;
        Path target = disabled ? disabledPath : enabledPath;
        if (enabledExists && disabledExists) {
            throw new IOException("目标 Mod 文件已存在: " + target);
        }
        if (disabled && disabledExists) {
            // 已是禁用状态，只需同步设置。
        } else if (!disabled && enabledExists) {
            // 已是启用状态，只需同步设置。
        } else if (source != null && Files.isRegularFile(source)) {
            if (Files.exists(target)) {
                throw new IOException("目标 Mod 文件已存在: " + target);
            }
            AtomicFiles.createOnly(source, target);
            moved = true;
        } else {
            throw new IOException("Mod 文件不存在: "
                    + (disabled ? enabledPath : disabledPath));
        }

        try {
            settingsService.setModDisabled(
                    normalizedGameDirectory, instance, baseName, disabled);
        } catch (IOException | RuntimeException e) {
            if (moved) {
                try {
                    AtomicFiles.createOnly(target, source);
                } catch (IOException rollbackFailure) {
                    LOGGER.warn("回滚 Mod 文件状态失败: {}", target, rollbackFailure);
                }
            }
            throw e;
        }
    }

    public void setResourcePackDisabled(Path gameDirectory, String instanceId, String fileName,
                                        boolean disabled) throws IOException, InterruptedException {
        Path normalizedGameDirectory = Objects.requireNonNull(gameDirectory, "gameDirectory")
                .toAbsolutePath()
                .normalize();
        String instance = InstanceNameRules.validate(instanceId);
        try (InstanceInstallLock ignored = InstanceInstallLock.acquire(
                normalizedGameDirectory, instance)) {
            VersionIsolationMode isolationMode = configuredIsolation();
            String baseName = normalizeResourcePackFileName(fileName);
            Path resourcePacksDirectory = InstanceInspector.dataDirectory(
                    normalizedGameDirectory, instance, isolationMode).resolve("resourcepacks");
            Path enabledPath = ContentFileResolver.enabledPath(
                    resourcePacksDirectory, baseName, "resource pack");
            Path disabledPath = ContentFileResolver.disabledPath(
                    resourcePacksDirectory, baseName, "disabled resource pack");
            Path disabledExisting = ContentFileResolver.findDisabled(
                    resourcePacksDirectory, baseName, true, "disabled resource pack");
            boolean enabledExists = Files.exists(enabledPath);
            boolean disabledExists = disabledExisting != null;
            Path target = disabled ? disabledPath : enabledPath;

            if (enabledExists && disabledExists) {
                throw new IOException("目标资源包已存在: " + target);
            }
            if (disabled) {
                if (!enabledExists) {
                    if (disabledExists) {
                        return;
                    }
                    throw new IOException("资源包不存在: " + enabledPath);
                }
                AtomicFiles.createOnly(enabledPath, disabledPath);
            } else {
                if (!disabledExists) {
                    if (enabledExists) {
                        return;
                    }
                    throw new IOException("资源包不存在: " + disabledPath);
                }
                AtomicFiles.createOnly(disabledExisting, enabledPath);
            }
        }
    }

    public byte[] loadInstanceModIcon(Path gameDirectory, String instanceId, String fileName)
            throws IOException {
        return loadInstanceModIcon(gameDirectory, instanceId, fileName, configuredIsolation());
    }

    public byte[] loadInstanceModIcon(Path gameDirectory, String instanceId, String fileName,
                                      VersionIsolationMode isolationMode) throws IOException {
        Objects.requireNonNull(isolationMode, "isolationMode");
        return InstanceModIconService.load(gameDirectory, instanceId, fileName, isolationMode);
    }

    public List<InstanceModUpdate> checkInstanceModUpdates(
            Path gameDirectory, String instanceId) throws IOException, InterruptedException {
        return checkInstanceModUpdates(gameDirectory, instanceId, configuredIsolation());
    }

    public List<InstanceModUpdate> checkInstanceModUpdates(
            Path gameDirectory, String instanceId, VersionIsolationMode isolationMode)
            throws IOException, InterruptedException {
        Objects.requireNonNull(isolationMode, "isolationMode");
        InstanceDetails details = inspectInstance(gameDirectory, instanceId, isolationMode);
        InstanceEnvironment environment = InstanceEnvironmentResolver.resolve(
                gameDirectory, instanceId, metadata);
        if (environment.loader() == null
                || environment.gameVersion() == null || environment.gameVersion().isBlank()) {
            return details.mods().stream()
                    .map(mod -> new InstanceModUpdate(
                            mod.fileName(), displayVersion(mod.version()),
                            displayVersion(mod.version()), false, null, "unsupported"))
                    .toList();
        }

        List<Path> modFiles = new ArrayList<>();
        Map<Path, String> hashesByFile = new LinkedHashMap<>();
        for (InstanceMod mod : details.mods()) {
            Path file = InstanceInspector.modFile(
                    gameDirectory, instanceId, mod.fileName(), isolationMode);
            modFiles.add(file);
            if (Files.isRegularFile(file)) {
                hashesByFile.put(file, HashVerifier.sha1(file));
            }
        }
        Map<Path, ModFile> latestByFile = modService.resolveModUpdates(
                modFiles, environment.gameVersion(), environment.loader());

        List<InstanceModUpdate> updates = new ArrayList<>();
        for (InstanceMod mod : details.mods()) {
            String currentVersion = displayVersion(mod.version());
            Path file = InstanceInspector.modFile(
                    gameDirectory, instanceId, mod.fileName(), isolationMode);
            String hash = hashesByFile.getOrDefault(file, "");
            ModFile latest = latestByFile.get(file);
            boolean updateAvailable = latest != null && !sameVersion(
                    mod.version(), latest.versionNumber(), latest.sha1(), hash);
            String latestVersion = latest == null
                    ? currentVersion
                    : displayVersion(latest.versionNumber());
            updates.add(new InstanceModUpdate(
                    mod.fileName(), currentVersion, latestVersion,
                    updateAvailable, latest, null));
        }
        return List.copyOf(updates);
    }

    public ModDownloadResult updateInstanceMod(
            Path gameDirectory, String instanceId, String currentFileName,
            ModFile latestFile, DownloadListener listener)
            throws IOException, InterruptedException {
        Path normalizedGameDirectory = Objects.requireNonNull(gameDirectory, "gameDirectory")
                .toAbsolutePath()
                .normalize();
        String instance = InstanceNameRules.validate(instanceId);
        Objects.requireNonNull(latestFile, "latestFile");
        String oldBase = normalizeModFileName(currentFileName);
        String newBase = normalizeModFileName(latestFile.fileName());

        try (InstanceInstallLock ignored = InstanceInstallLock.acquire(
                normalizedGameDirectory, instance)) {
            VersionIsolationMode isolationMode = configuredIsolation();
            return updateInstanceModLocked(
                    normalizedGameDirectory, instance, oldBase, newBase, latestFile,
                    isolationMode, listener, new DownloadCancellationToken());
        }
    }

    public ModDownloadResult updateInstanceMod(
            Path gameDirectory, String instanceId, String currentFileName,
            ModFile latestFile, VersionIsolationMode isolationMode,
            DownloadListener listener, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        Objects.requireNonNull(isolationMode, "isolationMode");
        Objects.requireNonNull(token, "token");
        Path normalizedGameDirectory = Objects.requireNonNull(gameDirectory, "gameDirectory")
                .toAbsolutePath()
                .normalize();
        String instance = InstanceNameRules.validate(instanceId);
        Objects.requireNonNull(latestFile, "latestFile");
        String oldBase = normalizeModFileName(currentFileName);
        String newBase = normalizeModFileName(latestFile.fileName());

        token.throwIfCancelled();
        try (InstanceInstallLock ignored = InstanceInstallLock.acquire(
                normalizedGameDirectory, instance)) {
            return updateInstanceModLocked(
                    normalizedGameDirectory, instance, oldBase, newBase, latestFile,
                    isolationMode, listener, token);
        }
    }

    private ModDownloadResult updateInstanceModLocked(
            Path normalizedGameDirectory, String instance, String oldBase, String newBase,
            ModFile latestFile, VersionIsolationMode isolationMode,
            DownloadListener listener, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        token.throwIfCancelled();
        Path modsDirectory = InstanceInspector.dataDirectory(
                normalizedGameDirectory, instance, isolationMode).resolve("mods");
        Path oldEnabled = ContentFileResolver.enabledPath(modsDirectory, oldBase, "mod file");
        Path oldDisabledCanonical = ContentFileResolver.disabledPath(
                modsDirectory, oldBase, "disabled mod file");
        Path oldDisabledExisting = ContentFileResolver.findDisabled(
                modsDirectory, oldBase, false, "disabled mod file");
        Path oldDisabled = oldDisabledExisting != null
                ? oldDisabledExisting
                : oldDisabledCanonical;
        Path newEnabled = ContentFileResolver.enabledPath(modsDirectory, newBase, "mod file");
        Path newDisabled = ContentFileResolver.disabledPath(
                modsDirectory, newBase, "disabled mod file");
        Path newDisabledExisting = ContentFileResolver.findDisabled(
                modsDirectory, newBase, false, "disabled mod file");
        List<Path> candidates = List.copyOf(new LinkedHashSet<>(
                List.of(oldEnabled, oldDisabled, newEnabled, newDisabled,
                        newDisabledExisting != null ? newDisabledExisting : newDisabled)));
        for (Path candidate : candidates) {
            if (Files.exists(candidate) && !Files.isRegularFile(candidate)) {
                throw new IOException("Mod 更新目标不是普通文件: " + candidate);
            }
        }

        boolean wasDisabled = settingsService.disabledMods(normalizedGameDirectory, instance)
                .contains(oldBase) || oldDisabledExisting != null;
        Path target = wasDisabled ? newDisabled : newEnabled;
        token.throwIfCancelled();
        Files.createDirectories(modsDirectory);
        Path staging = Files.createTempDirectory(modsDirectory, ".caml-mod-update-");
        boolean cleanupStaging = true;
        try {
            DownloadedFile downloaded = modService.downloadTo(
                    latestFile,
                    staging.resolve("download.jar"),
                    listener,
                    token
            );
            token.throwIfCancelled();
            Map<Path, Path> backups = backupCandidates(candidates, staging.resolve("backup"));
            token.throwIfCancelled();
            try {
                AtomicFiles.replace(downloaded.path(), target);
                deleteOtherCandidates(candidates, target);
                settingsService.replaceModState(
                        normalizedGameDirectory, instance, oldBase, newBase, wasDisabled);
            } catch (IOException | RuntimeException e) {
                cleanupStaging = rollbackCandidates(candidates, backups, e);
                throw e;
            }

            return new DownloadedFile(target, latestFile);
        } finally {
            if (cleanupStaging) {
                deleteRecursivelyQuietly(staging);
            } else {
                LOGGER.warn("Mod 更新回滚未完成，保留 staging 以便人工恢复: {}", staging);
            }
        }
    }

    public Path modsDirectory(Path gameDirectory, String instanceId,
                              VersionIsolationMode isolationMode) {
        return modService.modsDirectory(gameDirectory, instanceId, isolationMode);
    }
}
