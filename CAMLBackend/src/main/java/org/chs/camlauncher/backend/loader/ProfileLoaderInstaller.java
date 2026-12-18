package org.chs.camlauncher.backend.loader;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadStage;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.io.DownloadExecutor;
import org.chs.camlauncher.backend.download.model.DownloadItem;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.install.InstanceInstallLock;
import org.chs.camlauncher.backend.instance.install.InstallationCoordinator;
import org.chs.camlauncher.backend.instance.install.SharedLibraryReadLease;
import org.chs.camlauncher.backend.instance.install.SharedLibraryTransaction;
import org.chs.camlauncher.backend.instance.install.VersionDirectoryStage;
import org.chs.camlauncher.backend.instance.install.VersionInstaller;
import org.chs.camlauncher.backend.instance.name.InstanceNameRules;
import org.chs.camlauncher.backend.io.AtomicFiles;
import org.chs.camlauncher.backend.io.SafePaths;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Fabric/Quilt 这类“下载 profile JSON 后安装”的加载器共用安装编排。
 */
public final class ProfileLoaderInstaller {
    private final VersionInstaller versionInstaller;
    private final FileDownloader fileDownloader;
    private final URI manifestUri;
    private final Path manifestCacheFile;
    private final DownloadSourceProvider sourceProvider;
    private final String loaderName;
    private final String stagePrefix;
    private final String apiLabel;
    private final LoaderProfileSource legacyProfileSource;
    private final SnapshotLoaderProfileSource profileSource;

    public ProfileLoaderInstaller(
            VersionInstaller versionInstaller,
            FileDownloader fileDownloader,
            URI manifestUri,
            Path manifestCacheFile,
            DownloadSourceProvider sourceProvider,
            String loaderName,
            String stagePrefix,
            String apiLabel,
            LoaderProfileSource profileSource
    ) {
        this(versionInstaller, fileDownloader, manifestUri, manifestCacheFile, sourceProvider,
                loaderName, stagePrefix, apiLabel, profileSource, adapt(profileSource));
    }

    public static ProfileLoaderInstaller withSnapshotSource(
            VersionInstaller versionInstaller,
            FileDownloader fileDownloader,
            URI manifestUri,
            Path manifestCacheFile,
            DownloadSourceProvider sourceProvider,
            String loaderName,
            String stagePrefix,
            String apiLabel,
            SnapshotLoaderProfileSource profileSource
    ) {
        return new ProfileLoaderInstaller(versionInstaller, fileDownloader, manifestUri,
                manifestCacheFile, sourceProvider, loaderName, stagePrefix, apiLabel,
                null, profileSource);
    }

    public static ProfileLoaderInstaller withSnapshotSource(
            VersionInstaller versionInstaller,
            FileDownloader fileDownloader,
            URI manifestUri,
            Path manifestCacheFile,
            DownloadSourceProvider sourceProvider,
            String loaderName,
            String stagePrefix,
            String apiLabel,
            LoaderProfileSource legacyProfileSource,
            SnapshotLoaderProfileSource profileSource
    ) {
        return new ProfileLoaderInstaller(versionInstaller, fileDownloader, manifestUri,
                manifestCacheFile, sourceProvider, loaderName, stagePrefix, apiLabel,
                legacyProfileSource, profileSource);
    }

    private ProfileLoaderInstaller(
            VersionInstaller versionInstaller,
            FileDownloader fileDownloader,
            URI manifestUri,
            Path manifestCacheFile,
            DownloadSourceProvider sourceProvider,
            String loaderName,
            String stagePrefix,
            String apiLabel,
            LoaderProfileSource legacyProfileSource,
            SnapshotLoaderProfileSource profileSource
    ) {
        this.versionInstaller = Objects.requireNonNull(versionInstaller, "versionInstaller");
        this.fileDownloader = Objects.requireNonNull(fileDownloader, "fileDownloader");
        this.manifestUri = Objects.requireNonNull(manifestUri, "manifestUri");
        this.manifestCacheFile = Objects.requireNonNull(manifestCacheFile, "manifestCacheFile");
        this.sourceProvider = Objects.requireNonNull(sourceProvider, "sourceProvider");
        this.loaderName = Objects.requireNonNull(loaderName, "loaderName");
        this.stagePrefix = Objects.requireNonNull(stagePrefix, "stagePrefix");
        this.apiLabel = Objects.requireNonNull(apiLabel, "apiLabel");
        this.legacyProfileSource = legacyProfileSource;
        this.profileSource = Objects.requireNonNull(profileSource, "profileSource");
    }

