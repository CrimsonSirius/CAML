package org.chs.camlauncher.backend.loader.optifine;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadStage;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.loader.ExternalInstallerProcess;
import org.chs.camlauncher.backend.loader.InstallerArtifact;
import org.chs.camlauncher.backend.loader.InstallerDownloader;
import org.chs.camlauncher.backend.loader.LoaderInstallFiles;
import org.chs.camlauncher.backend.runtime.advisor.JavaRuntimeSelector;
import org.chs.camlauncher.backend.runtime.advisor.JavaVersionAdvisor;
import org.chs.camlauncher.backend.runtime.locator.JavaLocator;
import org.chs.camlauncher.backend.runtime.model.JavaRequirement;
import org.chs.camlauncher.backend.runtime.model.JavaRuntime;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

/**
 * 下载并运行 OptiFine 官方安装器，管理临时目录和 Java 17+ 工具运行时。
 */
final class OptiFineInstallerRunner {
    private static final Logger LOGGER = LogManager.getLogger(OptiFineInstallerRunner.class);
    private static final String OPTIFINE_BRIDGE_CLASS =
            "org.chs.camlauncher.backend.loader.optifine.OptiFineInstallerBridge";
    private static final long INSTALL_TIMEOUT_MINUTES = 20;
    private static final int INSTALL_ATTEMPTS = 2;
    static final int MIN_INSTALLER_JAVA_VERSION = 17;

    private final JavaLocator javaLocator;
    private final FileDownloader fileDownloader;
    private final DownloadSourceProvider sourceProvider;

    OptiFineInstallerRunner(JavaLocator javaLocator, FileDownloader fileDownloader,
                            DownloadSourceProvider sourceProvider) {
        this.javaLocator = Objects.requireNonNull(javaLocator, "javaLocator");
        this.fileDownloader = Objects.requireNonNull(fileDownloader, "fileDownloader");
        this.sourceProvider = Objects.requireNonNull(sourceProvider, "sourceProvider");
    }

    static Optional<JavaRuntime> selectInstallerJava(Collection<JavaRuntime> runtimes,
            JavaRequirement requirement, JavaVersionAdvisor.Assessment assessment) {
        Objects.requireNonNull(runtimes, "runtimes");
        Objects.requireNonNull(requirement, "requirement");
        Objects.requireNonNull(assessment, "assessment");
        List<JavaRuntime> compatibleTools = runtimes.stream()
                .filter(runtime -> runtime.majorVersion() >= MIN_INSTALLER_JAVA_VERSION)
                .toList();
        return JavaRuntimeSelector.selectBest(compatibleTools, requirement, assessment)
                .or(() -> JavaRuntimeSelector.selectClosest(compatibleTools, requirement));
    }

    GeneratedOptiFine generate(InstalledVersion base, String gameVersion, URI installerUri,
            DownloadListener listener, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        return generate(base, gameVersion, installerUri, sourceProvider.snapshot(),
                listener, token);
    }

    GeneratedOptiFine generate(InstalledVersion base, String gameVersion, URI installerUri,
            DownloadSourceSnapshot sources, DownloadListener listener,
            DownloadCancellationToken token)
            throws IOException, InterruptedException {
        Objects.requireNonNull(base, "base");
        Objects.requireNonNull(gameVersion, "gameVersion");
        Objects.requireNonNull(installerUri, "installerUri");
        Objects.requireNonNull(sources, "sources");
        Objects.requireNonNull(token, "token");
        token.throwIfCancelled();

        JavaRuntime java = selectInstallerJava(base);
        Path installerDirectory = Files.createTempDirectory("caml-optifine-");
        try {
            Path installer = installerDirectory.resolve("installer.jar");
            InstallerDownloader.download(
                    new InstallerArtifact("OptiFine", installerUri, null,
                            OptiFineInstallerRunner::validateInstallerArchive),
                    installer,
                    "optifine.installer.download",
                    null,
                    fileDownloader,
                    sources,
                    listener,
                    token
            );
            token.throwIfCancelled();
            DownloadListener.notifyStage(listener, DownloadStage.of("optifine.installer.run"));
            return runInstallerAttempts(base, gameVersion, java, installer, token);
        } finally {
            LoaderInstallFiles.deleteRecursively(installerDirectory);
        }
    }

    private JavaRuntime selectInstallerJava(InstalledVersion base) throws IOException {
        JavaRequirement requirement = JavaRequirement.from(base.manifest());
        JavaVersionAdvisor.Assessment assessment = JavaVersionAdvisor.assess(base.manifest());
        return selectInstallerJava(javaLocator.discoverForTools(), requirement, assessment)
                .orElseThrow(() -> new IOException(
                        "找不到可用于运行 OptiFine 安装器的 Java "
                                + MIN_INSTALLER_JAVA_VERSION + "+ 运行时"));
    }

