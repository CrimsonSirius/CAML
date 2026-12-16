package org.chs.camlauncher.backend.launch.process;

import java.util.List;
import java.util.Locale;

/**
 * 游戏输出的统一识别规则，供退出分类和崩溃分析共同使用。
 */
final class GameOutputRules {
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

    static final List<String> NORMAL_EXIT_MARKERS = List.of(
            "someone is closing me!",
            "restarting minecraft with command"
    );

    static final List<String> CRASH_REPORT_MARKERS = List.of(
            "crash report saved to",
            "this crash report has been saved to:"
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

    private static final int WINDOWS_ACCESS_VIOLATION = 0xC0000005;
    private static final int WINDOWS_ILLEGAL_INSTRUCTION = 0xC000001D;
    private static final int WINDOWS_INTEGER_DIVIDE_BY_ZERO = 0xC0000094;
    private static final int WINDOWS_STACK_OVERFLOW = 0xC00000FD;
    private static final int WINDOWS_HEAP_CORRUPTION = 0xC0000374;
    private static final int WINDOWS_STACK_BUFFER_OVERRUN = 0xC0000409;

    private GameOutputRules() {
    }

    static boolean containsAny(String text, List<String> markers) {
        for (String marker : markers) {
            if (text.contains(marker)) {
                return true;
            }
        }
        return false;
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

    static boolean isNativeCrashExit(int exitCode) {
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
}
