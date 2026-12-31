package org.chs.camlauncher.backend.loader.optifine;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.install.InstallationCoordinator;
import org.chs.camlauncher.backend.instance.install.InstallationLockTimeoutException;
import org.chs.camlauncher.backend.instance.install.ModDirectoryLock;
import org.chs.camlauncher.backend.instance.install.SharedLibraryReadLease;
import org.chs.camlauncher.backend.instance.install.SharedLibraryTransaction;
import org.chs.camlauncher.backend.instance.install.VersionDirectoryStage;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.metadata.model.VersionInfo;
import org.chs.camlauncher.backend.mod.model.ModDownloadResult;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class OptiFineSharedModConcurrencyTest {
    private static final String FILE_NAME = "OptiFine-1.20.1_HD_U_I6.jar";
    private static final byte[] OLD_CONTENT = utf8("old-shared-mod");
    private static final byte[] NEW_CONTENT = utf8("new-shared-mod");
    private static final byte[] OTHER_CONTENT = utf8("other-shared-mod");

    @TempDir
    Path root;

    @Test
    void red01SharedPublicationWaitsForModsDirectoryLock() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path libraries = game.resolve("libraries");
        Path target = mods.resolve(FILE_NAME);
        ExecutorService workers = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = ModDirectoryLock.acquire(mods);
        Future<InstalledVersion> future = null;
        boolean waited = false;
        try {
            future = workers.submit(() -> InstallationCoordinator.withInstallLocks(
                    game, List.of("A"), transaction -> {
                        try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                                game, "MyOptiFine");
                             PendingOptiFineMod pending = pendingMod("red01", game, target)) {
                            InstalledVersion installed = installed(
                                    game, stage, "MyOptiFine", manifest("MyOptiFine"));
                            return OptiFineInstaller.completeInstallation(
                                    installed, stage, transaction,
                                    new DownloadCancellationToken(), pending, () -> {
                                    });
                        }
                    }));
            waited = awaitLockReferenceCount(mods, 2, 5, TimeUnit.SECONDS)
                    && !future.isDone();
            if (waited) {
                assertFalse(Files.exists(target), "等待目录锁时不得发布共享 Mod");
                assertFalse(Files.exists(game.resolve("versions/MyOptiFine")),
                        "等待目录锁时不得发布版本目录");
            }
        } finally {
            releaseLock(held);
            held = null;
            settleWorker(workers, future);
        }

        assertTrue(waited, "共享 OptiFine 发布未等待 ModDirectoryLock");
        assertTrue(Files.isRegularFile(target));
        assertTrue(Files.isDirectory(game.resolve("versions/MyOptiFine")));
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void red02FailedSharedPublicationDoesNotLeaveDisableRace() throws Exception {
        Path data = Files.createDirectories(root.resolve("data"));
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = mods.resolve(FILE_NAME);
        Path disabled = mods.resolve(FILE_NAME + ".disabled");
        RuntimeException expected = new RuntimeException("forced after-library failure");
        CountDownLatch afterCommitEntered = new CountDownLatch(1);
        CountDownLatch releaseAfterCommit = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        AtomicReference<Throwable> installFailure = new AtomicReference<>();
        AtomicReference<Throwable> disableFailure = new AtomicReference<>();
        Future<?> installFuture = null;
        Future<Throwable> disableFuture = null;
        boolean disableWaited = false;
        boolean disableCompletedEarly = false;
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
            installFuture = workers.submit(() -> {
                try {
                    InstallationCoordinator.withInstallLocks(game, List.of("A"), transaction -> {
                        try (VersionDirectoryStage stage = VersionDirectoryStage.create(game, "A");
                             PendingOptiFineMod pending = pendingMod("red02", game, target)) {
                            InstalledVersion installed = installed(
                                    game, stage, "A", manifest("A"));
                            OptiFineInstaller.completeInstallation(
                                    installed, stage, transaction,
                                    new DownloadCancellationToken(), pending, () -> {
                                        afterCommitEntered.countDown();
                                        awaitLatch(releaseAfterCommit);
                                        throw expected;
                                    });
                        }
                        return null;
                    });
                } catch (Throwable failure) {
                    installFailure.set(failure);
                }
            });
            assertTrue(afterCommitEntered.await(10, TimeUnit.SECONDS),
                    "安装未进入 afterLibraryCommit");
            assertTrue(Files.isRegularFile(target), "共享 Mod 应已发布");
            disableFuture = workers.submit(() -> {
                try {
                    backend.instances().setModDisabled(
                            game, "B", FILE_NAME, true, VersionIsolationMode.NONE);
                    return null;
                } catch (Throwable failure) {
                    disableFailure.set(failure);
                    return failure;
                }
            });
            disableWaited = awaitLockReferenceCount(
                    mods, 2, 5, TimeUnit.SECONDS);
            disableCompletedEarly = disableFuture.isDone()
                    || Files.exists(disabled);
        } finally {
            releaseAfterCommit.countDown();
            waitFuture(installFuture);
            waitFuture(disableFuture);
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS),
                    "测试执行器未在超时内结束");
        }

        assertTrue(disableWaited, "实例 B 禁用未等待正在提交的目录锁");
        assertFalse(disableCompletedEarly, "实例 B 在安装回滚前处理了文件");
        assertSame(expected, installFailure.get());
        assertInstanceOf(IOException.class, disableFailure.get());
        assertFalse(Files.exists(target), "安装失败后共享 Mod 应回滚");
        assertFalse(Files.exists(disabled), "不得留下错误禁用文件");
        assertFalse(Files.exists(game.resolve("versions/A")), "版本目录不得发布");
        assertFalse("DISABLED".equals(explicitState(data, mods, FILE_NAME)),
                "不得写入实例 B 的错误禁用状态");
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void red03WaitingForModsLockDoesNotBlockLibraryReadLease() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path libraries = Files.createDirectories(game.resolve("libraries"));
        Path target = mods.resolve(FILE_NAME);
        Path pendingLibraries = Files.createDirectories(root.resolve("pending-libraries"));
        Path pendingJar = pendingLibraries.resolve("optifine-standalone/test.jar");
        Files.createDirectories(pendingJar.getParent());
        Files.writeString(pendingJar, "pending-library", StandardCharsets.UTF_8);
        Path publishedLibrary = libraries.resolve("optifine-standalone/test.jar");
        CountDownLatch afterCommitEntered = new CountDownLatch(1);
        CountDownLatch releaseAfterCommit = new CountDownLatch(1);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = ModDirectoryLock.acquire(mods);
        Future<?> future = null;
        boolean waitingOnModsLock = false;
        boolean readLeaseAcquired = false;
        InstallationLockTimeoutException readLeaseTimeout = null;
        try {
            future = worker.submit(() -> {
                try {
                    InstallationCoordinator.withInstallLocks(game, List.of("B"), transaction -> {
                        try (VersionDirectoryStage stage = VersionDirectoryStage.create(game, "B");
                             PendingOptiFineMod pending = pendingMod("red03", game, target)) {
                            transaction.merge(pendingLibraries);
                            InstalledVersion installed = installed(
                                    game, stage, "B", manifest("B"));
                            return OptiFineInstaller.completeInstallation(
                                    installed, stage, transaction,
                                    new DownloadCancellationToken(), pending, () -> {
                                        afterCommitEntered.countDown();
                                        awaitLatch(releaseAfterCommit);
                                    });
                        }
                    });
                } catch (Throwable failure) {
                    throw new RuntimeException(failure);
                }
            });
            waitingOnModsLock = awaitLockWaitOrCommit(
                    mods, future, afterCommitEntered, 5, TimeUnit.SECONDS);
            if (!waitingOnModsLock) {
                try (SharedLibraryReadLease ignored = SharedLibraryReadLease.acquire(
                        libraries, Duration.ofMillis(500))) {
                    readLeaseAcquired = true;
                } catch (InstallationLockTimeoutException timeout) {
                    readLeaseTimeout = timeout;
                }
            } else {
                assertFalse(Files.exists(publishedLibrary),
                        "等待目录锁时不得提前 materialize 共享库");
                try (SharedLibraryReadLease ignored = SharedLibraryReadLease.acquire(
                        libraries, Duration.ofSeconds(2))) {
                    readLeaseAcquired = true;
                }
                releaseLock(held);
                held = null;
                assertTrue(afterCommitEntered.await(10, TimeUnit.SECONDS),
                        "目录锁释放后安装未继续提交");
                assertTrue(Files.isRegularFile(publishedLibrary),
                        "提交阶段应已 materialize 共享库");
            }
        } finally {
            releaseLock(held);
            releaseAfterCommit.countDown();
            settleWorker(worker, future);
        }

        assertTrue(waitingOnModsLock,
                "B 未在 materialize 前等待 ModDirectoryLock；读租约超时=" + readLeaseTimeout);
        assertTrue(readLeaseAcquired, "等待目录锁期间共享库读租约必须可获取");
        assertTrue(Files.isRegularFile(target), "共享 OptiFine mod 应发布成功");
        assertTrue(Files.isDirectory(game.resolve("versions/B")), "版本目录应发布成功");
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void o02AndO03NonexistentEquivalentModsPathSharesDirectoryLock() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path expectedMods = game.resolve("mods");
        Path aliasMods = game.resolve("alias").resolve("..").resolve("mods");
        Path target = expectedMods.resolve(FILE_NAME);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = ModDirectoryLock.acquire(aliasMods);
        Future<InstalledVersion> future = null;
        boolean waited = false;
        try {
            future = submitInstallation(worker, game, "A", target, "o02", () -> {
            });
            waited = awaitLockReferenceCount(
                    expectedMods, 2, 5, TimeUnit.SECONDS) && !future.isDone();
            assertTrue(waited, "等价且尚不存在的 mods 路径必须共享目录锁");
            assertFalse(Files.exists(expectedMods));
        } finally {
            releaseLock(held);
            held = null;
            settleWorker(worker, future);
        }

        assertTrue(Files.isRegularFile(target));
        assertTrue(Files.isDirectory(game.resolve("versions/A")));
        assertEquals(0, lockReferenceCount(expectedMods));
    }

    @Test
    void o04DifferentGameDirectoriesDoNotBlockEachOther() throws Exception {
        Path gameA = Files.createDirectories(root.resolve("game-a"));
        Path gameB = Files.createDirectories(root.resolve("game-b"));
        Path modsA = Files.createDirectories(gameA.resolve("mods"));
        Path modsB = Files.createDirectories(gameB.resolve("mods"));
        Path targetB = modsB.resolve(FILE_NAME);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = ModDirectoryLock.acquire(modsA);
        Future<InstalledVersion> future = null;
        try {
            future = submitInstallation(worker, gameB, "B", targetB, "o04", () -> {
            });
            InstalledVersion published = future.get(10, TimeUnit.SECONDS);
            assertTrue(Files.isRegularFile(targetB));
            assertTrue(Files.isDirectory(published.versionDirectory()));
            assertFalse(Files.exists(modsA.resolve(FILE_NAME)));
            assertEquals(1, lockReferenceCount(modsA));
            assertEquals(0, lockReferenceCount(modsB));
        } finally {
            releaseLock(held);
            held = null;
            settleWorker(worker, future);
        }
        assertEquals(0, lockReferenceCount(modsA));
    }

    @Test
    void o05FullModernForgeInstallDoesNotWaitForRootModsLock() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path rootMods = Files.createDirectories(game.resolve("mods"));
        Path sentinel = Files.writeString(rootMods.resolve("sentinel.jar"), "keep",
                StandardCharsets.UTF_8);
        OptiFineInstallerRunner.GeneratedOptiFine generated = generatedForge("o05");
        ExecutorService worker = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = ModDirectoryLock.acquire(rootMods);
        Future<InstalledVersion> future = null;
        try {
            future = worker.submit(() -> InstallationCoordinator.withInstallLocks(
                    game, List.of("Full"), transaction -> {
                        try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                                game, "Full");
                             PendingOptiFineMod pending =
                                     OptiFineForgeIntegration.prepareModernForgeMod(
                                             generated, "Full", game, stage.directory(),
                                             VersionIsolationMode.FULL)) {
                            InstalledVersion installed = installed(
                                    game, stage, "Full", manifest("Full"));
                            return OptiFineInstaller.completeInstallation(
                                    installed, stage, transaction,
                                    new DownloadCancellationToken(), pending, () -> {
                                    });
                        }
                    }));
            InstalledVersion published = future.get(10, TimeUnit.SECONDS);
            assertTrue(Files.isRegularFile(published.versionDirectory()
                    .resolve("mods").resolve(FILE_NAME)));
            assertFalse(Files.exists(rootMods.resolve(FILE_NAME)));
            assertTrue(Files.isRegularFile(sentinel));
            assertEquals(1, lockReferenceCount(rootMods));
        } finally {
            releaseLock(held);
            held = null;
            settleWorker(worker, future);
            generated.close();
        }
        assertEquals(0, lockReferenceCount(rootMods));
    }

    @Test
    void o06NoopDoesNotWaitForRootModsLock() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path rootMods = Files.createDirectories(game.resolve("mods"));
        ExecutorService worker = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = ModDirectoryLock.acquire(rootMods);
        Future<InstalledVersion> future = null;
        try {
            future = worker.submit(() -> InstallationCoordinator.withInstallLocks(
                    game, List.of("Noop"), transaction -> {
                        try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                                game, "Noop");
                             PendingOptiFineMod pending = PendingOptiFineMod.noop()) {
                            InstalledVersion installed = installed(
                                    game, stage, "Noop", manifest("Noop"));
                            return OptiFineInstaller.completeInstallation(
                                    installed, stage, transaction,
                                    new DownloadCancellationToken(), pending, () -> {
                                    });
                        }
                    }));
            InstalledVersion published = future.get(10, TimeUnit.SECONDS);
            assertTrue(Files.isDirectory(published.versionDirectory()));
            assertFalse(Files.exists(rootMods.resolve(FILE_NAME)));
        } finally {
            releaseLock(held);
            held = null;
            settleWorker(worker, future);
        }
        assertEquals(0, lockReferenceCount(rootMods));
    }

    @Test
    void o07NormalSharedInstallSucceedsAndReleasesDirectoryLock() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = mods.resolve(FILE_NAME);

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(
                game.resolve("libraries"));
             VersionDirectoryStage stage = VersionDirectoryStage.create(game, "Shared");
             PendingOptiFineMod pending = pendingMod("o07", game, target)) {
            InstalledVersion installed = installed(game, stage, "Shared", manifest("Shared"));
            InstalledVersion published = OptiFineInstaller.completeInstallation(
                    installed, stage, transaction, new DownloadCancellationToken(),
                    pending, () -> {
                    });
            assertTrue(Files.isRegularFile(target));
            assertTrue(Files.isDirectory(published.versionDirectory()));
        }

        assertFalse(hasOptiFineTempFile(game));
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void o11PausedAfterLibraryCommitKeepsDirectoryLock() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = mods.resolve(FILE_NAME);
        CountDownLatch commitEntered = new CountDownLatch(1);
        CountDownLatch releaseCommit = new CountDownLatch(1);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        Future<InstalledVersion> future = null;
        try {
            future = submitInstallation(worker, game, "Paused", target, "o11", () -> {
                commitEntered.countDown();
                awaitLatch(releaseCommit);
            });
            assertTrue(commitEntered.await(10, TimeUnit.SECONDS));
            assertEquals(1, lockReferenceCount(mods));
            assertTrue(Files.isRegularFile(target));
            assertFalse(Files.exists(game.resolve("versions/Paused")));
            ModDirectoryLock unexpected = null;
            try {
                unexpected = ModDirectoryLock.acquire(mods, Duration.ZERO);
            } catch (InstallationLockTimeoutException expected) {
                // 目录锁应持续持有。
            }
            if (unexpected != null) {
                unexpected.close();
                fail("afterLibraryCommit 暂停期间仍可获取 Mod 目录锁");
            }
            releaseCommit.countDown();
            InstalledVersion published = future.get(10, TimeUnit.SECONDS);
            assertTrue(Files.isDirectory(published.versionDirectory()));
        } finally {
            releaseCommit.countDown();
            settleWorker(worker, future);
        }
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void o13AfterLibraryCommitRuntimeFailureRollsBackSharedMod() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = mods.resolve(FILE_NAME);
        RuntimeException expected = new RuntimeException("after-library runtime failure");

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(
                game.resolve("libraries"));
             VersionDirectoryStage stage = VersionDirectoryStage.create(game, "RuntimeFail");
             PendingOptiFineMod pending = pendingMod("o13", game, target)) {
            InstalledVersion installed = installed(
                    game, stage, "RuntimeFail", manifest("RuntimeFail"));
            RuntimeException thrown = assertThrows(RuntimeException.class, () ->
                    OptiFineInstaller.completeInstallation(
                            installed, stage, transaction,
                            new DownloadCancellationToken(), pending, () -> {
                                throw expected;
                            }));
            assertSame(expected, thrown);
        }

        assertFalse(Files.exists(target));
        assertFalse(Files.exists(game.resolve("versions/RuntimeFail")));
        assertFalse(hasOptiFineTempFile(game));
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void o14AfterLibraryCommitAssertionErrorRollsBackSharedMod() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = mods.resolve(FILE_NAME);
        AssertionError expected = new AssertionError("after-library assertion failure");

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(
                game.resolve("libraries"));
             VersionDirectoryStage stage = VersionDirectoryStage.create(game, "ErrorFail");
             PendingOptiFineMod pending = pendingMod("o14", game, target)) {
            InstalledVersion installed = installed(
                    game, stage, "ErrorFail", manifest("ErrorFail"));
            AssertionError thrown = assertThrows(AssertionError.class, () ->
                    OptiFineInstaller.completeInstallation(
                            installed, stage, transaction,
                            new DownloadCancellationToken(), pending, () -> {
                                throw expected;
                            }));
            assertSame(expected, thrown);
        }

        assertFalse(Files.exists(target));
        assertFalse(Files.exists(game.resolve("versions/ErrorFail")));
        assertFalse(hasOptiFineTempFile(game));
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void o17ReusedTargetSurvivesAfterLibraryCommitFailure() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = mods.resolve(FILE_NAME);
        Files.writeString(target, "optifine-mod-o17", StandardCharsets.UTF_8);
        RuntimeException expected = new RuntimeException("reuse failure");

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(
                game.resolve("libraries"));
             VersionDirectoryStage stage = VersionDirectoryStage.create(game, "ReuseFail");
             PendingOptiFineMod pending = pendingMod("o17", game, target)) {
            InstalledVersion installed = installed(
                    game, stage, "ReuseFail", manifest("ReuseFail"));
            RuntimeException thrown = assertThrows(RuntimeException.class, () ->
                    OptiFineInstaller.completeInstallation(
                            installed, stage, transaction,
                            new DownloadCancellationToken(), pending, () -> {
                                throw expected;
                            }));
            assertSame(expected, thrown);
        }

        assertEquals("optifine-mod-o17", Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(Files.exists(game.resolve("versions/ReuseFail")));
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void o21MaterializeFailureDoesNotPublishSharedMod() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path libraries = Files.createDirectories(game.resolve("libraries"));
        Files.createDirectories(libraries.resolve("optifine-standalone/test.jar"));
        Path target = mods.resolve(FILE_NAME);
        Path pendingLibraries = Files.createDirectories(root.resolve("o21-pending-libraries"));
        Path pendingJar = pendingLibraries.resolve("optifine-standalone/test.jar");
        Files.createDirectories(pendingJar.getParent());
        Files.writeString(pendingJar, "pending", StandardCharsets.UTF_8);

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries);
             VersionDirectoryStage stage = VersionDirectoryStage.create(game, "MaterializeFail");
             PendingOptiFineMod pending = pendingMod("o21", game, target)) {
            transaction.merge(pendingLibraries);
            InstalledVersion installed = installed(
                    game, stage, "MaterializeFail", manifest("MaterializeFail"));
            assertThrows(IOException.class, () -> OptiFineInstaller.completeInstallation(
                    installed, stage, transaction, new DownloadCancellationToken(),
                    pending, () -> {
                    }));
        }

        assertFalse(Files.exists(target));
        assertFalse(Files.exists(game.resolve("versions/MaterializeFail")));
        assertFalse(hasOptiFineTempFile(game));
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void o22LibraryVerificationFailureDoesNotPublishSharedMod() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = mods.resolve(FILE_NAME);
        VersionInfo missingLibrary = new VersionInfo(
                "VerifyFail", null, null, null, null, null, null, null, null, null,
                List.of(new org.chs.camlauncher.backend.metadata.model.Library(
                        "example:missing-lib:1.0", null, null, null, null, null,
                        null, null, true, null, null)),
                null, null, null, null, null, null);

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(
                game.resolve("libraries"));
             VersionDirectoryStage stage = VersionDirectoryStage.create(game, "VerifyFail");
             PendingOptiFineMod pending = pendingMod("o22", game, target)) {
            InstalledVersion installed = installed(
                    game, stage, "VerifyFail", missingLibrary);
            assertThrows(IOException.class, () -> OptiFineInstaller.completeInstallation(
                    installed, stage, transaction, new DownloadCancellationToken(),
                    pending, () -> {
                    }));
        }

        assertFalse(Files.exists(target));
        assertFalse(Files.exists(game.resolve("versions/VerifyFail")));
        assertFalse(hasOptiFineTempFile(game));
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void o25RetryAfterRollbackSucceeds() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = mods.resolve(FILE_NAME);
        RuntimeException expected = new RuntimeException("retry setup failure");
        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(
                game.resolve("libraries"));
             VersionDirectoryStage stage = VersionDirectoryStage.create(game, "RetryFail");
             PendingOptiFineMod pending = pendingMod("o25-fail", game, target)) {
            InstalledVersion installed = installed(
                    game, stage, "RetryFail", manifest("RetryFail"));
            assertThrows(RuntimeException.class, () -> OptiFineInstaller.completeInstallation(
                    installed, stage, transaction, new DownloadCancellationToken(),
                    pending, () -> {
                        throw expected;
                    }));
        }
        assertFalse(Files.exists(target));
        assertEquals(0, lockReferenceCount(mods));

        ExecutorService worker = Executors.newSingleThreadExecutor();
        Future<InstalledVersion> future = null;
        try {
            future = submitInstallation(worker, game, "Retry", target, "o25-ok", () -> {
            });
            InstalledVersion published = future.get(10, TimeUnit.SECONDS);
            assertTrue(Files.isRegularFile(target));
            assertTrue(Files.isDirectory(published.versionDirectory()));
        } finally {
            settleWorker(worker, future);
        }
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void o26SuccessfulInstallBlocksRealDisableUntilCommit() throws Exception {
        Path data = Files.createDirectories(root.resolve("data"));
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = mods.resolve(FILE_NAME);
        Path disabled = mods.resolve(FILE_NAME + ".disabled");
        CountDownLatch commitEntered = new CountDownLatch(1);
        CountDownLatch releaseCommit = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        AtomicReference<Throwable> installFailure = new AtomicReference<>();
        AtomicReference<Throwable> disableFailure = new AtomicReference<>();
        Future<?> installFuture = null;
        Future<?> disableFuture = null;
        boolean disableWaited = false;
        boolean disabledBeforeRelease = false;
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
            try {
                installFuture = workers.submit(() -> {
                    try {
                        InstallationCoordinator.withInstallLocks(
                                game, List.of("A"), transaction -> {
                                    try (VersionDirectoryStage stage =
                                                 VersionDirectoryStage.create(game, "A");
                                         PendingOptiFineMod pending =
                                                 pendingMod("o26", game, target)) {
                                        InstalledVersion installed = installed(
                                                game, stage, "A", manifest("A"));
                                        OptiFineInstaller.completeInstallation(
                                                installed, stage, transaction,
                                                new DownloadCancellationToken(), pending, () -> {
                                                    commitEntered.countDown();
                                                    awaitLatch(releaseCommit);
                                                });
                                    }
                                    return null;
                                });
                    } catch (Throwable failure) {
                        installFailure.set(failure);
                    }
                });
                assertTrue(commitEntered.await(10, TimeUnit.SECONDS));
                disableFuture = workers.submit(() -> {
                    try {
                        backend.instances().setModDisabled(
                                game, "B", FILE_NAME, true, VersionIsolationMode.NONE);
                    } catch (Throwable failure) {
                        disableFailure.set(failure);
                    }
                });
                disableWaited = awaitLockReferenceCount(
                        mods, 2, 5, TimeUnit.SECONDS) && !disableFuture.isDone();
                disabledBeforeRelease = Files.exists(disabled) || !Files.exists(target);
            } finally {
                releaseCommit.countDown();
                waitFuture(installFuture);
                waitFuture(disableFuture);
                workers.shutdownNow();
                assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS),
                        "测试执行器未在超时内结束");
            }
        }

        assertTrue(disableWaited, "实例 B 禁用未等待安装提交完成");
        assertFalse(disabledBeforeRelease, "实例 B 在提交完成前移动了共享 Mod");
        assertNull(installFailure.get());
        assertNull(disableFailure.get());
        assertFalse(Files.exists(target));
        assertTrue(Files.isRegularFile(disabled));
        assertEquals("DISABLED", explicitState(data, mods, FILE_NAME));
        assertTrue(Files.isDirectory(game.resolve("versions/A")));
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void o35PreCancelledInstallDoesNotAcquireDirectoryLock() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = mods.resolve(FILE_NAME);
        DownloadCancellationToken token = new DownloadCancellationToken();
        token.cancel();
        ModDirectoryLock held = ModDirectoryLock.acquire(mods);
        try {
            try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(
                    game.resolve("libraries"));
                 VersionDirectoryStage stage = VersionDirectoryStage.create(game, "Cancelled");
                 PendingOptiFineMod pending = pendingMod("o35", game, target)) {
                InstalledVersion installed = installed(
                        game, stage, "Cancelled", manifest("Cancelled"));
                assertThrows(InterruptedException.class, () ->
                        OptiFineInstaller.completeInstallation(
                                installed, stage, transaction, token, pending, () -> {
                                }));
            }
            assertEquals(1, lockReferenceCount(mods));
            assertFalse(Files.exists(target));
            assertFalse(Files.exists(game.resolve("versions/Cancelled")));
            assertFalse(hasOptiFineTempFile(game));
        } finally {
            releaseLock(held);
        }
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void o36CancellationWhileWaitingAllowsRetry() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = mods.resolve(FILE_NAME);
        DownloadCancellationToken token = new DownloadCancellationToken();
        ExecutorService worker = Executors.newSingleThreadExecutor();
        ModDirectoryLock held = ModDirectoryLock.acquire(mods);
        Future<InstalledVersion> cancelled = null;
        boolean waited = false;
        try {
            cancelled = worker.submit(() -> InstallationCoordinator.withInstallLocks(
                    game, List.of("A"), transaction -> {
                        try (VersionDirectoryStage stage = VersionDirectoryStage.create(game, "A");
                             PendingOptiFineMod pending = pendingMod("o36", game, target)) {
                            InstalledVersion installed = installed(
                                    game, stage, "A", manifest("A"));
                            return OptiFineInstaller.completeInstallation(
                                    installed, stage, transaction, token, pending, () -> {
                                    });
                        }
                    }));
            waited = awaitLockReferenceCount(mods, 2, 5, TimeUnit.SECONDS)
                    && !cancelled.isDone();
            assertTrue(waited, "取消测试未进入目录锁等待");
            token.cancel();
            assertInstanceOf(InterruptedException.class,
                    awaitFailure(cancelled, 10, TimeUnit.SECONDS));
            assertEquals(1, lockReferenceCount(mods));
            assertFalse(Files.exists(target));
            assertFalse(Files.exists(game.resolve("versions/A")));
            assertFalse(hasOptiFineTempFile(game));
        } finally {
            releaseLock(held);
            held = null;
            settleWorker(worker, cancelled);
        }
        assertEquals(0, lockReferenceCount(mods));

        ExecutorService retryWorker = Executors.newSingleThreadExecutor();
        Future<InstalledVersion> retry = null;
        try {
            retry = submitInstallation(retryWorker, game, "A", target, "o36-retry", () -> {
            });
            InstalledVersion published = retry.get(10, TimeUnit.SECONDS);
            assertTrue(Files.isRegularFile(target));
            assertTrue(Files.isDirectory(published.versionDirectory()));
        } finally {
            settleWorker(retryWorker, retry);
        }
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void o37PhysicalInterruptWhileWaitingPropagates() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = mods.resolve(FILE_NAME);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(1);
        ModDirectoryLock held = ModDirectoryLock.acquire(mods);
        Thread worker = new Thread(() -> {
            started.countDown();
            try {
                InstallationCoordinator.withInstallLocks(game, List.of("A"), transaction -> {
                    try (VersionDirectoryStage stage = VersionDirectoryStage.create(game, "A");
                         PendingOptiFineMod pending = pendingMod("o37", game, target)) {
                        InstalledVersion installed = installed(
                                game, stage, "A", manifest("A"));
                        return OptiFineInstaller.completeInstallation(
                                installed, stage, transaction,
                                new DownloadCancellationToken(), pending, () -> {
                                });
                    }
                });
            } catch (Throwable thrown) {
                failure.set(thrown);
            }
        }, "o37-optifine-install");
        boolean waited = false;
        try {
            worker.start();
            assertTrue(started.await(5, TimeUnit.SECONDS));
            waited = awaitLockWaitOrThreadExit(mods, worker, 5, TimeUnit.SECONDS);
            if (waited) {
                worker.interrupt();
            }
            worker.join(TimeUnit.SECONDS.toMillis(10));
            if (worker.isAlive()) {
                worker.interrupt();
                worker.join(TimeUnit.SECONDS.toMillis(5));
            }
            assertFalse(worker.isAlive(), "等待目录锁的工作线程未退出");
        } finally {
            if (worker.isAlive()) {
                worker.interrupt();
                try {
                    worker.join(TimeUnit.SECONDS.toMillis(5));
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            releaseLock(held);
            held = null;
        }

        assertTrue(waited, "工作线程未进入目录锁等待");
        assertInstanceOf(InterruptedException.class, failure.get());
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(game.resolve("versions/A")));
        assertFalse(hasOptiFineTempFile(game));
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void o45HeldSharedLibraryWriteLockRejectsSharedPublication() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path libraries = Files.createDirectories(game.resolve("libraries"));
        Path target = mods.resolve(FILE_NAME);
        Path pendingLibraries = Files.createDirectories(root.resolve("o45-pending-libraries"));
        Path pendingJar = pendingLibraries.resolve("optifine-standalone/test.jar");
        Files.createDirectories(pendingJar.getParent());
        Files.writeString(pendingJar, "pending", StandardCharsets.UTF_8);

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries);
             VersionDirectoryStage stage = VersionDirectoryStage.create(game, "Reverse");
             PendingOptiFineMod pending = pendingMod("o45", game, target)) {
            transaction.merge(pendingLibraries);
            transaction.materialize();
            assertTrue(transaction.holdsWriteLock());
            InstalledVersion installed = installed(
                    game, stage, "Reverse", manifest("Reverse"));
            assertThrows(IllegalStateException.class, () ->
                    OptiFineInstaller.completeInstallation(
                            installed, stage, transaction,
                            new DownloadCancellationToken(), pending, () -> {
                            }));
        }

        assertFalse(Files.exists(target));
        assertFalse(Files.exists(game.resolve("versions/Reverse")));
        assertFalse(hasOptiFineTempFile(game));
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void o47NoopWithHeldSharedLibraryWriteLockSucceeds() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path libraries = Files.createDirectories(game.resolve("libraries"));
        Path pendingLibraries = Files.createDirectories(root.resolve("o47-pending-libraries"));
        Path pendingJar = pendingLibraries.resolve("optifine-standalone/test.jar");
        Files.createDirectories(pendingJar.getParent());
        Files.writeString(pendingJar, "pending", StandardCharsets.UTF_8);
        Path target = mods.resolve(FILE_NAME);

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries);
             VersionDirectoryStage stage = VersionDirectoryStage.create(game, "NoopWrite");
             PendingOptiFineMod pending = PendingOptiFineMod.noop()) {
            transaction.merge(pendingLibraries);
            transaction.materialize();
            assertTrue(transaction.holdsWriteLock());
            InstalledVersion installed = installed(
                    game, stage, "NoopWrite", manifest("NoopWrite"));
            InstalledVersion published = OptiFineInstaller.completeInstallation(
                    installed, stage, transaction, new DownloadCancellationToken(),
                    pending, () -> {
                    });
            assertTrue(Files.isDirectory(published.versionDirectory()));
            assertFalse(Files.exists(target));
        }

        assertFalse(hasOptiFineTempFile(game));
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void o48WaiterCannotEnterWhilePendingRollbackRuns() throws Exception {
        Path game = Files.createDirectories(root.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        Path target = mods.resolve(FILE_NAME);
        Path source = Files.createDirectories(
                root.resolve("generated-o48-" + UUID.randomUUID())).resolve(FILE_NAME);
        Files.writeString(source, "optifine-mod-o48", StandardCharsets.UTF_8);
        CountDownLatch rollbackEntered = new CountDownLatch(1);
        CountDownLatch releaseRollback = new CountDownLatch(1);
        PendingOptiFineMod pending = PendingOptiFineMod.prepare(
                source,
                game,
                target,
                PendingOptiFineMod.FileIdentity::capture,
                file -> {
                    rollbackEntered.countDown();
                    awaitLatch(releaseRollback);
                    return Files.deleteIfExists(file);
                });
        RuntimeException expected = new RuntimeException("rollback hold failure");
        ExecutorService workers = Executors.newSingleThreadExecutor();
        Future<?> installFuture = null;
        Thread waiter = null;
        CountDownLatch waiterAcquired = new CountDownLatch(1);
        AtomicBoolean waiterDidAcquire = new AtomicBoolean();
        AtomicReference<Throwable> waiterFailure = new AtomicReference<>();
        try {
            installFuture = workers.submit(() -> {
                InstallationCoordinator.withInstallLocks(
                        game, List.of("A"), transaction -> {
                            try (VersionDirectoryStage stage =
                                         VersionDirectoryStage.create(game, "Rollback")) {
                                InstalledVersion installed = installed(
                                        game, stage, "Rollback", manifest("Rollback"));
                                OptiFineInstaller.completeInstallation(
                                        installed, stage, transaction,
                                        new DownloadCancellationToken(), pending, () -> {
                                            throw expected;
                                        });
                            }
                            return null;
                        });
                return null;
            });
            assertTrue(rollbackEntered.await(10, TimeUnit.SECONDS),
                    "未进入 pending 回滚");
            assertTrue(Files.isRegularFile(target));
            Thread waiterThread = new Thread(() -> {
                try {
                    ModDirectoryLock acquired = ModDirectoryLock.acquire(mods);
                    waiterDidAcquire.set(true);
                    acquired.close();
                    waiterAcquired.countDown();
                } catch (Throwable failure) {
                    waiterFailure.set(failure);
                    waiterAcquired.countDown();
                }
            }, "o48-waiter");
            waiter = waiterThread;
            waiterThread.start();
            assertTrue(awaitWaiterRegistered(mods, waiterThread, waiterAcquired,
                    5, TimeUnit.SECONDS), "等待线程未登记目录锁");
            assertEquals(1, waiterAcquired.getCount(),
                    "pending 回滚完成前等待线程不得获得目录锁");
            assertFalse(waiterDidAcquire.get());
            releaseRollback.countDown();
            assertTrue(waiterAcquired.await(10, TimeUnit.SECONDS),
                    "回滚完成后等待线程未获得目录锁");
            assertNull(waiterFailure.get());
            assertTrue(waiterDidAcquire.get());
        } finally {
            releaseRollback.countDown();
            settleWorker(workers, installFuture);
            if (waiter != null) {
                waiter.join(TimeUnit.SECONDS.toMillis(10));
                if (waiter.isAlive()) {
                    waiter.interrupt();
                    waiter.join(TimeUnit.SECONDS.toMillis(5));
                }
            }
            pending.close();
        }

        assertSame(expected, awaitFailure(installFuture, 10, TimeUnit.SECONDS));
        assertFalse(Files.exists(target), "回滚应删除新建共享 Mod");
        assertFalse(Files.exists(game.resolve("versions/Rollback")));
        assertEquals(0, lockReferenceCount(mods));
    }

    @Test
    void c17OptiFineHoldingLockBlocksRealModUpdateBeforeHttp() throws Exception {
        GameFixture fixture = fixture("c17", Map.of("old.jar", OLD_CONTENT));
        Path target = fixture.mods.resolve(FILE_NAME);
        CountDownLatch commitEntered = new CountDownLatch(1);
        CountDownLatch releaseCommit = new CountDownLatch(1);
        ExecutorService installWorker = Executors.newSingleThreadExecutor();
        ExecutorService updateWorker = Executors.newSingleThreadExecutor();
        Future<InstalledVersion> installFuture = null;
        Future<ModDownloadResult> updateFuture = null;
        try (LocalModServer server = new LocalModServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data, fixture.game))) {
            server.route("/new.jar", NEW_CONTENT, false);
            ModFile latest = modFile(server.uri("/new.jar"), "new.jar", NEW_CONTENT);
            installFuture = submitInstallation(
                    installWorker, fixture.game, "A", target, "c17", () -> {
                        commitEntered.countDown();
                        awaitLatch(releaseCommit);
                    });
            assertTrue(commitEntered.await(10, TimeUnit.SECONDS));
            assertTrue(Files.isRegularFile(target));

            updateFuture = updateWorker.submit(() -> backend.instances().updateInstanceMod(
                    fixture.game, "B", "old.jar", latest,
                    VersionIsolationMode.NONE, DownloadListener.NONE,
                    new DownloadCancellationToken()));
            assertTrue(awaitLockReferenceCount(fixture.mods, 2, 5, TimeUnit.SECONDS),
                    "真实 Mod 更新必须在预检阶段等待 OptiFine 持有的目录锁");
            assertFalse(updateFuture.isDone());
            assertEquals(0, server.requests.get(), "等待目录锁时不得进入 HTTP");
            assertFalse(Files.exists(fixture.mods.resolve("new.jar")));

            releaseCommit.countDown();
            InstalledVersion published = installFuture.get(10, TimeUnit.SECONDS);
            ModDownloadResult updated = updateFuture.get(10, TimeUnit.SECONDS);
            assertEquals(fixture.mods.resolve("new.jar"), updated.path());
            assertTrue(Files.isDirectory(published.versionDirectory()));
            assertEquals(1, server.requests.get());
            assertArrayEquals(NEW_CONTENT,
                    Files.readAllBytes(fixture.mods.resolve("new.jar")));
            assertEquals("optifine-mod-c17",
                    Files.readString(target, StandardCharsets.UTF_8));
            assertEquals("ENABLED", explicitState(fixture.data, fixture.mods, "new.jar"));
            assertNull(explicitState(fixture.data, fixture.mods, "old.jar"));
            assertEquals(List.of(FILE_NAME, "new.jar"), entryNames(fixture.mods));
            assertEquals(0, lockReferenceCount(fixture.mods));
        } finally {
            releaseCommit.countDown();
            settleWorker(installWorker, installFuture);
            settleWorker(updateWorker, updateFuture);
        }
    }

    @Test
    void c18OptiFineFailedRollbackLetsRealModUpdateContinue() throws Exception {
        GameFixture fixture = fixture("c18", Map.of("old.jar", OLD_CONTENT));
        Path target = fixture.mods.resolve(FILE_NAME);
        RuntimeException expected = new RuntimeException("c18 forced failure");
        CountDownLatch commitEntered = new CountDownLatch(1);
        CountDownLatch releaseCommit = new CountDownLatch(1);
        ExecutorService installWorker = Executors.newSingleThreadExecutor();
        ExecutorService updateWorker = Executors.newSingleThreadExecutor();
        Future<InstalledVersion> installFuture = null;
        Future<ModDownloadResult> updateFuture = null;
        try (LocalModServer server = new LocalModServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data, fixture.game))) {
            server.route("/new.jar", NEW_CONTENT, false);
            ModFile latest = modFile(server.uri("/new.jar"), "new.jar", NEW_CONTENT);
            installFuture = submitInstallation(
                    installWorker, fixture.game, "A", target, "c18", () -> {
                        commitEntered.countDown();
                        awaitLatch(releaseCommit);
                        throw expected;
                    });
            assertTrue(commitEntered.await(10, TimeUnit.SECONDS));
            assertTrue(Files.isRegularFile(target));

            updateFuture = updateWorker.submit(() -> backend.instances().updateInstanceMod(
                    fixture.game, "B", "old.jar", latest,
                    VersionIsolationMode.NONE, DownloadListener.NONE,
                    new DownloadCancellationToken()));
            assertTrue(awaitLockReferenceCount(fixture.mods, 2, 5, TimeUnit.SECONDS));
            assertFalse(updateFuture.isDone());
            assertEquals(0, server.requests.get());

            releaseCommit.countDown();
            Future<InstalledVersion> failedInstall = installFuture;
            ExecutionException installFailure = assertThrows(
                    ExecutionException.class, () -> failedInstall.get(10, TimeUnit.SECONDS));
            assertSame(expected, installFailure.getCause());
            assertFalse(Files.exists(target), "失败安装必须在释放目录锁前回滚共享 Mod");
            ModDownloadResult updated = updateFuture.get(10, TimeUnit.SECONDS);
            assertEquals(fixture.mods.resolve("new.jar"), updated.path());
            assertEquals(1, server.requests.get());
            assertArrayEquals(NEW_CONTENT,
                    Files.readAllBytes(fixture.mods.resolve("new.jar")));
            assertEquals("ENABLED", explicitState(fixture.data, fixture.mods, "new.jar"));
            assertNull(explicitState(fixture.data, fixture.mods, "old.jar"));
            assertFalse(Files.exists(fixture.game.resolve("versions/A")));
            assertFalse(hasOptiFineTempFile(fixture.game));
            assertEquals(List.of("new.jar"), entryNames(fixture.mods));
            assertEquals(0, lockReferenceCount(fixture.mods));
        } finally {
            releaseCommit.countDown();
            settleWorker(installWorker, installFuture);
            settleWorker(updateWorker, updateFuture);
        }
    }

    @Test
    void c19OptiFineHoldingLockBlocksRealOrdinaryModDownloadBeforeHttp() throws Exception {
        GameFixture fixture = fixture("c19", Map.of());
        Path target = fixture.mods.resolve(FILE_NAME);
        CountDownLatch commitEntered = new CountDownLatch(1);
        CountDownLatch releaseCommit = new CountDownLatch(1);
        ExecutorService installWorker = Executors.newSingleThreadExecutor();
        ExecutorService downloadWorker = Executors.newSingleThreadExecutor();
        Future<InstalledVersion> installFuture = null;
        Future<ModDownloadResult> downloadFuture = null;
        try (LocalModServer server = new LocalModServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data, fixture.game))) {
            server.route("/other.jar", OTHER_CONTENT, false);
            ModFile file = modFile(server.uri("/other.jar"), "other.jar", OTHER_CONTENT);
            installFuture = submitInstallation(
                    installWorker, fixture.game, "A", target, "c19", () -> {
                        commitEntered.countDown();
                        awaitLatch(releaseCommit);
                    });
            assertTrue(commitEntered.await(10, TimeUnit.SECONDS));
            assertTrue(Files.isRegularFile(target));

            downloadFuture = downloadWorker.submit(() -> backend.downloads().downloadMod(
                    file, fixture.game, "B", VersionIsolationMode.NONE,
                    DownloadListener.NONE, new DownloadCancellationToken()));
            assertTrue(awaitLockReferenceCount(fixture.mods, 2, 5, TimeUnit.SECONDS));
            assertFalse(downloadFuture.isDone());
            assertEquals(0, server.requests.get());
            assertFalse(Files.exists(fixture.mods.resolve("other.jar")));

            releaseCommit.countDown();
            InstalledVersion published = installFuture.get(10, TimeUnit.SECONDS);
            ModDownloadResult downloaded = downloadFuture.get(10, TimeUnit.SECONDS);
            assertEquals(fixture.mods.resolve("other.jar"), downloaded.path());
            assertTrue(Files.isDirectory(published.versionDirectory()));
            assertEquals(1, server.requests.get());
            assertArrayEquals(OTHER_CONTENT,
                    Files.readAllBytes(fixture.mods.resolve("other.jar")));
            assertEquals("optifine-mod-c19",
                    Files.readString(target, StandardCharsets.UTF_8));
            assertEquals(List.of(FILE_NAME, "other.jar"), entryNames(fixture.mods));
            assertEquals(0, lockReferenceCount(fixture.mods));
        } finally {
            releaseCommit.countDown();
            settleWorker(installWorker, installFuture);
            settleWorker(downloadWorker, downloadFuture);
        }
    }

    @Test
    void c20OptiFineRollbackAndOrdinaryDownloadDoNotCrossDelete() throws Exception {
        GameFixture fixture = fixture("c20", Map.of());
        Path target = fixture.mods.resolve(FILE_NAME);
        RuntimeException expected = new RuntimeException("c20 failure");
        CountDownLatch commitEntered = new CountDownLatch(1);
        CountDownLatch releaseCommit = new CountDownLatch(1);
        ExecutorService installWorker = Executors.newSingleThreadExecutor();
        ExecutorService downloadWorker = Executors.newSingleThreadExecutor();
        Future<InstalledVersion> installFuture = null;
        Future<ModDownloadResult> downloadFuture = null;
        try (LocalModServer server = new LocalModServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data, fixture.game))) {
            server.route("/other.jar", OTHER_CONTENT, false);
            ModFile file = modFile(server.uri("/other.jar"), "other.jar", OTHER_CONTENT);
            installFuture = submitInstallation(
                    installWorker, fixture.game, "A", target, "c20", () -> {
                        commitEntered.countDown();
                        awaitLatch(releaseCommit);
                        throw expected;
                    });
            assertTrue(commitEntered.await(10, TimeUnit.SECONDS));
            assertTrue(Files.isRegularFile(target));

            downloadFuture = downloadWorker.submit(() -> backend.downloads().downloadMod(
                    file, fixture.game, "B", VersionIsolationMode.NONE,
                    DownloadListener.NONE, new DownloadCancellationToken()));
            assertTrue(awaitLockReferenceCount(fixture.mods, 2, 5, TimeUnit.SECONDS));
            assertFalse(downloadFuture.isDone());
            assertEquals(0, server.requests.get());

            releaseCommit.countDown();
            Future<InstalledVersion> failedInstall = installFuture;
            ExecutionException installFailure = assertThrows(
                    ExecutionException.class, () -> failedInstall.get(10, TimeUnit.SECONDS));
            assertSame(expected, installFailure.getCause());
            ModDownloadResult downloaded = downloadFuture.get(10, TimeUnit.SECONDS);
            assertEquals(fixture.mods.resolve("other.jar"), downloaded.path());
            assertEquals(1, server.requests.get());
            assertFalse(Files.exists(target));
            assertFalse(Files.exists(fixture.game.resolve("versions/A")));
            assertArrayEquals(OTHER_CONTENT,
                    Files.readAllBytes(fixture.mods.resolve("other.jar")));
            assertFalse(hasOptiFineTempFile(fixture.game));
            assertEquals(List.of("other.jar"), entryNames(fixture.mods));
            assertEquals(0, lockReferenceCount(fixture.mods));
        } finally {
            releaseCommit.countDown();
            settleWorker(installWorker, installFuture);
            settleWorker(downloadWorker, downloadFuture);
        }
    }

    @Test
    void c21OrdinaryDownloadHttpDoesNotBlockOptiFinePublication() throws Exception {
        GameFixture fixture = fixture("c21", Map.of());
        Path optiFineTarget = fixture.mods.resolve(FILE_NAME);
        ExecutorService downloadWorker = Executors.newSingleThreadExecutor();
        ExecutorService installWorker = Executors.newSingleThreadExecutor();
        Future<ModDownloadResult> downloadFuture = null;
        Future<InstalledVersion> installFuture = null;
        try (LocalModServer server = new LocalModServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data, fixture.game))) {
            Route route = server.route("/other.jar", OTHER_CONTENT, true);
            ModFile file = modFile(server.uri("/other.jar"), "other.jar", OTHER_CONTENT);
            downloadFuture = downloadWorker.submit(() -> backend.downloads().downloadMod(
                    file, fixture.game, "B", VersionIsolationMode.NONE,
                    DownloadListener.NONE, new DownloadCancellationToken()));
            assertTrue(route.arrived.await(10, TimeUnit.SECONDS));
            assertEquals(0, lockReferenceCount(fixture.mods),
                    "普通下载 HTTP 阶段不得持有目录锁");

            installFuture = submitInstallation(
                    installWorker, fixture.game, "A", optiFineTarget, "c21", () -> {
                    });
            InstalledVersion published = installFuture.get(10, TimeUnit.SECONDS);
            assertFalse(downloadFuture.isDone(), "OptiFine 发布期间普通下载仍应停留在 HTTP");
            assertTrue(Files.isDirectory(published.versionDirectory()));
            assertTrue(Files.isRegularFile(optiFineTarget));

            route.release();
            ModDownloadResult downloaded = downloadFuture.get(10, TimeUnit.SECONDS);
            assertEquals(fixture.mods.resolve("other.jar"), downloaded.path());
            assertEquals(1, server.requests.get());
            assertEquals(List.of(FILE_NAME, "other.jar"), entryNames(fixture.mods));
            assertArrayEquals(OTHER_CONTENT,
                    Files.readAllBytes(fixture.mods.resolve("other.jar")));
            assertEquals("optifine-mod-c21",
                    Files.readString(optiFineTarget, StandardCharsets.UTF_8));
            assertEquals(0, lockReferenceCount(fixture.mods));
        } finally {
            settleWorker(downloadWorker, downloadFuture);
            settleWorker(installWorker, installFuture);
        }
    }

    @Test
    void c22ModUpdateHttpDoesNotBlockOptiFinePublication() throws Exception {
        GameFixture fixture = fixture("c22", Map.of("old.jar", OLD_CONTENT));
        Path optiFineTarget = fixture.mods.resolve(FILE_NAME);
        ExecutorService updateWorker = Executors.newSingleThreadExecutor();
        ExecutorService installWorker = Executors.newSingleThreadExecutor();
        Future<ModDownloadResult> updateFuture = null;
        Future<InstalledVersion> installFuture = null;
        try (LocalModServer server = new LocalModServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data, fixture.game))) {
            Route route = server.route("/new.jar", NEW_CONTENT, true);
            ModFile latest = modFile(server.uri("/new.jar"), "new.jar", NEW_CONTENT);
            updateFuture = updateWorker.submit(() -> backend.instances().updateInstanceMod(
                    fixture.game, "B", "old.jar", latest,
                    VersionIsolationMode.NONE, DownloadListener.NONE,
                    new DownloadCancellationToken()));
            assertTrue(route.arrived.await(10, TimeUnit.SECONDS));
            assertEquals(0, lockReferenceCount(fixture.mods),
                    "Mod 更新 HTTP 阶段不得持有目录锁");

            installFuture = submitInstallation(
                    installWorker, fixture.game, "A", optiFineTarget, "c22", () -> {
                    });
            InstalledVersion published = installFuture.get(10, TimeUnit.SECONDS);
            assertFalse(updateFuture.isDone());
            assertTrue(Files.isDirectory(published.versionDirectory()));

            route.release();
            ModDownloadResult updated = updateFuture.get(10, TimeUnit.SECONDS);
            assertEquals(fixture.mods.resolve("new.jar"), updated.path());
            assertEquals(1, server.requests.get());
            assertEquals(List.of(FILE_NAME, "new.jar"), entryNames(fixture.mods));
            assertArrayEquals(NEW_CONTENT,
                    Files.readAllBytes(fixture.mods.resolve("new.jar")));
            assertEquals("ENABLED", explicitState(fixture.data, fixture.mods, "new.jar"));
            assertNull(explicitState(fixture.data, fixture.mods, "old.jar"));
            assertEquals("optifine-mod-c22",
                    Files.readString(optiFineTarget, StandardCharsets.UTF_8));
            assertEquals(0, lockReferenceCount(fixture.mods));
        } finally {
            settleWorker(updateWorker, updateFuture);
            settleWorker(installWorker, installFuture);
        }
    }

    @Test
    void c23OptiFinePublicationDuringDownloadRejectsOrdinaryOverwrite() throws Exception {
        GameFixture fixture = fixture("c23", Map.of());
        Path target = fixture.mods.resolve(FILE_NAME);
        ExecutorService downloadWorker = Executors.newSingleThreadExecutor();
        ExecutorService installWorker = Executors.newSingleThreadExecutor();
        Future<ModDownloadResult> downloadFuture = null;
        Future<InstalledVersion> installFuture = null;
        Path identityWitness = null;
        try (LocalModServer server = new LocalModServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data, fixture.game))) {
            Route route = server.route("/new.jar", NEW_CONTENT, true);
            ModFile file = modFile(server.uri("/new.jar"), FILE_NAME, NEW_CONTENT);
            downloadFuture = downloadWorker.submit(() -> backend.downloads().downloadMod(
                    file, fixture.game, "B", VersionIsolationMode.NONE,
                    DownloadListener.NONE, new DownloadCancellationToken()));
            assertTrue(route.arrived.await(10, TimeUnit.SECONDS));
            assertFalse(Files.exists(target));

            installFuture = submitInstallation(
                    installWorker, fixture.game, "A", target, "c23", () -> {
                    });
            InstalledVersion published = installFuture.get(10, TimeUnit.SECONDS);
            assertTrue(Files.isRegularFile(target));
            assertTrue(Files.isDirectory(published.versionDirectory()));
            BasicFileAttributes publishedAttributes = readRegularFileAttributes(target);
            Object publishedFileKey = publishedAttributes.fileKey();
            long publishedSize = publishedAttributes.size();
            byte[] expectedContent = utf8("optifine-mod-c23");
            assertArrayEquals(expectedContent, Files.readAllBytes(target));
            identityWitness = createIdentityWitness(
                    target, publishedFileKey, root.resolve("c23-witness"));

            route.release();
            Future<ModDownloadResult> failedDownload = downloadFuture;
            ExecutionException downloadFailure = assertThrows(
                    ExecutionException.class, () -> failedDownload.get(15, TimeUnit.SECONDS));
            assertInstanceOf(IOException.class, downloadFailure.getCause());
            assertEquals(1, server.requests.get());
            assertPublishedTargetIdentity(
                    target, publishedFileKey, publishedSize, expectedContent, identityWitness);
            assertEquals(List.of(FILE_NAME), entryNames(fixture.mods));
            assertTrue(Files.isDirectory(fixture.game.resolve("versions/A")));
            assertFalse(hasOptiFineTempFile(fixture.game));
            assertEquals(0, lockReferenceCount(fixture.mods));
        } finally {
            settleWorker(downloadWorker, downloadFuture);
            settleWorker(installWorker, installFuture);
            if (identityWitness != null) {
                Files.deleteIfExists(identityWitness);
            }
        }
    }

    @Test
    void c24OptiFinePublicationDuringUpdateRejectsTargetAndKeepsSourceState() throws Exception {
        GameFixture fixture = fixture("c24", Map.of("old.jar", OLD_CONTENT));
        Path target = fixture.mods.resolve(FILE_NAME);
        new SettingsService(fixture.data).setModDisabledForDirectory(
                fixture.mods, "old.jar", false);
        ExecutorService updateWorker = Executors.newSingleThreadExecutor();
        ExecutorService installWorker = Executors.newSingleThreadExecutor();
        Future<ModDownloadResult> updateFuture = null;
        Future<InstalledVersion> installFuture = null;
        Path identityWitness = null;
        try (LocalModServer server = new LocalModServer();
             CAMLBackend backend = new CAMLBackend(
                     new BackendConfig(fixture.data, fixture.game))) {
            Route route = server.route("/new.jar", NEW_CONTENT, true);
            ModFile latest = modFile(server.uri("/new.jar"), FILE_NAME, NEW_CONTENT);
            updateFuture = updateWorker.submit(() -> backend.instances().updateInstanceMod(
                    fixture.game, "B", "old.jar", latest,
                    VersionIsolationMode.NONE, DownloadListener.NONE,
                    new DownloadCancellationToken()));
            assertTrue(route.arrived.await(10, TimeUnit.SECONDS));
            assertFalse(Files.exists(target));

            installFuture = submitInstallation(
                    installWorker, fixture.game, "A", target, "c24", () -> {
                    });
            InstalledVersion published = installFuture.get(10, TimeUnit.SECONDS);
            assertTrue(Files.isRegularFile(target));
            assertTrue(Files.isDirectory(published.versionDirectory()));
            BasicFileAttributes publishedAttributes = readRegularFileAttributes(target);
            Object publishedFileKey = publishedAttributes.fileKey();
            long publishedSize = publishedAttributes.size();
            byte[] expectedContent = utf8("optifine-mod-c24");
            assertArrayEquals(expectedContent, Files.readAllBytes(target));
            identityWitness = createIdentityWitness(
                    target, publishedFileKey, root.resolve("c24-witness"));

            route.release();
            Future<ModDownloadResult> failedUpdate = updateFuture;
            ExecutionException updateFailure = assertThrows(
                    ExecutionException.class, () -> failedUpdate.get(15, TimeUnit.SECONDS));
            assertInstanceOf(IOException.class, updateFailure.getCause());
            assertEquals(1, server.requests.get());
            assertArrayEquals(OLD_CONTENT,
                    Files.readAllBytes(fixture.mods.resolve("old.jar")));
            assertPublishedTargetIdentity(
                    target, publishedFileKey, publishedSize, expectedContent, identityWitness);
            assertEquals("ENABLED", explicitState(fixture.data, fixture.mods, "old.jar"));
            assertNull(explicitState(fixture.data, fixture.mods, FILE_NAME));
            assertEquals(List.of(FILE_NAME, "old.jar"), entryNames(fixture.mods));
            assertTrue(Files.isDirectory(fixture.game.resolve("versions/A")));
            assertFalse(hasOptiFineTempFile(fixture.game));
            assertEquals(0, lockReferenceCount(fixture.mods));
        } finally {
            settleWorker(updateWorker, updateFuture);
            settleWorker(installWorker, installFuture);
            if (identityWitness != null) {
                Files.deleteIfExists(identityWitness);
            }
        }
    }

    private PendingOptiFineMod pendingMod(String name, Path game, Path target) throws IOException {
        Path source = Files.createDirectories(root.resolve("generated-" + name + "-" + UUID.randomUUID()))
                .resolve(FILE_NAME);
        Files.writeString(source, "optifine-mod-" + name, StandardCharsets.UTF_8);
        return PendingOptiFineMod.prepare(source, game, target);
    }

    private Future<InstalledVersion> submitInstallation(
            ExecutorService worker,
            Path game,
            String instanceId,
            Path target,
            String name,
            Runnable afterLibraryCommit
    ) {
        return worker.submit(() -> InstallationCoordinator.withInstallLocks(
                game, List.of(instanceId), transaction -> {
                    try (VersionDirectoryStage stage = VersionDirectoryStage.create(
                            game, instanceId);
                         PendingOptiFineMod pending = pendingMod(name, game, target)) {
                        InstalledVersion installed = installed(
                                game, stage, instanceId, manifest(instanceId));
                        return OptiFineInstaller.completeInstallation(
                                installed, stage, transaction,
                                new DownloadCancellationToken(), pending, afterLibraryCommit);
                    }
                }));
    }

    private OptiFineInstallerRunner.GeneratedOptiFine generatedForge(String name)
            throws IOException {
        Path staging = Files.createTempDirectory(root, "generated-forge-" + name + "-");
        Path jar = staging.resolve(
                "libraries/optifine/OptiFine/1.20.1_HD_U_I6/"
                        + "OptiFine-1.20.1_HD_U_I6.jar");
        Files.createDirectories(jar.getParent());
        Files.writeString(jar, "optifine-forge-" + name, StandardCharsets.UTF_8);
        JsonObject profile = JsonParser.parseString("""
                {"libraries":[{"name":"optifine:OptiFine:1.20.1_HD_U_I6"}]}
                """).getAsJsonObject();
        return new OptiFineInstallerRunner.GeneratedOptiFine(staging, profile);
    }

    private GameFixture fixture(String name, Map<String, byte[]> modFiles) throws IOException {
        Path base = root.resolve(name);
        Path data = Files.createDirectories(base.resolve("data"));
        Path game = Files.createDirectories(base.resolve("game"));
        Path mods = Files.createDirectories(game.resolve("mods"));
        for (Map.Entry<String, byte[]> entry : modFiles.entrySet()) {
            Files.write(mods.resolve(entry.getKey()), entry.getValue());
        }
        return new GameFixture(data, game, mods);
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

    private static List<String> entryNames(Path directory) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    private static BasicFileAttributes readRegularFileAttributes(Path target) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(
                target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        assertTrue(attributes.isRegularFile(), "目标必须是普通文件: " + target);
        return attributes;
    }

    private static Path createIdentityWitness(
            Path target, Object fileKey, Path witnessDirectory
    ) throws IOException {
        if (fileKey != null) {
            return null;
        }
        Files.createDirectories(witnessDirectory);
        Path witness = witnessDirectory.resolve("witness-" + UUID.randomUUID());
        try {
            Files.createLink(witness, target);
            return witness;
        } catch (UnsupportedOperationException unsupported) {
            return null;
        } catch (FileSystemException unsupported) {
            if (isHardLinkUnsupported(unsupported)) {
                return null;
            }
            throw unsupported;
        }
    }

    private static void assertPublishedTargetIdentity(
            Path target,
            Object expectedFileKey,
            long expectedSize,
            byte[] expectedContent,
            Path identityWitness
    ) throws IOException {
        BasicFileAttributes finalAttributes = readRegularFileAttributes(target);
        assertEquals(expectedSize, finalAttributes.size(), "正式目标大小不得变化");
        assertArrayEquals(expectedContent, Files.readAllBytes(target), "正式目标内容不得变化");
        if (expectedFileKey != null) {
            assertNotNull(finalAttributes.fileKey(), "正式目标最终 fileKey 必须可读");
            assertEquals(expectedFileKey, finalAttributes.fileKey(),
                    "正式目标不得被同内容不同身份的文件替换");
        } else if (identityWitness != null) {
            assertTrue(Files.isSameFile(target, identityWitness),
                    "正式目标必须仍与发布时见证硬链接指向同一文件");
        }
    }

    private static boolean isHardLinkUnsupported(FileSystemException failure) {
        if (failure.getClass() != FileSystemException.class) {
            return false;
        }
        String reason = failure.getReason();
        if (reason == null || reason.isBlank()) {
            return false;
        }
        return switch (reason.strip().toLowerCase(Locale.ROOT)) {
            case "operation not supported",
                 "not supported",
                 "function not implemented",
                 "the request is not supported.",
                 "incorrect function.",
                 "invalid function." -> true;
            default -> false;
        };
    }

    private static VersionInfo manifest(String id) {
        return new VersionInfo(
                id, null, null, null, null, null, null, null, null, null,
                List.of(), null, null, null, null, null, null);
    }

    private static InstalledVersion installed(
            Path game, VersionDirectoryStage stage, String id, VersionInfo manifest
    ) throws IOException {
        Path stagedJson = stage.directory().resolve(id + ".json");
        Files.writeString(stagedJson, "{}", StandardCharsets.UTF_8);
        return new InstalledVersion(
                id, manifest, game, stage.directory(), stagedJson,
                null, game.resolve("libraries"), game.resolve("assets"), null);
    }

    private static boolean awaitLockReferenceCount(
            Path modsDirectory, int expected, long timeout, TimeUnit unit
    ) throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (lockReferenceCount(modsDirectory) < expected) {
            if (System.nanoTime() - deadline >= 0) {
                return false;
            }
            Thread.onSpinWait();
        }
        return true;
    }

    private static boolean awaitLockWaitOrCommit(
            Path modsDirectory, Future<?> future, CountDownLatch commitEntered,
            long timeout, TimeUnit unit
    ) {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (System.nanoTime() - deadline < 0) {
            if (lockReferenceCount(modsDirectory) >= 2) {
                return true;
            }
            if (commitEntered.getCount() == 0 || future.isDone()) {
                return false;
            }
            Thread.onSpinWait();
        }
        return false;
    }

    private static boolean awaitLockWaitOrThreadExit(
            Path modsDirectory, Thread thread, long timeout, TimeUnit unit
    ) {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (System.nanoTime() - deadline < 0) {
            if (lockReferenceCount(modsDirectory) >= 2) {
                return true;
            }
            if (!thread.isAlive()) {
                return false;
            }
            Thread.onSpinWait();
        }
        return false;
    }

    private static boolean awaitWaiterRegistered(
            Path modsDirectory, Thread waiter, CountDownLatch acquired,
            long timeout, TimeUnit unit
    ) {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (System.nanoTime() - deadline < 0) {
            if (lockReferenceCount(modsDirectory) >= 2 || acquired.getCount() == 0) {
                return true;
            }
            if (!waiter.isAlive()) {
                return false;
            }
            Thread.onSpinWait();
        }
        return false;
    }

    private static Throwable awaitFailure(
            Future<?> future, long timeout, TimeUnit unit
    ) throws Exception {
        try {
            future.get(timeout, unit);
            return null;
        } catch (ExecutionException failure) {
            return failure.getCause();
        }
    }

    private static boolean hasOptiFineTempFile(Path gameDirectory) throws IOException {
        try (var paths = Files.list(gameDirectory)) {
            return paths.anyMatch(path -> path.getFileName().toString()
                    .startsWith(".caml-optifine-mod-"));
        }
    }

    private static int lockReferenceCount(Path modsDirectory) {
        try {
            Method method = ModDirectoryLock.class.getDeclaredMethod(
                    "referenceCount", Path.class);
            method.setAccessible(true);
            return (Integer) method.invoke(null, modsDirectory);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("无法查询 ModDirectoryLock 引用计数", failure);
        }
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("等待测试屏障超时");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待测试屏障被中断", failure);
        }
    }

    private static void releaseLock(ModDirectoryLock lock) {
        if (lock != null) {
            lock.close();
        }
    }

    private static void settleWorker(ExecutorService worker, Future<?> future) {
        if (future != null && !future.isDone()) {
            try {
                future.get(10, TimeUnit.SECONDS);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException | java.util.concurrent.TimeoutException ignored) {
                // 清理阶段继续中断工作线程。
            }
        }
        worker.shutdownNow();
        try {
            if (!worker.awaitTermination(10, TimeUnit.SECONDS)) {
                throw new AssertionError("测试执行器未在超时内结束");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError("等待测试执行器结束被中断", failure);
        }
    }

    private static void waitFuture(Future<?> future) {
        if (future == null) {
            return;
        }
        try {
            future.get(10, TimeUnit.SECONDS);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | java.util.concurrent.TimeoutException ignored) {
            // 后续断言会检查真实状态。
        }
    }

    private static String explicitState(
            Path data, Path modsDirectory, String baseFileName
    ) throws IOException {
        Properties properties = new Properties();
        Path settingsFile = data.resolve("settings.properties");
        if (!Files.exists(settingsFile)) {
            return null;
        }
        try (InputStream input = Files.newInputStream(settingsFile)) {
            properties.load(input);
        }
        String raw = properties.getProperty("modStateSnapshot");
        if (raw == null || raw.isBlank()) {
            return null;
        }
        JsonArray entries = JsonParser.parseString(raw).getAsJsonObject()
                .getAsJsonArray("entries");
        String normalizedMods = modsDirectory.toAbsolutePath().normalize().toString();
        for (JsonElement element : entries) {
            var entry = element.getAsJsonObject();
            if (normalizedMods.equals(entry.get("modsDirectory").getAsString())
                    && baseFileName.equals(entry.get("baseFileName").getAsString())) {
                return entry.get("state").getAsString();
            }
        }
        return null;
    }

    private record GameFixture(Path data, Path game, Path mods) {
    }

    private static final class LocalModServer implements AutoCloseable {
        private final HttpServer server;
        private final List<Route> routes = new ArrayList<>();
        private final AtomicInteger requests = new AtomicInteger();
        private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "optifine-shared-mod-http");
            thread.setDaemon(true);
            return thread;
        });

        private LocalModServer() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
            server.start();
        }

        private Route route(String path, byte[] body, boolean blocked) {
            Route route = new Route(body, blocked);
            routes.add(route);
            server.createContext(path, exchange -> {
                requests.incrementAndGet();
                route.handle(exchange);
            });
            return route;
        }

        private String uri(String path) {
            return "http://127.0.0.1:" + server.getAddress().getPort() + path;
        }

        @Override
        public void close() {
            for (Route route : routes) {
                route.release();
            }
            server.stop(0);
            executor.shutdownNow();
        }
    }

    private static final class Route {
        private final byte[] body;
        private final boolean blocked;
        private final CountDownLatch arrived = new CountDownLatch(1);
        private final CountDownLatch released = new CountDownLatch(1);

        private Route(byte[] body, boolean blocked) {
            this.body = body;
            this.blocked = blocked;
        }

        private void handle(HttpExchange exchange) throws IOException {
            arrived.countDown();
            try {
                if (blocked && !released.await(15, TimeUnit.SECONDS)) {
                    throw new IOException("timed out waiting to release HTTP response");
                }
                try (OutputStream output = exchange.getResponseBody()) {
                    exchange.sendResponseHeaders(200, body.length);
                    output.write(body);
                }
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                exchange.close();
            }
        }

        private void release() {
            released.countDown();
        }
    }
}
