package org.chs.camlauncher.front.viewmodel.settings;

import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.text.UiText;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * 设置保存的共用流程：设置线程执行、失败回滚和成功/失败通知。
 */
final class SettingsSaveSupport {
    private final FrontendServices services;
    private volatile Runnable onDownloadSourceSaved;
    private volatile Consumer<String> onSaveFailed;
    private volatile Runnable onSaveSucceeded;
    private volatile String failedSaveOperation;

    SettingsSaveSupport(FrontendServices services) {
        this.services = Objects.requireNonNull(services, "services");
    }

    void save(String operation, FrontendServices.IoAction action) {
        save(operation, action, null);
    }

    void save(String operation, FrontendServices.IoAction action, Runnable onSaved) {
        services.executeSettings(operation, action,
                () -> {
                    notifySaveSucceeded(operation);
                    if (onSaved != null) {
                        onSaved.run();
                    }
                },
                message -> notifySaveFailed(operation, message));
    }

    void saveWithRollback(String operation, FrontendServices.IoAction action,
                          Runnable rollback) {
        services.executeSettings(operation, action,
                () -> notifySaveSucceeded(operation),
                message -> {
                    rollback.run();
                    notifySaveFailed(operation, message);
                });
    }

    void notifySaveSucceeded(String operation) {
        if (!Objects.equals(failedSaveOperation, operation)) {
            return;
        }
        failedSaveOperation = null;
        Runnable listener = onSaveSucceeded;
        if (listener != null) {
            listener.run();
        }
    }

    void notifySaveFailed(String operation, String message) {
        failedSaveOperation = operation;
        Consumer<String> listener = onSaveFailed;
        if (listener != null) {
            listener.accept(UiText.tr("log.error.operationFailed", operation, message));
        }
    }

    void runDownloadSourceSaved() {
        Runnable listener = onDownloadSourceSaved;
        if (listener != null) {
            listener.run();
        }
    }

    void setOnDownloadSourceSaved(Runnable listener) {
        onDownloadSourceSaved = listener;
    }

    void setOnSaveFailed(Consumer<String> listener) {
        onSaveFailed = listener;
    }

    void setOnSaveSucceeded(Runnable listener) {
        onSaveSucceeded = listener;
    }

    void clearOnSaveFailed(Consumer<String> listener) {
        if (onSaveFailed == listener) {
            onSaveFailed = null;
        }
    }

    void clearOnSaveSucceeded(Runnable listener) {
        if (onSaveSucceeded == listener) {
            onSaveSucceeded = null;
        }
    }
}
