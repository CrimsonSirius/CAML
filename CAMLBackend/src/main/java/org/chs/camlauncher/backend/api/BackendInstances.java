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
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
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

    private record ModUpdateSource(
            Path path,
            Object fileKey,
            long size,
            boolean disabled,
            String sha256
    ) {
    }

    private record PublishedModFile(
            Path path,
            Object fileKey,
            long size,
            String sha256,
            Path identityLink
    ) {
    }

    private enum FileIdentity {
        MATCH,
        MISMATCH,
        UNKNOWN
    }

    private static boolean matchesModVariant(String fileName, String baseName) {
        if (fileName.equals(baseName)) {
            return true;
        }
        return ContentFileResolver.isDisabled(fileName)
                && ContentFileResolver.baseName(fileName).equals(baseName);
    }

    private static List<Path> findRelatedModEntries(Path modsDirectory, String baseName)
            throws IOException {
        if (!Files.exists(modsDirectory, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        BasicFileAttributes directoryAttributes = Files.readAttributes(
                modsDirectory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (directoryAttributes.isSymbolicLink() || !directoryAttributes.isDirectory()) {
            throw new IOException("Mod 更新目录不是普通目录: " + modsDirectory);
        }
        List<Path> matches = new ArrayList<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(modsDirectory)) {
            for (Path entry : entries) {
                if (matchesModVariant(entry.getFileName().toString(), baseName)) {
                    matches.add(entry);
                }
            }
        }
        matches.sort(Comparator.comparing(path -> path.getFileName().toString()));
        return List.copyOf(matches);
    }

    private static BasicFileAttributes requireRegularFileAttributes(Path path, String label)
            throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(
                path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attributes.isSymbolicLink()) {
            throw new IOException(label + "是符号链接: " + path);
        }
        if (!attributes.isRegularFile()) {
            throw new IOException(label + "不是普通文件: " + path);
        }
        return attributes;
    }

    private static void requireRegularFile(Path path, String label) throws IOException {
        requireRegularFileAttributes(path, label);
    }

    private static FileIdentity compareFileIdentity(Object expected, Object actual) {
        if (expected == null || actual == null) {
            return FileIdentity.UNKNOWN;
        }
        return expected.equals(actual) ? FileIdentity.MATCH : FileIdentity.MISMATCH;
    }

    private static boolean sourceIdentityChanged(Object expected, Object current) {
        if (expected == null && current == null) {
            return false;
        }
        if (expected == null || current == null) {
            return true;
        }
        return !expected.equals(current);
    }

    private static ModUpdateSource resolveUpdateSource(Path modsDirectory, String oldBase)
            throws IOException {
        List<Path> matches = findRelatedModEntries(modsDirectory, oldBase);
        if (matches.isEmpty()) {
            throw new IOException("Mod 更新源不存在: " + modsDirectory.resolve(oldBase));
        }
        if (matches.size() > 1) {
            throw new IOException("Mod 更新源存在多个冲突文件: " + matches);
        }
        Path source = matches.getFirst();
        BasicFileAttributes before = requireRegularFileAttributes(source, "Mod 更新源");
        String sha256 = HashVerifier.sha256(source);
        BasicFileAttributes after = requireRegularFileAttributes(source, "Mod 更新源");
        if (before.size() != after.size()
                || sourceIdentityChanged(before.fileKey(), after.fileKey())) {
            throw new IOException("Mod 更新源在读取期间发生变化: " + source);
        }
        boolean disabled = !source.getFileName().toString().equals(oldBase);
        return new ModUpdateSource(
                source, before.fileKey(), before.size(), disabled, sha256);
    }

    private static void validateUpdateTarget(Path modsDirectory, String oldBase, String newBase)
            throws IOException {
        if (oldBase.equals(newBase)) {
            return;
        }
        List<Path> targetEntries = findRelatedModEntries(modsDirectory, newBase);
        if (!targetEntries.isEmpty()) {
            throw new IOException("Mod 更新目标已存在: " + targetEntries.getFirst());
        }
    }

    private static void validateTargetPath(ModUpdateSource source, Path target) throws IOException {
        String sourceName = source.path().getFileName().toString();
        String targetName = target.getFileName().toString();
        if (source.path().equals(target) && sourceName.equals(targetName)) {
            return;
        }
        if (source.path().equals(target)) {
            throw new IOException("Mod 更新目标与源文件存在无法可靠判定的大小写别名: " + target);
        }
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSameFile(source.path(), target)) {
                throw new IOException("Mod 更新目标与源文件存在无法可靠判定的大小写别名: " + target);
            }
            throw new IOException("Mod 更新目标已存在: " + target);
        }
    }

    private static ModUpdateSource verifyUpdateSourceUnchanged(
            Path modsDirectory, String oldBase, String newBase, Path target,
            ModUpdateSource expected) throws IOException {
        ModUpdateSource current = resolveUpdateSource(modsDirectory, oldBase);
        validateUpdateTarget(modsDirectory, oldBase, newBase);
        validateTargetPath(current, target);
        if (!current.path().equals(expected.path())
                || current.size() != expected.size()
                || current.disabled() != expected.disabled()
                || !current.sha256().equals(expected.sha256())
                || sourceIdentityChanged(expected.fileKey(), current.fileKey())) {
            throw new IOException("Mod 更新源在更新期间发生变化: " + expected.path());
        }
        return current;
    }

    private static Path backupUpdateSource(ModUpdateSource source, Path backupDirectory)
            throws IOException {
        Files.createDirectories(backupDirectory);
        Path backup = backupDirectory.resolve(source.path().getFileName().toString());
        Files.copy(source.path(), backup, LinkOption.NOFOLLOW_LINKS,
                StandardCopyOption.REPLACE_EXISTING);
        return backup;
    }

    private static void verifyUpdateBackup(Path backup, ModUpdateSource expected) throws IOException {
        requireRegularFile(backup, "Mod 更新备份");
        if (!HashVerifier.sha256(backup).equals(expected.sha256())) {
            throw new IOException("Mod 更新备份内容与源文件不一致: " + backup);
        }
    }

    private static PublishedModFile capturePublishedModFile(Path file) throws IOException {
        BasicFileAttributes before = requireRegularFileAttributes(file, "Mod 下载结果");
        String sha256 = HashVerifier.sha256(file);
        BasicFileAttributes after = requireRegularFileAttributes(file, "Mod 下载结果");
        if (before.size() != after.size()
                || sourceIdentityChanged(before.fileKey(), after.fileKey())) {
            throw new IOException("Mod 下载结果在读取期间发生变化: " + file);
        }
        Path identityLink = before.fileKey() == null ? createIdentityLink(file) : null;
        return new PublishedModFile(
                file, before.fileKey(), before.size(), sha256, identityLink);
    }

    private static Path createIdentityLink(Path file) throws IOException {
        Path identityLink = file.resolveSibling("download.identity");
        try {
            Files.createLink(identityLink, file);
        } catch (UnsupportedOperationException e) {
            LOGGER.warn("文件系统不支持硬链接，Mod 更新回滚将采用保守身份校验: {}", file);
            return null;
        } catch (FileSystemException e) {
            if (isHardLinkUnsupported(e)) {
                LOGGER.warn("文件系统不支持硬链接，Mod 更新回滚将采用保守身份校验: {}", file, e);
                return null;
            }
            throw e;
        }
        requireRegularFileAttributes(identityLink, "Mod 更新身份链接");
        if (!Files.isSameFile(file, identityLink)) {
            throw new IOException("Mod 更新身份链接未指向下载结果: " + identityLink);
        }
        return identityLink;
    }

    private static boolean isHardLinkUnsupported(FileSystemException failure) {
        if (failure instanceof FileAlreadyExistsException) {
            return false;
        }
        return containsUnsupportedMarker(failure.getReason())
                || containsUnsupportedMarker(failure.getMessage());
    }

    private static boolean containsUnsupportedMarker(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String normalized = text.toLowerCase(Locale.ROOT);
        return normalized.contains("not supported")
                || normalized.contains("not implemented")
                || normalized.contains("unsupported")
                || normalized.contains("incorrect function")
                || normalized.contains("invalid function");
    }

    private static void requireHardLinkIdentity(Path identityLink, Path target) throws IOException {
        requireRegularFileAttributes(identityLink, "Mod 更新身份链接");
        if (!Files.isSameFile(identityLink, target)) {
            throw new IOException("Mod 更新发布文件身份与身份链接不一致: " + target);
        }
    }

    private static PublishedModFile confirmPublishedTarget(Path target, PublishedModFile published)
            throws IOException {
        BasicFileAttributes attributes = requireRegularFileAttributes(target, "Mod 更新发布文件");
        if (attributes.size() != published.size()) {
            throw new IOException("Mod 更新发布文件大小发生变化: " + target);
        }
        if (published.fileKey() != null) {
            FileIdentity identity = compareFileIdentity(published.fileKey(), attributes.fileKey());
            if (identity != FileIdentity.MATCH) {
                throw new IOException("Mod 更新发布文件身份无法确认: " + target);
            }
        } else if (published.identityLink() != null) {
            requireHardLinkIdentity(published.identityLink(), target);
        }
        return new PublishedModFile(
                target, published.fileKey(), attributes.size(), published.sha256(),
                published.identityLink());
    }

    private static void requirePublishedFileOwnership(Path file, PublishedModFile published)
            throws IOException {
        BasicFileAttributes attributes = requireRegularFileAttributes(file, "Mod 更新发布文件");
        if (attributes.size() != published.size()) {
            throw new IOException("Mod 更新发布文件大小已变化: " + file);
        }
        if (published.fileKey() != null) {
            FileIdentity identity = compareFileIdentity(published.fileKey(), attributes.fileKey());
            if (identity == FileIdentity.MISMATCH) {
                throw new IOException("Mod 更新发布文件身份已变化: " + file);
            }
            if (identity == FileIdentity.UNKNOWN) {
                throw new IOException("无法可靠确认 Mod 更新发布文件身份: " + file);
            }
        } else if (published.identityLink() != null) {
            requireHardLinkIdentity(published.identityLink(), file);
        } else {
            throw new IOException("无法可靠确认 Mod 更新发布文件身份: " + file);
        }
        if (!HashVerifier.sha256(file).equals(published.sha256())) {
            throw new IOException("Mod 更新发布文件内容已变化: " + file);
        }
    }

    private static boolean rollbackModUpdate(
            ModUpdateSource source,
            Path backup,
            Path target,
            boolean inPlaceReplace,
            boolean targetPublished,
            boolean sourceDeleted,
            PublishedModFile published,
            Throwable failure
    ) {
        if (!targetPublished) {
            return true;
        }
        if (inPlaceReplace) {
            return restoreInPlaceTarget(target, backup, published, failure);
        }
        if (sourceDeleted) {
            if (Files.exists(source.path(), LinkOption.NOFOLLOW_LINKS)) {
                failure.addSuppressed(new IOException(
                        "回滚旧源位置已被其他文件占用: " + source.path()));
                return false;
            }
            try {
                AtomicFiles.createOnly(backup, source.path());
            } catch (IOException | RuntimeException e) {
                failure.addSuppressed(e);
                return false;
            }
        }
        return removePublishedTarget(target, published, failure);
    }

    private static boolean restoreInPlaceTarget(
            Path target, Path backup, PublishedModFile published, Throwable failure) {
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            try {
                AtomicFiles.createOnly(backup, target);
                return true;
            } catch (IOException | RuntimeException e) {
                failure.addSuppressed(e);
                return false;
            }
        }
        try {
            requirePublishedFileOwnership(target, published);
            AtomicFiles.replace(backup, target);
            return true;
        } catch (IOException | RuntimeException e) {
            failure.addSuppressed(e);
            return false;
        }
    }

    private static boolean removePublishedTarget(
            Path target, PublishedModFile published, Throwable failure) {
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            return true;
        }
        try {
            requirePublishedFileOwnership(target, published);
            Files.delete(target);
            return true;
        } catch (IOException | RuntimeException e) {
            failure.addSuppressed(e);
            return false;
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
        ContentFileResolver.enabledPath(modsDirectory, oldBase, "mod file");
        ContentFileResolver.disabledPath(modsDirectory, oldBase, "disabled mod file");
        ContentFileResolver.enabledPath(modsDirectory, newBase, "mod file");
        ContentFileResolver.disabledPath(modsDirectory, newBase, "disabled mod file");
        ModUpdateSource source = resolveUpdateSource(modsDirectory, oldBase);
        validateUpdateTarget(modsDirectory, oldBase, newBase);
        boolean wasDisabled = settingsService.disabledMods(normalizedGameDirectory, instance)
                .contains(oldBase) || source.disabled();
        Path target = wasDisabled
                ? ContentFileResolver.disabledPath(modsDirectory, newBase, "disabled mod file")
                : ContentFileResolver.enabledPath(modsDirectory, newBase, "mod file");
        validateTargetPath(source, target);
        token.throwIfCancelled();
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
            ModUpdateSource confirmed = verifyUpdateSourceUnchanged(
                    modsDirectory, oldBase, newBase, target, source);
            Path backup = backupUpdateSource(confirmed, staging.resolve("backup"));
            token.throwIfCancelled();
            verifyUpdateBackup(backup, source);
            PublishedModFile published = capturePublishedModFile(downloaded.path());
            token.throwIfCancelled();
            boolean inPlaceReplace = target.equals(confirmed.path());
            confirmed = verifyUpdateSourceUnchanged(
                    modsDirectory, oldBase, newBase, target, source);
            token.throwIfCancelled();

            boolean targetPublished = false;
            boolean sourceDeleted = false;
            try {
                if (inPlaceReplace) {
                    AtomicFiles.replace(downloaded.path(), target);
                    targetPublished = true;
                    published = confirmPublishedTarget(target, published);
                } else {
                    AtomicFiles.createOnly(downloaded.path(), target);
                    targetPublished = true;
                    published = confirmPublishedTarget(target, published);
                    Files.delete(confirmed.path());
                    sourceDeleted = true;
                }
                settingsService.replaceModState(
                        normalizedGameDirectory, instance, oldBase, newBase, wasDisabled);
            } catch (IOException | RuntimeException e) {
                cleanupStaging = rollbackModUpdate(
                        confirmed, backup, target, inPlaceReplace, targetPublished,
                        sourceDeleted, published, e);
                throw e;
            }

            return new DownloadedFile(target, latestFile);
        } finally {
            if (cleanupStaging) {
                deleteRecursivelyQuietly(staging);
            } else {
                LOGGER.warn("Mod 更新回滚未完成，保留 staging 以便人工恢复: {}，未恢复目标: {}",
                        staging, target);
            }
        }
    }

    public Path modsDirectory(Path gameDirectory, String instanceId,
                              VersionIsolationMode isolationMode) {
        return modService.modsDirectory(gameDirectory, instanceId, isolationMode);
    }
}
