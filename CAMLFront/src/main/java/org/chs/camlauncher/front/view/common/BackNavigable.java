package org.chs.camlauncher.front.view.common;

/**
 * 支持返回上一级页面的视图。
 */
public interface BackNavigable {
    public boolean canGoBack();

    public void goBack();

    public void setBackStateListener(Runnable listener);
}
