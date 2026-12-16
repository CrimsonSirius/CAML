package org.chs.camlauncher.backend.launch.process;

import java.util.List;

/**
 * 根据游戏整段输出识别常见崩溃原因。
 */
public final class CrashAnalyzer {

    private CrashAnalyzer() {
    }

    public static CrashAnalysis analyze(GameExitType type, List<String> outputLines) {
        GameOutputSignals signals = new GameOutputSignals();
        if (outputLines != null) {
            for (String line : outputLines) {
                signals.accept(line);
            }
        }
        return signals.analysis(type);
    }
}
