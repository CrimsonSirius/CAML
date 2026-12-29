package org.chs.camlauncher.backend.instance.install;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModDirectoryLockTest {
    @TempDir
    Path root;

    @Test
    void l01SameNormalizedDirectoryIsMutuallyExclusive() throws Exception {
        Path directory = root.resolve("l01/mods");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            ModDirectoryLock first = ModDirectoryLock.acquire(directory);
            Future<Boolean> second = executor.submit(() -> {
                try (ModDirectoryLock ignored = ModDirectoryLock.acquire(
                        directory, Duration.ofSeconds(10))) {
                    return true;
                }
            });

            assertTrue(awaitReferenceCount(directory, 2, 5, TimeUnit.SECONDS),
                    "第二个持有者必须已经登记为等待者");
            assertFalse(second.isDone(), "持有期间第二个线程不得获得目录锁");
            assertEquals(2, ModDirectoryLock.referenceCount(directory));

            first.close();
            assertTrue(second.get(5, TimeUnit.SECONDS));
            assertEquals(0, ModDirectoryLock.referenceCount(directory));
        } finally {
            shutdown(executor);
        }
    }

    @Test
    void l02DifferentDirectoriesCanBeHeldConcurrently() throws Exception {
        Path firstDirectory = root.resolve("l02/first/mods");
        Path secondDirectory = root.resolve("l02/second/mods");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (ModDirectoryLock first = ModDirectoryLock.acquire(firstDirectory)) {
            Future<Boolean> second = executor.submit(() -> {
                try (ModDirectoryLock ignored = ModDirectoryLock.acquire(
                        secondDirectory, Duration.ofSeconds(2))) {
                    return true;
                }
            });
            assertTrue(second.get(3, TimeUnit.SECONDS),
                    "不同目录必须允许同时持有");
            assertEquals(1, ModDirectoryLock.referenceCount(firstDirectory));
            assertEquals(0, ModDirectoryLock.referenceCount(secondDirectory));
        } finally {
            shutdown(executor);
        }
    }

    @Test
    void l03DotDotEquivalentPathUsesSameLock() throws Exception {
        Path canonical = root.resolve("l03/game/mods");
        Path equivalent = root.resolve("l03/game/branch/../mods");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            ModDirectoryLock held = ModDirectoryLock.acquire(canonical);
            Future<Boolean> waiter = executor.submit(() -> {
                try (ModDirectoryLock ignored = ModDirectoryLock.acquire(
                        equivalent, Duration.ofSeconds(10))) {
                    return true;
                }
            });

            assertTrue(awaitReferenceCount(canonical, 2, 5, TimeUnit.SECONDS),
                    "等价路径必须登记到同一资源键");
            assertFalse(waiter.isDone());
            held.close();
            assertTrue(waiter.get(5, TimeUnit.SECONDS));
            assertEquals(0, ModDirectoryLock.referenceCount(canonical));
            assertEquals(0, ModDirectoryLock.referenceCount(equivalent));
        } finally {
            shutdown(executor);
        }
    }

    @Test
    void l04AcquiringMissingDirectoryDoesNotCreateIt() throws Exception {
        Path directory = root.resolve("l04/missing/deep/mods");
        assertFalse(Files.exists(directory));
        try (ModDirectoryLock ignored = ModDirectoryLock.acquire(directory)) {
            assertFalse(Files.exists(directory), "获取目录锁不得创建目录");
        }
        assertFalse(Files.exists(root.resolve("l04/missing")), "不得创建祖先目录");
        assertEquals(0, ModDirectoryLock.referenceCount(directory));
    }

    @Test
    void l05SameThreadCanReenterSameDirectory() throws Exception {
        Path directory = root.resolve("l05/mods");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (ModDirectoryLock outer = ModDirectoryLock.acquire(directory);
             ModDirectoryLock inner = ModDirectoryLock.acquire(directory)) {
            assertEquals(2, ModDirectoryLock.referenceCount(directory));
            Future<Boolean> waiter = executor.submit(() -> {
                try (ModDirectoryLock ignored = ModDirectoryLock.acquire(
                        directory, Duration.ofSeconds(10))) {
                    return true;
                }
            });
            assertTrue(awaitReferenceCount(directory, 3, 5, TimeUnit.SECONDS));
            assertFalse(waiter.isDone(), "重入持有权不得提前释放");
            inner.close();
            assertFalse(waiter.isDone(), "关闭内层句柄后外层仍然持锁");
            outer.close();
            assertTrue(waiter.get(5, TimeUnit.SECONDS));
        } finally {
            shutdown(executor);
        }
        assertEquals(0, ModDirectoryLock.referenceCount(directory));
    }

    @Test
    void l06ClosingInnerHandleKeepsOuterHeld() throws Exception {
        Path directory = root.resolve("l06/mods");
        ModDirectoryLock outer = ModDirectoryLock.acquire(directory);
        ModDirectoryLock inner = ModDirectoryLock.acquire(directory);
        inner.close();
        assertEquals(1, ModDirectoryLock.referenceCount(directory));

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> waiter = executor.submit(() -> {
                try (ModDirectoryLock ignored = ModDirectoryLock.acquire(
                        directory, Duration.ofSeconds(10))) {
                    return true;
                }
            });
            assertTrue(awaitReferenceCount(directory, 2, 5, TimeUnit.SECONDS));
            assertFalse(waiter.isDone());
            outer.close();
            assertTrue(waiter.get(5, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
            outer.close();
        }
        assertEquals(0, ModDirectoryLock.referenceCount(directory));
    }

    @Test
    void l07RepeatedCloseIsIdempotent() throws Exception {
        Path directory = root.resolve("l07/mods");
        ModDirectoryLock lock = ModDirectoryLock.acquire(directory);
        lock.close();
        lock.close();
        assertEquals(0, ModDirectoryLock.referenceCount(directory));
        try (ModDirectoryLock reacquired = ModDirectoryLock.acquire(directory)) {
            assertEquals(1, ModDirectoryLock.referenceCount(directory));
        }
    }

    @Test
    void l08WrongThreadCloseIsRejectedAndOwnerCanStillClose() throws Exception {
        Path directory = root.resolve("l08/mods");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = ModDirectoryLock.acquire(directory);
        try {
            Future<Throwable> wrongClose = executor.submit(() -> {
                try {
                    held.close();
                    return null;
                } catch (Throwable failure) {
                    return failure;
                }
            });
            assertInstanceOf(IllegalStateException.class, wrongClose.get(5, TimeUnit.SECONDS));
            assertEquals(1, ModDirectoryLock.referenceCount(directory));

            Future<Boolean> waiter = executor.submit(() -> {
                try (ModDirectoryLock ignored = ModDirectoryLock.acquire(
                        directory, Duration.ofSeconds(10))) {
                    return true;
                }
            });
            assertTrue(awaitReferenceCount(directory, 2, 5, TimeUnit.SECONDS));
            assertFalse(waiter.isDone(), "错误线程 close 不得释放合法持有权");
            held.close();
            assertTrue(waiter.get(5, TimeUnit.SECONDS));
        } finally {
            held.close();
            shutdown(executor);
        }
        assertEquals(0, ModDirectoryLock.referenceCount(directory));
    }

    @Test
    void l09NormalCloseReleasesReferenceToZero() throws Exception {
        Path directory = root.resolve("l09/mods");
        ModDirectoryLock lock = ModDirectoryLock.acquire(directory);
        assertEquals(1, ModDirectoryLock.referenceCount(directory));
        lock.close();
        assertEquals(0, ModDirectoryLock.referenceCount(directory));
    }

    @Test
    void l10WaiterObtainsLockWhenHolderCloses() throws Exception {
        Path directory = root.resolve("l10/mods");
        ExecutorService executor = Executors.newFixedThreadPool(2);
        ModDirectoryLock held = ModDirectoryLock.acquire(directory);
        CountDownLatch waiterAcquired = new CountDownLatch(1);
        CountDownLatch releaseWaiter = new CountDownLatch(1);
        try {
            Future<Void> waiter = executor.submit(() -> {
                try (ModDirectoryLock ignored = ModDirectoryLock.acquire(
                        directory, Duration.ofSeconds(10))) {
                    waiterAcquired.countDown();
                    if (!releaseWaiter.await(10, TimeUnit.SECONDS)) {
                        throw new IOException("等待释放原等待者超时");
                    }
                }
                return null;
            });
            assertTrue(awaitReferenceCount(directory, 2, 5, TimeUnit.SECONDS));
            assertFalse(waiter.isDone());
            held.close();
            assertTrue(waiterAcquired.await(5, TimeUnit.SECONDS));

            Future<Boolean> third = executor.submit(() -> {
                try (ModDirectoryLock ignored = ModDirectoryLock.acquire(
                        directory, Duration.ofSeconds(10))) {
                    return true;
                }
            });
            assertTrue(awaitReferenceCount(directory, 2, 2, TimeUnit.SECONDS),
                    "第三个线程必须登记到等待者正在持有的同一把锁");
            assertFalse(third.isDone(), "等待者持有期间第三个线程不得越过");
            releaseWaiter.countDown();
            waiter.get(5, TimeUnit.SECONDS);
            assertTrue(third.get(5, TimeUnit.SECONDS));
        } finally {
            releaseWaiter.countDown();
            held.close();
            shutdown(executor);
        }
        assertEquals(0, ModDirectoryLock.referenceCount(directory));
    }

    @Test
    void l11InterleavedWaitersNeverEnterSimultaneously() throws Exception {
        Path directory = root.resolve("l11/mods");
        ExecutorService executor = Executors.newFixedThreadPool(2);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch allEntered = new CountDownLatch(2);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        ModDirectoryLock held = ModDirectoryLock.acquire(directory);
        try {
            Callable<Void> task = () -> {
                try (ModDirectoryLock ignored = ModDirectoryLock.acquire(
                        directory, Duration.ofSeconds(10))) {
                    int concurrent = active.incrementAndGet();
                    maxActive.accumulateAndGet(concurrent, Math::max);
                    firstEntered.countDown();
                    allEntered.countDown();
                    if (!releaseFirst.await(10, TimeUnit.SECONDS)) {
                        throw new IOException("等待临界区释放超时");
                    }
                    active.decrementAndGet();
                }
                return null;
            };
            Future<Void> first = executor.submit(task);
            Future<Void> second = executor.submit(task);
            assertTrue(awaitReferenceCount(directory, 3, 5, TimeUnit.SECONDS));
            held.close();
            assertTrue(firstEntered.await(5, TimeUnit.SECONDS));
            assertTrue(awaitReferenceCount(directory, 2, 5, TimeUnit.SECONDS));
            assertEquals(1, maxActive.get(), "两个等待者不得同时进入临界区");
            assertEquals(1, allEntered.getCount(), "第二个等待者仍必须等待");
            releaseFirst.countDown();
            assertTrue(allEntered.await(5, TimeUnit.SECONDS));
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
            assertEquals(1, maxActive.get());
        } finally {
            releaseFirst.countDown();
            held.close();
            shutdown(executor);
        }
        assertEquals(0, ModDirectoryLock.referenceCount(directory));
    }

    @Test
    void l12InterruptDuringWaitReleasesReference() throws Exception {
        Path directory = root.resolve("l12/mods");
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean interruptedAfterCatch = new AtomicBoolean();
        CountDownLatch started = new CountDownLatch(1);
        ModDirectoryLock held = ModDirectoryLock.acquire(directory);
        Thread waiter = new Thread(() -> {
            started.countDown();
            try (ModDirectoryLock ignored = ModDirectoryLock.acquire(
                    directory, Duration.ofSeconds(30))) {
                // 不应进入。
            } catch (InterruptedException e) {
                failure.set(e);
                interruptedAfterCatch.set(Thread.currentThread().isInterrupted());
            } catch (Throwable e) {
                failure.set(e);
            }
        }, "l12-waiter");
        try {
            waiter.start();
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertTrue(awaitReferenceCount(directory, 2, 5, TimeUnit.SECONDS));
            waiter.interrupt();
            waiter.join(5000);
            assertFalse(waiter.isAlive(), "等待目录锁的线程必须能被中断退出");
            assertInstanceOf(InterruptedException.class, failure.get());
            assertTrue(interruptedAfterCatch.get(), "物理中断后必须保留中断标志");
            assertEquals(1, ModDirectoryLock.referenceCount(directory));
        } finally {
            waiter.interrupt();
            held.close();
        }
        assertEquals(0, ModDirectoryLock.referenceCount(directory));
    }

    @Test
    void l13TokenCancellationExitsWaitWithoutInterrupt() throws Exception {
        Path directory = root.resolve("l13/mods");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        DownloadCancellationToken token = new DownloadCancellationToken();
        AtomicBoolean interruptedAfterCatch = new AtomicBoolean(true);
        ModDirectoryLock held = ModDirectoryLock.acquire(directory);
        try {
            Future<Void> waiter = executor.submit(() -> {
                try (ModDirectoryLock ignored = ModDirectoryLock.acquire(
                        directory, Duration.ofSeconds(30), token)) {
                    return null;
                } catch (InterruptedException e) {
                    interruptedAfterCatch.set(Thread.currentThread().isInterrupted());
                    throw e;
                }
            });
            assertTrue(awaitReferenceCount(directory, 2, 5, TimeUnit.SECONDS));
            assertFalse(waiter.isDone());
            token.cancel();
            ExecutionException failure = assertThrows(
                    ExecutionException.class, () -> waiter.get(5, TimeUnit.SECONDS));
            assertInstanceOf(InterruptedException.class, failure.getCause());
            assertFalse(interruptedAfterCatch.get(), "仅 token 取消不得设置线程中断标志");
            assertEquals(1, ModDirectoryLock.referenceCount(directory));
            held.close();
            assertEquals(0, ModDirectoryLock.referenceCount(directory));
        } finally {
            token.cancel();
            held.close();
            shutdown(executor);
        }
    }

    @Test
    void l14PreCancelledTokenRejectsBeforeEntering() throws Exception {
        Path directory = root.resolve("l14/mods");
        DownloadCancellationToken token = new DownloadCancellationToken();
        token.cancel();
        int entriesBefore = ModDirectoryLock.entryCount();
        assertThrows(InterruptedException.class, () ->
                ModDirectoryLock.acquire(directory, Duration.ofSeconds(1), token));
        assertEquals(0, ModDirectoryLock.referenceCount(directory));
        assertEquals(entriesBefore, ModDirectoryLock.entryCount());
    }

    @Test
    void l15TimeoutReleasesRegisteredReference() throws Exception {
        Path directory = root.resolve("l15/mods");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = ModDirectoryLock.acquire(directory);
        try {
            Future<Void> waiter = executor.submit(() -> {
                assertThrows(InstallationLockTimeoutException.class, () ->
                        ModDirectoryLock.acquire(directory, Duration.ofSeconds(2)));
                return null;
            });
            assertTrue(awaitReferenceCount(directory, 2, 1, TimeUnit.SECONDS));
            waiter.get(5, TimeUnit.SECONDS);
            assertEquals(1, ModDirectoryLock.referenceCount(directory));
        } finally {
            held.close();
            shutdown(executor);
        }
        assertEquals(0, ModDirectoryLock.referenceCount(directory));
    }

    @Test
    void l16LockCanBeReacquiredAfterWaiterTimeout() throws Exception {
        Path directory = root.resolve("l16/mods");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = ModDirectoryLock.acquire(directory);
        try {
            Future<Void> waiter = executor.submit(() -> {
                assertThrows(InstallationLockTimeoutException.class, () ->
                        ModDirectoryLock.acquire(directory, Duration.ofSeconds(2)));
                return null;
            });
            assertTrue(awaitReferenceCount(directory, 2, 1, TimeUnit.SECONDS));
            waiter.get(5, TimeUnit.SECONDS);
            held.close();
            try (ModDirectoryLock reacquired = ModDirectoryLock.acquire(
                    directory, Duration.ofSeconds(2))) {
                assertEquals(1, ModDirectoryLock.referenceCount(directory));
            }
        } finally {
            held.close();
            shutdown(executor);
        }
        assertEquals(0, ModDirectoryLock.referenceCount(directory));
    }

    @Test
    void l17RepeatedDifferentPathsDoNotLeakRegistryEntries() throws Exception {
        int entriesBefore = ModDirectoryLock.entryCount();
        for (int index = 0; index < 1000; index++) {
            Path directory = root.resolve("l17").resolve("p-" + index).resolve("mods");
            try (ModDirectoryLock ignored = ModDirectoryLock.acquire(directory)) {
                // 依次创建并释放。
            }
            assertEquals(0, ModDirectoryLock.referenceCount(directory));
        }
        assertEquals(entriesBefore, ModDirectoryLock.entryCount());
    }

    @Test
    void l18ConcurrentRoundsMaintainStrictMutualExclusion() throws Exception {
        Path directory = root.resolve("l18/mods");
        ExecutorService executor = Executors.newFixedThreadPool(4);
        int rounds = 100;
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(4);
        try {
            for (int thread = 0; thread < 4; thread++) {
                executor.submit(() -> {
                    try {
                        start.await();
                        for (int round = 0; round < rounds; round++) {
                            try (ModDirectoryLock ignored = ModDirectoryLock.acquire(
                                    directory, Duration.ofSeconds(30))) {
                                int concurrent = active.incrementAndGet();
                                maxActive.accumulateAndGet(concurrent, Math::max);
                                for (int spin = 0; spin < 20; spin++) {
                                    Thread.onSpinWait();
                                }
                                active.decrementAndGet();
                            }
                        }
                    } finally {
                        done.countDown();
                    }
                    return null;
                });
            }
            start.countDown();
            assertTrue(done.await(30, TimeUnit.SECONDS), "并发轮次未在超时内结束");
            assertEquals(1, maxActive.get(), "同一目录临界区并发度必须严格为 1");
        } finally {
            shutdown(executor);
        }
        assertEquals(0, ModDirectoryLock.referenceCount(directory));
    }

    @Test
    void l19OldHandleCloseCannotBreakNewGeneration() throws Exception {
        Path directory = root.resolve("l19/mods");
        ModDirectoryLock old = ModDirectoryLock.acquire(directory);
        old.close();

        ModDirectoryLock current = ModDirectoryLock.acquire(directory);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            old.close();
            assertEquals(1, ModDirectoryLock.referenceCount(directory));
            Future<Boolean> waiter = executor.submit(() -> {
                try (ModDirectoryLock ignored = ModDirectoryLock.acquire(
                        directory, Duration.ofSeconds(10))) {
                    return true;
                }
            });
            assertTrue(awaitReferenceCount(directory, 2, 5, TimeUnit.SECONDS));
            assertFalse(waiter.isDone(), "旧句柄重复关闭不得删除新一代锁");
            current.close();
            assertTrue(waiter.get(5, TimeUnit.SECONDS));
        } finally {
            current.close();
            shutdown(executor);
        }
        assertEquals(0, ModDirectoryLock.referenceCount(directory));
    }

    @Test
    void l20IllegalArgumentsAndZeroTimeoutAreExplicit() throws Exception {
        Path directory = root.resolve("l20/mods");
        int entriesBefore = ModDirectoryLock.entryCount();
        try (ModDirectoryLock ignored = ModDirectoryLock.acquire(directory, Duration.ZERO)) {
            assertEquals(1, ModDirectoryLock.referenceCount(directory));
        }
        assertEquals(entriesBefore, ModDirectoryLock.entryCount());

        ModDirectoryLock held = ModDirectoryLock.acquire(directory);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Void> waiter = executor.submit(() -> {
                assertThrows(InstallationLockTimeoutException.class, () ->
                        ModDirectoryLock.acquire(directory, Duration.ZERO));
                return null;
            });
            waiter.get(5, TimeUnit.SECONDS);
            assertEquals(1, ModDirectoryLock.referenceCount(directory));
            assertThrows(NullPointerException.class, () -> ModDirectoryLock.acquire(null));
            assertThrows(NullPointerException.class, () ->
                    ModDirectoryLock.acquire(directory, (Duration) null));
            assertThrows(IllegalArgumentException.class, () ->
                    ModDirectoryLock.acquire(directory, Duration.ofNanos(-1)));
            assertThrows(NullPointerException.class, () ->
                    ModDirectoryLock.acquire(directory, (DownloadCancellationToken) null));
            assertThrows(NullPointerException.class, () ->
                    ModDirectoryLock.acquire(directory, Duration.ofSeconds(1), null));
            assertThrows(NullPointerException.class, () ->
                    ModDirectoryLock.acquire(directory, null, new DownloadCancellationToken()));
        } finally {
            held.close();
            shutdown(executor);
        }
        assertEquals(0, ModDirectoryLock.referenceCount(directory));
        assertEquals(entriesBefore, ModDirectoryLock.entryCount());
    }

    private static boolean awaitReferenceCount(Path directory, int expected,
                                               long timeout, TimeUnit unit) {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (ModDirectoryLock.referenceCount(directory) < expected) {
            if (System.nanoTime() - deadline >= 0) {
                return false;
            }
            Thread.onSpinWait();
        }
        return true;
    }

    private static void shutdown(ExecutorService executor) throws InterruptedException {
        executor.shutdownNow();
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS),
                "测试执行器未在超时内结束");
    }
}
