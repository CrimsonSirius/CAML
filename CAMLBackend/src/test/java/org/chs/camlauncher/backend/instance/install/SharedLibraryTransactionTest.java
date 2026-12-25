package org.chs.camlauncher.backend.instance.install;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SharedLibraryTransactionTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void replacesSameSizeDifferentContentAndRestoresOnRollback() throws Exception {
        Path libraries = temporaryDirectory.resolve("libraries");
        Path staged = temporaryDirectory.resolve("staged");
        Path target = libraries.resolve("org/example/demo/1.0/demo-1.0.jar");
        Path source = staged.resolve("org/example/demo/1.0/demo-1.0.jar");
        Files.createDirectories(target.getParent());
        Files.createDirectories(source.getParent());
        Files.writeString(target, "old-content", StandardCharsets.UTF_8);
        Files.writeString(source, "new-content", StandardCharsets.UTF_8);
        assertEquals(Files.size(source), Files.size(target));

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries)) {
            transaction.merge(staged);
            transaction.materialize();
            assertEquals("new-content", Files.readString(target));
        }

        assertEquals("old-content", Files.readString(target));
    }

    @Test
    void commitKeepsReplacement() throws Exception {
        Path libraries = temporaryDirectory.resolve("libraries");
        Path staged = temporaryDirectory.resolve("staged");
        Path replaced = libraries.resolve("org/example/demo/1.0/demo-1.0.jar");
        Files.createDirectories(replaced.getParent());
        Files.createDirectories(staged.resolve("org/example/demo/1.0"));
        Files.writeString(replaced, "old", StandardCharsets.UTF_8);
        Files.writeString(staged.resolve("org/example/demo/1.0/demo-1.0.jar"),
                "new", StandardCharsets.UTF_8);

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries)) {
            transaction.merge(staged);
            transaction.commit();
        }

        assertEquals("new", Files.readString(replaced));
    }

    @Test
    void rollbackDeletesCreatedFile() throws Exception {
        Path libraries = temporaryDirectory.resolve("libraries");
        Path staged = temporaryDirectory.resolve("staged");
        Path created = libraries.resolve("org/example/new/1.0/new-1.0.jar");
        Files.createDirectories(staged.resolve("org/example/new/1.0"));
        Files.writeString(staged.resolve("org/example/new/1.0/new-1.0.jar"),
                "created", StandardCharsets.UTF_8);

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries)) {
            transaction.merge(staged);
            transaction.materialize();
            assertTrue(Files.isRegularFile(created));
        }

        assertFalse(Files.exists(created));
    }

    @Test
    void skipsIdenticalContent() throws Exception {
        Path libraries = temporaryDirectory.resolve("libraries");
        Path staged = temporaryDirectory.resolve("staged");
        Path target = libraries.resolve("org/example/demo/1.0/demo-1.0.jar");
        Path source = staged.resolve("org/example/demo/1.0/demo-1.0.jar");
        Files.createDirectories(target.getParent());
        Files.createDirectories(source.getParent());
        Files.writeString(target, "same", StandardCharsets.UTF_8);
        Files.writeString(source, "same", StandardCharsets.UTF_8);
        long modified = Files.getLastModifiedTime(target).toMillis();

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries)) {
            transaction.merge(staged);
            transaction.commit();
        }

        assertEquals(modified, Files.getLastModifiedTime(target).toMillis());
        assertEquals("same", Files.readString(target));
    }

    @Test
    void recoversUncommittedTransactionLeftByCrash() throws Exception {
        Path libraries = temporaryDirectory.resolve("libraries");
        Path staged = temporaryDirectory.resolve("staged");
        Path target = libraries.resolve("org/example/demo/1.0/demo-1.0.jar");
        Path source = staged.resolve("org/example/demo/1.0/demo-1.0.jar");
        Files.createDirectories(target.getParent());
        Files.createDirectories(source.getParent());
        Files.writeString(target, "old", StandardCharsets.UTF_8);
        Files.writeString(source, "new", StandardCharsets.UTF_8);

        SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries);
        transaction.merge(staged);
        transaction.materialize();
        transaction.abandonWithoutCleanupForTest();
        assertEquals("new", Files.readString(target));

        SharedLibraryTransaction.recover(libraries);
        assertEquals("old", Files.readString(target));
    }

    @Test
    void trackRestoresExistingFileOverwrittenByDownloadOnRollback() throws Exception {
        Path libraries = temporaryDirectory.resolve("libraries");
        Path target = libraries.resolve("org/example/demo/1.0/demo-1.0.jar");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "old", StandardCharsets.UTF_8);

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries)) {
            transaction.track(target);
            Files.writeString(target, "downloaded", StandardCharsets.UTF_8);
        }

        assertEquals("old", Files.readString(target));
    }

    @Test
    void trackDeletesFileCreatedByDownloadOnRollback() throws Exception {
        Path libraries = temporaryDirectory.resolve("libraries");
        Path target = libraries.resolve("org/example/demo/1.0/demo-1.0.jar");
        Files.createDirectories(target.getParent());

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries)) {
            transaction.track(target);
            Files.writeString(target, "downloaded", StandardCharsets.UTF_8);
        }

        assertFalse(Files.exists(target));
    }

    @Test
    void keepsCommittedTransactionAfterCrash() throws Exception {
        Path libraries = temporaryDirectory.resolve("libraries");
        Path staged = temporaryDirectory.resolve("staged");
        Path target = libraries.resolve("org/example/demo/1.0/demo-1.0.jar");
        Path source = staged.resolve("org/example/demo/1.0/demo-1.0.jar");
        Files.createDirectories(target.getParent());
        Files.createDirectories(source.getParent());
        Files.writeString(target, "old", StandardCharsets.UTF_8);
        Files.writeString(source, "new", StandardCharsets.UTF_8);

        SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries);
        transaction.merge(staged);
        transaction.commit();
        transaction.abandonWithoutCleanupForTest();

        try (SharedLibraryTransaction ignored = SharedLibraryTransaction.begin(libraries)) {
            // 已提交事务只清理备份
        }
        assertEquals("new", Files.readString(target));
    }

    @Test
    void blocksAnotherThreadUntilTransactionCloses() throws Exception {
        Path libraries = temporaryDirectory.resolve("libraries");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch acquired = new CountDownLatch(1);
        SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries);
        transaction.commit();
        boolean released = false;
        try {
            Future<?> other = executor.submit(() -> {
                try (SharedLibraryTransaction ignored = SharedLibraryTransaction.begin(libraries)) {
                    ignored.commit();
                    acquired.countDown();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });

            assertFalse(acquired.await(200, TimeUnit.MILLISECONDS));
            transaction.close();
            released = true;
            assertTrue(acquired.await(5, TimeUnit.SECONDS));
            other.get(5, TimeUnit.SECONDS);
        } finally {
            if (!released) {
                transaction.close();
            }
            executor.shutdownNow();
        }
    }

    @Test
    void mergeDefersWriteLockUntilMaterialize() throws Exception {
        Path libraries = temporaryDirectory.resolve("libraries");
        Path staged = temporaryDirectory.resolve("staged");
        Files.createDirectories(staged.resolve("org/example/deferred/1.0"));
        Files.writeString(staged.resolve("org/example/deferred/1.0/deferred-1.0.jar"),
                "deferred", StandardCharsets.UTF_8);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch writerFinished = new CountDownLatch(1);
        try (SharedLibraryTransaction staging = SharedLibraryTransaction.begin(libraries)) {
            staging.merge(staged);
            Future<?> writer = executor.submit(() -> {
                try (SharedLibraryTransaction other = SharedLibraryTransaction.begin(libraries)) {
                    other.commit();
                    writerFinished.countDown();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });

            assertTrue(writerFinished.await(5, TimeUnit.SECONDS),
                    "未 materialize 的暂存库不应占用共享库写锁");
            writer.get(5, TimeUnit.SECONDS);
            staging.materialize();
            staging.commit();
        } finally {
            executor.shutdownNow();
        }
        assertTrue(Files.isRegularFile(
                libraries.resolve("org/example/deferred/1.0/deferred-1.0.jar")));
    }

    @Test
    void mergeCopiesStagingBeforeCallerDeletesIt() throws Exception {
        Path libraries = temporaryDirectory.resolve("libraries");
        Path staged = temporaryDirectory.resolve("staged-copy");
        Path source = staged.resolve("org/example/copied/1.0/copied-1.0.jar");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "copied", StandardCharsets.UTF_8);

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries)) {
            transaction.merge(staged);
            try (var paths = Files.walk(staged)) {
                for (Path path : paths.sorted((left, right) -> right.compareTo(left)).toList()) {
                    Files.deleteIfExists(path);
                }
            }
            transaction.materialize();
            transaction.commit();
        }

        assertEquals("copied", Files.readString(
                libraries.resolve("org/example/copied/1.0/copied-1.0.jar")));
    }

    @Test
    void pendingLibraryFileUsesLatestRegisteredVersion() throws Exception {
        Path libraries = temporaryDirectory.resolve("libraries");
        Path first = temporaryDirectory.resolve("first");
        Path second = temporaryDirectory.resolve("second");
        Path relative = Path.of("org/example/demo/1.0/demo-1.0.jar");
        Path target = libraries.resolve(relative);
        Files.createDirectories(first.resolve(relative).getParent());
        Files.createDirectories(second.resolve(relative).getParent());
        Files.writeString(first.resolve(relative), "first", StandardCharsets.UTF_8);
        Files.writeString(second.resolve(relative), "second", StandardCharsets.UTF_8);

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries)) {
            transaction.merge(first);
            transaction.merge(second);
            Path pending = transaction.pendingLibraryFile(target);
            assertNotNull(pending);
            assertEquals("second", Files.readString(pending));
            assertEquals("second", Files.readString(
                    transaction.pendingLibraryFile(target.toAbsolutePath().normalize())));
            assertNull(transaction.pendingLibraryFile(
                    temporaryDirectory.resolve("outside.jar")));
            assertFalse(Files.exists(target));
            transaction.materialize();
            assertEquals("second", Files.readString(target));
            transaction.commit();
        }
    }

    @Test
    void mergeSelectedRegistersOnlyRequestedFilesAndRestoresOnRollback() throws Exception {
        Path libraries = temporaryDirectory.resolve("libraries");
        Path staged = temporaryDirectory.resolve("staged-selected");
        Path selectedRelative = Path.of("org/example/selected/1.0/selected-1.0.jar");
        Path unrelatedRelative = Path.of("org/example/unrelated/1.0/unrelated-1.0.jar");
        Path target = libraries.resolve(selectedRelative);
        Path unrelated = libraries.resolve(unrelatedRelative);
        Files.createDirectories(target.getParent());
        Files.createDirectories(unrelated.getParent());
        Files.writeString(target, "old", StandardCharsets.UTF_8);
        Files.writeString(unrelated, "existing-unrelated", StandardCharsets.UTF_8);
        Files.createDirectories(staged.resolve(selectedRelative).getParent());
        Files.createDirectories(staged.resolve(unrelatedRelative).getParent());
        Files.writeString(staged.resolve(selectedRelative), "new", StandardCharsets.UTF_8);
        Files.writeString(staged.resolve(unrelatedRelative), "staged-unrelated",
                StandardCharsets.UTF_8);

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries)) {
            SharedLibraryTransaction.PendingLibraryValidator validator = file -> { };
            transaction.mergeSelected(staged, Map.of(selectedRelative, List.of(validator)));
            Path pending = transaction.pendingLibraryFile(target);
            assertNotNull(pending);
            assertEquals("new", Files.readString(pending));
            assertNull(transaction.pendingLibraryFile(unrelated));
            assertEquals("old", Files.readString(target));
            transaction.materialize();
            assertEquals("new", Files.readString(target));
            assertEquals("existing-unrelated", Files.readString(unrelated));
        }

        assertEquals("old", Files.readString(target));
        assertEquals("existing-unrelated", Files.readString(unrelated));
    }

    @Test
    void mergeSelectedValidatesCopiedPendingFileAndRejectsWholeBatch() throws Exception {
        Path libraries = temporaryDirectory.resolve("libraries");
        Path staged = temporaryDirectory.resolve("staged-validated");
        Path firstRelative = Path.of("org/example/first/1.0/first-1.0.jar");
        Path secondRelative = Path.of("org/example/second/1.0/second-1.0.jar");
        Path sourceFirst = staged.resolve(firstRelative);
        Files.createDirectories(sourceFirst.getParent());
        Files.createDirectories(staged.resolve(secondRelative).getParent());
        Files.writeString(sourceFirst, "first", StandardCharsets.UTF_8);
        Files.writeString(staged.resolve(secondRelative), "second", StandardCharsets.UTF_8);
        AtomicInteger validations = new AtomicInteger();
        Map<Path, List<SharedLibraryTransaction.PendingLibraryValidator>> selected =
                new LinkedHashMap<>();
        selected.put(firstRelative, List.of(
                file -> {
                    assertFalse(file.toAbsolutePath().normalize()
                            .equals(sourceFirst.toAbsolutePath().normalize()));
                    assertEquals("first", Files.readString(file));
                    validations.incrementAndGet();
                },
                file -> validations.incrementAndGet()
        ));
        selected.put(secondRelative, List.of(file -> {
            throw new IOException("reject second");
        }));

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries)) {
            IOException failure = assertThrows(IOException.class,
                    () -> transaction.mergeSelected(staged, selected));
            assertEquals("reject second", failure.getMessage());
            assertEquals(2, validations.get());
            assertFalse(transaction.holdsWriteLock());
            assertNull(transaction.pendingLibraryFile(libraries.resolve(firstRelative)));
            assertNull(transaction.pendingLibraryFile(libraries.resolve(secondRelative)));
        }
        assertFalse(Files.exists(libraries.resolve(firstRelative)));
        assertFalse(Files.exists(libraries.resolve(secondRelative)));
    }

    @Test
    void pendingLibrariesAreScopedToTheTransaction() throws Exception {
        Path libraries = temporaryDirectory.resolve("libraries");
        Path staged = temporaryDirectory.resolve("staged-scoped");
        Path relative = Path.of("org/example/scoped/1.0/scoped-1.0.jar");
        Path target = libraries.resolve(relative);
        Files.createDirectories(staged.resolve(relative).getParent());
        Files.writeString(staged.resolve(relative), "scoped", StandardCharsets.UTF_8);

        try (SharedLibraryTransaction first = SharedLibraryTransaction.begin(libraries)) {
            first.merge(staged);
            assertNotNull(first.pendingLibraryFile(target));
        }
        try (SharedLibraryTransaction second = SharedLibraryTransaction.begin(libraries)) {
            assertNull(second.pendingLibraryFile(target));
        }
        assertFalse(Files.exists(target));
    }

    @Test
    void mergeSelectedRejectsPathTraversalAndMissingFiles() throws Exception {
        Path libraries = temporaryDirectory.resolve("libraries");
        Path staged = temporaryDirectory.resolve("staged-invalid");
        Files.createDirectories(staged);

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries)) {
            SharedLibraryTransaction.PendingLibraryValidator validator = file -> { };
            assertThrows(IOException.class, () -> transaction.mergeSelected(
                    staged, Map.of(Path.of("../outside.jar"), List.of(validator))));
            assertThrows(IOException.class, () -> transaction.mergeSelected(
                    staged, Map.of(Path.of("org/example/missing.jar"), List.of(validator))));
        }
    }
}
