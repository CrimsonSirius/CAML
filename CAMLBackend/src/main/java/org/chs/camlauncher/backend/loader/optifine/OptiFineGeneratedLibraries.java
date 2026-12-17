package org.chs.camlauncher.backend.loader.optifine;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.chs.camlauncher.backend.instance.install.SharedLibraryTransaction;
import org.chs.camlauncher.backend.io.SafePaths;
import org.chs.camlauncher.backend.metadata.model.LibraryArtifact;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * 统一处理 OptiFine 官方安装器生成的本地补丁库。
 *
 * <p>安装器写入 staging 的库默认位于 {@code optifine/}；不同安装模式会把它们
 * 迁移到独立的共享库目录，并在 Profile 中更新为显式 artifact path。</p>
 */
final class OptiFineGeneratedLibraries {
    private static final String SOURCE_DIRECTORY = "optifine";
    private static final String SOURCE_PREFIX = SOURCE_DIRECTORY + "/";

    enum Layout {
        STANDALONE("optifine-standalone"),
        LEGACY_FORGE("optifine-forge");

        private final String directory;

        Layout(String directory) {
            this.directory = directory;
        }

        String directory() {
            return directory;
        }

        String mapPath(String relativePath) {
            if (relativePath.startsWith(SOURCE_PREFIX)) {
                return directory + "/" + relativePath.substring(SOURCE_PREFIX.length());
            }
            if (relativePath.startsWith(directory + "/")) {
                return relativePath;
            }
            return relativePath;
        }
    }

    @FunctionalInterface
    interface DirectoryAction {
        void accept(Path directory) throws IOException;
    }

    private OptiFineGeneratedLibraries() {
    }

    static void prepareAndMerge(JsonObject profile, Path generatedLibraries, Layout layout,
            SharedLibraryTransaction transaction, DirectoryAction relocatedAction)
            throws IOException {
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(generatedLibraries, "generatedLibraries");
        Objects.requireNonNull(layout, "layout");
        Objects.requireNonNull(transaction, "transaction");
        Path relocated = relocateSourceDirectory(generatedLibraries, layout);
        if (relocated != null && relocatedAction != null) {
            relocatedAction.accept(relocated);
        }
        bindLocalLibraries(profile, generatedLibraries, layout);
        transaction.merge(generatedLibraries);
    }

    private static Path relocateSourceDirectory(Path generatedLibraries, Layout layout)
            throws IOException {
        Path source = generatedLibraries.resolve(SOURCE_DIRECTORY);
        if (!Files.isDirectory(source)) {
            return null;
        }
        Path target = generatedLibraries.resolve(layout.directory());
        if (Files.exists(target)) {
            throw new IOException("OptiFine 临时库目标目录已存在: " + target);
        }
        Files.move(source, target);
        return target;
    }

    private static void bindLocalLibraries(JsonObject profile, Path generatedLibraries,
            Layout layout) throws IOException {
        if (!profile.has("libraries") || !profile.get("libraries").isJsonArray()) {
            return;
        }
        for (JsonElement element : profile.getAsJsonArray("libraries")) {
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
            String mappedPath = layout.mapPath(relativePath);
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

    static String localArtifactPath(JsonObject library, String name) {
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
