package org.chs.camlauncher.backend.loader;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 在 installer 下载/执行前等待前端确认。没有登记处理器时默认拒绝。
 */
public final class InstallerApprovalService {
    private volatile InstallerApproval approval =
            installer -> CompletableFuture.completedFuture(false);

    public void setApproval(InstallerApproval approval) {
        this.approval = Objects.requireNonNull(approval, "approval");
    }

    public boolean requireApproval(UnverifiedInstaller installer,
                                   DownloadCancellationToken token)
            throws InterruptedException {
        Objects.requireNonNull(installer, "installer");
        Objects.requireNonNull(token, "token");
        CompletableFuture<Boolean> decision;
        try {
            decision = approval.confirm(installer);
        } catch (RuntimeException e) {
            return false;
        }
        if (decision == null) {
            return false;
        }
        while (!decision.isDone()) {
            token.throwIfCancelled();
            try {
                return Boolean.TRUE.equals(decision.get(100, TimeUnit.MILLISECONDS));
            } catch (TimeoutException ignored) {
                // 继续等待用户操作，同时保留取消检查。
            } catch (ExecutionException e) {
                return false;
            }
        }
        try {
            return Boolean.TRUE.equals(decision.getNow(false));
        } catch (RuntimeException e) {
            return false;
        }
    }
}
