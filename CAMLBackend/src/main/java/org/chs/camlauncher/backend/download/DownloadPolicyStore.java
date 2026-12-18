package org.chs.camlauncher.backend.download;

import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.download.source.DownloadSourceFactory;

import java.util.Objects;

/**
 * 保存当前完整下载策略，并在来源变化时发布新的不可变任务快照。
 */
public final class DownloadPolicyStore {
    private volatile DownloadTaskSnapshot current;

    public DownloadPolicyStore(DownloadPolicy initialPolicy) {
        DownloadPolicy policy = Objects.requireNonNull(initialPolicy, "initialPolicy");
        this.current = DownloadTaskSnapshot.of(
                policy,
                DownloadSourceSnapshot.create(policy.sourceMode(), policy.customDownloadApi()),
                0
        );
    }

    public DownloadTaskSnapshot capture() {
        return current;
    }

    public void publish(DownloadPolicy next) {
        DownloadPolicy policy = Objects.requireNonNull(next, "next");
        synchronized (this) {
            DownloadTaskSnapshot previous = current;
            DownloadPolicy previousPolicy = previous.policy();
            boolean sourceChanged = previousPolicy.sourceMode() != policy.sourceMode()
                    || !DownloadSourceFactory.normalizeCustomApi(
                            previousPolicy.customDownloadApi())
                            .equals(DownloadSourceFactory.normalizeCustomApi(
                                    policy.customDownloadApi()));
            DownloadTaskSnapshot updated;
            if (sourceChanged) {
                DownloadSourceSnapshot sources = DownloadSourceSnapshot.create(
                        policy.sourceMode(), policy.customDownloadApi());
                updated = DownloadTaskSnapshot.of(
                        policy, sources, previous.sourceRevision() + 1);
            } else {
                updated = DownloadTaskSnapshot.of(
                        policy, previous.sources(), previous.sourceRevision());
            }
            current = updated;
        }
    }
}
