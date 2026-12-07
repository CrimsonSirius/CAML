package org.chs.camlauncher.backend.smoke;import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;


import org.chs.camlauncher.backend.api.BackendDownloads;
import org.chs.camlauncher.backend.api.BackendJava;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.launch.GameLaunch;
import org.chs.camlauncher.backend.launch.LaunchOptions;
import org.chs.camlauncher.backend.launch.process.GameProcess;
import org.chs.camlauncher.backend.launch.process.ProcessListener;
import org.chs.camlauncher.backend.loader.fabric.FabricLoaderVersion;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersion;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltLoaderVersion;
import org.chs.camlauncher.backend.runtime.model.JavaCandidate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 真实 Minecraft 客户端冒烟入口。
 *
 * <p>只使用离线用户名，安装固定版本矩阵中的真实客户端和加载器，在 Xvfb/软件渲染环境中启动，
 * 等待加载器与主菜单日志后主动停止。该入口由手动 Gradle 任务和 workflow_dispatch 调用。</p>
 */
public final class RealClientSmokeMain {
    private static final Pattern FORGE_VERSION = Pattern.compile("(\\d+(?:\\.\\d+)+)$");
    private static final int LOG_LIMIT = 500_000;
    private static final int DEFAULT_DOWNLOAD_CONCURRENCY = 4;

    private RealClientSmokeMain() {
    }

    public static void main(String[] args) {
        if (!"true".equalsIgnoreCase(env("CAML_REAL_CLIENT_SMOKE", "false"))) {
            System.err.println("必须设置 CAML_REAL_CLIENT_SMOKE=true 才能启动真实客户端");
            System.exit(2);
        }
        try {
            run();
        } catch (Throwable error) {
            error.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static void run() throws Exception {
        Path root = pathEnv("CAML_REAL_CLIENT_ROOT", Path.of("build", "real-client-smoke"));
        Path dataDirectory = root.resolve("data");
        Path gameDirectory = root.resolve("game");
        Path logDirectory = root.resolve("logs");
        Files.createDirectories(dataDirectory);
        Files.createDirectories(gameDirectory);
        Files.createDirectories(logDirectory);

        String username = env("CAML_REAL_CLIENT_USERNAME", "CAMLSmoke");
        int timeoutSeconds = intEnv("CAML_REAL_CLIENT_TIMEOUT_SECONDS", 300);
        List<String> loaders = parseLoaders(env("CAML_REAL_CLIENT_LOADERS",
                "fabric,forge,neoforge,quilt,optifine"));

        System.out.println("真实客户端冒烟目录: " + root.toAbsolutePath());
        System.out.println("离线用户名: " + username);
        System.out.println("加载器: " + String.join(", ", loaders));

        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(dataDirectory, gameDirectory))) {
            backend.start();
            backend.downloads().setInstallerApproval(
                    installer -> CompletableFuture.completedFuture(true));
            configureDownloadSource(backend.downloads());
            int downloadConcurrency = intEnv("CAML_REAL_CLIENT_DOWNLOAD_CONCURRENCY",
                    DEFAULT_DOWNLOAD_CONCURRENCY);
            backend.downloads().setDownloadConcurrency(downloadConcurrency);
            System.out.println("下载并发: " + downloadConcurrency);
            registerJava(backend.java(), 17);
            registerJava(backend.java(), 21);

            int failures = 0;
            for (String loader : loaders) {
                SmokeCase testCase = smokeCase(loader);
                try {
                    runCase(backend, testCase, gameDirectory, logDirectory, username, timeoutSeconds);
                } catch (Throwable error) {
                    failures++;
                    System.err.printf("[FAIL] %s: %s%n", testCase.loader(), error.getMessage());
                    error.printStackTrace(System.err);
                }
            }
            if (failures > 0) {
                throw new IllegalStateException("真实客户端冒烟失败 " + failures + " / "
                        + loaders.size() + " 个加载器");
            }
            System.out.println("全部真实客户端冒烟通过");
        }
    }

