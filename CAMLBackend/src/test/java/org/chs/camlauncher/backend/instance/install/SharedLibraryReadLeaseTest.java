package org.chs.camlauncher.backend.instance.install;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SharedLibraryReadLeaseTest {
    @TempDir
    Path gameDirectory;

    @Test
    void multipleReadersBlockWriter() throws Exception {
        Path libraries = gameDirectory.resolve("libraries");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch writerAcquired = new CountDownLatch(1);
        SharedLibraryReadLease first = SharedLibraryReadLease.acquire(libraries);
        SharedLibraryReadLease second = SharedLibraryReadLease.acquire(libraries);
        try {
            Future<?> writer = executor.submit(() -> {
                try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries)) {
                    transaction.commit();
                    writerAcquired.countDown();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });

            assertFalse(writerAcquired.await(200, TimeUnit.MILLISECONDS));
            first.close();
            assertFalse(writerAcquired.await(200, TimeUnit.MILLISECONDS));
            second.close();
            assertTrue(writerAcquired.await(5, TimeUnit.SECONDS));
            writer.get(5, TimeUnit.SECONDS);
        } finally {
            first.close();
            second.close();
            executor.shutdownNow();
        }
    }

    @Test
    void writerBlocksNewReaderUntilReleased() throws Exception {
        Path libraries = gameDirectory.resolve("libraries");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch readerAcquired = new CountDownLatch(1);
        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries)) {
            transaction.commit();
            Future<?> reader = executor.submit(() -> {
                try (SharedLibraryReadLease ignored = SharedLibraryReadLease.acquire(libraries)) {
                    readerAcquired.countDown();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });

            assertFalse(readerAcquired.await(200, TimeUnit.MILLISECONDS));
            transaction.close();
            assertTrue(readerAcquired.await(5, TimeUnit.SECONDS));
            reader.get(5, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }
}
