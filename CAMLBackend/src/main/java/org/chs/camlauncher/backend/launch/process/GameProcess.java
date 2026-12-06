package org.chs.camlauncher.backend.launch.process;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class GameProcess implements AutoCloseable {
    private static final int MAX_RECENT_LINES = 200;
    private static final long STOP_GRACE_SECONDS = 3L;

    private final Process process;
    private final List<String> command;
    private final Thread stdoutPump;
    private final Thread stderrPump;
    private final Thread exitWatcher;
    private final Deque<String> recentLines = new ArrayDeque<>();
    private final AtomicBoolean startupObserved = new AtomicBoolean();
    private volatile boolean userStopRequested;

    GameProcess(Process process, List<String> command, ProcessListener listener, Path cleanupFile) {
        this.process = process;
        this.command = redactCommand(command);
        ProcessListener actualListener = listener == null ? ProcessListener.NONE : listener;
        this.stdoutPump = pump(process.getInputStream(), false, actualListener, "caml-game-stdout");
        this.stderrPump = pump(process.getErrorStream(), true, actualListener, "caml-game-stderr");
        this.exitWatcher = new Thread(() -> {
            try {
                int exitCode = process.waitFor();
                stdoutPump.join();
                stderrPump.join();
                actualListener.onExit(GameExitClassifier.classify(
                        exitCode, userStopRequested, startupObserved.get(), recentLines()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                if (cleanupFile != null) {
                    try {
                        Files.deleteIfExists(cleanupFile);
                    } catch (IOException ignored) {
                    }
                }
            }
        }, "caml-game-exit");
        exitWatcher.setDaemon(true);
        exitWatcher.start();
    }

    public List<String> command() {
        return command;
    }

    public boolean isAlive() {
        return process.isAlive();
    }

    public int waitFor() throws InterruptedException {
        return process.waitFor();
    }

    public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
        return process.waitFor(timeout, unit);
    }

    public int exitValue() {
        return process.exitValue();
    }

    public void stop() {
        userStopRequested = true;
        process.descendants().forEach(ProcessHandle::destroy);
        process.destroy();
        try {
            if (!process.waitFor(STOP_GRACE_SECONDS, TimeUnit.SECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                process.waitFor(STOP_GRACE_SECONDS, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        stop();
    }

    private Thread pump(InputStream input, boolean error, ProcessListener listener, String name) {
        Thread thread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(input, StandardCharsets.UTF_8))) {
                MinecraftLogFormatter formatter = new MinecraftLogFormatter();
                String line;
                while ((line = reader.readLine()) != null) {
                    for (String formatted : formatter.accept(line)) {
                        recordLine(formatted);
                        listener.onLog(formatted, error);
                    }
                }
                for (String formatted : formatter.flush()) {
                    recordLine(formatted);
                    listener.onLog(formatted, error);
                }
            } catch (IOException e) {
                listener.onLog("Failed to read process output: " + e.getMessage(), true);
            }
        }, name);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private void recordLine(String line) {
        if (line == null || line.isBlank()) {
            return;
        }
        if (!startupObserved.get() && GameExitClassifier.looksStarted(line)) {
            startupObserved.set(true);
        }
        synchronized (recentLines) {
            recentLines.addLast(line);
            while (recentLines.size() > MAX_RECENT_LINES) {
                recentLines.removeFirst();
            }
        }
    }

    private List<String> recentLines() {
        synchronized (recentLines) {
            return List.copyOf(recentLines);
        }
    }

    private static List<String> redactCommand(List<String> command) {
        List<String> result = new ArrayList<>(command.size());
        boolean redactNext = false;
        for (String argument : command) {
            if (redactNext) {
                result.add("<redacted>");
                redactNext = false;
                continue;
            }
            String lower = argument == null ? "" : argument.toLowerCase(Locale.ROOT);
            if (lower.equals("--accesstoken")
                    || lower.equals("--clienttoken")
                    || lower.equals("--auth_session")
                    || lower.equals("--auth_access_token")) {
                result.add(argument);
                redactNext = true;
                continue;
            }
            result.add(redactInlineToken(argument));
        }
        return List.copyOf(result);
    }

    private static String redactInlineToken(String argument) {
        if (argument == null) {
            return null;
        }
        String lower = argument.toLowerCase(Locale.ROOT);
        if (lower.startsWith("--accesstoken=")
                || lower.startsWith("--clienttoken=")
                || lower.startsWith("--auth_session=")
                || lower.startsWith("--auth_access_token=")) {
            int separator = argument.indexOf('=');
            return argument.substring(0, separator + 1) + "<redacted>";
        }
        return argument;
    }
}
