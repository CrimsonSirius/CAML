package org.chs.camlauncher.front.view.common;

/**
 * 遮罩内容的所有者，用于替换或精确关闭同一类通知。
 */
public enum OverlayOwner {
    GAME_EXIT,
    INSTALLER_APPROVAL,
    LAUNCH_ERROR,
    JAVA_WARNING,
    DOWNLOAD_JAVA_WARNING,
    XRANDR_WARNING,
    INSTANCE_DIALOG,
    JAVA_DOWNLOAD,
    UPDATE_PROMPT
}
