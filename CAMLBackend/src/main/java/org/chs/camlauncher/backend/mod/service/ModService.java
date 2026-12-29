package org.chs.camlauncher.backend.mod.service;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadIntegrity;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.instance.install.InstanceInstallLock;
import org.chs.camlauncher.backend.instance.layout.InstanceLayout;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.instance.name.InstanceNameRules;
import org.chs.camlauncher.backend.io.ArchiveExtractionGuard;
import org.chs.camlauncher.backend.io.SafePaths;
import org.chs.camlauncher.backend.mod.model.*;
import org.chs.camlauncher.backend.mod.source.CachingModSourceClient;
import org.chs.camlauncher.backend.mod.source.CurseForgeClient;
import org.chs.camlauncher.backend.mod.source.ModSourceClient;
import org.chs.camlauncher.backend.mod.source.ModrinthClient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * 聚合 Modrinth 与 CurseForge 的搜索、详情和文件下载。
 */
public final class ModService {
    private static final Logger LOGGER = LogManager.getLogger(ModService.class);
    private static final int MAX_SEARCH_PAGE_SIZE = 50;
    private static final int MIN_SEARCH_CHUNK_SIZE = 20;
    private final ModSourceClient modrinth;
    private final ModSourceClient curseForge;
    private final ModUpdateResolver updateResolver;
    private final FileDownloader fileDownloader;
    private volatile LegacyArchiveLimits legacyArchiveLimits = LegacyArchiveLimits.DEFAULTS;

    public ModService(ModrinthClient modrinth, CurseForgeClient curseForge,
                      FileDownloader fileDownloader) {
        this(new CachingModSourceClient(Objects.requireNonNull(modrinth, "modrinth")),
                new CachingModSourceClient(Objects.requireNonNull(curseForge, "curseForge")),
                fileDownloader);
    }

    private ModService(ModSourceClient modrinth, ModSourceClient curseForge,
                       FileDownloader fileDownloader) {
        this.modrinth = Objects.requireNonNull(modrinth, "modrinth");
        this.curseForge = Objects.requireNonNull(curseForge, "curseForge");
        this.updateResolver = new ModUpdateResolver(this.modrinth, this.curseForge);
        this.fileDownloader = Objects.requireNonNull(fileDownloader, "fileDownloader");
    }

    private static ModSearchQuery normalize(ModSearchQuery query) {
        Objects.requireNonNull(query, "query");
        return new ModSearchQuery(
                query.text() == null ? "" : query.text().trim(),
                query.source(),
                query.gameVersion() == null ? "" : query.gameVersion().trim(),
                query.loader(),
                Math.max(0, query.pageIndex()),
                Math.max(1, Math.min(MAX_SEARCH_PAGE_SIZE, query.pageSize())),
                query.type(),
                query.cursor()
        );
    }

    public boolean curseForgeConfigured() {
        return curseForge.available();
    }

    public void setArchiveExtractionLimits(int maxEntries, long maxEntryBytes, long maxTotalBytes) {
        new ArchiveExtractionGuard(maxEntries, maxEntryBytes, maxTotalBytes);
        this.legacyArchiveLimits = new LegacyArchiveLimits(
                maxEntries, maxEntryBytes, maxTotalBytes);
    }

    public ModSearchPage search(ModSearchQuery query) throws IOException, InterruptedException {
        ModSearchQuery normalized = normalize(query);
        if (!normalized.type().supportsModrinth()) {
            if (normalized.source() == ModSource.MODRINTH) {
                return emptyPage(normalized);
            }
            return curseForge.search(normalized);
        }
        if (!normalized.type().supportsCurseForge()) {
            if (normalized.source() == ModSource.CURSEFORGE) {
                return emptyPage(normalized);
            }
            return modrinth.search(normalized);
        }
        if (normalized.source() == ModSource.MODRINTH) {
            return modrinth.search(normalized);
        }
        if (normalized.source() == ModSource.CURSEFORGE) {
            return curseForge.search(normalized);
        }
        return searchAll(normalized);
    }

