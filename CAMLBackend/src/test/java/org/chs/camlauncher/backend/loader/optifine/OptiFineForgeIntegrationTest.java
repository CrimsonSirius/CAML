package org.chs.camlauncher.backend.loader.optifine;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.chs.camlauncher.backend.instance.install.SharedLibraryTransaction;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptiFineForgeIntegrationTest {
    @Test
    void relocatesTransformedLibrariesAndUpdatesLegacyForgeManifest(@TempDir Path root)
            throws Exception {
        Path staging = Files.createTempDirectory(root, "optifine-generated-");
        Path generatedLibraries = staging.resolve("libraries");
        Path optiFineJar = generatedLibraries.resolve(
                "optifine/OptiFine/1.12.2_HD_U_G5/OptiFine-1.12.2_HD_U_G5.jar");
        Path launchWrapperJar = generatedLibraries.resolve(
                "optifine/launchwrapper-of/2.1/launchwrapper-of-2.1.jar");
        createJar(optiFineJar, Map.of(
                "META-INF/mods.toml", "modLoader=\"javafml\"\n",
                "patch.class", "patch"));
        createJar(launchWrapperJar, Map.of(
                "META-INF/mods.toml", "modLoader=\"javafml\"\n",
                "launch.class", "launch"));
        JsonObject generatedProfile = JsonParser.parseString("""
                {
                  "id": "1.12.2-OptiFine_HD_U_G5",
                  "libraries": [
                    {"name": "optifine:OptiFine:1.12.2_HD_U_G5"},
                    {"name": "optifine:launchwrapper-of:2.1"}
                  ]
                }
                """).getAsJsonObject();
        JsonObject forgeJson = JsonParser.parseString("""
                {
                  "mainClass": "net.minecraft.launchwrapper.Launch",
                  "libraries": [{"name": "net.minecraftforge:forge:1.12.2"}],
                  "arguments": {"game": ["--username", "Steve"]}
                }
                """).getAsJsonObject();
        Path librariesRoot = root.resolve("libraries");
        Path existingForgePatch = librariesRoot.resolve(
                "optifine/OptiFine/1.12.2_HD_U_G5/OptiFine-1.12.2_HD_U_G5.jar");
        Files.createDirectories(existingForgePatch.getParent());
        Files.writeString(existingForgePatch, "old-forge-patch", StandardCharsets.UTF_8);

        try (OptiFineInstallerRunner.GeneratedOptiFine generated =
                     new OptiFineInstallerRunner.GeneratedOptiFine(staging, generatedProfile);
             SharedLibraryTransaction transaction =
                     SharedLibraryTransaction.begin(librariesRoot)) {
            OptiFineForgeIntegration.installLegacyLibraries(
                    forgeJson, generated, transaction);
            transaction.materialize();
            transaction.commit();
        }

        Path relocatedOptiFine = librariesRoot.resolve(
                "optifine-forge/OptiFine/1.12.2_HD_U_G5/OptiFine-1.12.2_HD_U_G5.jar");
        Path relocatedLaunchWrapper = librariesRoot.resolve(
                "optifine-forge/launchwrapper-of/2.1/launchwrapper-of-2.1.jar");
        assertTrue(Files.isRegularFile(relocatedOptiFine));
        assertTrue(Files.isRegularFile(relocatedLaunchWrapper));
        assertEquals("old-forge-patch",
                Files.readString(existingForgePatch, StandardCharsets.UTF_8));
        assertFalse(Files.exists(librariesRoot.resolve(
                "optifine/launchwrapper-of/2.1/launchwrapper-of-2.1.jar")));
        assertFalse(zipEntries(relocatedOptiFine).contains("META-INF/mods.toml"));
        assertTrue(zipEntries(relocatedOptiFine).contains("patch.class"));
        assertFalse(zipEntries(relocatedLaunchWrapper).contains("META-INF/mods.toml"));

        assertEquals(3, forgeJson.getAsJsonArray("libraries").size());
        JsonObject optiFineLibrary = forgeJson.getAsJsonArray("libraries").get(1)
                .getAsJsonObject();
        JsonObject optiFineArtifact = optiFineLibrary.getAsJsonObject("downloads")
                .getAsJsonObject("artifact");
        assertEquals("optifine-forge/OptiFine/1.12.2_HD_U_G5/"
                        + "OptiFine-1.12.2_HD_U_G5.jar",
                optiFineArtifact.get("path").getAsString());
        assertFalse(optiFineArtifact.has("url"));
        JsonObject launchWrapperLibrary = forgeJson.getAsJsonArray("libraries").get(2)
                .getAsJsonObject();
        assertEquals("optifine-forge/launchwrapper-of/2.1/launchwrapper-of-2.1.jar",
                launchWrapperLibrary.getAsJsonObject("downloads")
                        .getAsJsonObject("artifact").get("path").getAsString());
        String gameArguments = forgeJson.getAsJsonObject("arguments")
                .getAsJsonArray("game").toString();
        assertTrue(gameArguments.contains("--tweakClass"));
        assertTrue(gameArguments.contains("optifine.OptiFineForgeTweaker"));
    }

    @Test
    void fullIsolationWritesOnlyVersionStagingMods(@TempDir Path root) throws Exception {
        Path staging = Files.createTempDirectory(root, "optifine-generated-");
        Path jar = staging.resolve(
                "libraries/optifine/OptiFine/1.20.1_HD_U_I6/OptiFine-1.20.1_HD_U_I6.jar");
        createJar(jar, Map.of("mods.toml", "mod"));
        JsonObject generatedProfile = JsonParser.parseString("""
                {"libraries":[{"name":"optifine:OptiFine:1.20.1_HD_U_I6"}]}
                """).getAsJsonObject();
        Path gameDirectory = root.resolve("game");
        Path rootMods = Files.createDirectories(gameDirectory.resolve("mods"));
        Path sentinel = rootMods.resolve("sentinel.jar");
        Files.writeString(sentinel, "keep-root-file", StandardCharsets.UTF_8);
        Path versionStaging = Files.createDirectories(
                gameDirectory.resolve("versions/.caml-version-install-test"));

        try (OptiFineInstallerRunner.GeneratedOptiFine generated =
                     new OptiFineInstallerRunner.GeneratedOptiFine(staging, generatedProfile)) {
            try (PendingOptiFineMod pending = OptiFineForgeIntegration.prepareModernForgeMod(
                    generated, "forge-instance", gameDirectory, versionStaging,
                    VersionIsolationMode.FULL)) {
                pending.publishIfNeeded();
                pending.markCommitted();
            }
        }

        assertTrue(Files.isRegularFile(versionStaging.resolve(
                "mods/OptiFine-1.20.1_HD_U_I6.jar")));
        assertFalse(Files.exists(rootMods.resolve("OptiFine-1.20.1_HD_U_I6.jar")));
        assertEquals("keep-root-file", Files.readString(sentinel, StandardCharsets.UTF_8));
        assertFalse(hasOptiFineTempFile(gameDirectory));
    }

    @Test
    void noneIsolationPublishesOnlySharedRootModsAfterPrepare(@TempDir Path root)
            throws Exception {
        Path staging = Files.createTempDirectory(root, "optifine-generated-");
        Path jar = staging.resolve(
                "libraries/optifine/OptiFine/1.20.1_HD_U_I6/OptiFine-1.20.1_HD_U_I6.jar");
        createJar(jar, Map.of("mods.toml", "mod"));
        JsonObject generatedProfile = JsonParser.parseString("""
                {"libraries":[{"name":"optifine:OptiFine:1.20.1_HD_U_I6"}]}
                """).getAsJsonObject();
        Path gameDirectory = root.resolve("game");
        Path rootMods = Files.createDirectories(gameDirectory.resolve("mods"));
        Path sentinel = rootMods.resolve("sentinel.jar");
        Files.writeString(sentinel, "keep-root-file", StandardCharsets.UTF_8);
        Path versionStaging = Files.createDirectories(
                gameDirectory.resolve("versions/.caml-version-install-test"));

        try (OptiFineInstallerRunner.GeneratedOptiFine generated =
                     new OptiFineInstallerRunner.GeneratedOptiFine(staging, generatedProfile);
             PendingOptiFineMod pending = OptiFineForgeIntegration.prepareModernForgeMod(
                     generated, "forge-instance", gameDirectory, versionStaging,
                     VersionIsolationMode.NONE)) {
            assertFalse(Files.exists(rootMods.resolve("OptiFine-1.20.1_HD_U_I6.jar")));
            assertTrue(hasOptiFineTempFile(gameDirectory));
            pending.publishIfNeeded();
            pending.markCommitted();
        }

        assertTrue(Files.isRegularFile(rootMods.resolve("OptiFine-1.20.1_HD_U_I6.jar")));
        assertFalse(Files.exists(versionStaging.resolve("mods/OptiFine-1.20.1_HD_U_I6.jar")));
        assertEquals("keep-root-file", Files.readString(sentinel, StandardCharsets.UTF_8));
        assertFalse(hasOptiFineTempFile(gameDirectory));
    }

    private static boolean hasOptiFineTempFile(Path directory) throws Exception {
        try (var paths = Files.list(directory)) {
            return paths.anyMatch(path -> path.getFileName().toString()
                    .startsWith(".caml-optifine-mod-"));
        }
    }

    private static void createJar(Path jar, Map<String, String> entries) throws Exception {
        Files.createDirectories(jar.getParent());
        try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                output.putNextEntry(new ZipEntry(entry.getKey()));
                output.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                output.closeEntry();
            }
        }
    }

    private static java.util.Set<String> zipEntries(Path jar) throws Exception {
        java.util.Set<String> entries = new java.util.HashSet<>();
        try (ZipInputStream input = new ZipInputStream(Files.newInputStream(jar))) {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                entries.add(entry.getName());
            }
        }
        return entries;
    }
}
