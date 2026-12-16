package org.chs.camlauncher.backend.instance.layout;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GameDataLayoutTest {

    @TempDir
    Path gameDirectory;

    @Test
    void fullModeAlwaysUsesVersionDirectory() {
        Path versionDirectory = gameDirectory.resolve("versions").resolve("1.21.4");

        assertEquals(
                versionDirectory,
                GameDataLayout.resolve(gameDirectory, versionDirectory, VersionIsolationMode.FULL)
        );
    }

    @Test
    void noneModeAlwaysUsesRootDirectory() {
        Path versionDirectory = gameDirectory.resolve("versions").resolve("1.21.4");

        assertEquals(
                gameDirectory,
                GameDataLayout.resolve(gameDirectory, versionDirectory, VersionIsolationMode.NONE)
        );
    }

    @Test
    void modpackForcesFullIsolationOnlyForInstanceResolution() throws Exception {
        Path versionDirectory = gameDirectory.resolve("versions").resolve("modpack");
        Files.createDirectories(versionDirectory);
        Files.writeString(versionDirectory.resolve(GameDataLayout.MODPACK_MARKER_FILE), "{}");

        assertEquals(
                VersionIsolationMode.FULL,
                GameDataLayout.effectiveIsolation(versionDirectory, VersionIsolationMode.NONE)
        );
        assertEquals(
                versionDirectory,
                GameDataLayout.resolveForInstance(
                        gameDirectory, versionDirectory, VersionIsolationMode.NONE)
        );
    }
}
