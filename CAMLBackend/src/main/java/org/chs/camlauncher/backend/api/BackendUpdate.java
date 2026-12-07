package org.chs.camlauncher.backend.api;

import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.version.update.UpdateCheckResult;
import org.chs.camlauncher.version.update.UpdateService;
import org.chs.camlauncher.version.update.VersionUpdateException;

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
        try {
            return updateService.checkForUpdate();
        } catch (VersionUpdateException e) {
            throw new BackendException(BackendError.of(e.code(), e.args().toArray()), e);
        }
    }
}
