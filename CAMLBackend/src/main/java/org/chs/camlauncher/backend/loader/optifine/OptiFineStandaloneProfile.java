package org.chs.camlauncher.backend.loader.optifine;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.chs.camlauncher.backend.io.SafePaths;
import org.chs.camlauncher.backend.metadata.model.LibraryArtifact;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * 把 OptiFine 官方安装器生成的版本配置转换为独立实例 Profile。
 */
final class OptiFineStandaloneProfile {
    private static final String PATCH_LIBRARY_PREFIX = "optifine:OptiFine:";

    private OptiFineStandaloneProfile() {
    }

    static JsonObject prepare(JsonObject generated, String gameVersion, String instanceId,
            OptiFineVersion optiFineVersion, Path generatedLibraries) throws IOException {
        Objects.requireNonNull(generated, "generated");
        Objects.requireNonNull(gameVersion, "gameVersion");
        Objects.requireNonNull(instanceId, "instanceId");
        Objects.requireNonNull(optiFineVersion, "optiFineVersion");
        Objects.requireNonNull(generatedLibraries, "generatedLibraries");

        JsonObject profile = generated.deepCopy();
        profile.addProperty("id", instanceId);
        validateInheritance(profile, gameVersion);
        validateMainClass(profile);
        validatePatchLibrary(profile, optiFineVersion);
        bindLocalLibraries(profile, generatedLibraries);
        ensurePatchLibraryFile(profile, optiFineVersion, generatedLibraries);
        return profile;
    }

    static void bindLocalLibraries(JsonObject profile, Path generatedLibraries) throws IOException {
        bindLocalLibraries(profile, generatedLibraries, UnaryOperator.identity());
    }

    static void bindLocalLibraries(JsonObject profile, Path generatedLibraries,
            UnaryOperator<String> pathResolver) throws IOException {
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(generatedLibraries, "generatedLibraries");
        Objects.requireNonNull(pathResolver, "pathResolver");
        for (JsonElement element : libraries(profile)) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject library = element.getAsJsonObject();
            String name = string(library, "name");
            if (name.isBlank()) {
                continue;
            }
            String relativePath = localArtifactPath(library, name);
            if (relativePath == null || relativePath.isBlank()) {
                continue;
            }
            String mappedPath = pathResolver.apply(relativePath);
            if (mappedPath == null || mappedPath.isBlank()) {
                continue;
            }
            Path file;
            try {
                file = SafePaths.resolveUnder(
                        generatedLibraries, mappedPath, "OptiFine generated library");
            } catch (IllegalArgumentException e) {
                throw new IOException("OptiFine 本地库路径无效: " + mappedPath, e);
            }
            if (!Files.isRegularFile(file)) {
                continue;
            }
            JsonObject downloads = library.has("downloads")
                    && library.get("downloads").isJsonObject()
                    ? library.getAsJsonObject("downloads") : new JsonObject();
            JsonObject artifact = new JsonObject();
            artifact.addProperty("path", mappedPath);
            downloads.add("artifact", artifact);
            library.add("downloads", downloads);
            library.remove("checksums");
        }
    }

    private static void validateInheritance(JsonObject profile, String gameVersion) throws IOException {
        String inheritsFrom = string(profile, "inheritsFrom");
        if (!gameVersion.equals(inheritsFrom)) {
            throw new IOException("OptiFine 版本配置继承的 Minecraft 版本不匹配: "
                    + inheritsFrom + " != " + gameVersion);
        }
    }

    private static void validateMainClass(JsonObject profile) throws IOException {
        if (string(profile, "mainClass").isBlank()) {
            throw new IOException("OptiFine 安装器生成的版本配置缺少 mainClass");
        }
    }

    private static void validatePatchLibrary(JsonObject profile, OptiFineVersion optiFineVersion)
            throws IOException {
        String expected = optiFineVersion.fullVersion();
        boolean found = false;
        for (JsonElement element : libraries(profile)) {
            if (!element.isJsonObject()) {
                continue;
            }
            String name = string(element.getAsJsonObject(), "name");
            if (!name.startsWith(PATCH_LIBRARY_PREFIX)) {
                continue;
            }
            String coordinate = name.substring(PATCH_LIBRARY_PREFIX.length());
            int classifier = coordinate.indexOf(':');
            if (classifier >= 0) {
                coordinate = coordinate.substring(0, classifier);
            }
            int extension = coordinate.indexOf('@');
            if (extension >= 0) {
                coordinate = coordinate.substring(0, extension);
            }
            if (!expected.equals(coordinate)) {
                throw new IOException("OptiFine 补丁库版本不匹配: "
                        + coordinate + " != " + expected);
            }
            found = true;
        }
        if (!found) {
            throw new IOException("OptiFine 安装器生成的版本配置不包含补丁库: " + expected);
        }
    }

    private static void ensurePatchLibraryFile(JsonObject profile, OptiFineVersion optiFineVersion,
            Path generatedLibraries) throws IOException {
        String expected = PATCH_LIBRARY_PREFIX + optiFineVersion.fullVersion();
        for (JsonElement element : libraries(profile)) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject library = element.getAsJsonObject();
            if (!expected.equals(string(library, "name"))) {
                continue;
            }
            String relativePath = localArtifactPath(library, expected);
            if (relativePath == null || relativePath.isBlank()) {
                throw new IOException("OptiFine 补丁库缺少本地路径: " + expected);
            }
            Path file = SafePaths.resolveUnder(
                    generatedLibraries, relativePath, "OptiFine patch library");
            if (!Files.isRegularFile(file)) {
                throw new IOException("OptiFine 安装器没有生成补丁库: " + file);
            }
            return;
        }
        throw new IOException("OptiFine 安装器生成的版本配置不包含补丁库: " + expected);
    }

    private static JsonArray libraries(JsonObject profile) {
        return profile.has("libraries") && profile.get("libraries").isJsonArray()
                ? profile.getAsJsonArray("libraries") : new JsonArray();
    }

    private static String localArtifactPath(JsonObject library, String name) {
        if (library.has("downloads") && library.get("downloads").isJsonObject()) {
            JsonObject downloads = library.getAsJsonObject("downloads");
            if (downloads.has("artifact") && downloads.get("artifact").isJsonObject()) {
                String path = string(downloads.getAsJsonObject("artifact"), "path");
                if (!path.isBlank()) {
                    return path;
                }
            }
        }
        return LibraryArtifact.relativePath(name);
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }
}
