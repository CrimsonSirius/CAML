package org.chs.camlauncher.backend.launch.process;

/**
 * 游戏进程退出类型。
 */
public enum GameExitType {
    NORMAL,
    USER_STOPPED,
    JVM_START_FAILED,
    GAME_CRASHED,
    PERMISSION_DENIED,
    UNKNOWN
}
