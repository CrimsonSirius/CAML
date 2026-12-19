package org.chs.camlauncher.backend.loader.optifine;

import org.chs.camlauncher.backend.error.BackendException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.AccessDeniedException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PendingOptiFineModTest {
    private static final String FILE_NAME = "OptiFine-1.20.1_HD_U_I6.jar";

    @Test
    void reusesByteIdenticalExistingTargetWithoutDeletionOwnership(@TempDir Path root)
            throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods")).resolve(FILE_NAME);
        Files.writeString(target, "identical", StandardCharsets.UTF_8);
        Path source = generatedJar(root, "identical");

        try (PendingOptiFineMod pending = PendingOptiFineMod.prepare(source, game, target)) {
            pending.publishIfNeeded();
            pending.close();
        }

        assertTrue(Files.isRegularFile(target));
        assertEquals("identical", Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(hasTempFile(game));
    }

    @Test
    void rejectsDifferentExistingTargetAndPreservesOriginal(@TempDir Path root) throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods")).resolve(FILE_NAME);
        Files.writeString(target, "original", StandardCharsets.UTF_8);
        Path source = generatedJar(root, "different");

        try (PendingOptiFineMod pending = PendingOptiFineMod.prepare(source, game, target)) {
            BackendException error = assertThrows(BackendException.class,
                    pending::publishIfNeeded);
            assertEquals("download.setup.optifineModConflict", error.error().code());
            assertEquals("original", Files.readString(target, StandardCharsets.UTF_8));
        }

        assertEquals("original", Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(hasTempFile(game));
    }

    @Test
    void rejectsOtherOptiFineVersionInSharedMods(@TempDir Path root) throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path existing = mods.resolve("OptiFine-1.20.1_HD_U_I5.jar");
        Files.writeString(existing, "other-version", StandardCharsets.UTF_8);
        Path sentinel = mods.resolve("unrelated.jar");
        Files.writeString(sentinel, "unrelated", StandardCharsets.UTF_8);
        Path source = generatedJar(root, "new");
        Path target = mods.resolve(FILE_NAME);

        try (PendingOptiFineMod pending = PendingOptiFineMod.prepare(source, game, target)) {
            BackendException error = assertThrows(BackendException.class,
                    pending::publishIfNeeded);
            assertEquals("download.setup.optifineModConflict", error.error().code());
            assertFalse(Files.exists(target));
        }

        assertEquals("other-version", Files.readString(existing, StandardCharsets.UTF_8));
        assertEquals("unrelated", Files.readString(sentinel, StandardCharsets.UTF_8));
        assertFalse(hasTempFile(game));
    }

    @Test
    void conflictsWithOfficialPreviewOptiFineFile(@TempDir Path root) throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path existing = mods.resolve("preview_OptiFine_1.20.1_HD_U_I6_pre1.jar");
        Files.writeString(existing, "preview", StandardCharsets.UTF_8);
        Path source = generatedJar(root, "new");
        Path target = mods.resolve(FILE_NAME);

        try (PendingOptiFineMod pending = PendingOptiFineMod.prepare(source, game, target)) {
            BackendException error = assertThrows(BackendException.class,
                    pending::publishIfNeeded);
            assertEquals("download.setup.optifineModConflict", error.error().code());
            assertFalse(Files.exists(target));
        }

        assertEquals("preview", Files.readString(existing, StandardCharsets.UTF_8));
        assertFalse(hasTempFile(game));
    }

    @Test
    void conflictsWithOfficialReleaseOptiFineFile(@TempDir Path root) throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path existing = mods.resolve("OptiFine_1.19.4_HD_U_I3.jar");
        Files.writeString(existing, "official", StandardCharsets.UTF_8);
        Path source = generatedJar(root, "new");
        Path target = mods.resolve(FILE_NAME);

        try (PendingOptiFineMod pending = PendingOptiFineMod.prepare(source, game, target)) {
            BackendException error = assertThrows(BackendException.class,
                    pending::publishIfNeeded);
            assertEquals("download.setup.optifineModConflict", error.error().code());
            assertFalse(Files.exists(target));
        }

        assertEquals("official", Files.readString(existing, StandardCharsets.UTF_8));
        assertFalse(hasTempFile(game));
    }

    @Test
    void similarNameThatIsNotOptiFineDoesNotConflict(@TempDir Path root) throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path helper = mods.resolve("OptiFineHelper.jar");
        Files.writeString(helper, "unrelated", StandardCharsets.UTF_8);
        Path source = generatedJar(root, "new");
        Path target = mods.resolve(FILE_NAME);

        try (PendingOptiFineMod pending = PendingOptiFineMod.prepare(source, game, target)) {
            pending.publishIfNeeded();
            pending.markCommitted();
        }

        assertTrue(Files.isRegularFile(target));
        assertEquals("unrelated", Files.readString(helper, StandardCharsets.UTF_8));
        assertFalse(hasTempFile(game));
    }

    @Test
    void disabledOptiFineFileDoesNotConflict(@TempDir Path root) throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path disabled = mods.resolve("OptiFine_1.19.4_HD_U_I3.jar.disabled");
        Files.writeString(disabled, "disabled", StandardCharsets.UTF_8);
        Path source = generatedJar(root, "new");
        Path target = mods.resolve(FILE_NAME);

        try (PendingOptiFineMod pending = PendingOptiFineMod.prepare(source, game, target)) {
            pending.publishIfNeeded();
            pending.markCommitted();
        }

        assertTrue(Files.isRegularFile(target));
        assertEquals("disabled", Files.readString(disabled, StandardCharsets.UTF_8));
        assertFalse(hasTempFile(game));
    }

    @Test
    void reusingIdenticalTargetStillRejectsOtherOptiFineVersion(@TempDir Path root)
            throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = mods.resolve(FILE_NAME);
        Files.writeString(target, "identical", StandardCharsets.UTF_8);
        Path preview = mods.resolve("preview_OptiFine_1.20.1_HD_U_I6_pre1.jar");
        Files.writeString(preview, "preview", StandardCharsets.UTF_8);
        Path source = generatedJar(root, "identical");

        try (PendingOptiFineMod pending = PendingOptiFineMod.prepare(source, game, target)) {
            BackendException error = assertThrows(BackendException.class,
                    pending::publishIfNeeded);
            assertEquals("download.setup.optifineModConflict", error.error().code());
        }

        assertEquals("identical", Files.readString(target, StandardCharsets.UTF_8));
        assertEquals("preview", Files.readString(preview, StandardCharsets.UTF_8));
        assertFalse(hasTempFile(game));
    }

    @Test
    void concurrentInstancesPublishSerializedValidTarget(@TempDir Path root) throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = mods.resolve(FILE_NAME);
        Path first = generatedJar(root.resolve("first"), "same-content");
        Path second = generatedJar(root.resolve("second"), "same-content");
        PendingOptiFineMod firstPending = PendingOptiFineMod.prepare(first, game, target);
        PendingOptiFineMod secondPending = PendingOptiFineMod.prepare(second, game, target);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Boolean> firstRun = executor.submit(() -> publishAndCommit(
                    firstPending, start));
            Future<Boolean> secondRun = executor.submit(() -> publishAndCommit(
                    secondPending, start));
            start.countDown();
            assertTrue(firstRun.get(20, TimeUnit.SECONDS));
            assertTrue(secondRun.get(20, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            firstPending.close();
            secondPending.close();
        }

        assertTrue(Files.isRegularFile(target));
        assertEquals("same-content", Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(hasTempFile(game));
    }

    @Test
    void concurrentReuserCommitAndCreatorRollbackKeepSharedTarget(@TempDir Path root)
            throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods")).resolve(FILE_NAME);
        Path creatorSource = generatedJar(root.resolve("creator"), "shared-content");
        Path reuserSource = generatedJar(root.resolve("reuser"), "shared-content");
        PendingOptiFineMod creator = PendingOptiFineMod.prepare(creatorSource, game, target);
        PendingOptiFineMod reuser = PendingOptiFineMod.prepare(reuserSource, game, target);
        creator.publishIfNeeded();
        reuser.publishIfNeeded();

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Boolean> commit = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                reuser.markCommitted();
                return true;
            });
            Future<Boolean> rollback = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                creator.close();
                return true;
            });
            start.countDown();
            assertTrue(commit.get(20, TimeUnit.SECONDS));
            assertTrue(rollback.get(20, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            creator.close();
            reuser.close();
        }

        assertTrue(Files.isRegularFile(target));
        assertEquals("shared-content", Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(hasTempFile(game));
    }

    @Test
    void concurrentBothFailuresRemoveSharedTarget(@TempDir Path root) throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods")).resolve(FILE_NAME);
        Path creatorSource = generatedJar(root.resolve("creator"), "shared-content");
        Path reuserSource = generatedJar(root.resolve("reuser"), "shared-content");
        PendingOptiFineMod creator = PendingOptiFineMod.prepare(creatorSource, game, target);
        PendingOptiFineMod reuser = PendingOptiFineMod.prepare(reuserSource, game, target);
        creator.publishIfNeeded();
        reuser.publishIfNeeded();

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Boolean> first = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                creator.close();
                return true;
            });
            Future<Boolean> second = executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                reuser.close();
                return true;
            });
            start.countDown();
            assertTrue(first.get(20, TimeUnit.SECONDS));
            assertTrue(second.get(20, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            creator.close();
            reuser.close();
        }

        assertFalse(Files.exists(target));
        assertFalse(hasTempFile(game));
    }

    @Test
    void reuserCommitPreventsCreatorRollbackFromDeletingSharedTarget(@TempDir Path root)
            throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods")).resolve(FILE_NAME);
        Path creatorSource = generatedJar(root.resolve("creator"), "shared-content");
        Path reuserSource = generatedJar(root.resolve("reuser"), "shared-content");
        PendingOptiFineMod creator = PendingOptiFineMod.prepare(creatorSource, game, target);
        PendingOptiFineMod reuser = PendingOptiFineMod.prepare(reuserSource, game, target);
        try {
            creator.publishIfNeeded();
            reuser.publishIfNeeded();
            reuser.markCommitted();
            reuser.close();
            creator.close();
        } finally {
            creator.close();
            reuser.close();
        }

        assertTrue(Files.isRegularFile(target));
        assertEquals("shared-content", Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(hasTempFile(game));
    }

    @Test
    void creatorCommitAfterReuserFailureKeepsSharedTarget(@TempDir Path root) throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods")).resolve(FILE_NAME);
        Path creatorSource = generatedJar(root.resolve("creator"), "shared-content");
        Path reuserSource = generatedJar(root.resolve("reuser"), "shared-content");
        PendingOptiFineMod creator = PendingOptiFineMod.prepare(creatorSource, game, target);
        PendingOptiFineMod reuser = PendingOptiFineMod.prepare(reuserSource, game, target);
        try {
            creator.publishIfNeeded();
            reuser.publishIfNeeded();
            creator.markCommitted();
            creator.close();
            reuser.close();
        } finally {
            creator.close();
            reuser.close();
        }

        assertTrue(Files.isRegularFile(target));
        assertEquals("shared-content", Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(hasTempFile(game));
    }

    @Test
    void bothFailuresRemoveTargetAfterCreatorClosesFirst(@TempDir Path root) throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods")).resolve(FILE_NAME);
        Path creatorSource = generatedJar(root.resolve("creator"), "shared-content");
        Path reuserSource = generatedJar(root.resolve("reuser"), "shared-content");
        PendingOptiFineMod creator = PendingOptiFineMod.prepare(creatorSource, game, target);
        PendingOptiFineMod reuser = PendingOptiFineMod.prepare(reuserSource, game, target);
        try {
            creator.publishIfNeeded();
            reuser.publishIfNeeded();
            creator.close();
            assertTrue(Files.isRegularFile(target));
            reuser.close();
        } finally {
            creator.close();
            reuser.close();
        }

        assertFalse(Files.exists(target));
        assertFalse(hasTempFile(game));
    }

    @Test
    void bothFailuresRemoveTargetAfterReuserClosesFirst(@TempDir Path root) throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods")).resolve(FILE_NAME);
        Path creatorSource = generatedJar(root.resolve("creator"), "shared-content");
        Path reuserSource = generatedJar(root.resolve("reuser"), "shared-content");
        PendingOptiFineMod creator = PendingOptiFineMod.prepare(creatorSource, game, target);
        PendingOptiFineMod reuser = PendingOptiFineMod.prepare(reuserSource, game, target);
        try {
            creator.publishIfNeeded();
            reuser.publishIfNeeded();
            reuser.close();
            assertTrue(Files.isRegularFile(target));
            creator.close();
        } finally {
            creator.close();
            reuser.close();
        }

        assertFalse(Files.exists(target));
        assertFalse(hasTempFile(game));
    }

    @Test
    void oldTaskCommitDoesNotProtectNewFileAtSamePath(@TempDir Path root) throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods")).resolve(FILE_NAME);
        Path sourceA = generatedJar(root.resolve("creator-a"), "version A");
        PendingOptiFineMod oldTask = PendingOptiFineMod.prepare(sourceA, game, target);
        oldTask.publishIfNeeded();
        Path moved = game.resolve("moved-version-a.jar");
        Files.move(target, moved);

        Path sourceB = generatedJar(root.resolve("creator-b"), "version B");
        PendingOptiFineMod newTask = PendingOptiFineMod.prepare(sourceB, game, target);
        newTask.publishIfNeeded();
        assertEquals("version B", Files.readString(target, StandardCharsets.UTF_8));

        oldTask.markCommitted();
        oldTask.close();
        newTask.close();

        assertFalse(Files.exists(target));
        assertTrue(Files.isRegularFile(moved));
        assertEquals("version A", Files.readString(moved, StandardCharsets.UTF_8));
        assertFalse(hasTempFile(game));
    }

    @Test
    void oldTaskCloseDoesNotRemoveNewFileAtSamePath(@TempDir Path root) throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods")).resolve(FILE_NAME);
        Path sourceA = generatedJar(root.resolve("creator-a"), "version A");
        PendingOptiFineMod oldTask = PendingOptiFineMod.prepare(sourceA, game, target);
        oldTask.publishIfNeeded();
        Path moved = game.resolve("moved-version-a.jar");
        Files.move(target, moved);

        Path sourceB = generatedJar(root.resolve("creator-b"), "version B");
        PendingOptiFineMod newTask = PendingOptiFineMod.prepare(sourceB, game, target);
        newTask.publishIfNeeded();

        oldTask.close();
        assertTrue(Files.isRegularFile(target));
        assertEquals("version B", Files.readString(target, StandardCharsets.UTF_8));

        newTask.markCommitted();
        newTask.close();
        assertTrue(Files.isRegularFile(target));
        assertEquals("version B", Files.readString(target, StandardCharsets.UTF_8));
        assertTrue(Files.isRegularFile(moved));
        assertFalse(hasTempFile(game));
    }

    @Test
    void identityWithoutFileKeyIgnoresTunneledCreationTime() {
        FileTime creation = FileTime.fromMillis(1_000L);
        FileTime tunneledCreation = FileTime.fromMillis(6_000L);
        FileTime modified = FileTime.fromMillis(2_000L);
        PendingOptiFineMod.FileIdentity original = new PendingOptiFineMod.FileIdentity(
                null, 10L, creation, modified);
        PendingOptiFineMod.FileIdentity tunneled = new PendingOptiFineMod.FileIdentity(
                null, 10L, tunneledCreation, modified);

        assertTrue(original.matchesAfterMove(tunneled));
        assertFalse(original.matchesIdentity(tunneled));
        assertTrue(original.matchesIdentity(original));
        assertFalse(original.matchesAfterMove(new PendingOptiFineMod.FileIdentity(
                null, 10L, creation, FileTime.fromMillis(3_000L))));
        assertFalse(original.matchesAfterMove(new PendingOptiFineMod.FileIdentity(
                null, 11L, creation, modified)));
    }

    @Test
    void closeBeforePublishCleansTemporaryFile(@TempDir Path root) throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods")).resolve(FILE_NAME);
        Path source = generatedJar(root, "content");

        try (PendingOptiFineMod pending = PendingOptiFineMod.prepare(source, game, target)) {
            assertTrue(hasTempFile(game));
        }

        assertFalse(Files.exists(target));
        assertFalse(hasTempFile(game));
    }

    @Test
    void closeWithoutCommitRollsBackCreatedTarget(@TempDir Path root) throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods")).resolve(FILE_NAME);
        Path source = generatedJar(root, "content");

        PendingOptiFineMod pending = PendingOptiFineMod.prepare(source, game, target);
        pending.publishIfNeeded();
        assertTrue(Files.isRegularFile(target));
        pending.close();

        assertFalse(Files.exists(target));
        assertFalse(hasTempFile(game));
    }

    @Test
    void closePreservesExternallyReplacedFile(@TempDir Path root) throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods")).resolve(FILE_NAME);
        Path source = generatedJar(root, "created-content");

        PendingOptiFineMod pending = PendingOptiFineMod.prepare(source, game, target);
        pending.publishIfNeeded();
        Files.delete(target);
        Files.writeString(target, "external-content", StandardCharsets.UTF_8);
        pending.close();

        assertEquals("external-content", Files.readString(target, StandardCharsets.UTF_8));
    }

    @Test
    void closePreservesExternallyReplacedFileWithIdenticalBytes(@TempDir Path root)
            throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods")).resolve(FILE_NAME);
        Path source = generatedJar(root, "same-bytes");

        PendingOptiFineMod pending = PendingOptiFineMod.prepare(source, game, target);
        pending.publishIfNeeded();
        Files.delete(target);
        Files.writeString(target, "same-bytes", StandardCharsets.UTF_8);
        pending.close();

        assertEquals("same-bytes", Files.readString(target, StandardCharsets.UTF_8));
    }

    @Test
    void preservesExternalReplacementWhenPublishedIdentityCannotBeRead(@TempDir Path root)
            throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods")).resolve(FILE_NAME);
        Path source = generatedJar(root, "created-content");
        AtomicInteger captures = new AtomicInteger();
        PendingOptiFineMod.FileIdentityCapture capture = file -> {
            if (captures.incrementAndGet() == 1) {
                return PendingOptiFineMod.FileIdentity.capture(file);
            }
            Files.writeString(file, "different-external-data", StandardCharsets.UTF_8);
            throw new AccessDeniedException(file.toString());
        };

        PendingOptiFineMod pending = PendingOptiFineMod.prepare(source, game, target, capture);
        try {
            assertThrows(AccessDeniedException.class, pending::publishIfNeeded);
            pending.close();
        } finally {
            pending.close();
        }

        assertTrue(Files.isRegularFile(target));
        assertEquals("different-external-data",
                Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(hasTempFile(game));
    }

    @Test
    void preservesReplacementWhenPublishedIdentityDoesNotMatchTemporary(@TempDir Path root)
            throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods")).resolve(FILE_NAME);
        Path source = generatedJar(root, "created-content");
        AtomicInteger captures = new AtomicInteger();
        PendingOptiFineMod.FileIdentityCapture capture = file -> {
            if (captures.incrementAndGet() == 1) {
                return PendingOptiFineMod.FileIdentity.capture(file);
            }
            Files.delete(file);
            Files.writeString(file, "replacement-content", StandardCharsets.UTF_8);
            return PendingOptiFineMod.FileIdentity.capture(file);
        };

        PendingOptiFineMod pending = PendingOptiFineMod.prepare(source, game, target, capture);
        try {
            BackendException error = assertThrows(BackendException.class,
                    pending::publishIfNeeded);
            assertEquals("download.setup.optifineModConflict", error.error().code());
            pending.close();
        } finally {
            pending.close();
        }

        assertTrue(Files.isRegularFile(target));
        assertEquals("replacement-content", Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(hasTempFile(game));
    }

    @Test
    void keepsSameContentTargetWithoutOwnershipWhenIdentityIsUnknown(@TempDir Path root)
            throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods")).resolve(FILE_NAME);
        Path source = generatedJar(root, "shared-content");
        AtomicInteger captures = new AtomicInteger();
        PendingOptiFineMod.FileIdentityCapture capture = file -> {
            PendingOptiFineMod.FileIdentity identity =
                    PendingOptiFineMod.FileIdentity.capture(file);
            if (captures.incrementAndGet() == 1) {
                return identity;
            }
            return new PendingOptiFineMod.FileIdentity(
                    new Object(),
                    identity.size(),
                    identity.creationTime(),
                    identity.lastModifiedTime());
        };

        try (PendingOptiFineMod pending = PendingOptiFineMod.prepare(
                source, game, target, capture)) {
            pending.publishIfNeeded();
        }

        assertTrue(Files.isRegularFile(target));
        assertEquals("shared-content", Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(hasTempFile(game));
    }

    @Test
    void failedRollbackRemovesStateSoFutureReuseCannotDeleteFile(@TempDir Path root)
            throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods")).resolve(FILE_NAME);
        Path source = generatedJar(root.resolve("initial"), "version A");
        PendingOptiFineMod.FileDeleter denied = file -> {
            throw new AccessDeniedException(file.toString());
        };

        PendingOptiFineMod initial = PendingOptiFineMod.prepare(
                source, game, target, PendingOptiFineMod.FileIdentity::capture, denied);
        initial.publishIfNeeded();
        initial.close();

        assertTrue(Files.isRegularFile(target));
        assertEquals("version A", Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(hasTargetState(target));

        Path reuseSource = generatedJar(root.resolve("reuse"), "version A");
        PendingOptiFineMod reuser = PendingOptiFineMod.prepare(reuseSource, game, target);
        reuser.publishIfNeeded();
        reuser.close();

        assertTrue(Files.isRegularFile(target));
        assertEquals("version A", Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(hasTargetState(target));
        assertFalse(hasTempFile(game));
    }

    @Test
    void rejectsNonRegularTarget(@TempDir Path root) throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path target = Files.createDirectories(game.resolve("mods").resolve(FILE_NAME));
        Path source = generatedJar(root, "content");

        try (PendingOptiFineMod pending = PendingOptiFineMod.prepare(source, game, target)) {
            BackendException error = assertThrows(BackendException.class,
                    pending::publishIfNeeded);
            assertEquals("download.setup.optifineModConflict", error.error().code());
            assertTrue(Files.isDirectory(target));
        }
        assertFalse(hasTempFile(game));
    }

    @Test
    void directoryLocksAreFixedStripesWithoutPathMapGrowth() throws Exception {
        Field locksField = PendingOptiFineMod.class.getDeclaredField("DIRECTORY_LOCKS");
        locksField.setAccessible(true);
        Object locks = locksField.get(null);
        assertTrue(locks.getClass().isArray());
        assertEquals(64, Array.getLength(locks));

        Method lockFor = PendingOptiFineMod.class.getDeclaredMethod("lockFor", Path.class);
        lockFor.setAccessible(true);
        ReentrantLock first = (ReentrantLock) lockFor.invoke(
                null, Path.of("game/mods"));
        ReentrantLock second = (ReentrantLock) lockFor.invoke(
                null, Path.of("game/./mods/"));
        assertSame(first, second);

        Set<ReentrantLock> fixed = new HashSet<>();
        for (Object value : (Object[]) locks) {
            fixed.add((ReentrantLock) value);
        }
        Set<ReentrantLock> assigned = new HashSet<>();
        for (int index = 0; index < 256; index++) {
            ReentrantLock lock = (ReentrantLock) lockFor.invoke(
                    null, Path.of("game/dir-" + index + "/mods"));
            assertTrue(fixed.contains(lock));
            assigned.add(lock);
        }
        assertTrue(assigned.size() <= 64);
    }

    private static boolean publishAndCommit(PendingOptiFineMod pending, CountDownLatch start)
            throws Exception {
        start.await(5, TimeUnit.SECONDS);
        pending.publishIfNeeded();
        pending.markCommitted();
        return true;
    }

    private static Path generatedJar(Path root, String content) throws Exception {
        Path source = Files.createDirectories(root.resolve("generated")).resolve(FILE_NAME);
        Files.writeString(source, content, StandardCharsets.UTF_8);
        return source;
    }

    private static boolean hasTempFile(Path gameDirectory) throws Exception {
        try (var paths = Files.list(gameDirectory)) {
            return paths.anyMatch(path -> path.getFileName().toString()
                    .startsWith(".caml-optifine-mod-"));
        }
    }

    private static boolean hasTargetState(Path target) throws Exception {
        Field field = PendingOptiFineMod.class.getDeclaredField("TARGET_STATES");
        field.setAccessible(true);
        Map<?, ?> states = (Map<?, ?>) field.get(null);
        return states.containsKey(target.toAbsolutePath().normalize());
    }
}
