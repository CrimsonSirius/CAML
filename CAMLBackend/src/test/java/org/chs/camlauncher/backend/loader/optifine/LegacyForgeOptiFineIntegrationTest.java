package org.chs.camlauncher.backend.loader.optifine;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.download.plan.AssetDownloadPlanner;
import org.chs.camlauncher.backend.download.plan.DownloadPlanner;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.install.VersionInstaller;
import org.chs.camlauncher.backend.loader.ExternalLoaderInstaller;
import org.chs.camlauncher.backend.loader.InstallerApprovalService;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.VersionManifestService;
import org.chs.camlauncher.backend.runtime.locator.JavaLocator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyForgeOptiFineIntegrationTest {
    private static final String FAKE_OPTIFINE_INSTALLER_SOURCE = """
            package optifine;

            import java.io.File;
            import java.io.IOException;
            import java.nio.charset.StandardCharsets;
            import java.nio.file.Files;
            import java.nio.file.Path;
            import java.util.Locale;
            import java.util.stream.Stream;
            import java.util.zip.ZipEntry;
            import java.util.zip.ZipOutputStream;

            public final class Installer {
                private Installer() {
                }

                public static void doInstall(File gameDir) throws IOException {
                    Path staging = gameDir.toPath();
                    String mc = findGameVersion(staging);
                    String full = mc + "_HD_U_E7";
                    String id = mc + "-OptiFine_HD_U_E7";
                    Path versionDir = staging.resolve("versions").resolve(id);
                    Files.createDirectories(versionDir);
                    String q = String.valueOf((char) 34);
                    String json = "{"
                            + q + "id" + q + ":" + q + id + q + ","
                            + q + "inheritsFrom" + q + ":" + q + mc + q + ","
                            + q + "mainClass" + q + ":" + q
                            + "net.minecraft.launchwrapper.Launch" + q + ","
                            + q + "arguments" + q + ":{" + q + "game" + q + ":["
                            + q + "--tweakClass" + q + "," + q
                            + "optifine.OptiFineTweaker" + q + "]},"
                            + q + "libraries" + q + ":["
                            + "{" + q + "name" + q + ":" + q + "optifine:OptiFine:"
                            + full + q + "},"
                            + "{" + q + "name" + q + ":" + q
                            + "optifine:launchwrapper-of:2.3" + q + "}"
                            + "]}";
                    Files.writeString(versionDir.resolve(id + ".json"), json,
                            StandardCharsets.UTF_8);
                    writeJar(staging.resolve("libraries/optifine/OptiFine/" + full
                            + "/OptiFine-" + full + ".jar"));
                    writeJar(staging.resolve(
                            "libraries/optifine/launchwrapper-of/2.3/launchwrapper-of-2.3.jar"));
                }

                private static String findGameVersion(Path staging) throws IOException {
                    try (Stream<Path> versions = Files.list(staging.resolve("versions"))) {
                        return versions.filter(Files::isDirectory)
                                .map(path -> path.getFileName().toString())
                                .filter(name -> !name.toLowerCase(Locale.ROOT).contains("optifine"))
                                .findFirst()
                                .orElseThrow(() -> new IOException("no base version"));
                    }
                }

                private static void writeJar(Path jar) throws IOException {
                    Files.createDirectories(jar.getParent());
                    try (ZipOutputStream output =
                                 new ZipOutputStream(Files.newOutputStream(jar))) {
                        output.putNextEntry(new ZipEntry("META-INF/mods.toml"));
                        output.write("test".getBytes(StandardCharsets.UTF_8));
                        output.closeEntry();
                    }
                }
            }
            """;

    @Test
    void combinedLegacyForgeAndOptiFineInstallUsesEmbeddedUniversalWithoutRemoteRequest(
            @TempDir Path root) throws Exception {
        Path gameDirectory = root.resolve("game");
        prepareLegacyBaseVersion(gameDirectory);
        byte[] universal = "combo-embedded-universal".getBytes(StandardCharsets.UTF_8);
        byte[] dependency = "combo-dependency".getBytes(StandardCharsets.UTF_8);
        Path fakeOptiFine = buildFakeInstallerJar(root.resolve("fake-optifine"));
        byte[] optiFineInstaller = Files.readAllBytes(fakeOptiFine);

        HttpServer rawServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String baseUrl = "http://127.0.0.1:" + rawServer.getAddress().getPort();
        Path forgeInstaller = buildLegacyForgeInstallerJar(root.resolve("forge-installer"),
                baseUrl, universal);
        byte[] forgeInstallerBytes = Files.readAllBytes(forgeInstaller);
        String forgeInstallerPath = "/forge/forge-1.6.4-9.11.1.965-installer.jar";
        String comboLibPath = "/repo/org/example/combo-lib/1.0/combo-lib-1.0.jar";

        Map<String, byte[]> resources = new ConcurrentHashMap<>();
        resources.put(forgeInstallerPath, forgeInstallerBytes);
        resources.put(forgeInstallerPath + ".sha1",
                (HashVerifier.sha1(forgeInstallerBytes) + "\n").getBytes(StandardCharsets.UTF_8));
        resources.put("/optifine/optifine-installer.jar", optiFineInstaller);
        resources.put(comboLibPath, dependency);
        Map<String, AtomicInteger> counts = new ConcurrentHashMap<>();
        rawServer.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            counts.computeIfAbsent(path, key -> new AtomicInteger()).incrementAndGet();
            byte[] body = resources.get(path);
            if (body == null) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        rawServer.start();

        Set<String> pendingBefore = tempDirectories(".caml-library-pending-");
        Set<String> downloadsBefore = tempDirectories("caml-library-download-");
        try {
            FileDownloader downloader = new FileDownloader(
                    HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build(), 1);
            MetadataService metadata = new MetadataService();
            DownloadSourceProvider sources = DownloadSourceProvider.defaults();
            VersionInstaller versionInstaller = new VersionInstaller(
                    metadata,
                    new VersionManifestService(sources),
                    new DownloadPlanner(sources),
                    new AssetDownloadPlanner(sources),
                    downloader
            );
            JavaLocator javaLocator = new JavaLocator(root.resolve("managed-java"));
            URI manifestUri = URI.create("https://example.invalid/version_manifest_v2.json");
            Path manifestCache = gameDirectory.resolve("cache/version_manifest_v2.json");
            InstallerApprovalService approval = new InstallerApprovalService();
            approval.setApproval(installer -> CompletableFuture.completedFuture(true));
            ExternalLoaderInstaller externalLoaderInstaller = new ExternalLoaderInstaller(
                    versionInstaller, javaLocator, downloader, metadata,
                    manifestUri, manifestCache, approval, sources);
            OptiFineInstaller installer = new OptiFineInstaller(
                    versionInstaller, externalLoaderInstaller, javaLocator, downloader,
                    manifestUri, manifestCache, new OptiFineService(), approval, sources);
            ForgeVersion forge = new ForgeVersion("1.6.4", "9.11.1.965",
                    URI.create(baseUrl + forgeInstallerPath));
            OptiFineVersion optiFine = new OptiFineVersion("1.6.4", "HD_U", "E7",
                    "OptiFine_1.6.4_HD_U_E7.jar", null,
                    URI.create(baseUrl + "/optifine/optifine-installer.jar"));

            InstalledVersion installed = installer.install(
                    "1.6.4", "legacy-combo", forge, optiFine, gameDirectory,
                    DownloadListener.NONE, new DownloadCancellationToken());

            assertEquals("legacy-combo", installed.id());
            assertEquals("1.6.4", installed.manifest().clientJarId());
            assertEquals(gameDirectory.resolve("versions/1.6.4/1.6.4.jar")
                            .toAbsolutePath().normalize(),
                    installed.clientJar().toAbsolutePath().normalize());
            assertTrue(Files.isRegularFile(installed.clientJar()));
            assertTrue(Files.isRegularFile(installed.versionJson()));
            assertArrayEquals(universal, Files.readAllBytes(gameDirectory.resolve(
                    "libraries/net/minecraftforge/minecraftforge/9.11.1.965/"
                            + "minecraftforge-9.11.1.965.jar")));
            assertArrayEquals(dependency, Files.readAllBytes(gameDirectory.resolve(
                    "libraries/org/example/combo-lib/1.0/combo-lib-1.0.jar")));
            assertTrue(Files.isRegularFile(gameDirectory.resolve(
                    "libraries/optifine-forge/OptiFine/1.6.4_HD_U_E7/"
                            + "OptiFine-1.6.4_HD_U_E7.jar")));
            assertTrue(Files.isRegularFile(gameDirectory.resolve(
                    "libraries/optifine-forge/launchwrapper-of/2.3/"
                            + "launchwrapper-of-2.3.jar")));
            JsonObject stored = JsonParser.parseString(
                    Files.readString(installed.versionJson())).getAsJsonObject();
            assertEquals("1.6.4", stored.get("inheritsFrom").getAsString());
            assertEquals("1.6.4", stored.get("jar").getAsString());
            assertEquals("net.minecraft.launchwrapper.Launch",
                    stored.get("mainClass").getAsString());
            assertTrue(stored.get("minecraftArguments").getAsString()
                    .contains("optifine.OptiFineForgeTweaker"));

            assertEquals(0, countContaining(counts, "universal"),
                    "组合安装不得远程请求 universal");
            assertEquals(Set.of(forgeInstallerPath, forgeInstallerPath + ".sha1",
                            "/optifine/optifine-installer.jar", comboLibPath),
                    counts.keySet());
            assertEquals(1, count(counts, comboLibPath));
            assertEquals(1, count(counts, forgeInstallerPath));
            assertEquals(1, count(counts, forgeInstallerPath + ".sha1"));
            assertEquals(1, count(counts, "/optifine/optifine-installer.jar"));
            assertNoTransactionTemporaries(gameDirectory);
            assertEquals(pendingBefore, tempDirectories(".caml-library-pending-"));
            assertEquals(downloadsBefore, tempDirectories("caml-library-download-"));
        } finally {
            rawServer.stop(0);
        }
    }

    private static void prepareLegacyBaseVersion(Path gameDirectory) throws IOException {
        Path base = Files.createDirectories(gameDirectory.resolve("versions/1.6.4"));
        Files.writeString(base.resolve("1.6.4.json"), """
                {
                  "id": "1.6.4",
                  "type": "release",
                  "mainClass": "net.minecraft.client.main.Main",
                  "assetIndex": {"id": "legacy-1.6.4"},
                  "libraries": [{
                    "name": "org.example:vanilla:1.0",
                    "downloads": {"artifact": {
                      "path": "org/example/vanilla/1.0/vanilla-1.0.jar"
                    }}
                  }]
                }
                """, StandardCharsets.UTF_8);
        Files.write(base.resolve("1.6.4.jar"), "base-client".getBytes(StandardCharsets.UTF_8));
        writeBytes(gameDirectory.resolve(
                "libraries/org/example/vanilla/1.0/vanilla-1.0.jar"),
                "vanilla-library".getBytes(StandardCharsets.UTF_8));
        writeBytes(gameDirectory.resolve("assets/indexes/legacy-1.6.4.json"),
                "{\"objects\":{}}".getBytes(StandardCharsets.UTF_8));
    }

    private static Path buildLegacyForgeInstallerJar(Path workspace, String baseUrl,
            byte[] universal) throws IOException {
        String embeddedFile = "minecraftforge-universal-1.6.4-9.11.1.965-v164-pregradle.jar";
        String profile = """
                {
                  "install": {
                    "profileName": "Forge",
                    "target": "1.6.4-Forge9.11.1.965",
                    "path": "net.minecraftforge:minecraftforge:9.11.1.965",
                    "filePath": "%s",
                    "minecraft": "1.6.4"
                  },
                  "versionInfo": {
                    "id": "1.6.4-Forge9.11.1.965",
                    "type": "release",
                    "mainClass": "net.minecraft.launchwrapper.Launch",
                    "minecraftArguments": "--username ${auth_player_name} --tweakClass cpw.mods.fml.common.launcher.FMLTweaker",
                    "libraries": [
                      {"name": "net.minecraftforge:minecraftforge:9.11.1.965", "url": "%s/repo/"},
                      {"name": "org.example:combo-lib:1.0", "url": "%s/repo/"}
                    ]
                  }
                }
                """.formatted(embeddedFile, baseUrl, baseUrl);
        Path installer = workspace.resolve("forge-installer.jar");
        Files.createDirectories(installer.getParent());
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(installer))) {
            writeZipEntry(output, "install_profile.json",
                    profile.getBytes(StandardCharsets.UTF_8));
            writeZipEntry(output, embeddedFile, universal);
        }
        return installer;
    }

    private static Path buildFakeInstallerJar(Path workspace) throws Exception {
        Path source = workspace.resolve("src/optifine/Installer.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, FAKE_OPTIFINE_INSTALLER_SOURCE, StandardCharsets.UTF_8);
        Path classes = Files.createDirectories(workspace.resolve("classes"));
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "组合安装测试需要 JDK 编译器");
        int exitCode = compiler.run(null, null, null,
                "--release", "17", "-d", classes.toString(), source.toString());
        assertEquals(0, exitCode, "假 OptiFine 安装器编译失败");
        Path jar = workspace.resolve("optifine-installer.jar");
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(jar));
             Stream<Path> files = Files.walk(classes)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                writeZipEntry(output,
                        classes.relativize(file).toString().replace('\\', '/'),
                        Files.readAllBytes(file));
            }
        }
        return jar;
    }

    private static void writeZipEntry(ZipOutputStream output, String name, byte[] content)
            throws IOException {
        output.putNextEntry(new ZipEntry(name));
        output.write(content);
        output.closeEntry();
    }

    private static void writeBytes(Path path, byte[] content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.write(path, content);
    }

    private static int count(Map<String, AtomicInteger> counts, String path) {
        AtomicInteger value = counts.get(path);
        return value == null ? 0 : value.get();
    }

    private static int countContaining(Map<String, AtomicInteger> counts, String fragment) {
        return counts.entrySet().stream()
                .filter(entry -> entry.getKey().contains(fragment))
                .mapToInt(entry -> entry.getValue().get())
                .sum();
    }

    private static Set<String> tempDirectories(String prefix) throws IOException {
        Path temp = Path.of(System.getProperty("java.io.tmpdir"));
        if (!Files.isDirectory(temp)) {
            return Set.of();
        }
        try (Stream<Path> paths = Files.list(temp)) {
            return paths.map(path -> path.getFileName().toString())
                    .filter(name -> name.startsWith(prefix))
                    .collect(Collectors.toSet());
        }
    }

    private static void assertNoTransactionTemporaries(Path gameDirectory) throws IOException {
        try (Stream<Path> entries = Files.list(gameDirectory)) {
            assertFalse(entries.anyMatch(path -> {
                String name = path.getFileName().toString();
                return name.startsWith(".caml-forge-install-")
                        || name.startsWith(".caml-optifine-install-")
                        || name.startsWith(".caml-version-install-");
            }));
        }
        Path libraries = gameDirectory.resolve("libraries");
        if (Files.isDirectory(libraries)) {
            try (Stream<Path> entries = Files.list(libraries)) {
                assertFalse(entries.anyMatch(path -> {
                    String name = path.getFileName().toString();
                    return name.startsWith(".caml-library-backup-")
                            || name.startsWith(".caml-library-pending-");
                }));
            }
        }
    }
}
