package org.chs.camlauncher.backend.launch.process;

import java.nio.file.Path;
import java.time.Instant;

/**
 * 从游戏日志、崩溃报告和 JVM 原生错误文件中补充退出分析证据。
 */
public final class GameDiskEvidenceAnalyzer {
    private GameDiskEvidenceAnalyzer() {
    }

    public static GameExit apply(GameExit exit, Path gameDataDirectory, Instant since) {
        return GameExitEnricher.apply(exit, gameDataDirectory, since);
    }
}
