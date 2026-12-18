package org.chs.camlauncher.backend.loader;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadStage;
import org.chs.camlauncher.backend.download.RetryPolicy;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.io.DownloadExecutor;
import org.chs.camlauncher.backend.download.model.DownloadItem;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.io.SafePaths;
import org.chs.camlauncher.backend.metadata.model.Library;
import org.chs.camlauncher.backend.metadata.model.LibraryArtifact;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 预下载 installer 依赖库；优先使用 installer 内嵌文件，失败后按固定轮次重试远程源。
 */
final class InstallerLibraryDownloader {
    /**
     * 首轮失败后的重试轮次上限。
     *
     * <p>每轮都会把全部候选源各试一次；永久失效的坐标（404、写错的 group:artifact）
     * 如果没有轮次上限，安装任务会永远停在进度页，只能由用户取消。这里按
     * “10 轮 × 5 秒”给足约 50 秒的重试窗口，仍然失败就抛出明确错误，
     * 让界面显示是哪一批库下载不下来。</p>
     */
    static final int DEFAULT_MAX_RETRY_ROUNDS = 10;
    private static final Logger LOGGER = LogManager.getLogger(InstallerLibraryDownloader.class);
    private final FileDownloader fileDownloader;
    private final Duration retryDelay;
    private final int concurrency;
    private final DownloadSourceSnapshot sources;
    private final InstallerArchive archive;
    private final int maxRetryRounds;

    InstallerLibraryDownloader(
            FileDownloader fileDownloader,
            Duration retryDelay,
            int concurrency,
            List<DownloadSource> sources,
            InstallerArchive archive
    ) {
        this(fileDownloader, retryDelay, concurrency,
                DownloadSourceSnapshot.of(DownloadSourceMode.OFFICIAL, "", sources),
                archive, DEFAULT_MAX_RETRY_ROUNDS);
    }

    InstallerLibraryDownloader(
            FileDownloader fileDownloader,
            Duration retryDelay,
            int concurrency,
            List<DownloadSource> sources,
            InstallerArchive archive,
            int maxRetryRounds
    ) {
        this(fileDownloader, retryDelay, concurrency,
                DownloadSourceSnapshot.of(DownloadSourceMode.OFFICIAL, "", sources),
                archive, maxRetryRounds);
    }

    InstallerLibraryDownloader(
            FileDownloader fileDownloader,
            Duration retryDelay,
            int concurrency,
            DownloadSourceProvider sourceProvider,
            InstallerArchive archive
    ) {
        this(fileDownloader, retryDelay, concurrency, sourceProvider.snapshot(), archive,
                DEFAULT_MAX_RETRY_ROUNDS);
    }

    InstallerLibraryDownloader(
            FileDownloader fileDownloader,
            Duration retryDelay,
            int concurrency,
            DownloadSourceProvider sourceProvider,
            InstallerArchive archive,
            int maxRetryRounds
    ) {
        this(fileDownloader, retryDelay, concurrency, sourceProvider.snapshot(), archive,
                maxRetryRounds);
    }

    InstallerLibraryDownloader(
            FileDownloader fileDownloader,
            Duration retryDelay,
            int concurrency,
            DownloadSourceSnapshot sources,
            InstallerArchive archive
    ) {
        this(fileDownloader, retryDelay, concurrency, sources, archive,
                DEFAULT_MAX_RETRY_ROUNDS);
    }

    InstallerLibraryDownloader(
            FileDownloader fileDownloader,
            Duration retryDelay,
            int concurrency,
            DownloadSourceSnapshot sources,
            InstallerArchive archive,
            int maxRetryRounds
    ) {
        this.fileDownloader = Objects.requireNonNull(fileDownloader, "fileDownloader");
        this.retryDelay = Objects.requireNonNull(retryDelay, "retryDelay");
        this.concurrency = concurrency;
        this.sources = Objects.requireNonNull(sources, "sources");
        this.archive = Objects.requireNonNull(archive, "archive");
        if (maxRetryRounds < 0) {
            throw new IllegalArgumentException("maxRetryRounds must not be negative");
        }
        this.maxRetryRounds = maxRetryRounds;
    }

    private static String rootCauseMessage(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank()
                ? current.getClass().getSimpleName()
                : message;
    }

    private static String failureMessage(Throwable failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? rootCauseMessage(failure) : message;
    }

    void download(
            String loaderName,
            Path staging,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        List<DownloadItem> downloads = collect(staging);
        if (downloads.isEmpty()) {
            return;
        }

        DownloadListener.notifyStage(listener,
                DownloadStage.of("loader.libraries.download", loaderName));
        try {
            DownloadExecutor.download(
                    downloads,
                    concurrency,
                    listener,
                    (item, itemListener) -> fileDownloader.download(
                            item, itemListener, null, token),
                    token
            );
            return;
        } catch (IOException e) {
            LOGGER.warn("{} 安装器库首轮下载失败，将每隔 {} 秒继续尝试: {}",
                    loaderName, retryDelay.toSeconds(), failureMessage(e));
        }

        IOException lastFailure = null;
        for (int retryRound = 1; retryRound <= maxRetryRounds; retryRound++) {
            awaitRetry(token);
            try {
                DownloadListener.notifyPlanRetry(listener);
                DownloadExecutor.download(
                        downloads,
                        concurrency,
                        listener,
                        (item, itemListener) -> fileDownloader.downloadOneRound(
                                item, itemListener, null, token),
                        token
                );
                return;
            } catch (IOException e) {
                lastFailure = e;
                LOGGER.warn("{} 安装器库第 {} 轮重试失败（上限 {} 轮），稍后继续: {}",
                        loaderName, retryRound, maxRetryRounds, failureMessage(e));
            }
        }
        throw new BackendException(
                BackendError.of("loader.libraries.downloadFailed", loaderName, maxRetryRounds),
                lastFailure);
    }

    private List<DownloadItem> collect(Path staging) throws IOException {
        Map<Path, DownloadItem> items = new LinkedHashMap<>();
        for (Library library : archive.libraries()) {
            String relativePath = LibraryArtifact.relativePath(library);
            if (relativePath == null || relativePath.isBlank()) {
                continue;
            }

            Path destination = SafePaths.resolveUnder(
                    staging.resolve("libraries"), relativePath, "installer library");
            String sha1 = LibraryArtifact.sha1(library);
            Long size = LibraryArtifact.size(library);
            if (archive.extractBundledLibrary(relativePath, destination, sha1, size)) {
                continue;
            }

            String url = LibraryArtifact.downloadUrl(library);
            if (url == null || url.isBlank()) {
                continue;
            }
            items.putIfAbsent(destination.toAbsolutePath().normalize(), new DownloadItem(
                    library.name(),
                    sources.candidates(url),
                    destination,
                    sha1,
                    size == null ? -1 : size
            ));
        }
        return List.copyOf(items.values());
    }

    private void awaitRetry(DownloadCancellationToken token) throws InterruptedException {
        RetryPolicy.sleep(retryDelay, token);
    }
}
