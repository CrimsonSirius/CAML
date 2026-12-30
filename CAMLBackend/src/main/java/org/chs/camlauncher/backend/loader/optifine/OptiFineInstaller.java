package org.chs.camlauncher.backend.loader.optifine;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadStage;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.install.InstallationCoordinator;
import org.chs.camlauncher.backend.instance.install.ModDirectoryLock;
import org.chs.camlauncher.backend.instance.install.SharedLibraryReadLease;
import org.chs.camlauncher.backend.instance.install.SharedLibraryTransaction;
import org.chs.camlauncher.backend.instance.install.VersionDirectoryStage;
import org.chs.camlauncher.backend.instance.install.VersionInstaller;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.instance.name.InstanceNameRules;
import org.chs.camlauncher.backend.loader.ExternalLoaderInstaller;
import org.chs.camlauncher.backend.loader.InstallerApprovalService;
import org.chs.camlauncher.backend.loader.UnverifiedInstaller;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.runtime.locator.JavaLocator;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * 安装 OptiFine：同时支持独立实例与 Forge 组合。
 *
 * <p>两种方式共用同一套官方安装器执行和补丁生成逻辑；独立安装直接使用安装器
 * 生成的版本配置，Forge 组合再把产物合并进 Forge。</p>
 */
public final class OptiFineInstaller {
    private final VersionInstaller versionInstaller;
    private final ExternalLoaderInstaller externalLoaderInstaller;
    private final URI manifestUri;
    private final Path manifestCacheFile;
    private final OptiFineService optiFineService;
    private final InstallerApprovalService approvalService;
    private final DownloadSourceProvider sourceProvider;
    private final OptiFineInstallerRunner runner;

    public OptiFineInstaller(
            VersionInstaller versionInstaller,
            ExternalLoaderInstaller externalLoaderInstaller,
            JavaLocator javaLocator,
            FileDownloader fileDownloader,
            URI manifestUri,
            Path manifestCacheFile,
            InstallerApprovalService approvalService
    ) {
        this(versionInstaller, externalLoaderInstaller, javaLocator, fileDownloader,
                manifestUri, manifestCacheFile, new OptiFineService(), approvalService,
                DownloadSourceProvider.defaults());
    }

    public OptiFineInstaller(
            VersionInstaller versionInstaller,
            ExternalLoaderInstaller externalLoaderInstaller,
            JavaLocator javaLocator,
            FileDownloader fileDownloader,
            URI manifestUri,
            Path manifestCacheFile,
            OptiFineService optiFineService,
            InstallerApprovalService approvalService
    ) {
        this(versionInstaller, externalLoaderInstaller, javaLocator, fileDownloader,
                manifestUri, manifestCacheFile, optiFineService, approvalService,
                DownloadSourceProvider.defaults());
    }

    public OptiFineInstaller(
            VersionInstaller versionInstaller,
            ExternalLoaderInstaller externalLoaderInstaller,
            JavaLocator javaLocator,
            FileDownloader fileDownloader,
            URI manifestUri,
            Path manifestCacheFile,
            OptiFineService optiFineService,
            InstallerApprovalService approvalService,
            DownloadSourceProvider sourceProvider
    ) {
        this.versionInstaller = Objects.requireNonNull(versionInstaller, "versionInstaller");
        this.externalLoaderInstaller = Objects.requireNonNull(
                externalLoaderInstaller, "externalLoaderInstaller");
        this.manifestUri = Objects.requireNonNull(manifestUri, "manifestUri");
        this.manifestCacheFile = Objects.requireNonNull(manifestCacheFile, "manifestCacheFile");
        this.optiFineService = Objects.requireNonNull(optiFineService, "optiFineService");
        this.approvalService = Objects.requireNonNull(approvalService, "approvalService");
        this.sourceProvider = Objects.requireNonNull(sourceProvider, "sourceProvider");
        this.runner = new OptiFineInstallerRunner(
                Objects.requireNonNull(javaLocator, "javaLocator"),
                Objects.requireNonNull(fileDownloader, "fileDownloader"),
                this.sourceProvider);
    }

    public void setSources(List<DownloadSource> sources) {
        sourceProvider.replaceSources(sources);
    }

