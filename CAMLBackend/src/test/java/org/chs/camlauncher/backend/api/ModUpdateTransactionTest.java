package org.chs.camlauncher.backend.api;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModUpdateTransactionTest {
    @TempDir
    Path root;

    @Test
    void t01NormalDifferentNameUpdate() throws Exception {
        Path mods = modsDirectory(root);
        Path oldFile = mods.resolve("old.jar");
        writeText(oldFile, "old-mod");
        byte[] content = utf8("new-mod");
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger downloads = new AtomicInteger();
        AtomicInteger persists = new AtomicInteger();
        AtomicReference<Boolean> persistedDisabled = new AtomicReference<>();

        Path target = ModUpdateTransaction.execute(
                mods,
                "old.jar",
                "new.jar",
                new DownloadCancellationToken(),
                () -> {
                    reads.incrementAndGet();
                    return false;
                },
                destination -> {
                    downloads.incrementAndGet();
                    Files.write(destination, content);
                },
                disabled -> {
                    persists.incrementAndGet();
                    persistedDisabled.set(disabled);
                });

        assertEquals(mods.resolve("new.jar"), target);
        assertFalse(Files.exists(oldFile));
        assertArrayEquals(content, Files.readAllBytes(target));
        assertEquals(2, reads.get());
        assertEquals(1, downloads.get());
        assertEquals(1, persists.get());
        assertEquals(Boolean.FALSE, persistedDisabled.get());
        assertEquals(List.of("new.jar"), entryNames(mods));
        assertNoStaging(mods);
    }

    @Test
    void t02NormalSameNameUpdate() throws Exception {
        Path mods = modsDirectory(root);
        Path oldFile = mods.resolve("old.jar");
        writeText(oldFile, "old-mod");
        byte[] content = utf8("new-mod");
        AtomicInteger persists = new AtomicInteger();

        Path target = ModUpdateTransaction.execute(
                mods,
                "old.jar",
                "old.jar",
                new DownloadCancellationToken(),
                () -> false,
                destination -> Files.write(destination, content),
                disabled -> persists.incrementAndGet());

        assertEquals(oldFile, target);
        assertArrayEquals(content, Files.readAllBytes(oldFile));
        assertEquals(1, persists.get());
        assertEquals(List.of("old.jar"), entryNames(mods));
        assertNoStaging(mods);
    }

    @Test
    void t03DisabledSuffixSourceStaysDisabled() throws Exception {
        Path mods = modsDirectory(root);
        Path oldFile = mods.resolve("old.jar.disabled");
        writeText(oldFile, "old-mod");
        byte[] content = utf8("new-mod");
        AtomicReference<Boolean> persistedDisabled = new AtomicReference<>();

        Path target = ModUpdateTransaction.execute(
                mods,
                "old.jar",
                "new.jar",
                new DownloadCancellationToken(),
                () -> false,
                destination -> Files.write(destination, content),
                disabled -> persistedDisabled.set(disabled));

        assertEquals(mods.resolve("new.jar.disabled"), target);
        assertFalse(Files.exists(oldFile));
        assertArrayEquals(content, Files.readAllBytes(target));
        assertEquals(Boolean.TRUE, persistedDisabled.get());
        assertEquals(List.of("new.jar.disabled"), entryNames(mods));
        assertNoStaging(mods);
    }

    @Test
    void t04ConfiguredDisabledModPublishesDisabledTarget() throws Exception {
        Path mods = modsDirectory(root);
        Path oldFile = mods.resolve("old.jar");
        writeText(oldFile, "old-mod");
        byte[] content = utf8("new-mod");
        AtomicReference<Boolean> persistedDisabled = new AtomicReference<>();

        Path target = ModUpdateTransaction.execute(
                mods,
                "old.jar",
                "new.jar",
                new DownloadCancellationToken(),
                () -> true,
                destination -> Files.write(destination, content),
                disabled -> persistedDisabled.set(disabled));

        assertEquals(mods.resolve("new.jar.disabled"), target);
        assertFalse(Files.exists(oldFile));
        assertArrayEquals(content, Files.readAllBytes(target));
        assertEquals(Boolean.TRUE, persistedDisabled.get());
        assertEquals(List.of("new.jar.disabled"), entryNames(mods));
        assertNoStaging(mods);
    }

    @Test
    void t05ConfiguredReadFailurePreservesExceptionAndSkipsDownload() throws Exception {
        Path mods = modsDirectory(root);
        Path oldFile = mods.resolve("old.jar");
        writeText(oldFile, "old-mod");
        IOException expected = new IOException("read failed");
        AtomicInteger downloads = new AtomicInteger();
        AtomicInteger persists = new AtomicInteger();

        IOException thrown = assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "old.jar",
                        "new.jar",
                        new DownloadCancellationToken(),
                        () -> {
                            throw expected;
                        },
                        destination -> downloads.incrementAndGet(),
                        disabled -> persists.incrementAndGet()));

        assertSame(expected, thrown);
        assertEquals(0, downloads.get());
        assertEquals(0, persists.get());
        assertEquals("old-mod", readText(oldFile));
        assertFalse(Files.exists(mods.resolve("new.jar")));
        assertNoStaging(mods);
    }

    @Test
    void t06DownloadFailurePreservesExceptionAndCleansStaging() throws Exception {
        Path mods = modsDirectory(root);
        Path oldFile = mods.resolve("old.jar");
        writeText(oldFile, "old-mod");
        IOException expected = new IOException("download failed");
        AtomicInteger persists = new AtomicInteger();

        IOException thrown = assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "old.jar",
                        "new.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> {
                            Files.write(destination, utf8("partial"));
                            throw expected;
                        },
                        disabled -> persists.incrementAndGet()));

        assertSame(expected, thrown);
        assertEquals("old-mod", readText(oldFile));
        assertFalse(Files.exists(mods.resolve("new.jar")));
        assertEquals(0, persists.get());
        assertEquals(List.of("old.jar"), entryNames(mods));
        assertNoStaging(mods);
    }

    @Test
    void t07DownloadInterruptionPropagatesUnchanged() throws Exception {
        Path mods = modsDirectory(root);
        Path oldFile = mods.resolve("old.jar");
        writeText(oldFile, "old-mod");
        InterruptedException expected = new InterruptedException("interrupted");
        AtomicInteger persists = new AtomicInteger();

        InterruptedException thrown = assertThrows(InterruptedException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "old.jar",
                        "new.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> {
                            Files.write(destination, utf8("partial"));
                            throw expected;
                        },
                        disabled -> persists.incrementAndGet()));

        assertSame(expected, thrown);
        assertEquals("old-mod", readText(oldFile));
        assertFalse(Files.exists(mods.resolve("new.jar")));
        assertEquals(0, persists.get());
        assertEquals(List.of("old.jar"), entryNames(mods));
        assertNoStaging(mods);
    }

    @Test
    void t08CancelDuringDownloadStopsBeforeCommit() throws Exception {
        Path mods = modsDirectory(root);
        Path oldFile = mods.resolve("old.jar");
        writeText(oldFile, "old-mod");
        DownloadCancellationToken token = new DownloadCancellationToken();
        byte[] content = utf8("new-mod");
        AtomicInteger persists = new AtomicInteger();

        assertThrows(InterruptedException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "old.jar",
                        "new.jar",
                        token,
                        () -> false,
                        destination -> {
                            Files.write(destination, content);
                            token.cancel();
                        },
                        disabled -> persists.incrementAndGet()));

        assertEquals("old-mod", readText(oldFile));
        assertFalse(Files.exists(mods.resolve("new.jar")));
        assertEquals(0, persists.get());
        assertEquals(List.of("old.jar"), entryNames(mods));
        assertNoStaging(mods);
    }

    @Test
    void t09InitialTargetConflictSkipsAllCallbacks() throws Exception {
        Path mods = modsDirectory(root);
        Path oldFile = mods.resolve("old.jar");
        Path targetFile = mods.resolve("new.jar");
        writeText(oldFile, "old-mod");
        writeText(targetFile, "existing-new");
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger downloads = new AtomicInteger();
        AtomicInteger persists = new AtomicInteger();

        assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "old.jar",
                        "new.jar",
                        new DownloadCancellationToken(),
                        () -> {
                            reads.incrementAndGet();
                            return false;
                        },
                        destination -> downloads.incrementAndGet(),
                        disabled -> persists.incrementAndGet()));

        assertEquals(0, reads.get());
        assertEquals(0, downloads.get());
        assertEquals(0, persists.get());
        assertEquals("old-mod", readText(oldFile));
        assertEquals("existing-new", readText(targetFile));
        assertNoStaging(mods);
    }

    @Test
    void t10SameNamePersistFailureRestoresOldFile() throws Exception {
        Path mods = modsDirectory(root);
        Path target = mods.resolve("old.jar");
        writeText(target, "old-mod");
        byte[] content = utf8("new-mod");
        IOException expected = new IOException("persist failed");

        IOException thrown = assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "old.jar",
                        "old.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> Files.write(destination, content),
                        disabled -> {
                            assertEquals("new-mod", readText(target));
                            throw expected;
                        }));

        assertSame(expected, thrown);
        assertEquals(0, thrown.getSuppressed().length);
        assertEquals("old-mod", readText(target));
        assertEquals(List.of("old.jar"), entryNames(mods));
        assertNoStaging(mods);
    }

    @Test
    void t11DifferentNamePersistFailureRestoresSourceAndRemovesTarget() throws Exception {
        Path mods = modsDirectory(root);
        Path oldFile = mods.resolve("old.jar");
        Path newFile = mods.resolve("new.jar");
        writeText(oldFile, "old-mod");
        byte[] content = utf8("new-mod");
        IOException expected = new IOException("persist failed");

        IOException thrown = assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "old.jar",
                        "new.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> Files.write(destination, content),
                        disabled -> {
                            assertFalse(Files.exists(oldFile));
                            assertTrue(Files.exists(newFile));
                            assertEquals("new-mod", readText(newFile));
                            throw expected;
                        }));

        assertSame(expected, thrown);
        assertEquals(0, thrown.getSuppressed().length);
        assertEquals("old-mod", readText(oldFile));
        assertFalse(Files.exists(newFile));
        assertEquals(List.of("old.jar"), entryNames(mods));
        assertNoStaging(mods);
    }

    @Test
    void t12PersistRuntimeExceptionRollsBackSameAndDifferentName() throws Exception {
        assertRuntimeExceptionRollback(true);
        assertRuntimeExceptionRollback(false);
    }

    @Test
    void t13SameNameForeignReplacementIsNotOverwritten() throws Exception {
        Path mods = modsDirectory(root);
        Path target = mods.resolve("old.jar");
        writeText(target, "old-mod");
        byte[] content = utf8("new-mod");
        IOException expected = new IOException("persist failed");
        AtomicReference<Object> foreignKey = new AtomicReference<>();

        IOException thrown = assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "old.jar",
                        "old.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> Files.write(destination, content),
                        disabled -> {
                            assertEquals("new-mod", readText(target));
                            Path foreign = root.resolve("foreign-t13.jar");
                            Files.write(foreign, content);
                            Object keyBefore = fileKeyOf(foreign);
                            Files.move(foreign, target, StandardCopyOption.REPLACE_EXISTING);
                            Object keyAfter = fileKeyOf(target);
                            if (keyBefore != null) {
                                assertEquals(keyBefore, keyAfter);
                            }
                            foreignKey.set(keyAfter);
                            throw expected;
                        }));

        assertSame(expected, thrown);
        assertEquals("new-mod", readText(target));
        Object finalKey = fileKeyOf(target);
        if (foreignKey.get() != null) {
            assertEquals(foreignKey.get(), finalKey);
        }
        assertTrue(thrown.getSuppressed().length > 0);
        List<Path> staging = stagingDirectories(mods);
        assertEquals(1, staging.size());
        assertTrue(Files.isRegularFile(staging.getFirst().resolve("backup").resolve("old.jar")));
        assertEquals("old-mod", readText(staging.getFirst().resolve("backup").resolve("old.jar")));
    }

    @Test
    void t14DifferentNameForeignReplacementIsNotDeleted() throws Exception {
        Path mods = modsDirectory(root);
        Path oldFile = mods.resolve("old.jar");
        Path target = mods.resolve("new.jar");
        writeText(oldFile, "old-mod");
        byte[] content = utf8("new-mod");
        IOException expected = new IOException("persist failed");
        AtomicReference<Object> foreignKey = new AtomicReference<>();

        IOException thrown = assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "old.jar",
                        "new.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> Files.write(destination, content),
                        disabled -> {
                            assertFalse(Files.exists(oldFile));
                            assertEquals("new-mod", readText(target));
                            Path foreign = root.resolve("foreign-t14.jar");
                            Files.write(foreign, content);
                            Object keyBefore = fileKeyOf(foreign);
                            Files.move(foreign, target, StandardCopyOption.REPLACE_EXISTING);
                            Object keyAfter = fileKeyOf(target);
                            if (keyBefore != null) {
                                assertEquals(keyBefore, keyAfter);
                            }
                            foreignKey.set(keyAfter);
                            throw expected;
                        }));

        assertSame(expected, thrown);
        assertEquals("old-mod", readText(oldFile));
        assertEquals("new-mod", readText(target));
        Object finalKey = fileKeyOf(target);
        if (foreignKey.get() != null) {
            assertEquals(foreignKey.get(), finalKey);
        }
        assertTrue(thrown.getSuppressed().length > 0);
        assertEquals(1, stagingDirectories(mods).size());
    }

    @Test
    void t15SameIdentityContentChangeIsNotRolledBack() throws Exception {
        Path mods = modsDirectory(root);
        Path target = mods.resolve("old.jar");
        writeText(target, "old-mod");
        byte[] content = utf8("new-mod");
        IOException expected = new IOException("persist failed");
        AtomicReference<Object> publishedKey = new AtomicReference<>();

        IOException thrown = assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "old.jar",
                        "old.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> Files.write(destination, content),
                        disabled -> {
                            assertEquals("new-mod", readText(target));
                            Object keyBefore = fileKeyOf(target);
                            Files.writeString(target, "bad-mod", StandardCharsets.UTF_8,
                                    StandardOpenOption.TRUNCATE_EXISTING,
                                    StandardOpenOption.WRITE);
                            Object keyAfter = fileKeyOf(target);
                            if (keyBefore != null) {
                                assertEquals(keyBefore, keyAfter);
                            }
                            publishedKey.set(keyAfter);
                            throw expected;
                        }));

        assertSame(expected, thrown);
        assertEquals("bad-mod", readText(target));
        if (publishedKey.get() != null) {
            assertEquals(publishedKey.get(), fileKeyOf(target));
        }
        assertTrue(thrown.getSuppressed().length > 0);
        List<Path> staging = stagingDirectories(mods);
        assertEquals(1, staging.size());
        assertTrue(Files.isRegularFile(staging.getFirst().resolve("backup").resolve("old.jar")));
    }

    @Test
    void t16CallbacksRunInCommitOrder() throws Exception {
        Path mods = modsDirectory(root);
        Path oldFile = mods.resolve("old.jar");
        Path target = mods.resolve("new.jar");
        writeText(oldFile, "old-mod");
        byte[] content = utf8("new-mod");
        List<String> events = new ArrayList<>();
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger downloads = new AtomicInteger();
        AtomicInteger persists = new AtomicInteger();

        Path result = ModUpdateTransaction.execute(
                mods,
                "old.jar",
                "new.jar",
                new DownloadCancellationToken(),
                () -> {
                    events.add("read");
                    reads.incrementAndGet();
                    return false;
                },
                destination -> {
                    events.add("download");
                    downloads.incrementAndGet();
                    assertTrue(Files.exists(oldFile));
                    assertFalse(Files.exists(target));
                    assertTrue(destination.getParent().getFileName().toString()
                            .startsWith(".caml-mod-update-"));
                    assertEquals("download.jar", destination.getFileName().toString());
                    Files.write(destination, content);
                },
                disabled -> {
                    events.add("persist");
                    persists.incrementAndGet();
                    assertFalse(Files.exists(oldFile));
                    assertTrue(Files.exists(target));
                    assertEquals("new-mod", readText(target));
                });

        assertEquals(target, result);
        assertEquals(List.of("read", "download", "read", "persist"), events);
        assertEquals(2, reads.get());
        assertEquals(1, downloads.get());
        assertEquals(1, persists.get());
        assertNoStaging(mods);
    }

    @Test
    void t17IndependentExecutionsDoNotShareState() throws Exception {
        Path firstMods = Files.createDirectories(root.resolve("first/mods"));
        Path firstOld = firstMods.resolve("old.jar");
        writeText(firstOld, "old-mod-1");
        IOException expected = new IOException("first failed");
        DownloadCancellationToken firstToken = new DownloadCancellationToken();
        DownloadCancellationToken secondToken = new DownloadCancellationToken();
        assertNotSame(firstToken, secondToken);

        IOException thrown = assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        firstMods,
                        "old.jar",
                        "new.jar",
                        firstToken,
                        () -> false,
                        destination -> Files.write(destination, utf8("new-mod-1")),
                        disabled -> {
                            throw expected;
                        }));

        assertSame(expected, thrown);
        assertEquals("old-mod-1", readText(firstOld));
        assertFalse(Files.exists(firstMods.resolve("new.jar")));
        assertNoStaging(firstMods);
        assertFalse(firstToken.isCancelled());

        Path secondMods = Files.createDirectories(root.resolve("second/mods"));
        Path secondOld = secondMods.resolve("old.jar");
        writeText(secondOld, "old-mod-2");
        AtomicReference<Boolean> secondDisabled = new AtomicReference<>();

        Path secondTarget = ModUpdateTransaction.execute(
                secondMods,
                "old.jar",
                "new.jar",
                secondToken,
                () -> false,
                destination -> Files.write(destination, utf8("new-mod-2")),
                disabled -> secondDisabled.set(disabled));

        assertEquals(secondMods.resolve("new.jar"), secondTarget);
        assertEquals("new-mod-2", readText(secondTarget));
        assertFalse(Files.exists(secondOld));
        assertEquals(Boolean.FALSE, secondDisabled.get());
        assertNoStaging(secondMods);
        assertFalse(secondToken.isCancelled());
    }

    @Test
    void t18AssertionErrorPersistFailureRollsBackSameName() throws Exception {
        Path mods = modsDirectory(root.resolve("error-same"));
        Path target = mods.resolve("old.jar");
        writeText(target, "old-mod");
        byte[] content = utf8("new-mod");
        AssertionError expected = new AssertionError("persist error");

        AssertionError thrown = assertThrows(AssertionError.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "old.jar",
                        "old.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> Files.write(destination, content),
                        disabled -> {
                            assertEquals("new-mod", readText(target));
                            throw expected;
                        }));

        assertSame(expected, thrown);
        assertEquals(0, thrown.getSuppressed().length);
        assertEquals("old-mod", readText(target));
        assertEquals(List.of("old.jar"), entryNames(mods));
        assertNoStaging(mods);
    }

    @Test
    void t19AssertionErrorPersistFailureRollsBackDifferentName() throws Exception {
        Path mods = modsDirectory(root.resolve("error-different"));
        Path oldFile = mods.resolve("old.jar");
        Path newFile = mods.resolve("new.jar");
        writeText(oldFile, "old-mod");
        byte[] content = utf8("new-mod");
        AssertionError expected = new AssertionError("persist error");

        AssertionError thrown = assertThrows(AssertionError.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "old.jar",
                        "new.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> Files.write(destination, content),
                        disabled -> {
                            assertFalse(Files.exists(oldFile));
                            assertEquals("new-mod", readText(newFile));
                            throw expected;
                        }));

        assertSame(expected, thrown);
        assertEquals(0, thrown.getSuppressed().length);
        assertEquals("old-mod", readText(oldFile));
        assertFalse(Files.exists(newFile));
        assertEquals(List.of("old.jar"), entryNames(mods));
        assertNoStaging(mods);
    }

    @Test
    void t20AssertionErrorRollbackPreservesForeignTargetAndConflict() throws Exception {
        Path mods = modsDirectory(root.resolve("error-foreign"));
        Path oldFile = mods.resolve("old.jar");
        writeText(oldFile, "old-mod");
        byte[] content = utf8("new-mod");
        AssertionError expected = new AssertionError("persist error");
        AtomicReference<Object> foreignKey = new AtomicReference<>();

        AssertionError thrown = assertThrows(AssertionError.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "old.jar",
                        "old.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> Files.write(destination, content),
                        disabled -> {
                            assertEquals("new-mod", readText(oldFile));
                            Path foreign = root.resolve("foreign-error.jar");
                            Files.write(foreign, content);
                            Object keyBefore = fileKeyOf(foreign);
                            Files.move(foreign, oldFile, StandardCopyOption.REPLACE_EXISTING);
                            Object keyAfter = fileKeyOf(oldFile);
                            if (keyBefore != null) {
                                assertEquals(keyBefore, keyAfter);
                            }
                            foreignKey.set(keyAfter);
                            throw expected;
                        }));

        assertSame(expected, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        assertEquals("new-mod", readText(oldFile));
        if (foreignKey.get() != null) {
            assertEquals(foreignKey.get(), fileKeyOf(oldFile));
        }
        List<Path> staging = stagingDirectories(mods);
        assertEquals(1, staging.size());
        assertTrue(Files.isRegularFile(staging.getFirst().resolve("backup").resolve("old.jar")));
        assertEquals("old-mod", readText(staging.getFirst().resolve("backup").resolve("old.jar")));
    }

    @Test
    void t21NormalUpdateSucceedsAfterErrorRollbackConflict() throws Exception {
        Path mods = modsDirectory(root.resolve("error-recover"));
        Path oldFile = mods.resolve("old.jar");
        Path blockedTarget = mods.resolve("new.jar");
        writeText(oldFile, "old-mod");
        byte[] content = utf8("new-mod");
        AssertionError expected = new AssertionError("persist error");

        AssertionError thrown = assertThrows(AssertionError.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "old.jar",
                        "new.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> Files.write(destination, content),
                        disabled -> {
                            Path foreign = root.resolve("foreign-error-recover.jar");
                            Files.write(foreign, "foreign".getBytes(StandardCharsets.UTF_8));
                            Files.move(foreign, blockedTarget,
                                    StandardCopyOption.REPLACE_EXISTING);
                            throw expected;
                        }));
        assertSame(expected, thrown);
        assertTrue(thrown.getSuppressed().length > 0);
        assertEquals("old-mod", readText(oldFile));

        Path next = ModUpdateTransaction.execute(
                mods,
                "old.jar",
                "next.jar",
                new DownloadCancellationToken(),
                () -> false,
                destination -> Files.write(destination, utf8("next-mod")),
                disabled -> {
                });

        assertEquals(mods.resolve("next.jar"), next);
        assertFalse(Files.exists(oldFile));
        assertEquals("next-mod", readText(next));
        assertEquals("foreign", readText(blockedTarget));
        assertEquals(1, stagingDirectories(mods).size());
    }

    @Test
    void t22RollbackRestoreStageDirectoryFailurePreservesBackup() throws Exception {
        Path mods = modsDirectory(root.resolve("rollback-restore-directory"));
        Path target = mods.resolve("old.jar");
        writeText(target, "old-mod");
        byte[] content = utf8("new-mod");
        IOException expected = new IOException("persist failed");

        IOException thrown = assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "old.jar",
                        "old.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> Files.write(destination, content),
                        disabled -> {
                            assertEquals("new-mod", readText(target));
                            Files.delete(target);
                            Files.createDirectory(target);
                            throw expected;
                        }));

        assertSame(expected, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        assertTrue(Files.isDirectory(target));
        List<Path> staging = stagingDirectories(mods);
        assertEquals(1, staging.size());
        assertTrue(Files.isRegularFile(
                staging.getFirst().resolve("backup").resolve("old.jar")));
        assertEquals("old-mod", readText(
                staging.getFirst().resolve("backup").resolve("old.jar")));
    }

    @Test
    void t23RollbackRemoveTargetStageDirectoryFailureRestoresSource() throws Exception {
        Path mods = modsDirectory(root.resolve("rollback-remove-directory"));
        Path oldFile = mods.resolve("old.jar");
        Path newFile = mods.resolve("new.jar");
        writeText(oldFile, "old-mod");
        byte[] content = utf8("new-mod");
        IOException expected = new IOException("persist failed");

        IOException thrown = assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "old.jar",
                        "new.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> Files.write(destination, content),
                        disabled -> {
                            assertEquals("new-mod", readText(newFile));
                            Files.delete(newFile);
                            Files.createDirectory(newFile);
                            throw expected;
                        }));

        assertSame(expected, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        assertEquals("old-mod", readText(oldFile));
        assertTrue(Files.isDirectory(newFile));
        assertEquals(1, stagingDirectories(mods).size());
    }

    @Test
    void t127UnsupportedRawByteEnabledCandidateRejected() throws Exception {
        Path mods = modsDirectory(root.resolve("t127"));
        requireRawByteFileNameSupport(mods);
        Path raw = rawBytePath(mods, "x-%FF.jar");
        writeText(raw, "foreign");
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger downloads = new AtomicInteger();
        AtomicInteger persists = new AtomicInteger();

        IOException thrown = assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "x-\uFFFD.jar",
                        "new.jar",
                        new DownloadCancellationToken(),
                        () -> {
                            reads.incrementAndGet();
                            return false;
                        },
                        destination -> {
                            downloads.incrementAndGet();
                            Files.writeString(destination, "new-mod", StandardCharsets.UTF_8);
                        },
                        disabled -> persists.incrementAndGet()));

        assertTrue(thrown.getMessage() != null && !thrown.getMessage().isBlank());
        assertEquals(0, reads.get());
        assertEquals(0, downloads.get());
        assertEquals(0, persists.get());
        assertEquals("foreign", readText(raw));
        assertFalse(Files.exists(mods.resolve("new.jar")));
        assertNoStaging(mods);
    }

    @Test
    void t128UnsupportedRawByteDisabledCandidateRejected() throws Exception {
        Path mods = modsDirectory(root.resolve("t128"));
        requireRawByteFileNameSupport(mods);
        Path raw = rawBytePath(mods, "x-%FF.jar.disabled");
        writeText(raw, "foreign-disabled");
        AtomicInteger downloads = new AtomicInteger();
        AtomicInteger persists = new AtomicInteger();

        assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "x-\uFFFD.jar",
                        "new.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> {
                            downloads.incrementAndGet();
                            Files.writeString(destination, "new-mod", StandardCharsets.UTF_8);
                        },
                        disabled -> persists.incrementAndGet()));

        assertEquals(0, downloads.get());
        assertEquals(0, persists.get());
        assertEquals("foreign-disabled", readText(raw));
        assertFalse(Files.exists(mods.resolve("new.jar")));
        assertFalse(Files.exists(mods.resolve("new.jar.disabled")));
        assertNoStaging(mods);
    }

    @Test
    void t129UnsupportedRawByteSameDisplayNameUpdateRejected() throws Exception {
        Path mods = modsDirectory(root.resolve("t129"));
        requireRawByteFileNameSupport(mods);
        Path raw = rawBytePath(mods, "x-%FF.jar");
        writeText(raw, "foreign");
        AtomicInteger downloads = new AtomicInteger();
        AtomicInteger persists = new AtomicInteger();

        assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "x-\uFFFD.jar",
                        "x-\uFFFD.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> {
                            downloads.incrementAndGet();
                            Files.writeString(destination, "new-mod", StandardCharsets.UTF_8);
                        },
                        disabled -> persists.incrementAndGet()));

        assertEquals(0, downloads.get());
        assertEquals(0, persists.get());
        assertEquals("foreign", readText(raw));
        assertFalse(Files.exists(mods.resolve("x-\uFFFD.jar")));
        assertNoStaging(mods);
    }

    @Test
    void t130LegalReplacementCharacterNameUpdateSucceeds() throws Exception {
        Path mods = modsDirectory(root.resolve("t130"));
        Path oldFile = mods.resolve("x-\uFFFD.jar");
        writeText(oldFile, "old-mod");
        Path name = oldFile.getFileName();
        assertEquals(name, name.getFileSystem().getPath(name.toString()));
        byte[] content = utf8("new-mod");
        AtomicInteger downloads = new AtomicInteger();
        AtomicInteger persists = new AtomicInteger();
        AtomicReference<Boolean> persistedDisabled = new AtomicReference<>();

        Path target = ModUpdateTransaction.execute(
                mods,
                "x-\uFFFD.jar",
                "new.jar",
                new DownloadCancellationToken(),
                () -> false,
                destination -> {
                    downloads.incrementAndGet();
                    Files.write(destination, content);
                },
                disabled -> {
                    persists.incrementAndGet();
                    persistedDisabled.set(disabled);
                });

        assertEquals(mods.resolve("new.jar"), target);
        assertEquals(1, downloads.get());
        assertEquals(1, persists.get());
        assertEquals(Boolean.FALSE, persistedDisabled.get());
        assertFalse(Files.exists(oldFile));
        assertArrayEquals(content, Files.readAllBytes(target));
        assertNoStaging(mods);
    }

    @Test
    void t131LegalReplacementCharacterDisabledNameUpdateSucceeds() throws Exception {
        Path mods = modsDirectory(root.resolve("t131"));
        Path oldFile = mods.resolve("x-\uFFFD.jar.disabled");
        writeText(oldFile, "old-mod");
        byte[] content = utf8("new-mod");
        AtomicReference<Boolean> persistedDisabled = new AtomicReference<>();

        Path target = ModUpdateTransaction.execute(
                mods,
                "x-\uFFFD.jar",
                "new.jar",
                new DownloadCancellationToken(),
                () -> false,
                destination -> Files.write(destination, content),
                disabled -> persistedDisabled.set(disabled));

        assertEquals(mods.resolve("new.jar.disabled"), target);
        assertEquals(Boolean.TRUE, persistedDisabled.get());
        assertFalse(Files.exists(oldFile));
        assertArrayEquals(content, Files.readAllBytes(target));
        assertNoStaging(mods);
    }

    @Test
    void t132SameDisplayNameLegitimateAndRawByteEntriesRejectUpdate() throws Exception {
        Path mods = modsDirectory(root.resolve("t132"));
        requireRawByteFileNameSupport(mods);
        Path legitimate = mods.resolve("x-\uFFFD.jar");
        Path raw = rawBytePath(mods, "x-%FF.jar");
        writeText(legitimate, "legitimate");
        writeText(raw, "foreign");

        assertEquals(legitimate.getFileName().toString(), raw.getFileName().toString());
        assertFalse(legitimate.getFileName().equals(raw.getFileName()));
        assertEquals("legitimate", readText(legitimate));
        assertEquals("foreign", readText(raw));
        AtomicInteger downloads = new AtomicInteger();
        AtomicInteger persists = new AtomicInteger();

        assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "x-\uFFFD.jar",
                        "new.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> {
                            downloads.incrementAndGet();
                            Files.writeString(destination, "new-mod", StandardCharsets.UTF_8);
                        },
                        disabled -> persists.incrementAndGet()));

        assertEquals(0, downloads.get());
        assertEquals(0, persists.get());
        assertEquals("legitimate", readText(legitimate));
        assertEquals("foreign", readText(raw));
        assertFalse(Files.exists(mods.resolve("new.jar")));
        assertNoStaging(mods);
    }

    @Test
    void t133UnrelatedRawByteEntryDoesNotBlockLegalUpdate() throws Exception {
        Path mods = modsDirectory(root.resolve("t133"));
        requireRawByteFileNameSupport(mods);
        Path unrelated = rawBytePath(mods, "x-%FF.jar");
        writeText(unrelated, "foreign");
        Path oldFile = mods.resolve("normal.jar");
        writeText(oldFile, "old-mod");
        byte[] content = utf8("new-mod");
        AtomicInteger downloads = new AtomicInteger();
        AtomicInteger persists = new AtomicInteger();

        Path target = ModUpdateTransaction.execute(
                mods,
                "normal.jar",
                "new.jar",
                new DownloadCancellationToken(),
                () -> false,
                destination -> {
                    downloads.incrementAndGet();
                    Files.write(destination, content);
                },
                disabled -> persists.incrementAndGet());

        assertEquals(mods.resolve("new.jar"), target);
        assertEquals(1, downloads.get());
        assertEquals(1, persists.get());
        assertFalse(Files.exists(oldFile));
        assertArrayEquals(content, Files.readAllBytes(target));
        assertEquals("foreign", readText(unrelated));
        assertNoStaging(mods);
    }

    @Test
    void t135RawByteTargetCandidateRejectsRenameBeforeDownload() throws Exception {
        Path mods = modsDirectory(root.resolve("t135"));
        requireRawByteFileNameSupport(mods);
        Path oldFile = mods.resolve("normal.jar");
        writeText(oldFile, "old-mod");
        Path rawTarget = rawBytePath(mods, "x-%FF.jar");
        writeText(rawTarget, "foreign");
        AtomicInteger downloads = new AtomicInteger();
        AtomicInteger persists = new AtomicInteger();

        assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "normal.jar",
                        "x-\uFFFD.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> {
                            downloads.incrementAndGet();
                            Files.writeString(destination, "new-mod", StandardCharsets.UTF_8);
                        },
                        disabled -> persists.incrementAndGet()));

        assertEquals(0, downloads.get());
        assertEquals(0, persists.get());
        assertEquals("old-mod", readText(oldFile));
        assertEquals("foreign", readText(rawTarget));
        assertFalse(Files.exists(mods.resolve("x-\uFFFD.jar")));
        assertNoStaging(mods);
    }

    @Test
    void t138RawByteUppercaseDisabledSuffixRejected() throws Exception {
        Path mods = modsDirectory(root.resolve("t138"));
        requireRawByteFileNameSupport(mods);
        Path raw = rawBytePath(mods, "x-%FF.jar.DISABLED");
        writeText(raw, "foreign-uppercase-disabled");
        AtomicInteger downloads = new AtomicInteger();
        AtomicInteger persists = new AtomicInteger();

        assertThrows(IOException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "x-\uFFFD.jar",
                        "new.jar",
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> {
                            downloads.incrementAndGet();
                            Files.writeString(destination, "new-mod", StandardCharsets.UTF_8);
                        },
                        disabled -> persists.incrementAndGet()));

        assertEquals(0, downloads.get());
        assertEquals(0, persists.get());
        assertEquals("foreign-uppercase-disabled", readText(raw));
        assertFalse(Files.exists(mods.resolve("new.jar")));
        assertFalse(Files.exists(mods.resolve("new.jar.disabled")));
        assertNoStaging(mods);
    }

    @Test
    void t139CjkEmojiAndInternalSpaceNamesStillUpdate() throws Exception {
        List<String> names = List.of("中文 模组.jar", "😀 测试.jar");
        for (int index = 0; index < names.size(); index++) {
            Path mods = modsDirectory(root.resolve("t139-" + index));
            String name = names.get(index);
            Path oldFile = mods.resolve(name);
            writeText(oldFile, "old-mod");
            byte[] content = utf8("new-mod-" + index);
            AtomicInteger downloads = new AtomicInteger();
            AtomicInteger persists = new AtomicInteger();

            Path target = ModUpdateTransaction.execute(
                    mods,
                    name,
                    "new.jar",
                    new DownloadCancellationToken(),
                    () -> false,
                    destination -> {
                        downloads.incrementAndGet();
                        Files.write(destination, content);
                    },
                    disabled -> persists.incrementAndGet());

            assertEquals(mods.resolve("new.jar"), target);
            assertEquals(1, downloads.get());
            assertEquals(1, persists.get());
            assertFalse(Files.exists(oldFile));
            assertArrayEquals(content, Files.readAllBytes(target));
            assertNoStaging(mods);
        }
    }

    private void assertRuntimeExceptionRollback(boolean sameName) throws Exception {
        Path mods = Files.createDirectories(
                root.resolve(sameName ? "runtime-same/mods" : "runtime-different/mods"));
        Path oldFile = mods.resolve("old.jar");
        writeText(oldFile, "old-mod");
        String newName = sameName ? "old.jar" : "new.jar";
        IllegalStateException expected = new IllegalStateException("persist runtime");

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () ->
                ModUpdateTransaction.execute(
                        mods,
                        "old.jar",
                        newName,
                        new DownloadCancellationToken(),
                        () -> false,
                        destination -> Files.write(destination, utf8("new-mod")),
                        disabled -> {
                            throw expected;
                        }));

        assertSame(expected, thrown);
        assertEquals(0, thrown.getSuppressed().length);
        assertEquals("old-mod", readText(oldFile));
        assertFalse(Files.exists(mods.resolve("new.jar")));
        assertEquals(List.of("old.jar"), entryNames(mods));
        assertNoStaging(mods);
    }

    private static Path modsDirectory(Path root) throws IOException {
        return Files.createDirectories(root.resolve("mods"));
    }

    private static void requireRawByteFileNameSupport(Path mods) {
        Assumptions.assumeFalse(
                File.separatorChar == '\\',
                "Windows 文件系统不支持不可无损的原始字节文件名");
        Path raw = rawBytePath(mods, "probe-%FF.jar");
        Path name = raw.getFileName();
        Path decoded = name.getFileSystem().getPath(name.toString());
        assertFalse(name.equals(decoded), "当前平台应保留不可无损原始字节文件名");
        assertEquals(name.toString(), decoded.toString());
    }

    private static Path rawBytePath(Path directory, String rawSuffix) {
        String base = directory.toUri().toASCIIString();
        String separator = base.endsWith("/") ? "" : "/";
        return Path.of(URI.create(base + separator + rawSuffix));
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static void writeText(Path file, String value) throws IOException {
        Files.writeString(file, value, StandardCharsets.UTF_8);
    }

    private static String readText(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    private static List<String> entryNames(Path directory) throws IOException {
        try (var entries = Files.list(directory)) {
            return entries
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    private static List<Path> stagingDirectories(Path mods) throws IOException {
        try (var entries = Files.list(mods)) {
            return entries
                    .filter(Files::isDirectory)
                    .filter(path -> path.getFileName().toString().startsWith(".caml-mod-update-"))
                    .toList();
        }
    }

    private static void assertNoStaging(Path mods) throws IOException {
        assertEquals(List.of(), stagingDirectories(mods));
    }

    private static Object fileKeyOf(Path file) throws IOException {
        return Files.readAttributes(
                file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey();
    }
}
