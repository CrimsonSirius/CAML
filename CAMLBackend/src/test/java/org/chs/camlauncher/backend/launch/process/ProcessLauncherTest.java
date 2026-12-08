package org.chs.camlauncher.backend.launch.process;import org.chs.camlauncher.backend.instance.install.InstalledVersion;


import org.chs.camlauncher.backend.auth.AuthSession;
import org.chs.camlauncher.backend.launch.LaunchOptions;
import org.chs.camlauncher.backend.launch.LaunchPlan;
import org.chs.camlauncher.backend.metadata.model.JavaVersion;
import org.chs.camlauncher.backend.metadata.model.VersionInfo;
import org.chs.camlauncher.backend.runtime.model.JavaRuntime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProcessLauncherTest {
    @TempDir
    Path gameDirectory;

    @Test
    void launchesProcessAndPumpsOutputAndExitCode() throws Exception {
        RecordingListener listener = new RecordingListener();

        try (GameProcess process = new ProcessLauncher().launch(
                plan(javaExecutable()), realClasspath(), listener)) {
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            assertEquals(7, process.exitValue());
            assertTrue(listener.exited.await(5, TimeUnit.SECONDS));
            assertTrue(listener.output.toString().contains("fake-main-hello"));
            assertTrue(listener.output.toString().contains("fake-main-error"));
            assertEquals(GameExitType.UNKNOWN, listener.exit.type());
        }
    }

    @Test
    void classifiesCrashOutputFromGameProcess() throws Exception {
        RecordingListener listener = new RecordingListener();

        try (GameProcess process = new ProcessLauncher().launch(
                plan(javaExecutable(), CrashMain.class), realClasspath(), listener)) {
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            assertTrue(listener.exited.await(5, TimeUnit.SECONDS));
            assertEquals(GameExitType.GAME_CRASHED, listener.exit.type());
        }
    }

    @Test
    void preservesStdoutAndStderrOrder() throws Exception {
        RecordingListener listener = new RecordingListener();

        try (GameProcess process = new ProcessLauncher().launch(
                plan(javaExecutable(), InterleavedMain.class), realClasspath(), listener)) {
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            assertTrue(listener.exited.await(5, TimeUnit.SECONDS));
            assertEquals(List.of("out-1", "err-1", "out-2", "err-2"), listener.lines);
        }
    }

    @Test
    void analyzesSignalsOlderThanTwoHundredLines() throws Exception {
        RecordingListener listener = new RecordingListener();

        try (GameProcess process = new ProcessLauncher().launch(
                plan(javaExecutable(), CrashBeforeNoiseMain.class), realClasspath(), listener)) {
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            assertTrue(listener.exited.await(5, TimeUnit.SECONDS));
            assertEquals(GameExitType.GAME_CRASHED, listener.exit.type());
            assertTrue(listener.exit.crashAnalysis().contains("crash.rule.crashReport"));
        }
    }

    @Test
    void classifiesUserStopFromGameProcess() throws Exception {
        RecordingListener listener = new RecordingListener();

        try (GameProcess process = new ProcessLauncher().launch(
                plan(javaExecutable(), SleepMain.class), realClasspath(), listener)) {
            assertTrue(waitForOutput(listener, "Setting user:", 5, TimeUnit.SECONDS));
            process.stop();
            assertTrue(listener.exited.await(5, TimeUnit.SECONDS));
            assertEquals(GameExitType.USER_STOPPED, listener.exit.type());
            assertFalse(listener.exit.isFailure());
        }
    }

    @Test
    void fallsBackToArgumentFileForVeryLongClasspath() throws Exception {
        RecordingListener listener = new RecordingListener();
        List<Path> classpath = new ArrayList<>(realClasspath());
        for (int i = 0; i < 10_000; i++) {
            classpath.add(Path.of("/tmp/caml-long-classpath/library-" + i + ".jar"));
        }

        try (GameProcess process = new ProcessLauncher().launch(
                plan(javaExecutable()), List.copyOf(classpath), listener)) {
            assertTrue(process.waitFor(20, TimeUnit.SECONDS));
            assertEquals(7, process.exitValue());
            assertTrue(listener.exited.await(5, TimeUnit.SECONDS));
            assertTrue(listener.output.toString().contains("fake-main-hello"));
        }
    }

    @Test
    void prependsUserLocalBinWithoutDuplicatingPathEntry() {
        Path localBin = gameDirectory.resolve("local-bin");
        Map<String, String> environment = new HashMap<>();
        environment.put("PATH", "/usr/bin" + File.pathSeparator + "/bin");

        ProcessLauncher.prependPathEntry(environment, localBin);
        ProcessLauncher.prependPathEntry(environment, localBin);

        assertEquals(
                localBin.toAbsolutePath().normalize() + File.pathSeparator + "/usr/bin" + File.pathSeparator + "/bin",
                environment.get("PATH")
        );
    }

    @Test
    void stripsSeparateAndInlineClasspathOptions() {
        List<String> stripped = ProcessLauncher.withoutClasspathOptions(List.of(
                "-Xmx2G",
                "-cp", "a.jar:b.jar",
                "-classpath", "c.jar",
                "-cp=d.jar",
                "--class-path=e.jar",
                "-Dfoo=bar"
        ));

        assertEquals(List.of("-Xmx2G", "-Dfoo=bar"), stripped,
                "回退到 manifest jar 时必须移除所有形式的原 classpath");
    }

    @Test
    void keepsArgumentsThatOnlyLookLikeClasspathOptions() {
        List<String> stripped = ProcessLauncher.withoutClasspathOptions(List.of(
                "-cpfoo",
                "-classpathx",
                "-Djava.class.path=ignored"));

        assertEquals(List.of("-cpfoo", "-classpathx", "-Djava.class.path=ignored"), stripped);
    }

    private LaunchPlan plan(Path javaExecutable) {
        return plan(javaExecutable, FakeMain.class);
    }

    private LaunchPlan plan(Path javaExecutable, Class<?> mainClass) {
        VersionInfo manifest = new VersionInfo(
                "1.20.1", "release", null, mainClass.getName(), "5", null, null, null,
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
                new JavaRuntime(
                        javaExecutable,
                        Runtime.version().toString(),
                        Runtime.version().feature(),
                        "test",
                        System.getProperty("os.arch").contains("64") ? "x86_64" : "x86",
                        64,
                        true
                ),
                LaunchOptions.defaults(),
                gameDirectory,
                gameDirectory.resolve("assets"),
                gameDirectory.resolve("versions/1.20.1/natives")
        );
    }

    private static Path javaExecutable() {
        String javaName = System.getProperty("os.name").toLowerCase().contains("win")
                ? "java.exe"
                : "java";
        return Path.of(System.getProperty("java.home")).resolve("bin").resolve(javaName);
    }

    private static List<Path> realClasspath() {
        return Arrays.stream(System.getProperty("java.class.path").split(File.pathSeparator))
                .map(Path::of)
                .toList();
    }

    private static boolean waitForOutput(RecordingListener listener, String text,
                                         long timeout, TimeUnit unit) throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (System.nanoTime() < deadline) {
            if (listener.output.toString().contains(text)) {
                return true;
            }
            Thread.sleep(20);
        }
        return false;
    }

    private static final class RecordingListener implements ProcessListener {
        private final StringBuffer output = new StringBuffer();
        private final List<String> lines = new CopyOnWriteArrayList<>();
        private final CountDownLatch exited = new CountDownLatch(1);
        private volatile GameExit exit;

        @Override
        public void onLog(String line, boolean error) {
            output.append(line).append('\n');
            lines.add(line);
        }

        @Override
        public void onExit(GameExit exit) {
            this.exit = exit;
            exited.countDown();
        }
    }

    public static final class FakeMain {
        private FakeMain() {
        }

        public static void main(String[] args) {
            System.out.println("fake-main-hello");
            System.err.println("fake-main-error");
            System.exit(7);
        }
    }

    public static final class CrashMain {
        private CrashMain() {
        }

        public static void main(String[] args) {
            System.out.println("Crash report saved to: crash-reports/crash.txt");
            System.exit(1);
        }
    }

    public static final class CrashBeforeNoiseMain {
        private CrashBeforeNoiseMain() {
        }

        public static void main(String[] args) {
            System.out.println("Crash report saved to: crash-reports/crash.txt");
            for (int index = 0; index < 300; index++) {
                System.out.println("noise-" + index);
            }
            System.exit(1);
        }
    }

    public static final class InterleavedMain {
        private InterleavedMain() {
        }

        public static void main(String[] args) {
            System.out.println("out-1");
            System.out.flush();
            System.err.println("err-1");
            System.err.flush();
            System.out.println("out-2");
            System.out.flush();
            System.err.println("err-2");
            System.err.flush();
        }
    }

    public static final class SleepMain {
        private SleepMain() {
        }

        public static void main(String[] args) throws InterruptedException {
            System.out.println("Setting user: Steve");
            Thread.sleep(60_000);
        }
    }
}
