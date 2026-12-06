package org.chs.camlauncher.backend.update;

import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.json.JsonService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UpdateServiceTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @TempDir
    Path tempDirectory;

    @Test
    void fetchesLatestReleaseAndUsesCacheWithinTwentyFourHours() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<String> body = new AtomicReference<>(releaseJson("v1.1.0"));
        HttpServer server = server(200, body, requests);
        try {
            Path cache = tempDirectory.resolve("cache/update.json");
            UpdateService first = service(server, cache, NOW, "1.0.0");
            UpdateCheckResult result = first.checkForUpdate();

            assertEquals(UpdateCheckResult.Status.UPDATE_AVAILABLE, result.status());
            assertEquals("1.1.0", result.latestVersion());
            assertEquals(1, requests.get());

            UpdateService cached = service(server, cache, NOW.plusSeconds(60 * 60), "1.0.0");
            UpdateCheckResult cachedResult = cached.checkForUpdate();
            assertEquals(UpdateCheckResult.Status.UPDATE_AVAILABLE, cachedResult.status());
            assertEquals(1, requests.get(), "24 小时内应直接使用缓存");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void refreshesCacheAfterTwentyFourHours() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<String> body = new AtomicReference<>(releaseJson("v1.1.0"));
        HttpServer server = server(200, body, requests);
        try {
            Path cache = tempDirectory.resolve("cache/update.json");
            service(server, cache, NOW, "1.0.0").checkForUpdate();

            body.set(releaseJson("v1.2.0"));
            UpdateCheckResult result = service(server, cache,
                    NOW.plusSeconds(25 * 60 * 60), "1.0.0").checkForUpdate();

            assertEquals("1.2.0", result.latestVersion());
            assertEquals(2, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void reportsNoReleaseWithoutWritingCache() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server(404, new AtomicReference<>("{}"), requests);
        try {
            Path cache = tempDirectory.resolve("cache/update.json");
            BackendException failure = assertThrows(BackendException.class,
                    () -> service(server, cache, NOW, "1.0.0").checkForUpdate());

            assertEquals("update.error.noRelease", failure.error().code());
            assertFalse(Files.exists(cache));
            assertEquals(1, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsMalformedReleaseResponse() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server(200, new AtomicReference<>("{}"), requests);
        try {
            BackendException failure = assertThrows(BackendException.class,
                    () -> service(server, tempDirectory.resolve("update.json"), NOW, "1.0.0")
                            .checkForUpdate());
            assertEquals("network.responseInvalid", failure.error().code());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void comparesNumericVersionsAndTreatsDevelopmentBuildAsOutdated() {
        assertEquals(UpdateCheckResult.Status.UPDATE_AVAILABLE,
                UpdateService.compare("1.9.0", "1.10.0"));
        assertEquals(UpdateCheckResult.Status.UP_TO_DATE,
                UpdateService.compare("1.10.0", "v1.10.0"));
        assertEquals(UpdateCheckResult.Status.UP_TO_DATE,
                UpdateService.compare("1.10", "1.10.0"), "少写一段按 0 补齐");
        assertEquals(UpdateCheckResult.Status.UPDATE_AVAILABLE,
                UpdateService.compare("dev", "1.0.0"));
        assertThrows(IllegalArgumentException.class,
                () -> UpdateService.compare("1.0.0", "dev"), "最新版本不可比较属于上游数据异常");
    }

    @Test
    void skipsCheckWhenVersionComesFromDiagnosticOverride() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server(200, new AtomicReference<>(releaseJson("v1.1.0")), requests);
        try {
            Path cache = tempDirectory.resolve("cache/update.json");
            UpdateCheckResult result = new UpdateService(
                    uri(server), cache, new JsonService(), HttpClient.newHttpClient(),
                    Clock.fixed(NOW, ZoneOffset.UTC), "9.9.9", true).checkForUpdate();

            assertEquals(UpdateCheckResult.Status.SKIPPED, result.status());
            assertEquals("9.9.9", result.currentVersion());
            assertEquals("9.9.9", result.latestVersion());
            assertEquals(0, requests.get(), "诊断覆盖时不应发起网络请求");
            assertFalse(Files.exists(cache), "跳过时不应写缓存");
        } finally {
            server.stop(0);
        }
    }

    private static UpdateService service(HttpServer server, Path cache, Instant now,
                                         String currentVersion) {
        return new UpdateService(
                uri(server), cache, new JsonService(), HttpClient.newHttpClient(),
                Clock.fixed(now, ZoneOffset.UTC), currentVersion);
    }

    private static HttpServer server(int status, AtomicReference<String> body,
                                     AtomicInteger requests) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/releases/latest", exchange -> {
            requests.incrementAndGet();
            byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (var output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        });
        server.start();
        return server;
    }

    private static URI uri(HttpServer server) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort()
                + "/releases/latest");
    }

    private static String releaseJson(String tag) {
        return "{\"tag_name\":\"" + tag + "\"}";
    }
}
