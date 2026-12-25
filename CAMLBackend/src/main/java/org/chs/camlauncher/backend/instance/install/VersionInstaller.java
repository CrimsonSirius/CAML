package org.chs.camlauncher.backend.instance.install;

import org.chs.camlauncher.backend.download.*;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.io.DownloadExecutor;
import org.chs.camlauncher.backend.download.model.DownloadItem;
import org.chs.camlauncher.backend.download.model.DownloadPlan;
import org.chs.camlauncher.backend.download.plan.AssetDownloadPlanner;
import org.chs.camlauncher.backend.download.plan.DownloadPlanner;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.instance.VersionInheritanceResolver;
import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.instance.name.InstanceNameRules;
import org.chs.camlauncher.backend.instance.name.InstancePaths;
import org.chs.camlauncher.backend.io.AtomicFiles;
import org.chs.camlauncher.backend.io.SafePaths;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.VersionManifestService;
import org.chs.camlauncher.backend.metadata.model.AssetIndexFile;
import org.chs.camlauncher.backend.metadata.model.VersionInfo;
import org.chs.camlauncher.backend.metadata.model.VersionManifest;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class VersionInstaller {
    private final MetadataService metadata;
    private final VersionManifestService manifestService;
    private final DownloadPlanner downloadPlanner;
    private final AssetDownloadPlanner assetDownloadPlanner;
    private final FileDownloader fileDownloader;
    private final VersionInheritanceResolver inheritanceResolver;
    private volatile LegacyDefaults legacyDefaults = LegacyDefaults.DEFAULTS;

    private record LegacyDefaults(int concurrency) {
        private static final LegacyDefaults DEFAULTS =
                new LegacyDefaults(DownloadConcurrency.DEFAULT);
    }

    private record DownloadExecution(
            DownloadTaskSnapshot explicitSnapshot,
            DownloadSourceSnapshot manifestSources,
            DownloadSourceSnapshot plannerSources,
            DownloadSourceSnapshot assetSources,
            int concurrency
    ) {
        private static DownloadExecution explicit(DownloadTaskSnapshot snapshot) {
            DownloadTaskSnapshot actual = Objects.requireNonNull(snapshot, "snapshot");
            DownloadSourceSnapshot sources = actual.sources();
            return new DownloadExecution(actual, sources, sources, sources, actual.concurrency());
        }

        private static DownloadExecution legacy(
                DownloadSourceSnapshot manifestSources,
                DownloadSourceSnapshot plannerSources,
                DownloadSourceSnapshot assetSources,
                int concurrency
        ) {
            return new DownloadExecution(
                    null,
                    Objects.requireNonNull(manifestSources, "manifestSources"),
                    Objects.requireNonNull(plannerSources, "plannerSources"),
                    Objects.requireNonNull(assetSources, "assetSources"),
                    DownloadConcurrency.clamp(concurrency)
            );
        }

        private boolean explicit() {
            return explicitSnapshot != null;
        }
    }

    public VersionInstaller() {
        this(
                new MetadataService(),
                new VersionManifestService(),
                new DownloadPlanner(),
                new AssetDownloadPlanner(),
                new FileDownloader()
        );
    }

    public VersionInstaller(
            MetadataService metadata,
            VersionManifestService manifestService,
            DownloadPlanner downloadPlanner,
            AssetDownloadPlanner assetDownloadPlanner,
            FileDownloader fileDownloader
    ) {
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        this.manifestService = Objects.requireNonNull(manifestService, "manifestService");
        this.downloadPlanner = Objects.requireNonNull(downloadPlanner, "downloadPlanner");
        this.assetDownloadPlanner = Objects.requireNonNull(assetDownloadPlanner, "assetDownloadPlanner");
        this.fileDownloader = Objects.requireNonNull(fileDownloader, "fileDownloader");
        this.inheritanceResolver = new VersionInheritanceResolver(this.metadata);
    }

    private static DownloadPlan redirectClientJar(DownloadPlan plan, Path current, Path replacement) {
        Path currentPath = current.toAbsolutePath().normalize();
        Path replacementPath = replacement.toAbsolutePath().normalize();
        List<DownloadItem> items = plan.items().stream()
                .map(item -> item.destination().toAbsolutePath().normalize().equals(currentPath)
                        ? new DownloadItem(
                        item.label(),
                        item.candidates(),
                        replacementPath,
                        item.sha1(),
                        item.size(),
                        item.headers())
                        : item)
                .toList();
        return new DownloadPlan(items);
    }

    /**
     * @return {@code versions/<id>/<id>.json} 的标准路径
     */
    private static Path versionFile(String versionId, Path gameDirectory) {
        return InstancePaths.of(gameDirectory, versionId).versionJson();
    }

    private static String resolveClientJarId(
            VersionInfo parsed,
            VersionInfo resolved,
            Path versionDirectory,
            String versionId
    ) {
        if (parsed.jar() != null && !parsed.jar().isBlank()) {
            return parsed.jar();
        }
        Path ownJar = InstancePaths.versionJar(versionDirectory, versionId);
        if (Files.isRegularFile(ownJar)) {
            return versionId;
        }
        return resolved.clientJarId();
    }

    private static String validateInstanceId(String instanceId) {
        return InstanceNameRules.validate(instanceId);
    }

    /**
     * 确保版本可用，并返回启动所需的 {@link InstalledVersion}。
     *
     * <p>解析顺序：</p>
     * <ol>
     *     <li>本地已存在 {@code versions/<id>/<id>.json} 时直接使用本地版本。
     *         此时版本 ID 只是 {@code versions/} 下的文件夹名，可以是第三方启动器
     *         或整合包自定义的名字（例如 {@code 1.21.4-DeepSeek}）,
     *         不需要存在于官方版本清单中。</li>
     *     <li>本地不存在时才回退到官方版本清单下载安装。</li>
     * </ol>
     *
     * <p>两条分支都会重新生成下载计划并补齐缺失文件,
     * 因此本地版本缺库或缺资源时也会被自动修复。</p>
     */
    public InstalledVersion install(
            String versionId,
            Path gameDirectory,
            URI manifestUri,
            Path manifestCacheFile,
            DownloadListener listener
    ) throws IOException, InterruptedException {
        return install(versionId, versionId, gameDirectory, manifestUri, manifestCacheFile, listener);
    }

    public InstalledVersion install(
            String versionId,
            Path gameDirectory,
            URI manifestUri,
            Path manifestCacheFile,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        return install(versionId, versionId, gameDirectory, manifestUri, manifestCacheFile,
                listener, token);
    }

    /**
     * 使用单独的原版版本 ID 和实例 ID 安装。
     *
     * <p>官方版本 ID 用于查询远程元数据，实例 ID 用作 {@code versions/<id>} 目录名。
     * 因此实例可以命名为“我的生存”，同时仍下载官方 {@code 1.21.4}。</p>
     */
    public InstalledVersion install(
            String versionId,
            String instanceId,
            Path gameDirectory,
            URI manifestUri,
            Path manifestCacheFile,
            DownloadListener listener
    ) throws IOException, InterruptedException {
        return install(versionId, instanceId, gameDirectory, manifestUri, manifestCacheFile,
                listener, new DownloadCancellationToken());
    }

    public InstalledVersion install(
            String versionId,
            String instanceId,
            Path gameDirectory,
            URI manifestUri,
            Path manifestCacheFile,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        return install(versionId, instanceId, gameDirectory, manifestUri, manifestCacheFile,
                legacyExecution(), listener, token);
    }

    public InstalledVersion install(
            String versionId,
            String instanceId,
            Path gameDirectory,
            URI manifestUri,
            Path manifestCacheFile,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        return install(versionId, instanceId, gameDirectory, manifestUri, manifestCacheFile,
                DownloadExecution.explicit(snapshot), listener, token);
    }

    private InstalledVersion install(
            String versionId,
            String instanceId,
            Path gameDirectory,
            URI manifestUri,
            Path manifestCacheFile,
            DownloadExecution execution,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(token, "token");
        token.throwIfCancelled();
        Objects.requireNonNull(versionId, "versionId");
        instanceId = validateInstanceId(instanceId);
        String normalizedInstanceId = instanceId;
        Path librariesRoot = gameDirectory.toAbsolutePath().normalize().resolve("libraries");
        boolean ownsTransaction = SharedLibraryTransaction.current(librariesRoot) == null;
        return InstallationCoordinator.withInstallLocks(
                gameDirectory, normalizedInstanceId, libraryTransaction -> {
            DownloadListener.notifyStage(listener, DownloadStage.of("version.fetch"));
            Path localVersionFile = versionFile(normalizedInstanceId, gameDirectory);

            // 1. 本地已安装：仍然必须持实例锁并参与共享库事务，避免绕过写协调。
            if (Files.isRegularFile(localVersionFile)) {
                DownloadListener.notifyStage(listener, DownloadStage.of("version.checkLocal"));
                String localJson = Files.readString(localVersionFile, StandardCharsets.UTF_8);
                InstalledVersion installed = complete(
                        normalizedInstanceId, gameDirectory, localJson, execution, listener,
                        token, false, libraryTransaction, null, null);
                if (ownsTransaction) {
                    libraryTransaction.commit();
                }
                return installed;
            }
            InstanceNameRules.ensureNewInstance(gameDirectory, normalizedInstanceId);

            // 2. 本地没有该版本，才需要访问官方版本清单。
            DownloadSourceSnapshot manifestSources = execution.manifestSources();
            VersionManifest manifest = execution.explicit()
                    ? manifestService.fetchManifestOrCache(
                            manifestUri, manifestCacheFile, manifestSources)
                    : manifestService.fetchManifestOrCacheAtPath(
                            manifestUri, manifestCacheFile, manifestSources);
            VersionManifest.Version remoteVersion = manifest.versions().stream()
                    .filter(version -> versionId.equals(version.id()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Unknown version: " + versionId
                                    + " (本地未安装，官方版本清单中也不存在该版本 ID)"));

            String versionJson = manifestService.fetchVersionJson(
                    remoteVersion, manifestSources);
            return completeNewInstance(normalizedInstanceId, gameDirectory, versionJson,
                    execution, listener, token, libraryTransaction, ownsTransaction);
        });
    }

    /**
     * 直接安装给定的版本 JSON，例如 Fabric Meta 返回的 loader profile。
     */
    public InstalledVersion installProfile(
            String instanceId,
            Path gameDirectory,
            String versionJson,
            DownloadListener listener
    ) throws IOException, InterruptedException {
        return installProfile(instanceId, gameDirectory, versionJson, listener,
                new DownloadCancellationToken());
    }

    public InstalledVersion installProfile(
            String instanceId,
            Path gameDirectory,
            String versionJson,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        return installProfile(instanceId, gameDirectory, versionJson, listener, token, null);
    }

    /**
     * 安装 profile，并把 profile 下载的库登记到调用方的共享库事务。
     */
    public InstalledVersion installProfile(
            String instanceId,
            Path gameDirectory,
            String versionJson,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        return installProfile(instanceId, gameDirectory, versionJson,
                legacyExecution(), listener, token, libraryTransaction);
    }

    public InstalledVersion installProfile(
            String instanceId,
            Path gameDirectory,
            String versionJson,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        return installProfile(instanceId, gameDirectory, versionJson,
                DownloadExecution.explicit(snapshot), listener, token, libraryTransaction);
    }

    private InstalledVersion installProfile(
            String instanceId,
            Path gameDirectory,
            String versionJson,
            DownloadExecution execution,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(token, "token");
        token.throwIfCancelled();
        instanceId = validateInstanceId(instanceId);
        Objects.requireNonNull(versionJson, "versionJson");
        String normalizedInstanceId = instanceId;
        Path librariesRoot = gameDirectory.toAbsolutePath().normalize().resolve("libraries");
        if (libraryTransaction != null
                && SharedLibraryTransaction.current(librariesRoot) != libraryTransaction) {
            throw new IllegalStateException("installProfile 必须持有传入的共享库事务");
        }
        boolean ownsTransaction = SharedLibraryTransaction.current(librariesRoot) == null;
        return InstallationCoordinator.withInstallLocks(
                gameDirectory, normalizedInstanceId, transaction -> {
            InstanceNameRules.ensureNewInstance(gameDirectory, normalizedInstanceId);
            return completeNewInstance(normalizedInstanceId, gameDirectory, versionJson,
                    execution, listener, token, transaction, ownsTransaction);
        });
    }

    /**
     * 把 profile 写入指定版本目录，供调用方在提交前做最终校验和原子移动。
     *
     * <p>目标目录必须在游戏目录内；通常位于 {@code versions/} 下的临时 staging。
     * 调用方仍需持有实例锁，并负责 staging 的清理或提交。</p>
     */
    public InstalledVersion installProfileInto(
            String instanceId,
            Path gameDirectory,
            Path versionDirectory,
            String versionJson,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        return installProfileInto(instanceId, gameDirectory, versionDirectory, versionJson,
                null, legacyExecution(), listener, token, libraryTransaction);
    }

    public InstalledVersion installProfileInto(
            String instanceId,
            Path gameDirectory,
            Path versionDirectory,
            String versionJson,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        return installProfileInto(instanceId, gameDirectory, versionDirectory, versionJson,
                null, DownloadExecution.explicit(snapshot), listener, token, libraryTransaction);
    }

    /**
     * 把 profile 写入指定版本目录，并将预暂存库纳入现有共享库事务。
     *
     * <p>预暂存目录中的库按 libraries 根目录相对路径匹配；下载计划会校验并跳过
     * 已存在的预暂存文件，只把当前计划实际接受的预暂存文件登记到事务，最终仍由
     * 共享库事务统一发布。</p>
     */
    public InstalledVersion installProfileIntoWithStagedLibraries(
            String instanceId,
            Path gameDirectory,
            Path versionDirectory,
            String versionJson,
            Path stagedLibraries,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        return installProfileInto(instanceId, gameDirectory, versionDirectory, versionJson,
                stagedLibraries, legacyExecution(), listener, token, libraryTransaction);
    }

    public InstalledVersion installProfileIntoWithStagedLibraries(
            String instanceId,
            Path gameDirectory,
            Path versionDirectory,
            String versionJson,
            Path stagedLibraries,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(snapshot, "snapshot");
        return installProfileInto(instanceId, gameDirectory, versionDirectory, versionJson,
                stagedLibraries, DownloadExecution.explicit(snapshot), listener, token,
                libraryTransaction);
    }

    private InstalledVersion installProfileInto(
            String instanceId,
            Path gameDirectory,
            Path versionDirectory,
            String versionJson,
            Path stagedLibraries,
            DownloadExecution execution,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(token, "token");
        token.throwIfCancelled();
        String normalizedInstanceId = validateInstanceId(instanceId);
        Objects.requireNonNull(versionJson, "versionJson");
        Objects.requireNonNull(libraryTransaction, "libraryTransaction");
        Path stagedDirectory = VersionDirectoryStage.validateStagingDirectory(
                gameDirectory, normalizedInstanceId, versionDirectory);
        if (!InstanceInstallLock.isHeldByCurrentThread(gameDirectory, normalizedInstanceId)) {
            throw new IllegalStateException("installProfileInto 必须持有实例安装锁");
        }
        Path librariesRoot = gameDirectory.toAbsolutePath().normalize().resolve("libraries");
        if (SharedLibraryTransaction.current(librariesRoot) != libraryTransaction) {
            throw new IllegalStateException("installProfileInto 必须持有共享库事务");
        }
        return complete(normalizedInstanceId, gameDirectory, versionJson, execution, listener,
                token, true, libraryTransaction, stagedDirectory, stagedLibraries);
    }

    private InstalledVersion completeNewInstance(
            String instanceId,
            Path gameDirectory,
            String versionJson,
            DownloadExecution execution,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction,
            boolean commitLibraryTransaction
    ) throws IOException, InterruptedException {
        try (VersionDirectoryStage stage = VersionDirectoryStage.create(gameDirectory, instanceId)) {
            InstalledVersion installed = complete(
                    instanceId,
                    gameDirectory,
                    versionJson,
                    execution,
                    listener,
                    token,
                    true,
                    libraryTransaction,
                    stage.directory(),
                    null
            );
            if (commitLibraryTransaction) {
                libraryTransaction.commit();
            }
            return stage.commit(installed);
        }
    }

    /**
     * 统一的收尾流程：解析合并、生成下载计划、补齐文件并返回安装结果。
     *
     * @param writeVersionJson 只有远程安装才需要写入版本 JSON，本地版本保持原文件不变
     */
    private InstalledVersion complete(
            String versionId,
            Path gameDirectory,
            String versionJson,
            DownloadExecution execution,
            DownloadListener listener,
            DownloadCancellationToken token,
            boolean writeVersionJson,
            SharedLibraryTransaction libraryTransaction,
            Path versionDirectoryOverride,
            Path stagedLibraries
    ) throws IOException, InterruptedException {
        token.throwIfCancelled();
        VersionInfo parsed = metadata.parseVersionInfo(versionJson);
        VersionInfo resolved = resolve(parsed, gameDirectory, versionId);
        DownloadSourceSnapshot plannerSources = execution.plannerSources();
        DownloadSourceSnapshot assetSources = execution.assetSources();

        Path versionsDirectory = InstancePaths.of(gameDirectory, versionId).versionsDirectory();
        Path versionDirectory = versionDirectoryOverride == null
                ? InstancePaths.of(gameDirectory, versionId).versionDirectory()
                : versionDirectoryOverride;
        Path versionFile = InstancePaths.versionJson(versionDirectory, InstanceId.of(versionId));
        String clientJarId = resolveClientJarId(parsed, resolved, versionDirectory, versionId);
        Path clientJarDirectory = SafePaths.resolveChild(
                versionsDirectory, clientJarId, "client jar id");
        Path clientJar = InstancePaths.versionJar(clientJarDirectory, clientJarId);
        Path stagedClientJar = versionDirectoryOverride != null && clientJarId.equals(versionId)
                ? InstancePaths.versionJar(versionDirectoryOverride, versionId)
                : null;
        Path installedClientJar = stagedClientJar == null ? clientJar : stagedClientJar;
        Path librariesDirectory = gameDirectory.resolve("libraries");
        Path assetsDirectory = gameDirectory.resolve("assets");

        token.throwIfCancelled();
        DownloadListener.notifyStage(listener, DownloadStage.of("version.downloadFiles"));
        DownloadPlan plan = downloadPlanner.plan(
                resolved, gameDirectory, clientJarId, plannerSources);
        if (stagedClientJar != null) {
            plan = redirectClientJar(plan, clientJar, stagedClientJar);
        }
        downloadPlan(plan, gameDirectory, execution, listener, token, libraryTransaction,
                stagedLibraries);

        Path assetIndexFile = null;
        if (resolved.assetIndex() != null) {
            token.throwIfCancelled();
            DownloadListener.notifyStage(listener, DownloadStage.of("version.downloadAssets"));
            assetIndexFile = SafePaths.resolveChild(
                    assetsDirectory.resolve("indexes"),
                    resolved.assetIndex().id() + ".json",
                    "asset index");
            AssetIndexFile index = metadata.readAssetIndex(assetIndexFile);
            DownloadPlan assetPlan = assetDownloadPlanner.plan(
                    index, assetsDirectory, assetSources);
            downloadPlan(assetPlan, gameDirectory, execution, listener, token, libraryTransaction,
                    stagedLibraries);
        }

        if (writeVersionJson) {
            token.throwIfCancelled();
            DownloadListener.notifyStage(listener, DownloadStage.of("version.writeJson"));
            AtomicFiles.writeString(versionFile, versionJson, StandardCharsets.UTF_8);
        }

        return new InstalledVersion(
                versionId,
                resolved,
                gameDirectory,
                versionDirectory,
                versionFile,
                installedClientJar,
                librariesDirectory,
                assetsDirectory,
                assetIndexFile
        );
    }

    private void downloadPlan(DownloadPlan plan, Path gameDirectory, DownloadExecution execution,
                              DownloadListener listener, DownloadCancellationToken token,
                              SharedLibraryTransaction libraryTransaction,
                              Path stagedLibraries)
            throws IOException, InterruptedException {
        Path libraryStage = null;
        boolean merged = false;
        Path normalizedStagedLibraries = stagedLibraries == null
                ? null
                : stagedLibraries.toAbsolutePath().normalize();
        if (normalizedStagedLibraries != null && libraryTransaction == null) {
            throw new IllegalStateException("预暂存库必须绑定共享库事务");
        }
        try {
            List<DownloadItem> missing;
            Map<Path, List<SharedLibraryTransaction.PendingLibraryValidator>> stagedMatches =
                    new LinkedHashMap<>();
            if (libraryTransaction != null) {
                Path librariesRoot = gameDirectory.resolve("libraries")
                        .toAbsolutePath().normalize();
                Set<Path> initiallyMissing = new LinkedHashSet<>();
                for (DownloadItem item : plan.missing()) {
                    initiallyMissing.add(item.destination().toAbsolutePath().normalize());
                }
                List<DownloadItem> redirected = new ArrayList<>(plan.items().size());
                for (DownloadItem item : plan.items()) {
                    Path destination = item.destination().toAbsolutePath().normalize();
                    if (!destination.startsWith(librariesRoot)) {
                        if (initiallyMissing.contains(destination)) {
                            redirected.add(item);
                        }
                        continue;
                    }
                    boolean needsDownload = initiallyMissing.contains(destination);
                    Path pendingFile = libraryTransaction.pendingLibraryFile(destination);
                    if (pendingFile != null) {
                        if (downloadItemMatches(pendingFile, item)) {
                            continue;
                        }
                        needsDownload = true;
                    }
                    if (!needsDownload) {
                        continue;
                    }
                    if (normalizedStagedLibraries != null
                            && stagedLibraryMatches(
                                    normalizedStagedLibraries, librariesRoot, destination, item)) {
                        stagedMatches.computeIfAbsent(
                                        librariesRoot.relativize(destination),
                                        ignored -> new ArrayList<>())
                                .add(stagedLibraryValidator(item));
                        continue;
                    }
                    if (libraryStage == null) {
                        libraryStage = Files.createTempDirectory("caml-library-download-");
                    }
                    Path relative = librariesRoot.relativize(destination);
                    Path stagedDestination = libraryStage.resolve(relative).normalize();
                    if (!stagedDestination.startsWith(libraryStage)) {
                        throw new IOException("库下载 staging 路径越界: " + relative);
                    }
                    redirected.add(new DownloadItem(
                            item.label(),
                            item.candidates(),
                            stagedDestination,
                            item.sha1(),
                            item.size(),
                            item.headers()
                    ));
                }
                missing = List.copyOf(redirected);
            } else {
                missing = plan.missing();
            }
            DownloadExecutor.download(
                    missing,
                    execution.concurrency(),
                    listener,
                    (item, itemListener) -> fileDownloader.download(
                            item, itemListener, null, token),
                    token
            );
            if (!stagedMatches.isEmpty()) {
                libraryTransaction.mergeSelected(normalizedStagedLibraries, stagedMatches);
            }
            if (libraryStage != null) {
                libraryTransaction.mergeTemporary(libraryStage);
                merged = true;
            }
        } finally {
            if (libraryStage != null && !merged) {
                deleteRecursively(libraryStage);
            }
        }
    }

    private static boolean downloadItemMatches(Path file, DownloadItem item) throws IOException {
        if (!Files.isRegularFile(file)) {
            return false;
        }
        return new DownloadItem(
                item.label(),
                item.candidates(),
                file,
                item.sha1(),
                item.size(),
                item.headers()
        ).existsAndValid();
    }

    private static boolean stagedLibraryMatches(
            Path stagedLibraries,
            Path librariesRoot,
            Path destination,
            DownloadItem item
    ) throws IOException {
        Path relative = librariesRoot.relativize(destination);
        Path staged = stagedLibraries.resolve(relative).normalize();
        if (!staged.startsWith(stagedLibraries) || !Files.isRegularFile(staged)) {
            return false;
        }
        return downloadItemMatches(staged, item);
    }

    private static SharedLibraryTransaction.PendingLibraryValidator stagedLibraryValidator(
            DownloadItem item) {
        return pendingFile -> {
            if (!downloadItemMatches(pendingFile, item)) {
                throw new IOException("预暂存库校验失败: " + item.label() + " -> " + pendingFile);
            }
        };
    }

    private DownloadExecution legacyExecution() {
        DownloadSourceProvider manifestProvider = manifestService.sourceProvider();
        DownloadSourceProvider plannerProvider = downloadPlanner.sourceProvider();
        DownloadSourceProvider assetProvider = assetDownloadPlanner.sourceProvider();
        DownloadSourceSnapshot manifestSources = manifestProvider.snapshot();
        DownloadSourceSnapshot plannerSources = plannerProvider == manifestProvider
                ? manifestSources
                : plannerProvider.snapshot();
        DownloadSourceSnapshot assetSources = assetProvider == manifestProvider
                ? manifestSources
                : assetProvider == plannerProvider ? plannerSources : assetProvider.snapshot();
        return DownloadExecution.legacy(
                manifestSources, plannerSources, assetSources, legacyDefaults.concurrency());
    }

    private static void deleteRecursively(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted((left, right) -> right.compareTo(left)).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException ignored) {
            // 保留原始安装异常；临时目录会由事务 close 或系统清理再次处理。
        }
    }

    public void setDownloadConcurrency(int downloadConcurrency) {
        this.legacyDefaults = new LegacyDefaults(
                DownloadConcurrency.clamp(downloadConcurrency));
    }

    /**
     * 合并 {@code inheritsFrom} 父版本，并把 manifest 的 id 统一为文件夹名。
     *
     * <p>启动时使用的版本 ID 来自文件夹名，因此即使 JSON 内部保留的是原版 ID,
     * 也要改成文件夹名，保证 {@code versions/<id>/<id>.jar} 等路径一致。</p>
     */
    private VersionInfo resolve(VersionInfo version, Path gameDirectory, String versionId) throws IOException {
        VersionInfo resolved = inheritanceResolver.resolve(version, gameDirectory);
        return resolved.withId(versionId);
    }

}
