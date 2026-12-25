package org.chs.camlauncher.backend.api;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadConcurrency;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadPolicy;
import org.chs.camlauncher.backend.download.DownloadPolicyStore;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.source.DownloadSourceFactory;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.error.BackendRuntimeException;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.loader.InstallerApproval;
import org.chs.camlauncher.backend.loader.InstallerApprovalService;
import org.chs.camlauncher.backend.loader.LoaderSupport;
import org.chs.camlauncher.backend.loader.LoaderVersionCache;
import org.chs.camlauncher.backend.loader.fabric.FabricApiVersion;
import org.chs.camlauncher.backend.loader.fabric.FabricLoaderVersion;
import org.chs.camlauncher.backend.loader.fabric.FabricService;
import org.chs.camlauncher.backend.loader.forge.ForgeService;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.install.LoaderInstallDispatcher;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeService;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersion;
import org.chs.camlauncher.backend.loader.optifine.OptiFineService;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltApiVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltLoaderVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltService;
import org.chs.camlauncher.backend.metadata.ManifestFetchResult;
import org.chs.camlauncher.backend.metadata.VersionManifestService;
import org.chs.camlauncher.backend.metadata.model.VersionManifest;
import org.chs.camlauncher.backend.mod.model.*;
import org.chs.camlauncher.backend.mod.service.ModIconService;
import org.chs.camlauncher.backend.mod.service.ModService;
import org.chs.camlauncher.backend.modpack.ModpackInstaller;
import org.chs.camlauncher.backend.settings.SettingsService;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 版本、加载器、Mod 和整合包下载入口。
 */
public final class BackendDownloads {
    private static final Logger LOGGER = LogManager.getLogger(BackendDownloads.class);
    private static final Duration VERSION_MANIFEST_CACHE_TTL = Duration.ofMinutes(5);
    private static final URI MANIFEST_URI = VersionManifestService.DEFAULT_MANIFEST_URI;

    private final Path dataDirectory;
    private final SettingsService settingsService;
    private final VersionManifestService versionManifestService;
    private final LoaderVersionCache loaderVersionCache = new LoaderVersionCache();
    private final ModService modService;
    private final ModpackInstaller modpackInstaller;
    private final ModIconService modIconService;
    private final FabricService fabricService;
    private final ForgeService forgeService;
    private final NeoForgeService neoForgeService;
    private final QuiltService quiltService;
    private final OptiFineService optiFineService;
    private final LoaderInstallDispatcher dispatcher;
    private final InstallerApprovalService installerApprovalService;
    private final DownloadPolicyStore policyStore;
    private final Object policyLock = new Object();
    private volatile CachedVersionManifest cachedVersionManifest;
    private long manifestRequestSequence;
    private long latestPublishedManifestSequence;

    BackendDownloads(
            Path dataDirectory,
            SettingsService settingsService,
            VersionManifestService versionManifestService,
            ModService modService,
            ModpackInstaller modpackInstaller,
            ModIconService modIconService,
            FabricService fabricService,
            ForgeService forgeService,
            NeoForgeService neoForgeService,
            QuiltService quiltService,
            OptiFineService optiFineService,
            LoaderInstallDispatcher dispatcher,
            InstallerApprovalService installerApprovalService,
            DownloadPolicyStore policyStore
    ) {
        this.dataDirectory = Objects.requireNonNull(dataDirectory, "dataDirectory");
        this.settingsService = Objects.requireNonNull(settingsService, "settingsService");
        this.versionManifestService = Objects.requireNonNull(
                versionManifestService, "versionManifestService");
        this.modService = Objects.requireNonNull(modService, "modService");
        this.modpackInstaller = Objects.requireNonNull(modpackInstaller, "modpackInstaller");
        this.modIconService = Objects.requireNonNull(modIconService, "modIconService");
        this.fabricService = Objects.requireNonNull(fabricService, "fabricService");
        this.forgeService = Objects.requireNonNull(forgeService, "forgeService");
        this.neoForgeService = Objects.requireNonNull(neoForgeService, "neoForgeService");
        this.quiltService = Objects.requireNonNull(quiltService, "quiltService");
        this.optiFineService = Objects.requireNonNull(optiFineService, "optiFineService");
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
        this.installerApprovalService = Objects.requireNonNull(
                installerApprovalService, "installerApprovalService");
        this.policyStore = Objects.requireNonNull(policyStore, "policyStore");
    }