    private static void runCase(CAMLBackend backend, SmokeCase testCase, Path gameDirectory,
                                Path logDirectory, String username, int timeoutSeconds)
            throws Exception {
        String instanceId = "smoke-" + testCase.loader() + "-"
                + testCase.gameVersion().replace('.', '_');
        System.out.printf("%n=== %s / Minecraft %s / Java %d ===%n",
                testCase.loader(), testCase.gameVersion(), testCase.javaMajor());
        deleteInstance(gameDirectory, instanceId);
        selectJava(backend.java(), testCase.javaMajor());
        DownloadListener downloadListener = new ConsoleDownloadListener(testCase.loader());
        InstalledVersion installed = install(backend.downloads(), testCase, instanceId,
                gameDirectory, downloadListener);
        System.out.println("安装完成: " + installed.versionJson());

        LogCollector logs = new LogCollector();
        GameLaunch launch = backend.launch().launchGame(
                instanceId,
                gameDirectory,
                username,
                new LaunchOptions(
                        1024,
                        2048,
                        1280,
                        720,
                        false,
                        List.of("-Dminecraft.launcher.brand=CAML-Smoke",
                                "-Dminecraft.launcher.version=smoke"),
                        List.of(),
                        Map.of(
                                "LIBGL_ALWAYS_SOFTWARE", "1",
                                "MESA_LOADER_DRIVER_OVERRIDE", "llvmpipe"
                        )
                ),
                VersionIsolationMode.FULL,
                DownloadListener.NONE,
                logs
        );
        GameProcess process = launch.process();
        Path logFile = logDirectory.resolve(testCase.loader() + ".log");
        boolean optiFineTweaker = testCase.loader().equals("optifine")
                && String.join(" ", process.command()).contains("optifine.OptiFineForgeTweaker");
        try {
            waitForClientReady(testCase, process, logs, optiFineTweaker, timeoutSeconds);
            writeLog(logFile, logs.text());
            System.out.println("客户端已就绪: " + logFile.toAbsolutePath());
        } catch (Throwable error) {
            writeLog(logFile, logs.text());
            throw new IllegalStateException(
                    testCase.loader() + " 客户端未通过冒烟，日志: " + logFile.toAbsolutePath(), error);
        } finally {
            stopProcess(process);
        }
    }

    private static InstalledVersion install(BackendDownloads downloads, SmokeCase testCase,
                                            String instanceId, Path gameDirectory,
                                            DownloadListener listener) throws Exception {
        return switch (testCase.loader()) {
            case "fabric" -> {
                List<FabricLoaderVersion> versions =
                        downloads.fetchFabricLoaderVersions(testCase.gameVersion());
                String loaderVersion = env("CAML_REAL_CLIENT_FABRIC_LOADER", null);
                if (loaderVersion == null) {
                    loaderVersion = versions.stream().filter(FabricLoaderVersion::stable)
                            .findFirst().orElse(first(versions, "Fabric Loader")).version();
                }
                System.out.println("Fabric Loader: " + loaderVersion);
                yield downloads.installFabricVersion(testCase.gameVersion(), instanceId,
                        loaderVersion, null, gameDirectory, listener);
            }
            case "quilt" -> {
                List<QuiltLoaderVersion> versions =
                        downloads.fetchQuiltLoaderVersions(testCase.gameVersion());
                String loaderVersion = env("CAML_REAL_CLIENT_QUILT_LOADER", null);
                if (loaderVersion == null) {
                    loaderVersion = first(versions, "Quilt Loader").version();
                }
                System.out.println("Quilt Loader: " + loaderVersion);
                yield downloads.installQuiltVersion(testCase.gameVersion(), instanceId,
                        loaderVersion, null, gameDirectory, listener);
            }
            case "forge" -> {
                List<ForgeVersion> versions = downloads.fetchForgeVersions(testCase.gameVersion());
                String requested = env("CAML_REAL_CLIENT_FORGE_VERSION", null);
                ForgeVersion forge = requested == null
                        ? first(versions, "Forge")
                        : versions.stream().filter(version -> version.version().equals(requested))
                                .findFirst().orElseThrow(() -> new IllegalStateException(
                                        "找不到 Forge 版本 " + requested));
                System.out.println("Forge: " + forge.version());
                yield downloads.installForgeVersion(testCase.gameVersion(), instanceId, forge,
                        gameDirectory, listener);
            }
            case "neoforge" -> {
                List<NeoForgeVersion> versions =
                        downloads.fetchNeoForgeVersions(testCase.gameVersion());
                String requested = env("CAML_REAL_CLIENT_NEOFORGE_VERSION", null);
                NeoForgeVersion neoForge = requested == null
                        ? first(versions, "NeoForge")
                        : versions.stream().filter(version -> version.version().equals(requested))
                                .findFirst().orElseThrow(() -> new IllegalStateException(
                                        "找不到 NeoForge 版本 " + requested));
                System.out.println("NeoForge: " + neoForge.version());
                yield downloads.installNeoForgeVersion(testCase.gameVersion(), instanceId,
                        neoForge, gameDirectory, listener);
            }
            case "optifine" -> installOptiFine(downloads, testCase, instanceId,
                    gameDirectory, listener);
            default -> throw new IllegalArgumentException("未知加载器: " + testCase.loader());
        };
    }

