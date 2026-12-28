package org.chs.camlauncher.backend.api;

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
import java.util.*;
import java.util.stream.Stream;

/**
 * 游戏目录探测、实例内容和 Mod/资源包管理入口。
 */
public final class BackendInstances {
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

    private VersionIsolationMode configuredModIsolation() throws IOException {
        return settingsService.versionIsolationModeStrict();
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
        String raw = Objects.requireNonNull(fileName, "fileName");
        validateModFileNameText(raw);
        String baseName = ContentFileResolver.baseName(raw);
        validateModFileNameText(baseName);
        if (ContentFileResolver.isDisabled(baseName)) {
            throw new IllegalArgumentException("Mod 文件名不能包含重复禁用后缀");
        }
        if (!baseName.toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
            throw new IllegalArgumentException("不是有效的 Mod jar: " + fileName);
        }
        return baseName;
    }

    private static void validateModFileNameText(String value) {
        if (value.isEmpty() || value.isBlank()) {
            throw new IllegalArgumentException("Mod 文件名不能为空");
        }
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Mod 文件名不能包含 NUL");
        }
        for (int index = 0; index < value.length(); index++) {
            if (Character.isISOControl(value.charAt(index))) {
                throw new IllegalArgumentException("Mod 文件名不能包含控制字符");
            }
        }
        if (isFileNameEdgeWhitespace(value.charAt(0))
                || isFileNameEdgeWhitespace(value.charAt(value.length() - 1))) {
            throw new IllegalArgumentException("Mod 文件名不能包含首尾空白");
        }
        if (value.indexOf('/') >= 0 || value.indexOf('\\') >= 0) {
            throw new IllegalArgumentException("Mod 文件名不能包含目录分隔符");
        }
        if (value.length() >= 2
                && value.charAt(1) == ':'
                && isAsciiDriveLetter(value.charAt(0))) {
            throw new IllegalArgumentException("Mod 文件名不能是 Windows 盘符路径");
        }
    }

    private static boolean isFileNameEdgeWhitespace(char character) {
        return Character.isWhitespace(character) || Character.isSpaceChar(character);
    }

    private static boolean isAsciiDriveLetter(char character) {
        return (character >= 'A' && character <= 'Z')
                || (character >= 'a' && character <= 'z');
    }

    private static String normalizeResourcePackFileName(String fileName) {
        String value = Objects.requireNonNull(fileName, "fileName").trim();
        value = ContentFileResolver.baseName(value);
        if (value.isBlank()) {
            throw new IllegalArgumentException("资源包文件名不能为空");
        }
        return value;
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
                configuredModIsolation());
    }

    private InstanceDetails inspectInstance(Path gameDirectory, String instanceId,
                                            VersionIsolationMode isolationMode) throws IOException {
        String instance = InstanceNameRules.validate(instanceId);
        return InstanceInspector.inspectWithModState(
                gameDirectory,
                instance,
                isolationMode,
                modsDirectory -> settingsService.configuredDisabledModsForDirectory(
                        gameDirectory, instance, modsDirectory));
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
            VersionIsolationMode isolationMode = configuredModIsolation();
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
        ModToggleTransaction.execute(
                normalizedGameDirectory,
                instance,
                baseName,
                disabled,
                isolationMode,
                settingsService);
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
        return loadInstanceModIcon(gameDirectory, instanceId, fileName, configuredModIsolation());
    }

    public byte[] loadInstanceModIcon(Path gameDirectory, String instanceId, String fileName,
                                      VersionIsolationMode isolationMode) throws IOException {
        Objects.requireNonNull(isolationMode, "isolationMode");
        return InstanceModIconService.load(gameDirectory, instanceId, fileName, isolationMode);
    }

    public List<InstanceModUpdate> checkInstanceModUpdates(
            Path gameDirectory, String instanceId) throws IOException, InterruptedException {
        return checkInstanceModUpdates(gameDirectory, instanceId, configuredModIsolation());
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
            VersionIsolationMode isolationMode = configuredModIsolation();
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
        Path target = ModUpdateTransaction.execute(
                modsDirectory,
                oldBase,
                newBase,
                token,
                () -> settingsService.configuredDisabledModsForDirectory(
                        normalizedGameDirectory, instance, modsDirectory)
                        .contains(oldBase),
                destination -> modService.downloadTo(
                        latestFile,
                        destination,
                        listener,
                        token
                ),
                disabled -> settingsService.replaceModStateForDirectory(
                        modsDirectory,
                        oldBase,
                        newBase,
                        disabled
                )
        );
        return new DownloadedFile(target, latestFile);
    }

    public Path modsDirectory(Path gameDirectory, String instanceId,
                              VersionIsolationMode isolationMode) {
        return modService.modsDirectory(gameDirectory, instanceId, isolationMode);
    }
}
