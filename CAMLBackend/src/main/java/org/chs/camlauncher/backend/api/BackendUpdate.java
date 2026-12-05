package org.chs.camlauncher.backend.api;

import org.chs.camlauncher.backend.update.UpdateCheckResult;
import org.chs.camlauncher.backend.update.UpdateService;

import java.io.IOException;
import java.util.Objects;

/**
 * 启动器更新检查入口。
 */
public final class BackendUpdate {
    private final UpdateService updateService;

    BackendUpdate(UpdateService updateService) {
        this.updateService = Objects.requireNonNull(updateService, "updateService");
    }

    public UpdateCheckResult checkForUpdate() throws IOException, InterruptedException {
        return updateService.checkForUpdate();
    }
}