    public void setInstallerApproval(InstallerApproval approval) {
        installerApprovalService.setApproval(approval);
    }

    void initialize() {
        synchronized (policyLock) {
            DownloadTaskSnapshot before = policyStore.capture();
            policyStore.publish(loadDownloadPolicy());
            if (policyStore.capture().sourceRevision() != before.sourceRevision()) {
                cachedVersionManifest = null;
                loaderVersionCache.invalidateAll();
            }
        }
    }

    private DownloadPolicy loadDownloadPolicy() {
        int concurrency = DownloadConcurrency.DEFAULT;
        int maxEntries = SettingsService.DEFAULT_ARCHIVE_MAX_ENTRIES;
        long maxEntryMiB = SettingsService.DEFAULT_ARCHIVE_MAX_ENTRY_MIB;
        long maxTotalMiB = SettingsService.DEFAULT_ARCHIVE_MAX_TOTAL_MIB;
        DownloadSourceMode sourceMode = SettingsService.DEFAULT_DOWNLOAD_SOURCE;
        String customApi = "";
        try {
            concurrency = settingsService.downloadConcurrency();
        } catch (IOException e) {
            LOGGER.warn("无法读取下载并发设置，使用默认值 {}", DownloadConcurrency.DEFAULT, e);
        }
        try {
            maxEntries = settingsService.archiveMaxEntries();
            maxEntryMiB = settingsService.archiveMaxEntryMiB();
            maxTotalMiB = settingsService.archiveMaxTotalMiB();
        } catch (IOException e) {
            LOGGER.warn("无法读取压缩包限制，使用默认值", e);
        }
        try {
            sourceMode = settingsService.downloadSourceMode();
            customApi = settingsService.customDownloadApi();
        } catch (IOException e) {
            LOGGER.warn("无法读取下载源设置，使用默认值 {}", SettingsService.DEFAULT_DOWNLOAD_SOURCE, e);
        }
        return new DownloadPolicy(concurrency, maxEntries, maxEntryMiB, maxTotalMiB,
                sourceMode, customApi);
    }

    public int downloadConcurrency() {
        return currentPolicy().concurrency();
    }

    public void setDownloadConcurrency(int value) throws IOException {
        synchronized (policyLock) {
            DownloadPolicy previous = currentPolicy();
            DownloadPolicy candidate = previous.withConcurrency(value);
            settingsService.setDownloadConcurrency(value);
            publishIfChanged(previous, candidate);
        }
    }

    public int archiveMaxEntries() {
        return currentPolicy().archiveMaxEntries();
    }

    public long archiveMaxEntryMiB() {
        return currentPolicy().archiveMaxEntryMiB();
    }

    public long archiveMaxTotalMiB() {
        return currentPolicy().archiveMaxTotalMiB();
    }

    public void setArchiveExtractionLimits(int maxEntries, long maxEntryMiB, long maxTotalMiB)
            throws IOException {
        synchronized (policyLock) {
            DownloadPolicy previous = currentPolicy();
            DownloadPolicy candidate = previous.withArchiveLimits(
                    maxEntries, maxEntryMiB, maxTotalMiB);
            settingsService.setArchiveExtractionLimits(maxEntries, maxEntryMiB, maxTotalMiB);
            publishIfChanged(previous, candidate);
        }
    }

    public DownloadSourceMode downloadSourceMode() {
        return currentPolicy().sourceMode();
    }

    public String customDownloadApi() {
        return currentPolicy().customDownloadApi();
    }

    public void setDownloadSource(DownloadSourceMode mode, String customApi) throws IOException {
        Objects.requireNonNull(mode, "mode");
        String value = customApi == null ? "" : customApi.trim();
        synchronized (policyLock) {
            DownloadTaskSnapshot before = policyStore.capture();
            DownloadPolicy previous = before.policy();
            DownloadPolicy candidate = previous.withSource(mode, value);
            DownloadSourceSnapshot.create(mode, candidate.customDownloadApi());
            settingsService.setDownloadSource(mode, value);
            publishIfChanged(previous, candidate);
            if (policyStore.capture().sourceRevision() != before.sourceRevision()) {
                cachedVersionManifest = null;
                loaderVersionCache.invalidateAll();
            }
        }
    }

