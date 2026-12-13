package org.chs.camlauncher.backend.launch;import org.chs.camlauncher.backend.instance.install.VersionInstaller;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;


import cpw.mods.bootstraplauncher.BootstrapLauncher;
import net.fabricmc.loader.impl.launch.knot.KnotClient;
import net.minecraft.launchwrapper.Launch;
import org.chs.camlauncher.backend.auth.AuthSession;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.plan.AssetDownloadPlanner;
import org.chs.camlauncher.backend.download.plan.DownloadPlanner;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.launch.classpath.ClasspathBuilder;
import org.chs.camlauncher.backend.launch.process.GameProcess;
import org.chs.camlauncher.backend.launch.process.ProcessLauncher;
import org.chs.camlauncher.backend.launch.process.ProcessListener;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.VersionManifestService;
import org.chs.camlauncher.backend.runtime.model.JavaRuntime;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 各加载器实例从本地版本元数据到假客户端进程启动的冒烟测试。 */
class LoaderClientSmokeTest {
    private static final String BASE_VERSION = "1.20.1";

    @TempDir
    Path gameDirectory;

    @ParameterizedTest(name = "{0}")
    @MethodSource("loaders")
    void launchesFakeClientFromInstalledLoaderProfile(
            String loader,
            String instanceId,
            String mainClass,
            Class<?> mainClassType,
            String marker,
            List<String> gameArguments,
            List<String> jvmArguments,
            String expectedArgument
    ) throws Exception {
        writeBaseVersion();
        Path loaderLibrary = writeLoaderLibrary(loader, mainClassType);
        writeLoaderVersion(instanceId, mainClass, marker, gameArguments, jvmArguments);

        InstalledVersion installed = new VersionInstaller(
                new MetadataService(),
                new VersionManifestService(),
                new DownloadPlanner(),
                new AssetDownloadPlanner(),
                new FileDownloader()
        ).install(
                instanceId,
                gameDirectory,
                URI.create("http://127.0.0.1:1/version_manifest_v2.json"),
                gameDirectory.resolve("cache/version_manifest_v2.json"),
                DownloadListener.NONE
        );

        assertEquals(mainClass, installed.manifest().mainClass());
        LaunchPlan plan = new LaunchPlanner().create(
                installed,
                new AuthSession("SmokeUser", UUID.randomUUID(), "token", "legacy", "{}"),
                currentJava(),
                LaunchOptions.defaults(),
                installed.versionDirectory()
        );
        List<Path> classpath = new ClasspathBuilder().build(plan);
        assertTrue(classpath.contains(loaderLibrary));

        RecordingListener listener = new RecordingListener();
        try (GameProcess process = new ProcessLauncher().launch(plan, classpath, listener)) {
            assertTrue(process.waitFor(20, TimeUnit.SECONDS), loader + " 假客户端启动超时");
            assertEquals(0, process.exitValue(), loader + " 假客户端退出码异常");
        }
        assertTrue(listener.exited.await(5, TimeUnit.SECONDS));
        String output = listener.output.toString();
        assertTrue(output.contains("loader-smoke=" + marker), loader + " 主类未启动:\n" + output);
        assertTrue(output.contains(expectedArgument), loader + " 启动参数缺失:\n" + output);
        assertTrue(output.contains("--username|SmokeUser"), loader + " 用户名占位符未替换:\n" + output);
        assertTrue(output.contains("--accessToken"), loader + " 账号占位符未替换:\n" + output);
    }

    private static Stream<Arguments> loaders() {
        return Stream.of(
                Arguments.of("Fabric", "smoke-fabric",
                        "net.fabricmc.loader.impl.launch.knot.KnotClient",
                        KnotClient.class, "fabric",
                        List.of("--smoke-loader", "fabric"),
                        List.of("-Dcaml.loader.smoke=fabric"),
                        "--smoke-loader"),
                Arguments.of("Forge", "smoke-forge",
                        "cpw.mods.bootstraplauncher.BootstrapLauncher",
                        BootstrapLauncher.class, "forge",
                        List.of("--smoke-loader", "forge"),
                        List.of("-Dcaml.loader.smoke=forge"),
                        "--smoke-loader"),
                Arguments.of("NeoForge", "smoke-neoforge",
                        "cpw.mods.bootstraplauncher.BootstrapLauncher",
                        BootstrapLauncher.class, "neoforge",
                        List.of("--smoke-loader", "neoforge"),
                        List.of("-Dcaml.loader.smoke=neoforge"),
                        "--smoke-loader"),
                Arguments.of("Quilt", "smoke-quilt",
                        "org.quiltmc.loader.impl.launch.knot.KnotClient",
                        org.quiltmc.loader.impl.launch.knot.KnotClient.class, "quilt",
                        List.of("--smoke-loader", "quilt"),
                        List.of("-Dcaml.loader.smoke=quilt"),
                        "--smoke-loader"),
                Arguments.of("OptiFine", "smoke-optifine",
                        "net.minecraft.launchwrapper.Launch",
                        Launch.class, "optifine",
                        List.of("--tweakClass", "optifine.OptiFineForgeTweaker"),
                        List.of("-Dcaml.loader.smoke=optifine"),
                        "optifine.OptiFineForgeTweaker")
        );
    }

