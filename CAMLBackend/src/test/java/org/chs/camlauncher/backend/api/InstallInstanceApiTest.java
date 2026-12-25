package org.chs.camlauncher.backend.api;

import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstallInstanceApiTest {
    @Test
    void oldAndNewEntryRejectTheSameExistingTarget(@TempDir Path root) throws Exception {
        Path game = root.resolve("game");
        Files.createDirectories(game.resolve("versions/existing"));
        try (var backend = new CAMLBackend(new BackendConfig(root.resolve("data"), game))) {
            var downloads = backend.downloads();
            var request = new InstallRequest("1.20.1", InstanceId.of("existing"), game,
                    new LoaderSpec.Vanilla());
            var old = assertThrows(BackendException.class, () ->
                    downloads.installVersion("1.20.1", "existing", game, DownloadListener.NONE));
            var current = assertThrows(BackendException.class, () ->
                    downloads.installInstance(request, DownloadListener.NONE, new DownloadCancellationToken()));
            assertEquals("download.setup.nameExists", current.error().code());
            assertEquals(old.error(), current.error());
            var cancelled = new DownloadCancellationToken();
            cancelled.cancel();
            assertThrows(InterruptedException.class, () ->
                    downloads.installInstance(request, DownloadListener.NONE, cancelled));
        }
    }

    @Test
    void standaloneOptiFineInstallRejectsGameVersionMismatch(@TempDir Path root) throws Exception {
        Path game = root.resolve("game");
        try (var backend = new CAMLBackend(new BackendConfig(root.resolve("data"), game))) {
            OptiFineVersion optiFine = new OptiFineVersion(
                    "1.20.1", "HD_U", "I6", "OptiFine_1.20.1_HD_U_I6.jar",
                    null, URI.create("https://example.invalid/optifine.jar"));
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () ->
                    backend.downloads().installOptiFineVersion("1.19.4", "optifine-test",
                            optiFine, game, DownloadListener.NONE));
            assertTrue(error.getMessage().contains("gameVersion mismatch"));
        }
    }
}
