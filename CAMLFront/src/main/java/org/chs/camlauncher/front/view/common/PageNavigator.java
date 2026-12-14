package org.chs.camlauncher.front.view.common;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 页面切换与生命周期协调器。
 *
 * <p>统一处理旧页 {@code onHide}、页面替换和按保留策略销毁，避免各容器重复实现切换逻辑。</p>
 */
public final class PageNavigator<T> {
    public enum Retention {
        /** 页面常驻，离开时只 onHide，由宿主负责最终销毁。 */
        RETAIN,
        /** 页面离开即销毁。 */
        DISPOSE,
        /** 页面离开时保留，导航器销毁时统一释放。 */
        CACHE
    }

    private final Consumer<T> setter;
    private final Set<T> cached = Collections.newSetFromMap(new IdentityHashMap<>());
    private T current;
    private Retention currentRetention;
    private boolean currentShown;
    private boolean closed;

    public PageNavigator(Consumer<T> setter) {
        this.setter = Objects.requireNonNull(setter, "setter");
    }

    public T current() {
        return current;
    }

    /**
     * 宿主提前销毁缓存页时调用，避免导航器继续持有该页。
     */
    public void forget(T page) {
        if (page == null) {
            return;
        }
        cached.remove(page);
        if (page == current) {
            current = null;
            currentRetention = null;
            currentShown = false;
        }
    }

    public void show(T page, Retention retention) {
        Objects.requireNonNull(page, "page");
        Objects.requireNonNull(retention, "retention");
        if (closed) {
            return;
        }
        if (page == current) {
            resume();
            return;
        }
        T previous = current;
        Retention previousRetention = currentRetention;
        if (currentShown && previous instanceof PageLifecycle lifecycle) {
            lifecycle.onHide();
        }
        current = page;
        currentRetention = retention;
        currentShown = true;
        if (retention == Retention.CACHE) {
            cached.add(page);
        }
        setter.accept(page);
        if (previous != null && previousRetention == Retention.DISPOSE
                && previous instanceof PageLifecycle lifecycle) {
            lifecycle.dispose();
        }
        if (page instanceof PageLifecycle lifecycle) {
            lifecycle.onShow();
        }
    }

    public void resume() {
        if (closed || current == null || currentShown) {
            return;
        }
        currentShown = true;
        if (current instanceof PageLifecycle lifecycle) {
            lifecycle.onShow();
        }
    }

    public void hide() {
        if (closed || current == null || !currentShown) {
            return;
        }
        if (current instanceof PageLifecycle lifecycle) {
            lifecycle.onHide();
        }
        currentShown = false;
    }

    public void dispose() {
        if (closed) {
            return;
        }
        if (current != null) {
            if (currentShown && current instanceof PageLifecycle lifecycle) {
                lifecycle.onHide();
            }
            if (currentRetention == Retention.DISPOSE
                    && current instanceof PageLifecycle lifecycle) {
                lifecycle.dispose();
            }
        }
        closed = true;
        for (T page : cached) {
            if (page instanceof PageLifecycle lifecycle) {
                lifecycle.dispose();
            }
        }
        cached.clear();
        current = null;
        currentRetention = null;
        currentShown = false;
    }
}