    public InstalledVersion install(
            String gameVersion,
            String instanceId,
            ForgeVersion forgeVersion,
            OptiFineVersion optiFineVersion,
            Path gameDirectory,
            DownloadListener listener
    ) throws IOException, InterruptedException {
        return install(gameVersion, instanceId, forgeVersion, optiFineVersion, gameDirectory,
                listener, new DownloadCancellationToken());
    }

    public InstalledVersion install(
            String gameVersion,
            String instanceId,
            ForgeVersion forgeVersion,
            OptiFineVersion optiFineVersion,
            Path gameDirectory,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        return install(gameVersion, instanceId, forgeVersion, optiFineVersion, gameDirectory,
                listener, token, VersionIsolationMode.FULL);
    }

    public InstalledVersion install(
            String gameVersion,
            String instanceId,
            ForgeVersion forgeVersion,
            OptiFineVersion optiFineVersion,
            Path gameDirectory,
            DownloadListener listener,
            DownloadCancellationToken token,
            VersionIsolationMode isolationMode
    ) throws IOException, InterruptedException {
        return installWithExecution(gameVersion, instanceId, forgeVersion, optiFineVersion,
                gameDirectory, isolationMode, InstallExecution.legacy(sourceProvider.snapshot()),
                listener, token);
    }

    public InstalledVersion install(
            String gameVersion,
            String instanceId,
            ForgeVersion forgeVersion,
            OptiFineVersion optiFineVersion,
            Path gameDirectory,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        return install(gameVersion, instanceId, forgeVersion, optiFineVersion, gameDirectory,
                VersionIsolationMode.FULL, snapshot, listener, token);
    }

    public InstalledVersion install(
            String gameVersion,
            String instanceId,
            ForgeVersion forgeVersion,
            OptiFineVersion optiFineVersion,
            Path gameDirectory,
            VersionIsolationMode isolationMode,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        return installWithExecution(gameVersion, instanceId, forgeVersion, optiFineVersion,
                gameDirectory, isolationMode, InstallExecution.explicit(snapshot), listener, token);
    }

    private InstalledVersion installWithExecution(
            String gameVersion,
            String instanceId,
            ForgeVersion forgeVersion,
            OptiFineVersion optiFineVersion,
            Path gameDirectory,
            VersionIsolationMode isolationMode,
            InstallExecution execution,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(token, "token");
        token.throwIfCancelled();
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Objects.requireNonNull(forgeVersion, "forgeVersion");
        Objects.requireNonNull(optiFineVersion, "optiFineVersion");
        Objects.requireNonNull(isolationMode, "isolationMode");
        Objects.requireNonNull(execution, "execution");
        String normalizedInstanceId = InstanceNameRules.validate(instanceId);
        return executeInstallation(gameVersion, normalizedInstanceId, optiFineVersion,
                gameDirectory, execution, token,
                (installerUri, activeExecution, libraryTransaction, versionStage) ->
                        installWithForge(
                                gameVersion, normalizedInstanceId, forgeVersion,
                                optiFineVersion, installerUri, gameDirectory, listener, token,
                                isolationMode, activeExecution, libraryTransaction, versionStage));
    }

    public InstalledVersion installStandalone(
            String gameVersion,
            String instanceId,
            OptiFineVersion optiFineVersion,
            Path gameDirectory,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        return installStandaloneWithExecution(gameVersion, instanceId, optiFineVersion,
                gameDirectory, InstallExecution.legacy(sourceProvider.snapshot()), listener, token);
    }

    public InstalledVersion installStandalone(
            String gameVersion,
            String instanceId,
            OptiFineVersion optiFineVersion,
            Path gameDirectory,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        return installStandaloneWithExecution(gameVersion, instanceId, optiFineVersion,
                gameDirectory, InstallExecution.explicit(snapshot), listener, token);
    }

