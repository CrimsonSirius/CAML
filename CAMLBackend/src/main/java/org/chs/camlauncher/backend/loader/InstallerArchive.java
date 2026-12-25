package org.chs.camlauncher.backend.loader;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.model.Library;
import org.chs.camlauncher.backend.metadata.model.LibraryArtifact;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.zip.ZipFile;

/**
 * Forge/NeoForge installer JAR 的归档读取与内嵌库提取。
 */
final class InstallerArchive implements AutoCloseable {
    private static final Gson GSON = new Gson();

    private final Path path;
    private final MetadataService metadata;
    private final ZipFile zip;

    InstallerArchive(Path path, MetadataService metadata) throws IOException {
        this.path = Objects.requireNonNull(path, "path");
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        this.zip = new ZipFile(path.toFile());
    }

    static void validate(Path installer) throws IOException {
        try (ZipFile zip = new ZipFile(installer.toFile())) {
            if (zip.getEntry("version.json") == null
                    && zip.getEntry("install_profile.json") == null) {
                throw new IOException("installer 不是有效的 Forge/NeoForge 归档: " + installer);
            }
        }
    }

    boolean hasLegacyProfile() throws IOException {
        if (zip.getEntry("version.json") != null || zip.getEntry("install_profile.json") == null) {
            return false;
        }
        JsonObject profile = installProfile();
        return profile.has("install") && profile.get("install").isJsonObject()
                && profile.has("versionInfo") && profile.get("versionInfo").isJsonObject();
    }

    String legacyProfileJson(URI installerUri) throws IOException {
        Objects.requireNonNull(installerUri, "installerUri");
        JsonObject profile = installProfile();
        JsonObject install = requireObject(profile, "install");
        JsonObject versionInfo = requireObject(profile, "versionInfo");
        requireString(versionInfo, "id");
        String forgeLibrary = requireString(install, "path");
        String universalFile = simpleFileName(requireString(install, "filePath"));
        String relativePath = LibraryArtifact.relativePath(forgeLibrary);
        if (relativePath == null || relativePath.isBlank()) {
            throw new IOException("旧版安装器库坐标无效: " + forgeLibrary);
        }
        EmbeddedFile embedded = embeddedFile(universalFile);
        JsonObject target = findLibrary(versionInfo, forgeLibrary);
        if (target == null) {
            throw new IOException("旧版安装器缺少 Forge 库声明: " + forgeLibrary);
        }
        URI universalUri;
        try {
            universalUri = installerUri.resolve(universalFile);
        } catch (IllegalArgumentException e) {
            throw new IOException("旧版安装器库文件名无效: " + universalFile, e);
        }
        JsonObject downloads = new JsonObject();
        JsonObject artifact = new JsonObject();
        artifact.addProperty("path", relativePath);
        artifact.addProperty("url", universalUri.toString());
        artifact.addProperty("sha1", embedded.sha1());
        artifact.addProperty("size", embedded.size());
        downloads.add("artifact", artifact);
        target.add("downloads", downloads);
        return versionInfo.toString();
    }

