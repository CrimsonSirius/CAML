package org.chs.camlauncher.backend.launch.process;

import java.util.List;

/**
 * 根据游戏整段输出识别常见崩溃原因。
 */
public final class CrashAnalyzer {
    static final List<String> OUT_OF_MEMORY_MARKERS = List.of(
            "java.lang.outofmemoryerror",
            "outofmemoryerror",
            "java heap space",
            "gc overhead limit exceeded",
            "could not reserve enough space for object heap",
            "not enough memory",
            "unable to allocate"
    );

    static final List<String> JAVA_MARKERS = List.of(
            "unsupportedclassversionerror",
            "class file version",
            "does not export",
            "incompatibleclasschangeerror",
            "requires java",
            "java version is too",
            "nashornscriptenginefactory"
    );

    static final List<String> JVM_START_MARKERS = List.of(
            "error occurred during initialization of vm",
            "could not create the java virtual machine",
            "could not find or load main class",
            "unrecognized option:",
            "invalid maximum heap size",
            "invalid initial heap size",
            "unable to access jarfile",
            "no main manifest attribute"
    );

    static final List<String> MOD_MISSING_MARKERS = List.of(
            "missing or unsupported mandatory dependencies",
            "missing dependency",
            "dependency is missing",
            "requires a mod",
            "requires mod",
            "mod file is missing"
    );

    static final List<String> MOD_CONFLICT_MARKERS = List.of(
            "duplicate mod",
            "duplicate mods",
            "multiple entries with same key",
            "multiple entries with the same key",
            "conflicting mod"
    );

    static final List<String> LOADER_MARKERS = List.of(
            "failed to create mod instance",
            "loaderexceptionmodcrash",
            "mixin apply failed",
            "mixintransformererror",
            "failed to load mod",
            "mod loading has failed",
            "a potential solution has been determined",
            "an exception was thrown, the game will display an error screen and halt."
    );

    static final List<String> GRAPHICS_MARKERS = List.of(
            "gl_invalid_operation",
            "opengl api error",
            "failed to create glfw",
            "glfw error",
            "pixel format not accelerated",
            "driver does not appear to support opengl",
            "the driver does not appear to support opengl",
            "exception_access_violation"
    );

    static final List<String> NON_NOISE_GRAPHICS_MARKERS = List.of(
            "failed to create glfw",
            "glfw error",
            "pixel format not accelerated",
            "driver does not appear to support opengl",
            "exception_access_violation"
    );

    static final List<String> PERMISSION_MARKERS = List.of(
            "accessdeniedexception",
            "permission denied",
            "access is denied",
            "operation not permitted",
            "拒绝访问",
            "权限不足"
    );

    static final List<String> PATH_MARKERS = List.of(
            "invalidpathexception",
            "nosuchfileexception",
            "filenotfoundexception",
            "the system cannot find the path specified",
            "no such file or directory"
    );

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