    private static ModSearchPage emptyPage(ModSearchQuery query) {
        return new ModSearchPage(List.of(), query.pageIndex(), query.pageSize(), 0, false);
    }

    public ModProjectDetail project(ModSource source, String projectId)
            throws IOException, InterruptedException {
        Objects.requireNonNull(source, "source");
        return switch (source) {
            case MODRINTH -> modrinth.project(projectId);
            case CURSEFORGE -> curseForge.project(projectId);
        };
    }

    public Map<Path, ModFile> resolveModUpdates(List<Path> files, String gameVersion, ModLoader loader)
            throws IOException, InterruptedException {
        return updateResolver.resolve(files, gameVersion, loader);
    }

    public ModDownloadResult download(
            ModFile file,
            Path gameDirectory,
            String instanceId,
            VersionIsolationMode isolationMode,
            DownloadListener listener
    ) throws IOException, InterruptedException {
        return download(file, ModContentType.MOD, gameDirectory, instanceId,
                isolationMode, listener, new DownloadCancellationToken());
    }

    public ModDownloadResult download(
            ModFile file,
            ModContentType type,
            Path gameDirectory,
            String instanceId,
            VersionIsolationMode isolationMode,
            DownloadListener listener
    ) throws IOException, InterruptedException {
        return download(file, type, gameDirectory, instanceId, isolationMode, listener,
                new DownloadCancellationToken());
    }

    public ModDownloadResult download(
            ModFile file,
            ModContentType type,
            Path gameDirectory,
            String instanceId,
            VersionIsolationMode isolationMode,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        LegacyArchiveLimits limits = legacyArchiveLimits;
        return downloadInternal(file, type, gameDirectory, instanceId, isolationMode,
                null, limits, listener, token);
    }

    public ModDownloadResult download(
            ModFile file,
            ModContentType type,
            Path gameDirectory,
            String instanceId,
            VersionIsolationMode isolationMode,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(snapshot, "snapshot");
        return downloadInternal(file, type, gameDirectory, instanceId, isolationMode,
                snapshot, null, listener, token);
    }

    private ModDownloadResult downloadInternal(
            ModFile file,
            ModContentType type,
            Path gameDirectory,
            String instanceId,
            VersionIsolationMode isolationMode,
            DownloadTaskSnapshot snapshot,
            LegacyArchiveLimits legacyLimits,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Objects.requireNonNull(isolationMode, "isolationMode");
        Objects.requireNonNull(token, "token");
        String instance = InstanceNameRules.validate(instanceId);
        ArchiveExtractionGuard worldGuard = type == ModContentType.WORLD
                ? (snapshot != null ? snapshot.newArchiveGuard() : legacyLimits.newGuard())
                : null;
        try (InstanceInstallLock ignored = InstanceInstallLock.acquire(gameDirectory, instance)) {
            if (type == ModContentType.WORLD) {
                return downloadWorld(file, gameDirectory, instance, isolationMode, worldGuard,
                        listener, token);
            }
            if (!file.hasDownloadUri()) {
                throw new BackendException(
                        BackendError.of("mod.error.downloadUrlMissing", file.name()));
            }
            Path contentDirectory = contentDirectory(
                    gameDirectory, instance, isolationMode, type);
            Path destination = SafePaths.resolveChild(
                    contentDirectory, file.fileName(), type.directoryName() + " file");
            if (type == ModContentType.MOD) {
                DownloadIntegrity integrity = downloadIntegrity(file);
                Path downloaded = ModDownloadTransaction.execute(
                        contentDirectory,
                        destination,
                        file.fileName(),
                        file.name(),
                        integrity,
                        file.size(),
                        listener,
                        token,
                        stagingDestination -> downloadFile(
                                file, stagingDestination, listener, token));
                LOGGER.info("Mod 下载完成: {} -> {}", file.name(), downloaded);
                return new DownloadedFile(downloaded, file);
            }
            DownloadedFile downloaded = downloadTo(file, destination, listener, token);
            String contentType = switch (type) {
                case MOD -> "Mod";
                case MODPACK -> "整合包";
                case SHADER -> "光影包";
                case RESOURCE_PACK -> "资源包";
                case WORLD -> "地图";
            };
            LOGGER.info("{} 下载完成: {} -> {}", contentType, file.name(), downloaded.path());
            return downloaded;
        }
    }