    public boolean isValidCustomDownloadApi(String customApi) {
        return DownloadSourceFactory.isValidCustomApi(customApi);
    }

    /**
     * 查询指定加载器或配套 API 是否支持该 Minecraft 版本。
     *
     * <p>loader 取值：fabric、fabric-api、quilt、quilt-api、forge、neoforge、optifine。</p>
     */
    public boolean isLoaderSupported(String loader, String gameVersion) {
        return LoaderSupport.isSupported(loaderKind(loader), gameVersion);
    }

    public DownloadTaskSnapshot captureTaskSnapshot() {
        return policyStore.capture();
    }

    public VersionManifest fetchVersionManifest() throws IOException, InterruptedException {
        return fetchVersionManifest(captureTaskSnapshot());
    }

    public VersionManifest fetchVersionManifest(DownloadTaskSnapshot snapshot)
            throws IOException, InterruptedException {
        DownloadTaskSnapshot actual = Objects.requireNonNull(snapshot, "snapshot");
        CachedVersionManifest cached = cachedVersionManifest;
        if (cached != null
                && cached.matches(actual)
                && isCurrentSource(actual)
                && Instant.now().isBefore(cached.expiresAt())) {
            return cached.manifest();
        }

        long requestSequence;
        synchronized (policyLock) {
            requestSequence = ++manifestRequestSequence;
        }
        ManifestFetchResult result = versionManifestService.fetchManifestResult(
                MANIFEST_URI,
                dataDirectory.resolve("cache").resolve("version_manifest_v2.json"),
                actual.sources()
        );
        VersionManifest manifest = result.manifest();
        synchronized (policyLock) {
            if (shouldPublishManifest(result, requestSequence,
                    latestPublishedManifestSequence, isCurrentSource(actual))) {
                cachedVersionManifest = new CachedVersionManifest(
                        manifest, Instant.now().plus(VERSION_MANIFEST_CACHE_TTL),
                        actual.sourceRevision(), actual.sources());
                latestPublishedManifestSequence = requestSequence;
            }
        }
        return manifest;
    }

    public ModSearchPage searchMods(ModSearchQuery query)
            throws IOException, InterruptedException {
        return modService.search(query);
    }

    public ModProjectDetail fetchModProject(ModSource source, String projectId)
            throws IOException, InterruptedException {
        return modService.project(source, projectId);
    }

    public ModDownloadResult downloadMod(
            ModFile file, Path gameDirectory, String instanceId,
            VersionIsolationMode isolationMode, DownloadListener listener)
            throws IOException, InterruptedException {
        return downloadMod(file, gameDirectory, instanceId, isolationMode, listener,
                new DownloadCancellationToken());
    }

    public ModDownloadResult downloadMod(
            ModFile file, Path gameDirectory, String instanceId,
            VersionIsolationMode isolationMode, DownloadListener listener,
            DownloadCancellationToken token)
            throws IOException, InterruptedException {
        return downloadMod(file, gameDirectory, instanceId, isolationMode,
                captureTaskSnapshot(), listener, token);
    }

    public ModDownloadResult downloadMod(
            ModFile file, Path gameDirectory, String instanceId,
            VersionIsolationMode isolationMode, DownloadTaskSnapshot snapshot,
            DownloadListener listener, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        return modService.download(file, ModContentType.MOD, gameDirectory, instanceId,
                isolationMode, Objects.requireNonNull(snapshot, "snapshot"), listener, token);
    }

    public ModDownloadResult downloadContent(
            ModContentType type, ModFile file, Path gameDirectory, String instanceId,
            VersionIsolationMode isolationMode, DownloadListener listener)
            throws IOException, InterruptedException {
        return downloadContent(type, file, gameDirectory, instanceId, isolationMode, listener,
                new DownloadCancellationToken());
    }

