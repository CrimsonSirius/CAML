package org.chs.camlauncher.backend.runtime.locator;

import org.chs.camlauncher.backend.runtime.model.JavaCandidate;
import org.chs.camlauncher.backend.runtime.model.JavaRequirement;
import org.chs.camlauncher.backend.runtime.model.JavaRuntime;
import org.chs.camlauncher.backend.runtime.model.JavaRuntimeParser;
import org.chs.camlauncher.backend.runtime.advisor.JavaRuntimeSelector;
import org.chs.camlauncher.backend.system.PlatformInfo;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

public final class JavaLocator {
    /**
     * 探测超时。CI 上冷启动 JVM 可能远慢于本机（Windows runner 常见数秒），
     * 因此这里给足余量；真正的兜底见 {@link #fromReleaseFile(Path)}。
     */
    private static final long INSPECT_TIMEOUT_SECONDS = 20;
    private static final String JAVA_EXECUTABLE = isWindows() ? "java.exe" : "java";
    private static final String JAVAC_EXECUTABLE = isWindows() ? "javac.exe" : "javac";
    /**
     * 扫描结果缓存时长。
     *
     * <p>一次“点击启动”会连续调用若干次 {@code findSuitable} / {@code findClosest}，
     * 而每次 {@code discover()} 都要为 {@code PATH}、{@code .jdks}、{@code .caml/java}
     * 里的每个 {@code java} 起一个子进程。没有缓存时，Java 较多的机器会出现数秒到十几秒
     * 的启动延迟。默认缓存 60 秒，用户手动“重新扫描”或安装完 Java 时通过
     * {@link #invalidate()} 立即失效。</p>
     */
    private static final long DEFAULT_CACHE_TTL_MILLIS = 60_000;

    private final Path managedRepositoryRoot;
    private final Path launcherJavaHome;
    private final long cacheTtlMillis;
    private volatile CachedDiscovery cache;
    private volatile Set<String> disabledExecutables = Set.of();
    private volatile Set<Path> disabledPaths = Set.of();
    private volatile Set<Path> manualExecutables = Set.of();
    /**
     * 实际执行扫描的次数；仅用于测试断言缓存是否生效。
     */
    private int scans;

    public JavaLocator() {
        this(defaultManagedRepositoryRoot(), defaultLauncherJavaHome(), DEFAULT_CACHE_TTL_MILLIS);
    }

    public JavaLocator(Path managedRepositoryRoot) {
        this(managedRepositoryRoot, defaultLauncherJavaHome(), DEFAULT_CACHE_TTL_MILLIS);
    }

    JavaLocator(long cacheTtlMillis) {
        this(defaultManagedRepositoryRoot(), defaultLauncherJavaHome(), cacheTtlMillis);
    }

    JavaLocator(Path managedRepositoryRoot, Path launcherJavaHome, long cacheTtlMillis) {
        if (cacheTtlMillis < 0) {
            throw new IllegalArgumentException("cacheTtlMillis must not be negative");
        }
        this.managedRepositoryRoot = Objects.requireNonNull(
                managedRepositoryRoot, "managedRepositoryRoot").toAbsolutePath().normalize();
        this.launcherJavaHome = launcherJavaHome == null
                ? null
                : launcherJavaHome.toAbsolutePath().normalize();
        this.cacheTtlMillis = cacheTtlMillis;
    }

    private static Path defaultManagedRepositoryRoot() {
        return Path.of(System.getProperty("user.home"), ".caml", "java");
    }

    private static Path defaultLauncherJavaHome() {
        String home = System.getProperty("java.home");
        return home == null || home.isBlank() ? null : Path.of(home);
    }

