package org.chs.camlauncher.backend.loader;

import java.util.concurrent.CompletableFuture;

/**
 * 前端提供的安装器确认入口。返回 false 表示停止安装。
 */
@FunctionalInterface
public interface InstallerApproval {
    CompletableFuture<Boolean> confirm(UnverifiedInstaller installer);

    /**
     * 等待确认被取消或中断时通知提供方撤回请求。
     *
     * <p>默认不处理，保持现有 Lambda 实现和外部 decision 的所有权。</p>
     */
    default void withdraw(UnverifiedInstaller installer, CompletableFuture<Boolean> decision) {
    }
}
