package org.chs.camlauncher.backend.launch.process;

import java.nio.file.Path;

public interface ProcessListener {
    ProcessListener NONE = (line, error) -> {
    };

    void onLog(String line, boolean error);

    /**
     * 会话感知的日志回调；旧实现可以只覆盖不带会话标识的版本。
     */
    default void onLog(String sessionId, String line, boolean error) {
        onLog(line, error);
    }

    default void onExit(GameExit exit) {
        onExit(exit.exitCode());
    }

    /**
     * 退出时携带本次启动实际使用的游戏数据目录；默认回退到不带目录的旧回调。
     */
    default void onExit(GameExit exit, Path gameDataDirectory) {
        onExit(exit);
    }

    /**
     * 会话感知的退出回调；默认回退到不带会话标识的旧版本。
     */
    default void onExit(String sessionId, GameExit exit, Path gameDataDirectory) {
        onExit(exit, gameDataDirectory);
    }

    default void onExit(int exitCode) {
    }
}
