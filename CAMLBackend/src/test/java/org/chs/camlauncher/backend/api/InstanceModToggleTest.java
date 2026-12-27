package org.chs.camlauncher.backend.api;

import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstanceModToggleTest {
    @TempDir
    Path root;

    @Test
    void togglesJarSuffixAndCamlConfig() throws Exception {
        Path game = root.resolve("game");
        Path mods = game.resolve("versions").resolve("1.21.4").resolve("mods");
        Files.createDirectories(mods);
        Path enabled = mods.resolve("demo.jar");
        Files.writeString(enabled, "jar");

        CAMLBackend backend = new CAMLBackend(new BackendConfig(root.resolve("data"), game));
        try (backend) {
            backend.instances().setModDisabled(game, "1.21.4", "demo.jar", true);

            Path disabled = mods.resolve("demo.jar.disabled");
            assertFalse(Files.exists(enabled));
            assertTrue(Files.isRegularFile(disabled));
            assertFalse(backend.instances().inspectInstance(game, "1.21.4")
                    .mods().get(0).enabled());
            assertTrue(new SettingsService(root.resolve("data"))
                    .configuredDisabledModsForDirectory(game, "1.21.4", mods)
                    .contains("demo.jar"));
            assertTrue(new SettingsService(root.resolve("data"))
                    .disabledMods(game, "1.21.4").isEmpty());

            backend.instances().setModDisabled(game, "1.21.4", "demo.jar", false);
            assertTrue(Files.isRegularFile(enabled));
            assertFalse(Files.exists(disabled));
            assertTrue(backend.instances().inspectInstance(game, "1.21.4")
                    .mods().get(0).enabled());
            assertTrue(new SettingsService(root.resolve("data"))
                    .configuredDisabledModsForDirectory(game, "1.21.4", mods)
                    .isEmpty());
            assertTrue(new SettingsService(root.resolve("data"))
                    .disabledMods(game, "1.21.4").isEmpty());
        }
    }

    @Test
    void enablesCaseInsensitiveDisabledModFile() throws Exception {
        Path game = root.resolve("game");
        Path mods = game.resolve("versions").resolve("1.21.4").resolve("mods");
        Files.createDirectories(mods);
        Files.writeString(mods.resolve("demo.jar.DISABLED"), "jar");

        CAMLBackend backend = new CAMLBackend(new BackendConfig(root.resolve("data"), game));
        try (backend) {
            backend.instances().setModDisabled(game, "1.21.4", "demo.jar", false);

            assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
            assertFalse(Files.exists(mods.resolve("demo.jar.DISABLED")));
            assertTrue(new SettingsService(root.resolve("data"))
                    .configuredDisabledModsForDirectory(game, "1.21.4", mods)
                    .isEmpty());
            assertTrue(new SettingsService(root.resolve("data"))
                    .disabledMods(game, "1.21.4").isEmpty());
        }
    }

    @Test
    void corruptDisabledModsRollsBackDisableOperation() throws Exception {
        Path game = root.resolve("game-corrupt-disable");
        Path mods = Files.createDirectories(
                game.resolve("versions").resolve("1.21.4").resolve("mods"));
        Path enabled = mods.resolve("old.jar");
        Files.writeString(enabled, "old-mod", StandardCharsets.UTF_8);
        Path data = root.resolve("data-corrupt-disable");
        Files.createDirectories(data);
        Path settings = data.resolve("settings.properties");
        Files.writeString(settings, "disabledMods={not-json\n", StandardCharsets.UTF_8);
        byte[] settingsBefore = Files.readAllBytes(settings);

        CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game));
        try (backend) {
            assertThrows(IOException.class, () ->
                    backend.instances().setModDisabled(
                            game, "1.21.4", "old.jar", true));

            assertTrue(Files.isRegularFile(enabled));
            assertEquals("old-mod", Files.readString(enabled, StandardCharsets.UTF_8));
            assertFalse(Files.exists(mods.resolve("old.jar.disabled")));
            assertArrayEquals(settingsBefore, Files.readAllBytes(settings));
        }
    }

    @Test
    void corruptDisabledModsRollsBackEnableOperation() throws Exception {
        Path game = root.resolve("game-corrupt-enable");
        Path mods = Files.createDirectories(
                game.resolve("versions").resolve("1.21.4").resolve("mods"));
        Path disabled = mods.resolve("old.jar.disabled");
        Files.writeString(disabled, "old-disabled", StandardCharsets.UTF_8);
        Path data = root.resolve("data-corrupt-enable");
        Files.createDirectories(data);
        Path settings = data.resolve("settings.properties");
        Files.writeString(settings, "disabledMods={not-json\n", StandardCharsets.UTF_8);
        byte[] settingsBefore = Files.readAllBytes(settings);

        CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game));
        try (backend) {
            assertThrows(IOException.class, () ->
                    backend.instances().setModDisabled(
                            game, "1.21.4", "old.jar", false));

            assertTrue(Files.isRegularFile(disabled));
            assertEquals("old-disabled", Files.readString(disabled, StandardCharsets.UTF_8));
            assertFalse(Files.exists(mods.resolve("old.jar")));
            assertArrayEquals(settingsBefore, Files.readAllBytes(settings));
        }
    }
}
