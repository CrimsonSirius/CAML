package org.chs.camlauncher.backend.loader;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.download.*;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.download.source.SourceAwareHttpClient;
import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.install.InstanceInstallLock;
import org.chs.camlauncher.backend.instance.install.InstallationCoordinator;
import org.chs.camlauncher.backend.instance.install.SharedLibraryReadLease;
import org.chs.camlauncher.backend.instance.install.SharedLibraryTransaction;
import org.chs.camlauncher.backend.instance.install.VersionDirectoryStage;
import org.chs.camlauncher.backend.instance.install.VersionInstaller;
import org.chs.camlauncher.backend.instance.name.InstanceNameRules;
import org.chs.camlauncher.backend.io.SafePaths;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.runtime.advisor.JavaVersionAdvisor;
import org.chs.camlauncher.backend.runtime.advisor.JavaRuntimeSelector;
import org.chs.camlauncher.backend.runtime.locator.JavaLocator;
import org.chs.camlauncher.backend.runtime.model.JavaRequirement;
import org.chs.camlauncher.backend.runtime.model.JavaRuntime;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 调用 Forge/NeoForge 官方 installer 的 headless client 安装。
 */
public final class ExternalLoaderInstaller {
    private static final Logger LOGGER = LogManager.getLogger(ExternalLoaderInstaller.class);
    private static final int INSTALL_ATTEMPTS = 2;
    private static final Duration INSTALLER_LIBRARY_RETRY_DELAY = Duration.ofSeconds(5);
    private static final Pattern SHA1_PATTERN = Pattern.compile("\\b[0-9a-fA-F]{40}\\b");

    private final VersionInstaller versionInstaller;
    private final JavaLocator javaLocator;
    private final FileDownloader fileDownloader;
    private final MetadataService metadata;
    private final URI manifestUri;
    private final Path manifestCacheFile;
    private final InstallerApprovalService approvalService;
    private final Duration installerLibraryRetryDelay;
    private final DownloadSourceProvider sourceProvider;
    private final SourceAwareHttpClient shaClient;
    private volatile LegacyDefaults legacyDefaults = LegacyDefaults.DEFAULTS;

    private record LegacyDefaults(int concurrency) {
        private static final LegacyDefaults DEFAULTS =
                new LegacyDefaults(DownloadConcurrency.DEFAULT);
    }

    public ExternalLoaderInstaller(
            VersionInstaller versionInstaller,
            JavaLocator javaLocator,
            FileDownloader fileDownloader,
            MetadataService metadata,
            URI manifestUri,
            Path manifestCacheFile,
            InstallerApprovalService approvalService
    ) {
        this(versionInstaller, javaLocator, fileDownloader, metadata, manifestUri,
                manifestCacheFile, approvalService, INSTALLER_LIBRARY_RETRY_DELAY,
                DownloadSourceProvider.defaults());
    }

    public ExternalLoaderInstaller(
            VersionInstaller versionInstaller,
            JavaLocator javaLocator,
            FileDownloader fileDownloader,
            MetadataService metadata,
            URI manifestUri,
            Path manifestCacheFile,
            InstallerApprovalService approvalService,
            DownloadSourceProvider sourceProvider
    ) {
        this(versionInstaller, javaLocator, fileDownloader, metadata, manifestUri,
                manifestCacheFile, approvalService, INSTALLER_LIBRARY_RETRY_DELAY, sourceProvider);
    }

    ExternalLoaderInstaller(
            VersionInstaller versionInstaller,
            JavaLocator javaLocator,
            FileDownloader fileDownloader,
            MetadataService metadata,
            URI manifestUri,
            Path manifestCacheFile,
            InstallerApprovalService approvalService,
            Duration installerLibraryRetryDelay
    ) {
        this(versionInstaller, javaLocator, fileDownloader, metadata, manifestUri,
                manifestCacheFile, approvalService, installerLibraryRetryDelay,
                DownloadSourceProvider.defaults());
    }