    public ModDownloadResult downloadContent(
            ModContentType type, ModFile file, Path gameDirectory, String instanceId,
            VersionIsolationMode isolationMode, DownloadListener listener,
            DownloadCancellationToken token)
            throws IOException, InterruptedException {
        return downloadContent(type, file, gameDirectory, instanceId, isolationMode,
                captureTaskSnapshot(), listener, token);
    }

    public ModDownloadResult downloadContent(
            ModContentType type, ModFile file, Path gameDirectory, String instanceId,
            VersionIsolationMode isolationMode, DownloadTaskSnapshot snapshot,
            DownloadListener listener, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        return modService.download(file, type, gameDirectory, instanceId, isolationMode,
                Objects.requireNonNull(snapshot, "snapshot"), listener, token);
    }

    public ModDownloadResult installModpack(
            ModFile file, Path gameDirectory, String instanceName,
            DownloadListener listener, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        return installModpack(file, gameDirectory, instanceName, captureTaskSnapshot(),
                listener, token);
    }

    public ModDownloadResult installModpack(
            ModFile file, Path gameDirectory, String instanceName,
            DownloadTaskSnapshot snapshot, DownloadListener listener,
            DownloadCancellationToken token)
            throws IOException, InterruptedException {
        return modpackInstaller.install(file, gameDirectory, instanceName,
                Objects.requireNonNull(snapshot, "snapshot"), listener, token);
    }

    public boolean curseForgeConfigured() {
        return modService.curseForgeConfigured();
    }

    public byte[] loadModIcon(String iconUrl) throws IOException, InterruptedException {
        return modIconService.load(iconUrl);
    }

    public InstalledVersion installInstance(InstallRequest request, DownloadListener listener,
            DownloadCancellationToken token) throws IOException, InterruptedException {
        InstallRequest actual = Objects.requireNonNull(request, "request");
        DownloadTaskSnapshot snapshot = captureTaskSnapshot();
        return installInstance(actual, resolveInstallIsolationMode(actual), snapshot,
                listener, token);
    }

    public InstalledVersion installInstance(InstallRequest request,
            VersionIsolationMode isolationMode, DownloadListener listener,
            DownloadCancellationToken token) throws IOException, InterruptedException {
        return installInstance(request, isolationMode, captureTaskSnapshot(), listener, token);
    }

    public InstalledVersion installInstance(InstallRequest request,
            VersionIsolationMode isolationMode, DownloadTaskSnapshot snapshot,
            DownloadListener listener, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        return dispatcher.installNew(Objects.requireNonNull(request, "request"),
                Objects.requireNonNull(isolationMode, "isolationMode"),
                Objects.requireNonNull(snapshot, "snapshot"), listener, token);
    }

    private VersionIsolationMode resolveInstallIsolationMode(InstallRequest request)
            throws IOException {
        if (request.loader() instanceof LoaderSpec.Forge forge && forge.optiFine().isPresent()) {
            return settingsService.versionIsolationMode();
        }
        return VersionIsolationMode.FULL;
    }

    private InstalledVersion installLegacy(String gameVersion, String instanceId, Path directory,
            LoaderSpec loader, DownloadListener listener, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        InstallRequest request;
        try {
            request = new InstallRequest(gameVersion, InstanceId.of(instanceId), directory, loader);
        } catch (BackendRuntimeException e) {
            throw new BackendException(e.error(), e);
        }
        DownloadTaskSnapshot snapshot = captureTaskSnapshot();
        return installInstance(request, resolveInstallIsolationMode(request), snapshot,
                listener, token);
    }

    public InstalledVersion installVersion(
            String versionId, Path gameDirectory, DownloadListener listener)
            throws IOException, InterruptedException {
        return installVersion(versionId, versionId, gameDirectory, listener);
    }

    public InstalledVersion installVersion(
            String versionId, String instanceId, Path gameDirectory, DownloadListener listener)
            throws IOException, InterruptedException {
        return installVersion(versionId, instanceId, gameDirectory, listener,
                new DownloadCancellationToken());
    }

    public InstalledVersion installVersion(
            String versionId, String instanceId, Path gameDirectory, DownloadListener listener,
            DownloadCancellationToken token)
            throws IOException, InterruptedException {
        return installLegacy(versionId, instanceId, gameDirectory,
                new LoaderSpec.Vanilla(),
                listener, token);
    }

