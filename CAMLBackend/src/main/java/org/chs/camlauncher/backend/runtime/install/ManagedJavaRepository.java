package org.chs.camlauncher.backend.runtime.install;

import org.chs.camlauncher.backend.json.JsonService;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.io.AtomicFiles;
import org.chs.camlauncher.backend.io.ArchiveExtractionGuard;
import org.chs.camlauncher.backend.runtime.locator.JavaLocator;
import org.chs.camlauncher.backend.runtime.locator.ManagedJavaLayout;
import org.chs.camlauncher.backend.runtime.locator.JavaPlatform;
import org.chs.camlauncher.backend.runtime.model.JavaCandidate;
import org.chs.camlauncher.backend.runtime.model.JavaDownloadOption;
import org.chs.camlauncher.backend.runtime.model.JavaRuntime;
import org.chs.camlauncher.backend.system.PlatformInfo;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * CAML 托管的 Java 仓库：<data>/java/<platform>/<name>。
 */
public final class ManagedJavaRepository {
    private static final String MANIFEST_SUFFIX = ".json";

    private final Path root;
    private final JavaLocator javaLocator;
    private final JsonService json = new JsonService();

    public ManagedJavaRepository(Path dataDirectory, JavaLocator javaLocator) {
        this.root = dataDirectory.toAbsolutePath().normalize().resolve("java");
        this.javaLocator = javaLocator;
    }

    private static String sanitize(String value) {
        String sanitized = value == null ? "" : value.trim()
                .replaceAll("[^a-zA-Z0-9._-]+", "-")
                .replaceAll("^-+|-+$", "");
        return sanitized.isBlank() ? "java" : sanitized;
    }

    private static Path findExecutable(Path javaHome) throws IOException {
        boolean windows = PlatformInfo.current().isWindows();
        Path executable = javaHome.resolve("bin").resolve(windows ? "java.exe" : "java");
        if (!Files.isRegularFile(executable)) {
            Path macExecutable = javaHome.resolve("Contents/Home/bin/java");
            if (Files.isRegularFile(macExecutable)) {
                return macExecutable;
            }
            throw new IOException("Java 归档中缺少 bin/java: " + javaHome);
        }
        return executable;
    }

    private static void ensureExecutable(Path javaHome) throws IOException {
        Path bin = javaHome.resolve("bin");
        if (!Files.isDirectory(bin)) {
            bin = javaHome.resolve("Contents/Home/bin");
        }
        if (!Files.isDirectory(bin)) {
            return;
        }
        try (Stream<Path> files = Files.walk(bin)) {
            files.filter(Files::isRegularFile).forEach(path -> {
                try {
                    path.toFile().setExecutable(true, false);
                } catch (RuntimeException ignored) {
                }
            });
        }
    }

    private static Path singleChildDirectory(Path directory) throws IOException {
        try (Stream<Path> children = Files.list(directory)) {
            List<Path> entries = children.toList();
            if (entries.size() == 1 && Files.isDirectory(entries.get(0))) {
                return entries.get(0);
            }
        }
        return null;
    }

    private static void moveChildren(Path source, Path target) throws IOException {
        try (Stream<Path> children = Files.list(source)) {
            for (Path child : children.toList()) {
                AtomicFiles.replace(child, target.resolve(child.getFileName().toString()));
            }
        }
    }

    private static void deleteTree(Path path) {
        if (path == null || !Files.exists(path)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(path)) {
            walk.sorted(Comparator.reverseOrder()).forEach(item -> {
                try {
                    Files.deleteIfExists(item);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    public Path root() {
        return root;
    }

    public Path platformRoot() {
        return root.resolve(JavaPlatform.current().key());
    }

    public Path tempArchivePath(String name, String fileName) throws IOException {
        Path temp = platformRoot().resolve(ManagedJavaLayout.STAGING_DIRECTORY);
        Files.createDirectories(temp);
        String safeFile = fileName == null || fileName.isBlank() ? "java-archive" : fileName;
        return temp.resolve(sanitize(name) + "-" + UUID.randomUUID() + "-"
                + safeFile.replace('/', '_').replace('\\', '_'));
    }

    public JavaCandidate install(JavaDownloadOption option, Path archive, String requestedName,
                                 String checksum) throws IOException {
        try {
            return install(option, archive, requestedName, checksum, new DownloadCancellationToken());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Java 安装被中断", e);
        }
    }

    public JavaCandidate install(JavaDownloadOption option, Path archive, String requestedName,
                                 String checksum, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        DownloadCancellationToken actualToken = token == null
                ? new DownloadCancellationToken()
                : token;
        actualToken.throwIfCancelled();
        String requested = requestedName == null || requestedName.isBlank()
                ? option.distributionId() + "-" + option.majorVersion()
                + "-" + option.packageType().apiValue()
                : requestedName;
        Reservation reservation = reserveName(requested);
        String name = reservation.name();
        Path platformRoot = platformRoot();
        Path target = reservation.target();
        Path extractRoot = platformRoot.resolve(ManagedJavaLayout.STAGING_DIRECTORY)
                .resolve(name + "-extract");
        Files.createDirectories(platformRoot.resolve(ManagedJavaLayout.STAGING_DIRECTORY));
        deleteTree(extractRoot);
        boolean targetCreated = false;
        try {
            JavaArchiveExtractor.extract(
                    archive, extractRoot, option.fileName(), new ArchiveExtractionGuard(), actualToken);
            actualToken.throwIfCancelled();
            Path contentRoot = singleChildDirectory(extractRoot);
            if (contentRoot != null) {
                AtomicFiles.createOnly(contentRoot, target);
                targetCreated = true;
            } else {
                Files.createDirectory(target);
                targetCreated = true;
                moveChildren(extractRoot, target);
            }

            actualToken.throwIfCancelled();
            Path executable = findExecutable(target);
            ensureExecutable(target);
            JavaRuntime runtime = javaLocator.inspect(executable)
                    .orElseThrow(() -> new IOException("无法识别已解压的 Java: " + executable));
            json.write(reservation.manifest(), ManagedJavaManifest.from(option, name, checksum));
            return JavaCandidate.from(runtime, false);
        } catch (IOException | RuntimeException | InterruptedException e) {
            if (targetCreated) {
                deleteTree(target);
            }
            throw e;
        } finally {
            deleteTree(extractRoot);
            deleteQuietly(reservation.marker());
        }
    }

    public List<JavaCandidate> listCandidates() {
        return javaLocator.discoverManagedCandidates(root);
    }

    private Reservation reserveName(String requestedName) throws IOException {
        String base = sanitize(requestedName);
        Path platformRoot = platformRoot();
        Files.createDirectories(platformRoot);
        String candidate = base;
        int index = 2;
        while (true) {
            Path target = platformRoot.resolve(candidate);
            Path manifest = platformRoot.resolve(candidate + MANIFEST_SUFFIX);
            Path marker = platformRoot.resolve("." + candidate + ".installing");
            if (!Files.exists(target) && !Files.exists(manifest)) {
                try {
                    Files.createFile(marker);
                    if (!Files.exists(target) && !Files.exists(manifest)) {
                        return new Reservation(candidate, target, manifest, marker);
                    }
                    deleteQuietly(marker);
                } catch (FileAlreadyExistsException ignored) {
                }
            }
            candidate = base + "-" + index++;
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
        }
    }

    private record Reservation(String name, Path target, Path manifest, Path marker) {
    }
}
