package org.chs.camlauncher.backend.launch.command;import org.chs.camlauncher.backend.instance.install.InstalledVersion;


import org.chs.camlauncher.backend.auth.AuthSession;
import org.chs.camlauncher.backend.launch.LaunchOptions;
import org.chs.camlauncher.backend.launch.LaunchPlan;
import org.chs.camlauncher.backend.metadata.model.JavaVersion;
import org.chs.camlauncher.backend.metadata.model.VersionInfo;
import org.chs.camlauncher.backend.runtime.model.JavaRuntime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LaunchCommandBuilderTest {
    @TempDir
    Path gameDirectory;

    @Test
    void placesMainClassBetweenJvmAndGameArguments() {
        LaunchPlan plan = plan("fake.Main");
        List<Path> classpath = List.of(Path.of("/tmp/a.jar"));

        LaunchCommand command = new LaunchCommandBuilder().build(plan, classpath);

        assertEquals(Path.of("/tmp/java"), command.javaExecutable());
        int cp = command.arguments().indexOf("-cp");
        int main = command.arguments().indexOf("fake.Main");
        assertTrue(cp >= 0 && main > cp);
        // 用 Path.toString() 而不是字面量：Windows 上 "/tmp/a.jar" 会变成 "\tmp\a.jar"。
        assertEquals(classpath.get(0).toString(), command.arguments().get(cp + 1));
    }

    @Test
    void rejectsMissingMainClass() {
        LaunchPlan plan = plan(null);

        assertThrows(IllegalArgumentException.class,
                () -> new LaunchCommandBuilder().build(plan, List.of()));
    }

    @Test
    void buildsArgumentFileAndManifestClasspathCommandVariants() {
        Path java = Path.of("/bin/java");
        Path argumentFile = Path.of("/tmp/jvm-args.txt");
        Path manifestJar = Path.of("/tmp/classpath.jar");
        LaunchCommand command = new LaunchCommand(
                java,
                List.of("-Xmx1G", "-cp", "old.jar", "-cp=old2.jar",
                        "-classpath", "old3.jar", "--class-path=old4.jar"),
                "fake.Main",
                List.of("--game"),
                Path.of("/tmp"),
                Map.of()
        );

        assertEquals(
                List.of(java.toString(), "@" + argumentFile, "fake.Main", "--game"),
                command.commandLineWithArgumentFile(argumentFile)
        );
        assertEquals(
                List.of(java.toString(), "-Xmx1G", "-cp", manifestJar.toString(),
                        "fake.Main", "--game"),
                command.commandLineWithManifestClasspath(manifestJar)
        );
    }

    private LaunchPlan plan(String mainClass) {
        VersionInfo manifest = new VersionInfo(
                "1.20.1", "release", null, mainClass, "5", null, null, null,
                null, new JavaVersion("java-runtime-gamma", 17), List.of(), null,
                null, null, null, null, null
        );
        InstalledVersion instance = new InstalledVersion(
                "1.20.1", manifest, gameDirectory,
                gameDirectory.resolve("versions/1.20.1"),
                gameDirectory.resolve("versions/1.20.1/1.20.1.json"),
                gameDirectory.resolve("versions/1.20.1/1.20.1.jar"),
                gameDirectory.resolve("libraries"),
                gameDirectory.resolve("assets"),
                null
        );
        return new LaunchPlan(
                instance,
                manifest,
                new AuthSession("Steve", UUID.randomUUID(), "token", "legacy", "{}"),
                new JavaRuntime(Path.of("/tmp/java"), "17.0.1", 17, "test", "x86_64", 64, true),
                LaunchOptions.defaults(),
                gameDirectory,
                gameDirectory.resolve("assets"),
                gameDirectory.resolve("versions/1.20.1/natives")
        );
    }
}
