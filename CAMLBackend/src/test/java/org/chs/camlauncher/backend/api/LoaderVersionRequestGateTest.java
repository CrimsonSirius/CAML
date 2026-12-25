package org.chs.camlauncher.backend.api;

import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoaderVersionRequestGateTest {
    @TempDir
    Path tempDirectory;

    @Test
    void belowMinimumVersionsReturnEmptyWithoutHttpRequests() throws Exception {
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requests.add(path);
            byte[] body = path.equals("/fabric-meta/v2/versions/loader/1.14")
                    ? "[{\"loader\":{\"version\":\"0.16.0\",\"stable\":true}}]"
                    .getBytes(StandardCharsets.UTF_8)
                    : "[]".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();

        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data"), tempDirectory.resolve("game")))) {
            backend.start();
            BackendDownloads downloads = backend.downloads();
            downloads.setDownloadSource(DownloadSourceMode.CUSTOM, base);

            assertEquals("0.16.0", downloads.fetchFabricLoaderVersions("1.14")
                    .getFirst().version());
            requests.clear();

            assertTrue(downloads.fetchFabricLoaderVersions("1.13.2").isEmpty());
            assertTrue(downloads.fetchFabricApiVersions("1.13.2").isEmpty());
            assertTrue(downloads.fetchForgeVersions("1.0").isEmpty());
            assertTrue(downloads.fetchForgeVersions("1.1").isEmpty());
            assertTrue(downloads.fetchForgeVersions("1.5.1").isEmpty());
            assertTrue(downloads.fetchNeoForgeVersions("1.20").isEmpty());
            assertTrue(downloads.fetchOptiFineVersions("1.6.4").isEmpty());
            assertTrue(downloads.fetchQuiltLoaderVersions("1.14.3").isEmpty());
            assertTrue(downloads.fetchQuiltApiVersions("1.18.1").isEmpty());
            for (String specialVersion : List.of("1.RV-Pre1", "3D Shareware v1.34")) {
                assertTrue(downloads.fetchFabricLoaderVersions(specialVersion).isEmpty(), specialVersion);
                assertTrue(downloads.fetchFabricApiVersions(specialVersion).isEmpty(), specialVersion);
                assertTrue(downloads.fetchForgeVersions(specialVersion).isEmpty(), specialVersion);
                assertTrue(downloads.fetchNeoForgeVersions(specialVersion).isEmpty(), specialVersion);
                assertTrue(downloads.fetchOptiFineVersions(specialVersion).isEmpty(), specialVersion);
                assertTrue(downloads.fetchQuiltLoaderVersions(specialVersion).isEmpty(), specialVersion);
                assertTrue(downloads.fetchQuiltApiVersions(specialVersion).isEmpty(), specialVersion);
            }
            assertTrue(requests.isEmpty(), () -> "unexpected requests: " + requests);
        } finally {
            server.stop(0);
        }
    }
}
