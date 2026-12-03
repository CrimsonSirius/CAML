package org.chs.camlauncher.front.view.common;

/**
 * 页面生命周期。
 *
 * <p>页面容器负责在切换时调用这些方法；页面在自己的生命周期内管理任务句柄、
 * 订阅和定时器，避免后台回调继续修改已经离开的界面。</p>
 */
public interface PageLifecycle {
    public default void onShow() {
    }

    public default void onHide() {
    }

    public default void dispose() {
    }
}