    /**
     * 取第 n 层父目录；不足 n 层时返回 null。
     */
    private static Path parentOf(Path path, int levels) {
        Path current = path.toAbsolutePath().normalize();
        for (int i = 0; i < levels; i++) {
            current = current.getParent();
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    private List<Path> candidates() {
        List<Path> candidates = new ArrayList<>();
        if (launcherJavaHome != null) {
            addJavaHome(candidates, launcherJavaHome.toString());
        }
        addJavaHome(candidates, System.getProperty("java.home"));
        addJavaHome(candidates, System.getenv("JAVA_HOME"));
        addPathCandidates(candidates);

        for (Path root : commonRoots()) {
            addChildren(candidates, root);
        }
        candidates.addAll(managedJavaExecutables(managedRepositoryRoot));
        candidates.addAll(manualExecutables);
        return candidates;
    }

    private void addJavaHome(List<Path> candidates, String home) {
        if (home == null || home.isBlank()) {
            return;
        }
        addAutomaticCandidate(candidates, Path.of(home, "bin", JAVA_EXECUTABLE));
    }

    private void addPathCandidates(List<Path> candidates) {
        String path = System.getenv("PATH");
        if (path == null || path.isBlank()) {
            return;
        }
        for (String entry : path.split(File.pathSeparator)) {
            if (!entry.isBlank()) {
                addAutomaticCandidate(candidates, Path.of(entry, JAVA_EXECUTABLE));
            }
        }
    }

    private void addChildren(List<Path> candidates, Path root) {
        if (!Files.isDirectory(root)) {
            return;
        }
        try (Stream<Path> children = Files.list(root)) {
            children.forEach(child -> addAutomaticCandidate(
                    candidates, child.resolve("bin").resolve(JAVA_EXECUTABLE)));
        } catch (IOException ignored) {
        }
    }

    private void addAutomaticCandidate(List<Path> candidates, Path executable) {
        candidates.add(executable);
    }

    private boolean isLauncherJava(Path executable) {
        return launcherJavaHome != null && canonicalKey(executable).equals(
                canonicalKey(launcherJavaHome.resolve("bin").resolve(JAVA_EXECUTABLE)));
    }

    static List<Path> managedJavaExecutables(Path repositoryRoot) {
        if (!Files.isDirectory(repositoryRoot)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.walk(repositoryRoot, 6)) {
            return paths
                    .filter(Files::isRegularFile)
                    .filter(path -> !ManagedJavaLayout.isStagingPath(repositoryRoot, path))
                    .filter(path -> path.getFileName().toString().equals(JAVA_EXECUTABLE))
                    .filter(path -> path.getParent() != null
                            && path.getParent().getFileName().toString().equals("bin"))
                    .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private static List<Path> commonRoots() {
        String userHome = System.getProperty("user.home");
        List<Path> roots = new ArrayList<>(List.of(
                Path.of(userHome, ".jdks"),
                Path.of(userHome, ".gradle", "jdks"),
                Path.of(userHome, ".sdkman", "candidates", "java")
        ));

        if (isWindows()) {
            String programFiles = System.getenv("ProgramFiles");
            String localAppData = System.getenv("LOCALAPPDATA");
            if (programFiles != null) {
                roots.add(Path.of(programFiles, "Java"));
                roots.add(Path.of(programFiles, "Eclipse Adoptium"));
                roots.add(Path.of(programFiles, "Zulu"));
                roots.add(Path.of(programFiles, "Microsoft"));
            }
            if (localAppData != null) {
                roots.add(Path.of(localAppData, "Programs"));
            }
        } else {
            roots.add(Path.of("/usr/lib/jvm"));
            roots.add(Path.of("/usr/java"));
            roots.add(Path.of("/opt"));
        }
        return roots;
    }

    private static boolean isWindows() {
        return PlatformInfo.current().isWindows();
    }

    private static String canonicalKey(Path path) {
        try {
            return path.toRealPath().toString();
        } catch (IOException e) {
            return path.toAbsolutePath().normalize().toString();
        }
    }

    /**
     * 丢弃已缓存的扫描结果；设置页“重新扫描”和安装/添加 Java 后调用。
     */
    public void invalidate() {
        cache = null;
    }

    /**
     * 禁用路径不参与自动选择，但仍由设置页单独展示。
     */
    public void setDisabledPaths(Collection<Path> paths) {
        Set<String> keys = new LinkedHashSet<>();
        Set<Path> normalizedPaths = new LinkedHashSet<>();
        if (paths != null) {
            for (Path path : paths) {
                if (path != null) {
                    keys.add(canonicalKey(path));
                    normalizedPaths.add(path.toAbsolutePath().normalize());
                }
            }
        }
        disabledExecutables = Set.copyOf(keys);
        disabledPaths = Set.copyOf(normalizedPaths);
        invalidate();
    }

    /**
     * 用户手动添加的 Java 同时参与自动选择；禁用状态仍然优先。
     */
    public void setManualPaths(Collection<Path> paths) {
        Set<Path> executables = new LinkedHashSet<>();
        if (paths != null) {
            for (Path path : paths) {
                if (path != null) {
                    executables.add(path.toAbsolutePath().normalize());
                }
            }
        }
        manualExecutables = Set.copyOf(executables);
        invalidate();
    }

    /**
     * 实际执行的扫描次数（测试用，用于断言缓存命中）。
     */
    synchronized int scanCount() {
        return scans;
    }

    public List<JavaRuntime> discover() {
        List<JavaRuntime> cached = freshCache();
        if (cached != null) {
            return cached;
        }
        // 扫描会起子进程；同一时刻只允许一个线程扫描，其余线程复用其结果。
        synchronized (this) {
            cached = freshCache();
            if (cached != null) {
                return cached;
            }
            List<JavaRuntime> scanned = scan();
            cache = new CachedDiscovery(scanned, System.nanoTime());
            return scanned;
        }
    }

    private List<JavaRuntime> freshCache() {
        CachedDiscovery current = cache;
        if (current == null) {
            return null;
        }
        if (System.nanoTime() - current.scannedAtNanos() >= TimeUnit.MILLISECONDS.toNanos(cacheTtlMillis)) {
            return null;
        }
        return current.runtimes();
    }

    private List<JavaRuntime> scan() {
        return scanAll().stream()
                .filter(runtime -> !isLauncherJava(runtime.executable())
                        || isManualJava(runtime.executable()))
                .filter(runtime -> !disabledExecutables.contains(
                        canonicalKey(runtime.executable())))
                .toList();
    }

    /**
     * 工具型子进程（installer）可使用启动器 JDK；游戏自动选择仍排除它。
     */
    public List<JavaRuntime> discoverForTools() {
        return scanAll().stream()
                .filter(runtime -> !disabledExecutables.contains(
                        canonicalKey(runtime.executable())))
                .toList();
    }

    private boolean isManualJava(Path executable) {
        String key = canonicalKey(executable);
        return manualExecutables.stream()
                .anyMatch(path -> canonicalKey(path).equals(key));
    }

    private List<JavaRuntime> scanAll() {
        scans++;
        Map<String, JavaRuntime> runtimes = new LinkedHashMap<>();
        for (Path candidate : candidates()) {
            inspect(candidate).ifPresent(runtime -> runtimes.putIfAbsent(
                    runtime.executable().toString(),
                    runtime
            ));
        }

        List<JavaRuntime> result = new ArrayList<>(runtimes.values());
        result.sort(Comparator
                .comparingInt(JavaRuntime::majorVersion).reversed()
                .thenComparing(runtime -> runtime.executable().toString()));
        return List.copyOf(result);
    }

    /**
     * 扫描 Java，并合并持久化的手动 Java；同一真实路径只保留一项。
     *
     * @param manualPaths  用户手动添加的 Java
     * @param selectedPath 当前选中的 Java，即使已经不可用也保留在结果中
     */
    public List<JavaCandidate> discoverCandidates(List<Path> manualPaths, Path selectedPath) {
        return discoverCandidates(manualPaths, disabledPaths, selectedPath);
    }

    public List<JavaCandidate> discoverCandidates(List<Path> manualPaths,
                                                  Collection<Path> disabledPaths,
                                                  Path selectedPath) {
        Map<String, JavaCandidate> candidates = new LinkedHashMap<>();
        Set<String> manualKeys = new LinkedHashSet<>();
        for (Path path : manualPaths) {
            if (path != null) {
                manualKeys.add(canonicalKey(path));
            }
        }
        Set<String> disabledKeys = canonicalKeys(disabledPaths);

        for (JavaRuntime runtime : scanAll()) {
            String key = canonicalKey(runtime.executable());
            if (isLauncherJava(runtime.executable()) && !manualKeys.contains(key)) {
                continue;
            }
            candidates.put(key, JavaCandidate.from(
                    runtime, manualKeys.contains(key), disabledKeys.contains(key)));
        }

        for (Path executable : managedJavaExecutables(managedRepositoryRoot)) {
            String key = canonicalKey(executable);
            if (candidates.containsKey(key) || isLauncherJava(executable)) {
                continue;
            }
            candidates.put(key, JavaCandidate.unavailable(
                    executable.toAbsolutePath().normalize(), false, disabledKeys.contains(key)));
        }

        for (Path path : manualPaths) {
            if (path == null) {
                continue;
            }
            String key = canonicalKey(path);
            JavaCandidate existing = candidates.get(key);
            if (existing != null) {
                candidates.put(key, existing.withManual(true));
                continue;
            }
            inspect(path).ifPresentOrElse(
                    runtime -> candidates.put(key, JavaCandidate.from(
                            runtime, true, disabledKeys.contains(key))),
                    () -> candidates.put(key, JavaCandidate.unavailable(
                            path.toAbsolutePath().normalize(), true, disabledKeys.contains(key)))
            );
        }

        if (selectedPath != null) {
            String selectedKey = canonicalKey(selectedPath);
            if (!candidates.containsKey(selectedKey)) {
                inspect(selectedPath).ifPresentOrElse(
                        runtime -> candidates.put(selectedKey, JavaCandidate.from(
                                runtime, false, disabledKeys.contains(selectedKey))),
                        () -> candidates.put(selectedKey, JavaCandidate.unavailable(
                                selectedPath.toAbsolutePath().normalize(), false,
                                disabledKeys.contains(selectedKey)))
                );
            }
        }

        return sortCandidates(candidates.values());
    }

    /**
     * 读取托管 Java 仓库中的候选，包含无法探测的运行时候选。
     */
    public List<JavaCandidate> discoverManagedCandidates(Path repositoryRoot) {
        return discoverManagedCandidates(repositoryRoot, disabledPaths);
    }

    public List<JavaCandidate> discoverManagedCandidates(
            Path repositoryRoot,
            Collection<Path> disabledPaths
    ) {
        Set<String> disabledKeys = canonicalKeys(disabledPaths);
        Map<String, JavaCandidate> candidates = new LinkedHashMap<>();
        for (Path executable : managedJavaExecutables(repositoryRoot)) {
            String key = canonicalKey(executable);
            Path normalized = executable.toAbsolutePath().normalize();
            inspect(normalized).ifPresentOrElse(
                    runtime -> candidates.putIfAbsent(key, JavaCandidate.from(
                            runtime, false, disabledKeys.contains(key))),
                    () -> candidates.putIfAbsent(key, JavaCandidate.unavailable(
                            normalized, false, disabledKeys.contains(key)))
            );
        }
        return sortCandidates(candidates.values());
    }

    private static Set<String> canonicalKeys(Collection<Path> paths) {
        Set<String> keys = new LinkedHashSet<>();
        if (paths != null) {
            for (Path path : paths) {
                if (path != null) {
                    keys.add(canonicalKey(path));
                }
            }
        }
        return keys;
    }

    private static List<JavaCandidate> sortCandidates(Collection<JavaCandidate> candidates) {
        List<JavaCandidate> result = new ArrayList<>(candidates);
        result.sort(Comparator
                .comparing(JavaCandidate::available).reversed()
                .thenComparing(Comparator.comparingInt(JavaCandidate::majorVersion).reversed())
                .thenComparing(candidate -> candidate.executable().toString()));
        return List.copyOf(result);
    }

    public Optional<JavaRuntime> findSuitable(JavaRequirement requirement) {
        return JavaRuntimeSelector.selectSuitable(discover(), requirement);
    }

    /**
     * 找到架构/位数匹配且主版本最接近的 Java，允许版本不满足要求。
     */
    public Optional<JavaRuntime> findClosest(JavaRequirement requirement) {
        return JavaRuntimeSelector.selectClosest(discover(), requirement);
    }

    /**
     * 读取一个 Java 可执行文件的信息。
     *
     * <p>先尝试执行 `java -XshowSettings:properties -version`；失败（超时、退出码非 0、
     * 输出无法解析、或被安全软件拦截）时回退到读取同目录上层的 `release` 文件。
     *
     * <p>回退是必要的：进程探测在受限环境里可能整体不可用，而 `release` 是 JDK 自带的
     * 纯文本元数据，读取不受子进程、编码和超时影响。
     */
    public Optional<JavaRuntime> inspect(Path executable) {
        if (executable == null || !Files.isRegularFile(executable)) {
            return Optional.empty();
        }
        Optional<JavaRuntime> probed = probe(executable);
        return probed.isPresent() ? probed : fromReleaseFile(executable);
    }

    private Optional<JavaRuntime> probe(Path executable) {
        Process process;
        try {
            process = new ProcessBuilder(
                    executable.toString(),
                    "-XshowSettings:properties",
                    "-version"
            ).redirectErrorStream(true).start();
        } catch (IOException e) {
            return Optional.empty();
        }

        // 必须先把输出读干净再等退出：子进程写满管道缓冲区后会阻塞在 write 上，
        // 若先 waitFor 再 readAllBytes，只能等到超时（classpath 越长越容易触发）。
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (InputStream input = process.getInputStream()) {
                input.transferTo(buffer);
            } catch (IOException ignored) {
                // 进程被 destroy 时读取会中断，按“没有输出”处理。
            }
        }, "caml-java-inspect");
        reader.setDaemon(true);
        reader.start();

        try {
            if (!process.waitFor(INSPECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return Optional.empty();
            }
            // 读线程可能因为进程被安全软件挂住等原因仍未退出；此时 buffer 还在被并发写入，
            // ByteArrayOutputStream 并非线程安全，读它会拿到半截内容甚至破坏内部计数。
            // 宁可按“没有输出”处理，交给 release 文件兜底。
            reader.join(TimeUnit.SECONDS.toMillis(INSPECT_TIMEOUT_SECONDS));
            if (reader.isAlive()) {
                return Optional.empty();
            }
            if (process.exitValue() != 0) {
                return Optional.empty();
            }

            Map<String, String> properties = JavaRuntimeParser.parseProperties(
                    buffer.toString(StandardCharsets.UTF_8));
            String version = properties.get("java.version");
            String architecture = JavaRuntimeParser.normalizeArchitecture(
                    properties.getOrDefault("os.arch", ""));
            int majorVersion = JavaRuntimeParser.parseMajorVersion(version);
            if (version == null || majorVersion <= 0 || architecture.isBlank()) {
                return Optional.empty();
            }

            Path home = properties.containsKey("java.home")
                    ? Path.of(properties.get("java.home"))
                    : parentOf(executable, 2);
            int bits = JavaRuntimeParser.parseBits(properties.get("sun.arch.data.model"), architecture);
            boolean jdk = Files.isRegularFile(home.resolve("bin").resolve(JAVAC_EXECUTABLE));

            return Optional.of(new JavaRuntime(
                    executable.toAbsolutePath().normalize(),
                    version,
                    majorVersion,
                    properties.getOrDefault("java.vendor", "unknown"),
                    architecture,
                    bits,
                    jdk
            ));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } finally {
            process.destroy();
        }
    }

    /**
     * 从 <code>&lt;jdk&gt;/release</code> 读取版本信息，作为进程探测的兜底。
     *
     * <p>`release` 是 JDK 安装目录下的固定文件，含 `JAVA_VERSION`、`OS_ARCH`、`IMPLEMENTOR`。
     * 缺少该文件（例如只拷贝了 `bin`）或版本无法解析时返回空，保持原有语义。
     */
    private Optional<JavaRuntime> fromReleaseFile(Path executable) {
        Path home = parentOf(executable, 2);
        if (home == null) {
            return Optional.empty();
        }
        Path release = home.resolve("release");
        if (!Files.isRegularFile(release)) {
            return Optional.empty();
        }

        Map<String, String> values = new LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(release, StandardCharsets.UTF_8)) {
                int separator = line.indexOf('=');
                if (separator <= 0) {
                    continue;
                }
                String key = line.substring(0, separator).trim();
                String value = line.substring(separator + 1).trim();
                if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                    value = value.substring(1, value.length() - 1);
                }
                values.put(key, value);
            }
        } catch (IOException e) {
            return Optional.empty();
        }

        String version = values.get("JAVA_VERSION");
        int majorVersion = JavaRuntimeParser.parseMajorVersion(version);
        String architecture = JavaRuntimeParser.normalizeArchitecture(values.getOrDefault("OS_ARCH", ""));
        if (version == null || majorVersion <= 0 || architecture.isBlank()) {
            return Optional.empty();
        }

        String vendor = values.getOrDefault("IMPLEMENTOR", "unknown");
        if (vendor.isBlank()) {
            vendor = values.getOrDefault("IMPLEMENTOR_VERSION", "unknown");
        }
        return Optional.of(new JavaRuntime(
                executable.toAbsolutePath().normalize(),
                version,
                majorVersion,
                vendor,
                architecture,
                JavaRuntimeParser.parseBits(null, architecture),
                Files.isRegularFile(home.resolve("bin").resolve(JAVAC_EXECUTABLE))
        ));
    }

    public Path launchExecutable(JavaRuntime runtime) {
        Path executable = runtime.executable();
        if (isWindows() && executable.getFileName().toString().equalsIgnoreCase("java.exe")) {
            Path javaw = executable.resolveSibling("javaw.exe");
            if (Files.isRegularFile(javaw)) {
                return javaw;
            }
        }
        return executable;
    }

    private record CachedDiscovery(List<JavaRuntime> runtimes, long scannedAtNanos) {
    }
}
