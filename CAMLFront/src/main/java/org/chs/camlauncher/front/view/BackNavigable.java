package org.chs.camlauncher.front.view;

/** 支持返回上一级页面的视图。 */
interface BackNavigable {
    boolean canGoBack();

    void goBack();

    void setBackStateListener(Runnable listener);
}
