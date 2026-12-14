package org.chs.camlauncher.front.viewmodel.settings;

import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.UiText;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * 设置保存的共用流程：设置线程执行、失败回滚和成功/失败通知。
 */
final class SettingsSaveSupport {
    private final FrontendServices services;
    private volatile Consumer<String> onSaveFailed;
    private volatile Runnable onSaveSucceeded;
    private volatile String failedSaveOperation;

    SettingsSaveSupport(FrontendServices services) {
        this.services = Objects.requireNonNull(services, "services");
    }

    void save(String operation, FrontendServices.IoAction action) {
        save(operation, action, null, null);
    }

    void save(String operation, FrontendServices.IoAction action, Runnable onSaved) {
        save(operation, action, onSaved, null);
    }

    void save(String operation, FrontendServices.IoAction action, Runnable onSaved,
              Consumer<String> onError) {
        services.executeSettings(operation, action,
                () -> {
                    notifySaveSucceeded(operation);
                    if (onSaved != null) {
                        onSaved.run();
                    }
                },
                message -> {
                    notifySaveFailed(operation, message);
                    if (onError != null) {
                        onError.accept(message);
                    }
                });
    }

    /**
     * 不触发全局保存提示的静默写入，仍使用同一设置线程。
     */
    void saveSilently(String operation, FrontendServices.IoAction action) {
        services.executeSettings(operation, action);
    }

    void saveWithRollback(String operation, FrontendServices.IoAction action,
                          Runnable rollback) {
        saveWithRollback(operation, action, rollback, null);
    }

    void saveWithRollback(String operation, FrontendServices.IoAction action,
                          Runnable rollback, Consumer<String> onError) {
        services.executeSettings(operation, action,
                () -> notifySaveSucceeded(operation),
                message -> {
                    if (rollback != null) {
                        rollback.run();
                    }
                    notifySaveFailed(operation, message);
                    if (onError != null) {
                        onError.accept(message);
                    }
                });
    }

    <T> AsyncTaskHandle<T> saveAsync(String operation, FrontendServices.IoSupplier<T> action,
                                     Runnable onSaved, Consumer<T> onLoaded,
                                     Runnable rollback, Consumer<String> onError) {
        return services.runSettings(operation, action,
                value -> {
                    notifySaveSucceeded(operation);
                    if (onSaved != null) {
                        onSaved.run();
                    }
                    if (onLoaded != null) {
                        onLoaded.accept(value);
                    }
                },
                message -> {
                    if (rollback != null) {
                        rollback.run();
                    }
                    notifySaveFailed(operation, message);
                    if (onError != null) {
                        onError.accept(message);
                    }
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