    @FunctionalInterface
    public interface LoaderProfileSource {
        String fetchLoaderProfile(String gameVersion, String loaderVersion)
                throws IOException, InterruptedException;
    }

    @FunctionalInterface
    public interface SnapshotLoaderProfileSource {
        String fetchLoaderProfile(String gameVersion, String loaderVersion,
                                  DownloadSourceSnapshot sources)
                throws IOException, InterruptedException;
    }

    private static SnapshotLoaderProfileSource adapt(LoaderProfileSource source) {
        Objects.requireNonNull(source, "profileSource");
        return (gameVersion, loaderVersion, sources) ->
                source.fetchLoaderProfile(gameVersion, loaderVersion);
    }

    private record LoaderExecution(DownloadTaskSnapshot snapshot, DownloadSourceSnapshot legacySources) {
        private static LoaderExecution explicit(DownloadTaskSnapshot snapshot) {
            return new LoaderExecution(Objects.requireNonNull(snapshot, "snapshot"), null);
        }

        private static LoaderExecution legacy(DownloadSourceSnapshot sources) {
            return new LoaderExecution(null, Objects.requireNonNull(sources, "sources"));
        }

        private boolean explicit() {
            return snapshot != null;
        }

        private DownloadSourceSnapshot sources() {
            return snapshot == null ? legacySources : snapshot.sources();
        }
    }

    private static void copyIfDifferent(Path source, Path target) throws IOException {
        if (Files.isRegularFile(target)
                && Files.size(source) == Files.size(target)
                && Files.mismatch(source, target) == -1) {
            return;
        }
        AtomicFiles.copyReplacing(source, target);
    }