    public List<FabricLoaderVersion> fetchFabricLoaderVersions(String gameVersion)
            throws IOException, InterruptedException {
        return fetchFabricLoaderVersions(gameVersion, captureTaskSnapshot());
    }

    public List<FabricLoaderVersion> fetchFabricLoaderVersions(String gameVersion,
            DownloadTaskSnapshot snapshot) throws IOException, InterruptedException {
        DownloadTaskSnapshot actual = Objects.requireNonNull(snapshot, "snapshot");
        return getLoaderVersions(LoaderVersionCache.Kind.FABRIC_LOADER, gameVersion, actual,
                () -> fabricService.fetchLoaderVersions(gameVersion, actual.sources()));
    }

    public List<FabricApiVersion> fetchFabricApiVersions(String gameVersion)
            throws IOException, InterruptedException {
        return fetchFabricApiVersions(gameVersion, captureTaskSnapshot());
    }

    public List<FabricApiVersion> fetchFabricApiVersions(String gameVersion,
            DownloadTaskSnapshot snapshot) throws IOException, InterruptedException {
        DownloadTaskSnapshot actual = Objects.requireNonNull(snapshot, "snapshot");
        return getLoaderVersions(LoaderVersionCache.Kind.FABRIC_API, gameVersion, actual,
                () -> fabricService.fetchApiVersions(gameVersion, actual.sources()));
    }

    public InstalledVersion installFabricVersion(
            String gameVersion, String instanceId, String loaderVersion,
            FabricApiVersion apiVersion, Path gameDirectory, DownloadListener listener)
            throws IOException, InterruptedException {
        return installFabricVersion(gameVersion, instanceId, loaderVersion, apiVersion,
                gameDirectory, listener, new DownloadCancellationToken());
    }

    public InstalledVersion installFabricVersion(
            String gameVersion, String instanceId, String loaderVersion,
            FabricApiVersion apiVersion, Path gameDirectory, DownloadListener listener,
            DownloadCancellationToken token)
            throws IOException, InterruptedException {
        return installLegacy(gameVersion, instanceId, gameDirectory,
                new LoaderSpec.Fabric(loaderVersion, Optional.ofNullable(apiVersion)),
                listener, token);
    }

    public List<ForgeVersion> fetchForgeVersions(String gameVersion)
            throws IOException, InterruptedException {
        return fetchForgeVersions(gameVersion, captureTaskSnapshot());
    }

    public List<ForgeVersion> fetchForgeVersions(String gameVersion,
            DownloadTaskSnapshot snapshot) throws IOException, InterruptedException {
        DownloadTaskSnapshot actual = Objects.requireNonNull(snapshot, "snapshot");
        return getLoaderVersions(LoaderVersionCache.Kind.FORGE, gameVersion, actual,
                () -> forgeService.fetchVersions(gameVersion, actual.sources()));
    }

    public List<NeoForgeVersion> fetchNeoForgeVersions(String gameVersion)
            throws IOException, InterruptedException {
        return fetchNeoForgeVersions(gameVersion, captureTaskSnapshot());
    }

    public List<NeoForgeVersion> fetchNeoForgeVersions(String gameVersion,
            DownloadTaskSnapshot snapshot) throws IOException, InterruptedException {
        DownloadTaskSnapshot actual = Objects.requireNonNull(snapshot, "snapshot");
        return getLoaderVersions(LoaderVersionCache.Kind.NEOFORGE, gameVersion, actual,
                () -> neoForgeService.fetchVersions(gameVersion, actual.sources()));
    }

    public InstalledVersion installForgeVersion(
            String gameVersion, String instanceId, ForgeVersion version,
            Path gameDirectory, DownloadListener listener)
            throws IOException, InterruptedException {
        return installForgeVersion(gameVersion, instanceId, version, gameDirectory, listener,
                new DownloadCancellationToken());
    }

    public InstalledVersion installForgeVersion(
            String gameVersion, String instanceId, ForgeVersion version,
            Path gameDirectory, DownloadListener listener, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        return installLegacy(gameVersion, instanceId, gameDirectory,
                new LoaderSpec.Forge(version, Optional.empty()),
                listener, token);
    }

