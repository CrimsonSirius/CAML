package org.chs.camlauncher.front.viewmodel.download;

import org.chs.camlauncher.backend.loader.fabric.FabricApiVersion;
import org.chs.camlauncher.backend.loader.fabric.FabricLoaderVersion;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersion;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltApiVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltLoaderVersion;
import org.chs.camlauncher.backend.metadata.model.VersionManifest;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.UiText;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 下载页的版本与加载器元数据查询。
 */
final class VersionCatalogViewModel {
    private final FrontendServices context;

    VersionCatalogViewModel(FrontendServices context) {
        this.context = context;
    }

    AsyncTaskHandle<List<VersionManifest.Version>> fetchReleaseVersions(
            Consumer<List<VersionManifest.Version>> onLoaded,
            Consumer<String> onError) {
        return fetchVersions(UiText.tr("download.category.release"),
                VersionManifest::releasesNewestFirst, onLoaded, onError);
    }

    AsyncTaskHandle<List<VersionManifest.Version>> fetchSnapshotVersions(
            Consumer<List<VersionManifest.Version>> onLoaded,
            Consumer<String> onError) {
        return fetchVersions(UiText.tr("download.category.snapshot"),
                VersionManifest::snapshotsNewestFirst, onLoaded, onError);
    }

    AsyncTaskHandle<List<VersionManifest.Version>> fetchOldVersions(
            Consumer<List<VersionManifest.Version>> onLoaded,
            Consumer<String> onError) {
        return fetchVersions(UiText.tr("download.category.old"),
                VersionManifest::oldVersionsNewestFirst, onLoaded, onError);
    }

    private AsyncTaskHandle<List<VersionManifest.Version>> fetchVersions(
            String category,
            Function<VersionManifest, List<VersionManifest.Version>> selector,
            Consumer<List<VersionManifest.Version>> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchVersionList", category),
                () -> selector.apply(context.downloads().fetchVersionManifest()),
                onLoaded,
                onError);
    }

    AsyncTaskHandle<List<FabricLoaderVersion>> fetchFabricLoaderVersions(
            String gameVersion,
            Consumer<List<FabricLoaderVersion>> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchFabricLoader"),
                () -> context.downloads().fetchFabricLoaderVersions(gameVersion),
                onLoaded, onError);
    }

    AsyncTaskHandle<List<FabricApiVersion>> fetchFabricApiVersions(
            String gameVersion,
            Consumer<List<FabricApiVersion>> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchFabricApi"),
                () -> context.downloads().fetchFabricApiVersions(gameVersion),
                onLoaded, onError);
    }

    AsyncTaskHandle<List<QuiltLoaderVersion>> fetchQuiltLoaderVersions(
            String gameVersion,
            Consumer<List<QuiltLoaderVersion>> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchQuiltLoader"),
                () -> context.downloads().fetchQuiltLoaderVersions(gameVersion),
                onLoaded, onError);
    }

    AsyncTaskHandle<List<QuiltApiVersion>> fetchQuiltApiVersions(
            String gameVersion,
            Consumer<List<QuiltApiVersion>> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchQuiltApi"),
                () -> context.downloads().fetchQuiltApiVersions(gameVersion),
                onLoaded, onError);
    }

    AsyncTaskHandle<List<ForgeVersion>> fetchForgeVersions(
            String gameVersion,
            Consumer<List<ForgeVersion>> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchForge"),
                () -> context.downloads().fetchForgeVersions(gameVersion),
                onLoaded, onError);
    }

    AsyncTaskHandle<List<NeoForgeVersion>> fetchNeoForgeVersions(
            String gameVersion,
            Consumer<List<NeoForgeVersion>> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchNeoForge"),
                () -> context.downloads().fetchNeoForgeVersions(gameVersion),
                onLoaded, onError);
    }

    AsyncTaskHandle<List<OptiFineVersion>> fetchOptiFineVersions(
            String gameVersion,
            Consumer<List<OptiFineVersion>> onLoaded,
            Consumer<String> onError) {
        return context.runMetadata(UiText.tr("operation.fetchOptiFine"),
                () -> context.downloads().fetchOptiFineVersions(gameVersion),
                onLoaded, onError);
    }
}
