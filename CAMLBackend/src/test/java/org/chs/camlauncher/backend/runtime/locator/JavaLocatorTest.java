package org.chs.camlauncher.backend.runtime.locator;

import org.chs.camlauncher.backend.runtime.model.JavaCandidate;
import org.chs.camlauncher.backend.runtime.model.JavaRuntime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class JavaLocatorTest {
    @TempDir
    Path tempDirectory;

    /** Windows 的可执行文件带 .exe，JavaLocator 也只在对应平台匹配该文件名。 */
    private static String javaExecutableName() {
        return System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java";
    }

    private Path fakeJava(Path home, int majorVersion) throws Exception {
        Path bin = home.resolve("bin");
        Files.createDirectories(bin);
        Path executable = bin.resolve(javaExecutableName());
        Files.writeString(executable, "not a real java binary");
        Files.writeString(bin.resolve(
                javaExecutableName().equals("java.exe") ? "javac.exe" : "javac"),
                "not a real javac");
        Files.writeString(home.resolve("release"), """
                IMPLEMENTOR="Test Vendor"
                JAVA_VERSION="%d.0.1"
                OS_ARCH="x86_64"
                OS_NAME="Linux"
                IMAGE_TYPE="JDK"
                """.formatted(majorVersion));
        return executable;
    }

    @Test
    void inspectsCurrentJavaRuntime() {
        Path home = Path.of(System.getProperty("java.home"));
        Path executable = home.resolve("bin").resolve(javaExecutableName());
        assertTrue(Files.isRegularFile(executable));

        JavaRuntime runtime = new JavaLocator().inspect(executable).orElseThrow();

        assertEquals(Runtime.version().feature(), runtime.majorVersion());
        assertTrue(runtime.bits() == 32 || runtime.bits() == 64);
    }

    @Test
    void mergesManualAndScannedJavaWithoutDuplicates() {
        Path home = Path.of(System.getProperty("java.home"));
        Path executable = home.resolve("bin").resolve(javaExecutableName());

        List<JavaCandidate> candidates = new JavaLocator().discoverCandidates(
                List.of(executable, executable), executable);
        List<JavaCandidate> manualCandidates = candidates.stream()
                .filter(JavaCandidate::manual)
                .toList();

        assertEquals(1, manualCandidates.size());
        assertTrue(manualCandidates.get(0).available());
    }

    @Test
    void disabledJavaIsMarkedInSettingsButExcludedFromAutomaticDiscovery() {
        Path home = Path.of(System.getProperty("java.home"));
        Path executable = home.resolve("bin").resolve(javaExecutableName()).toAbsolutePath().normalize();
        JavaLocator locator = new JavaLocator();
        Path realExecutable = locator.inspect(executable).orElseThrow().executable();

        JavaCandidate disabled = locator.discoverCandidates(
                        List.of(realExecutable), List.of(realExecutable), realExecutable)
                .stream()
                .filter(JavaCandidate::manual)
                .findFirst()
                .orElseThrow();
        assertTrue(disabled.disabled());

        locator.setManualPaths(List.of(realExecutable));
        assertTrue(locator.discover().stream()
                .anyMatch(item -> item.executable().toAbsolutePath().normalize()
                        .equals(realExecutable)));

        locator.setDisabledPaths(List.of(realExecutable));
        assertFalse(locator.discover().stream()
                .anyMatch(item -> item.executable().toAbsolutePath().normalize().equals(realExecutable)));
    }

    @Test
    void scansNestedManagedJavaRepository() throws Exception {
        Path repository = tempDirectory.resolve("java");
        Path executable = repository.resolve("linux-x86_64/zulu-8-jdk/bin").resolve(javaExecutableName());
        Files.createDirectories(executable.getParent());
        Files.createFile(executable);

        List<Path> executables = JavaLocator.managedJavaExecutables(repository);

        assertEquals(List.of(executable), executables);
    }

    @Test
    void managedJavaExecutablesExcludeStagingDirectory() throws Exception {
        Path repository = tempDirectory.resolve("java");
        Path executable = repository.resolve("linux-x86_64/ok-jdk/bin").resolve(javaExecutableName());
        Path staged = repository.resolve("linux-x86_64/.tmp/staging-jdk/bin")
                .resolve(javaExecutableName());
        Files.createDirectories(executable.getParent());
        Files.createDirectories(staged.getParent());
        Files.createFile(executable);
        Files.createFile(staged);

        assertEquals(List.of(executable), JavaLocator.managedJavaExecutables(repository));
    }

    @Test
    void twoArgumentCandidateDiscoveryUsesConfiguredDisabledPaths() throws Exception {
        Path executable = fakeJava(tempDirectory.resolve("disabled-jdk"), 17);
        JavaLocator locator = new JavaLocator(
                tempDirectory.resolve("managed"), Path.of(System.getProperty("java.home")), 0);
        locator.setDisabledPaths(List.of(executable));

        JavaCandidate candidate = locator.discoverCandidates(
                        List.of(executable), executable)
                .stream()
                .filter(item -> item.executable().equals(executable.toAbsolutePath().normalize()))
                .findFirst()
                .orElseThrow();

        assertTrue(candidate.disabled());
    }

    @Test
    void managedCandidateDiscoveryIncludesUnavailableExecutables() throws Exception {
        Path repository = tempDirectory.resolve("managed-unavailable");
        Path executable = repository.resolve("linux-x86_64/broken/bin")
                .resolve(javaExecutableName());
        Files.createDirectories(executable.getParent());
        Files.writeString(executable, "not a real java binary");
        JavaLocator locator = new JavaLocator(
                repository, Path.of(System.getProperty("java.home")), 0);

        JavaCandidate candidate = locator.discoverManagedCandidates(repository)
                .stream()
                .filter(item -> item.executable().equals(executable.toAbsolutePath().normalize()))
                .findFirst()
                .orElseThrow();

        assertFalse(candidate.available());
    }

    @Test
    void manuallyAddedJavaJoinsAutomaticDiscovery() throws Exception {
        Path executable = fakeJava(tempDirectory.resolve("manual-jdk"), 21);
        JavaLocator locator = new JavaLocator(
                tempDirectory.resolve("managed"), Path.of(System.getProperty("java.home")), 0);

        locator.setManualPaths(List.of(executable));

        assertTrue(locator.discover().stream()
                .anyMatch(runtime -> runtime.executable().equals(executable.toAbsolutePath())));
    }

    @Test
    void customManagedRepositoryJoinsAutomaticDiscovery() throws Exception {
        Path repository = tempDirectory.resolve("custom-data/java");
        Path executable = fakeJava(repository.resolve("linux-x86_64/test-jdk"), 17);
        JavaLocator locator = new JavaLocator(
                repository, Path.of(System.getProperty("java.home")), 0);

        assertTrue(locator.discover().stream()
                .anyMatch(runtime -> runtime.executable().equals(executable.toAbsolutePath())));
    }

    @Test
    void launcherJavaHomeIsNotAnAutomaticGameJavaCandidate() throws Exception {
        Path launcherHome = tempDirectory.resolve("launcher-runtime");
        Path executable = fakeJava(launcherHome, 25);
        JavaLocator locator = new JavaLocator(
                tempDirectory.resolve("managed"), launcherHome, 0);

        assertFalse(locator.discover().stream()
                .anyMatch(runtime -> runtime.executable().equals(executable.toAbsolutePath())));
        assertTrue(locator.discoverForTools().stream()
                .anyMatch(runtime -> runtime.executable().equals(executable.toAbsolutePath())));
    }

    /**
     * 进程探测不可用时（无法执行、超时、被安全软件拦截）必须能从 JDK 的 release 文件读出信息。
     *
     * <p>CI 上曾经因为只能靠子进程探测而整体扫不到 Java，导致启动、加载器安装、候选列表
     * 相关用例连锁失败；这里用“不是可执行文件”的占位文件固定该兜底行为。
     */
    @Test
    void readsVersionFromReleaseFileWhenProbeCannotRun() throws Exception {
        Path home = tempDirectory.resolve("fake-jdk");
        Path bin = home.resolve("bin");
        Files.createDirectories(bin);
        Path executable = bin.resolve(javaExecutableName());
        Files.writeString(executable, "not a real java binary");
        Files.writeString(bin.resolve(
                javaExecutableName().equals("java.exe") ? "javac.exe" : "javac"), "not a real javac");
        Files.writeString(home.resolve("release"), """
                IMPLEMENTOR="Test Vendor"
                JAVA_VERSION="17.0.9"
                JAVA_VERSION_DATE="2024-01-16"
                OS_ARCH="x86_64"
                OS_NAME="Windows"
                IMAGE_TYPE="JDK"
                """);

        JavaRuntime runtime = new JavaLocator().inspect(executable).orElseThrow();

        assertEquals(17, runtime.majorVersion());
        assertEquals("17.0.9", runtime.version());
        assertEquals("x86_64", runtime.architecture());
        assertEquals(64, runtime.bits());
        assertEquals("Test Vendor", runtime.vendor());
        assertTrue(runtime.jdk());
    }

    @Test
    void ignoresDirectoryWithoutReleaseFile() throws Exception {
        Path bin = tempDirectory.resolve("bare/bin");
        Files.createDirectories(bin);
        Path executable = bin.resolve(javaExecutableName());
        Files.writeString(executable, "not a real java binary");

        assertTrue(new JavaLocator().inspect(executable).isEmpty());
    }

    @Test
    void cachesScanResultsAndInvalidateForcesRescan() {
        JavaLocator locator = new JavaLocator(60_000);

        locator.discover();
        locator.discover();
        assertEquals(1, locator.scanCount(), "TTL 内重复 discover 应复用缓存");

        locator.invalidate();
        locator.discover();
        assertEquals(2, locator.scanCount(), "invalidate 之后必须重新扫描");
    }

    @Test
    void zeroTtlDisablesCaching() {
        JavaLocator locator = new JavaLocator(0);

        locator.discover();
        locator.discover();
        assertEquals(2, locator.scanCount(), "TTL 为 0 时每次都必须重新扫描");
    }

    @Test
    void rejectsNegativeCacheTtl() {
        assertThrows(IllegalArgumentException.class, () -> new JavaLocator(-1));
    }
}
