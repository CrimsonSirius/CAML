package org.chs.camlauncher.backend.api;

import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;

class BackendInstallationRecoveryTest {
    @TempDir
    Path root;

    @Test
    void startupRecoversDefaultAndStoredGameLocations() throws Exception {
        Path dataDirectory = root.resolve("data");
        Path defaultGameDirectory = root.resolve("default-game");
        Path currentGameDirectory = root.resolve("current-game");
        Path storedGameDirectory = root.resolve("stored-game");
        SettingsService settings = new SettingsService(dataDirectory);
        settings.addGameLocation(storedGameDirectory, "Stored");
        settings.setGameDirectory(currentGameDirectory);
        Path defaultStage = createOrphanStage(defaultGameDirectory);
        Path currentStage = createOrphanStage(currentGameDirectory);
        Path storedStage = createOrphanStage(storedGameDirectory);

        try (CAMLBackend backend = new CAMLBackend(
                new BackendConfig(dataDirectory, defaultGameDirectory))) {
            backend.start();
            assertFalse(Files.exists(defaultStage));
            assertFalse(Files.exists(currentStage));
            assertFalse(Files.exists(storedStage));
        }
    }

    private static Path createOrphanStage(Path gameDirectory) throws Exception {
        Path stage = gameDirectory.resolve("versions/.caml-version-install-startup");
        Files.createDirectories(stage);
        Files.writeString(stage.resolve("partial.json"), "{}");
        return stage;
    }
}
