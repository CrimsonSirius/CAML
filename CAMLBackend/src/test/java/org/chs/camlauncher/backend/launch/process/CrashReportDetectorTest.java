package org.chs.camlauncher.backend.launch.process;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrashReportDetectorTest {
    @TempDir
    Path root;

    @Test
    void findsCrashReportWrittenAfterLaunch() throws Exception {
        Path gameData = root.resolve("game");
        Path report = gameData.resolve("crash-reports").resolve("crash-2026-12-08.txt");
        Files.createDirectories(report.getParent());
        Files.writeString(report, "crash");
        Files.setLastModifiedTime(report, FileTime.from(Instant.now()));

        assertTrue(CrashReportDetector.findSince(gameData, Instant.now().minusSeconds(10)).isPresent());
    }

    @Test
    void ignoresOldCrashReport() throws Exception {
        Path gameData = root.resolve("game");
        Path report = gameData.resolve("crash-reports").resolve("crash-old.txt");
        Files.createDirectories(report.getParent());
        Files.writeString(report, "old");
        Files.setLastModifiedTime(report, FileTime.from(Instant.now().minusSeconds(3600)));

        assertFalse(CrashReportDetector.findSince(gameData, Instant.now()).isPresent());
    }

    @Test
    void promotesZeroExitWithCrashReport() throws Exception {
        Path gameData = root.resolve("game");
        Path report = gameData.resolve("crash-reports").resolve("crash.txt");
        Files.createDirectories(report.getParent());
        Files.writeString(report, "crash");
        Files.setLastModifiedTime(report, FileTime.from(Instant.now()));

        GameExit adjusted = CrashReportDetector.apply(
                new GameExit(0, GameExitType.NORMAL), gameData, Instant.now().minusSeconds(10));

        assertEquals(GameExitType.GAME_CRASHED, adjusted.type());
        assertTrue(adjusted.crashAnalysis().contains("crash.rule.crashReport"));
    }
}
