package org.chs.camlauncher.backend.launch.process;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameExitClassifierTest {
    @Test
    void classifiesZeroExitAsNormal() {
        assertEquals(GameExitType.NORMAL,
                GameExitClassifier.classify(0, false, false, List.of()).type());
    }

    @Test
    void userStopOverridesExitCodeAndCrashLogs() {
        GameExit exit = GameExitClassifier.classify(
                1, true, true, List.of("Crash report saved to: crash.txt"));

        assertEquals(GameExitType.USER_STOPPED, exit.type());
        assertFalse(exit.isFailure());
    }

    @Test
    void detectsJvmStartFailure() {
        assertEquals(GameExitType.JVM_START_FAILED,
                GameExitClassifier.classify(1, false, false, List.of(
                        "Error occurred during initialization of VM",
                        "Could not create the Java Virtual Machine"
                )).type());
    }

    @Test
    void detectsCrashReportMarker() {
        assertEquals(GameExitType.GAME_CRASHED,
                GameExitClassifier.classify(0, false, true, List.of(
                        "Crash report saved to: crash-reports/crash.txt"
                )).type());
    }

    @Test
    void detectsPermissionFailureBeforeJvmOrCrashMarkers() {
        assertEquals(GameExitType.PERMISSION_DENIED,
                GameExitClassifier.classify(1, false, false, List.of(
                        "java.nio.file.AccessDeniedException: logs/latest.log",
                        "Error occurred during initialization of VM"
                )).type());
    }

    @Test
    void treatsNonZeroExitAfterStartupAsCrash() {
        assertEquals(GameExitType.GAME_CRASHED,
                GameExitClassifier.classify(1, false, true, List.of()).type());
    }

    @Test
    void attachesCrashAnalysisToExitResult() {
        GameExit exit = GameExitClassifier.classify(1, false, true, List.of(
                "java.lang.OutOfMemoryError: Java heap space"
        ));

        assertEquals(GameExitType.GAME_CRASHED, exit.type());
        assertTrue(exit.crashAnalysis().contains("crash.rule.outOfMemory"));
    }

    @Test
    void leavesEarlyNonZeroExitWithoutEvidenceUnknown() {
        assertEquals(GameExitType.UNKNOWN,
                GameExitClassifier.classify(2, false, false, List.of(
                        "some launcher output"
                )).type());
    }

    @Test
    void recognizesExplicitNormalExitLog() {
        assertEquals(GameExitType.NORMAL,
                GameExitClassifier.classify(1, false, true, List.of(
                        "Someone is closing me!"
                )).type());
    }

    @Test
    void crashMarkerWinsOverNormalExitMarker() {
        assertEquals(GameExitType.GAME_CRASHED,
                GameExitClassifier.classify(1, false, true, List.of(
                        "Someone is closing me!",
                        "Crash report saved to: crash-reports/crash.txt"
                )).type());
    }

    @Test
    void crashMarkerWinsOverNormalExitMarkerAtZeroExit() {
        assertEquals(GameExitType.GAME_CRASHED,
                GameExitClassifier.classify(0, false, true, List.of(
                        "Someone is closing me!",
                        "Crash report saved to: crash-reports/crash.txt"
                )).type());
    }

    @Test
    void mapsWindowsAccessViolationToNativeCrash() {
        GameExit exit = GameExitClassifier.classify(
                0xC0000005, false, true, List.of());

        assertEquals(GameExitType.GAME_CRASHED, exit.type());
        assertTrue(exit.crashAnalysis().contains("crash.rule.nativeCrash"));
    }

    @Test
    void mapsUnixSegmentationFaultToNativeCrash() {
        GameExit exit = GameExitClassifier.classify(139, false, true, List.of());

        assertEquals(GameExitType.GAME_CRASHED, exit.type());
        assertTrue(exit.crashAnalysis().contains("crash.rule.nativeCrash"));
    }

    @Test
    void mapsSigkillToNativeCrash() {
        GameExit exit = GameExitClassifier.classify(137, false, false, List.of());

        assertEquals(GameExitType.GAME_CRASHED, exit.type());
        assertTrue(exit.crashAnalysis().contains("crash.rule.nativeCrash"));
    }

    @Test
    void leavesSigtermUnclassified() {
        assertEquals(GameExitType.UNKNOWN,
                GameExitClassifier.classify(143, false, false, List.of()).type());
    }

    @Test
    void recognizesStartupMarkers() {
        assertTrue(GameExitClassifier.looksStarted("Setting user: Steve"));
        assertTrue(GameExitClassifier.looksStarted(
                "Created: 1024x512x4 minecraft:textures/atlas/blocks.png-atlas"));
        assertFalse(GameExitClassifier.looksStarted("Loading libraries"));
    }
}
