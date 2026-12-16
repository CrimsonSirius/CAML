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
        outOfMemory |= GameOutputRules.containsAny(output, GameOutputRules.OUT_OF_MEMORY_MARKERS);
        javaIncompatible |= GameOutputRules.containsAny(output, GameOutputRules.JAVA_MARKERS);
        jvmStartFailed |= GameOutputRules.containsAny(output, GameOutputRules.JVM_START_MARKERS);
        modMissing |= GameOutputRules.containsAny(output, GameOutputRules.MOD_MISSING_MARKERS);
        modConflict |= GameOutputRules.containsAny(output, GameOutputRules.MOD_CONFLICT_MARKERS);
        loaderError |= GameOutputRules.containsAny(output, GameOutputRules.LOADER_MARKERS);
        graphics |= GameOutputRules.containsAny(output, GameOutputRules.GRAPHICS_MARKERS);
        graphicsNonNoise |= GameOutputRules.containsAny(output, GameOutputRules.NON_NOISE_GRAPHICS_MARKERS);
        earlyDisplay |= output.contains("earlydisplay");
        glBindTextureNonGen |= output.contains("glbindtexture(non-gen name)");
        permission |= GameOutputRules.containsAny(output, GameOutputRules.PERMISSION_MARKERS);
        path |= GameOutputRules.containsAny(output, GameOutputRules.PATH_MARKERS);
        crashReportSaved |= GameOutputRules.containsAny(output, GameOutputRules.CRASH_REPORT_MARKERS);
        crashMarker |= GameOutputRules.containsAny(output, GameOutputRules.CRASH_MARKERS);
        normalExit |= GameOutputRules.containsAny(output, GameOutputRules.NORMAL_EXIT_MARKERS);
        if (!startupObserved) {
            startupObserved = GameOutputRules.looksStarted(line);
        }
    }

    void markStartupObserved() {
        startupObserved = true;
    }

    GameExit toExit(int exitCode, boolean userStopped) {
        boolean nativeCrash = GameOutputRules.isNativeCrashExit(exitCode);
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

}