    private static void deleteRecursively(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted((left, right) -> right.compareTo(left)).toList()) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 保留原始安装异常。
                }
            }
        } catch (IOException ignored) {
            // 保留原始安装异常。
        }
    }

    public void setSources(List<DownloadSource> sources) {
        sourceProvider.replaceSources(sources);
    }

    public InstalledVersion install(
            String gameVersion,
            String instanceId,
            String loaderVersion,
            LoaderApiVersion apiVersion,
            Path gameDirectory,
            DownloadListener listener
    ) throws IOException, InterruptedException {
        return install(gameVersion, instanceId, loaderVersion, apiVersion, gameDirectory, listener,
                new DownloadCancellationToken());
    }

    public InstalledVersion install(
            String gameVersion,
            String instanceId,
            String loaderVersion,
            LoaderApiVersion apiVersion,
            Path gameDirectory,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        String normalizedInstanceId = InstanceNameRules.validate(instanceId);
        DownloadSourceSnapshot legacySources = sourceProvider.snapshot();
        return InstallationCoordinator.withInstallLocks(
                gameDirectory, List.of(normalizedInstanceId, gameVersion), libraryTransaction ->
                        installLocked(
                                gameVersion, normalizedInstanceId, loaderVersion, apiVersion,
                                gameDirectory, LoaderExecution.legacy(legacySources),
                                listener, token, libraryTransaction, true));
    }

    public InstalledVersion install(
            String gameVersion,
            String instanceId,
            String loaderVersion,
            LoaderApiVersion apiVersion,
            Path gameDirectory,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener
    ) throws IOException, InterruptedException {
        return install(gameVersion, instanceId, loaderVersion, apiVersion, gameDirectory,
                snapshot, listener, new DownloadCancellationToken());
    }

    public InstalledVersion install(
            String gameVersion,
            String instanceId,
            String loaderVersion,
            LoaderApiVersion apiVersion,
            Path gameDirectory,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(snapshot, "snapshot");
        String normalizedInstanceId = InstanceNameRules.validate(instanceId);
        LoaderExecution execution = LoaderExecution.explicit(snapshot);
        return InstallationCoordinator.withInstallLocks(
                gameDirectory, List.of(normalizedInstanceId, gameVersion), libraryTransaction ->
                        installLocked(
                                gameVersion, normalizedInstanceId, loaderVersion, apiVersion,
                                gameDirectory, execution, listener, token, libraryTransaction, true));
    }

    /**
     * 把 loader 库变更纳入调用方事务；调用方负责最终 commit/rollback。
     */
    public InstalledVersion install(
            String gameVersion,
            String instanceId,
            String loaderVersion,
            LoaderApiVersion apiVersion,
            Path gameDirectory,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(libraryTransaction, "libraryTransaction");
        String normalizedInstanceId = InstanceNameRules.validate(instanceId);
        requireOrderedLocks(gameDirectory, normalizedInstanceId, gameVersion);
        DownloadSourceSnapshot legacySources = sourceProvider.snapshot();
        return InstallationCoordinator.withInstance(gameDirectory, normalizedInstanceId,
                () -> installLocked(gameVersion, normalizedInstanceId, loaderVersion, apiVersion,
                        gameDirectory, LoaderExecution.legacy(legacySources),
                        listener, token, libraryTransaction, false));
    }

    public InstalledVersion install(
            String gameVersion,
            String instanceId,
            String loaderVersion,
            LoaderApiVersion apiVersion,
            Path gameDirectory,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(libraryTransaction, "libraryTransaction");
        String normalizedInstanceId = InstanceNameRules.validate(instanceId);
        requireOrderedLocks(gameDirectory, normalizedInstanceId, gameVersion);
        return InstallationCoordinator.withInstance(gameDirectory, normalizedInstanceId,
                () -> installLocked(gameVersion, normalizedInstanceId, loaderVersion, apiVersion,
                        gameDirectory, LoaderExecution.explicit(snapshot),
                        listener, token, libraryTransaction, false));
    }

    private void requireOrderedLocks(Path gameDirectory, String instanceId,
                                     String gameVersion) {
        if (!InstanceInstallLock.isHeldByCurrentThread(gameDirectory, instanceId)
                || !InstanceInstallLock.isHeldByCurrentThread(gameDirectory, gameVersion)) {
            throw new IllegalStateException(loaderName + " 安装必须按协调器顺序持有实例锁");
        }
    }

    private InstalledVersion installLocked(
            String gameVersion,
            String normalizedInstanceId,
            String loaderVersion,
            LoaderApiVersion apiVersion,
            Path gameDirectory,
            LoaderExecution execution,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction,
            boolean commitLibraryTransaction
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(libraryTransaction, "libraryTransaction");
        token.throwIfCancelled();
        Objects.requireNonNull(gameVersion, "gameVersion");
        Objects.requireNonNull(loaderVersion, "loaderVersion");
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        if (normalizedInstanceId.equals(gameVersion)) {
            throw new IllegalArgumentException("安装 " + loaderName + " 时实例名不能与游戏版本号相同");
        }
        Path targetVersionDirectory = SafePaths.resolveChild(
                gameDirectory.resolve("versions"), normalizedInstanceId, "version id");
        boolean versionCommitted = false;
        DownloadSourceSnapshot sources = execution.sources();
        try {
            InstanceNameRules.ensureNewInstance(gameDirectory, normalizedInstanceId);
            if (execution.explicit()) {
                versionInstaller.install(
                        gameVersion,
                        gameVersion,
                        gameDirectory,
                        manifestUri,
                        manifestCacheFile,
                        execution.snapshot(),
                        listener,
                        token
                );
            } else {
                versionInstaller.install(
                        gameVersion,
                        gameVersion,
                        gameDirectory,
                        manifestUri,
                        manifestCacheFile,
                        listener,
                        token
                );
            }

            DownloadListener.notifyStage(listener,
                    DownloadStage.of(stagePrefix + ".config.fetch"));
            token.throwIfCancelled();
            String profileJson;
            if (!execution.explicit() && legacyProfileSource != null) {
                profileJson = legacyProfileSource.fetchLoaderProfile(gameVersion, loaderVersion);
            } else {
                profileJson = profileSource.fetchLoaderProfile(
                        gameVersion, loaderVersion, sources);
            }
            DownloadListener.notifyStage(listener,
                    DownloadStage.of(stagePrefix + ".loader.install"));
            try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                    gameDirectory, normalizedInstanceId)) {
                InstalledVersion installed;
                Path apiFile = null;
                try (SharedLibraryReadLease ignored = SharedLibraryReadLease.acquire(
                        gameDirectory.resolve("libraries"))) {
                    if (execution.explicit()) {
                        installed = versionInstaller.installProfileInto(
                                normalizedInstanceId,
                                gameDirectory,
                                stage.directory(),
                                profileJson,
                                execution.snapshot(),
                                listener,
                                token,
                                libraryTransaction
                        );
                    } else {
                        installed = versionInstaller.installProfileInto(
                                normalizedInstanceId,
                                gameDirectory,
                                stage.directory(),
                                profileJson,
                                listener,
                                token,
                                libraryTransaction
                        );
                    }
                    if (apiVersion != null) {
                        DownloadListener.notifyStage(
                                listener, DownloadStage.of(stagePrefix + ".api.download"));
                        apiFile = downloadApi(apiVersion, stage.directory().resolve("mods"),
                                sources, listener, token);
                    }
                }

                if (commitLibraryTransaction) {
                    libraryTransaction.materialize();
                    DownloadListener.notifyStage(listener,
                            DownloadStage.of(stagePrefix + ".verify"));
                    ExternalLoaderInstaller.verifyInstalledLibraries(loaderName, installed);
                    token.throwIfCancelled();
                    libraryTransaction.commit();
                }
                installed = stage.commit(installed);
                versionCommitted = true;

                if (apiFile != null) {
                    Path rootMods = gameDirectory.resolve("mods");
                    Path rootApiFile = SafePaths.resolveChild(
                            rootMods, apiFile.getFileName().toString(), apiLabel + " file");
                    Path installedApiFile = installed.versionDirectory().resolve("mods")
                            .resolve(apiFile.getFileName().toString());
                    copyIfDifferent(installedApiFile, rootApiFile);
                }
                return installed;
            }
        } catch (IOException | RuntimeException | InterruptedException e) {
            if (versionCommitted) {
                deleteRecursively(targetVersionDirectory);
            }
            throw e;
        }
    }

    private Path downloadApi(LoaderApiVersion apiVersion, Path modsDirectory,
                             DownloadSourceSnapshot sources, DownloadListener listener,
                             DownloadCancellationToken token)
            throws IOException, InterruptedException {
        token.throwIfCancelled();
        String filename;
        try {
            filename = Path.of(apiVersion.filename()).getFileName().toString();
        } catch (InvalidPathException e) {
            throw new IOException(apiLabel + " 文件名无效: " + apiVersion.filename(), e);
        }

        Path normalizedMods = modsDirectory.toAbsolutePath().normalize();
        Path destination = normalizedMods.resolve(filename).normalize();
        if (!destination.startsWith(normalizedMods)) {
            throw new IOException(apiLabel + " 文件名越界: " + apiVersion.filename());
        }

        DownloadExecutor.downloadSingle(new DownloadItem(
                        apiVersion.name(),
                        sources.candidates(apiVersion.downloadUri()),
                        destination,
                        apiVersion.sha1(),
                        apiVersion.size()
                ),
                listener,
                (item, itemListener) -> fileDownloader.download(item, itemListener, null, token),
                token);
        return destination;
    }
}
