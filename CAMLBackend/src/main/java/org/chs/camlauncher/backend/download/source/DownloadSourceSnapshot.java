package org.chs.camlauncher.backend.download.source;

import java.net.URI;
import java.util.List;
import java.util.Objects;

/**
 * 不可变的下载来源快照。
 *
 * <p>创建后来源顺序、模式和自定义根地址不再变化，任务可以跨线程复用同一快照。</p>
 */
public final class DownloadSourceSnapshot {
    private final DownloadSourceMode mode;
    private final String customApi;
    private final String mirrorRoot;
    private final List<DownloadSource> sources;

    private DownloadSourceSnapshot(DownloadSourceMode mode, String customApi,
            String mirrorRoot, List<DownloadSource> sources) {
        this.mode = mode;
        this.customApi = customApi;
        this.mirrorRoot = mirrorRoot;
        this.sources = sources;
    }

    public static DownloadSourceSnapshot create(DownloadSourceMode mode, String customApi) {
        DownloadSourceMode actual = mode == null ? DownloadSourceMode.OFFICIAL : mode;
        String normalizedCustom = customApi == null ? "" : customApi.trim();
        return of(actual, normalizedCustom,
                DownloadSourceFactory.create(actual, normalizedCustom));
    }

    public static DownloadSourceSnapshot of(DownloadSourceMode mode, String customApi,
            List<DownloadSource> sources) {
        DownloadSourceMode actual = mode == null ? DownloadSourceMode.OFFICIAL : mode;
        String normalizedCustom = customApi == null ? "" : customApi.trim();
        List<DownloadSource> copy = List.copyOf(Objects.requireNonNull(sources, "sources"));
        String mirrorRoot = actual == DownloadSourceMode.CUSTOM
                && DownloadSourceFactory.isValidCustomApi(normalizedCustom)
                ? trimTrailingSlash(normalizedCustom)
                : MirrorDownloadSource.BMCLAPI_ROOT;
        return new DownloadSourceSnapshot(actual, normalizedCustom, mirrorRoot, copy);
    }

    public DownloadSourceMode mode() {
        return mode;
    }

    public String customApi() {
        return customApi;
    }

    public String mirrorRoot() {
        return mirrorRoot;
    }

    public List<DownloadSource> sources() {
        return sources;
    }

    /**
     * 镜像 API 根地址；官方模式或非法自定义地址返回 {@code null}，表示仅走官方优先链路。
     */
    public String mirrorApiRoot() {
        return switch (mode) {
            case MIRROR -> mirrorRoot;
            case CUSTOM -> DownloadSourceFactory.isValidCustomApi(customApi) ? mirrorRoot : null;
            case OFFICIAL -> null;
        };
    }

    public List<URI> candidates(URI original) {
        Objects.requireNonNull(original, "original");
        return DownloadSources.candidates(sources, original.toString());
    }

    public List<URI> candidates(String url) {
        Objects.requireNonNull(url, "url");
        return DownloadSources.candidates(sources, url);
    }

    private static String trimTrailingSlash(String value) {
        String trimmed = value.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }
}
