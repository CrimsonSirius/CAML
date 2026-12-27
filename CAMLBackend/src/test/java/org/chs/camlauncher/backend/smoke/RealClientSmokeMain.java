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
import org.chs.camlauncher.backend.loader.LoaderSupport;
import org.chs.camlauncher.backend.loader.fabric.FabricLoaderVersion;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersion;
import org.chs.camlauncher.backend.loader.optifine.OptiFineCompatibility;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltLoaderVersion;
import org.chs.camlauncher.backend.metadata.model.VersionManifest;
import org.chs.camlauncher.backend.runtime.model.JavaCandidate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 真实 Minecraft 客户端冒烟入口。
 *
 * <p>只使用离线用户名，安装指定 Minecraft 版本对应的真实客户端和加载器矩阵，在
 * Xvfb/软件渲染环境中启动，等待加载器与主菜单日志后主动停止。该入口由手动 Gradle 任务和
 * workflow_dispatch 调用。</p>
 */
public final class RealClientSmokeMain {
    private static final Pattern FORGE_METADATA_VERSION = Pattern.compile(
            "(\\d+(?:\\.\\d+)+)(?:-\\d+(?:\\.\\d+)*)?$");
    private static final Pattern FORGE_BUILD = Pattern.compile("#(\\d+)$");
    private static final Pattern FORGE_CANDIDATE_VERSION = Pattern.compile(
            "^(\\d+(?:\\.\\d+)+)(?:-(\\d+(?:\\.\\d+)*))?$");
    private static final Pattern FORGE_LEGACY_MARKER = Pattern.compile(
            "(?<!neo)forge mod loader version");
    private static final Pattern FORGE_MODERN_MARKER = Pattern.compile(
            "(?<!neo)forge mod loading");
    private static final Pattern LAUNCH_TARGET = Pattern.compile(
            "--launchtarget(?:[=,\\s]+)([a-z0-9_]+)");
    private static final Pattern SPLASH_PROGRESS_DEBUG_HEADER = Pattern.compile(
            "^\\[\\d{2}:\\d{2}:\\d{2}\\] \\[client thread/info\\]: "
                    + "\\[net\\.minecraftforge\\.fml\\.client\\.splashprogress"
                    + ":start:[1-9]\\d*\\]: ---- minecraft crash report ----$");
    private static final List<String> GRAPHICS_START_MARKERS = List.of(
            "backend library: lwjgl version",
            "using graphics backend",
            "lwjgl version",
            "opengl initialized",
            "[lwjgl] pixel format info:"
    );
    private static final List<String> AUDIO_READY_MARKERS = List.of(
            "sound engine started",
            "openal initialized"
    );
    private static final List<String> FATAL_STARTUP_MARKERS = List.of(
            "failed to create window",
            "failed to create glfw",
            "glfw error",
            "pixel format not accelerated",
            "driver does not appear to support opengl",
            "the driver does not appear to support opengl",
            "exception_access_violation",
            "error occurred during initialization of vm",
            "could not create the java virtual machine",
            "unrecognized option:",
            "invalid maximum heap size",
            "invalid initial heap size",
            "could not reserve enough space for object heap",
            "could not find or load main class",
            "no main manifest attribute",
            "unable to access jarfile",
            "unsupportedclassversionerror",
            "error: could not open",
            "java.lang.classnotfoundexception: net.minecraft",
            "java.lang.noclassdeffounderror: net.minecraft",
            "crash report saved to",
            "this crash report has been saved to:",
            "could not save crash report to",
            "#@!@# game crashed",
            "an exception was thrown, the game will display an error screen and halt.",
            "/error]: unable to launch",
            "fatal error in",
            "java.lang.outofmemoryerror",
            "outofmemoryerror",
            "mod loading has failed",
            "loaderexceptionmodcrash",
            "missing or unsupported mandatory dependencies"
    );
    private static final List<String> OPTIFINE_RUNTIME_MARKERS = List.of(
            "[optifine] optifine version:",
            "[optifine] loading optifine",
            "[optifine] optifine classtransformer",
            "[optifine] optifine zip file:",
            "[optifine] *** reflector vanilla classes ***",
            "optifinetweaker: injectintoclassloader",
            "optifineforgetweaker: injectintoclassloader"
    );
    private static final List<String> ALL_LOADERS = List.of(
            "vanilla", "fabric", "quilt", "forge", "neoforge", "optifine");
    private static final Set<String> KNOWN_LOADERS = Set.of(
            "vanilla", "fabric", "quilt", "forge", "neoforge", "optifine", "forge-optifine");
    private static final List<Integer> GAME_JAVA_MAJORS = List.of(8, 16, 17, 21, 25);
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
        String gameVersion = env("CAML_REAL_CLIENT_MC_VERSION", "1.20.1");
        List<String> loaders = parseLoaders(env("CAML_REAL_CLIENT_LOADERS", "all"));

