package org.chs.camlauncher.backend.download.source;

import java.net.URI;
import java.util.List;

/**
 * 共享下载源提供器。
 *
 * <p>构造时注入各下载组件，组件只读取当前不可变快照，不再各自维护 volatile 源列表。
 * 默认偏好官方源（官方优先、镜像回退）；只有用户显式选择 {@link DownloadSourceMode#MIRROR}
 * 时才改为镜像优先、官方回退。</p>
 */
public final class DownloadSourceProvider {
    private final Object updateLock = new Object();
    private volatile DownloadSourceSnapshot snapshot;

    public DownloadSourceProvider() {
        this(DownloadSourceMode.OFFICIAL, "");
    }

    public DownloadSourceProvider(DownloadSourceMode mode, String customApi) {
        this.snapshot = DownloadSourceSnapshot.create(mode, customApi);
    }

    public DownloadSourceProvider(
            DownloadSourceMode mode, String customApi, List<DownloadSource> sources) {
        this.snapshot = DownloadSourceSnapshot.of(mode, customApi, sources);
    }

    public static DownloadSourceProvider defaults() {
        return new DownloadSourceProvider();
    }

    public static DownloadSourceProvider ofSources(List<DownloadSource> sources) {
        return new DownloadSourceProvider(DownloadSourceMode.OFFICIAL, "", sources);
    }

    public void update(DownloadSourceMode mode, String customApi) {
        synchronized (updateLock) {
            snapshot = DownloadSourceSnapshot.create(mode, customApi);
        }
    }

    public void replaceSources(List<DownloadSource> sources) {
        synchronized (updateLock) {
            DownloadSourceSnapshot current = snapshot;
            snapshot = DownloadSourceSnapshot.of(current.mode(), current.customApi(), sources);
        }
    }

    public DownloadSourceSnapshot snapshot() {
        return snapshot;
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
        return snapshot.candidates(original);
    }

    public List<URI> candidates(String url) {
        return snapshot.candidates(url);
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
        return snapshot.mirrorApiRoot();
    }
}
