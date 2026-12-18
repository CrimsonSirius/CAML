package org.chs.camlauncher.backend.loader.fabric;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.install.SharedLibraryTransaction;
import org.chs.camlauncher.backend.instance.install.VersionInstaller;
import org.chs.camlauncher.backend.loader.ProfileLoaderInstaller;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * 原版 + Fabric Loader + 可选 Fabric API 的安装编排。
 */
public final class FabricInstaller {
    private final ProfileLoaderInstaller installer;

    public FabricInstaller(
            VersionInstaller versionInstaller,
            FabricService fabricService,
            FileDownloader fileDownloader,
            URI manifestUri,
            Path manifestCacheFile
    ) {
        this(versionInstaller, fabricService, fileDownloader, manifestUri, manifestCacheFile,
                DownloadSourceProvider.defaults());
    }

    public FabricInstaller(
            VersionInstaller versionInstaller,
            FabricService fabricService,
            FileDownloader fileDownloader,
            URI manifestUri,
            Path manifestCacheFile,
            DownloadSourceProvider sourceProvider
    ) {
        Objects.requireNonNull(versionInstaller, "versionInstaller");
        FabricService service = Objects.requireNonNull(fabricService, "fabricService");
        this.installer = ProfileLoaderInstaller.withSnapshotSource(
                versionInstaller,
                Objects.requireNonNull(fileDownloader, "fileDownloader"),
                Objects.requireNonNull(manifestUri, "manifestUri"),
                Objects.requireNonNull(manifestCacheFile, "manifestCacheFile"),
                Objects.requireNonNull(sourceProvider, "sourceProvider"),
                "Fabric",
                "fabric",
                "Fabric API",
                (gameVersion, loaderVersion) ->
                        service.fetchLoaderProfile(gameVersion, loaderVersion),
                (gameVersion, loaderVersion, sources) ->
                        service.fetchLoaderProfile(gameVersion, loaderVersion, sources)
        );
    }

    public void setSources(List<DownloadSource> sources) {
        installer.setSources(sources);
    }

    public InstalledVersion install(
            String gameVersion,
            String instanceId,
            String loaderVersion,
            FabricApiVersion apiVersion,
            Path gameDirectory,
            DownloadListener listener
    ) throws IOException, InterruptedException {
        return installer.install(gameVersion, instanceId, loaderVersion, apiVersion,
                gameDirectory, listener);
    }

    public InstalledVersion install(
            String gameVersion,
            String instanceId,
            String loaderVersion,
            FabricApiVersion apiVersion,
            Path gameDirectory,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener
    ) throws IOException, InterruptedException {
        return installer.install(gameVersion, instanceId, loaderVersion, apiVersion,
                gameDirectory, snapshot, listener);
    }

    public InstalledVersion install(
            String gameVersion,
            String instanceId,
            String loaderVersion,
            FabricApiVersion apiVersion,
            Path gameDirectory,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        return installer.install(gameVersion, instanceId, loaderVersion, apiVersion,
                gameDirectory, listener, token);
    }

    public InstalledVersion install(
            String gameVersion,
            String instanceId,
            String loaderVersion,
            FabricApiVersion apiVersion,
            Path gameDirectory,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token
    ) throws IOException, InterruptedException {
        return installer.install(gameVersion, instanceId, loaderVersion, apiVersion,
                gameDirectory, snapshot, listener, token);
    }

    /**
     * 把 loader 库变更纳入调用方事务；调用方负责最终 commit/rollback。
     */
    public InstalledVersion install(
            String gameVersion,
            String instanceId,
            String loaderVersion,
            FabricApiVersion apiVersion,
            Path gameDirectory,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        return installer.install(gameVersion, instanceId, loaderVersion, apiVersion,
                gameDirectory, listener, token, libraryTransaction);
    }

    public InstalledVersion install(
            String gameVersion,
            String instanceId,
            String loaderVersion,
            FabricApiVersion apiVersion,
            Path gameDirectory,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener,
            DownloadCancellationToken token,
            SharedLibraryTransaction libraryTransaction
    ) throws IOException, InterruptedException {
        return installer.install(gameVersion, instanceId, loaderVersion, apiVersion,
                gameDirectory, snapshot, listener, token, libraryTransaction);
    }
}
