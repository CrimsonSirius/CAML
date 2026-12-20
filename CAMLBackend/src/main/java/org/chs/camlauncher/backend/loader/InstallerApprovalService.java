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
        InstallerApproval provider = approval;
        CompletableFuture<Boolean> decision;
        try {
            decision = provider.confirm(installer);
        } catch (RuntimeException e) {
            return false;
        }
        if (decision == null) {
            return false;
        }
        try {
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
        } catch (InterruptedException e) {
            withdraw(provider, installer, decision);
            throw e;
        }
    }

    private static void withdraw(InstallerApproval provider,
                                 UnverifiedInstaller installer,
                                 CompletableFuture<Boolean> decision) {
        try {
            provider.withdraw(installer, decision);
        } catch (RuntimeException ignored) {
            // 撤回失败不得覆盖取消或中断语义。
        }
    }
}