    private static String readEntry(ZipFile zip, String name) throws IOException {
        var entry = zip.getEntry(name);
        if (entry == null) {
            return null;
        }
        try (InputStream input = zip.getInputStream(entry)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private JsonObject installProfile() throws IOException {
        String profileJson = readEntry(zip, "install_profile.json");
        if (profileJson == null) {
            throw new IOException("安装器缺少 install_profile.json: " + path);
        }
        try {
            return JsonParser.parseString(profileJson).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("无法解析安装器 install_profile.json: " + path, e);
        }
    }

    private static JsonObject requireObject(JsonObject parent, String field) throws IOException {
        if (!parent.has(field) || !parent.get(field).isJsonObject()) {
            throw new IOException("安装器 install_profile 缺少对象字段: " + field);
        }
        return parent.getAsJsonObject(field);
    }

    private static String requireString(JsonObject parent, String field) throws IOException {
        if (!parent.has(field) || !parent.get(field).isJsonPrimitive()
                || !parent.getAsJsonPrimitive(field).isString()) {
            throw new IOException("安装器 install_profile 缺少字符串字段: " + field);
        }
        String value = parent.get(field).getAsString();
        if (value.isBlank()) {
            throw new IOException("安装器 install_profile 字段为空: " + field);
        }
        return value;
    }

    private static String simpleFileName(String value) throws IOException {
        if (value.isBlank() || value.equals(".") || value.equals("..")
                || value.indexOf('/') >= 0 || value.indexOf('\\') >= 0) {
            throw new IOException("旧版安装器库文件名无效: " + value);
        }
        return value;
    }

    private static JsonObject findLibrary(JsonObject versionInfo, String libraryName) {
        if (!versionInfo.has("libraries") || !versionInfo.get("libraries").isJsonArray()) {
            return null;
        }
        JsonArray libraries = versionInfo.getAsJsonArray("libraries");
        for (JsonElement element : libraries) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject library = element.getAsJsonObject();
            if (library.has("name") && library.get("name").isJsonPrimitive()
                    && library.get("name").getAsJsonPrimitive().isString()
                    && libraryName.equals(library.get("name").getAsString())) {
                return library;
            }
        }
        return null;
    }

    private EmbeddedFile embeddedFile(String entryName) throws IOException {
        var entry = zip.getEntry(entryName);
        if (entry == null || entry.isDirectory()) {
            throw new IOException("旧版安装器缺少内嵌 universal jar: " + entryName);
        }
        MessageDigest digest = newSha1Digest();
        long size = 0;
        try (InputStream input = zip.getInputStream(entry)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
                size += read;
            }
        }
        return new EmbeddedFile(HexFormat.of().formatHex(digest.digest()), size);
    }

    private static MessageDigest newSha1Digest() {
        try {
            return MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 is not available", e);
        }
    }

    private record EmbeddedFile(String sha1, long size) {
    }

    String versionId() throws IOException {
        try {
            String versionJson = readEntry(zip, "version.json");
            if (versionJson != null) {
                return metadata.parseVersionInfo(versionJson).id();
            }

            String profileJson = readEntry(zip, "install_profile.json");
            if (profileJson != null) {
                JsonObject profile = JsonParser.parseString(profileJson).getAsJsonObject();
                if (profile.has("version") && !profile.get("version").isJsonNull()) {
                    return profile.get("version").getAsString();
                }
            }
        } catch (RuntimeException e) {
            throw new IOException("无法读取安装器版本 ID: " + path, e);
        }
        throw new IOException("安装器缺少 version.json 或 install_profile.version: " + path);
    }

    List<Library> libraries() throws IOException {
        List<Library> libraries = new ArrayList<>();
        try {
            String versionJson = readEntry(zip, "version.json");
            if (versionJson != null) {
                libraries.addAll(metadata.parseVersionInfo(versionJson).libraries());
            }

            String profileJson = readEntry(zip, "install_profile.json");
            if (profileJson != null) {
                JsonObject profile = JsonParser.parseString(profileJson).getAsJsonObject();
                if (profile.has("libraries") && profile.get("libraries").isJsonArray()) {
                    List<Library> profileLibraries = GSON.fromJson(
                            profile.get("libraries"),
                            new TypeToken<List<Library>>() {
                            }.getType()
                    );
                    if (profileLibraries != null) {
                        libraries.addAll(profileLibraries);
                    }
                }
            }
        } catch (RuntimeException e) {
            throw new IOException("无法读取安装器依赖库列表: " + path, e);
        }
        return libraries;
    }

    boolean extractBundledLibrary(
            String relativePath,
            Path destination,
            String sha1,
            Long size
    ) throws IOException {
        var entry = zip.getEntry("maven/" + relativePath);
        if (entry == null || entry.isDirectory()) {
            return false;
        }

        Path parent = destination.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, ".caml-bundled-library-", ".part");
        try {
            try (InputStream input = zip.getInputStream(entry)) {
                Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
            }
            if (size != null && size >= 0 && Files.size(temporary) != size) {
                throw new IOException("安装器内嵌库大小不匹配: " + relativePath);
            }
            if (sha1 != null && !sha1.isBlank()
                    && !HashVerifier.matches(temporary, sha1)) {
                throw new IOException("安装器内嵌库 SHA-1 不匹配: " + relativePath);
            }
            LoaderInstallFiles.moveFile(temporary, destination);
            return true;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @Override
    public void close() throws IOException {
        zip.close();
    }
}
