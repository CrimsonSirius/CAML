package org.chs.camlauncher.front.view.common;

import javafx.beans.value.ChangeListener;
import javafx.beans.value.ObservableValue;
import org.chs.camlauncher.front.task.AsyncTaskHandle;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * View 的资源作用域：统一管理 ViewModel 监听器、异步任务句柄和销毁后回调。
 */
public final class ViewScope implements AutoCloseable {
    private final List<Runnable> removers = new ArrayList<>();
    private boolean closed;

    public <T> void listen(ObservableValue<T> observable, Consumer<T> onChange) {
        Objects.requireNonNull(observable, "observable");
        Objects.requireNonNull(onChange, "onChange");
        if (closed) {
            return;
        }
        ChangeListener<T> listener = (value, oldValue, newValue) -> onChange.accept(newValue);
        observable.addListener(listener);
        removers.add(() -> observable.removeListener(listener));
    }

    public void track(AsyncTaskHandle<?> task) {
        if (task == null) {
            return;
        }
        if (closed) {
            task.cancel();
            return;
        }
        removers.add(task::cancel);
    }

    public <T> Consumer<T> live(Consumer<T> callback) {
        Objects.requireNonNull(callback, "callback");
        return value -> {
            if (!closed) {
                callback.accept(value);
            }
        };
    }

    public Runnable live(Runnable callback) {
        Objects.requireNonNull(callback, "callback");
        return () -> {
            if (!closed) {
                callback.run();
            }
        };
    }

    public boolean isClosed() {
        return closed;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        for (int index = removers.size() - 1; index >= 0; index--) {
            removers.get(index).run();
        }
        removers.clear();
    }
}
