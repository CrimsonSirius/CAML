package org.chs.camlauncher.backend.launch.process;

import java.util.List;
import java.util.Locale;

/**
 * 根据退出码、用户停止标记和整段游戏输出判断游戏退出类型。
 *
 * <p>规则按启动阶段、异常退出码、崩溃报告和明确的关闭日志分类；这里不依赖窗口句柄，
 * 保持后端纯 Java。</p>
 */
public final class GameExitClassifier {
    static final List<String> PERMISSION_MARKERS = List.of(
            "accessdeniedexception",
            "permission denied",
            "access is denied",
            "operation not permitted",
            "拒绝访问",
            "权限不足"
    );

    static final List<String> JVM_START_MARKERS = List.of(
            "error occurred during initialization of vm",
            "could not create the java virtual machine",
            "unrecognized option:",
            "invalid maximum heap size",
            "invalid initial heap size",
            "could not reserve enough space for object heap",
            "could not find or load main class",
            "no main manifest attribute",
            "unable to access jarfile",
            "unsupportedclassversionerror",
            "error: could not open",
            "java.lang.classnotfoundexception: net.minecraft",
            "java.lang.noclassdeffounderror: net.minecraft"
    );

    static final List<String> NORMAL_EXIT_MARKERS = List.of(
            "someone is closing me!",
            "restarting minecraft with command"
    );

    static final List<String> CRASH_MARKERS = List.of(
            "crash report saved to",
            "this crash report has been saved to:",
            "could not save crash report to",
            "minecraft crash report",
            "#@!@# game crashed",
            "an exception was thrown, the game will display an error screen and halt.",
            "/error]: unable to launch",
            "exception_access_violation",
            "fatal error in",
            "java.lang.outofmemoryerror"
    );

    private static final List<String> STARTUP_MARKERS = List.of(
            "setting user:",
            "lwjgl version",
            "backend library: lwjgl",
            "openal initialized",
            "starting up soundsystem",
            "found animation info",
            "sound engine started"
    );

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
        if (line == null || line.isBlank()) {
            return false;
        }
        String normalized = line.toLowerCase(Locale.ROOT);
        if (containsAny(normalized, STARTUP_MARKERS)) {
            return true;
        }
        return normalized.contains("created")
                && normalized.contains("textures")
                && normalized.contains("-atlas");
    }

    private static boolean containsAny(String text, List<String> markers) {
        for (String marker : markers) {
            if (text.contains(marker)) {
                return true;
            }
        }
        return false;
    }
}
