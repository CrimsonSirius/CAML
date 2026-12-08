package org.chs.camlauncher.backend.launch.process;

import java.nio.file.Path;

public interface ProcessListener {
    ProcessListener NONE = (line, error) -> {
    };

    void onLog(String line, boolean error);

    default void onExit(GameExit exit) {
        onExit(exit.exitCode());
    }

    /**
     * 退出时携带本次启动实际使用的游戏数据目录；默认回退到不带目录的旧回调。
     */
    default void onExit(GameExit exit, Path gameDataDirectory) {
        onExit(exit);
    }

    default void onExit(int exitCode) {
    }
}
