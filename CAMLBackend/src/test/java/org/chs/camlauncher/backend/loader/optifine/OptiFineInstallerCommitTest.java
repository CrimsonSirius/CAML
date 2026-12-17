package org.chs.camlauncher.backend.loader.optifine;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.install.SharedLibraryTransaction;
import org.chs.camlauncher.backend.instance.install.VersionDirectoryStage;
import org.chs.camlauncher.backend.metadata.model.VersionInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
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

    @Test
    void cancelledBeforePublishDoesNotCreateSharedMod(@TempDir Path root) throws Exception {
        Path gameDirectory = Files.createDirectories(root.resolve("game"));
        Path libraries = gameDirectory.resolve("libraries");
        Path target = Files.createDirectories(gameDirectory.resolve("mods"))
                .resolve("OptiFine-1.20.1_HD_U_I6.jar");
        VersionInfo manifest = manifest("MyOptiFine");
        DownloadCancellationToken token = new DownloadCancellationToken();
        token.cancel();

        try (PendingOptiFineMod pending = pendingMod(root, gameDirectory, target);
             SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries);
             VersionDirectoryStage stage = VersionDirectoryStage.create(
                     gameDirectory, "MyOptiFine")) {
            InstalledVersion installed = installed(gameDirectory, stage, "MyOptiFine", manifest);
            assertThrows(InterruptedException.class, () ->
                    OptiFineInstaller.completeInstallation(
                            installed, stage, transaction, token, pending, () -> {
                            }));
        }

        assertFalse(Files.exists(target));
        assertFalse(hasOptiFineTempFile(gameDirectory));
    }

    @Test
    void publishesPendingModAndKeepsItAfterLateCancellation(@TempDir Path root) throws Exception {
        Path gameDirectory = Files.createDirectories(root.resolve("game"));
        Path libraries = gameDirectory.resolve("libraries");
        Path target = Files.createDirectories(gameDirectory.resolve("mods"))
                .resolve("OptiFine-1.20.1_HD_U_I6.jar");
        VersionInfo manifest = manifest("MyOptiFine");
        DownloadCancellationToken token = new DownloadCancellationToken();

        try (PendingOptiFineMod pending = pendingMod(root, gameDirectory, target);
             SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries);
             VersionDirectoryStage stage = VersionDirectoryStage.create(
                     gameDirectory, "MyOptiFine")) {
            Path pendingLibraries = Files.createTempDirectory(root, "pending-libraries-");
            Path pendingJar = pendingLibraries.resolve("optifine-standalone/test.jar");
            Files.createDirectories(pendingJar.getParent());
            Files.writeString(pendingJar, "standalone", StandardCharsets.UTF_8);
            transaction.merge(pendingLibraries);
            InstalledVersion installed = installed(gameDirectory, stage, "MyOptiFine", manifest);

            InstalledVersion published = OptiFineInstaller.completeInstallation(
                    installed, stage, transaction, token, pending, token::cancel);

            assertTrue(token.isCancelled());
            assertTrue(Files.isRegularFile(published.versionJson()));
            assertTrue(Files.isRegularFile(
                    libraries.resolve("optifine-standalone/test.jar")));
        }

        assertTrue(Files.isRegularFile(target));
        assertFalse(hasOptiFineTempFile(gameDirectory));
    }

    @Test
    void conflictingSharedModRollsBackMaterializedLibraries(@TempDir Path root) throws Exception {
        Path gameDirectory = Files.createDirectories(root.resolve("game"));
        Path libraries = gameDirectory.resolve("libraries");
        Path target = Files.createDirectories(gameDirectory.resolve("mods"))
                .resolve("OptiFine-1.20.1_HD_U_I6.jar");
        Files.writeString(target, "conflicting-existing", StandardCharsets.UTF_8);
        VersionInfo manifest = manifest("MyOptiFine");
        DownloadCancellationToken token = new DownloadCancellationToken();

        try (PendingOptiFineMod pending = pendingMod(root, gameDirectory, target);
             SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries);
             VersionDirectoryStage stage = VersionDirectoryStage.create(
                     gameDirectory, "MyOptiFine")) {
            Path pendingLibraries = Files.createTempDirectory(root, "pending-libraries-");
            Path pendingJar = pendingLibraries.resolve("optifine-standalone/test.jar");
            Files.createDirectories(pendingJar.getParent());
            Files.writeString(pendingJar, "standalone", StandardCharsets.UTF_8);
            transaction.merge(pendingLibraries);
            InstalledVersion installed = installed(gameDirectory, stage, "MyOptiFine", manifest);

            assertThrows(BackendException.class, () -> OptiFineInstaller.completeInstallation(
                    installed, stage, transaction, token, pending, () -> {
                    }));
        }

        assertFalse(Files.exists(libraries.resolve("optifine-standalone/test.jar")));
        assertFalse(Files.exists(gameDirectory.resolve("versions/MyOptiFine")));
        assertEquals("conflicting-existing", Files.readString(target, StandardCharsets.UTF_8));
        assertFalse(hasOptiFineTempFile(gameDirectory));
    }

    @Test
    void versionDirectoryFailureBeforePublishRollsBackCreatedSharedMod(@TempDir Path root)
            throws Exception {
        Path gameDirectory = Files.createDirectories(root.resolve("game"));
        Path libraries = gameDirectory.resolve("libraries");
        Path target = Files.createDirectories(gameDirectory.resolve("mods"))
                .resolve("OptiFine-1.20.1_HD_U_I6.jar");
        Path existingVersion = Files.createDirectories(
                gameDirectory.resolve("versions/MyOptiFine"));
        VersionInfo manifest = manifest("MyOptiFine");
        DownloadCancellationToken token = new DownloadCancellationToken();

        try (PendingOptiFineMod pending = pendingMod(root, gameDirectory, target);
             SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries);
             VersionDirectoryStage stage = VersionDirectoryStage.create(
                     gameDirectory, "MyOptiFine")) {
            InstalledVersion installed = installed(gameDirectory, stage, "MyOptiFine", manifest);
            assertThrows(IOException.class, () -> OptiFineInstaller.completeInstallation(
                    installed, stage, transaction, token, pending, () -> {
                    }));
        }

        assertFalse(Files.exists(target));
        assertTrue(Files.isDirectory(existingVersion));
        assertFalse(hasVersionStaging(gameDirectory));
        assertFalse(hasOptiFineTempFile(gameDirectory));
    }

    @Test
    void versionDirectoryFailureAfterPublishKeepsCreatedSharedMod(@TempDir Path root)
            throws Exception {
        Path gameDirectory = Files.createDirectories(root.resolve("game"));
        Path libraries = gameDirectory.resolve("libraries");
        Path target = Files.createDirectories(gameDirectory.resolve("mods"))
                .resolve("OptiFine-1.20.1_HD_U_I6.jar");
        VersionInfo manifest = manifest("MyOptiFine");
        DownloadCancellationToken token = new DownloadCancellationToken();

        try (PendingOptiFineMod pending = pendingMod(root, gameDirectory, target);
             SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(libraries);
             VersionDirectoryStage stage = VersionDirectoryStage.create(
                     gameDirectory, "MyOptiFine")) {
            InstalledVersion installed = installed(gameDirectory, stage, "bad/name", manifest);
            assertThrows(RuntimeException.class, () -> OptiFineInstaller.completeInstallation(
                    installed, stage, transaction, token, pending, () -> {
                    }));
        }

        assertTrue(Files.isDirectory(gameDirectory.resolve("versions/MyOptiFine")));
        assertTrue(Files.isRegularFile(target));
        assertFalse(hasOptiFineTempFile(gameDirectory));
    }

    private static VersionInfo manifest(String id) {
        return new VersionInfo(
                id, null, null, null, null, null, null, null, null, null,
                List.of(), null, null, null, null, null, null);
    }

    private static InstalledVersion installed(Path gameDirectory, VersionDirectoryStage stage,
            String id, VersionInfo manifest) throws Exception {
        Path stagedJson = stage.directory().resolve("MyOptiFine.json");
        Files.writeString(stagedJson, "{}", StandardCharsets.UTF_8);
        return new InstalledVersion(
                id, manifest, gameDirectory, stage.directory(), stagedJson,
                null, gameDirectory.resolve("libraries"),
                gameDirectory.resolve("assets"), null);
    }

    private static PendingOptiFineMod pendingMod(Path root, Path gameDirectory, Path target)
            throws Exception {
        Path source = Files.createDirectories(root.resolve("generated"))
                .resolve("OptiFine-1.20.1_HD_U_I6.jar");
        Files.writeString(source, "optifine-mod", StandardCharsets.UTF_8);
        return PendingOptiFineMod.prepare(source, gameDirectory, target);
    }

    private static boolean hasOptiFineTempFile(Path gameDirectory) throws Exception {
        try (var paths = Files.list(gameDirectory)) {
            return paths.anyMatch(path -> path.getFileName().toString()
                    .startsWith(".caml-optifine-mod-"));
        }
    }

    private static boolean hasVersionStaging(Path gameDirectory) throws Exception {
        Path versions = gameDirectory.resolve("versions");
        if (!Files.isDirectory(versions)) {
            return false;
        }
        try (var paths = Files.list(versions)) {
            return paths.anyMatch(path -> path.getFileName().toString()
                    .startsWith(".caml-version-install-"));
        }
    }
}
