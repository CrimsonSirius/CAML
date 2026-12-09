package org.chs.camlauncher.backend.instance.install;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstanceInstallLockTest {
    @TempDir
    Path gameDirectory;

    @Test
    void allowsReentrantAcquisitionInSameThread() throws Exception {
        try (InstanceInstallLock outer = InstanceInstallLock.acquire(gameDirectory, "instance");
             InstanceInstallLock inner = InstanceInstallLock.acquire(gameDirectory, "instance")) {
            assertTrue(outer != inner);
        }
    }

    @Test
    void blocksAnotherThreadUntilReleased() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch acquired = new CountDownLatch(1);
        InstanceInstallLock lock = InstanceInstallLock.acquire(gameDirectory, "instance");
        boolean released = false;
        try {
            Future<?> other = executor.submit(() -> {
                try (InstanceInstallLock second = InstanceInstallLock.acquire(
                        gameDirectory, "instance")) {
                    acquired.countDown();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });

            assertFalse(acquired.await(200, TimeUnit.MILLISECONDS));
            lock.close();
            released = true;
            assertTrue(acquired.await(5, TimeUnit.SECONDS));
            other.get(5, TimeUnit.SECONDS);
        } finally {
            if (!released) {
                lock.close();
            }
            executor.shutdownNow();
        }
    }

    @Test
    void reportsTimeoutWithInstanceTarget() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch acquired = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<?> holder = executor.submit(() -> {
            try (InstanceInstallLock ignored = InstanceInstallLock.acquire(
                    gameDirectory, "busy-instance")) {
                acquired.countDown();
                release.await(5, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        try {
            assertTrue(acquired.await(5, TimeUnit.SECONDS));
            InstallationLockTimeoutException error = assertThrows(
                    InstallationLockTimeoutException.class,
                    () -> InstanceInstallLock.acquire(
                            gameDirectory, "busy-instance", Duration.ofMillis(80)));
            assertTrue(error.getMessage().contains("busy-instance"));
        } finally {
            release.countDown();
            holder.get(5, TimeUnit.SECONDS);
            executor.shutdownNow();
        }
    }
}