    public InstalledVersion installNeoForgeVersion(
            String gameVersion, String instanceId, NeoForgeVersion version,
            Path gameDirectory, DownloadListener listener)
            throws IOException, InterruptedException {
        return installNeoForgeVersion(gameVersion, instanceId, version, gameDirectory, listener,
                new DownloadCancellationToken());
    }

    public InstalledVersion installNeoForgeVersion(
            String gameVersion, String instanceId, NeoForgeVersion version,
            Path gameDirectory, DownloadListener listener, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        return installLegacy(gameVersion, instanceId, gameDirectory,
                new LoaderSpec.NeoForge(version),
                listener, token);
    }

    public List<OptiFineVersion> fetchOptiFineVersions(String gameVersion)
            throws IOException, InterruptedException {
        return fetchOptiFineVersions(gameVersion, captureTaskSnapshot());
    }

    public List<OptiFineVersion> fetchOptiFineVersions(String gameVersion,
            DownloadTaskSnapshot snapshot) throws IOException, InterruptedException {
        DownloadTaskSnapshot actual = Objects.requireNonNull(snapshot, "snapshot");
        return getLoaderVersions(LoaderVersionCache.Kind.OPTIFINE, gameVersion, actual,
                () -> optiFineService.fetchVersions(gameVersion, actual.sources()));
    }

    public List<QuiltLoaderVersion> fetchQuiltLoaderVersions(String gameVersion)
            throws IOException, InterruptedException {
        return fetchQuiltLoaderVersions(gameVersion, captureTaskSnapshot());
    }

    public List<QuiltLoaderVersion> fetchQuiltLoaderVersions(String gameVersion,
            DownloadTaskSnapshot snapshot) throws IOException, InterruptedException {
        DownloadTaskSnapshot actual = Objects.requireNonNull(snapshot, "snapshot");
        return getLoaderVersions(LoaderVersionCache.Kind.QUILT_LOADER, gameVersion, actual,
                () -> quiltService.fetchLoaderVersions(gameVersion, actual.sources()));
    }

    public List<QuiltApiVersion> fetchQuiltApiVersions(String gameVersion)
            throws IOException, InterruptedException {
        return fetchQuiltApiVersions(gameVersion, captureTaskSnapshot());
    }

    public List<QuiltApiVersion> fetchQuiltApiVersions(String gameVersion,
            DownloadTaskSnapshot snapshot) throws IOException, InterruptedException {
        DownloadTaskSnapshot actual = Objects.requireNonNull(snapshot, "snapshot");
        return getLoaderVersions(LoaderVersionCache.Kind.QUILT_API, gameVersion, actual,
                () -> quiltService.fetchApiVersions(gameVersion, actual.sources()));
    }

    public InstalledVersion installQuiltVersion(
            String gameVersion, String instanceId, String loaderVersion,
            QuiltApiVersion apiVersion, Path gameDirectory, DownloadListener listener)
            throws IOException, InterruptedException {
        return installQuiltVersion(gameVersion, instanceId, loaderVersion, apiVersion,
                gameDirectory, listener, new DownloadCancellationToken());
    }

    public InstalledVersion installQuiltVersion(
            String gameVersion, String instanceId, String loaderVersion,
            QuiltApiVersion apiVersion, Path gameDirectory, DownloadListener listener,
            DownloadCancellationToken token)
            throws IOException, InterruptedException {
        return installLegacy(gameVersion, instanceId, gameDirectory,
                new LoaderSpec.Quilt(loaderVersion, Optional.ofNullable(apiVersion)),
                listener, token);
    }

    public InstalledVersion installForgeOptiFineVersion(
            String gameVersion, String instanceId, ForgeVersion forgeVersion,
            OptiFineVersion optiFineVersion, Path gameDirectory, DownloadListener listener)
            throws IOException, InterruptedException {
        return installForgeOptiFineVersion(gameVersion, instanceId, forgeVersion,
                optiFineVersion, gameDirectory, listener, new DownloadCancellationToken());
    }

