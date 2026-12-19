package org.chs.camlauncher.front.view.download;

import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PendingInstallConfirmationTest {
    @TempDir
    Path tempDirectory;

    @Test
    void newOperationStartsChecking() {
        PendingInstallConfirmation confirmation = confirmation();

        assertEquals(PendingInstallConfirmation.State.CHECKING, confirmation.state());
        assertTrue(confirmation.isActive());
        assertEquals(3, confirmation.selectionEpoch());
        assertEquals(7, confirmation.sourceRevision());
    }

    @Test
    void checkingOperationCanAwaitConfirmation() {
        PendingInstallConfirmation confirmation = confirmation();

        assertTrue(confirmation.awaitConfirmation());
        assertEquals(PendingInstallConfirmation.State.AWAITING_CONFIRMATION, confirmation.state());
        assertTrue(confirmation.isActive());
    }

    @Test
    void checkingOperationCanBeSubmittedDirectly() {
        PendingInstallConfirmation confirmation = confirmation();

        assertTrue(confirmation.tryClaimSubmission());
        assertEquals(PendingInstallConfirmation.State.SUBMITTED, confirmation.state());
        assertFalse(confirmation.isActive());
    }

    @Test
    void awaitingConfirmationOperationCanBeSubmitted() {
        PendingInstallConfirmation confirmation = confirmation();
        assertTrue(confirmation.awaitConfirmation());

        assertTrue(confirmation.tryClaimSubmission());
        assertEquals(PendingInstallConfirmation.State.SUBMITTED, confirmation.state());
        assertFalse(confirmation.tryClaimSubmission());
    }

    @Test
    void repeatedSubmissionOnlySucceedsOnce() {
        PendingInstallConfirmation confirmation = confirmation();

        assertTrue(confirmation.tryClaimSubmission());
        assertFalse(confirmation.tryClaimSubmission());
    }

    @Test
    void cancelledOperationCannotBeSubmitted() {
        PendingInstallConfirmation confirmation = confirmation();

        assertTrue(confirmation.cancel());
        assertFalse(confirmation.tryClaimSubmission());
        assertEquals(PendingInstallConfirmation.State.CANCELLED, confirmation.state());
    }

    @Test
    void submittedOperationCannotReactivateOrCancel() {
        PendingInstallConfirmation confirmation = confirmation();
        assertTrue(confirmation.tryClaimSubmission());

        assertFalse(confirmation.awaitConfirmation());
        assertFalse(confirmation.tryClaimSubmission());
        assertFalse(confirmation.cancel());
        assertEquals(PendingInstallConfirmation.State.SUBMITTED, confirmation.state());
    }

    @Test
    void repeatedCancellationIsSafe() {
        PendingInstallConfirmation confirmation = confirmation();

        assertTrue(confirmation.cancel());
        assertFalse(confirmation.cancel());
        assertEquals(PendingInstallConfirmation.State.CANCELLED, confirmation.state());
    }

    @Test
    void cancelledOperationCannotEnterAwaitingConfirmation() {
        PendingInstallConfirmation confirmation = confirmation();
        assertTrue(confirmation.cancel());

        assertFalse(confirmation.awaitConfirmation());
        assertEquals(PendingInstallConfirmation.State.CANCELLED, confirmation.state());
    }

    private PendingInstallConfirmation confirmation() {
        InstallRequest request = new InstallRequest(
                "1.20.1", InstanceId.of("instance"), tempDirectory,
                new LoaderSpec.Vanilla());
        return new PendingInstallConfirmation(request, 3, 7);
    }
}