    private InstalledVersion installStandaloneWithExecution(
            String gameVersion,
            String instanceId,
            OptiFineVersion optiFineVersion,
            Path gameDirectory,
            InstallExecution execution,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(token, "token");
        token.throwIfCancelled();
        Objects.requireNonNull(gameVersion, "gameVersion");
        Objects.requireNonNull(instanceId, "instanceId");
        Objects.requireNonNull(optiFineVersion, "optiFineVersion");
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        String normalizedInstanceId = InstanceNameRules.validate(instanceId);
        if (normalizedInstanceId.equals(gameVersion)) {
            throw new IllegalArgumentException("安装 OptiFine 时实例名不能与游戏版本号相同");
        }
        if (!gameVersion.equals(optiFineVersion.gameVersion())) {
            throw new IllegalArgumentException("gameVersion mismatch: "
                    + gameVersion + " / " + optiFineVersion.gameVersion());
        }
        Objects.requireNonNull(execution, "execution");
        return executeInstallation(gameVersion, normalizedInstanceId, optiFineVersion,
                gameDirectory, execution, token,
                (installerUri, activeExecution, libraryTransaction, versionStage) ->
                        installStandaloneInternal(
                                gameVersion, normalizedInstanceId, optiFineVersion,
                                installerUri, gameDirectory, listener, token,
                                activeExecution, libraryTransaction, versionStage));
    }

