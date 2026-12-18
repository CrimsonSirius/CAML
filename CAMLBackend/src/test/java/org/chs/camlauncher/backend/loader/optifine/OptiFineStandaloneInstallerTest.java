package org.chs.camlauncher.backend.loader.optifine;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadPolicy;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.plan.AssetDownloadPlanner;
import org.chs.camlauncher.backend.download.plan.DownloadPlanner;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.install.VersionInstaller;
import org.chs.camlauncher.backend.loader.ExternalLoaderInstaller;
import org.chs.camlauncher.backend.loader.InstallerApprovalService;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptiFineStandaloneInstallerTest {
    private static final String FAKE_INSTALLER_SOURCE = """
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
                    String full = mc + "_HD_U_I6";
                    String id = mc + "-OptiFine_HD_U_I6";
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
    void installsStandaloneOptiFineThroughOfficialInstallerBridge(@TempDir Path root)
            throws Exception {
        Path gameDirectory = root.resolve("game");
        installBaseVersion(gameDirectory);
        Path existingForgePatch = gameDirectory.resolve(
                "libraries/optifine/OptiFine/1.20.1_HD_U_I6/"
                        + "OptiFine-1.20.1_HD_U_I6.jar");
        Files.createDirectories(existingForgePatch.getParent());
        Files.writeString(existingForgePatch, "old-forge-patch", StandardCharsets.UTF_8);
        Path fakeInstaller = buildFakeInstallerJar(root.resolve("fake-installer"));
        byte[] installerBytes = Files.readAllBytes(fakeInstaller);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/optifine-installer.jar", exchange -> {
            exchange.sendResponseHeaders(200, installerBytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(installerBytes);
            }
        });
        server.start();
        try {
            URI installerUri = URI.create("http://127.0.0.1:"
                    + server.getAddress().getPort() + "/optifine-installer.jar");
            URI manifestUri = URI.create("https://example.invalid/version_manifest_v2.json");
            Path manifestCache = root.resolve("manifest-cache.json");
            DownloadSourceProvider sources = DownloadSourceProvider.defaults();
            FileDownloader fileDownloader = new FileDownloader();
            MetadataService metadata = new MetadataService();
            VersionInstaller versionInstaller = new VersionInstaller(
                    metadata,
                    new VersionManifestService(sources),
                    new DownloadPlanner(sources),
                    new AssetDownloadPlanner(sources),
                    fileDownloader
            );
            JavaLocator javaLocator = new JavaLocator(root.resolve("managed-java"));
            InstallerApprovalService approval = new InstallerApprovalService();
            List<String> approvals = new ArrayList<>();
            approval.setApproval(installer -> {
                approvals.add(installer.loaderName());
                return CompletableFuture.completedFuture(true);
            });
            ExternalLoaderInstaller externalLoaderInstaller = new ExternalLoaderInstaller(
                    versionInstaller, javaLocator, fileDownloader, metadata,
                    manifestUri, manifestCache, approval, sources);
            OptiFineInstaller installer = new OptiFineInstaller(
                    versionInstaller, externalLoaderInstaller, javaLocator, fileDownloader,
                    manifestUri, manifestCache, new OptiFineService(), approval, sources);
            OptiFineVersion optiFineVersion = new OptiFineVersion(
                    "1.20.1", "HD_U", "I6", "OptiFine_1.20.1_HD_U_I6.jar", null, installerUri);

            InstalledVersion installed = installer.installStandalone(
                    "1.20.1", "MyOptiFine", optiFineVersion, gameDirectory,
                    DownloadListener.NONE, new DownloadCancellationToken());

            assertEquals("MyOptiFine", installed.id());
            assertEquals(gameDirectory.toAbsolutePath().normalize()
                            .resolve("versions").resolve("MyOptiFine"),
                    installed.versionDirectory());
            assertTrue(Files.isRegularFile(installed.versionJson()));
            assertTrue(Files.isRegularFile(installed.clientJar()));
            assertTrue(installed.clientJar().endsWith(Path.of("1.20.1", "1.20.1.jar")));

            JsonObject profile = JsonParser.parseString(
                    Files.readString(installed.versionJson(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            assertEquals("MyOptiFine", profile.get("id").getAsString());
            assertEquals("1.20.1", profile.get("inheritsFrom").getAsString());
            assertEquals("net.minecraft.launchwrapper.Launch",
                    profile.get("mainClass").getAsString());
            assertTrue(profile.getAsJsonObject("arguments").getAsJsonArray("game").toString()
                    .contains("optifine.OptiFineTweaker"));
            JsonObject patchLibrary = findLibrary(profile, "optifine:OptiFine:1.20.1_HD_U_I6");
            JsonObject artifact = patchLibrary.getAsJsonObject("downloads")
                    .getAsJsonObject("artifact");
            assertEquals("optifine-standalone/OptiFine/1.20.1_HD_U_I6/"
                            + "OptiFine-1.20.1_HD_U_I6.jar",
                    artifact.get("path").getAsString());
            assertFalse(artifact.has("url"));
            assertTrue(Files.isRegularFile(gameDirectory.resolve(
                    "libraries/optifine-standalone/OptiFine/1.20.1_HD_U_I6/"
                            + "OptiFine-1.20.1_HD_U_I6.jar")));
            assertTrue(Files.isRegularFile(gameDirectory.resolve(
                    "libraries/optifine-standalone/launchwrapper-of/2.3/"
                            + "launchwrapper-of-2.3.jar")));
            assertEquals("old-forge-patch",
                    Files.readString(existingForgePatch, StandardCharsets.UTF_8));
            assertFalse(Files.exists(gameDirectory.resolve(
                    "libraries/optifine/launchwrapper-of/2.3/launchwrapper-of-2.3.jar")));
            assertTrue(Files.isRegularFile(
                    gameDirectory.resolve("versions/1.20.1/1.20.1.json")));
            assertTrue(Files.isRegularFile(
                    gameDirectory.resolve("versions/1.20.1/1.20.1.jar")));
            assertEquals(List.of("OptiFine"), approvals);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void standaloneRejectionStopsBeforeInstallerStarts(@TempDir Path root) throws Exception {
        Path gameDirectory = root.resolve("game");
        installBaseVersion(gameDirectory);
        List<String> approvals = new ArrayList<>();
        InstallerApprovalService approval = new InstallerApprovalService();
        approval.setApproval(installer -> {
            approvals.add(installer.loaderName());
            return CompletableFuture.completedFuture(false);
        });
        OptiFineInstaller installer = newInstaller(root, approval,
                DownloadSourceProvider.defaults());
        OptiFineVersion version = new OptiFineVersion(
                "1.20.1", "HD_U", "I6", "OptiFine_1.20.1_HD_U_I6.jar", null,
                URI.create("http://127.0.0.1:1/optifine-installer.jar"));

        BackendException error = assertThrows(BackendException.class, () ->
                installer.installStandalone("1.20.1", "MyOptiFine", version,
                        gameDirectory, DownloadListener.NONE,
                        new DownloadCancellationToken()));

        assertEquals("loader.installer.unverifiedRejected", error.error().code());
        assertEquals(List.of("OptiFine"), approvals);
        assertFalse(Files.exists(gameDirectory.resolve("versions/MyOptiFine")));
        assertFalse(hasInstallTemporaryDirectory(gameDirectory));
    }

    @Test
    void standaloneActionExceptionCleansTemporaryDirectories(@TempDir Path root) throws Exception {
        Path gameDirectory = root.resolve("game");
        installBaseVersion(gameDirectory);
        Set<String> beforeTemp = optiFineTempDirectories();

        try (FakeInstallerServer server = new FakeInstallerServer(root.resolve("fake-action"))) {
            InstallerApprovalService approval = new InstallerApprovalService();
            approval.setApproval(installer -> CompletableFuture.completedFuture(true));
            OptiFineInstaller installer = newInstaller(root, approval,
                    DownloadSourceProvider.defaults());
            OptiFineVersion version = new OptiFineVersion(
                    "1.20.1", "HD_U", "I6", "OptiFine_1.20.1_HD_U_I6.jar", null,
                    server.uri());
            DownloadListener listener = new DownloadListener() {
                @Override
                public void onProgress(DownloadProgress progress) {
                }

                @Override
                public void onStage(String stage) {
                    if ("optifine.files.merge".equals(stage)) {
                        throw new IllegalStateException("boom");
                    }
                }
            };

            assertThrows(IllegalStateException.class, () ->
                    installer.installStandalone("1.20.1", "MyOptiFine", version,
                            gameDirectory, listener, new DownloadCancellationToken()));
        }

        assertFalse(Files.exists(gameDirectory.resolve("versions/MyOptiFine")));
        assertFalse(hasInstallTemporaryDirectory(gameDirectory));
        assertEquals(beforeTemp, optiFineTempDirectories());
    }

    @Test
    void standaloneInterruptionCleansTemporaryDirectories(@TempDir Path root) throws Exception {
        Path gameDirectory = root.resolve("game");
        installBaseVersion(gameDirectory);
        Set<String> beforeTemp = optiFineTempDirectories();

        try (FakeInstallerServer server = new FakeInstallerServer(root.resolve("fake-interrupt"))) {
            InstallerApprovalService approval = new InstallerApprovalService();
            approval.setApproval(installer -> CompletableFuture.completedFuture(true));
            OptiFineInstaller installer = newInstaller(root, approval,
                    DownloadSourceProvider.defaults());
            OptiFineVersion version = new OptiFineVersion(
                    "1.20.1", "HD_U", "I6", "OptiFine_1.20.1_HD_U_I6.jar", null,
                    server.uri());
            DownloadCancellationToken token = new DownloadCancellationToken();
            DownloadListener listener = new DownloadListener() {
                @Override
                public void onProgress(DownloadProgress progress) {
                }

                @Override
                public void onStage(String stage) {
                    if ("optifine.installer.run".equals(stage)) {
                        token.cancel();
                    }
                }
            };

            assertThrows(InterruptedException.class, () ->
                    installer.installStandalone("1.20.1", "MyOptiFine", version,
                            gameDirectory, listener, token));
        }

        assertFalse(Files.exists(gameDirectory.resolve("versions/MyOptiFine")));
        assertFalse(hasInstallTemporaryDirectory(gameDirectory));
        assertEquals(beforeTemp, optiFineTempDirectories());
    }

    @Test
    void explicitSnapshotStandaloneInstallUsesChosenSource(@TempDir Path root) throws Exception {
        Path gameDirectory = root.resolve("game");
        installBaseVersion(gameDirectory);
        AtomicInteger chosenCalls = new AtomicInteger();
        AtomicInteger wrongCalls = new AtomicInteger();
        InstallerApprovalService approval = new InstallerApprovalService();
        approval.setApproval(installer -> CompletableFuture.completedFuture(true));

        try (FakeInstallerServer server = new FakeInstallerServer(root.resolve("fake-explicit"))) {
            URI original = URI.create("http://127.0.0.1:1/optifine-installer.jar");
            DownloadSource chosenSource = countingSource("chosen", chosenCalls, server.uri());
            DownloadSource wrongSource = countingSource(
                    "wrong", wrongCalls, URI.create("http://127.0.0.1:1/wrong.jar"));
            DownloadSourceProvider wrongProvider = DownloadSourceProvider.ofSources(
                    List.of(wrongSource));
            DownloadTaskSnapshot snapshot = snapshot(chosenSource);
            OptiFineInstaller installer = newInstaller(root, approval, wrongProvider);
            OptiFineVersion version = new OptiFineVersion(
                    "1.20.1", "HD_U", "I6", "OptiFine_1.20.1_HD_U_I6.jar", null, original);

            InstalledVersion installed = installer.installStandalone(
                    "1.20.1", "ExplicitOptiFine", version, gameDirectory, snapshot,
                    DownloadListener.NONE, new DownloadCancellationToken());

            assertEquals("ExplicitOptiFine", installed.id());
            assertTrue(Files.isRegularFile(installed.versionJson()));
            assertTrue(Files.isRegularFile(gameDirectory.resolve(
                    "libraries/optifine-standalone/OptiFine/1.20.1_HD_U_I6/"
                            + "OptiFine-1.20.1_HD_U_I6.jar")));
            assertTrue(chosenCalls.get() > 0);
            assertEquals(0, wrongCalls.get());
        }
    }

    @Test
    void explicitSnapshotStandaloneRejectionStopsBeforeDownload(@TempDir Path root)
            throws Exception {
        Path gameDirectory = root.resolve("game");
        installBaseVersion(gameDirectory);
        AtomicInteger chosenCalls = new AtomicInteger();
        AtomicInteger wrongCalls = new AtomicInteger();
        InstallerApprovalService approval = new InstallerApprovalService();
        approval.setApproval(installer -> CompletableFuture.completedFuture(false));
        URI original = URI.create("http://127.0.0.1:1/optifine-installer.jar");
        DownloadSource chosenSource = countingSource("chosen", chosenCalls, original);
        DownloadSource wrongSource = countingSource(
                "wrong", wrongCalls, URI.create("http://127.0.0.1:1/wrong.jar"));
        DownloadSourceProvider wrongProvider = DownloadSourceProvider.ofSources(
                List.of(wrongSource));
        OptiFineInstaller installer = newInstaller(root, approval, wrongProvider);
        OptiFineVersion version = new OptiFineVersion(
                "1.20.1", "HD_U", "I6", "OptiFine_1.20.1_HD_U_I6.jar", null, original);

        BackendException error = assertThrows(BackendException.class, () ->
                installer.installStandalone(
                        "1.20.1", "RejectedExplicit", version, gameDirectory,
                        snapshot(chosenSource), DownloadListener.NONE,
                        new DownloadCancellationToken()));

        assertEquals("loader.installer.unverifiedRejected", error.error().code());
        assertFalse(Files.exists(gameDirectory.resolve("versions/RejectedExplicit")));
        assertFalse(hasInstallTemporaryDirectory(gameDirectory));
        assertEquals(0, chosenCalls.get());
        assertEquals(0, wrongCalls.get());
    }

    @Test
    void explicitSnapshotStandaloneCancellationCleansTemporaryDirectories(@TempDir Path root)
            throws Exception {
        Path gameDirectory = root.resolve("game");
        installBaseVersion(gameDirectory);
        AtomicInteger chosenCalls = new AtomicInteger();
        AtomicInteger wrongCalls = new AtomicInteger();
        Set<String> beforeTemp = optiFineTempDirectories();

        try (FakeInstallerServer server = new FakeInstallerServer(root.resolve("fake-cancel"))) {
            InstallerApprovalService approval = new InstallerApprovalService();
            approval.setApproval(installer -> CompletableFuture.completedFuture(true));
            DownloadSource chosenSource = countingSource(
                    "chosen", chosenCalls, server.uri());
            DownloadSource wrongSource = countingSource(
                    "wrong", wrongCalls, URI.create("http://127.0.0.1:1/wrong.jar"));
            DownloadSourceProvider wrongProvider = DownloadSourceProvider.ofSources(
                    List.of(wrongSource));
            OptiFineInstaller installer = newInstaller(root, approval, wrongProvider);
            OptiFineVersion version = new OptiFineVersion(
                    "1.20.1", "HD_U", "I6", "OptiFine_1.20.1_HD_U_I6.jar", null,
                    URI.create("http://127.0.0.1:1/optifine-installer.jar"));
            DownloadCancellationToken token = new DownloadCancellationToken();
            DownloadListener listener = new DownloadListener() {
                @Override
                public void onProgress(DownloadProgress progress) {
                }

                @Override
                public void onStage(String stage) {
                    if ("optifine.installer.run".equals(stage)) {
                        token.cancel();
                    }
                }
            };

            assertThrows(InterruptedException.class, () ->
                    installer.installStandalone(
                            "1.20.1", "CancelledExplicit", version, gameDirectory,
                            snapshot(chosenSource), listener, token));

            assertFalse(Files.exists(gameDirectory.resolve("versions/CancelledExplicit")));
            assertFalse(hasInstallTemporaryDirectory(gameDirectory));
            assertEquals(beforeTemp, optiFineTempDirectories());
            assertTrue(chosenCalls.get() > 0);
            assertEquals(0, wrongCalls.get());
        }
    }

    private static void installBaseVersion(Path gameDirectory) throws IOException {
        Path versionDirectory = Files.createDirectories(
                gameDirectory.resolve("versions/1.20.1"));
        Files.writeString(versionDirectory.resolve("1.20.1.json"), """
                {
                  "id": "1.20.1",
                  "type": "release",
                  "mainClass": "net.minecraft.client.main.Main",
                  "libraries": []
                }
                """, StandardCharsets.UTF_8);
        Files.write(versionDirectory.resolve("1.20.1.jar"),
                "base-client".getBytes(StandardCharsets.UTF_8));
    }

    private static OptiFineInstaller newInstaller(Path root, InstallerApprovalService approval,
            DownloadSourceProvider sources) {
        FileDownloader fileDownloader = new FileDownloader();
        MetadataService metadata = new MetadataService();
        VersionInstaller versionInstaller = new VersionInstaller(
                metadata,
                new VersionManifestService(sources),
                new DownloadPlanner(sources),
                new AssetDownloadPlanner(sources),
                fileDownloader
        );
        JavaLocator javaLocator = new JavaLocator(root.resolve("managed-java"));
        URI manifestUri = URI.create("https://example.invalid/version_manifest_v2.json");
        Path manifestCache = root.resolve("manifest-cache.json");
        ExternalLoaderInstaller externalLoaderInstaller = new ExternalLoaderInstaller(
                versionInstaller, javaLocator, fileDownloader, metadata,
                manifestUri, manifestCache, approval, sources);
        return new OptiFineInstaller(
                versionInstaller, externalLoaderInstaller, javaLocator, fileDownloader,
                manifestUri, manifestCache, new OptiFineService(), approval, sources);
    }

    private static DownloadTaskSnapshot snapshot(DownloadSource chosenSource) {
        return DownloadTaskSnapshot.of(
                DownloadPolicy.defaults().withConcurrency(2),
                DownloadSourceSnapshot.of(
                        DownloadSourceMode.OFFICIAL, "", List.of(chosenSource)),
                0
        );
    }

    private static DownloadSource countingSource(
            String name, AtomicInteger calls, URI candidate) {
        return new DownloadSource() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public List<URI> candidates(URI original) {
                calls.incrementAndGet();
                return List.of(candidate);
            }
        };
    }

    private static boolean hasInstallTemporaryDirectory(Path gameDirectory) throws IOException {
        try (Stream<Path> paths = Files.walk(gameDirectory, 2)) {
            return paths.anyMatch(path -> {
                String name = path.getFileName().toString();
                return name.startsWith(".caml-optifine-install-")
                        || name.startsWith(".caml-version-install-");
            });
        }
    }

    private static Set<String> optiFineTempDirectories() throws IOException {
        Path temp = Path.of(System.getProperty("java.io.tmpdir"));
        if (!Files.isDirectory(temp)) {
            return Set.of();
        }
        try (Stream<Path> paths = Files.list(temp)) {
            return paths.map(path -> path.getFileName().toString())
                    .filter(name -> name.startsWith("caml-optifine-"))
                    .collect(Collectors.toCollection(HashSet::new));
        }
    }

    private static final class FakeInstallerServer implements AutoCloseable {
        private final HttpServer server;
        private final URI uri;

        private FakeInstallerServer(Path workspace) throws Exception {
            Path fakeInstaller = buildFakeInstallerJar(workspace);
            byte[] installerBytes = Files.readAllBytes(fakeInstaller);
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/optifine-installer.jar", exchange -> {
                exchange.sendResponseHeaders(200, installerBytes.length);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(installerBytes);
                }
            });
            server.start();
            uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/optifine-installer.jar");
        }

        private URI uri() {
            return uri;
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    private static Path buildFakeInstallerJar(Path workspace) throws Exception {
        Path source = workspace.resolve("src/optifine/Installer.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, FAKE_INSTALLER_SOURCE, StandardCharsets.UTF_8);
        Path classes = Files.createDirectories(workspace.resolve("classes"));
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "独立安装测试需要 JDK 编译器");
        int exitCode = compiler.run(null, null, null,
                "--release", "17", "-d", classes.toString(), source.toString());
        assertEquals(0, exitCode, "假 OptiFine 安装器编译失败");
        Path jar = workspace.resolve("optifine-installer.jar");
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(jar));
             Stream<Path> files = Files.walk(classes)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                output.putNextEntry(new ZipEntry(
                        classes.relativize(file).toString().replace('\\', '/')));
                output.write(Files.readAllBytes(file));
                output.closeEntry();
            }
        }
        return jar;
    }

    private static JsonObject findLibrary(JsonObject profile, String name) {
        for (var element : profile.getAsJsonArray("libraries")) {
            JsonObject library = element.getAsJsonObject();
            if (name.equals(library.get("name").getAsString())) {
                return library;
            }
        }
        throw new AssertionError("缺少库: " + name);
    }
}
