package org.chs.camlauncher.backend.launch;

import org.chs.camlauncher.backend.metadata.rule.RuleEvaluator;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 启动进程与启动前预检共享的环境规则。
 */
public final class LaunchEnvironment {
    private static final String PATH = "PATH";

    private LaunchEnvironment() {
    }

    public static void applyUserLocalBin(Map<String, String> environment) {
        if (!"linux".equals(RuleEvaluator.currentOsName())) {
            return;
        }
        Path localBin = userLocalBin();
        if (Files.isDirectory(localBin)) {
            prependPathEntry(environment, localBin);
        }
    }

    public static void prependPathEntry(Map<String, String> environment, Path entry) {
        String value = environment.getOrDefault(PATH, System.getenv(PATH));
        String entryString = entry.toAbsolutePath().normalize().toString();
        if (value == null || value.isBlank()) {
            environment.put(PATH, entryString);
            return;
        }
        boolean present = Arrays.stream(value.split(Pattern.quote(File.pathSeparator)))
                .anyMatch(part -> part.equals(entryString));
        if (!present) {
            environment.put(PATH, entryString + File.pathSeparator + value);
        }
    }

    public static String effectivePath(Map<String, String> environmentVariables) {
        String override = environmentVariables == null ? null : environmentVariables.get(PATH);
        return override != null ? override : System.getenv(PATH);
    }

    public static Path userLocalBin() {
        return Path.of(System.getProperty("user.home"), ".local", "bin");
    }

    public static boolean commandAvailable(String command, String path, Path userLocalBin) {
        if (userLocalBin != null && isExecutable(userLocalBin.resolve(command))) {
            return true;
        }
        if (path == null || path.isBlank()) {
            return false;
        }
        for (String entry : path.split(Pattern.quote(File.pathSeparator))) {
            if (!entry.isBlank() && isExecutable(Path.of(entry).resolve(command))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isExecutable(Path path) {
        return Files.isRegularFile(path) && Files.isExecutable(path);
    }
}
