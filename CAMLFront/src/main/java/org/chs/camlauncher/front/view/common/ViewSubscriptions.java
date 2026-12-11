package org.chs.camlauncher.front.view.common;

import javafx.beans.value.ChangeListener;
import javafx.beans.value.ObservableValue;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * View 对持久 ViewModel 的监听器作用域。
 */
public final class ViewSubscriptions implements AutoCloseable {
    private final List<Runnable> removers = new ArrayList<>();

    public <T> void listen(ObservableValue<T> observable, Consumer<T> onChange) {
        Objects.requireNonNull(observable, "observable");
        Objects.requireNonNull(onChange, "onChange");
        ChangeListener<T> listener = (value, oldValue, newValue) -> onChange.accept(newValue);
        observable.addListener(listener);
        removers.add(() -> observable.removeListener(listener));
    }

    @Override
    public void close() {
        for (int index = removers.size() - 1; index >= 0; index--) {
            removers.get(index).run();
        }
        removers.clear();
    }
}
