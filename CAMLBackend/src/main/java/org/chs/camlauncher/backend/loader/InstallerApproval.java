package org.chs.camlauncher.backend.loader;

import java.util.concurrent.CompletableFuture;

/**
 * 前端提供的安装器确认入口。返回 false 表示停止安装。
 */
@FunctionalInterface
public interface InstallerApproval {
    CompletableFuture<Boolean> confirm(UnverifiedInstaller installer);
}