    private InstalledVersion executeInstallation(
            String gameVersion,
            String instanceId,
            OptiFineVersion optiFineVersion,
            Path gameDirectory,
            InstallExecution execution,
            DownloadCancellationToken token,
            InstallAction action
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(token, "token");
        token.throwIfCancelled();
        Objects.requireNonNull(gameVersion, "gameVersion");
        Objects.requireNonNull(instanceId, "instanceId");
        Objects.requireNonNull(optiFineVersion, "optiFineVersion");
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Objects.requireNonNull(execution, "execution");
        Objects.requireNonNull(action, "action");
        String normalizedInstanceId = InstanceNameRules.validate(instanceId);
        URI installerUri = execution.explicit()
                ? optiFineService.resolveDownloadUri(optiFineVersion, execution.sources())
                : optiFineService.resolveDownloadUri(optiFineVersion);
        requireApproval(installerUri, token);
        return InstallationCoordinator.withInstallLocks(
                gameDirectory, List.of(normalizedInstanceId, gameVersion), libraryTransaction -> {
                    InstanceNameRules.ensureNewInstance(gameDirectory, normalizedInstanceId);
                    try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                            gameDirectory, normalizedInstanceId)) {
                        InstallOutcome outcome = null;
                        try {
                            try (SharedLibraryReadLease ignored = SharedLibraryReadLease.acquire(
                                    gameDirectory.resolve("libraries"))) {
                                outcome = action.execute(
                                        installerUri, execution, libraryTransaction, stage);
                            }
                            InstallOutcome created = Objects.requireNonNull(outcome, "outcome");
                            return completeInstallation(
                                    created.installed(), stage, libraryTransaction, token,
                                    created.pending(), () -> {
                                    });
                        } finally {
                            if (outcome != null) {
                                outcome.close();
                            }
                        }
                    }
                });
    }

    private void requireApproval(URI installerUri, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        if (!approvalService.requireApproval(
                new UnverifiedInstaller("OptiFine", installerUri), token)) {
            throw new BackendException(BackendError.of(
                    "loader.installer.unverifiedRejected", "OptiFine"));
        }
    }

    /**
     * 统一共享库与版本目录的最终提交顺序；共享库 commit 之后不再响应普通取消。
     */
    static InstalledVersion completeInstallation(InstalledVersion installed,
            VersionDirectoryStage stage, SharedLibraryTransaction libraryTransaction,
            DownloadCancellationToken token) throws IOException, InterruptedException {
        return completeInstallation(installed, stage, libraryTransaction, token, () -> {
        });
    }

    static InstalledVersion completeInstallation(InstalledVersion installed,
            VersionDirectoryStage stage, SharedLibraryTransaction libraryTransaction,
            DownloadCancellationToken token, Runnable afterLibraryCommit)
            throws IOException, InterruptedException {
        return completeInstallation(installed, stage, libraryTransaction, token,
                PendingOptiFineMod.noop(), afterLibraryCommit);
    }

    static InstalledVersion completeInstallation(InstalledVersion installed,
            VersionDirectoryStage stage, SharedLibraryTransaction libraryTransaction,
            DownloadCancellationToken token, PendingOptiFineMod pending,
            Runnable afterLibraryCommit) throws IOException, InterruptedException {
        Objects.requireNonNull(installed, "installed");
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(libraryTransaction, "libraryTransaction");
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(pending, "pending");
        Objects.requireNonNull(afterLibraryCommit, "afterLibraryCommit");
        ModDirectoryLock publicationLock = null;
        try {
            token.throwIfCancelled();
            if (pending.requiresSharedDirectoryLock()
                    && libraryTransaction.holdsWriteLock()) {
                throw new IllegalStateException(
                        "共享库写锁已持有时不能反向获取 Mod 目录锁");
            }
            publicationLock = pending.acquirePublicationLock(token);
            token.throwIfCancelled();
            libraryTransaction.materialize();
            ExternalLoaderInstaller.verifyInstalledLibraries("OptiFine", installed);
            token.throwIfCancelled();
            pending.publishIfNeeded();
            libraryTransaction.commit();
            afterLibraryCommit.run();
            try {
                InstalledVersion published = stage.commit(installed);
                pending.markCommitted();
                return published;
            } catch (IOException | RuntimeException | Error e) {
                if (stage.isCommitted()) {
                    pending.markCommitted();
                }
                throw e;
            }
        } finally {
            try {
                pending.close();
            } finally {
                if (publicationLock != null) {
                    publicationLock.close();
                }
            }
        }
    }

    private InstallOutcome installWithForge(
            String gameVersion,
            String instanceId,
            ForgeVersion forgeVersion,
            OptiFineVersion optiFineVersion,
            URI installerUri,
            Path gameDirectory,
            DownloadListener listener,
            DownloadCancellationToken token,
            VersionIsolationMode isolationMode,
            InstallExecution execution,
            SharedLibraryTransaction libraryTransaction,
            VersionDirectoryStage versionStage
    ) throws IOException, InterruptedException {
        token.throwIfCancelled();
        Objects.requireNonNull(forgeVersion, "forgeVersion");
        Objects.requireNonNull(optiFineVersion, "optiFineVersion");
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        if (!OptiFineCompatibility.isForgeCompatible(forgeVersion, optiFineVersion)) {
            throw new BackendException(
                    OptiFineCompatibility.incompatibleError(forgeVersion, optiFineVersion));
        }

        InstalledVersion forge = execution.explicit()
                ? externalLoaderInstaller.installInto(
                        "Forge",
                        gameVersion,
                        instanceId,
                        forgeVersion.installerUri(),
                        gameDirectory,
                        versionStage,
                        execution.snapshot(),
                        listener,
                        token,
                        libraryTransaction
                )
                : externalLoaderInstaller.installInto(
                        "Forge",
                        gameVersion,
                        instanceId,
                        forgeVersion.installerUri(),
                        gameDirectory,
                        versionStage,
                        listener,
                        token,
                        libraryTransaction
                );
        InstalledVersion base = execution.explicit()
                ? versionInstaller.install(
                        gameVersion,
                        gameVersion,
                        gameDirectory,
                        manifestUri,
                        manifestCacheFile,
                        execution.snapshot(),
                        listener,
                        token
                )
                : versionInstaller.install(
                        gameVersion,
                        gameVersion,
                        gameDirectory,
                        manifestUri,
                        manifestCacheFile,
                        listener,
                        token
                );

        try (OptiFineInstallerRunner.GeneratedOptiFine generated =
                     execution.explicit()
                             ? runner.generate(base, gameVersion, installerUri,
                                     execution.sources(), listener, token)
                             : runner.generate(base, gameVersion, installerUri, listener, token)) {
            DownloadListener.notifyStage(listener, DownloadStage.of("optifine.files.merge"));
            token.throwIfCancelled();
            JsonObject forgeJson = parseJson(forge.versionJson());
            boolean modernForge = !OptiFineForgeIntegration.LAUNCH_WRAPPER_MAIN.equals(
                    forgeJson.has("mainClass") ? forgeJson.get("mainClass").getAsString() : "");
            if (!modernForge) {
                OptiFineForgeIntegration.installLegacyLibraries(
                        forgeJson, generated, libraryTransaction);
            }
            String forgeProfileJson = new Gson().toJson(forgeJson);
            InstalledVersion installed = execution.explicit()
                    ? versionInstaller.installProfileInto(
                            instanceId,
                            gameDirectory,
                            versionStage.directory(),
                            forgeProfileJson,
                            execution.snapshot(),
                            listener,
                            token,
                            libraryTransaction
                    )
                    : versionInstaller.installProfileInto(
                            instanceId,
                            gameDirectory,
                            versionStage.directory(),
                            forgeProfileJson,
                            listener,
                            token,
                            libraryTransaction
                    );
            token.throwIfCancelled();
            PendingOptiFineMod pending = modernForge
                    ? OptiFineForgeIntegration.prepareModernForgeMod(
                            generated, instanceId, gameDirectory, versionStage.directory(),
                            isolationMode)
                    : PendingOptiFineMod.noop();
            return new InstallOutcome(installed, pending);
        }
    }

    private InstallOutcome installStandaloneInternal(
            String gameVersion,
            String instanceId,
            OptiFineVersion optiFineVersion,
            URI installerUri,
            Path gameDirectory,
            DownloadListener listener,
            DownloadCancellationToken token,
            InstallExecution execution,
            SharedLibraryTransaction libraryTransaction,
            VersionDirectoryStage versionStage
    ) throws IOException, InterruptedException {
        token.throwIfCancelled();
        InstalledVersion base = execution.explicit()
                ? versionInstaller.install(
                        gameVersion,
                        gameVersion,
                        gameDirectory,
                        manifestUri,
                        manifestCacheFile,
                        execution.snapshot(),
                        listener,
                        token
                )
                : versionInstaller.install(
                        gameVersion,
                        gameVersion,
                        gameDirectory,
                        manifestUri,
                        manifestCacheFile,
                        listener,
                        token
                );
        token.throwIfCancelled();
        try (OptiFineInstallerRunner.GeneratedOptiFine generated =
                     execution.explicit()
                             ? runner.generate(base, gameVersion, installerUri,
                                     execution.sources(), listener, token)
                             : runner.generate(base, gameVersion, installerUri, listener, token)) {
            DownloadListener.notifyStage(listener, DownloadStage.of("optifine.files.merge"));
            token.throwIfCancelled();
            JsonObject profile = OptiFineStandaloneProfile.prepare(
                    generated.profile(),
                    gameVersion,
                    instanceId,
                    optiFineVersion
            );
            OptiFineStandaloneProfile.ensurePatchLibraryFile(
                    profile, optiFineVersion, generated.librariesDirectory());
            token.throwIfCancelled();
            OptiFineGeneratedLibraries.prepareAndMerge(
                    profile,
                    generated.librariesDirectory(),
                    OptiFineGeneratedLibraries.Layout.STANDALONE,
                    libraryTransaction,
                    null
            );
            token.throwIfCancelled();
            String profileJson = new Gson().toJson(profile);
            InstalledVersion installed = execution.explicit()
                    ? versionInstaller.installProfileInto(
                            instanceId,
                            gameDirectory,
                            versionStage.directory(),
                            profileJson,
                            execution.snapshot(),
                            listener,
                            token,
                            libraryTransaction
                    )
                    : versionInstaller.installProfileInto(
                            instanceId,
                            gameDirectory,
                            versionStage.directory(),
                            profileJson,
                            listener,
                            token,
                            libraryTransaction
                    );
            token.throwIfCancelled();
            return new InstallOutcome(installed, PendingOptiFineMod.noop());
        }
    }

    @FunctionalInterface
    private interface InstallAction {
        InstallOutcome execute(URI installerUri, InstallExecution execution,
                SharedLibraryTransaction libraryTransaction, VersionDirectoryStage versionStage)
                throws IOException, InterruptedException;
    }

    private record InstallExecution(DownloadTaskSnapshot snapshot,
                                    DownloadSourceSnapshot legacySources) {
        private static InstallExecution explicit(DownloadTaskSnapshot snapshot) {
            return new InstallExecution(Objects.requireNonNull(snapshot, "snapshot"), null);
        }

        private static InstallExecution legacy(DownloadSourceSnapshot sources) {
            return new InstallExecution(null, Objects.requireNonNull(sources, "sources"));
        }

        private boolean explicit() {
            return snapshot != null;
        }

        private DownloadSourceSnapshot sources() {
            return snapshot == null ? legacySources : snapshot.sources();
        }
    }

    private record InstallOutcome(InstalledVersion installed, PendingOptiFineMod pending)
            implements AutoCloseable {
        private InstallOutcome {
            Objects.requireNonNull(installed, "installed");
            Objects.requireNonNull(pending, "pending");
        }

        @Override
        public void close() {
            pending.close();
        }
    }

    private static JsonObject parseJson(Path file) throws IOException {
        return JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                .getAsJsonObject();
    }
}