    ExternalLoaderInstaller(
            VersionInstaller versionInstaller,
            JavaLocator javaLocator,
            FileDownloader fileDownloader,
            MetadataService metadata,
            URI manifestUri,
            Path manifestCacheFile,
            InstallerApprovalService approvalService,
            Duration installerLibraryRetryDelay,
            DownloadSourceProvider sourceProvider
    ) {
        this.versionInstaller = Objects.requireNonNull(versionInstaller, "versionInstaller");
        this.javaLocator = Objects.requireNonNull(javaLocator, "javaLocator");
        this.fileDownloader = Objects.requireNonNull(fileDownloader, "fileDownloader");
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        this.manifestUri = Objects.requireNonNull(manifestUri, "manifestUri");
        this.manifestCacheFile = Objects.requireNonNull(manifestCacheFile, "manifestCacheFile");
        this.approvalService = Objects.requireNonNull(approvalService, "approvalService");
        this.sourceProvider = Objects.requireNonNull(sourceProvider, "sourceProvider");
        this.shaClient = new SourceAwareHttpClient(defaultClient(), sourceProvider);
        this.installerLibraryRetryDelay = Objects.requireNonNull(
                installerLibraryRetryDelay, "installerLibraryRetryDelay");
        if (installerLibraryRetryDelay.isZero() || installerLibraryRetryDelay.isNegative()) {
            throw new IllegalArgumentException("installerLibraryRetryDelay must be positive");
        }
    }

    /**
     * 校验最终安装结果中的库文件是否存在。
     */
    public static void verifyInstalledLibraries(String loaderName, InstalledVersion installed)
            throws IOException {
        InstalledLoaderVerifier.verifyInstalledLibraries(loaderName, installed);
    }

