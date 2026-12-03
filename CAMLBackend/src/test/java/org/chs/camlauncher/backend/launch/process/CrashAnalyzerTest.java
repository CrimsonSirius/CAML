package org.chs.camlauncher.backend.launch.process;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrashAnalyzerTest {
    @Test
    void detectsOutOfMemory() {
        assertFinding("crash.rule.outOfMemory",
                "java.lang.OutOfMemoryError: Java heap space");
    }

    @Test
    void detectsJavaVersionProblems() {
        assertFinding("crash.rule.javaIncompatible",
                "java.lang.UnsupportedClassVersionError: class file version 65.0");
    }

    @Test
    void detectsJvmStartFailure() {
        assertFinding("crash.rule.jvmStartFailed",
                "Error: Could not find or load main class net.minecraft.client.main.Main");
    }

    @Test
    void detectsMissingModDependency() {
        assertFinding("crash.rule.modMissing",
                "Missing or unsupported mandatory dependencies");
    }

    @Test
    void detectsModConflict() {
        assertFinding("crash.rule.modConflict",
                "Duplicate mods found for modid example");
    }

    @Test
    void detectsLoaderFailure() {
        assertFinding("crash.rule.loaderError",
                "Failed to create mod instance. ModID: example");
    }

    @Test
    void detectsGraphicsFailure() {
        assertFinding("crash.rule.graphics",
                "OpenGL API ERROR: 1 (GL_INVALID_OPERATION)");
    }

    @Test
    void ignoresKnownForgeEarlyDisplayNoise() {
        CrashAnalysis analysis = CrashAnalyzer.analyze(GameExitType.GAME_CRASHED, List.of(
                "OpenGL API ERROR: 1 (GL_INVALID_OPERATION in glBindTexture(non-gen name))",
                "at net.minecraftforge.fml.earlydisplay.RenderElement.render"
        ));

        assertFalse(analysis.contains("crash.rule.graphics"));
    }

    @Test
    void detectsPermissionFailure() {
        assertFinding("crash.rule.permission",
                "java.nio.file.AccessDeniedException: logs/latest.log");
    }

    @Test
    void detectsInvalidPath() {
        assertFinding("crash.rule.path",
                "java.nio.file.InvalidPathException: Illegal char <:>");
    }

    @Test
    void reportsCrashReportEvidence() {
        assertFinding("crash.rule.crashReport",
                "Crash report saved to: crash-reports/crash.txt");
    }

    @Test
    void fallsBackToUnknownForUnrecognizedCrash() {
        assertFinding("crash.rule.unknown", "unexpected process failure");
    }

    @Test
    void doesNotAnalyzeNormalOrUserStoppedExits() {
        assertFalse(CrashAnalyzer.analyze(GameExitType.NORMAL,
                List.of("java.lang.OutOfMemoryError")).hasFindings());
        assertFalse(CrashAnalyzer.analyze(GameExitType.USER_STOPPED,
                List.of("Crash report saved to: crash.txt")).hasFindings());
    }

    private static void assertFinding(String code, String line) {
        CrashAnalysis analysis = CrashAnalyzer.analyze(
                GameExitType.GAME_CRASHED, List.of(line));
        assertTrue(analysis.contains(code), () -> "missing " + code + " in " + analysis);
    }
}