        System.out.println("真实客户端冒烟目录: " + root.toAbsolutePath());
        System.out.println("离线用户名: " + username);
        System.out.println("目标 Minecraft: " + gameVersion);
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
            for (int major : GAME_JAVA_MAJORS) {
                registerJava(backend.java(), major);
            }

            VersionManifest manifest = backend.downloads().fetchVersionManifest();
            VersionManifest.Version selectedVersion = manifest.versions().stream()
                    .filter(version -> version.id().equals(gameVersion))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "未知 Minecraft 版本: " + gameVersion));
            System.out.println("Minecraft 版本类型: "
                    + (selectedVersion.type() == null ? "unknown" : selectedVersion.type()));

            int failures = 0;
            int skipped = 0;
            int executed = 0;
            for (String loader : loaders) {
                if (!supportsLoader(loader, gameVersion)) {
                    skipped++;
                    System.out.printf("[SKIP] %s: Minecraft %s 低于最低支持版本或不在支持范围%n",
                            loader, gameVersion);
                    continue;
                }
                executed++;
                try {
                    Optional<SmokeCase> prepared = prepareCase(
                            loader, gameVersion, backend.downloads());
                    if (prepared.isEmpty()) {
                        executed--;
                        skipped++;
                        System.out.printf("[SKIP] %s: Minecraft %s 没有可用版本%n",
                                loader, gameVersion);
                        continue;
                    }
                    runCase(backend, prepared.get(), gameDirectory, logDirectory,
                            username, timeoutSeconds);
                } catch (Throwable error) {
                    failures++;
                    System.err.printf("[FAIL] %s: %s%n", loader, error.getMessage());
                    error.printStackTrace(System.err);
                }
            }
            if (failures > 0) {
                throw new IllegalStateException("真实客户端冒烟失败 " + failures
                        + "，执行 " + executed + "，跳过 " + skipped);
            }
            if (executed == 0) {
                throw new IllegalStateException("没有可执行的加载器（跳过 " + skipped + "）");
            }
            System.out.printf("全部真实客户端冒烟通过（执行 %d，跳过 %d）%n", executed, skipped);
        }
    }

    private static void runCase(CAMLBackend backend, SmokeCase testCase, Path gameDirectory,
                                Path logDirectory, String username, int timeoutSeconds)
            throws Exception {
        String versionPart = safeVersionPart(testCase.gameVersion());
        String instanceId = "smoke-" + testCase.loader() + "-" + versionPart;
        System.out.printf("%n=== %s / Minecraft %s ===%n",
                testCase.loader(), testCase.gameVersion());
        deleteInstance(gameDirectory, instanceId);
        DownloadListener downloadListener = new ConsoleDownloadListener(testCase.loader());
        InstalledVersion installed = install(backend.downloads(), testCase, instanceId,
                gameDirectory, downloadListener);
        System.out.println("安装完成: " + installed.versionJson());
        selectJava(backend.java(), gameJavaMajor(installed));

        SmokeReadiness readiness = new SmokeReadiness();
        LogCollector logs = new LogCollector(readiness);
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
                                "-Dminecraft.launcher.version=smoke",
                                "-Dorg.lwjgl.util.Debug=true"),
                        List.of(),
                        Map.of(
                                "LIBGL_ALWAYS_SOFTWARE", "1",
                                "MESA_LOADER_DRIVER_OVERRIDE", "llvmpipe",
                                "ALSOFT_DRIVERS", "null"
                        )
                ),
                VersionIsolationMode.FULL,
                DownloadListener.NONE,
                logs
        );
        GameProcess process = launch.process();
        Path logFile = logDirectory.resolve(
                testCase.loader() + "-" + versionPart + ".log");
        boolean optiFineTweaker = testCase.loader().contains("optifine")
                && commandRequestsOptiFineTweaker(process.command());
        readiness.setTweakerRequested(optiFineTweaker);
        try {
            waitForClientReady(testCase, process, logs, timeoutSeconds);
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
        String gameVersion = testCase.gameVersion();
        return switch (testCase.loaderSpec()) {
            case LoaderSpec.Vanilla vanilla -> downloads.installVersion(gameVersion, instanceId,
                    gameDirectory, listener);
            case LoaderSpec.Fabric fabric -> {
                System.out.println("Fabric Loader: " + fabric.loaderVersion());
                yield downloads.installFabricVersion(gameVersion, instanceId,
                        fabric.loaderVersion(), null, gameDirectory, listener);
            }
            case LoaderSpec.Quilt quilt -> {
                System.out.println("Quilt Loader: " + quilt.loaderVersion());
                yield downloads.installQuiltVersion(gameVersion, instanceId,
                        quilt.loaderVersion(), null, gameDirectory, listener);
            }
            case LoaderSpec.Forge forge -> {
                if (forge.optiFine().isPresent()) {
                    OptiFineVersion optiFine = forge.optiFine().orElseThrow();
                    System.out.println("OptiFine: " + optiFine.version()
                            + " / Forge: " + forge.version().version());
                    yield downloads.installForgeOptiFineVersion(gameVersion, instanceId,
                            forge.version(), optiFine, gameDirectory, listener);
                }
                System.out.println("Forge: " + forge.version().version());
                yield downloads.installForgeVersion(gameVersion, instanceId, forge.version(),
                        gameDirectory, listener);
            }
            case LoaderSpec.NeoForge neoForge -> {
                System.out.println("NeoForge: " + neoForge.version().version());
                yield downloads.installNeoForgeVersion(gameVersion, instanceId,
                        neoForge.version(), gameDirectory, listener);
            }
            case LoaderSpec.OptiFine optiFine -> {
                System.out.println("OptiFine: " + optiFine.version().version());
                yield downloads.installOptiFineVersion(gameVersion, instanceId,
                        optiFine.version(), gameDirectory, listener);
            }
        };
    }

    private static Optional<SmokeCase> prepareCase(String loader, String gameVersion,
                                                   BackendDownloads downloads)
            throws IOException, InterruptedException {
        return switch (loader) {
            case "vanilla" -> Optional.of(new SmokeCase(
                    loader, gameVersion, new LoaderSpec.Vanilla()));
            case "fabric" -> selectFabricLoader(downloads, gameVersion)
                    .map(version -> new SmokeCase(loader, gameVersion,
                            new LoaderSpec.Fabric(version.version(), Optional.empty())));
            case "quilt" -> selectQuiltLoader(downloads, gameVersion)
                    .map(version -> new SmokeCase(loader, gameVersion,
                            new LoaderSpec.Quilt(version.version(), Optional.empty())));
            case "forge" -> selectForge(downloads, gameVersion)
                    .map(version -> new SmokeCase(loader, gameVersion,
                            forgeLoaderSpec(version, Optional.empty())));
            case "neoforge" -> selectNeoForge(downloads, gameVersion)
                    .map(version -> new SmokeCase(loader, gameVersion,
                            new LoaderSpec.NeoForge(version)));
            case "optifine" -> selectOptiFine(downloads, gameVersion)
                    .map(version -> new SmokeCase(loader, gameVersion,
                            new LoaderSpec.OptiFine(version)));
            case "forge-optifine" -> {
                Optional<OptiFineVersion> optiFine = selectOptiFine(downloads, gameVersion);
                if (optiFine.isEmpty()) {
                    yield Optional.empty();
                }
                yield selectOptiFineForge(downloads, gameVersion, optiFine.get())
                        .map(forge -> new SmokeCase(loader, gameVersion,
                                forgeLoaderSpec(forge, optiFine)));
            }
            default -> throw new IllegalArgumentException("未知加载器: " + loader);
        };
    }

    private static Optional<FabricLoaderVersion> selectFabricLoader(
            BackendDownloads downloads, String gameVersion)
            throws IOException, InterruptedException {
        List<FabricLoaderVersion> versions = downloads.fetchFabricLoaderVersions(gameVersion);
        if (versions.isEmpty()) {
            return Optional.empty();
        }
        String requested = env("CAML_REAL_CLIENT_FABRIC_LOADER", null);
        if (requested != null) {
            return Optional.of(versions.stream()
                    .filter(version -> version.version().equals(requested))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException(
                            "找不到 Fabric Loader 版本 " + requested)));
        }
        return Optional.of(versions.stream().filter(FabricLoaderVersion::stable)
                .findFirst().orElse(versions.getFirst()));
    }

    private static Optional<QuiltLoaderVersion> selectQuiltLoader(
            BackendDownloads downloads, String gameVersion)
            throws IOException, InterruptedException {
        List<QuiltLoaderVersion> versions = downloads.fetchQuiltLoaderVersions(gameVersion);
        if (versions.isEmpty()) {
            return Optional.empty();
        }
        String requested = env("CAML_REAL_CLIENT_QUILT_LOADER", null);
        if (requested != null) {
            return Optional.of(versions.stream()
                    .filter(version -> version.version().equals(requested))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException(
                            "找不到 Quilt Loader 版本 " + requested)));
        }
        return Optional.of(versions.getFirst());
    }

    private static Optional<ForgeVersion> selectForge(
            BackendDownloads downloads, String gameVersion)
            throws IOException, InterruptedException {
        List<ForgeVersion> versions = downloads.fetchForgeVersions(gameVersion);
        if (versions.isEmpty()) {
            return Optional.empty();
        }
        String requested = env("CAML_REAL_CLIENT_FORGE_VERSION", null);
        if (requested == null) {
            return Optional.of(versions.getFirst());
        }
        return Optional.of(versions.stream()
                .filter(version -> version.version().equals(requested))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("找不到 Forge 版本 " + requested)));
    }

    private static Optional<NeoForgeVersion> selectNeoForge(
            BackendDownloads downloads, String gameVersion)
            throws IOException, InterruptedException {
        List<NeoForgeVersion> versions = downloads.fetchNeoForgeVersions(gameVersion);
        if (versions.isEmpty()) {
            return Optional.empty();
        }
        String requested = env("CAML_REAL_CLIENT_NEOFORGE_VERSION", null);
        if (requested == null) {
            return Optional.of(versions.getFirst());
        }
        return Optional.of(versions.stream()
                .filter(version -> version.version().equals(requested))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "找不到 NeoForge 版本 " + requested)));
    }

    private static Optional<OptiFineVersion> selectOptiFine(
            BackendDownloads downloads, String gameVersion)
            throws IOException, InterruptedException {
        List<OptiFineVersion> versions = downloads.fetchOptiFineVersions(gameVersion);
        if (versions.isEmpty()) {
            return Optional.empty();
        }
        String requested = env("CAML_REAL_CLIENT_OPTIFINE_VERSION", null);
        if (requested == null) {
            return Optional.of(versions.stream().filter(version -> !version.preview())
                    .findFirst().orElse(versions.getFirst()));
        }
        return Optional.of(versions.stream()
                .filter(version -> version.version().equals(requested)
                        || version.fullVersion().equals(requested))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "找不到 OptiFine 版本 " + requested)));
    }

    private static Optional<ForgeVersion> selectOptiFineForge(
            BackendDownloads downloads, String gameVersion, OptiFineVersion optiFine)
            throws IOException, InterruptedException {
        List<ForgeVersion> versions = downloads.fetchForgeVersions(gameVersion);
        String requested = env("CAML_REAL_CLIENT_OPTIFINE_FORGE", null);
        return chooseOptiFineForge(versions, optiFine, requested);
    }

    static Optional<ForgeVersion> chooseOptiFineForge(
            List<ForgeVersion> versions, OptiFineVersion optiFine, String requested) {
        Objects.requireNonNull(versions, "versions");
        Objects.requireNonNull(optiFine, "optiFine");
        if (requested != null) {
            ForgeVersion selected = versions.stream()
                    .filter(version -> version.version().equals(requested))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException(
                            "找不到 OptiFine 兼容 Forge 版本 " + requested));
            requireForgeCompatible(selected, optiFine);
            return Optional.of(selected);
        }
        if (versions.isEmpty()) {
            return Optional.empty();
        }
        String metadataVersion = forgeVersion(optiFine);
        if (metadataVersion != null) {
            List<ForgeVersion> matches = versions.stream()
                    .filter(version -> matchesForgeVersion(version, metadataVersion))
                    .toList();
            if (matches.isEmpty()) {
                throw new IllegalStateException(
                        "找不到 OptiFine 兼容 Forge 版本 " + metadataVersion);
            }
            return firstCompatibleForge(matches, optiFine);
        }
        String build = forgeBuild(optiFine);
        if (build == null) {
            return Optional.empty();
        }
        List<ForgeVersion> matches = versions.stream()
                .filter(version -> matchesForgeBuild(version, build))
                .toList();
        if (matches.isEmpty()) {
            return Optional.empty();
        }
        return firstCompatibleForge(matches, optiFine);
    }

    private static Optional<ForgeVersion> firstCompatibleForge(
            List<ForgeVersion> candidates, OptiFineVersion optiFine) {
        Optional<ForgeVersion> compatible = candidates.stream()
                .filter(version -> OptiFineCompatibility.isForgeCompatible(version, optiFine))
                .findFirst();
        if (compatible.isPresent()) {
            return compatible;
        }
        ForgeVersion first = candidates.getFirst();
        throw new IllegalStateException("Forge " + first.version()
                + " 与 OptiFine " + optiFine.version() + " 不兼容");
    }

    private static void requireForgeCompatible(ForgeVersion forge, OptiFineVersion optiFine) {
        if (!OptiFineCompatibility.isForgeCompatible(forge, optiFine)) {
            throw new IllegalStateException("Forge " + forge.version()
                    + " 与 OptiFine " + optiFine.version() + " 不兼容");
        }
    }

    static boolean matchesForgeVersion(ForgeVersion candidate, String metadataVersion) {
        if (metadataVersion == null) {
            return false;
        }
        ForgeVersionParts candidateParts = parseForgeVersion(candidate);
        Matcher matcher = FORGE_CANDIDATE_VERSION.matcher(metadataVersion);
        if (candidateParts == null || !matcher.matches()) {
            return false;
        }
        String metadataSuffix = matcher.group(2);
        if (metadataSuffix != null && !metadataSuffix.equals(candidate.gameVersion())) {
            return false;
        }
        return candidateParts.core().equals(matcher.group(1));
    }

    static boolean matchesForgeBuild(ForgeVersion candidate, String build) {
        if (build == null || build.isBlank() || !build.chars().allMatch(
                character -> character >= '0' && character <= '9')) {
            return false;
        }
        ForgeVersionParts parts = parseForgeVersion(candidate);
        if (parts == null) {
            return false;
        }
        int separator = parts.core().lastIndexOf('.');
        return separator >= 0 && parts.core().substring(separator + 1).equals(build);
    }

    private static ForgeVersionParts parseForgeVersion(ForgeVersion candidate) {
        Matcher matcher = FORGE_CANDIDATE_VERSION.matcher(candidate.version());
        if (!matcher.matches()) {
            return null;
        }
        String suffix = matcher.group(2);
        if (suffix != null && !suffix.equals(candidate.gameVersion())) {
            return null;
        }
        return new ForgeVersionParts(matcher.group(1));
    }

    static LoaderSpec.Forge forgeLoaderSpec(
            ForgeVersion forge, Optional<OptiFineVersion> optiFine) {
        return new LoaderSpec.Forge(forge, optiFine);
    }

    private record ForgeVersionParts(String core) {
    }

    private static void waitForClientReady(SmokeCase testCase, GameProcess process,
                                           LogCollector logs, int timeoutSeconds)
            throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (System.nanoTime() < deadline) {
            SmokeReadiness readiness = logs.readiness();
            SmokeDecision decision = adjudicate(
                    testCase.loader(), process.isAlive(), readiness);
            if (decision == SmokeDecision.FAILED) {
                throw new IllegalStateException(testCase.loader()
                        + " 客户端启动失败: " + readiness.failureEvidence()
                        + "（" + readiness.summary(testCase.loader()) + "）");
            }
            if (decision == SmokeDecision.EXITED) {
                throw new IllegalStateException(testCase.loader()
                        + " 客户端提前退出，退出码 " + process.exitValue());
            }
            if (decision == SmokeDecision.READY) {
                return;
            }
            Thread.sleep(250);
        }
        throw new IllegalStateException(timeoutMessage(testCase.loader(), logs.readiness()));
    }

    static boolean loaderStarted(String loader, String output) {
        SmokeReadiness readiness = new SmokeReadiness();
        readiness.acceptOutput(output);
        return readiness.loaderStarted(loader);
    }

    static boolean commandRequestsOptiFineTweaker(List<String> command) {
        return String.join(" ", command).contains("optifine.OptiFine");
    }

    static SmokeDecision adjudicate(
            String loader, boolean processAlive, SmokeReadiness readiness) {
        Objects.requireNonNull(readiness, "readiness");
        if (readiness.hasFatalFailure()) {
            return SmokeDecision.FAILED;
        }
        if (!processAlive) {
            return SmokeDecision.EXITED;
        }
        return readiness.ready(loader) ? SmokeDecision.READY : SmokeDecision.WAITING;
    }

    static String timeoutMessage(String loader, SmokeReadiness readiness) {
        Objects.requireNonNull(readiness, "readiness");
        return loader + " 等待客户端就绪超时（" + readiness.summary(loader)
                + "，缺少证据: " + String.join(", ", readiness.missingEvidence(loader)) + "）";
    }

    private static boolean isFailureLine(String output) {
        return output.contains("exception")
                || output.contains("error")
                || output.contains("failed")
                || output.contains("fatal")
                || output.contains("could not")
                || output.contains("unable")
                || output.contains("not found")
                || output.contains("crash")
                || output.contains("denied")
                || output.contains("/warn]")
                || output.contains("[warn]");
    }

    private static boolean containsAny(String text, List<String> markers) {
        for (String marker : markers) {
            if (text.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isUnrelatedCrashReportHeader(String output, boolean error) {
        return output.contains("---- minecraft crash report ----")
                && (error || !isKnownSplashProgressDebugHeader(output));
    }

    private static boolean isKnownSplashProgressDebugHeader(String output) {
        return SPLASH_PROGRESS_DEBUG_HEADER.matcher(output).matches();
    }

    enum SmokeDecision {
        EXITED,
        WAITING,
        READY,
        FAILED
    }

    static final class SmokeReadiness {
        private boolean fabric;
        private boolean quilt;
        private boolean forgeLegacy;
        private boolean forgeModern;
        private boolean neoForgeModern;
        private boolean modLauncher;
        private boolean optiFine;
        private boolean graphicsStarted;
        private boolean clientReady;
        private boolean launchTargetForge;
        private boolean launchTargetNeoForge;
        private boolean fatalFailure;
        private String failureEvidence;
        private boolean tweakerRequested;

        SmokeReadiness() {
        }

        SmokeReadiness(boolean tweakerRequested) {
            this.tweakerRequested = tweakerRequested;
        }

        synchronized void setTweakerRequested(boolean requested) {
            tweakerRequested = requested;
        }

        synchronized void acceptLine(String line, boolean error) {
            if (line == null || line.isBlank()) {
                return;
            }
            String output = line.toLowerCase(Locale.ROOT);
            if (containsAny(output, FATAL_STARTUP_MARKERS)
                    || isUnrelatedCrashReportHeader(output, error)) {
                if (!fatalFailure) {
                    fatalFailure = true;
                    failureEvidence = line.strip();
                }
                return;
            }
            if (fatalFailure || error || isFailureLine(output)) {
                return;
            }
            fabric |= output.contains("with fabric loader");
            quilt |= output.contains("with quilt loader");
            forgeLegacy |= FORGE_LEGACY_MARKER.matcher(output).find();
            forgeModern |= FORGE_MODERN_MARKER.matcher(output).find();
            neoForgeModern |= output.contains("neoforge mod loading")
                    || output.contains("neoforge mod loader version");
            if (output.contains("modlauncher running")) {
                modLauncher = true;
                Matcher target = LAUNCH_TARGET.matcher(output);
                if (target.find()) {
                    launchTargetForge |= "forgeclient".equals(target.group(1));
                    launchTargetNeoForge |= "neoforgeclient".equals(target.group(1));
                }
            }
            boolean atlasCreated = output.contains("created")
                    && output.contains("textures")
                    && output.contains("-atlas");
            graphicsStarted |= containsAny(output, GRAPHICS_START_MARKERS) || atlasCreated;
            clientReady |= containsAny(output, AUDIO_READY_MARKERS) || atlasCreated;
            optiFine |= containsAny(output, OPTIFINE_RUNTIME_MARKERS);
        }

        synchronized void acceptOutput(String output) {
            if (output == null || output.isBlank()) {
                return;
            }
            for (String line : output.split("\\R")) {
                acceptLine(line, false);
            }
        }

        synchronized boolean loaderStarted(String loader) {
            return switch (loader) {
                case "vanilla" -> true;
                case "fabric" -> fabric;
                case "quilt" -> quilt;
                case "forge" -> forgeEvidence() && !loaderConflict();
                case "neoforge" -> neoForgeModern && !loaderConflict();
                case "optifine" -> optiFine;
                case "forge-optifine" -> forgeEvidence() && !loaderConflict() && optiFine;
                default -> false;
            };
        }

        private boolean forgeEvidence() {
            return forgeLegacy || forgeModern;
        }

        private boolean loaderConflict() {
            boolean forge = forgeEvidence();
            boolean neoForge = neoForgeModern;
            return launchTargetForge && launchTargetNeoForge
                    || forge && neoForge
                    || launchTargetForge && neoForge
                    || launchTargetNeoForge && forge;
        }

        synchronized boolean graphicsStarted() {
            return graphicsStarted;
        }

        synchronized boolean clientReady() {
            return clientReady;
        }

        synchronized boolean hasFatalFailure() {
            return fatalFailure;
        }

        synchronized String failureEvidence() {
            return failureEvidence == null ? "" : failureEvidence;
        }

        synchronized boolean ready(String loader) {
            return !fatalFailure && loaderStarted(loader) && graphicsStarted && clientReady;
        }

        synchronized List<String> missingEvidence(String loader) {
            List<String> missing = new ArrayList<>();
            if (!loaderStarted(loader)) {
                switch (loader) {
                    case "fabric" -> missing.add("fabric-runtime");
                    case "quilt" -> missing.add("quilt-runtime");
                    case "forge" -> missing.add("forge-runtime");
                    case "neoforge" -> missing.add("neoforge-runtime");
                    case "optifine" -> missing.add("optifine-runtime");
                    case "forge-optifine" -> {
                        if (!forgeEvidence() || loaderConflict()) {
                            missing.add("forge-runtime");
                        }
                        if (!optiFine) {
                            missing.add("optifine-runtime");
                        }
                    }
                    default -> missing.add("loader-runtime");
                }
                if (missing.isEmpty()) {
                    missing.add("loader-runtime");
                }
            }
            if (!graphicsStarted) {
                missing.add("graphics-start");
            }
            if (!clientReady) {
                missing.add("client-ready");
            }
            if (fatalFailure) {
                missing.add("fatal-failure");
            }
            return List.copyOf(missing);
        }

        synchronized String summary(String loader) {
            return "loaderSeen=" + loaderStarted(loader)
                    + ", modLauncher=" + modLauncher
                    + ", forgeEvidence=" + forgeEvidence()
                    + ", neoForgeEvidence=" + neoForgeModern
                    + ", optiFineSeen=" + optiFine
                    + ", graphicsStarted=" + graphicsStarted
                    + ", clientReady=" + clientReady
                    + ", tweakerRequested=" + tweakerRequested;
        }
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

    static boolean supportsLoader(String loader, String gameVersion) {
        return switch (loader) {
            case "vanilla" -> true;
            case "fabric" -> LoaderSupport.isSupported(
                    LoaderSupport.Kind.FABRIC_LOADER, gameVersion);
            case "quilt" -> LoaderSupport.isSupported(
                    LoaderSupport.Kind.QUILT_LOADER, gameVersion);
            case "forge" -> LoaderSupport.isSupported(LoaderSupport.Kind.FORGE, gameVersion);
            case "neoforge" -> LoaderSupport.isSupported(LoaderSupport.Kind.NEOFORGE, gameVersion);
            case "optifine" -> LoaderSupport.isSupported(LoaderSupport.Kind.OPTIFINE, gameVersion);
            case "forge-optifine" -> LoaderSupport.isSupported(
                    LoaderSupport.Kind.FORGE, gameVersion)
                    && LoaderSupport.isSupported(LoaderSupport.Kind.OPTIFINE, gameVersion);
            default -> throw new IllegalArgumentException("未知加载器: " + loader);
        };
    }

    static int gameJavaMajor(InstalledVersion installed) {
        return installed.manifest().javaVersion() != null
                && installed.manifest().javaVersion().majorVersion() != null
                && installed.manifest().javaVersion().majorVersion() > 0
                ? installed.manifest().javaVersion().majorVersion()
                : 8;
    }

    static String safeVersionPart(String value) {
        StringBuilder result = new StringBuilder(value.length());
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (Character.isLetterOrDigit(character) || character == '_' || character == '-') {
                result.append(character);
            } else {
                result.append('_');
            }
        }
        return result.toString();
    }

    static List<String> parseLoaders(String raw) {
        List<String> parsed = Stream.of(raw.split(","))
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .map(value -> value.toLowerCase(Locale.ROOT))
                .distinct()
                .toList();
        if (parsed.contains("all")) {
            if (parsed.size() != 1) {
                throw new IllegalArgumentException("loaders=all 不能与其他加载器组合");
            }
            return ALL_LOADERS;
        }
        if (parsed.isEmpty()) {
            throw new IllegalArgumentException("加载器列表不能为空");
        }
        for (String loader : parsed) {
            if (!KNOWN_LOADERS.contains(loader)) {
                throw new IllegalArgumentException("未知加载器: " + loader);
            }
        }
        return parsed;
    }

    private static String forgeVersion(OptiFineVersion version) {
        String text = version.forgeVersion();
        if (text == null || text.isBlank()) {
            return null;
        }
        Matcher matcher = FORGE_METADATA_VERSION.matcher(text.trim());
        return matcher.find() ? matcher.group() : null;
    }

    private static String forgeBuild(OptiFineVersion version) {
        String text = version.forgeVersion();
        if (text == null || text.isBlank()) {
            return null;
        }
        Matcher matcher = FORGE_BUILD.matcher(text.trim());
        return matcher.find() ? matcher.group(1) : null;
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

    private record SmokeCase(String loader, String gameVersion, LoaderSpec loaderSpec) {
    }

    static final class LogCollector implements ProcessListener {
        private final StringBuilder content = new StringBuilder();
        private final SmokeReadiness readiness;
        private final int limit;

        LogCollector(SmokeReadiness readiness) {
            this(readiness, LOG_LIMIT);
        }

        LogCollector(SmokeReadiness readiness, int limit) {
            this.readiness = Objects.requireNonNull(readiness, "readiness");
            if (limit <= 0) {
                throw new IllegalArgumentException("limit must be positive");
            }
            this.limit = limit;
        }

        @Override
        public synchronized void onLog(String line, boolean error) {
            readiness.acceptLine(line, error);
            content.append(error ? "[ERR] " : "")
                    .append(line)
                    .append('\n');
            if (content.length() > limit) {
                content.delete(0, content.length() - limit);
            }
        }

        synchronized String text() {
            return content.toString();
        }

        SmokeReadiness readiness() {
            return readiness;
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
