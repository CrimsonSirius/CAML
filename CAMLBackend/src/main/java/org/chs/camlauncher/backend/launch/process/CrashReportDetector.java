package org.chs.camlauncher.backend.launch.process;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * 检查本次启动后是否在游戏数据目录写入了 Minecraft 崩溃报告。
 */
public final class CrashReportDetector {
    private static final String CRASH_REPORTS_DIRECTORY = "crash-reports";
    private static final String CRASH_REPORT_FINDING = "crash.rule.crashReport";

    private CrashReportDetector() {
    }

    public static Optional<Path> findSince(Path gameDataDirectory, Instant since) {
        return findRecent(gameDataDirectory, since).stream().findFirst();
    }

    public static List<Path> findRecent(Path gameDataDirectory, Instant since) {
        if (gameDataDirectory == null || since == null) {
            return List.of();
        }
        Path directory = gameDataDirectory.resolve(CRASH_REPORTS_DIRECTORY);
        if (!Files.isDirectory(directory)) {
            return List.of();
        }

        Instant threshold = since.minusSeconds(2);
        try (Stream<Path> files = Files.list(directory)) {
            return files
                    .filter(Files::isRegularFile)
                    .filter(CrashReportDetector::isTextReport)
                    .filter(path -> modifiedAtOrAfter(path, threshold))
                    .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /**
     * 把磁盘上的崩溃报告纳入退出结果；退出码为 0 但存在报告时提升为崩溃。
     */
    public static GameExit apply(GameExit exit, Path gameDataDirectory, Instant since) {
        if (exit.type() == GameExitType.USER_STOPPED
                || findSince(gameDataDirectory, since).isEmpty()) {
            return exit;
        }

        List<CrashFinding> findings = new ArrayList<>(exit.crashAnalysis().findings());
        if (findings.stream().noneMatch(finding -> finding.code().equals(CRASH_REPORT_FINDING))) {
            findings.add(CrashFinding.of(CRASH_REPORT_FINDING));
        }
        GameExitType type = exit.type() == GameExitType.NORMAL
                ? GameExitType.GAME_CRASHED
                : exit.type();
        return new GameExit(exit.exitCode(), type, new CrashAnalysis(findings));
    }

    private static boolean isTextReport(Path path) {
        return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".txt");
    }

    private static boolean modifiedAtOrAfter(Path path, Instant threshold) {
        try {
            return !Files.getLastModifiedTime(path).toInstant().isBefore(threshold);
        } catch (IOException e) {
            return false;
        }
    }
}
