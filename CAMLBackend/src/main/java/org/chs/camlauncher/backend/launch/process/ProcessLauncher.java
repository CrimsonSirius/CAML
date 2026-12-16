package org.chs.camlauncher.backend.launch.process;

import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.launch.LaunchException;
import org.chs.camlauncher.backend.launch.LaunchEnvironment;
import org.chs.camlauncher.backend.launch.LaunchFailure;
import org.chs.camlauncher.backend.launch.LaunchPlan;
import org.chs.camlauncher.backend.launch.command.ClasspathOptions;
import org.chs.camlauncher.backend.launch.command.LaunchCommand;
import org.chs.camlauncher.backend.launch.command.LaunchCommandBuilder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

public final class ProcessLauncher {
    private final LaunchCommandBuilder commandBuilder;

    public ProcessLauncher() {
        this(new LaunchCommandBuilder());
    }

    public ProcessLauncher(LaunchCommandBuilder commandBuilder) {
        this.commandBuilder = Objects.requireNonNull(commandBuilder, "commandBuilder");
    }

    private static GameProcess start(
            List<String> commandLine,
            Path workingDirectory,
            Map<String, String> environment,
            ProcessListener listener,
            Path cleanupFile
    ) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(commandLine);
        builder.directory(workingDirectory.toFile());
        // stdout/stderr 在进程层合并，避免两个读取线程造成输出顺序不确定。
        builder.redirectErrorStream(true);
        builder.environment().putAll(environment);
        LaunchEnvironment.applyUserLocalBin(builder.environment());
        return new GameProcess(builder.start(), commandLine, listener, cleanupFile);
    }

    static void prependPathEntry(Map<String, String> environment, Path entry) {
        LaunchEnvironment.prependPathEntry(environment, entry);
    }

    static List<String> withoutClasspathOptions(List<String> jvmArguments) {
        return ClasspathOptions.withoutClasspathOptions(jvmArguments);
    }

    public GameProcess launch(LaunchPlan plan, List<Path> classpath, ProcessListener listener)
            throws IOException {
        LaunchCommand command = commandBuilder.build(plan, classpath);
        try {
            return start(command.asList(), command.workingDirectory(), command.environment(), listener, null);
        } catch (IOException firstFailure) {
            if (!LaunchException.isCommandTooLong(firstFailure)) {
                throw LaunchException.from(firstFailure);
            }

            IOException argFileFailure = null;
            if (plan.java().majorVersion() >= 9) {
                try {
                    return launchWithArgFile(command, listener);
                } catch (IOException e) {
                    argFileFailure = e;
                }
            }

            try {
                return launchWithManifest(command, classpath, listener);
            } catch (IOException manifestFailure) {
                if (argFileFailure != null) {
                    manifestFailure.addSuppressed(argFileFailure);
                }
                throw new LaunchException(
                        LaunchFailure.COMMAND_TOO_LONG,
                        BackendError.of("launch.commandTooLongAfterFallback"),
                        manifestFailure
                );
            }
        }

    }

    private GameProcess launchWithArgFile(LaunchCommand command, ProcessListener listener)
            throws IOException {
        Path argumentFile = ArgumentFile.write(command.jvmArguments());
        try {
            return start(
                    command.commandLineWithArgumentFile(argumentFile),
                    command.workingDirectory(),
                    command.environment(),
                    listener,
                    argumentFile
            );
        } catch (IOException e) {
            Files.deleteIfExists(argumentFile);
            throw e;
        }
    }

    private GameProcess launchWithManifest(
            LaunchCommand command,
            List<Path> classpath,
            ProcessListener listener
    ) throws IOException {
        Path manifestJar = ClasspathManifest.create(classpath);
        try {
            return start(
                    command.commandLineWithManifestClasspath(manifestJar),
                    command.workingDirectory(),
                    command.environment(),
                    listener,
                    manifestJar
            );
        } catch (IOException e) {
            Files.deleteIfExists(manifestJar);
            throw e;
        }
    }
}