    private static HttpClient defaultClient() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_2)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    public void setSources(List<DownloadSource> sources) {
        sourceProvider.replaceSources(sources);
    }

    public void setDownloadConcurrency(int downloadConcurrency) {
        this.legacyDefaults = new LegacyDefaults(
                DownloadConcurrency.clamp(downloadConcurrency));
    }

    private InstallExecution legacyExecution() {
        return InstallExecution.legacy(sourceProvider.snapshot(), legacyDefaults.concurrency());
    }

    private record InstallExecution(DownloadTaskSnapshot explicitSnapshot,
                                    DownloadSourceSnapshot legacySources,
                                    int legacyConcurrency) {
        private static InstallExecution explicit(DownloadTaskSnapshot snapshot) {
            return new InstallExecution(Objects.requireNonNull(snapshot, "snapshot"), null, 0);
        }

        private static InstallExecution legacy(DownloadSourceSnapshot sources, int concurrency) {
            return new InstallExecution(null, Objects.requireNonNull(sources, "sources"),
                    DownloadConcurrency.clamp(concurrency));
        }

        private boolean explicit() {
            return explicitSnapshot != null;
        }

        private DownloadTaskSnapshot snapshot() {
            return explicitSnapshot;
        }

        private DownloadSourceSnapshot sources() {
            return explicitSnapshot == null ? legacySources : explicitSnapshot.sources();
        }

        private int concurrency() {
            return explicitSnapshot == null ? legacyConcurrency : explicitSnapshot.concurrency();
        }
    }

    public InstalledVersion install(
            String loaderName,
            String gameVersion,
            String instanceId,
            URI installerUri,
            Path gameDirectory,
            DownloadListener listener
    ) throws IOException, InterruptedException {
        return install(loaderName, gameVersion, instanceId, installerUri, gameDirectory, listener,
                new DownloadCancellationToken());
    }

    public InstalledVersion install(
            String loaderName,
            String gameVersion,
            String instanceId,
            URI installerUri,
            Path gameDirectory,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener
    ) throws IOException, InterruptedException {
        return install(loaderName, gameVersion, instanceId, installerUri, gameDirectory,
                snapshot, listener, new DownloadCancellationToken());
    }

    public InstalledVersion install(
            String loaderName,
            String gameVersion,
            String instanceId,
            URI installerUri,
            Path gameDirectory,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        return installWithExecution(loaderName, gameVersion, instanceId, installerUri,
                gameDirectory, legacyExecution(), listener, token);
    }

    public InstalledVersion install(
            String loaderName,
            String gameVersion,
            String instanceId,
            URI installerUri,
            Path gameDirectory,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(snapshot, "snapshot");
        return installWithExecution(loaderName, gameVersion, instanceId, installerUri,
                gameDirectory, InstallExecution.explicit(snapshot), listener, token);
    }

    private InstalledVersion installWithExecution(
            String loaderName,
            String gameVersion,
            String instanceId,
            URI installerUri,
            Path gameDirectory,
            InstallExecution execution,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        PreparedInstall prepared = prepareInstall(
                loaderName, gameVersion, instanceId, installerUri, gameDirectory, execution, token);
        return InstallationCoordinator.withInstallLocks(
                gameDirectory, List.of(prepared.instanceId(), prepared.gameVersion()),
                libraryTransaction -> {
                    try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                            gameDirectory, prepared.instanceId())) {
                        InstalledVersion installed = installIntoLocked(
                                prepared, gameDirectory, stage, execution, listener, token,
                                libraryTransaction);
                        DownloadListener.notifyStage(listener,
                                DownloadStage.of("loader.verify", prepared.loaderName()));
                        libraryTransaction.materialize();
                        InstalledLoaderVerifier.verifyInstalledLibraries(
                                prepared.loaderName(), installed);
                        libraryTransaction.commit();
                        return stage.commit(installed);
                    }
                });
    }

    /**
     * 把共享库变更纳入调用方事务；调用方负责最终 commit/rollback。
     */
    public InstalledVersion install(
            String loaderName,
            String gameVersion,
            String instanceId,
            URI installerUri,
            Path gameDirectory,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        return installWithTransaction(loaderName, gameVersion, instanceId, installerUri,
                gameDirectory, legacyExecution(), listener, token, libraryTransaction);
    }

    public InstalledVersion install(
            String loaderName,
            String gameVersion,
            String instanceId,
            URI installerUri,
            Path gameDirectory,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(snapshot, "snapshot");
        return installWithTransaction(loaderName, gameVersion, instanceId, installerUri,
                gameDirectory, InstallExecution.explicit(snapshot), listener, token,
                libraryTransaction);
    }

    private InstalledVersion installWithTransaction(
            String loaderName,
            String gameVersion,
            String instanceId,
            URI installerUri,
            Path gameDirectory,
            InstallExecution execution,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        PreparedInstall prepared = prepareInstall(
                loaderName, gameVersion, instanceId, installerUri, gameDirectory, execution, token);
        Objects.requireNonNull(libraryTransaction, "libraryTransaction");
        requireActiveTransaction(gameDirectory, libraryTransaction);
        requireOrderedLocks(gameDirectory, prepared.instanceId(), prepared.gameVersion());
        return InstallationCoordinator.withInstance(gameDirectory, prepared.instanceId(), () -> {
            try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                    gameDirectory, prepared.instanceId())) {
                InstalledVersion installed = installIntoLocked(
                        prepared, gameDirectory, stage, execution, listener, token,
                        libraryTransaction);
                return stage.commit(installed);
            }
        });
    }

    /**
     * 在调用方已持有的实例锁/共享库事务中安装到给定 staging，不发布最终版本目录。
     */
    public InstalledVersion installInto(
            String loaderName,
            String gameVersion,
            String instanceId,
            URI installerUri,
            Path gameDirectory,
            VersionDirectoryStage versionStage,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        return installIntoWithExecution(loaderName, gameVersion, instanceId, installerUri,
                gameDirectory, versionStage, legacyExecution(), listener, token, libraryTransaction);
    }

    public InstalledVersion installInto(
            String loaderName,
            String gameVersion,
            String instanceId,
            URI installerUri,
            Path gameDirectory,
            VersionDirectoryStage versionStage,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(snapshot, "snapshot");
        return installIntoWithExecution(loaderName, gameVersion, instanceId, installerUri,
                gameDirectory, versionStage, InstallExecution.explicit(snapshot), listener, token,
                libraryTransaction);
    }

    private InstalledVersion installIntoWithExecution(
            String loaderName,
            String gameVersion,
            String instanceId,
            URI installerUri,
            Path gameDirectory,
            VersionDirectoryStage versionStage,
            InstallExecution execution,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(versionStage, "versionStage");
        Objects.requireNonNull(libraryTransaction, "libraryTransaction");
        token.throwIfCancelled();
        Objects.requireNonNull(loaderName, "loaderName");
        Objects.requireNonNull(gameVersion, "gameVersion");
        Objects.requireNonNull(installerUri, "installerUri");
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        String normalizedInstanceId = InstanceNameRules.validate(instanceId);
        if (normalizedInstanceId.equals(gameVersion)) {
            throw new IllegalArgumentException(
                    "安装 " + loaderName + " 时实例名不能与游戏版本号相同");
        }
        requireActiveTransaction(gameDirectory, libraryTransaction);
        requireOrderedLocks(gameDirectory, normalizedInstanceId, gameVersion);
        InstanceNameRules.ensureNewInstance(gameDirectory, normalizedInstanceId);
        String installerSha1 = resolveSha1(installerUri, execution.sources());
        if (installerSha1 == null && !approvalService.requireApproval(
                new UnverifiedInstaller(loaderName, installerUri), token)) {
            throw new BackendException(BackendError.of(
                    "loader.installer.unverifiedRejected", loaderName));
        }
        PreparedInstall prepared = new PreparedInstall(
                loaderName, gameVersion, normalizedInstanceId, installerUri, installerSha1);
        return installIntoLocked(prepared, gameDirectory, versionStage, execution, listener,
                token, libraryTransaction);
    }

    private PreparedInstall prepareInstall(
            String loaderName,
            String gameVersion,
            String instanceId,
            URI installerUri,
            Path gameDirectory,
            InstallExecution execution,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(token, "token");
        token.throwIfCancelled();
        Objects.requireNonNull(loaderName, "loaderName");
        Objects.requireNonNull(gameVersion, "gameVersion");
        Objects.requireNonNull(installerUri, "installerUri");
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        String normalizedInstanceId = InstanceNameRules.validate(instanceId);
        if (normalizedInstanceId.equals(gameVersion)) {
            throw new IllegalArgumentException(
                    "安装 " + loaderName + " 时实例名不能与游戏版本号相同");
        }
        String installerSha1 = resolveSha1(installerUri, execution.sources());
        if (installerSha1 == null && !approvalService.requireApproval(
                new UnverifiedInstaller(loaderName, installerUri), token)) {
            throw new BackendException(BackendError.of(
                    "loader.installer.unverifiedRejected", loaderName));
        }
        return new PreparedInstall(loaderName, gameVersion, normalizedInstanceId,
                installerUri, installerSha1);
    }

    private static void requireActiveTransaction(
            Path gameDirectory, SharedLibraryTransaction libraryTransaction) {
        Path librariesRoot = gameDirectory.toAbsolutePath().normalize().resolve("libraries");
        if (SharedLibraryTransaction.current(librariesRoot) != libraryTransaction) {
            throw new IllegalStateException("外部 installer 安装必须持有共享库事务");
        }
    }

    private static void requireOrderedLocks(Path gameDirectory, String instanceId,
                                            String gameVersion) {
        if (!InstanceInstallLock.isHeldByCurrentThread(gameDirectory, instanceId)
                || !InstanceInstallLock.isHeldByCurrentThread(gameDirectory, gameVersion)) {
            throw new IllegalStateException("外部 installer 安装必须按协调器顺序持有实例锁");
        }
    }

    private InstalledVersion installIntoLocked(
            PreparedInstall prepared,
            Path gameDirectory,
            VersionDirectoryStage versionStage,
            InstallExecution execution,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        token.throwIfCancelled();
        InstanceNameRules.ensureNewInstance(gameDirectory, prepared.instanceId());
        InstalledVersion base = execution.explicit()
                ? versionInstaller.install(
                        prepared.gameVersion(),
                        prepared.gameVersion(),
                        gameDirectory,
                        manifestUri,
                        manifestCacheFile,
                        execution.snapshot(),
                        listener,
                        token
                )
                : versionInstaller.install(
                        prepared.gameVersion(),
                        prepared.gameVersion(),
                        gameDirectory,
                        manifestUri,
                        manifestCacheFile,
                        listener,
                        token
                );
        DownloadListener.notifyStage(listener,
                DownloadStage.of("loader.installer.prepare", prepared.loaderName()));

        try (SharedLibraryReadLease ignored = SharedLibraryReadLease.acquire(
                gameDirectory.resolve("libraries"))) {
            Path preparedStaging = Files.createTempDirectory(
                    gameDirectory,
                    ".caml-" + prepared.loaderName().toLowerCase() + "-install-prepare-"
            );
            Path attemptStaging = null;
            try {
                Path installerJar = preparedStaging.resolve("installer.jar");
                downloadInstaller(prepared.loaderName(), prepared.installerUri(), installerJar,
                        prepared.installerSha1(), execution.sources(), listener, token);

                token.throwIfCancelled();
                String versionJson;
                Path stagedLibraries = null;
                try (InstallerArchive archive = new InstallerArchive(installerJar, metadata)) {
                    if (archive.hasLegacyProfile()) {
                        InstallerArchive.LegacyProfile legacy = archive.prepareLegacyProfile(
                                prepared.gameVersion(),
                                prepared.installerUri(),
                                preparedStaging.resolve("legacy-libraries"));
                        versionJson = legacy.versionJson();
                        stagedLibraries = legacy.stagedLibraries();
                    } else {
                        LoaderInstallFiles.prepareStaging(
                                preparedStaging, prepared.gameVersion(), base);
                        JavaRuntime java = findInstallerJava(base);
                        String installedVersionId = archive.versionId();
                        new InstallerLibraryDownloader(
                                fileDownloader,
                                installerLibraryRetryDelay,
                                execution.concurrency(),
                                execution.sources(),
                                archive
                        ).download(prepared.loaderName(), preparedStaging, listener, token);

                        DownloadListener.notifyStage(listener,
                                DownloadStage.of("loader.installer.run", prepared.loaderName()));
                        attemptStaging = runInstallerAttempts(
                                prepared.loaderName(), gameDirectory, java, preparedStaging,
                                installedVersionId, token);

                        DownloadListener.notifyStage(listener,
                                DownloadStage.of("loader.files.merge", prepared.loaderName()));
                        token.throwIfCancelled();
                        libraryTransaction.merge(attemptStaging.resolve("libraries"));
                        clearEmptyStage(versionStage.directory());
                        LoaderInstallFiles.moveVersionDirectory(
                                attemptStaging.resolve("versions").resolve(installedVersionId),
                                versionStage.directory(),
                                installedVersionId,
                                prepared.instanceId()
                        );

                        Path versionJsonFile = SafePaths.resolveChild(
                                versionStage.directory(),
                                prepared.instanceId() + ".json",
                                "version json");
                        versionJson = Files.readString(versionJsonFile);
                    }
                }

                InstalledVersion installed = execution.explicit()
                        ? versionInstaller.installProfileIntoWithStagedLibraries(
                                prepared.instanceId(),
                                gameDirectory,
                                versionStage.directory(),
                                versionJson,
                                stagedLibraries,
                                execution.snapshot(),
                                listener,
                                token,
                                libraryTransaction
                        )
                        : versionInstaller.installProfileIntoWithStagedLibraries(
                                prepared.instanceId(),
                                gameDirectory,
                                versionStage.directory(),
                                versionJson,
                                stagedLibraries,
                                listener,
                                token,
                                libraryTransaction
                        );
                token.throwIfCancelled();
                return installed;
            } finally {
                LoaderInstallFiles.deleteRecursively(attemptStaging);
                LoaderInstallFiles.deleteRecursively(preparedStaging);
            }
        }
    }

    private static void clearEmptyStage(Path stageDirectory) throws IOException {
        if (!Files.exists(stageDirectory)) {
            return;
        }
        try (var entries = Files.list(stageDirectory)) {
            if (entries.findAny().isPresent()) {
                throw new IOException("版本 staging 目录不是空的: " + stageDirectory);
            }
        }
        Files.delete(stageDirectory);
    }

    private record PreparedInstall(
            String loaderName,
            String gameVersion,
            String instanceId,
            URI installerUri,
            String installerSha1
    ) {
    }

    private JavaRuntime findInstallerJava(InstalledVersion base) throws IOException {
        JavaRequirement requirement = JavaRequirement.from(base.manifest());
        JavaVersionAdvisor.Assessment assessment = JavaVersionAdvisor.assess(base.manifest());
        return JavaRuntimeSelector.selectBest(javaLocator.discoverForTools(), requirement, assessment)
                .or(() -> javaLocator.findClosest(requirement))
                .orElseThrow(() -> new BackendException(BackendError.of(
                        "launch.javaRequirementNotFound",
                        requirement.majorVersion()
                )));
    }

    private void downloadInstaller(
            String loaderName,
            URI installerUri,
            Path installerJar,
            String installerSha1,
            DownloadSourceSnapshot sources,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        InstallerDownloader.download(
                new InstallerArtifact(loaderName, installerUri, installerSha1,
                        InstallerArchive::validate),
                installerJar,
                "loader.installer.download",
                loaderName,
                fileDownloader,
                sources,
                listener,
                token
        );
    }

    private Path runInstallerAttempts(
            String loaderName,
            Path gameDirectory,
            JavaRuntime java,
            Path preparedStaging,
            String installedVersionId,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        IOException lastFailure = null;
        for (int attempt = 0; attempt < INSTALL_ATTEMPTS; attempt++) {
            token.throwIfCancelled();
            Path candidate = Files.createTempDirectory(
                    gameDirectory,
                    ".caml-" + loaderName.toLowerCase() + "-install-attempt-"
            );
            boolean keepCandidate = false;
            try {
                LoaderInstallFiles.copyTree(preparedStaging, candidate);
                String installerOutput = ExternalInstallerProcess.run(
                        loaderName, java, candidate.resolve("installer.jar"), candidate, token);
                Path installedVersionDirectory = candidate.resolve("versions")
                        .resolve(installedVersionId);
                if (!Files.isDirectory(installedVersionDirectory)) {
                    throw new IOException(
                            loaderName + " 安装器没有生成版本目录: " + installedVersionDirectory
                                    + "\n安装器输出:\n" + installerOutput);
                }
                InstalledLoaderVerifier.validateGeneratedVersion(
                        loaderName, installedVersionDirectory, installedVersionId, metadata);
                keepCandidate = true;
                return candidate;
            } catch (IOException e) {
                lastFailure = e;
                if (attempt + 1 < INSTALL_ATTEMPTS) {
                    LOGGER.warn("{} 安装器第 {} 次尝试失败，将使用全新 staging 重试",
                            loaderName, attempt + 1, e);
                }
            } finally {
                if (!keepCandidate) {
                    LoaderInstallFiles.deleteRecursively(candidate);
                }
            }
        }
        throw lastFailure == null
                ? new IOException(loaderName + " 安装器多次尝试后仍未生成版本目录")
                : lastFailure;
    }

    private String resolveSha1(URI installerUri, DownloadSourceSnapshot sources)
            throws InterruptedException {
        try {
            Optional<String> sha1 = shaClient.getParsedText(
                    URI.create(installerUri + ".sha1"),
                    Duration.ofSeconds(15),
                    "text/plain",
                    sources,
                    text -> {
                        Matcher matcher = SHA1_PATTERN.matcher(text);
                        return matcher.find()
                                ? Optional.of(matcher.group().toLowerCase(Locale.ROOT))
                                : Optional.empty();
                    }
            );
            if (sha1.isPresent()) {
                return sha1.get();
            }
            LOGGER.warn("{} 的 .sha1 内容无效，需要用户确认后继续",
                    DownloadUriLogFormatter.format(installerUri));
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("无法获取 {} 的 .sha1，需要用户确认后继续",
                    DownloadUriLogFormatter.format(installerUri), e);
        }
        return null;
    }
}
