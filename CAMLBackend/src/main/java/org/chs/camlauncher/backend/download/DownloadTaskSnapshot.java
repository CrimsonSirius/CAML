package org.chs.camlauncher.backend.download;

import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.download.source.DownloadSourceFactory;
import org.chs.camlauncher.backend.io.ArchiveExtractionGuard;

import java.util.Objects;

/**
 * 一次下载任务使用的不可变策略与来源快照。
 */
public final class DownloadTaskSnapshot {
    private final DownloadPolicy policy;
    private final DownloadSourceSnapshot sources;
    private final long sourceRevision;

    DownloadTaskSnapshot(DownloadPolicy policy, DownloadSourceSnapshot sources,
            long sourceRevision) {
        this.policy = Objects.requireNonNull(policy, "policy");
        this.sources = Objects.requireNonNull(sources, "sources");
        if (sourceRevision < 0) {
            throw new IllegalArgumentException("sourceRevision must not be negative");
        }
        if (policy.sourceMode() != sources.mode()
                || !DownloadSourceFactory.normalizeCustomApi(policy.customDownloadApi())
                        .equals(DownloadSourceFactory.normalizeCustomApi(sources.customApi()))) {
            throw new IllegalArgumentException("policy source does not match snapshot sources");
        }
        this.sourceRevision = sourceRevision;
    }

    public static DownloadTaskSnapshot defaults() {
        DownloadPolicy policy = DownloadPolicy.defaults();
        return new DownloadTaskSnapshot(
                policy,
                DownloadSourceSnapshot.create(policy.sourceMode(), policy.customDownloadApi()),
                0
        );
    }

    public static DownloadTaskSnapshot of(DownloadPolicy policy,
            DownloadSourceSnapshot sources, long sourceRevision) {
        return new DownloadTaskSnapshot(policy, sources, sourceRevision);
    }

    public DownloadPolicy policy() {
        return policy;
    }

    public DownloadSourceSnapshot sources() {
        return sources;
    }

    public long sourceRevision() {
        return sourceRevision;
    }

    public int concurrency() {
        return policy.concurrency();
    }

    public ArchiveExtractionGuard newArchiveGuard() {
        return new ArchiveExtractionGuard(
                policy.archiveMaxEntries(),
                policy.archiveMaxEntryBytes(),
                policy.archiveMaxTotalBytes()
        );
    }
}
