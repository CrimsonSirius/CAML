package org.chs.camlauncher.backend.mod.source;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModProjectDetail;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CurseForge 文件列表抓取的回归测试：分页、依赖名批量、下载地址和缓存。 */
class CurseForgeFileListTest {
    @Test
    void paginatesFilesWithBoundedPageSize() throws Exception {
        List<Integer> indexes = new ArrayList<>();
        List<Integer> pageSizes = new ArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/mods/1", exchange -> respond(exchange, summary(1, "Paged")));
        server.createContext("/v1/mods/1/files", exchange -> {
            String query = exchange.getRequestURI().getQuery();
            int index = queryInt(query, "index");
            indexes.add(index);
            pageSizes.add(queryInt(query, "pageSize"));
            if (index == 0) {
                respond(exchange, """
                        {"data":[
                        %s,
                        %s
                        ],"pagination":{"index":0,"pageSize":50,"resultCount":2,"totalCount":3}}
                        """.formatted(file(101, "one.jar", ""), file(102, "two.jar", "")));
            } else if (index == 2) {
                respond(exchange, """
                        {"data":[%s],
                        "pagination":{"index":2,"pageSize":50,"resultCount":1,"totalCount":3}}
                        """.formatted(file(103, "three.jar", "")));
            } else {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
            }
        });
        server.start();
        try {
            ModProjectDetail detail = client(server, Duration.ZERO).project("1");

            assertEquals(3, detail.files().size(), "两页文件都应被合并");
            assertEquals(List.of(0, 2), indexes, "翻页偏移应按实际返回条数推进");
            assertEquals(List.of(50, 50), pageSizes, "pageSize 应收敛到官方上限");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void batchesDependencyNameLookups() throws Exception {
        List<Integer> batchSizes = new ArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/mods/2", exchange -> respond(exchange, summary(2, "Batched")));
        server.createContext("/v1/mods/2/files", exchange -> respond(exchange, """
                {"data":[%s],"pagination":{"index":0,"pageSize":50,"resultCount":1,"totalCount":1}}
                """.formatted(fileWithDependencies(201, 150))));
        server.createContext("/v1/mods", exchange -> {
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1);
                exchange.close();
                return;
            }
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            batchSizes.add(json.getAsJsonArray("modIds").size());
            respond(exchange, "{\"data\":[]}");
        });
        server.start();
        try {
            ModProjectDetail detail = client(server, Duration.ZERO).project("2");

            ModFile file = detail.files().getFirst();
            assertEquals(150, file.dependencies().size());
            assertEquals("1000", file.dependencies().getFirst().name(),
                    "依赖名查询失败时应回退为 modId");
            assertEquals(List.of(100, 50), batchSizes, "依赖名必须按 100 个一批查询");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void onlyReplacesLastPathSegmentOfDownloadUrl() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/mods/3", exchange -> respond(exchange, summary(3, "Url")));
        server.createContext("/v1/mods/3/files", exchange -> respond(exchange, """
                {"data":[%s],"pagination":{"index":0,"pageSize":50,"resultCount":1,"totalCount":1}}
                """.formatted(file(301, "a+b.jar", "https://cdn.example/a+b.jar/a+b.jar"))));
        server.start();
        try {
            List<URI> uris = client(server, Duration.ZERO).project("3")
                    .files().getFirst().downloadUris();

            assertTrue(uris.contains(URI.create("https://cdn.example/a+b.jar/a+b.jar")),
                    "原始地址应保留");
            assertTrue(uris.contains(URI.create("https://cdn.example/a+b.jar/a%2Bb.jar")),
                    "只有末段应替换为编码后的文件名");
            assertFalse(uris.contains(URI.create("https://cdn.example/a%2Bb.jar/a%2Bb.jar")),
                    "目录段里的同名文本不应被一起替换");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void padsCdnFallbackFileIdTail() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/mods/4", exchange -> respond(exchange, summary(4, "Cdn")));
        server.createContext("/v1/mods/4/files", exchange -> respond(exchange, """
                {"data":[%s],"pagination":{"index":0,"pageSize":50,"resultCount":1,"totalCount":1}}
                """.formatted(file(1000001, "mod.jar", ""))));
        server.start();
        try {
            List<URI> uris = client(server, Duration.ZERO).project("4")
                    .files().getFirst().downloadUris();

            assertTrue(uris.contains(URI.create(
                            "https://edge.forgecdn.net/files/1000/001/mod.jar")),
                    "CDN 地址的低位必须补足三位");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void cachesProjectDetailWithinTtl() throws Exception {
        AtomicInteger fileRequests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/mods/5", exchange -> respond(exchange, summary(5, "Cached")));
        server.createContext("/v1/mods/5/files", exchange -> {
            fileRequests.incrementAndGet();
            respond(exchange, """
                    {"data":[%s],"pagination":{"index":0,"pageSize":50,"resultCount":1,"totalCount":1}}
                    """.formatted(file(501, "cache.jar", "")));
        });
        server.start();
        try {
            ModSourceClient client = client(server, Duration.ofMinutes(5));
            client.project("5");
            client.project("5");

            assertEquals(1, fileRequests.get(), "TTL 内重复打开详情页不应重复抓取文件列表");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void zeroTtlDisablesProjectCache() throws Exception {
        AtomicInteger fileRequests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/mods/6", exchange -> respond(exchange, summary(6, "NoCache")));
        server.createContext("/v1/mods/6/files", exchange -> {
            fileRequests.incrementAndGet();
            respond(exchange, """
                    {"data":[%s],"pagination":{"index":0,"pageSize":50,"resultCount":1,"totalCount":1}}
                    """.formatted(file(601, "nocache.jar", "")));
        });
        server.start();
        try {
            ModSourceClient client = client(server, Duration.ZERO);
            client.project("6");
            client.project("6");

            assertEquals(2, fileRequests.get(), "TTL=0 时每次都重新抓取");
        } finally {
            server.stop(0);
        }
    }

    private static ModSourceClient client(HttpServer server, Duration ttl) {
        CurseForgeClient client = new CurseForgeClient(
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build(),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/"),
                "test-key");
        return new CachingModSourceClient(client, ttl, 64);
    }

    private static String summary(long id, String name) {
        return """
                {"data":{"id":%d,"name":"%s","slug":"p%d","summary":"",
                "downloadCount":1,"dateModified":"2026-01-01T00:00:00Z",
                "links":{},"authors":[],"categories":[],"latestFilesIndexes":[]}}
                """.formatted(id, name, id);
    }

    private static String file(long id, String fileName, String downloadUrl) {
        return """
                {"id":%d,"modId":1,"displayName":"File %d","fileName":"%s",
                "fileDate":"2026-01-01T00:00:00Z","fileLength":10,"downloadCount":1,
                "downloadUrl":"%s","gameVersions":["1.20.1","Fabric"],
                "hashes":[{"value":"sha1-%d","algo":1}],"dependencies":[]}
                """.formatted(id, id, fileName, downloadUrl, id);
    }

    private static String fileWithDependencies(long fileId, int count) {
        StringBuilder dependencies = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                dependencies.append(',');
            }
            dependencies.append("{\"modId\":").append(1000 + i).append(",\"relationType\":3}");
        }
        return """
                {"id":%d,"modId":1,"displayName":"Many deps","fileName":"many.jar",
                "fileDate":"2026-01-01T00:00:00Z","fileLength":10,"downloadCount":1,
                "downloadUrl":"","gameVersions":["1.20.1","Forge"],
                "hashes":[{"value":"sha1-many","algo":1}],
                "dependencies":[%s]}
                """.formatted(fileId, dependencies);
    }

    private static int queryInt(String query, String key) {
        if (query == null) {
            return -1;
        }
        for (String part : query.split("&")) {
            if (part.startsWith(key + "=")) {
                return Integer.parseInt(part.substring(key.length() + 1));
            }
        }
        return -1;
    }

    private static void respond(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}

