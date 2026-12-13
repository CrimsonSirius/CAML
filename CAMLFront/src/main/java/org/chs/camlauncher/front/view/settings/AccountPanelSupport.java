package org.chs.camlauncher.front.view.settings;

import org.chs.camlauncher.front.task.AsyncTaskHandle;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 账号设置面板共用的任务跟踪与销毁后回调保护。
 */
final class AccountPanelSupport {
    private final List<AsyncTaskHandle<?>> tasks = new ArrayList<>();
    private boolean disposed;

    boolean disposed() {
        return disposed;
    }

    <T> Consumer<T> live(Consumer<T> callback) {
        return value -> {
            if (!disposed) {
                callback.accept(value);
            }
        };
    }

    Runnable live(Runnable callback) {
        return () -> {
            if (!disposed) {
                callback.run();
            }
        };
    }

    void track(AsyncTaskHandle<?> task) {
        if (task == null) {
            return;
        }
        if (disposed) {
            task.cancel();
            return;
        }
        tasks.add(task);
    }

    void dispose() {
        disposed = true;
        for (AsyncTaskHandle<?> task : tasks) {
            task.cancel();
        }
        tasks.clear();
    }
}
