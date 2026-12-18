package org.chs.camlauncher.backend.loader;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadStage;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.io.DownloadExecutor;
import org.chs.camlauncher.backend.download.model.DownloadItem;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;

import java.io.IOException;
import java.nio.file.Path;

/**
 * 外部 installer 的统一下载入口，保留各加载器自己的阶段名与校验器。
 */
public final class InstallerDownloader {
    private InstallerDownloader() {
    }

    public static void download(
            InstallerArtifact artifact,
            Path destination,
            String stageKey,
            String stageArgument,
            FileDownloader fileDownloader,
            DownloadSourceProvider sourceProvider,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        download(artifact, destination, stageKey, stageArgument, fileDownloader,
                sourceProvider.snapshot(), listener, token);
    }

    public static void download(
            InstallerArtifact artifact,
            Path destination,
            String stageKey,
            String stageArgument,
            FileDownloader fileDownloader,
            DownloadSourceSnapshot sources,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        DownloadListener.notifyStage(listener, stageArgument == null
                ? DownloadStage.of(stageKey)
                : DownloadStage.of(stageKey, stageArgument));
        token.throwIfCancelled();
        DownloadExecutor.downloadSingle(new DownloadItem(
                        artifact.loaderName() + " installer",
                        sources.candidates(artifact.uri()),
                        destination,
                        artifact.sha1(),
                        -1
                ),
                listener,
                (item, itemListener) -> fileDownloader.download(
                        item, itemListener, artifact.validator(), token),
                token);
    }
}
