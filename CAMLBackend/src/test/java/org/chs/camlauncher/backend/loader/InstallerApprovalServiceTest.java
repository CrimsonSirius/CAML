package org.chs.camlauncher.backend.loader;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertFalse;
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
}