    private GeneratedOptiFine runInstallerAttempts(InstalledVersion base, String gameVersion,
            JavaRuntime java, Path installer, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        IOException lastFailure = null;
        for (int attempt = 0; attempt < INSTALL_ATTEMPTS; attempt++) {
            token.throwIfCancelled();
            Path candidate = Files.createTempDirectory(
                    base.gameDirectory(), ".caml-optifine-install-");
            boolean keepCandidate = false;
            try {
                LoaderInstallFiles.prepareStaging(candidate, gameVersion, base);
                runInstaller(java, installer, candidate, token);
                GeneratedOptiFine generated = findGeneratedVersion(candidate, gameVersion);
                keepCandidate = true;
                return generated;
            } catch (IOException e) {
                lastFailure = e;
                if (attempt + 1 < INSTALL_ATTEMPTS) {
                    LOGGER.warn("OptiFine 安装器第 {} 次尝试失败，将使用全新 staging 重试",
                            attempt + 1, e);
                }
            } finally {
                if (!keepCandidate) {
                    LoaderInstallFiles.deleteRecursively(candidate);
                }
            }
        }
        throw lastFailure == null
                ? new IOException("OptiFine 安装器多次尝试后仍未生成版本 JSON")
                : lastFailure;
    }

    private static GeneratedOptiFine findGeneratedVersion(Path staging, String gameVersion)
            throws IOException {
        Path versions = staging.resolve("versions");
        if (Files.isDirectory(versions)) {
            try (Stream<Path> directories = Files.list(versions)) {
                for (Path directory : directories.filter(Files::isDirectory)
                        .sorted(Comparator.comparing(Path::toString)).toList()) {
                    Path jsonFile = directory.resolve(directory.getFileName() + ".json");
                    if (!Files.isRegularFile(jsonFile)) {
                        continue;
                    }
                    JsonObject json;
                    try {
                        json = parseJson(jsonFile);
                    } catch (RuntimeException e) {
                        throw new IOException("OptiFine 安装器生成的版本 JSON 无法解析: "
                                + jsonFile, e);
                    }
                    String id = json.has("id") ? json.get("id").getAsString() : "";
                    if (!id.equals(gameVersion)
                            && id.toLowerCase(Locale.ROOT).contains("optifine")) {
                        return new GeneratedOptiFine(staging, json);
                    }
                }
            }
        }
        throw new IOException("OptiFine 安装器没有生成版本 JSON");
    }

    private static JsonObject parseJson(Path file) throws IOException {
        return JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                .getAsJsonObject();
    }

    private static void validateInstallerArchive(Path installer) throws IOException {
        try (ZipFile zip = new ZipFile(installer.toFile())) {
            if (zip.getEntry("optifine/Installer.class") == null) {
                throw new IOException("OptiFine installer 缺少 optifine/Installer.class: " + installer);
            }
        }
    }

    private static void runInstaller(JavaRuntime java, Path installer, Path staging,
                                     DownloadCancellationToken token)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        Path bridgeDirectory = extractBridgeClass();
        try {
            command.add(java.executable().toString());
            command.add("-Djava.awt.headless=true");
            command.add("-cp");
            command.add(bridgeDirectory.toString());
            command.add(OPTIFINE_BRIDGE_CLASS);
            command.add(installer.toString());
            command.add(staging.toString());

            ExternalInstallerProcess.runCommand(
                    command,
                    staging,
                    "caml-optifine-installer",
                    "OptiFine",
                    TimeUnit.MINUTES.toNanos(INSTALL_TIMEOUT_MINUTES),
                    token
            );
        } finally {
            LoaderInstallFiles.deleteRecursively(bridgeDirectory);
        }
    }

    private static Path extractBridgeClass() throws IOException {
        String relativePath = OPTIFINE_BRIDGE_CLASS.replace('.', '/') + ".class";
        String resourcePath = "/optifine-bridge/" + relativePath;
        Path directory = Files.createTempDirectory("caml-optifine-bridge-");
        Path classFile = directory.resolve(relativePath);
        try (InputStream input = OptiFineInstallerRunner.class.getResourceAsStream(resourcePath)) {
            if (input == null) {
                throw new IOException("找不到 OptiFine 安装桥类: " + resourcePath);
            }
            Files.createDirectories(classFile.getParent());
            Files.copy(input, classFile);
            return directory;
        } catch (IOException | RuntimeException e) {
            LoaderInstallFiles.deleteRecursively(directory);
            throw e;
        }
    }

    /** 官方安装器生成的临时结果；关闭时清理 staging。 */
    static final class GeneratedOptiFine implements AutoCloseable {
        private final Path stagingDirectory;
        private final JsonObject profile;

        GeneratedOptiFine(Path stagingDirectory, JsonObject profile) {
            this.stagingDirectory = Objects.requireNonNull(stagingDirectory, "stagingDirectory");
            this.profile = Objects.requireNonNull(profile, "profile");
        }

        Path librariesDirectory() {
            return stagingDirectory.resolve("libraries");
        }

        JsonObject profile() {
            return profile.deepCopy();
        }

        @Override
        public void close() {
            LoaderInstallFiles.deleteRecursively(stagingDirectory);
        }
    }
}