    private void writeBaseVersion() throws IOException {
        Path directory = gameDirectory.resolve("versions").resolve(BASE_VERSION);
        Files.createDirectories(directory);
        Files.writeString(directory.resolve(BASE_VERSION + ".json"), """
                {
                  "id": "%s",
                  "type": "release",
                  "mainClass": "base.Main",
                  "javaVersion": {"component": "smoke", "majorVersion": %d},
                  "arguments": {
                    "game": [
                      "--username", "${auth_player_name}",
                      "--accessToken", "${auth_access_token}",
                      "--version", "${version_name}"
                    ]
                  }
                }
                """.formatted(BASE_VERSION, Runtime.version().feature()), StandardCharsets.UTF_8);
        writeJar(directory.resolve(BASE_VERSION + ".jar"), null);
    }

    private Path writeLoaderLibrary(String loader, Class<?> mainClassType) throws IOException {
        String artifact = "loader-smoke-" + loader.toLowerCase(java.util.Locale.ROOT);
        Path library = gameDirectory.resolve("libraries/org/example")
                .resolve(artifact).resolve("1.0").resolve(artifact + "-1.0.jar");
        writeJar(library, mainClassType);
        return library.toAbsolutePath().normalize();
    }

    private void writeLoaderVersion(String instanceId, String mainClass, String marker,
                                    List<String> gameArguments, List<String> jvmArguments)
            throws IOException {
        Path directory = gameDirectory.resolve("versions").resolve(instanceId);
        Files.createDirectories(directory);
        String artifact = "loader-smoke-" + marker;
        Files.writeString(directory.resolve(instanceId + ".json"), """
                {
                  "id": "%s",
                  "type": "release",
                  "inheritsFrom": "%s",
                  "mainClass": "%s",
                  "arguments": {
                    "game": [%s],
                    "jvm": [%s]
                  },
                  "libraries": [{"name": "org.example:%s:1.0"}]
                }
                """.formatted(instanceId, BASE_VERSION, mainClass,
                quoted(gameArguments), quoted(jvmArguments), artifact), StandardCharsets.UTF_8);
    }

    private static String quoted(List<String> values) {
        return values.stream()
                .map(value -> "\"" + value.replace("\\", "\\\\")
                        .replace("\"", "\\\"") + "\"")
                .reduce((left, right) -> left + ", " + right)
                .orElse("");
    }

    private static void writeJar(Path jar, Class<?> type) throws IOException {
        Files.createDirectories(jar.getParent());
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jar))) {
            if (type == null) {
                return;
            }
            String entryName = type.getName().replace('.', '/') + ".class";
            output.putNextEntry(new JarEntry(entryName));
            try (InputStream input = type.getResourceAsStream(
                    type.getSimpleName() + ".class")) {
                if (input == null) {
                    throw new IOException("Missing test class: " + type.getName());
                }
                input.transferTo(output);
            }
            output.closeEntry();
        }
    }

    private static JavaRuntime currentJava() {
        String executable = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT)
                .contains("win") ? "java.exe" : "java";
        Path java = Path.of(System.getProperty("java.home"), "bin", executable);
        String arch = System.getProperty("os.arch", "").contains("64") ? "x86_64" : "x86";
        return new JavaRuntime(java, Runtime.version().toString(), Runtime.version().feature(),
                "test", arch, 64, true);
    }

    private static final class RecordingListener implements ProcessListener {
        private final StringBuilder output = new StringBuilder();
        private final CountDownLatch exited = new CountDownLatch(1);

        @Override
        public void onLog(String line, boolean error) {
            output.append(line).append('\n');
        }

        @Override
        public void onExit(int exitCode) {
            exited.countDown();
        }
    }
}
