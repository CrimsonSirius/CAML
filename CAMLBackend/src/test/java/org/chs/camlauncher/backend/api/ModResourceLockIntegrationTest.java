package org.chs.camlauncher.backend.api;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.instance.install.InstanceInstallLock;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.mod.model.ModDownloadResult;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModResourceLockIntegrationTest {
    private static final byte[] OLD_CONTENT = utf8("old-instance-lock");
    private static final byte[] NEW_CONTENT = utf8("new-instance-lock");

    @TempDir
    Path root;

    @Test
    void c36IndependentSettingsServicesHaveDistinctStoreWriteLocks() throws Exception {
        Path data = Files.createDirectories(root.resolve("c36/data"));
        SettingsService first = new SettingsService(data);
        SettingsService second = new SettingsService(data);

        Object firstStore = storeOf(first);
        Object secondStore = storeOf(second);
        assertNotSame(firstStore, secondStore,
                "两个 SettingsService 必须各自构造 SettingsStore");
        assertSame(firstStore,
                readField(readField(first, "general"), "store"),
                "同一 SettingsService 的仓库必须复用同一个 SettingsStore");
        assertSame(firstStore,
                readField(readField(first, "modState"), "store"),
                "同一 SettingsService 的 Mod 状态仓库必须复用同一个 SettingsStore");
        assertNotSame(readField(firstStore, "writeLock"),
                readField(secondStore, "writeLock"),
                "独立 SettingsStore 不共享实例级 writeLock");

        first.setMaxMemoryMb(8192);
        assertEquals(8192, second.maxMemoryMb(),
                "独立 SettingsService 共享同一配置文件内容，但不共享实例级写锁");
    }

    @Test
    void c41TokenCancelDoesNotWakeInstanceLockWaitButRejectsBeforeHttp() throws Exception {
        Path data = Files.createDirectories(root.resolve("c41-token/data"));
        Path game = Files.createDirectories(root.resolve("c41-token/game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.createDirectories(game.resolve("versions/A"));
        Files.writeString(game.resolve("versions/A/A.json"), "{}", StandardCharsets.UTF_8);
        Files.write(mods.resolve("old.jar"), OLD_CONTENT);

        try (CountingServer server = new CountingServer(NEW_CONTENT);
             CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
            ModFile latest = modFile(server.uri("/new.jar"), "new.jar", NEW_CONTENT);
            CountDownLatch holderAcquired = new CountDownLatch(1);
            CountDownLatch releaseHolder = new CountDownLatch(1);
            AtomicReference<Throwable> holderFailure = new AtomicReference<>();
            AtomicReference<ReentrantLock> processLockRef = new AtomicReference<>();
            Thread holder = new Thread(() -> {
                try (InstanceInstallLock ignored = InstanceInstallLock.acquire(game, "A")) {
                    processLockRef.set((ReentrantLock) readField(ignored, "processLock"));
                    holderAcquired.countDown();
                    if (!releaseHolder.await(15, TimeUnit.SECONDS)) {
                        throw new AssertionError("等待释放实例锁超时");
                    }
                } catch (Throwable failure) {
                    holderFailure.set(failure);
                }
            }, "c41-token-holder");
            DownloadCancellationToken token = new DownloadCancellationToken();
            CountDownLatch workerStarted = new CountDownLatch(1);
            AtomicReference<Throwable> workerFailure = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                workerStarted.countDown();
                try {
                    backend.instances().updateInstanceMod(
                            game, "A", "old.jar", latest,
                            VersionIsolationMode.NONE, DownloadListener.NONE, token);
                } catch (Throwable failure) {
                    workerFailure.set(failure);
                }
            }, "c41-token-worker");
            DownloadCancellationToken freshToken = new DownloadCancellationToken();
            try {
                holder.start();
                assertTrue(holderAcquired.await(5, TimeUnit.SECONDS));
                ReentrantLock processLock = processLockRef.get();
                assertNotNull(processLock, "持有者必须保存实际 processLock");
                assertTrue(processLock.isLocked(), "持有者应持有实际实例锁");
                worker.start();
                assertTrue(workerStarted.await(5, TimeUnit.SECONDS));
                assertTrue(awaitQueued(processLock, worker, 5, TimeUnit.SECONDS),
                        "实例 A 的更新线程应进入真实实例锁等待队列");

                token.cancel();
                assertTrue(worker.isAlive(), "仅 token 取消不得唤醒等待实例锁的线程");
                assertTrue(processLock.hasQueuedThread(worker),
                        "仅 token 取消后 worker 仍应保持在实例锁等待队列");
                assertTrue(processLock.isLocked(), "仅 token 取消不得释放持有者实例锁");
                assertTrue(holder.isAlive(), "仅 token 取消不得结束持有者线程");
                assertEquals(0, server.requests.get(), "等待实例锁时不得进入 HTTP");
                assertArrayEquals(OLD_CONTENT, Files.readAllBytes(mods.resolve("old.jar")));

                releaseHolder.countDown();
                holder.join(5000);
                worker.join(5000);
                assertFalse(holder.isAlive());
                assertFalse(worker.isAlive());
                assertNull(holderFailure.get());
                assertFalse(processLock.hasQueuedThread(worker));
                assertInstanceOf(InterruptedException.class, workerFailure.get(),
                        "实例锁释放后必须重新检查 token 并拒绝提交");
                assertEquals(0, server.requests.get());
                assertArrayEquals(OLD_CONTENT, Files.readAllBytes(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertEquals(List.of("old.jar"), entryNames(mods));

                ModDownloadResult result = backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latest,
                        VersionIsolationMode.NONE, DownloadListener.NONE, freshToken);
                assertEquals(mods.resolve("new.jar"), result.path());
                assertEquals(1, server.requests.get());
                assertArrayEquals(NEW_CONTENT, Files.readAllBytes(mods.resolve("new.jar")));
            } finally {
                token.cancel();
                releaseHolder.countDown();
                holder.join(5000);
                if (holder.isAlive()) {
                    holder.interrupt();
                    holder.join(5000);
                }
                if (worker.isAlive()) {
                    worker.interrupt();
                    worker.join(5000);
                }
            }
        }
    }

    @Test
    void c41PhysicalInterruptWakesInstanceLockWaitBeforeRelease() throws Exception {
        Path data = Files.createDirectories(root.resolve("c41-interrupt/data"));
        Path game = Files.createDirectories(root.resolve("c41-interrupt/game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Files.createDirectories(game.resolve("versions/A"));
        Files.writeString(game.resolve("versions/A/A.json"), "{}", StandardCharsets.UTF_8);
        Files.write(mods.resolve("old.jar"), OLD_CONTENT);

        try (CountingServer server = new CountingServer(NEW_CONTENT);
             CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
            ModFile latest = modFile(server.uri("/new.jar"), "new.jar", NEW_CONTENT);
            CountDownLatch holderAcquired = new CountDownLatch(1);
            CountDownLatch releaseHolder = new CountDownLatch(1);
            AtomicReference<Throwable> holderFailure = new AtomicReference<>();
            AtomicReference<ReentrantLock> processLockRef = new AtomicReference<>();
            Thread holder = new Thread(() -> {
                try (InstanceInstallLock ignored = InstanceInstallLock.acquire(game, "A")) {
                    processLockRef.set((ReentrantLock) readField(ignored, "processLock"));
                    holderAcquired.countDown();
                    if (!releaseHolder.await(15, TimeUnit.SECONDS)) {
                        throw new AssertionError("等待释放实例锁超时");
                    }
                } catch (Throwable failure) {
                    holderFailure.set(failure);
                }
            }, "c41-interrupt-holder");
            CountDownLatch workerStarted = new CountDownLatch(1);
            AtomicReference<Throwable> workerFailure = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                workerStarted.countDown();
                try {
                    backend.instances().updateInstanceMod(
                            game, "A", "old.jar", latest,
                            VersionIsolationMode.NONE, DownloadListener.NONE,
                            new DownloadCancellationToken());
                } catch (Throwable failure) {
                    workerFailure.set(failure);
                }
            }, "c41-interrupt-worker");
            try {
                holder.start();
                assertTrue(holderAcquired.await(5, TimeUnit.SECONDS));
                ReentrantLock processLock = processLockRef.get();
                assertNotNull(processLock, "持有者必须保存实际 processLock");
                assertTrue(processLock.isLocked(), "持有者应持有实际实例锁");
                worker.start();
                assertTrue(workerStarted.await(5, TimeUnit.SECONDS));
                assertTrue(awaitQueued(processLock, worker, 5, TimeUnit.SECONDS),
                        "实例 A 的更新线程应进入真实实例锁等待队列");

                worker.interrupt();
                worker.join(5000);
                assertFalse(worker.isAlive(), "物理中断后等待实例锁的线程必须退出");
                assertInstanceOf(InterruptedException.class, workerFailure.get());
                assertFalse(processLock.hasQueuedThread(worker),
                        "物理中断后 worker 必须从实例锁等待队列移除");
                assertTrue(processLock.isLocked(), "等待线程退出时持有者仍应持锁");
                assertEquals(0, server.requests.get());
                assertArrayEquals(OLD_CONTENT, Files.readAllBytes(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertTrue(holder.isAlive(), "等待线程退出时持有者仍应持锁");
            } finally {
                releaseHolder.countDown();
                holder.join(5000);
                if (holder.isAlive()) {
                    holder.interrupt();
                    holder.join(5000);
                }
                if (worker.isAlive()) {
                    worker.interrupt();
                    worker.join(5000);
                }
            }

            assertNull(holderFailure.get());
            ModDownloadResult result = backend.instances().updateInstanceMod(
                    game, "A", "old.jar", latest,
                    VersionIsolationMode.NONE, DownloadListener.NONE,
                    new DownloadCancellationToken());
            assertEquals(mods.resolve("new.jar"), result.path());
            assertEquals(1, server.requests.get());
            assertArrayEquals(NEW_CONTENT, Files.readAllBytes(mods.resolve("new.jar")));
        }
    }

    private static Object storeOf(SettingsService service) throws Exception {
        return readField(readField(service, "modState"), "store");
    }

    private static Object readField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static boolean awaitQueued(
            ReentrantLock lock, Thread thread, long timeout, TimeUnit unit
    ) {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (System.nanoTime() - deadline < 0) {
            if (lock.hasQueuedThread(thread)) {
                return true;
            }
            if (!thread.isAlive()) {
                return false;
            }
            Thread.onSpinWait();
        }
        return lock.hasQueuedThread(thread);
    }

    private static List<String> entryNames(Path directory) throws IOException {
        try (var entries = Files.list(directory)) {
            return entries.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    private static ModFile modFile(String uri, String fileName, byte[] content) {
        return new ModFile(
                ModSource.MODRINTH,
                "project",
                "version",
                "Test Mod",
                "2.0",
                fileName,
                List.of(URI.create(uri)),
                HashVerifier.sha1(content),
                null,
                content.length,
                List.of("1.21.4"),
                List.of("fabric"),
                List.of(),
                "",
                1L);
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static final class CountingServer implements AutoCloseable {
        private final HttpServer server;
        private final byte[] body;
        private final AtomicInteger requests = new AtomicInteger();
        private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "mod-resource-lock-http");
            thread.setDaemon(true);
            return thread;
        });

        private CountingServer(byte[] body) throws IOException {
            this.body = body;
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.server.createContext("/new.jar", this::handle);
            this.server.setExecutor(executor);
            this.server.start();
        }

        private String uri(String path) {
            return "http://127.0.0.1:" + server.getAddress().getPort() + path;
        }

        private void handle(HttpExchange exchange) throws IOException {
            requests.incrementAndGet();
            try (OutputStream output = exchange.getResponseBody()) {
                exchange.sendResponseHeaders(200, body.length);
                output.write(body);
            }
        }

        @Override
        public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
