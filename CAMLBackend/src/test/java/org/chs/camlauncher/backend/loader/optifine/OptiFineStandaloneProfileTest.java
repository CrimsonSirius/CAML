package org.chs.camlauncher.backend.loader.optifine;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.chs.camlauncher.backend.instance.install.SharedLibraryTransaction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptiFineStandaloneProfileTest {
    private static final URI DOWNLOAD_URI = URI.create("https://example.invalid/optifine.jar");

    @Test
    void preparesModernProfileAndBindsStandaloneLibraries(@TempDir Path root)
            throws Exception {
        Path libraries = Files.createDirectories(root.resolve("staging/libraries"));
        writeFile(libraries.resolve(
                "optifine/OptiFine/1.20.1_HD_U_I6/OptiFine-1.20.1_HD_U_I6.jar"));
        writeFile(libraries.resolve(
                "optifine/launchwrapper-of/2.3/launchwrapper-of-2.3.jar"));
        JsonObject generated = parse("""
                {
                  "id": "1.20.1-OptiFine_HD_U_I6",
                  "inheritsFrom": "1.20.1",
                  "mainClass": "net.minecraft.launchwrapper.Launch",
                  "arguments": {"game": ["--tweakClass", "optifine.OptiFineTweaker"]},
                  "libraries": [
                    {
                      "name": "optifine:OptiFine:1.20.1_HD_U_I6",
                      "checksums": ["old"],
                      "downloads": {"artifact": {
                        "path": "optifine/OptiFine/1.20.1_HD_U_I6/OptiFine-1.20.1_HD_U_I6.jar",
                        "url": "https://example.invalid/not-local.jar",
                        "sha1": "deadbeef",
                        "size": 123
                      }}
                    },
                    {"name": "optifine:launchwrapper-of:2.3"},
                    {
                      "name": "com.example:remote:1.0",
                      "downloads": {"artifact": {
                        "path": "com/example/remote/1.0/remote-1.0.jar",
                        "url": "https://example.invalid/remote.jar"
                      }}
                    }
                  ]
                }
                """);

        JsonObject profile = OptiFineStandaloneProfile.prepare(
                generated, "1.20.1", "MyOptiFine", optiFine("1.20.1", "I6"));

        assertEquals("MyOptiFine", profile.get("id").getAsString());
        assertEquals("1.20.1", profile.get("inheritsFrom").getAsString());
        assertEquals("net.minecraft.launchwrapper.Launch",
                profile.get("mainClass").getAsString());
        assertEquals("[\"--tweakClass\",\"optifine.OptiFineTweaker\"]",
                profile.getAsJsonObject("arguments").get("game").toString());
        assertEquals("1.20.1-OptiFine_HD_U_I6", generated.get("id").getAsString());
        OptiFineStandaloneProfile.ensurePatchLibraryFile(
                profile, optiFine("1.20.1", "I6"), libraries);
        try (SharedLibraryTransaction transaction =
                     SharedLibraryTransaction.begin(root.resolve("libraries"))) {
            OptiFineGeneratedLibraries.prepareAndMerge(
                    profile,
                    libraries,
                    OptiFineGeneratedLibraries.Layout.STANDALONE,
                    transaction,
                    null
            );
        }

        JsonObject patch = library(profile, 0);
        JsonObject patchArtifact = artifact(patch);
        assertEquals("optifine-standalone/OptiFine/1.20.1_HD_U_I6/"
                        + "OptiFine-1.20.1_HD_U_I6.jar",
                patchArtifact.get("path").getAsString());
        assertFalse(patchArtifact.has("url"));
        assertFalse(patchArtifact.has("sha1"));
        assertFalse(patchArtifact.has("size"));
        assertFalse(patch.has("checksums"));

        JsonObject launchWrapperArtifact = artifact(library(profile, 1));
        assertEquals("optifine-standalone/launchwrapper-of/2.3/"
                        + "launchwrapper-of-2.3.jar",
                launchWrapperArtifact.get("path").getAsString());
        assertFalse(launchWrapperArtifact.has("url"));

        JsonObject remoteArtifact = artifact(library(profile, 2));
        assertEquals("https://example.invalid/remote.jar",
                remoteArtifact.get("url").getAsString());
        assertEquals("com/example/remote/1.0/remote-1.0.jar",
                remoteArtifact.get("path").getAsString());
        assertFalse(Files.exists(libraries.resolve("optifine")));
        assertTrue(Files.isRegularFile(libraries.resolve(
                "optifine-standalone/OptiFine/1.20.1_HD_U_I6/"
                        + "OptiFine-1.20.1_HD_U_I6.jar")));
    }

    @Test
    void preservesLegacyMinecraftArguments(@TempDir Path root) throws Exception {
        Path libraries = Files.createDirectories(root.resolve("staging/libraries"));
        writeFile(libraries.resolve(
                "optifine/OptiFine/1.12.2_HD_U_G5/OptiFine-1.12.2_HD_U_G5.jar"));
        JsonObject generated = parse("""
                {
                  "id": "1.12.2-OptiFine_HD_U_G5",
                  "inheritsFrom": "1.12.2",
                  "mainClass": "net.minecraft.launchwrapper.Launch",
                  "minecraftArguments": "--username ${auth_player_name} --tweakClass optifine.OptiFineTweaker",
                  "libraries": [{"name": "optifine:OptiFine:1.12.2_HD_U_G5"}]
                }
                """);

        JsonObject profile = OptiFineStandaloneProfile.prepare(
                generated, "1.12.2", "MyOptiFine", optiFine("1.12.2", "G5"));

        assertEquals("--username ${auth_player_name} --tweakClass optifine.OptiFineTweaker",
                profile.get("minecraftArguments").getAsString());
        assertFalse(profile.has("arguments"));
        OptiFineStandaloneProfile.ensurePatchLibraryFile(
                profile, optiFine("1.12.2", "G5"), libraries);
        try (SharedLibraryTransaction transaction =
                     SharedLibraryTransaction.begin(root.resolve("libraries"))) {
            OptiFineGeneratedLibraries.prepareAndMerge(
                    profile,
                    libraries,
                    OptiFineGeneratedLibraries.Layout.STANDALONE,
                    transaction,
                    null
            );
        }
        assertEquals("optifine-standalone/OptiFine/1.12.2_HD_U_G5/"
                        + "OptiFine-1.12.2_HD_U_G5.jar",
                artifact(library(profile, 0)).get("path").getAsString());
    }

    @Test
    void rejectsInvalidGeneratedProfiles(@TempDir Path root) throws Exception {
        Path libraries = root.resolve("libraries");
        writeFile(libraries.resolve(
                "optifine/OptiFine/1.20.1_HD_U_I6/OptiFine-1.20.1_HD_U_I6.jar"));
        OptiFineVersion requested = optiFine("1.20.1", "I6");

        assertThrows(IOException.class, () -> OptiFineStandaloneProfile.prepare(
                parse("""
                        {"id":"1.20.1-OptiFine_HD_U_I6","inheritsFrom":"1.20.2",
                         "mainClass":"net.minecraft.launchwrapper.Launch",
                         "libraries":[{"name":"optifine:OptiFine:1.20.1_HD_U_I6"}]}
                        """),
                "1.20.1", "MyOptiFine", requested));

        assertThrows(IOException.class, () -> OptiFineStandaloneProfile.prepare(
                parse("""
                        {"id":"1.20.1-OptiFine_HD_U_I6","inheritsFrom":"1.20.1",
                         "libraries":[{"name":"optifine:OptiFine:1.20.1_HD_U_I6"}]}
                        """),
                "1.20.1", "MyOptiFine", requested));

        assertThrows(IOException.class, () -> OptiFineStandaloneProfile.prepare(
                parse("""
                        {"id":"1.20.1-OptiFine_HD_U_I7","inheritsFrom":"1.20.1",
                         "mainClass":"net.minecraft.launchwrapper.Launch",
                         "libraries":[{"name":"optifine:OptiFine:1.20.1_HD_U_I7"}]}
                        """),
                "1.20.1", "MyOptiFine", requested));

        assertThrows(IOException.class, () -> OptiFineStandaloneProfile.prepare(
                parse("""
                        {"id":"1.20.1-OptiFine_HD_U_I6","inheritsFrom":"1.20.1",
                         "mainClass":"net.minecraft.launchwrapper.Launch",
                         "libraries":[]}
                        """),
                "1.20.1", "MyOptiFine", requested));

        Path missingLibraries = root.resolve("missing-libraries");
        Files.createDirectories(missingLibraries);
        JsonObject valid = OptiFineStandaloneProfile.prepare(
                parse("""
                        {"id":"1.20.1-OptiFine_HD_U_I6","inheritsFrom":"1.20.1",
                         "mainClass":"net.minecraft.launchwrapper.Launch",
                         "libraries":[{"name":"optifine:OptiFine:1.20.1_HD_U_I6"}]}
                        """),
                "1.20.1", "MyOptiFine", requested);
        assertThrows(IOException.class, () -> OptiFineStandaloneProfile.ensurePatchLibraryFile(
                valid, requested, missingLibraries));
    }

    private static OptiFineVersion optiFine(String gameVersion, String patch) {
        return new OptiFineVersion(gameVersion, "HD_U", patch,
                "OptiFine_" + gameVersion + "_HD_U_" + patch + ".jar", null, DOWNLOAD_URI);
    }

    private static JsonObject parse(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static JsonObject library(JsonObject profile, int index) {
        return profile.getAsJsonArray("libraries").get(index).getAsJsonObject();
    }

    private static JsonObject artifact(JsonObject library) {
        return library.getAsJsonObject("downloads").getAsJsonObject("artifact");
    }

    private static void writeFile(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "test", StandardCharsets.UTF_8);
    }
}
