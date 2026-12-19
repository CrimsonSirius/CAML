package org.chs.camlauncher.backend.download.source;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.download.RetryPolicy;
import org.chs.camlauncher.backend.error.BackendException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SourceAwareHttpClientTest {
    @Test
    void fallsBackWhenParsedJsonIsEmptyOrInvalid() throws Exception {
        HttpServer emptyServer = server("[]");
        HttpServer invalidServer = server("{");
        HttpServer dataServer = server("[\"ok\"]");

        try {
            SourceAwareHttpClient client = new SourceAwareHttpClient(HttpClient.newHttpClient());
            client.setSources(List.of(
                    rewriteTo(emptyServer),
                    rewriteTo(invalidServer),
                    rewriteTo(dataServer)
            ));

            Optional<List<String>> result = client.getParsedText(
                    URI.create("https://example.invalid/list"),
                    Duration.ofSeconds(5),
                    "application/json",
                    SourceAwareHttpClientTest::parseStrings
            );

            assertTrue(result.isPresent());
            assertEquals(List.of("ok"), result.orElseThrow());
        } finally {
            emptyServer.stop(0);
            invalidServer.stop(0);
            dataServer.stop(0);
        }
    }

    @Test
    void freezesCandidatesBeforeParsingWhenSourceChangesDuringRequest() throws Exception {
        CountDownLatch a1Entered = new CountDownLatch(1);
        CountDownLatch switchDone = new CountDownLatch(1);
        try (LocalServer server = new LocalServer()) {
            server.on("/a1", exchange -> {
                a1Entered.countDown();
                try {
                    if (!switchDone.await(5, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting for source switch");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted", e);
                }
                respond(exchange, 200, "[]".getBytes(StandardCharsets.UTF_8));
            });
            server.text("/a2", 200, "[\"ok\"]");
            server.text("/b1", 200, "[\"b\"]");
            server.text("/original", 200, "[]");

            URI original = server.uri("/original");
            DownloadSourceProvider provider = DownloadSourceProvider.ofSources(List.of(
                    candidatesSource("A", server.uri("/a1"), server.uri("/a2"))));
            DownloadSource sourceB = candidatesSource("B", server.uri("/b1"));
            SourceAwareHttpClient client = new SourceAwareHttpClient(
                    HttpClient.newHttpClient(), provider);

            CompletableFuture<Optional<List<String>>> future = CompletableFuture.supplyAsync(() -> {
                try {
                    return client.getParsedText(
                            original, Duration.ofSeconds(5), "application/json",
                            SourceAwareHttpClientTest::parseStrings);
                } catch (Exception e) {
                    throw new CompletionException(e);
                }
            });

            try {
                assertTrue(a1Entered.await(5, TimeUnit.SECONDS));
                provider.replaceSources(List.of(sourceB));
                switchDone.countDown();
                assertEquals(Optional.of(List.of("ok")), future.get(10, TimeUnit.SECONDS));
            } finally {
                switchDone.countDown();
                future.cancel(true);
            }

            assertEquals(List.of("/a1", "/a2"), server.paths());

            Optional<List<String>> afterSwitch = client.getParsedText(
                    original, Duration.ofSeconds(5), "application/json",
                    SourceAwareHttpClientTest::parseStrings);
            assertEquals(Optional.of(List.of("b")), afterSwitch);
            assertEquals(List.of("/a1", "/a2", "/b1"), server.paths());
        }
    }

    @Test
    void explicitGetTextUsesProvidedSnapshotAcrossHttpError() throws Exception {
        CountDownLatch a1Entered = new CountDownLatch(1);
        CountDownLatch switchDone = new CountDownLatch(1);
        try (LocalServer server = new LocalServer()) {
            server.on("/a1", exchange -> {
                a1Entered.countDown();
                try {
                    if (!switchDone.await(5, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting for source switch");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted", e);
                }
                respond(exchange, 500, new byte[0]);
            });
            server.text("/a2", 200, "from-a2");
            server.text("/b1", 200, "from-b1");
            server.status("/original", 500);

            URI original = server.uri("/original");
            DownloadSourceProvider provider = DownloadSourceProvider.ofSources(List.of(
                    candidatesSource("A", server.uri("/a1"), server.uri("/a2"))));
            DownloadSourceSnapshot frozen = provider.snapshot();
            DownloadSource sourceB = candidatesSource("B", server.uri("/b1"));
            SourceAwareHttpClient client = new SourceAwareHttpClient(
                    HttpClient.newHttpClient(), provider);

            CompletableFuture<String> future = CompletableFuture.supplyAsync(() -> {
                try {
                    return client.getText(
                            original, Duration.ofSeconds(5), "text/plain", frozen);
                } catch (Exception e) {
                    throw new CompletionException(e);
                }
            });

            try {
                assertTrue(a1Entered.await(5, TimeUnit.SECONDS));
                provider.replaceSources(List.of(sourceB));
                switchDone.countDown();
                assertEquals("from-a2", future.get(10, TimeUnit.SECONDS));
            } finally {
                switchDone.countDown();
                future.cancel(true);
            }

            assertEquals(List.of("/a1", "/a2"), server.paths());
        }
    }

    @Test
    void explicitGetBytesUsesProvidedSnapshotWhenProviderAlreadyChanged() throws Exception {
        try (LocalServer server = new LocalServer()) {
            server.status("/a1", 500);
            server.bytes("/a2", 200, "from-a2".getBytes(StandardCharsets.UTF_8));
            server.bytes("/b1", 200, "from-b1".getBytes(StandardCharsets.UTF_8));
            server.status("/original", 500);

            URI original = server.uri("/original");
            DownloadSourceProvider provider = DownloadSourceProvider.ofSources(List.of(
                    candidatesSource("A", server.uri("/a1"), server.uri("/a2"))));
            DownloadSourceSnapshot frozen = provider.snapshot();
            provider.replaceSources(List.of(candidatesSource("B", server.uri("/b1"))));
            SourceAwareHttpClient client = new SourceAwareHttpClient(
                    HttpClient.newHttpClient(), provider);

            byte[] bytes = client.getBytes(
                    original, Duration.ofSeconds(5), "application/octet-stream", frozen);

            assertArrayEquals("from-a2".getBytes(StandardCharsets.UTF_8), bytes);
            assertEquals(List.of("/a1", "/a2"), server.paths());
        }
    }

    @Test
    void getParsedBytesFallsBackWhenParsedResultIsEmpty() throws Exception {
        try (LocalServer server = new LocalServer()) {
            server.bytes("/a1", 200, "not-ok".getBytes(StandardCharsets.UTF_8));
            server.bytes("/a2", 200, "ok".getBytes(StandardCharsets.UTF_8));
            server.status("/original", 500);

            URI original = server.uri("/original");
            DownloadSourceSnapshot snapshot = DownloadSourceSnapshot.of(
                    DownloadSourceMode.OFFICIAL,
                    "",
                    List.of(candidatesSource("A", server.uri("/a1"), server.uri("/a2")))
            );
            SourceAwareHttpClient client = new SourceAwareHttpClient(
                    HttpClient.newHttpClient(), DownloadSourceProvider.defaults());

            Optional<String> result = client.getParsedBytes(
                    original, Duration.ofSeconds(5), "application/octet-stream",
                    snapshot,
                    bytes -> {
                        String text = new String(bytes, StandardCharsets.UTF_8);
                        return text.equals("ok") ? Optional.of(text) : Optional.empty();
                    });

            assertEquals(Optional.of("ok"), result);
            assertEquals(List.of("/a1", "/a2"), server.paths());
        }
    }

    @Test
    void freezesCandidatesAcrossRetryRounds() throws Exception {
        try (LocalServer server = new LocalServer()) {
            server.status("/a1", 500);
            server.status("/a2", 500);
            server.status("/original", 500);
            server.text("/b1", 200, "[\"b\"]");

            URI original = server.uri("/original");
            AtomicBoolean switched = new AtomicBoolean();
            AtomicReference<DownloadSourceProvider> providerRef = new AtomicReference<>();
            DownloadSource sourceB = candidatesSource("B", server.uri("/b1"));
            DownloadSource sourceA = new DownloadSource() {
                @Override
                public String name() {
                    return "A";
                }

                @Override
                public List<URI> candidates(URI uri) {
                    if (switched.compareAndSet(false, true)) {
                        providerRef.get().replaceSources(List.of(sourceB));
                    }
                    return List.of(server.uri("/a1"), server.uri("/a2"));
                }
            };
            DownloadSourceProvider provider = DownloadSourceProvider.ofSources(List.of(sourceA));
            providerRef.set(provider);
            SourceAwareHttpClient client = new SourceAwareHttpClient(
                    HttpClient.newHttpClient(),
                    provider,
                    new RetryPolicy(2, Duration.ZERO, Duration.ZERO));

            BackendException error = assertThrows(BackendException.class,
                    () -> client.getParsedText(
                            original, Duration.ofSeconds(5), "application/json",
                            SourceAwareHttpClientTest::parseStrings));

            assertEquals("network.requestFailed", error.error().code());
            assertEquals(
                    List.of("/a1", "/a2", "/original", "/a1", "/a2", "/original"),
                    server.paths());
            assertTrue(server.paths().stream().noneMatch(path -> path.equals("/b1")));
        }
    }

    @Test
    void errorArgumentsHideQueryParametersWhileRequestsKeepThem() throws Exception {
        try (LocalServer server = new LocalServer()) {
            List<String> queries = new CopyOnWriteArrayList<>();
            Handler fail = exchange -> {
                queries.add(exchange.getRequestURI().getRawQuery());
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
            };
            server.on("/log", fail);
            server.on("/original", fail);
            URI original = server.uri("/original?token=ORIGINAL_MARKER");
            DownloadSource source = candidatesSource("token",
                    server.uri("/log?token=CUSTOM_MARKER"));
            SourceAwareHttpClient client = new SourceAwareHttpClient(
                    HttpClient.newHttpClient(),
                    DownloadSourceProvider.ofSources(List.of(source)));

            BackendException error = assertThrows(BackendException.class,
                    () -> client.getText(original, Duration.ofSeconds(5), "text/plain"));

            assertEquals("network.requestFailed", error.error().code());
            assertTrue(error.error().args().stream()
                    .noneMatch(value -> value.contains("MARKER")));
            assertTrue(error.error().args().contains(
                    "http://127.0.0.1:" + original.getPort() + "/original"));
            assertTrue(queries.contains("token=CUSTOM_MARKER"));
            assertTrue(queries.contains("token=ORIGINAL_MARKER"));
            Throwable cause = error.getCause();
            if (cause instanceof BackendException nested) {
                assertTrue(nested.error().args().stream()
                        .noneMatch(value -> value.contains("MARKER")));
            }
        }
    }

    private static Optional<List<String>> parseStrings(String text) {
        JsonArray array = JsonParser.parseString(text).getAsJsonArray();
        List<String> values = new ArrayList<>();
        for (var element : array) {
            values.add(element.getAsString());
        }
        return values.isEmpty() ? Optional.empty() : Optional.of(List.copyOf(values));
    }

    private static HttpServer server(String body) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/list", exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        });
        server.start();
        return server;
    }

    private static DownloadSource rewriteTo(HttpServer server) {
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        return new DownloadSource() {
            @Override
            public String name() {
                return "test";
            }

            @Override
            public List<URI> candidates(URI original) {
                return List.of(URI.create(base + original.getRawPath()));
            }
        };
    }

    private static DownloadSource candidatesSource(String name, URI... candidates) {
        List<URI> values = List.of(candidates);
        return new DownloadSource() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public List<URI> candidates(URI original) {
                return values;
            }
        };
    }

    private static void respond(HttpExchange exchange, int status, byte[] body)
            throws IOException {
        exchange.sendResponseHeaders(status, body.length);
        try (var output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    @FunctionalInterface
    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private static final class LocalServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newCachedThreadPool();
        private final List<String> paths = new CopyOnWriteArrayList<>();
        private final Map<String, Handler> handlers = new ConcurrentHashMap<>();

        private LocalServer() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                paths.add(path);
                Handler handler = handlers.get(path);
                if (handler == null) {
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                    return;
                }
                handler.handle(exchange);
            });
            server.setExecutor(executor);
            server.start();
        }

        private void on(String path, Handler handler) {
            handlers.put(path, handler);
        }

        private void text(String path, int status, String body) {
            bytes(path, status, body.getBytes(StandardCharsets.UTF_8));
        }

        private void bytes(String path, int status, byte[] body) {
            on(path, exchange -> respond(exchange, status, body));
        }

        private void status(String path, int status) {
            on(path, exchange -> {
                exchange.sendResponseHeaders(status, -1);
                exchange.close();
            });
        }

        private URI uri(String path) {
            return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
        }

        private List<String> paths() {
            return List.copyOf(paths);
        }

        @Override
        public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
