package org.chs.camlauncher.front.view.home;

/**
 * 启动按钮的三种稳定状态。
 */
public enum LaunchUiState {
    IDLE("home.launch"),
    PREPARING("home.launching"),
    RUNNING("home.running");

    private final String textKey;

    LaunchUiState(String textKey) {
        this.textKey = textKey;
    }

    public String textKey() {
        return textKey;
    }

    public boolean disablesLaunch() {
        return this != IDLE;
    }
}
