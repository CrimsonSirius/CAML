package org.chs.camlauncher.front.view.download;

import org.chs.camlauncher.backend.loader.install.InstallRequest;

import java.util.Objects;

/**
 * 下载设置页中尚未提交的安装确认操作。
 *
 * <p>状态转换只在 JavaFX Application Thread 中进行。</p>
 */
final class PendingInstallConfirmation {
    enum State {
        CHECKING,
        AWAITING_CONFIRMATION,
        SUBMITTED,
        CANCELLED
    }

    private final InstallRequest request;
    private final long selectionEpoch;
    private final long sourceRevision;
    private State state = State.CHECKING;

    PendingInstallConfirmation(InstallRequest request, long selectionEpoch, long sourceRevision) {
        this.request = Objects.requireNonNull(request, "request");
        this.selectionEpoch = selectionEpoch;
        this.sourceRevision = sourceRevision;
    }

    InstallRequest request() {
        return request;
    }

    long selectionEpoch() {
        return selectionEpoch;
    }

    long sourceRevision() {
        return sourceRevision;
    }

    State state() {
        return state;
    }

    boolean isActive() {
        return state == State.CHECKING || state == State.AWAITING_CONFIRMATION;
    }

    boolean awaitConfirmation() {
        if (state != State.CHECKING) {
            return false;
        }
        state = State.AWAITING_CONFIRMATION;
        return true;
    }

    boolean tryClaimSubmission() {
        if (!isActive()) {
            return false;
        }
        state = State.SUBMITTED;
        return true;
    }

    boolean cancel() {
        if (!isActive()) {
            return false;
        }
        state = State.CANCELLED;
        return true;
    }
}
