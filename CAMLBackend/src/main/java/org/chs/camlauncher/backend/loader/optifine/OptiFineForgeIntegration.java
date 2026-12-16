package org.chs.camlauncher.backend.loader.optifine;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.install.SharedLibraryTransaction;
import org.chs.camlauncher.backend.io.AtomicFiles;
import org.chs.camlauncher.backend.metadata.model.LibraryArtifact;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * 将 OptiFine 安装器产物合并进 Forge 组合安装。
 */
final class OptiFineForgeIntegration {
    static final String LAUNCH_WRAPPER_MAIN = "net.minecraft.launchwrapper.Launch";
    private static final String OPTIFINE_FORGE_TWEAKER = "optifine.OptiFineForgeTweaker";
    private static final String OPTIFINE_LIBRARIES = "optifine";
    private static final String RELOCATED_OPTIFINE_LIBRARIES = "optifine-forge";

    private OptiFineForgeIntegration() {
    }

    static void installLegacyLibraries(JsonObject forgeJson,
            OptiFineInstallerRunner.GeneratedOptiFine generated,
            SharedLibraryTransaction libraryTransaction) throws IOException {
        Objects.requireNonNull(forgeJson, "forgeJson");
        Objects.requireNonNull(generated, "generated");
        Objects.requireNonNull(libraryTransaction, "libraryTransaction");
        Path libraries = generated.librariesDirectory();
        relocateTransformedLibraries(libraries);
        JsonObject optiFineProfile = generated.profile();
        OptiFineStandaloneProfile.bindLocalLibraries(optiFineProfile, libraries,
                OptiFineForgeIntegration::legacyLibraryPath);
        removeModsToml(libraries.resolve(RELOCATED_OPTIFINE_LIBRARIES));
        libraryTransaction.merge(libraries);
        mergeManifest(forgeJson, optiFineProfile);
    }

