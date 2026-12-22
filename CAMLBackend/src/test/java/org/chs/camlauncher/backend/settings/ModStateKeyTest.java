package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.instance.layout.GameDataLayout;
import org.chs.camlauncher.backend.instance.layout.InstanceLayout;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ModStateKeyTest {
    @TempDir
    Path temp;

    @Test
    void t01KeepsNormalFileName() {
        Path mods = temp.resolve("game/mods");
        ModStateKey key = ModStateKey.of(mods, "old.jar");

        assertEquals(mods.toAbsolutePath().normalize(), key.modsDirectory());
        assertEquals("old.jar", key.baseFileName());
    }

    @Test
    void t02LowercaseDisabledSuffixMatchesBaseName() {
        Path mods = temp.resolve("game/mods");

        assertEquals(ModStateKey.of(mods, "old.jar"),
                ModStateKey.of(mods, "old.jar.disabled"));
    }

    @Test
    void t03UppercaseDisabledSuffixMatchesBaseName() {
        Path mods = temp.resolve("game/mods");

        assertEquals(ModStateKey.of(mods, "old.jar"),
                ModStateKey.of(mods, "old.jar.DISABLED"));
    }

    @Test
    void t04MixedCaseDisabledSuffixMatchesBaseName() {
        Path mods = temp.resolve("game/mods");

        assertEquals(ModStateKey.of(mods, "old.jar"),
                ModStateKey.of(mods, "old.jar.DiSaBlEd"));
    }

    @Test
    void t05RelativeAndAbsoluteDirectoriesProduceEqualKeys() {
        Path relative = Path.of("game", "mods");
        Path absolute = relative.toAbsolutePath().normalize();

        assertEquals(absolute, ModStateKey.of(relative, "old.jar").modsDirectory());
        assertEquals(ModStateKey.of(relative, "old.jar"),
                ModStateKey.of(absolute, "old.jar"));
    }

    @Test
    void t06EquivalentPathsProduceEqualKeys() {
        Path direct = temp.resolve("game").resolve("mods");
        Path withParentTraversal = temp.resolve("game").resolve("..")
                .resolve("game").resolve("mods");

        assertEquals(ModStateKey.of(direct, "old.jar"),
                ModStateKey.of(withParentTraversal, "old.jar"));
    }

    @Test
    void t07DifferentDirectoriesProduceDifferentKeys() {
        ModStateKey first = ModStateKey.of(temp.resolve("gameA/mods"), "old.jar");
        ModStateKey second = ModStateKey.of(temp.resolve("gameB/mods"), "old.jar");

        assertNotEquals(first, second);
    }

    @Test
    void t08DifferentBaseNamesProduceDifferentKeys() {
        Path mods = temp.resolve("game/mods");

        assertNotEquals(ModStateKey.of(mods, "first.jar"),
                ModStateKey.of(mods, "second.jar"));
    }

    @Test
    void t09PreservesBaseFileNameCase() {
        Path mods = temp.resolve("game/mods");

        assertEquals("Example.jar", ModStateKey.of(mods, "Example.jar").baseFileName());
        assertEquals("Example.JAR", ModStateKey.of(mods, "Example.JAR").baseFileName());
        assertEquals("EXAMPLE.jar", ModStateKey.of(mods, "EXAMPLE.jar").baseFileName());
        assertEquals("Example.jar",
                ModStateKey.of(mods, "Example.jar.disabled").baseFileName());
        assertEquals("Example.JAR",
                ModStateKey.of(mods, "Example.JAR.DISABLED").baseFileName());
        assertNotEquals(ModStateKey.of(mods, "Example.jar"),
                ModStateKey.of(mods, "example.jar"));
    }

    @Test
    void t10RejectsInvalidFileNames() {
        Path mods = temp.resolve("game/mods");
        List<String> invalidNames = List.of(
                "",
                "   ",
                ".",
                "..",
                "../old.jar",
                "sub/old.jar",
                "sub\\old.jar",
                "/tmp/old.jar",
                "old.zip",
                "old.jar.disabled.disabled",
                "old\u0000.jar",
                "sub/old.jar.disabled");

        for (String invalidName : invalidNames) {
            assertThrows(IllegalArgumentException.class,
                    () -> ModStateKey.of(mods, invalidName), invalidName);
        }
    }

    @Test
    void rejectsNulBeforeNormalizingFileName() {
        Path mods = temp.resolve("game/mods");
        List<String> invalidNames = List.of(
                "\0old.jar",
                "old.jar\0",
                "ol\0d.jar",
                "old.jar.disabled\0",
                "\0old.jar.DISABLED\0",
                " \0old.jar "
        );

        for (String name : invalidNames) {
            String label = name.replace("\0", "<NUL>");
            assertThrows(IllegalArgumentException.class,
                    () -> ModStateKey.of(mods, name), label + " via of");
            assertThrows(IllegalArgumentException.class,
                    () -> new ModStateKey(mods, name), label + " via constructor");
        }
        assertEquals(
                ModStateKey.of(mods, "old.jar"),
                ModStateKey.of(mods, " old.jar.DISABLED "));
    }

    @Test
    void t11RejectsNullDirectoryAndFileName() {
        Path mods = temp.resolve("game/mods");

        assertThrows(NullPointerException.class, () -> ModStateKey.of(null, "old.jar"));
        assertThrows(NullPointerException.class, () -> ModStateKey.of(mods, null));
    }

    @Test
    void t12ConstructsKeyWithoutCreatingMissingDirectory() {
        Path mods = temp.resolve("missing").resolve("mods");
        assertFalse(Files.exists(mods));

        ModStateKey key = ModStateKey.of(mods, "old.jar");

        assertEquals(mods.toAbsolutePath().normalize(), key.modsDirectory());
        assertFalse(Files.exists(mods));
        assertFalse(Files.exists(mods.getParent()));
    }

    @Test
    void t13EquivalentKeysWorkInHashMap() {
        Path mods = temp.resolve("game/mods");
        ModStateKey first = ModStateKey.of(mods, "old.jar");
        ModStateKey equivalent = ModStateKey.of(mods, "old.jar.DISABLED");
        Map<ModStateKey, String> values = new HashMap<>();

        values.put(first, "present");

        assertEquals("present", values.get(equivalent));
        assertEquals(first.hashCode(), equivalent.hashCode());
    }

    @Test
    void t14TwoNoneInstancesShareActualDirectoryIdentity() {
        Path game = temp.resolve("games/two-none");
        Path modsA = InstanceLayout.of(game, "A")
                .contentDirectory("mods", VersionIsolationMode.NONE);
        Path modsB = InstanceLayout.of(game, "B")
                .contentDirectory("mods", VersionIsolationMode.NONE);

        assertEquals(modsA, modsB);
        assertEquals(ModStateKey.of(modsA, "shared.jar"),
                ModStateKey.of(modsB, "shared.jar"));
    }

    @Test
    void t15SameInstanceDifferentIsolationProducesDifferentKeys() {
        Path game = temp.resolve("games/same-instance");
        InstanceLayout layout = InstanceLayout.of(game, "A");
        Path noneMods = layout.contentDirectory("mods", VersionIsolationMode.NONE);
        Path fullMods = layout.contentDirectory("mods", VersionIsolationMode.FULL);

        assertNotEquals(ModStateKey.of(noneMods, "shared.jar"),
                ModStateKey.of(fullMods, "shared.jar"));
    }

    @Test
    void t16TwoFullInstancesProduceDifferentKeys() {
        Path game = temp.resolve("games/two-full");
        Path modsA = InstanceLayout.of(game, "A")
                .contentDirectory("mods", VersionIsolationMode.FULL);
        Path modsB = InstanceLayout.of(game, "B")
                .contentDirectory("mods", VersionIsolationMode.FULL);

        assertNotEquals(ModStateKey.of(modsA, "shared.jar"),
                ModStateKey.of(modsB, "shared.jar"));
    }

    @Test
    void t17ModpackForcesFullDirectoryIdentity() throws Exception {
        Path game = temp.resolve("games/modpack");
        Path versionDirectory = Files.createDirectories(
                game.resolve("versions").resolve("A"));
        Files.writeString(versionDirectory.resolve(GameDataLayout.MODPACK_MARKER_FILE), "{}");
        InstanceLayout layout = InstanceLayout.of(game, "A");
        Path noneMods = layout.contentDirectory("mods", VersionIsolationMode.NONE);
        Path fullMods = layout.contentDirectory("mods", VersionIsolationMode.FULL);

        assertEquals(versionDirectory.resolve("mods").toAbsolutePath().normalize(), noneMods);
        assertEquals(fullMods, noneMods);
        assertEquals(ModStateKey.of(noneMods, "shared.jar"),
                ModStateKey.of(fullMods, "shared.jar"));
    }

    @Test
    void t18DifferentGameRootsProduceDifferentKeys() {
        Path modsA = InstanceLayout.of(temp.resolve("game-root-a"), "A")
                .contentDirectory("mods", VersionIsolationMode.FULL);
        Path modsB = InstanceLayout.of(temp.resolve("game-root-b"), "A")
                .contentDirectory("mods", VersionIsolationMode.FULL);

        assertNotEquals(ModStateKey.of(modsA, "shared.jar"),
                ModStateKey.of(modsB, "shared.jar"));
    }
}
