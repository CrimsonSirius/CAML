package org.chs.camlauncher.backend.download.source;

import java.net.URI;
import java.util.List;
import java.util.Objects;

/**
 * 共享下载源提供器。
 *
 * <p>构造时注入各下载组件，组件只读取当前不可变快照，不再各自维护 volatile 源列表。
 * 默认偏好官方源（官方优先、镜像回退）；只有用户显式选择 {@link DownloadSourceMode#MIRROR}
 * 时才改为镜像优先、官方回退。</p>
 */
public final class DownloadSourceProvider {
    private volatile Snapshot snapshot;

    public DownloadSourceProvider() {
        this(DownloadSourceMode.OFFICIAL, "");
    }

    public DownloadSourceProvider(DownloadSourceMode mode, String customApi) {
        this.snapshot = Snapshot.create(mode, customApi);
    }

    public DownloadSourceProvider(
            DownloadSourceMode mode, String customApi, List<DownloadSource> sources) {
        this.snapshot = Snapshot.of(mode, customApi, sources);
    }

    public static DownloadSourceProvider defaults() {
        return new DownloadSourceProvider();
    }

    public static DownloadSourceProvider ofSources(List<DownloadSource> sources) {
        return new DownloadSourceProvider(DownloadSourceMode.OFFICIAL, "", sources);
    }

    public void update(DownloadSourceMode mode, String customApi) {
        snapshot = Snapshot.create(mode, customApi);
    }

    public void replaceSources(List<DownloadSource> sources) {
        Snapshot current = snapshot;
        snapshot = Snapshot.of(current.mode(), current.customApi(), sources);
    }

    public DownloadSourceMode mode() {
        return snapshot.mode();
    }

    public String customApi() {
        return snapshot.customApi();
    }

    public List<DownloadSource> sources() {
        return snapshot.sources();
    }

    public List<URI> candidates(URI original) {
        Objects.requireNonNull(original, "original");
        return DownloadSources.candidates(snapshot.sources(), original.toString());
    }

    public List<URI> candidates(String url) {
        Objects.requireNonNull(url, "url");
        return DownloadSources.candidates(snapshot.sources(), url);
    }

    /**
     * 镜像根地址；官方模式下作为回退镜像，自定义地址非法时回退 BMCLAPI。
     */
    public String mirrorRoot() {
        return snapshot.mirrorRoot();
    }

    /**
     * 镜像 API 根地址；官方模式或非法自定义地址返回 {@code null}，表示仅走官方优先链路。
     */
    public String mirrorApiRoot() {
        Snapshot current = snapshot;
        return switch (current.mode()) {
            case MIRROR -> current.mirrorRoot();
            case CUSTOM -> DownloadSourceFactory.isValidCustomApi(current.customApi())
                    ? current.mirrorRoot()
                    : null;
            case OFFICIAL -> null;
        };
    }

    private static String trimTrailingSlash(String value) {
        String trimmed = value.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    private record Snapshot(
            DownloadSourceMode mode,
            String customApi,
            String mirrorRoot,
            List<DownloadSource> sources
    ) {
        private static Snapshot create(DownloadSourceMode mode, String customApi) {
            DownloadSourceMode actual = mode == null ? DownloadSourceMode.OFFICIAL : mode;
            String normalizedCustom = customApi == null ? "" : customApi.trim();
            return of(actual, normalizedCustom, DownloadSourceFactory.create(actual, normalizedCustom));
        }

        private static Snapshot of(
                DownloadSourceMode mode, String customApi, List<DownloadSource> sources) {
            DownloadSourceMode actual = mode == null ? DownloadSourceMode.OFFICIAL : mode;
            String normalizedCustom = customApi == null ? "" : customApi.trim();
            List<DownloadSource> copy = List.copyOf(Objects.requireNonNull(sources, "sources"));
            String mirrorRoot = actual == DownloadSourceMode.CUSTOM
                    && DownloadSourceFactory.isValidCustomApi(normalizedCustom)
                    ? trimTrailingSlash(normalizedCustom)
                    : MirrorDownloadSource.BMCLAPI_ROOT;
            return new Snapshot(actual, normalizedCustom, mirrorRoot, copy);
        }
    }
}
