package org.chs.camlauncher.backend.instance.install;

import org.chs.camlauncher.backend.instance.name.InstanceNameRules;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/**
 * 安装/启动准备统一锁层级：先实例锁，再共享 libraries 事务。
 *
 * <p>所有会发布版本目录或修改共享库的入口都必须经过这里，避免不同安装器
 * 以相反顺序获取锁而形成 ABBA 死锁。只读启动准备在读取共享库前也会执行
 * stale transaction 恢复。</p>
 */
public final class InstallationCoordinator {
    private InstallationCoordinator() {
    }

    @FunctionalInterface
    public interface LockedAction<T> {
        T run(SharedLibraryTransaction libraryTransaction)
                throws IOException, InterruptedException;
    }

    @FunctionalInterface
    public interface InstanceAction<T> {
        T run() throws IOException, InterruptedException;
    }

    interface LockObserver {
        void onInstanceAcquired(String instanceId);

        void onLibrariesAcquired();
    }

    private static final LockObserver NO_OBSERVER = new LockObserver() {
        @Override
        public void onInstanceAcquired(String instanceId) {
        }

        @Override
        public void onLibrariesAcquired() {
        }
    };

    public static <T> T withInstance(Path gameDirectory, String instanceId, InstanceAction<T> action)
            throws IOException, InterruptedException {
        return withInstance(gameDirectory, instanceId, InstallationLockSupport.DEFAULT_TIMEOUT,
                action);
    }

    static <T> T withInstance(Path gameDirectory, String instanceId, Duration timeout,
                              InstanceAction<T> action)
            throws IOException, InterruptedException {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Objects.requireNonNull(action, "action");
        Path librariesRoot = gameDirectory.toAbsolutePath().normalize().resolve("libraries");
        if (SharedLibraryTransaction.current(librariesRoot) != null
                && !InstanceInstallLock.isHeldByCurrentThread(gameDirectory, instanceId)) {
            throw new IllegalStateException("共享库事务已持有时不能追加实例锁: " + instanceId);
        }
        try (InstanceInstallLock ignored = InstanceInstallLock.acquire(
                gameDirectory, instanceId, timeout)) {
            return action.run();
        }
    }

    public static <T> T withInstallLocks(Path gameDirectory, String instanceId,
                                         LockedAction<T> action)
            throws IOException, InterruptedException {
        return withInstallLocks(gameDirectory, List.of(instanceId),
                InstallationLockSupport.DEFAULT_TIMEOUT, NO_OBSERVER, action);
    }

    public static <T> T withInstallLocks(Path gameDirectory, Collection<String> instanceIds,
                                         LockedAction<T> action)
            throws IOException, InterruptedException {
        return withInstallLocks(gameDirectory, instanceIds,
                InstallationLockSupport.DEFAULT_TIMEOUT, NO_OBSERVER, action);
    }

    static <T> T withInstallLocks(Path gameDirectory, String instanceId, Duration timeout,
                                  LockObserver observer, LockedAction<T> action)
            throws IOException, InterruptedException {
        return withInstallLocks(gameDirectory, List.of(instanceId), timeout, observer, action);
    }

    static <T> T withInstallLocks(Path gameDirectory, Collection<String> instanceIds,
                                  Duration timeout, LockObserver observer,
                                  LockedAction<T> action)
            throws IOException, InterruptedException {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Objects.requireNonNull(instanceIds, "instanceIds");
        Objects.requireNonNull(observer, "observer");
        Objects.requireNonNull(action, "action");

        LinkedHashSet<String> normalizedIds = new LinkedHashSet<>();
        for (String instanceId : instanceIds) {
            normalizedIds.add(InstanceNameRules.validate(instanceId));
        }
        List<String> orderedIds = new ArrayList<>(normalizedIds);
        orderedIds.sort(String::compareTo);
        if (orderedIds.isEmpty()) {
            throw new IllegalArgumentException("instanceIds must not be empty");
        }

        Path librariesRoot = gameDirectory.toAbsolutePath().normalize().resolve("libraries");
        SharedLibraryTransaction existing = SharedLibraryTransaction.current(librariesRoot);
        if (existing != null) {
            for (String instanceId : orderedIds) {
                if (!InstanceInstallLock.isHeldByCurrentThread(gameDirectory, instanceId)) {
                    throw new IllegalStateException(
                            "共享库事务已持有时必须先在事务之前锁定实例: " + instanceId);
                }
                observer.onInstanceAcquired(instanceId);
            }
            observer.onLibrariesAcquired();
            return action.run(existing);
        }

        List<InstanceInstallLock> locks = new ArrayList<>(orderedIds.size());
        Throwable primaryFailure = null;
        try {
            for (String instanceId : orderedIds) {
                locks.add(InstanceInstallLock.acquire(gameDirectory, instanceId, timeout));
                observer.onInstanceAcquired(instanceId);
            }
            try (SharedLibraryTransaction libraryTransaction = SharedLibraryTransaction.begin(
                    librariesRoot, timeout)) {
                observer.onLibrariesAcquired();
                return action.run(libraryTransaction);
            }
        } catch (IOException | InterruptedException | RuntimeException | Error e) {
            primaryFailure = e;
            throw e;
        } finally {
            try {
                closeLocks(locks);
            } catch (IOException closeFailure) {
                if (primaryFailure != null) {
                    primaryFailure.addSuppressed(closeFailure);
                } else {
                    throw closeFailure;
                }
            }
        }
    }

    private static void closeLocks(List<InstanceInstallLock> locks) throws IOException {
        IOException failure = null;
        for (int index = locks.size() - 1; index >= 0; index--) {
            try {
                locks.get(index).close();
            } catch (IOException e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    /**
     * 在读取共享库前恢复崩溃残留事务；同一线程已有事务时由事务本身保证已恢复。
     */
    public static void recoverLibraries(Path gameDirectory)
            throws IOException, InterruptedException {
        Path librariesRoot = gameDirectory.toAbsolutePath().normalize().resolve("libraries");
        if (SharedLibraryTransaction.current(librariesRoot) != null) {
            return;
        }
        try (SharedLibraryTransaction ignored = SharedLibraryTransaction.begin(librariesRoot)) {
            // begin() 在持锁状态下恢复残留 journal。
        }
    }
}