    /**
     * 把 Mod 文件下载到指定目标路径；调用方必须持有对应实例的写锁。
     */
    public DownloadedFile downloadTo(
            ModFile file,
            Path destination,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(token, "token");
        downloadFile(file, destination, listener, token);
        return new DownloadedFile(destination, file);
    }

    private void downloadFile(ModFile file, Path destination, DownloadListener listener,
                              DownloadCancellationToken token)
            throws IOException, InterruptedException {
        if (!file.hasDownloadUri()) {
            throw new BackendException(BackendError.of("mod.error.downloadUrlMissing", file.name()));
        }
        DownloadIntegrity integrity = downloadIntegrity(file);
        Map<String, String> headers = file.source() == ModSource.CURSEFORGE
                ? curseForge.downloadHeaders()
                : Map.of();
        fileDownloader.download(
                integrity.downloadItem(file.name(), file.downloadUris(), destination,
                        file.size(), headers),
                listener,
                integrity.validator(file.name()),
                token
        );
    }

    private static DownloadIntegrity downloadIntegrity(ModFile file) throws BackendException {
        DownloadIntegrity integrity = DownloadIntegrity.of(file.sha1(), file.md5());
        if (!integrity.hasAny()) {
            throw new BackendException(BackendError.of("mod.error.hashMissing", file.name()));
        }
        return integrity;
    }

    private ModDownloadResult downloadWorld(
            ModFile file,
            Path gameDirectory,
            String instanceId,
            VersionIsolationMode isolationMode,
            ArchiveExtractionGuard extractionGuard,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        if (!file.hasDownloadUri()) {
            throw new BackendException(BackendError.of("mod.error.downloadUrlMissing", file.name()));
        }
        String instance = InstanceNameRules.validate(instanceId);
        Path savesDirectory = contentDirectory(
                gameDirectory, instance, isolationMode, ModContentType.WORLD);
        Files.createDirectories(savesDirectory);
        Path archive = savesDirectory.resolve(".caml-world-" + UUID.randomUUID() + ".zip");
        try {
            downloadFile(file, archive, listener, token);
            Path installed = new WorldInstaller(extractionGuard)
                    .install(archive, savesDirectory, file.fileName(), token);
            LOGGER.info("地图下载完成: {} -> {}", file.name(), installed);
            return new InstalledContent(installed, file);
        } finally {
            Files.deleteIfExists(archive);
        }
    }

    public Path modsDirectory(Path gameDirectory, String instanceId,
                              VersionIsolationMode isolationMode) {
        return contentDirectory(gameDirectory, instanceId, isolationMode, ModContentType.MOD);
    }

    public Path contentDirectory(Path gameDirectory, String instanceId,
                                 VersionIsolationMode isolationMode, ModContentType type) {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Objects.requireNonNull(isolationMode, "isolationMode");
        Objects.requireNonNull(type, "type");
        return InstanceLayout.of(gameDirectory, instanceId)
                .contentDirectory(type.directoryName(), isolationMode);
    }

