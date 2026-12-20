package org.chs.camlauncher.backend.loader;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstallerApprovalServiceTest {
    private static final UnverifiedInstaller INSTALLER =
            new UnverifiedInstaller("Forge", URI.create("https://example.invalid/installer.jar"));

    @Test
    void deniesWhenNoHandlerIsRegistered() throws Exception {
        assertFalse(new InstallerApprovalService().requireApproval(
                INSTALLER, new DownloadCancellationToken()));
    }

    @Test
    void returnsHandlerDecision() throws Exception {
        InstallerApprovalService service = new InstallerApprovalService();
        service.setApproval(installer -> CompletableFuture.completedFuture(true));

        assertTrue(service.requireApproval(INSTALLER, new DownloadCancellationToken()));
    }

    @Test
    void cancellationNotifiesWithdrawalWithoutCompletingExternalDecision() throws Exception {
        InstallerApprovalService service = new InstallerApprovalService();
        CompletableFuture<Boolean> decision = new CompletableFuture<>();
        CountDownLatch requested = new CountDownLatch(1);
        AtomicReference<UnverifiedInstaller> withdrawnInstaller = new AtomicReference<>();
        AtomicReference<CompletableFuture<Boolean>> withdrawnDecision = new AtomicReference<>();
        service.setApproval(new InstallerApproval() {
            @Override
            public CompletableFuture<Boolean> confirm(UnverifiedInstaller installer) {
                requested.countDown();
                return decision;
            }

            @Override
            public void withdraw(UnverifiedInstaller installer, CompletableFuture<Boolean> future) {
                withdrawnInstaller.set(installer);
                withdrawnDecision.set(future);
            }
        });
        DownloadCancellationToken token = new DownloadCancellationToken();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> result = executor.submit(
                    () -> service.requireApproval(INSTALLER, token));
            assertTrue(requested.await(5, TimeUnit.SECONDS));
            token.cancel();
            ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> result.get(5, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof InterruptedException);
            assertSame(INSTALLER, withdrawnInstaller.get());
            assertSame(decision, withdrawnDecision.get());
            assertFalse(decision.isDone());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void defaultWithdrawalKeepsLambdaCompatibilityAndExternalDecisionOwnership() throws Exception {
        InstallerApprovalService service = new InstallerApprovalService();
        CompletableFuture<Boolean> decision = new CompletableFuture<>();
        CountDownLatch requested = new CountDownLatch(1);
        InstallerApproval approval = installer -> {
            requested.countDown();
            return decision;
        };
        service.setApproval(approval);
        DownloadCancellationToken token = new DownloadCancellationToken();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> result = executor.submit(
                    () -> service.requireApproval(INSTALLER, token));
            assertTrue(requested.await(5, TimeUnit.SECONDS));
            token.cancel();
            ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> result.get(5, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof InterruptedException);
            assertFalse(decision.isDone());
            assertTrue(decision.complete(true));
        } finally {
            executor.shutdownNow();
        }
    }
}