    public InstalledVersion installForgeOptiFineVersion(
            String gameVersion, String instanceId, ForgeVersion forgeVersion,
            OptiFineVersion optiFineVersion, Path gameDirectory, DownloadListener listener,
            DownloadCancellationToken token)
            throws IOException, InterruptedException {
        return installLegacy(gameVersion, instanceId, gameDirectory,
                new LoaderSpec.Forge(forgeVersion, Optional.of(optiFineVersion)),
                listener, token);
    }

    public InstalledVersion installOptiFineVersion(
            String gameVersion, String instanceId, OptiFineVersion optiFineVersion,
            Path gameDirectory, DownloadListener listener)
            throws IOException, InterruptedException {
        return installOptiFineVersion(gameVersion, instanceId, optiFineVersion,
                gameDirectory, listener, new DownloadCancellationToken());
    }

    public InstalledVersion installOptiFineVersion(
            String gameVersion, String instanceId, OptiFineVersion optiFineVersion,
            Path gameDirectory, DownloadListener listener, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        return installLegacy(gameVersion, instanceId, gameDirectory,
                new LoaderSpec.OptiFine(optiFineVersion), listener, token);
    }

    private DownloadPolicy currentPolicy() {
        return policyStore.capture().policy();
    }

    private <T> List<T> getLoaderVersions(LoaderVersionCache.Kind kind, String gameVersion,
            DownloadTaskSnapshot snapshot, LoaderVersionCache.LoaderSupplier<T> supplier)
            throws IOException, InterruptedException {
        if (!LoaderSupport.isSupported(supportKind(kind), gameVersion)) {
            return List.of();
        }
        return loaderVersionCache.get(kind, gameVersion, snapshot.sourceRevision(),
                () -> isCurrentSource(snapshot), supplier);
    }

    private static LoaderSupport.Kind supportKind(LoaderVersionCache.Kind kind) {
        return switch (kind) {
            case FABRIC_LOADER -> LoaderSupport.Kind.FABRIC_LOADER;
            case FABRIC_API -> LoaderSupport.Kind.FABRIC_API;
            case QUILT_LOADER -> LoaderSupport.Kind.QUILT_LOADER;
            case QUILT_API -> LoaderSupport.Kind.QUILT_API;
            case FORGE -> LoaderSupport.Kind.FORGE;
            case NEOFORGE -> LoaderSupport.Kind.NEOFORGE;
            case OPTIFINE -> LoaderSupport.Kind.OPTIFINE;
        };
    }

    private static LoaderSupport.Kind loaderKind(String loader) {
        return switch (Objects.requireNonNull(loader, "loader")) {
            case "fabric" -> LoaderSupport.Kind.FABRIC_LOADER;
            case "fabric-api" -> LoaderSupport.Kind.FABRIC_API;
            case "quilt" -> LoaderSupport.Kind.QUILT_LOADER;
            case "quilt-api" -> LoaderSupport.Kind.QUILT_API;
            case "forge" -> LoaderSupport.Kind.FORGE;
            case "neoforge" -> LoaderSupport.Kind.NEOFORGE;
            case "optifine" -> LoaderSupport.Kind.OPTIFINE;
            default -> throw new IllegalArgumentException("未知加载器: " + loader);
        };
    }

    private boolean isCurrentSource(DownloadTaskSnapshot snapshot) {
        DownloadTaskSnapshot current = policyStore.capture();
        return current.sourceRevision() == snapshot.sourceRevision()
                && current.sources() == snapshot.sources();
    }

    static boolean shouldPublishManifest(ManifestFetchResult result, long requestSequence,
            long latestPublishedSequence, boolean currentSource) {
        return result.origin() == ManifestFetchResult.Origin.NETWORK
                && currentSource
                && requestSequence > latestPublishedSequence;
    }

    private void publishIfChanged(DownloadPolicy previous, DownloadPolicy candidate) {
        if (!candidate.equals(previous)) {
            policyStore.publish(candidate);
        }
    }

    private record CachedVersionManifest(VersionManifest manifest, Instant expiresAt,
                                         long sourceRevision, DownloadSourceSnapshot sources) {
        private boolean matches(DownloadTaskSnapshot snapshot) {
            return sourceRevision == snapshot.sourceRevision()
                    && sources == snapshot.sources();
        }
    }

}