    private ModSearchPage searchAll(ModSearchQuery query)
            throws IOException, InterruptedException {
        if (!curseForge.available()) {
            return modrinth.search(query);
        }
        ModSearchCursor requestedCursor = ModSearchCursor.decode(query);
        boolean hasCursor = !query.cursor().isBlank() && requestedCursor != ModSearchCursor.START;
        int pageSize = query.pageSize();
        int chunkSize = Math.min(MAX_SEARCH_PAGE_SIZE,
                Math.max(MIN_SEARCH_CHUNK_SIZE, pageSize));
        int skip = hasCursor ? 0 : Math.max(0, query.pageIndex()) * pageSize;

        List<SearchState> states = List.of(
                new SearchState(modrinth, false, requestedCursor.modrinthOffset()),
                new SearchState(curseForge, true, requestedCursor.curseForgeOffset())
        );
        int skipped = 0;
        while (skipped < skip) {
            if (nextMerged(states, query, chunkSize) == null) {
                break;
            }
            skipped++;
        }
        List<ModProjectSummary> items = new ArrayList<>(pageSize);
        while (items.size() < pageSize) {
            ModProjectSummary next = nextMerged(states, query, chunkSize);
            if (next == null) {
                break;
            }
            items.add(next);
        }
        int total = states.stream().mapToInt(state -> state.totalCount).sum();
        int consumed = states.stream().mapToInt(state -> state.offset).sum();
        boolean hasNext = total > 0
                ? consumed < total
                : states.stream().anyMatch(state ->
                        !state.buffer.isEmpty() || !state.noMore);
        String nextCursor = hasNext
                ? new ModSearchCursor(states.get(0).offset, states.get(1).offset).encode(query)
                : "";
        return new ModSearchPage(List.copyOf(items), query.pageIndex(), pageSize,
                total, hasNext, nextCursor);
    }

    private static ModProjectSummary nextMerged(List<SearchState> states,
                                                 ModSearchQuery query,
                                                 int chunkSize)
            throws IOException, InterruptedException {
        SearchState bestState = null;
        ModProjectSummary bestItem = null;
        for (SearchState state : states) {
            ModProjectSummary head = state.peek(query, chunkSize);
            if (head != null && (bestItem == null || head.downloads() > bestItem.downloads())) {
                bestState = state;
                bestItem = head;
            }
        }
        if (bestState == null) {
            return null;
        }
        return bestState.poll(query, chunkSize);
    }

    private record LegacyArchiveLimits(int maxEntries, long maxEntryBytes, long maxTotalBytes) {
        private static final LegacyArchiveLimits DEFAULTS = new LegacyArchiveLimits(
                ArchiveExtractionGuard.DEFAULT_MAX_ENTRIES,
                ArchiveExtractionGuard.DEFAULT_MAX_ENTRY_BYTES,
                ArchiveExtractionGuard.DEFAULT_MAX_TOTAL_BYTES);

        private ArchiveExtractionGuard newGuard() {
            return new ArchiveExtractionGuard(maxEntries, maxEntryBytes, maxTotalBytes);
        }
    }

    private static final class SearchState {
        private final ModSourceClient client;
        private final boolean tolerateFailure;
        private final Deque<ModProjectSummary> buffer = new ArrayDeque<>();
        private int offset;
        private int totalCount;
        private boolean noMore;

        private SearchState(ModSourceClient client, boolean tolerateFailure, int offset) {
            this.client = client;
            this.tolerateFailure = tolerateFailure;
            this.offset = Math.max(0, offset);
        }

        private ModProjectSummary peek(ModSearchQuery query, int chunkSize)
                throws IOException, InterruptedException {
            fill(query, chunkSize);
            return buffer.peekFirst();
        }

        private ModProjectSummary poll(ModSearchQuery query, int chunkSize)
                throws IOException, InterruptedException {
            ModProjectSummary item = peek(query, chunkSize);
            if (item != null) {
                buffer.removeFirst();
                offset++;
            }
            return item;
        }

        private void fill(ModSearchQuery query, int chunkSize)
                throws IOException, InterruptedException {
            if (!buffer.isEmpty() || noMore) {
                return;
            }
            try {
                ModSearchPage page = client.search(query, offset, chunkSize);
                totalCount = page.totalCount();
                List<ModProjectSummary> items = page.items().stream()
                        .sorted(Comparator.comparingLong(ModProjectSummary::downloads).reversed())
                        .toList();
                if (items.isEmpty()) {
                    noMore = true;
                    return;
                }
                buffer.addAll(items);
                if (!page.hasNext()) {
                    noMore = true;
                }
            } catch (IOException | RuntimeException e) {
                if (!tolerateFailure) {
                    throw e;
                }
                LOGGER.warn("{} 搜索失败，仅显示其他来源结果", client.source(), e);
                noMore = true;
            }
        }
    }
}
