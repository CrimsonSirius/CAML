package org.chs.camlauncher.front.view.common;

/**
 * 页面返回动作与返回按钮状态监听。
 */
public final class BackNavigationSupport {
    private Runnable backAction;
    private Runnable backStateListener = () -> {
    };

    public boolean canGoBack() {
        return backAction != null;
    }

    public void goBack() {
        if (backAction != null) {
            backAction.run();
        }
    }

    public void setBackAction(Runnable action) {
        backAction = action;
        notifyStateChanged();
    }

    public void setBackStateListener(Runnable listener) {
        backStateListener = listener == null ? () -> {
        } : listener;
        notifyStateChanged();
    }

    public void notifyStateChanged() {
        backStateListener.run();
    }
}
