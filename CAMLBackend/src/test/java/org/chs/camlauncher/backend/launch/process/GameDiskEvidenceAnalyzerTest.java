package org.chs.camlauncher.backend.launch.process;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameDiskEvidenceAnalyzerTest {
    @TempDir
    Path root;

    @Test
    void promotesNormalExitWhenGameLogContainsOutOfMemory() throws Exception {
        Path gameData = root.resolve("game");
        Path log = gameData.resolve("logs").resolve("latest.log");
        Files.createDirectories(log.getParent());
        Files.writeString(log, "java.lang.OutOfMemoryError: Java heap space\n");
        Files.setLastModifiedTime(log, FileTime.from(Instant.now()));

        GameExit adjusted = GameDiskEvidenceAnalyzer.apply(
                new GameExit(0, GameExitType.NORMAL), gameData, Instant.now().minusSeconds(10));

        assertEquals(GameExitType.GAME_CRASHED, adjusted.type());
        assertTrue(adjusted.crashAnalysis().contains("crash.rule.outOfMemory"));
    }

    @Test
    void promotesNormalExitWhenRecentCrashReportExists() throws Exception {
        Path gameData = root.resolve("game");
        Path report = gameData.resolve("crash-reports").resolve("crash.txt");
        Files.createDirectories(report.getParent());
        Files.writeString(report, "Description: test crash\n");
        Files.setLastModifiedTime(report, FileTime.from(Instant.now()));

        GameExit adjusted = GameDiskEvidenceAnalyzer.apply(
                new GameExit(0, GameExitType.NORMAL), gameData, Instant.now().minusSeconds(10));

        assertEquals(GameExitType.GAME_CRASHED, adjusted.type());
        assertTrue(adjusted.crashAnalysis().contains("crash.rule.crashReport"));
    }

    @Test
    void ignoresOldDiskEvidence() throws Exception {
        Path gameData = root.resolve("game");
        Path log = gameData.resolve("logs").resolve("latest.log");
        Files.createDirectories(log.getParent());
        Files.writeString(log, "java.lang.OutOfMemoryError: Java heap space\n");
        Files.setLastModifiedTime(log, FileTime.from(Instant.now().minusSeconds(3600)));

        GameExit adjusted = GameDiskEvidenceAnalyzer.apply(
                new GameExit(0, GameExitType.NORMAL), gameData, Instant.now());

        assertEquals(GameExitType.NORMAL, adjusted.type());
    }

    @Test
    void keepsUserStoppedEvenWhenEvidenceExists() throws Exception {
        Path gameData = root.resolve("game");
        Path report = gameData.resolve("crash-reports").resolve("crash.txt");
        Files.createDirectories(report.getParent());
        Files.writeString(report, "Description: test crash\n");
        Files.setLastModifiedTime(report, FileTime.from(Instant.now()));

        GameExit adjusted = GameDiskEvidenceAnalyzer.apply(
                new GameExit(0, GameExitType.USER_STOPPED), gameData, Instant.now().minusSeconds(10));

        assertEquals(GameExitType.USER_STOPPED, adjusted.type());
    }
}
