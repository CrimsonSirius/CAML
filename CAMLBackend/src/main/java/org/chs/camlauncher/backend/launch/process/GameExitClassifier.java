package org.chs.camlauncher.backend.launch.process;

import java.util.List;

/**
 * 根据退出码、用户停止标记和整段游戏输出判断游戏退出类型。
 *
 * <p>规则按启动阶段、异常退出码、崩溃报告和明确的关闭日志分类；这里不依赖窗口句柄，
 * 保持后端纯 Java。</p>
 */
public final class GameExitClassifier {
    private GameExitClassifier() {
    }

    public static GameExit classify(int exitCode, boolean userStopped,
                                    boolean startupObserved, List<String> outputLines) {
        GameOutputSignals signals = new GameOutputSignals();
        if (outputLines != null) {
            for (String line : outputLines) {
                signals.accept(line);
            }
        }
        if (startupObserved) {
            signals.markStartupObserved();
        }
        return classify(exitCode, userStopped, signals);
    }

    static GameExit classify(int exitCode, boolean userStopped, GameOutputSignals signals) {
        return signals.toExit(exitCode, userStopped);
    }

    static boolean looksStarted(String line) {
        return GameOutputRules.looksStarted(line);
    }
}
