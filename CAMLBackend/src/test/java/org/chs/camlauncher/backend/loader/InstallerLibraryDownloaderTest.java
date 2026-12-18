package org.chs.camlauncher.backend.loader;

import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.source.DownloadSource;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 校验 installer 依赖库下载在永久失败时会退出，而不是无限重试。
 *
 * <p>历史实现使用 {@code while (true)}，遇到永久失效的坐标会让安装任务永远停在进度页。
 * 这里用一个始终返回 500 的本地服务器复现该场景，要求下载在有限轮次后抛出
 * {@code loader.libraries.downloadFailed}。</p>
 */
class InstallerLibraryDownloaderTest {
    @TempDir
    Path directory;

    @Test
    void givesUpAfterBoundedRetryRounds() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/lib.jar", exchange -> {
            // 模拟永久失效的坐标：每次都失败。
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.start();

        try {
            String libraryUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/lib.jar";
            Path installer = createInstallerJar(libraryUrl);
            Path staging = Files.createDirectories(directory.resolve("staging"));
            int maxRounds = 3;

            assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
                try (InstallerArchive archive =
                             new InstallerArchive(installer, new MetadataService())) {
                    InstallerLibraryDownloader downloader = new InstallerLibraryDownloader(
                            new FileDownloader(client(), 1),
                            Duration.ZERO,
                            1,
                            List.of(),
                            archive,
                            maxRounds
                    );
                    BackendException failure = assertThrows(BackendException.class,
                            () -> downloader.download(
                                    "Forge", staging, DownloadListener.NONE,
                                    new DownloadCancellationToken()));

                    assertEquals("loader.libraries.downloadFailed", failure.error().code());
                    assertEquals(List.of("Forge", Integer.toString(maxRounds)),
                            failure.error().args());
                }
            });
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsNegativeRetryRounds() throws Exception {
        Path installer = createInstallerJar("https://example.com/lib.jar");
        try (InstallerArchive archive = new InstallerArchive(installer, new MetadataService())) {
            assertThrows(IllegalArgumentException.class, () -> new InstallerLibraryDownloader(
                    new FileDownloader(client(), 1),
                    Duration.ZERO,
                    1,
                    List.of(),
                    archive,
                    -1
            ));
        }
    }

    @Test
    void skipsInstallersWithoutDownloadableLibraries() throws Exception {
        Path installer = createInstallerJar(null);
        Path staging = Files.createDirectories(directory.resolve("empty-staging"));
        try (InstallerArchive archive = new InstallerArchive(installer, new MetadataService())) {
            // 没有库可下载时立即返回：即使重试轮次为 0 也不会抛错。
            new InstallerLibraryDownloader(
                    new FileDownloader(client(), 1),
                    Duration.ZERO,
                    1,
                    List.of(),
                    archive,
                    0
            ).download("Forge", staging, DownloadListener.NONE, new DownloadCancellationToken());
            assertTrue(Files.isDirectory(staging));
        }
    }

    @Test
    void retriesWithExplicitSourceSnapshot() throws Exception {
        byte[] libraryBytes = "explicit-source-library".getBytes(StandardCharsets.UTF_8);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/lib.jar", exchange -> {
            if (requests.incrementAndGet() <= 1) {
                exchange.sendResponseHeaders(500, -1);
                exchange.close();
                return;
            }
            exchange.sendResponseHeaders(200, libraryBytes.length);
            try (var output = exchange.getResponseBody()) {
                output.write(libraryBytes);
            }
        });
        server.start();
        try {
            String libraryUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/lib.jar";
            Path installer = createInstallerJar(libraryUrl);
            Path staging = Files.createDirectories(directory.resolve("explicit-staging"));
            DownloadSourceSnapshot snapshot = DownloadSourceSnapshot.of(
                    DownloadSourceMode.OFFICIAL,
                    "",
                    List.of(new DownloadSource() {
                        @Override
                        public String name() {
                            return "chosen";
                        }

                        @Override
                        public List<java.net.URI> candidates(java.net.URI original) {
                            return List.of(original);
                        }
                    })
            );
            try (InstallerArchive archive = new InstallerArchive(installer, new MetadataService())) {
                new InstallerLibraryDownloader(
                        new FileDownloader(client(), 1),
                        Duration.ZERO,
                        1,
                        snapshot,
                        archive,
                        2
                ).download("Forge", staging, DownloadListener.NONE,
                        new DownloadCancellationToken());
            }

            assertTrue(Files.isRegularFile(staging.resolve(
                    "libraries/com/example/lib/1.0/lib-1.0.jar")));
            assertTrue(requests.get() >= 2);
        } finally {
            server.stop(0);
        }
    }

    private static HttpClient client() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_2)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    private static Path createInstallerJar(String libraryUrl) throws IOException {
        Path installer = Files.createTempFile("caml-installer-", ".jar");
        String libraries = libraryUrl == null
                ? "[]"
                : """
                        [
                          {
                            "name": "com.example:lib:1.0",
                            "downloads": {
                              "artifact": {
                                "path": "com/example/lib/1.0/lib-1.0.jar",
                                "url": "%s"
                              }
                            }
                          }
                        ]
                        """.formatted(libraryUrl);
        String versionJson = """
                {
                  "id": "1.20.1-forge-test",
                  "mainClass": "cpw.mods.bootstraplauncher.BootstrapLauncher",
                  "libraries": %s
                }
                """.formatted(libraries);

        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(installer))) {
            output.putNextEntry(new JarEntry("version.json"));
            output.write(versionJson.getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
        return installer;
    }
}

