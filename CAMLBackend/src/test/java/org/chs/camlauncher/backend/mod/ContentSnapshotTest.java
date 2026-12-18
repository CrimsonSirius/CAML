package org.chs.camlauncher.backend.mod;

import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadPolicy;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.io.ArchiveExtractionGuard;
import org.chs.camlauncher.backend.mod.model.InstalledContent;
import org.chs.camlauncher.backend.mod.model.ModContentType;
import org.chs.camlauncher.backend.mod.model.ModDownloadResult;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.mod.service.ModService;
import org.chs.camlauncher.backend.mod.source.CurseForgeClient;
import org.chs.camlauncher.backend.mod.source.ModrinthClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContentSnapshotTest {
    @TempDir
    Path tempDirectory;

    @Test
    void worldTaskKeepsSnapshotWhenDefaultLimitsDropFromTenToOne() throws Exception {
        byte[] archive = worldZip("level".getBytes(StandardCharsets.UTF_8),
                "icon".getBytes(StandardCharsets.UTF_8));
        Path gameDirectory = tempDirectory.resolve("world-drop");
        ModService service = service();
        service.setArchiveExtractionLimits(10, ArchiveExtractionGuard.DEFAULT_MAX_ENTRY_BYTES,
                ArchiveExtractionGuard.DEFAULT_MAX_TOTAL_BYTES);

        try (BlockingServer server = new BlockingServer(archive);
             ExecutorService callers = Executors.newSingleThreadExecutor()) {
            ModFile file = worldFile(server.base(), archive);
            Future<ModDownloadResult> oldTask = callers.submit(() -> service.download(
                    file, ModContentType.WORLD, gameDirectory, "instance",
                    VersionIsolationMode.NONE, snapshot(10), DownloadListener.NONE,
                    new DownloadCancellationToken()));

            assertTrue(server.awaitRequest(5), "世界下载未到达服务端");
            service.setArchiveExtractionLimits(1, ArchiveExtractionGuard.DEFAULT_MAX_ENTRY_BYTES,
                    ArchiveExtractionGuard.DEFAULT_MAX_TOTAL_BYTES);
            server.release();

            ModDownloadResult result = oldTask.get(10, TimeUnit.SECONDS);
            Path saves = gameDirectory.resolve("saves");
            assertTrue(result instanceof InstalledContent);
            assertEquals(saves.resolve("MyWorld"), result.path());
            assertTrue(Files.isRegularFile(result.path().resolve("level.dat")));
            assertNoWorldTemporaryFiles(saves);

            BackendException error = assertThrows(BackendException.class, () -> service.download(
                    file, ModContentType.WORLD, gameDirectory, "instance",
                    VersionIsolationMode.NONE, DownloadListener.NONE,
                    new DownloadCancellationToken()));

            assertWorldEntryLimitFailure(error, 1);
            assertFalse(Files.exists(saves.resolve("MyWorld (2)")));
            assertNoWorldTemporaryFiles(saves);
        }
    }

    @Test
    void worldTaskKeepsSnapshotWhenDefaultLimitsRiseFromOneToTen() throws Exception {
        byte[] archive = worldZip("level".getBytes(StandardCharsets.UTF_8),
                "icon".getBytes(StandardCharsets.UTF_8));
        Path gameDirectory = tempDirectory.resolve("world-rise");
        ModService service = service();
        service.setArchiveExtractionLimits(1, ArchiveExtractionGuard.DEFAULT_MAX_ENTRY_BYTES,
                ArchiveExtractionGuard.DEFAULT_MAX_TOTAL_BYTES);

        try (BlockingServer server = new BlockingServer(archive);
             ExecutorService callers = Executors.newSingleThreadExecutor()) {
            ModFile file = worldFile(server.base(), archive);
            Future<ModDownloadResult> oldTask = callers.submit(() -> service.download(
                    file, ModContentType.WORLD, gameDirectory, "instance",
                    VersionIsolationMode.NONE, snapshot(1), DownloadListener.NONE,
                    new DownloadCancellationToken()));

            assertTrue(server.awaitRequest(5), "世界下载未到达服务端");
            service.setArchiveExtractionLimits(10, ArchiveExtractionGuard.DEFAULT_MAX_ENTRY_BYTES,
                    ArchiveExtractionGuard.DEFAULT_MAX_TOTAL_BYTES);
            server.release();

            ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> oldTask.get(10, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof BackendException,
                    () -> "unexpected cause: " + failure.getCause());
            assertWorldEntryLimitFailure((BackendException) failure.getCause(), 1);

            Path saves = gameDirectory.resolve("saves");
            assertNoWorldTemporaryFiles(saves);
            assertFalse(Files.exists(saves.resolve("MyWorld")));

            ModDownloadResult result = service.download(
                    file, ModContentType.WORLD, gameDirectory, "instance",
                    VersionIsolationMode.NONE, DownloadListener.NONE,
                    new DownloadCancellationToken());

            assertEquals(saves.resolve("MyWorld"), result.path());
            assertTrue(Files.isRegularFile(result.path().resolve("level.dat")));
            assertNoWorldTemporaryFiles(saves);
        }
    }

    @Test
    void explicitSnapshotWinsWhenInitialDefaultLimitIsLower() throws Exception {
        byte[] archive = worldZip("level".getBytes(StandardCharsets.UTF_8),
                "icon".getBytes(StandardCharsets.UTF_8));
        Path gameDirectory = tempDirectory.resolve("world-explicit-low-default");
        ModService service = service();
        service.setArchiveExtractionLimits(1, ArchiveExtractionGuard.DEFAULT_MAX_ENTRY_BYTES,
                ArchiveExtractionGuard.DEFAULT_MAX_TOTAL_BYTES);

        try (BlockingServer server = new BlockingServer(archive)) {
            server.release();
            ModFile file = worldFile(server.base(), archive);

            ModDownloadResult result = service.download(
                    file, ModContentType.WORLD, gameDirectory, "instance",
                    VersionIsolationMode.NONE, snapshot(10), DownloadListener.NONE,
                    new DownloadCancellationToken());

            assertEquals(gameDirectory.resolve("saves/MyWorld"), result.path());
            assertTrue(Files.isRegularFile(result.path().resolve("level.dat")));
            assertNoWorldTemporaryFiles(gameDirectory.resolve("saves"));
        }
    }

    @Test
    void explicitSnapshotWinsWhenInitialDefaultLimitIsHigher() throws Exception {
        byte[] archive = worldZip("level".getBytes(StandardCharsets.UTF_8),
                "icon".getBytes(StandardCharsets.UTF_8));
        Path gameDirectory = tempDirectory.resolve("world-explicit-high-default");
        ModService service = service();
        service.setArchiveExtractionLimits(10, ArchiveExtractionGuard.DEFAULT_MAX_ENTRY_BYTES,
                ArchiveExtractionGuard.DEFAULT_MAX_TOTAL_BYTES);

        try (BlockingServer server = new BlockingServer(archive)) {
            server.release();
            ModFile file = worldFile(server.base(), archive);

            BackendException error = assertThrows(BackendException.class, () -> service.download(
                    file, ModContentType.WORLD, gameDirectory, "instance",
                    VersionIsolationMode.NONE, snapshot(1), DownloadListener.NONE,
                    new DownloadCancellationToken()));

            assertWorldEntryLimitFailure(error, 1);
            assertNoWorldTemporaryFiles(gameDirectory.resolve("saves"));
            assertFalse(Files.exists(gameDirectory.resolve("saves/MyWorld")));
        }
    }

    @Test
    void legacyEntryKeepsInitialLimitWhenDefaultDropsDuringTransfer() throws Exception {
        byte[] archive = worldZip("level".getBytes(StandardCharsets.UTF_8),
                "icon".getBytes(StandardCharsets.UTF_8));
        Path gameDirectory = tempDirectory.resolve("world-legacy-drop");
        ModService service = service();
        service.setArchiveExtractionLimits(10, ArchiveExtractionGuard.DEFAULT_MAX_ENTRY_BYTES,
                ArchiveExtractionGuard.DEFAULT_MAX_TOTAL_BYTES);

        try (BlockingServer server = new BlockingServer(archive);
             ExecutorService callers = Executors.newSingleThreadExecutor()) {
            ModFile file = worldFile(server.base(), archive);
            Future<ModDownloadResult> task = callers.submit(() -> service.download(
                    file, ModContentType.WORLD, gameDirectory, "instance",
                    VersionIsolationMode.NONE, DownloadListener.NONE,
                    new DownloadCancellationToken()));

            assertTrue(server.awaitRequest(5), "世界下载未到达服务端");
            service.setArchiveExtractionLimits(1, ArchiveExtractionGuard.DEFAULT_MAX_ENTRY_BYTES,
                    ArchiveExtractionGuard.DEFAULT_MAX_TOTAL_BYTES);
            server.release();

            ModDownloadResult result = task.get(10, TimeUnit.SECONDS);
            assertEquals(gameDirectory.resolve("saves/MyWorld"), result.path());
            assertTrue(Files.isRegularFile(result.path().resolve("level.dat")));
            assertNoWorldTemporaryFiles(gameDirectory.resolve("saves"));
        }
    }

    @Test
    void legacyEntryKeepsInitialLimitWhenDefaultRisesDuringTransfer() throws Exception {
        byte[] archive = worldZip("level".getBytes(StandardCharsets.UTF_8),
                "icon".getBytes(StandardCharsets.UTF_8));
        Path gameDirectory = tempDirectory.resolve("world-legacy-rise");
        ModService service = service();
        service.setArchiveExtractionLimits(1, ArchiveExtractionGuard.DEFAULT_MAX_ENTRY_BYTES,
                ArchiveExtractionGuard.DEFAULT_MAX_TOTAL_BYTES);

        try (BlockingServer server = new BlockingServer(archive);
             ExecutorService callers = Executors.newSingleThreadExecutor()) {
            ModFile file = worldFile(server.base(), archive);
            Future<ModDownloadResult> task = callers.submit(() -> service.download(
                    file, ModContentType.WORLD, gameDirectory, "instance",
                    VersionIsolationMode.NONE, DownloadListener.NONE,
                    new DownloadCancellationToken()));

            assertTrue(server.awaitRequest(5), "世界下载未到达服务端");
            service.setArchiveExtractionLimits(10, ArchiveExtractionGuard.DEFAULT_MAX_ENTRY_BYTES,
                    ArchiveExtractionGuard.DEFAULT_MAX_TOTAL_BYTES);
            server.release();

            ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> task.get(10, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof BackendException,
                    () -> "unexpected cause: " + failure.getCause());
            assertWorldEntryLimitFailure((BackendException) failure.getCause(), 1);
            assertNoWorldTemporaryFiles(gameDirectory.resolve("saves"));
            assertFalse(Files.exists(gameDirectory.resolve("saves/MyWorld")));
        }
    }

    @Test
    void failedWorldExtractionLeavesNoPartialFiles() throws Exception {
        byte[] archive = worldZip("level".getBytes(StandardCharsets.UTF_8),
                "icon".getBytes(StandardCharsets.UTF_8));
        Path gameDirectory = tempDirectory.resolve("world-failed");
        ModService service = service();

        try (BlockingServer server = new BlockingServer(archive)) {
            server.release();
            ModFile file = worldFile(server.base(), archive);

            BackendException error = assertThrows(BackendException.class, () -> service.download(
                    file, ModContentType.WORLD, gameDirectory, "instance",
                    VersionIsolationMode.NONE, snapshot(1), DownloadListener.NONE,
                    new DownloadCancellationToken()));

            assertWorldEntryLimitFailure(error, 1);
            Path saves = gameDirectory.resolve("saves");
            assertTrue(Files.isDirectory(saves));
            try (var entries = Files.list(saves)) {
                assertEquals(0, entries.count(), "失败后 saves 不应留下半成品");
            }
        }
    }

    @Test
    void cancelledWorldDownloadLeavesNoPartialFiles() throws Exception {
        byte[] archive = worldZip("level".getBytes(StandardCharsets.UTF_8),
                "icon".getBytes(StandardCharsets.UTF_8));
        Path gameDirectory = tempDirectory.resolve("world-cancelled");
        ModService service = service();

        try (BlockingServer server = new BlockingServer(archive);
             ExecutorService callers = Executors.newSingleThreadExecutor()) {
            ModFile file = worldFile(server.base(), archive);
            DownloadCancellationToken token = new DownloadCancellationToken();
            Future<ModDownloadResult> future = callers.submit(() -> service.download(
                    file, ModContentType.WORLD, gameDirectory, "instance",
                    VersionIsolationMode.NONE, DownloadListener.NONE, token));

            assertTrue(server.awaitRequest(5), "世界下载未到达服务端");
            token.cancel();
            server.release();
            ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> future.get(10, TimeUnit.SECONDS));
            assertTrue(hasCause(failure, InterruptedException.class),
                    () -> "取消异常未传播: " + failure.getCause());

            Path saves = gameDirectory.resolve("saves");
            assertNoWorldTemporaryFiles(saves);
            assertFalse(Files.exists(saves.resolve("MyWorld")));
        }
    }

    @Test
    void legacyArchiveLimitsKeepBytePrecision() throws Exception {
        byte[] archive = worldZip("12345678".getBytes(StandardCharsets.UTF_8),
                new byte[]{1});
        Path gameDirectory = tempDirectory.resolve("world-bytes");
        ModService service = service();
        service.setArchiveExtractionLimits(10, 7, 1024);

        try (BlockingServer server = new BlockingServer(archive)) {
            server.release();
            ModFile file = worldFile(server.base(), archive);

            BackendException error = assertThrows(BackendException.class, () -> service.download(
                    file, ModContentType.WORLD, gameDirectory, "instance",
                    VersionIsolationMode.NONE, DownloadListener.NONE,
                    new DownloadCancellationToken()));
            assertEquals("mod.error.worldArchiveInvalid", error.error().code());
            assertTrue(hasMessage(error, "压缩包单条目超过限制: 7"),
                    () -> "unexpected cause: " + error.getCause());

            service.setArchiveExtractionLimits(10, 8, 1024);
            ModDownloadResult result = service.download(
                    file, ModContentType.WORLD, gameDirectory, "instance",
                    VersionIsolationMode.NONE, DownloadListener.NONE,
                    new DownloadCancellationToken());
            assertEquals(gameDirectory.resolve("saves/MyWorld"), result.path());
        }
    }

    private ModService service() {
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        return new ModService(
                new ModrinthClient(client, URI.create("https://example.invalid/v2/")),
                new CurseForgeClient(client, URI.create("https://example.invalid/v1/"), ""),
                new FileDownloader()
        );
    }

    private static DownloadTaskSnapshot snapshot(int maxEntries) {
        DownloadPolicy policy = new DownloadPolicy(
                1, maxEntries, 512, 2048, DownloadSourceMode.OFFICIAL, "");
        return DownloadTaskSnapshot.of(policy,
                DownloadSourceSnapshot.create(DownloadSourceMode.OFFICIAL, ""), 0);
    }

    private static ModFile worldFile(String base, byte[] archive) {
        return new ModFile(
                ModSource.MODRINTH, "project", "version", "My World", "1.0",
                "MyWorld.zip", List.of(URI.create(base + "world.zip")),
                HashVerifier.sha1(archive), null, archive.length,
                List.of("1.20.1"), List.of(), List.of(), "", 0);
    }

    private static byte[] worldZip(byte[] level, byte[] icon) throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("MyWorld/level.dat", level);
        entries.put("MyWorld/icon.png", icon);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }

    private static void assertWorldEntryLimitFailure(BackendException error, int limit) {
        assertEquals("mod.error.worldArchiveInvalid", error.error().code());
        assertTrue(hasMessage(error, "压缩包条目数量超过限制: " + limit),
                () -> "unexpected cause: " + error.getCause());
    }

    private static boolean hasMessage(Throwable throwable, String expected) {
        for (Throwable current = throwable; current != null; current = current.getCause()) {
            if (current.getMessage() != null && current.getMessage().contains(expected)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasCause(Throwable throwable, Class<? extends Throwable> type) {
        for (Throwable current = throwable; current != null; current = current.getCause()) {
            if (type.isInstance(current)) {
                return true;
            }
        }
        return false;
    }

    private static void assertNoWorldTemporaryFiles(Path saves) throws IOException {
        if (!Files.isDirectory(saves)) {
            return;
        }
        try (var entries = Files.list(saves)) {
            assertFalse(entries.anyMatch(path -> path.getFileName().toString()
                    .startsWith(".caml-world-")), "世界下载不应留下临时文件");
        }
    }

    private static final class BlockingServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "content-snapshot-http");
            thread.setDaemon(true);
            return thread;
        });
        private final CountDownLatch arrived = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private boolean started;

        private BlockingServer(byte[] archive) throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
            server.createContext("/world.zip", exchange -> {
                arrived.countDown();
                boolean proceed;
                try {
                    proceed = release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    proceed = false;
                }
                if (!proceed) {
                    exchange.sendResponseHeaders(503, -1);
                    exchange.close();
                    return;
                }
                exchange.sendResponseHeaders(200, archive.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(archive);
                }
            });
            server.start();
            started = true;
        }

        private String base() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        }

        private boolean awaitRequest(int seconds) throws InterruptedException {
            return arrived.await(seconds, TimeUnit.SECONDS);
        }

        private void release() {
            release.countDown();
        }

        @Override
        public void close() {
            release.countDown();
            if (started) {
                server.stop(0);
            }
            executor.shutdownNow();
        }
    }
}
