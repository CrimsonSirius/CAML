package org.chs.camlauncher.front.viewmodel;

import org.chs.camlauncher.backend.loader.UnverifiedInstaller;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

public record InstallerApprovalRequest(
        UnverifiedInstaller installer,
        CompletableFuture<Boolean> decision
) {
    public InstallerApprovalRequest {
        Objects.requireNonNull(installer, "installer");
        Objects.requireNonNull(decision, "decision");
    }
}
