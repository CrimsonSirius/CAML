package org.chs.camlauncher.backend.modpack;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.chs.camlauncher.backend.download.*;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.io.DownloadExecutor;
import org.chs.camlauncher.backend.download.model.DownloadItem;
import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.instance.install.InstallationCoordinator;
import org.chs.camlauncher.backend.instance.install.VersionDirectoryStage;
import org.chs.camlauncher.backend.instance.install.VersionInstaller;
import org.chs.camlauncher.backend.instance.name.InstanceNameRules;
import org.chs.camlauncher.backend.io.ArchiveExtractionGuard;
import org.chs.camlauncher.backend.io.AtomicFiles;
import org.chs.camlauncher.backend.io.SafeArchiveExtractor;
import org.chs.camlauncher.backend.io.SafePaths;
import org.chs.camlauncher.backend.loader.ExternalLoaderInstaller;
import org.chs.camlauncher.backend.loader.fabric.FabricInstaller;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.install.LoaderInstallDispatcher;
import org.chs.camlauncher.backend.loader.quilt.QuiltInstaller;
import org.chs.camlauncher.backend.mod.model.InstalledContent;
import org.chs.camlauncher.backend.mod.model.ModContentType;
import org.chs.camlauncher.backend.mod.model.ModDownloadResult;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.mod.source.CurseForgeClient;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * 将 Modrinth .mrpack 或 CurseForge ZIP 安装为新的完全隔离实例。
 */
public final class ModpackInstaller {
    private final LoaderInstallDispatcher dispatcher;
    private final FileDownloader fileDownloader;
    private final CurseForgeClient curseForge;
    private volatile LegacyDefaults legacyDefaults = LegacyDefaults.DEFAULTS;

    public ModpackInstaller(
            VersionInstaller versionInstaller,
            FabricInstaller fabricInstaller,
            QuiltInstaller quiltInstaller,
            ExternalLoaderInstaller externalLoaderInstaller,
            FileDownloader fileDownloader,
            URI manifestUri,
            Path manifestCacheFile
    ) {
        this(versionInstaller, fabricInstaller, quiltInstaller, externalLoaderInstaller,
                fileDownloader, new CurseForgeClient(), manifestUri, manifestCacheFile);
    }

    public ModpackInstaller(
            VersionInstaller versionInstaller,
            FabricInstaller fabricInstaller,
            QuiltInstaller quiltInstaller,
            ExternalLoaderInstaller externalLoaderInstaller,
            FileDownloader fileDownloader,
            CurseForgeClient curseForge,
            URI manifestUri,
            Path manifestCacheFile
    ) {
        this(new LoaderInstallDispatcher(versionInstaller, fabricInstaller, quiltInstaller,
                externalLoaderInstaller, Optional.empty(), manifestUri, manifestCacheFile),
                fileDownloader, curseForge);
    }

    public ModpackInstaller(LoaderInstallDispatcher dispatcher, FileDownloader fileDownloader,
                            CurseForgeClient curseForge) {
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
        this.fileDownloader = Objects.requireNonNull(fileDownloader, "fileDownloader");
        this.curseForge = Objects.requireNonNull(curseForge, "curseForge");
    }

