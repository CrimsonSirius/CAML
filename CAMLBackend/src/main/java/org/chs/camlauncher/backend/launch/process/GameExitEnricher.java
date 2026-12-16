package org.chs.camlauncher.backend.launch.process;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * 根据游戏进程输出和磁盘证据统一补充退出结果。
 */
public final class GameExitEnricher {
    private static final long MAX_TAIL_BYTES = 4L * 1024 * 1024;
    private static final int MAX_CRASH_REPORTS = 5;
    static final String CRASH_REPORT_FINDING = "crash.rule.crashReport";
    private static final String UNKNOWN_FINDING = "crash.rule.unknown";

    private GameExitEnricher() {
    }

    public static GameExit apply(GameExit exit, Path gameDataDirectory, Instant since) {
        if (exit.type() == GameExitType.USER_STOPPED
                || gameDataDirectory == null || since == null) {
            return exit;
        }

        GameOutputSignals signals = new GameOutputSignals();
        Path logsDirectory = gameDataDirectory.resolve("logs");
        readTail(logsDirectory.resolve("latest.log"), signals, since);
        readTail(logsDirectory.resolve("debug.log"), signals, since);

        List<Path> reports = CrashReportDetector.findRecent(gameDataDirectory, since);
        reports.stream().limit(MAX_CRASH_REPORTS).forEach(report -> readTail(report, signals, since));
        readHsErrFiles(gameDataDirectory, signals, since);

        GameExit diskExit = signals.toExit(exit.exitCode(), false);
        CrashAnalysis diskAnalysis = signals.analysis(GameExitType.GAME_CRASHED);
        List<CrashFinding> findings = new ArrayList<>(exit.crashAnalysis().findings());
        for (CrashFinding finding : diskAnalysis.findings()) {
            if (!finding.code().equals(UNKNOWN_FINDING) && !findings.contains(finding)) {
                findings.add(finding);
            }
        }
        if (!reports.isEmpty()) {
            addCrashReportFinding(findings);
        }

        GameExitType type = exit.type();
        if ((type == GameExitType.NORMAL || type == GameExitType.UNKNOWN)
                && (diskExit.isFailure() || !reports.isEmpty())) {
            type = diskExit.isFailure() ? diskExit.type() : GameExitType.GAME_CRASHED;
        }
        return new GameExit(exit.exitCode(), type, new CrashAnalysis(findings));
    }

    static GameExit applyCrashReport(GameExit exit, boolean hasReport) {
        if (exit.type() == GameExitType.USER_STOPPED || !hasReport) {
            return exit;
        }
        List<CrashFinding> findings = new ArrayList<>(exit.crashAnalysis().findings());
        addCrashReportFinding(findings);
        GameExitType type = exit.type() == GameExitType.NORMAL
                ? GameExitType.GAME_CRASHED
                : exit.type();
        return new GameExit(exit.exitCode(), type, new CrashAnalysis(findings));
    }

    private static void addCrashReportFinding(List<CrashFinding> findings) {
        if (findings.stream().noneMatch(finding -> finding.code().equals(CRASH_REPORT_FINDING))) {
            findings.add(CrashFinding.of(CRASH_REPORT_FINDING));
        }
    }

    private static void readHsErrFiles(Path gameDataDirectory, GameOutputSignals signals,
                                       Instant since) {
        try (Stream<Path> files = Files.list(gameDataDirectory)) {
            files.filter(Files::isRegularFile)
                    .filter(GameExitEnricher::isHsErrFile)
                    .filter(path -> modifiedAtOrAfter(path, since))
                    .forEach(path -> readTail(path, signals, since));
        } catch (IOException ignored) {
        }
    }

    private static boolean isHsErrFile(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.startsWith("hs_err_pid") && name.endsWith(".log");
    }

    private static void readTail(Path file, GameOutputSignals signals, Instant since) {
        if (!Files.isRegularFile(file) || !modifiedAtOrAfter(file, since)) {
            return;
        }
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            long start = Math.max(0, channel.size() - MAX_TAIL_BYTES);
            channel.position(start);
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    Channels.newInputStream(channel), StandardCharsets.UTF_8))) {
                String line;
                boolean skipPartial = start > 0;
                while ((line = reader.readLine()) != null) {
                    if (skipPartial) {
                        skipPartial = false;
                        continue;
                    }
                    signals.accept(line);
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static boolean modifiedAtOrAfter(Path path, Instant since) {
        try {
            return !Files.getLastModifiedTime(path).toInstant().isBefore(since.minusSeconds(2));
        } catch (IOException e) {
            return false;
        }
    }
}