    private static InstalledVersion installOptiFine(BackendDownloads downloads, SmokeCase testCase,
                                                     String instanceId, Path gameDirectory,
                                                     DownloadListener listener) throws Exception {
        List<OptiFineVersion> versions = downloads.fetchOptiFineVersions(testCase.gameVersion());
        String requested = env("CAML_REAL_CLIENT_OPTIFINE_VERSION", null);
        OptiFineVersion optiFine = requested == null
                ? versions.stream().filter(version -> !version.preview()).findFirst()
                        .orElse(first(versions, "OptiFine"))
                : versions.stream().filter(version -> version.version().equals(requested)
                        || version.fullVersion().equals(requested)).findFirst()
                        .orElseThrow(() -> new IllegalStateException(
                                "找不到 OptiFine 版本 " + requested));
        String forgeVersion = env("CAML_REAL_CLIENT_OPTIFINE_FORGE", forgeVersion(optiFine));
        List<ForgeVersion> forgeVersions = downloads.fetchForgeVersions(testCase.gameVersion());
        ForgeVersion forge = forgeVersion == null
                ? first(forgeVersions, "Forge for OptiFine")
                : forgeVersions.stream().filter(version -> version.version().equals(forgeVersion))
                        .findFirst().orElseThrow(() -> new IllegalStateException(
                                "找不到 OptiFine 兼容 Forge 版本 " + forgeVersion));
        System.out.println("OptiFine: " + optiFine.version() + " / Forge: " + forge.version());
        return downloads.installForgeOptiFineVersion(testCase.gameVersion(), instanceId,
                forge, optiFine, gameDirectory, listener);
    }