    static void finalizeStagedVersion(
            Path versionDirectory, String stagedId, String finalId) throws IOException {
        Path stagedJson = SafePaths.resolveChild(
                versionDirectory, stagedId + ".json", "staged version json");
        if (!Files.isRegularFile(stagedJson)) {
            throw new IOException("整合包 staging 缺少版本 JSON: " + stagedJson);
        }

        JsonObject manifest;
        try {
            var parsed = JsonParser.parseString(Files.readString(stagedJson, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) {
                throw new IOException("整合包版本 JSON 不是对象: " + stagedJson);
            }
            manifest = parsed.getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("整合包版本 JSON 无法解析: " + stagedJson, e);
        }
        manifest.addProperty("id", finalId);
        var jar = manifest.get("jar");
        if (jar != null && jar.isJsonPrimitive() && stagedId.equals(jar.getAsString())) {
            manifest.addProperty("jar", finalId);
        }

        AtomicFiles.writeString(stagedJson, new Gson().toJson(manifest), StandardCharsets.UTF_8);
        Path finalJson = SafePaths.resolveChild(
                versionDirectory, finalId + ".json", "final version json");
        AtomicFiles.createOnly(stagedJson, finalJson);

        Path stagedJar = SafePaths.resolveChild(
                versionDirectory, stagedId + ".jar", "staged client jar");
        if (Files.isRegularFile(stagedJar)) {
            AtomicFiles.createOnly(stagedJar, SafePaths.resolveChild(
                    versionDirectory, finalId + ".jar", "final client jar"));
        }
    }

    private static String curseForgeDirectory(int classId) {
        for (ModContentType type : List.of(
                ModContentType.MOD, ModContentType.SHADER, ModContentType.RESOURCE_PACK)) {
            if (type.curseForgeClassId() == classId) {
                return type.directoryName();
            }
        }
        return null;
    }

    private static long parseLong(String value, long fallback) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static BackendException invalidFile(String name) {
        return new BackendException(BackendError.of("modpack.error.invalidFile", name));
    }

    private static BackendException invalidArchive(String displayName) {
        return new BackendException(BackendError.of("modpack.error.invalidArchive", displayName));
    }

    private static BackendException invalidArchive(String displayName, Throwable cause) {
        return new BackendException(BackendError.of("modpack.error.invalidArchive", displayName), cause);
    }

    public synchronized void setDownloadConcurrency(int downloadConcurrency) {
        int clamped = DownloadConcurrency.clamp(downloadConcurrency);
        LegacyDefaults current = legacyDefaults;
        this.legacyDefaults = new LegacyDefaults(clamped, current.archiveMaxEntries(),
                current.archiveMaxEntryBytes(), current.archiveMaxTotalBytes());
    }

    public synchronized void setArchiveExtractionLimits(int maxEntries, long maxEntryBytes,
                                                       long maxTotalBytes) {
        new ArchiveExtractionGuard(maxEntries, maxEntryBytes, maxTotalBytes);
        LegacyDefaults current = legacyDefaults;
        this.legacyDefaults = new LegacyDefaults(current.concurrency(), maxEntries,
                maxEntryBytes, maxTotalBytes);
    }

    public ModDownloadResult install(
            ModFile file,
            Path gameDirectory,
            String instanceName,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        LegacyDefaults defaults = legacyDefaults;
        return installInternal(file, gameDirectory, instanceName, null,
                defaults.newArchiveGuard(), defaults.concurrency(), listener, token);
    }

    public ModDownloadResult install(
            ModFile file,
            Path gameDirectory,
            String instanceName,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(snapshot, "snapshot");
        return installInternal(file, gameDirectory, instanceName, snapshot,
                snapshot.newArchiveGuard(), snapshot.concurrency(), listener, token);
    }

    private ModDownloadResult installInternal(
            ModFile file,
            Path gameDirectory,
            String instanceName,
            DownloadTaskSnapshot snapshot,
            ArchiveExtractionGuard extractionGuard,
            int concurrency,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Objects.requireNonNull(token, "token");
        token.throwIfCancelled();
        String instance = InstanceNameRules.validate(instanceName);
        Files.createDirectories(gameDirectory);

        Path archive = Files.createTempFile(gameDirectory, ".caml-modpack-", ".mrpack");
        String stagedInstance = ".caml-modpack-stage-" + UUID.randomUUID().toString().replace("-", "");
        Path stagedDirectory = gameDirectory.resolve("versions").resolve(stagedInstance);
        try {
            InstanceNameRules.ensureNewInstance(gameDirectory, instance);
            downloadArchive(file, archive, listener, token);
            token.throwIfCancelled();
            ModpackArchive archiveInfo = readArchive(
                    archive, file.fileName(), extractionGuard, token);
            InstallRequest request = ModpackInstallRequestMapper.map(
                    archiveInfo.dependencies(), stagedInstance, gameDirectory, file.fileName());
            String minecraft = request.gameVersion();
            token.throwIfCancelled();
            return InstallationCoordinator.withInstallLocks(
                    gameDirectory, List.of(instance, minecraft, stagedInstance),
                    libraryTransaction -> {
                InstanceNameRules.ensureNewInstance(gameDirectory, instance);
                try (VersionDirectoryStage stage = VersionDirectoryStage.adopt(
                             gameDirectory, instance, stagedDirectory)) {
                    LoaderInstallDispatcher.Result loader = snapshot == null
                            ? dispatcher.installStaged(
                                    request, listener, token, libraryTransaction)
                            : dispatcher.installStaged(
                                    request, snapshot, listener, token, libraryTransaction);
                    installContent(archive, stagedDirectory, archiveInfo, file, concurrency,
                            listener, token, extractionGuard);
                    token.throwIfCancelled();
                    libraryTransaction.materialize();
                    ExternalLoaderInstaller.verifyInstalledLibraries(
                            loader.loaderName(), loader.installed());
                    finalizeStagedVersion(stagedDirectory, stagedInstance, instance);
                    token.throwIfCancelled();
                    libraryTransaction.commit();
                    token.throwIfCancelled();
                    Path finalDirectory = stage.commitDirectory();
                    return new InstalledContent(finalDirectory, file);
                }
            });
        } finally {
            Files.deleteIfExists(archive);
        }
    }

    private void installContent(
            Path archive,
            Path instanceDirectory,
            ModpackArchive archiveInfo,
            ModFile file,
            int concurrency,
            DownloadListener listener,
            DownloadCancellationToken token,
            ArchiveExtractionGuard extractionGuard
    ) throws IOException, InterruptedException {
        token.throwIfCancelled();
        if (archiveInfo.modrinth() != null) {
            extractOverrides(archive, instanceDirectory, file.fileName(), extractionGuard, token);
            token.throwIfCancelled();
            downloadFiles(archiveInfo.modrinth(), instanceDirectory, file.fileName(), concurrency,
                    listener, token);
            token.throwIfCancelled();
            ModpackLayout.writeMarker(instanceDirectory, archiveInfo.modrinth(), file);
        } else {
            CurseForgeModpackManifest manifest = archiveInfo.curseForge();
            extractOverrides(archive, instanceDirectory, file.fileName(),
                    manifest.overrides() + "/", extractionGuard, token);
            token.throwIfCancelled();
            downloadCurseForgeFiles(manifest, instanceDirectory, concurrency, listener, token);
            token.throwIfCancelled();
            ModpackLayout.writeMarker(instanceDirectory, manifest, file);
        }
        token.throwIfCancelled();
    }

    private void downloadArchive(
            ModFile file,
            Path archive,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        if (!file.hasDownloadUri()) {
            throw new BackendException(BackendError.of(
                    "modpack.error.missingFileUrl", file.fileName()));
        }
        Map<String, String> headers = file.source() == ModSource.CURSEFORGE
                ? curseForge.downloadHeaders()
                : Map.of();
        DownloadIntegrity integrity = DownloadIntegrity.of(file.sha1(), file.md5());
        if (!integrity.hasAny()) {
            throw new BackendException(BackendError.of("mod.error.hashMissing", file.name()));
        }
        fileDownloader.download(
                integrity.downloadItem(file.name(), file.downloadUris(), archive,
                        file.size(), headers),
                listener,
                integrity.validator(file.name()),
                token
        );
    }

    private ModpackArchive readArchive(Path archive, String displayName,
                                       ArchiveExtractionGuard extractionGuard,
                                       DownloadCancellationToken token)
            throws IOException, InterruptedException {
        try {
            Optional<byte[]> modrinth = SafeArchiveExtractor.readEntry(
                    archive, "modrinth.index.json", extractionGuard, token);
            if (modrinth.isPresent()) {
                return new ModpackArchive(ModrinthModpackIndex.parse(
                        new String(modrinth.get(), StandardCharsets.UTF_8)), null);
            }
            Optional<byte[]> curseForge = SafeArchiveExtractor.readEntry(
                    archive, "manifest.json", extractionGuard, token);
            if (curseForge.isPresent()) {
                return new ModpackArchive(null, CurseForgeModpackManifest.parse(
                        new String(curseForge.get(), StandardCharsets.UTF_8)));
            }
            throw invalidArchive(displayName);
        } catch (BackendException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw invalidArchive(displayName, e);
        }
    }

    void extractOverrides(Path archive, Path instanceDirectory, String displayName,
                          ArchiveExtractionGuard extractionGuard,
                          DownloadCancellationToken token)
            throws IOException, InterruptedException {
        extractOverrides(archive, instanceDirectory, displayName,
                List.of("overrides/", "client-overrides/"), extractionGuard, token);
    }

    private void extractOverrides(Path archive, Path instanceDirectory, String displayName,
                                  String prefix,
                                  ArchiveExtractionGuard extractionGuard,
                                  DownloadCancellationToken token)
            throws IOException, InterruptedException {
        extractOverrides(archive, instanceDirectory, displayName,
                List.of(prefix, "client-overrides/"), extractionGuard, token);
    }

    private void extractOverrides(Path archive, Path instanceDirectory, String displayName,
                                  List<String> prefixes,
                                  ArchiveExtractionGuard extractionGuard,
                                  DownloadCancellationToken token)
            throws IOException, InterruptedException {
        token.throwIfCancelled();
        try {
            SafeArchiveExtractor.extractPrefixes(archive, instanceDirectory,
                    List.copyOf(new LinkedHashSet<>(prefixes)), extractionGuard, token);
        } catch (IOException | RuntimeException e) {
            throw invalidArchive(displayName, e);
        }
    }

    void downloadFiles(
            ModrinthModpackIndex index,
            Path instanceDirectory,
            String displayName,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        downloadFiles(index, instanceDirectory, displayName, legacyDefaults.concurrency(),
                listener, token);
    }

    void downloadFiles(
            ModrinthModpackIndex index,
            Path instanceDirectory,
            String displayName,
            int concurrency,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        token.throwIfCancelled();
        List<ResolvedModpackFile> resolved = new ArrayList<>();
        for (ModrinthModpackIndex.File file : index.files()) {
            if (file.clientUnsupported()) {
                continue;
            }
            if (file.downloads().isEmpty()) {
                throw new BackendException(BackendError.of(
                        "modpack.error.missingFileUrl", file.path()));
            }
            DownloadIntegrity integrity = DownloadIntegrity.of(file.sha1(), null);
            if (!integrity.hasSha1() || file.size() <= 0) {
                throw new BackendException(BackendError.of(
                        "modpack.error.invalidFile", file.path()));
            }
            Path target;
            try {
                target = SafePaths.resolveUnder(instanceDirectory, file.path(), "modpack file");
            } catch (IllegalArgumentException e) {
                throw new BackendException(BackendError.of(
                        "modpack.error.invalidFile", file.path()), e);
            }
            resolved.add(new ResolvedModpackFile(
                    target, file.path(), file.downloads(), integrity, file.size(), Map.of()));
        }
        downloadResolvedFiles(resolved, concurrency, listener, token);
    }

    void downloadCurseForgeFiles(
            CurseForgeModpackManifest manifest,
            Path instanceDirectory,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        downloadCurseForgeFiles(manifest, instanceDirectory, legacyDefaults.concurrency(),
                listener, token);
    }

    void downloadCurseForgeFiles(
            CurseForgeModpackManifest manifest,
            Path instanceDirectory,
            int concurrency,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        token.throwIfCancelled();
        List<CurseForgeModpackManifest.File> required = manifest.files().stream()
                .filter(CurseForgeModpackManifest.File::required)
                .toList();
        if (required.isEmpty()) {
            return;
        }

        List<Long> fileIds = required.stream()
                .map(CurseForgeModpackManifest.File::fileId)
                .filter(fileId -> fileId > 0)
                .toList();
        Map<Long, ModFile> files = curseForge.filesByIds(fileIds);
        List<Long> modIds = new ArrayList<>();
        required.stream()
                .map(CurseForgeModpackManifest.File::projectId)
                .filter(projectId -> projectId > 0)
                .forEach(modIds::add);
        for (ModFile file : files.values()) {
            long modId = parseLong(file.projectId(), 0L);
            if (modId > 0) {
                modIds.add(modId);
            }
        }
        Map<Long, Integer> classIds = curseForge.classIdsByModIds(modIds);

        List<ResolvedModpackFile> resolved = new ArrayList<>();
        Map<String, String> headers = curseForge.downloadHeaders();
        for (CurseForgeModpackManifest.File reference : required) {
            if (reference.fileId() <= 0) {
                throw invalidFile(Long.toString(reference.fileId()));
            }
            ModFile modFile = files.get(reference.fileId());
            if (modFile == null) {
                throw invalidFile(Long.toString(reference.fileId()));
            }
            long modId = reference.projectId() > 0
                    ? reference.projectId()
                    : parseLong(modFile.projectId(), 0L);
            String directory = curseForgeDirectory(classIds.getOrDefault(modId, -1));
            if (directory == null) {
                throw invalidFile(modFile.fileName());
            }
            if (!modFile.hasDownloadUri()) {
                throw new BackendException(BackendError.of(
                        "modpack.error.missingFileUrl", modFile.name()));
            }
            DownloadIntegrity integrity = DownloadIntegrity.of(modFile.sha1(), modFile.md5());
            if (!integrity.hasAny() || modFile.size() <= 0) {
                throw invalidFile(modFile.fileName());
            }
            Path target;
            try {
                target = SafePaths.resolveUnder(instanceDirectory,
                        directory + "/" + modFile.fileName(), "modpack file");
            } catch (IllegalArgumentException e) {
                throw new BackendException(BackendError.of(
                        "modpack.error.invalidFile", modFile.fileName()), e);
            }
            resolved.add(new ResolvedModpackFile(
                    target, modFile.fileName(), modFile.downloadUris(), integrity,
                    modFile.size(), headers));
        }

        downloadResolvedFiles(resolved, concurrency, listener, token);
    }

    private void downloadResolvedFiles(List<ResolvedModpackFile> files,
                                       int concurrency,
                                       DownloadListener listener,
                                       DownloadCancellationToken token)
            throws IOException, InterruptedException {
        token.throwIfCancelled();
        List<DownloadItem> items = new ArrayList<>(files.size());
        Map<Path, ResolvedModpackFile> byDestination = new HashMap<>();
        Set<Path> destinations = new HashSet<>();
        for (ResolvedModpackFile file : files) {
            if (!destinations.add(file.destination()) || Files.exists(file.destination())) {
                throw invalidFile(file.displayName());
            }
            items.add(file.downloadItem());
            byDestination.put(file.destination(), file);
        }
        DownloadExecutor.download(items, concurrency, listener,
                (item, progress) -> fileDownloader.download(item, progress,
                        byDestination.get(item.destination()).integrity().validator(item.label()),
                        token), token);
        token.throwIfCancelled();
    }

    private record ModpackArchive(
            ModrinthModpackIndex modrinth,
            CurseForgeModpackManifest curseForge
    ) {
        Map<String, String> dependencies() {
            return modrinth != null ? modrinth.dependencies() : curseForge.dependencies();
        }
    }

    private record LegacyDefaults(int concurrency, int archiveMaxEntries,
                                  long archiveMaxEntryBytes, long archiveMaxTotalBytes) {
        private static final LegacyDefaults DEFAULTS = new LegacyDefaults(
                DownloadConcurrency.DEFAULT,
                ArchiveExtractionGuard.DEFAULT_MAX_ENTRIES,
                ArchiveExtractionGuard.DEFAULT_MAX_ENTRY_BYTES,
                ArchiveExtractionGuard.DEFAULT_MAX_TOTAL_BYTES);

        private ArchiveExtractionGuard newArchiveGuard() {
            return new ArchiveExtractionGuard(
                    archiveMaxEntries, archiveMaxEntryBytes, archiveMaxTotalBytes);
        }
    }
}
