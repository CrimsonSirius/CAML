package org.chs.camlauncher.backend.launch.process;

import java.util.Objects;

/** 游戏进程退出结果。 */
public record GameExit(int exitCode, GameExitType type) {
    public GameExit {
        Objects.requireNonNull(type, "type");
    }

    /** 正常退出和用户主动停止不算失败。 */
    public boolean isFailure() {
        return type != GameExitType.NORMAL && type != GameExitType.USER_STOPPED;
    }
}
