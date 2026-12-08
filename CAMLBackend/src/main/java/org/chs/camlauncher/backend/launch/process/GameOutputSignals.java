package org.chs.camlauncher.backend.launch.process;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 流式累积整段游戏输出的分类和崩溃证据。
 *
 * <p>只保存布尔标记，不保存原始日志行；因此可以分析全部输出，而不随日志长度增长内存。</p>
 */
final class GameOutputSignals {
    private static final int WINDOWS_ACCESS_VIOLATION = 0xC0000005;
    private static final int WINDOWS_ILLEGAL_INSTRUCTION = 0xC000001D;
    private static final int WINDOWS_INTEGER_DIVIDE_BY_ZERO = 0xC0000094;
    private static final int WINDOWS_STACK_OVERFLOW = 0xC00000FD;
    private static final int WINDOWS_HEAP_CORRUPTION = 0xC0000374;
    private static final int WINDOWS_STACK_BUFFER_OVERRUN = 0xC0000409;
    private boolean outOfMemory;
    private boolean javaIncompatible;
    private boolean jvmStartFailed;
    private boolean modMissing;
    private boolean modConflict;
    private boolean loaderError;
    private boolean graphics;
    private boolean graphicsNonNoise;
    private boolean earlyDisplay;
    private boolean glBindTextureNonGen;
    private boolean permission;
    private boolean path;
    private boolean crashReportSaved;
    private boolean crashMarker;
    private boolean normalExit;
    private boolean startupObserved;

    void accept(String line) {
        if (line == null || line.isBlank()) {
            return;
        }
        String output = line.toLowerCase(Locale.ROOT);
        outOfMemory |= containsAny(output, CrashAnalyzer.OUT_OF_MEMORY_MARKERS);
        javaIncompatible |= containsAny(output, CrashAnalyzer.JAVA_MARKERS);
        jvmStartFailed |= containsAny(output, GameExitClassifier.JVM_START_MARKERS)
                || containsAny(output, CrashAnalyzer.JVM_START_MARKERS);
        modMissing |= containsAny(output, CrashAnalyzer.MOD_MISSING_MARKERS);
        modConflict |= containsAny(output, CrashAnalyzer.MOD_CONFLICT_MARKERS);
        loaderError |= containsAny(output, CrashAnalyzer.LOADER_MARKERS);
        graphics |= containsAny(output, CrashAnalyzer.GRAPHICS_MARKERS);
        graphicsNonNoise |= containsAny(output, CrashAnalyzer.NON_NOISE_GRAPHICS_MARKERS);
        earlyDisplay |= output.contains("earlydisplay");
        glBindTextureNonGen |= output.contains("glbindtexture(non-gen name)");
        permission |= containsAny(output, GameExitClassifier.PERMISSION_MARKERS);
        path |= containsAny(output, CrashAnalyzer.PATH_MARKERS);
        crashReportSaved |= output.contains("crash report saved to")
                || output.contains("this crash report has been saved to:");
        crashMarker |= containsAny(output, GameExitClassifier.CRASH_MARKERS);
        normalExit |= containsAny(output, GameExitClassifier.NORMAL_EXIT_MARKERS);
        if (!startupObserved) {
            startupObserved = GameExitClassifier.looksStarted(line);
        }
    }

    void markStartupObserved() {
        startupObserved = true;
    }

    GameExit toExit(int exitCode, boolean userStopped) {
        boolean nativeCrash = nativeCrashExit(exitCode);
        GameExitType type;
        if (userStopped) {
            type = GameExitType.USER_STOPPED;
        } else if (exitCode == 0 && !crashMarker) {
            type = GameExitType.NORMAL;
        } else if (permission) {
            type = GameExitType.PERMISSION_DENIED;
        } else if (jvmStartFailed) {
            type = GameExitType.JVM_START_FAILED;
        } else if (crashMarker) {
            type = GameExitType.GAME_CRASHED;
        } else if (nativeCrash) {
            type = GameExitType.GAME_CRASHED;
        } else if (normalExit) {
            type = GameExitType.NORMAL;
        } else if (exitCode != 0 && startupObserved) {
            type = GameExitType.GAME_CRASHED;
        } else {
            type = GameExitType.UNKNOWN;
        }
        CrashAnalysis analysis = analysis(type);
        if (nativeCrash && type == GameExitType.GAME_CRASHED) {
            analysis = withFinding(analysis, "crash.rule.nativeCrash");
        }
        return new GameExit(exitCode, type, analysis);
    }

    CrashAnalysis analysis(GameExitType type) {
        if (type == GameExitType.NORMAL || type == GameExitType.USER_STOPPED) {
            return CrashAnalysis.NONE;
        }

        Set<CrashFinding> findings = new LinkedHashSet<>();
        addIfMatched(findings, outOfMemory, "crash.rule.outOfMemory");
        addIfMatched(findings, javaIncompatible, "crash.rule.javaIncompatible");
        addIfMatched(findings, jvmStartFailed, "crash.rule.jvmStartFailed");
        addIfMatched(findings, modMissing, "crash.rule.modMissing");
        addIfMatched(findings, modConflict, "crash.rule.modConflict");
        addIfMatched(findings, loaderError, "crash.rule.loaderError");
        if (graphics && !isForgeEarlyDisplayNoise()) {
            findings.add(CrashFinding.of("crash.rule.graphics"));
        }
        addIfMatched(findings, permission, "crash.rule.permission");
        addIfMatched(findings, path, "crash.rule.path");
        addIfMatched(findings, crashReportSaved, "crash.rule.crashReport");
        if (findings.isEmpty()) {
            findings.add(CrashFinding.of("crash.rule.unknown"));
        }
        return new CrashAnalysis(List.copyOf(findings));
    }

    private boolean isForgeEarlyDisplayNoise() {
        return earlyDisplay && glBindTextureNonGen && !graphicsNonNoise;
    }

    private static void addIfMatched(Set<CrashFinding> findings, boolean matched, String code) {
        if (matched) {
            findings.add(CrashFinding.of(code));
        }
    }

    private static CrashAnalysis withFinding(CrashAnalysis analysis, String code) {
        List<CrashFinding> findings = new ArrayList<>(analysis.findings());
        findings.removeIf(finding -> finding.code().equals("crash.rule.unknown"));
        if (findings.stream().noneMatch(finding -> finding.code().equals(code))) {
            findings.add(CrashFinding.of(code));
        }
        return new CrashAnalysis(findings);
    }

    private static boolean nativeCrashExit(int exitCode) {
        return switch (exitCode) {
            case WINDOWS_ACCESS_VIOLATION,
                 WINDOWS_ILLEGAL_INSTRUCTION,
                 WINDOWS_INTEGER_DIVIDE_BY_ZERO,
                 WINDOWS_STACK_OVERFLOW,
                 WINDOWS_HEAP_CORRUPTION,
                 WINDOWS_STACK_BUFFER_OVERRUN,
                 132, 133, 134, 135, 136, 137, 139 -> true;
            default -> false;
        };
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
