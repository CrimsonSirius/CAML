package org.chs.camlauncher.backend.instance.install;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstallationCoordinatorTest {
    @TempDir
    Path gameDirectory;

    @Test
    void acquiresInstanceLockBeforeSharedLibraryTransaction() throws Exception {
        List<String> order = new ArrayList<>();
        InstallationCoordinator.LockObserver observer = new InstallationCoordinator.LockObserver() {
            @Override
            public void onInstanceAcquired(String instanceId) {
                order.add(instanceId);
            }

            @Override
            public void onLibrariesAcquired() {
                order.add("libraries");
            }
        };

        SharedLibraryTransaction current = InstallationCoordinator.withInstallLocks(
                gameDirectory,
                "ordered-instance",
                Duration.ofSeconds(5),
                observer,
                transaction -> {
                    assertSame(transaction, SharedLibraryTransaction.current(
                            gameDirectory.resolve("libraries")));
                    return transaction;
                });

        assertEquals(List.of("ordered-instance", "libraries"), order);
        assertNotNull(current);
        assertNull(SharedLibraryTransaction.current(gameDirectory.resolve("libraries")));
    }

    @Test
    void sortsMultipleInstanceLocksBeforeOpeningLibraries() throws Exception {
        List<String> order = new ArrayList<>();
        InstallationCoordinator.LockObserver observer = new InstallationCoordinator.LockObserver() {
            @Override
            public void onInstanceAcquired(String instanceId) {
                order.add(instanceId);
            }

            @Override
            public void onLibrariesAcquired() {
                order.add("libraries");
            }
        };

        InstallationCoordinator.withInstallLocks(
                gameDirectory,
                List.of("z-instance", "a-instance"),
                Duration.ofSeconds(5),
                observer,
                transaction -> {
                    assertTrue(InstanceInstallLock.isHeldByCurrentThread(
                            gameDirectory, "a-instance"));
                    assertTrue(InstanceInstallLock.isHeldByCurrentThread(
                            gameDirectory, "z-instance"));
                    assertSame(transaction, SharedLibraryTransaction.current(
                            gameDirectory.resolve("libraries")));
                    return transaction;
                });

        assertEquals(List.of("a-instance", "z-instance", "libraries"), order);
    }

    @Test
    void rejectsNewInstanceLockWhileLibraryTransactionIsHeld() throws Exception {
        try (SharedLibraryTransaction ignored = SharedLibraryTransaction.begin(
                gameDirectory.resolve("libraries"))) {
            ignored.commit();
            assertThrows(IllegalStateException.class, () -> InstallationCoordinator.withInstance(
                    gameDirectory, "late-instance", Duration.ofSeconds(1), () -> null));
        }
    }
}