    static void installModernForgeMod(OptiFineInstallerRunner.GeneratedOptiFine generated,
            InstalledVersion forge) throws IOException {
        Objects.requireNonNull(generated, "generated");
        Objects.requireNonNull(forge, "forge");
        Path jar = findOptiFineJar(generated.librariesDirectory(), generated.profile());
        Path versionMods = forge.versionDirectory().resolve("mods");
        Files.createDirectories(versionMods);
        Files.copy(jar, versionMods.resolve(jar.getFileName()),
                StandardCopyOption.REPLACE_EXISTING);

        Path rootMods = forge.gameDirectory().resolve("mods");
        if (!rootMods.equals(versionMods)) {
            Files.createDirectories(rootMods);
            Files.copy(jar, rootMods.resolve(jar.getFileName()),
                    StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void relocateTransformedLibraries(Path libraries) throws IOException {
        Path source = libraries.resolve(OPTIFINE_LIBRARIES);
        if (!Files.isDirectory(source)) {
            return;
        }
        Path target = libraries.resolve(RELOCATED_OPTIFINE_LIBRARIES);
        if (Files.exists(target)) {
            throw new IOException("OptiFine 临时库目标目录已存在: " + target);
        }
        Files.move(source, target);
    }

    private static String legacyLibraryPath(String relativePath) {
        String prefix = OPTIFINE_LIBRARIES + "/";
        return relativePath.startsWith(prefix)
                ? RELOCATED_OPTIFINE_LIBRARIES + "/" + relativePath.substring(prefix.length())
                : relativePath;
    }

    static void mergeManifest(JsonObject forge, JsonObject optiFine) {
        Objects.requireNonNull(forge, "forge");
        Objects.requireNonNull(optiFine, "optiFine");
        JsonArray forgeLibraries = array(forge, "libraries");
        Set<String> names = new HashSet<>();
        for (JsonElement element : forgeLibraries) {
            if (element.isJsonObject() && element.getAsJsonObject().has("name")) {
                names.add(element.getAsJsonObject().get("name").getAsString());
            }
        }
        for (JsonElement element : array(optiFine, "libraries")) {
            if (element.isJsonObject()) {
                JsonObject library = element.getAsJsonObject().deepCopy();
                String name = library.has("name") ? library.get("name").getAsString() : "";
                if (!name.isBlank() && names.add(name)) {
                    if (name.startsWith("optifine:")) {
                        stripChecksum(library);
                    }
                    forgeLibraries.add(library);
                }
            }
        }

        String mainClass = forge.has("mainClass") ? forge.get("mainClass").getAsString() : "";
        if (LAUNCH_WRAPPER_MAIN.equals(mainClass)) {
            appendForgeTweaker(forge);
        }
    }

    private static void appendForgeTweaker(JsonObject forge) {
        JsonObject arguments = forge.has("arguments") && forge.get("arguments").isJsonObject()
                ? forge.getAsJsonObject("arguments") : null;
        if (arguments != null) {
            JsonArray game = arguments.has("game") && arguments.get("game").isJsonArray()
                    ? arguments.getAsJsonArray("game") : new JsonArray();
            if (!contains(game, OPTIFINE_FORGE_TWEAKER)) {
                game.add("--tweakClass");
                game.add(OPTIFINE_FORGE_TWEAKER);
            }
            arguments.add("game", game);
            return;
        }

        String value = forge.has("minecraftArguments")
                ? forge.get("minecraftArguments").getAsString() : "";
        if (!value.contains(OPTIFINE_FORGE_TWEAKER)) {
            forge.addProperty("minecraftArguments",
                    value + (value.isBlank() ? "" : " ")
                            + "--tweakClass " + OPTIFINE_FORGE_TWEAKER);
        }
    }

    private static boolean contains(JsonArray values, String value) {
        for (JsonElement element : values) {
            if (element.isJsonPrimitive() && value.equals(element.getAsString())) {
                return true;
            }
        }
        return false;
    }

    private static void stripChecksum(JsonObject library) {
        library.remove("checksums");
        if (!library.has("downloads") || !library.get("downloads").isJsonObject()) {
            return;
        }
        JsonObject downloads = library.getAsJsonObject("downloads");
        if (downloads.has("artifact") && downloads.get("artifact").isJsonObject()) {
            JsonObject artifact = downloads.getAsJsonObject("artifact");
            artifact.remove("sha1");
            artifact.remove("size");
        }
    }

    private static JsonArray array(JsonObject object, String key) {
        if (object.has(key) && object.get(key).isJsonArray()) {
            return object.getAsJsonArray(key);
        }
        JsonArray array = new JsonArray();
        object.add(key, array);
        return array;
    }

    private static Path findOptiFineJar(Path libraries, JsonObject generated) throws IOException {
        for (JsonElement element : array(generated, "libraries")) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject library = element.getAsJsonObject();
            String name = library.has("name") ? library.get("name").getAsString() : "";
            if (!name.startsWith("optifine:OptiFine:")) {
                continue;
            }
            String relativePath = LibraryArtifact.relativePath(name);
            if (relativePath == null) {
                continue;
            }
            Path jar = libraries.resolve(relativePath);
            if (Files.isRegularFile(jar)) {
                return jar;
            }
        }
        throw new IOException("OptiFine 安装器没有生成 OptiFine mod jar");
    }

    private static void removeModsToml(Path optifineLibraries) throws IOException {
        if (!Files.isDirectory(optifineLibraries)) {
            return;
        }
        try (Stream<Path> files = Files.walk(optifineLibraries)) {
            List<Path> jars = files.filter(path -> path.getFileName().toString().endsWith(".jar"))
                    .toList();
            for (Path jar : jars) {
                removeZipEntry(jar, "META-INF/mods.toml");
            }
        }
    }

    private static void removeZipEntry(Path jar, String entryName) throws IOException {
        Path temporary = Files.createTempFile(jar.getParent(), "caml-optifine-lib-", ".jar");
        try {
            try (ZipInputStream input = new ZipInputStream(Files.newInputStream(jar));
                 ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(temporary))) {
                ZipEntry entry;
                while ((entry = input.getNextEntry()) != null) {
                    if (entryName.equals(entry.getName())) {
                        continue;
                    }
                    output.putNextEntry(new ZipEntry(entry.getName()));
                    input.transferTo(output);
                    output.closeEntry();
                }
            }
            AtomicFiles.replace(temporary, jar);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