    private static void waitForClientReady(SmokeCase testCase, GameProcess process,
                                           LogCollector logs, boolean optiFineTweaker,
                                           int timeoutSeconds) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        long renderSeenAt = 0;
        boolean loaderSeen = optiFineTweaker;
        boolean menuSeen = false;
        while (System.nanoTime() < deadline) {
            String output = logs.text();
            loaderSeen |= loaderStarted(testCase.loader(), output);
            menuSeen |= output.contains("Sound engine started")
                    || output.contains("OpenAL initialized")
                    || output.contains("Narrator library");
            if (renderSeenAt == 0 && (output.contains("Backend library: LWJGL version")
                    || output.contains("Using graphics backend"))) {
                renderSeenAt = System.nanoTime();
            }
            boolean renderStable = renderSeenAt > 0
                    && System.nanoTime() - renderSeenAt >= TimeUnit.SECONDS.toNanos(10);
            if (loaderSeen && (menuSeen || renderStable)) {
                return;
            }
            if (!process.isAlive()) {
                throw new IllegalStateException(testCase.loader()
                        + " 客户端提前退出，退出码 " + process.exitValue());
            }
            Thread.sleep(250);
        }
        throw new IllegalStateException(testCase.loader() + " 等待主菜单超时"
                + "（loaderSeen=" + loaderSeen + ", menuSeen=" + menuSeen + "）");
    }

    private static boolean loaderStarted(String loader, String output) {
        return switch (loader) {
            case "fabric" -> output.contains("with Fabric Loader");
            case "quilt" -> output.contains("with Quilt Loader");
            case "forge", "neoforge" -> output.contains("ModLauncher running");
            case "optifine" -> output.contains("ModLauncher running")
                    || output.contains("OptiFine");
            default -> false;
        };
    }

    private static void stopProcess(GameProcess process) throws InterruptedException {
        if (!process.isAlive()) {
            return;
        }
        process.stop();
        if (!process.waitFor(15, TimeUnit.SECONDS)) {
            ProcessHandle.current().children().forEach(ProcessHandle::destroyForcibly);
            process.waitFor(10, TimeUnit.SECONDS);
        }
    }

    private static void configureDownloadSource(BackendDownloads downloads) throws IOException {
        String source = env("CAML_REAL_CLIENT_SOURCE", "OFFICIAL").toUpperCase(Locale.ROOT);
        DownloadSourceMode mode = DownloadSourceMode.valueOf(source);
        downloads.setDownloadSource(mode, env("CAML_REAL_CLIENT_CUSTOM_SOURCE", ""));
        DownloadSourceMode actual = downloads.downloadSourceMode();
        if (actual != mode) {
            throw new IllegalStateException("下载源设置未生效: 请求 " + mode + "，实际 " + actual);
        }
        System.out.println("下载源: " + actual);
    }

    private static void registerJava(BackendJava javaApi, int major) throws IOException {
        String value = env("CAML_REAL_CLIENT_JAVA_" + major,
                System.getenv("JAVA_HOME_" + major + "_X64"));
        if (value == null || value.isBlank()) {
            return;
        }
        Path executable = javaExecutable(Path.of(value));
        if (Files.isRegularFile(executable)) {
            javaApi.addManualJavaPath(executable);
        }
    }

    private static void selectJava(BackendJava javaApi, int major) throws IOException {
        JavaCandidate candidate = javaApi.listJavaCandidates().stream()
                .filter(JavaCandidate::available)
                .filter(item -> !item.disabled())
                .filter(item -> item.majorVersion() == major)
                .findFirst()
                .orElseThrow(() -> new IOException("找不到 Java " + major
                        + "；请设置 CAML_REAL_CLIENT_JAVA_" + major
                        + " 或把对应 JDK 加入 PATH"));
        javaApi.setJavaSelection(org.chs.camlauncher.backend.runtime.model.JavaSelectionMode.MANUAL,
                candidate.executable());
        System.out.println("游戏 Java: " + candidate.executable());
    }

    private static Path javaExecutable(Path value) {
        Path normalized = value.toAbsolutePath().normalize();
        if (Files.isDirectory(normalized)) {
            String executable = System.getProperty("os.name", "").toLowerCase(Locale.ROOT)
                    .contains("win") ? "java.exe" : "java";
            return normalized.resolve("bin").resolve(executable);
        }
        return normalized;
    }

    private static SmokeCase smokeCase(String loader) {
        String normalized = loader.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "fabric" -> new SmokeCase("fabric",
                    env("CAML_REAL_CLIENT_FABRIC_MC", "1.20.1"), 17);
            case "quilt" -> new SmokeCase("quilt",
                    env("CAML_REAL_CLIENT_QUILT_MC", "1.20.1"), 17);
            case "forge" -> new SmokeCase("forge",
                    env("CAML_REAL_CLIENT_FORGE_MC", "1.20.1"), 17);
            case "neoforge" -> new SmokeCase("neoforge",
                    env("CAML_REAL_CLIENT_NEOFORGE_MC", "1.21.1"), 21);
            case "optifine" -> new SmokeCase("optifine",
                    env("CAML_REAL_CLIENT_OPTIFINE_MC", "1.20.1"), 17);
            default -> throw new IllegalArgumentException("未知加载器: " + loader);
        };
    }

    private static List<String> parseLoaders(String raw) {
        return Stream.of(raw.split(","))
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .map(value -> value.toLowerCase(Locale.ROOT))
                .toList();
    }

    private static String forgeVersion(OptiFineVersion version) {
        String text = version.forgeVersion();
        if (text == null || text.isBlank()) {
            return null;
        }
        Matcher matcher = FORGE_VERSION.matcher(text.trim());
        return matcher.find() ? matcher.group(1) : null;
    }

    private static <T> T first(List<T> values, String label) {
        if (values == null || values.isEmpty()) {
            throw new IllegalStateException("没有可用的 " + label + " 版本");
        }
        return values.getFirst();
    }

    private static void deleteInstance(Path gameDirectory, String instanceId) throws IOException {
        Path versionsDirectory = gameDirectory.resolve("versions").toAbsolutePath().normalize();
        Path versionDirectory = versionsDirectory.resolve(instanceId).normalize();
        if (!versionDirectory.startsWith(versionsDirectory)) {
            throw new IOException("实例目录越界: " + instanceId);
        }
        deleteRecursively(versionDirectory);
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static void writeLog(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static Path pathEnv(String name, Path fallback) {
        String value = env(name, null);
        return value == null ? fallback : Path.of(value);
    }

    private static int intEnv(String name, int fallback) {
        String value = env(name, null);
        return value == null ? fallback : Integer.parseInt(value);
    }

    private record SmokeCase(String loader, String gameVersion, int javaMajor) {
    }

    private static final class LogCollector implements ProcessListener {
        private final StringBuilder content = new StringBuilder();

        @Override
        public synchronized void onLog(String line, boolean error) {
            content.append(error ? "[ERR] " : "")
                    .append(line)
                    .append('\n');
            if (content.length() > LOG_LIMIT) {
                content.delete(0, content.length() - LOG_LIMIT);
            }
        }

        synchronized String text() {
            return content.toString();
        }
    }

    private static final class ConsoleDownloadListener implements DownloadListener {
        private final String loader;
        private long lastProgressAt;

        private ConsoleDownloadListener(String loader) {
            this.loader = loader;
        }

        @Override
        public void onStage(String stage) {
            System.out.printf("[download/%s] %s%n", loader, stage);
        }

        @Override
        public void onSummary(DownloadSummary summary) {
            System.out.printf("[download/%s] %d/%d files, %d/%d bytes%n", loader,
                    summary.completedItems(), summary.totalItems(),
                    summary.downloaded(), summary.total());
        }

        @Override
        public void onProgress(DownloadProgress progress) {
            long now = System.nanoTime();
            if (now - lastProgressAt >= TimeUnit.SECONDS.toNanos(10)) {
                lastProgressAt = now;
                System.out.printf("[download/%s] %s %d/%d%n", loader,
                        progress.label(), progress.downloaded(), progress.total());
            }
        }
    }
}
