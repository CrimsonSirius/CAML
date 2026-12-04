package org.chs.camlauncher.backend.launch.process;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 根据游戏最近输出识别常见崩溃原因。
 */
public final class CrashAnalyzer {
    private static final List<String> OUT_OF_MEMORY_MARKERS = List.of(
            "java.lang.outofmemoryerror",
            "outofmemoryerror",
            "java heap space",
            "gc overhead limit exceeded",
            "could not reserve enough space for object heap",
            "not enough memory",
            "unable to allocate"
    );

    private static final List<String> JAVA_MARKERS = List.of(
            "unsupportedclassversionerror",
            "class file version",
            "does not export",
            "incompatibleclasschangeerror",
            "requires java",
            "java version is too",
            "nashornscriptenginefactory"
    );

    private static final List<String> JVM_START_MARKERS = List.of(
            "error occurred during initialization of vm",
            "could not create the java virtual machine",
            "could not find or load main class",
            "unrecognized option:",
            "invalid maximum heap size",
            "invalid initial heap size",
            "unable to access jarfile",
            "no main manifest attribute"
    );

    private static final List<String> MOD_MISSING_MARKERS = List.of(
            "missing or unsupported mandatory dependencies",
            "missing dependency",
            "dependency is missing",
            "requires a mod",
            "requires mod",
            "mod file is missing"
    );

    private static final List<String> MOD_CONFLICT_MARKERS = List.of(
            "duplicate mod",
            "duplicate mods",
            "multiple entries with same key",
            "multiple entries with the same key",
            "conflicting mod"
    );

    private static final List<String> LOADER_MARKERS = List.of(
            "failed to create mod instance",
            "loaderexceptionmodcrash",
            "mixin apply failed",
            "mixintransformererror",
            "failed to load mod",
            "mod loading has failed",
            "a potential solution has been determined",
            "an exception was thrown, the game will display an error screen and halt."
    );

    private static final List<String> GRAPHICS_MARKERS = List.of(
            "gl_invalid_operation",
            "opengl api error",
            "failed to create glfw",
            "glfw error",
            "pixel format not accelerated",
            "driver does not appear to support opengl",
            "the driver does not appear to support opengl",
            "exception_access_violation"
    );

    private static final List<String> NON_NOISE_GRAPHICS_MARKERS = List.of(
            "failed to create glfw",
            "glfw error",
            "pixel format not accelerated",
            "driver does not appear to support opengl",
            "exception_access_violation"
    );

    private static final List<String> PERMISSION_MARKERS = List.of(
            "accessdeniedexception",
            "permission denied",
            "access is denied",
            "operation not permitted",
            "拒绝访问",
            "权限不足"
    );

    private static final List<String> PATH_MARKERS = List.of(
            "invalidpathexception",
            "nosuchfileexception",
            "filenotfoundexception",
            "the system cannot find the path specified",
            "no such file or directory"
    );

    private CrashAnalyzer() {
    }

    public static CrashAnalysis analyze(GameExitType type, List<String> recentLines) {
        if (type == GameExitType.NORMAL || type == GameExitType.USER_STOPPED) {
            return CrashAnalysis.NONE;
        }

        String output = normalize(recentLines);
        Set<CrashFinding> findings = new LinkedHashSet<>();
        addIfMatch(findings, output, OUT_OF_MEMORY_MARKERS, "crash.rule.outOfMemory");
        addIfMatch(findings, output, JAVA_MARKERS, "crash.rule.javaIncompatible");
        addIfMatch(findings, output, JVM_START_MARKERS, "crash.rule.jvmStartFailed");
        addIfMatch(findings, output, MOD_MISSING_MARKERS, "crash.rule.modMissing");
        addIfMatch(findings, output, MOD_CONFLICT_MARKERS, "crash.rule.modConflict");
        addIfMatch(findings, output, LOADER_MARKERS, "crash.rule.loaderError");
        if (containsAny(output, GRAPHICS_MARKERS) && !isForgeEarlyDisplayNoise(output)) {
            findings.add(CrashFinding.of("crash.rule.graphics"));
        }
        addIfMatch(findings, output, PERMISSION_MARKERS, "crash.rule.permission");
        addIfMatch(findings, output, PATH_MARKERS, "crash.rule.path");

        if (output.contains("crash report saved to")
                || output.contains("this crash report has been saved to:")) {
            findings.add(CrashFinding.of("crash.rule.crashReport"));
        }
        if (findings.isEmpty()) {
            findings.add(CrashFinding.of("crash.rule.unknown"));
        }
        return new CrashAnalysis(List.copyOf(findings));
    }

    private static void addIfMatch(Set<CrashFinding> findings, String output,
                                   List<String> markers, String code) {
        for (String marker : markers) {
            if (output.contains(marker)) {
                findings.add(CrashFinding.of(code));
                return;
            }
        }
    }

    private static boolean isForgeEarlyDisplayNoise(String output) {
        return output.contains("earlydisplay")
                && output.contains("glbindtexture(non-gen name)")
                && !containsAny(output, NON_NOISE_GRAPHICS_MARKERS);
    }

    private static boolean containsAny(String text, List<String> markers) {
        for (String marker : markers) {
            if (text.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return "";
        }
        StringBuilder output = new StringBuilder();
        for (String line : lines) {
            if (line != null && !line.isBlank()) {
                output.append(line.toLowerCase(Locale.ROOT)).append('\n');
            }
        }
        return output.toString();
    }
}
