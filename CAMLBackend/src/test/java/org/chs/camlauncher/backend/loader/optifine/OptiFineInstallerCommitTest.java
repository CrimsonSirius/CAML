package org.chs.camlauncher.backend.loader.optifine;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.install.SharedLibraryTransaction;
import org.chs.camlauncher.backend.instance.install.VersionDirectoryStage;
import org.chs.camlauncher.backend.metadata.model.VersionInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptiFineInstallerCommitTest {
    @Test
    void ignoresCancellationAfterSharedLibrariesAreCommitted(@TempDir Path root)
            throws Exception {
        Path gameDirectory = Files.createDirectories(root.resolve("game"));
        Path libraries = gameDirectory.resolve("libraries");
        Path pending = Files.createTempDirectory(root, "pending-libraries-");
        Path pendingJar = pending.resolve(
                "optifine-standalone/OptiFine/1.20.1_HD_U_I6/"
                        + "OptiFine-1.20.1_HD_U_I6.jar");
        Files.createDirectories(pendingJar.getParent());
        Files.writeString(pendingJar, "standalone", StandardCharsets.UTF_8);
        Path publishedJar = libraries.resolve(
                "optifine-standalone/OptiFine/1.20.1_HD_U_I6/"
                        + "OptiFine-1.20.1_HD_U_I6.jar");
        VersionInfo manifest = new VersionInfo(
                "MyOptiFine", null, null, null, null, null, null, null, null, null,
                List.of(), null, null, null, null, null, null);
        DownloadCancellationToken token = new DownloadCancellationToken();

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries);
             VersionDirectoryStage stage = VersionDirectoryStage.create(
                     gameDirectory, "MyOptiFine")) {
            transaction.merge(pending);
            Path stagedJson = stage.directory().resolve("MyOptiFine.json");
            Files.writeString(stagedJson, "{}", StandardCharsets.UTF_8);
            InstalledVersion installed = new InstalledVersion(
                    "MyOptiFine", manifest, gameDirectory, stage.directory(), stagedJson,
                    null, libraries, gameDirectory.resolve("assets"), null);

            InstalledVersion published = OptiFineInstaller.completeInstallation(
                    installed, stage, transaction, token, token::cancel);

            assertTrue(token.isCancelled());
            assertTrue(Files.isDirectory(published.versionDirectory()));
            assertTrue(Files.isRegularFile(publishedJar));
        }

        assertTrue(Files.isRegularFile(publishedJar));
        assertTrue(Files.isDirectory(gameDirectory.resolve("versions/MyOptiFine")));
    }

    @Test
    void stillCancelsBeforeSharedLibraryCommit(@TempDir Path root) throws Exception {
        Path gameDirectory = Files.createDirectories(root.resolve("game"));
        Path libraries = gameDirectory.resolve("libraries");
        Path pending = Files.createTempDirectory(root, "pending-libraries-");
        Path pendingJar = pending.resolve("optifine-standalone/test.jar");
        Files.createDirectories(pendingJar.getParent());
        Files.writeString(pendingJar, "standalone", StandardCharsets.UTF_8);
        VersionInfo manifest = new VersionInfo(
                "MyOptiFine", null, null, null, null, null, null, null, null, null,
                List.of(), null, null, null, null, null, null);
        DownloadCancellationToken token = new DownloadCancellationToken();

        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries);
             VersionDirectoryStage stage = VersionDirectoryStage.create(
                     gameDirectory, "MyOptiFine")) {
            transaction.merge(pending);
            Path stagedJson = stage.directory().resolve("MyOptiFine.json");
            Files.writeString(stagedJson, "{}", StandardCharsets.UTF_8);
            InstalledVersion installed = new InstalledVersion(
                    "MyOptiFine", manifest, gameDirectory, stage.directory(), stagedJson,
                    null, libraries, gameDirectory.resolve("assets"), null);
            token.cancel();

            assertThrows(InterruptedException.class, () ->
                    OptiFineInstaller.completeInstallation(
                            installed, stage, transaction, token));
        }

        assertFalse(Files.exists(libraries.resolve("optifine-standalone/test.jar")));
        assertFalse(Files.exists(gameDirectory.resolve("versions/MyOptiFine")));
    }
}
