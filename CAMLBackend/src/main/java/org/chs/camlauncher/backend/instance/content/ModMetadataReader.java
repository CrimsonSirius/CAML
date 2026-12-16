package org.chs.camlauncher.backend.instance.content;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 统一读取本地 Mod jar 的版本与图标元数据。
 */
public final class ModMetadataReader {
    private static final Logger LOGGER = LogManager.getLogger(ModMetadataReader.class);
    private static final Pattern TOML_VERSION = Pattern.compile(
            "(?m)^\\s*version\\s*=\\s*[\"']([^\"']+)[\"']");
    private static final Pattern TOML_LOGO = Pattern.compile(
            "(?m)^\\s*logoFile\\s*=\\s*[\"']([^\"']+)[\"']");

    private ModMetadataReader() {
    }

    public record Metadata(String version, String iconPath) {
        public Metadata {
            version = version == null ? "" : version;
        }

        static final Metadata EMPTY = new Metadata("", null);
    }

    public static Metadata read(Path jar) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return read(zip);
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("读取 Mod 元数据失败: {}", jar, e);
            return Metadata.EMPTY;
        }
    }

    static Metadata read(ZipFile zip) {
        String version = null;
        String iconPath = null;

        JsonObject fabric = jsonObject(zip, "fabric.mod.json");
        if (fabric != null) {
            version = primitive(fabric.get("version"));
            iconPath = iconValue(fabric.get("icon"));
        }

        if (version == null || iconPath == null) {
            JsonObject quiltRoot = jsonObject(zip, "quilt.mod.json");
            JsonObject quiltLoader = object(quiltRoot, "quilt_loader");
            JsonObject quiltMetadata = object(quiltLoader, "metadata");
            if (quiltMetadata != null) {
                if (version == null) {
                    version = primitive(quiltMetadata.get("version"));
                }
                if (iconPath == null) {
                    iconPath = iconValue(quiltMetadata.get("icon"));
                }
            }
        }

        if (version == null || iconPath == null) {
            String toml = readText(zip, "META-INF/mods.toml");
            if (toml != null) {
                if (version == null) {
                    version = firstMatch(TOML_VERSION, toml);
                }
                if (iconPath == null) {
                    iconPath = normalizeIconPath(firstMatch(TOML_LOGO, toml));
                }
            }
        }

        if (version == null || iconPath == null) {
            String toml = readText(zip, "META-INF/neoforge.mods.toml");
            if (toml != null) {
                if (version == null) {
                    version = firstMatch(TOML_VERSION, toml);
                }
                if (iconPath == null) {
                    iconPath = normalizeIconPath(firstMatch(TOML_LOGO, toml));
                }
            }
        }

        if (version == null || iconPath == null) {
            JsonElement root = json(zip, "mcmod.info");
            if (root != null && root.isJsonArray() && !root.getAsJsonArray().isEmpty()) {
                JsonElement first = root.getAsJsonArray().get(0);
                if (first.isJsonObject()) {
                    JsonObject object = first.getAsJsonObject();
                    if (version == null) {
                        version = primitive(object.get("version"));
                    }
                    if (iconPath == null) {
                        JsonElement logo = object.get("logoFile");
                        if (logo != null && logo.isJsonPrimitive()) {
                            iconPath = normalizeIconPath(logo.getAsString());
                        }
                    }
                }
            }
        }

        if (version == null) {
            version = manifestVersion(zip);
        }
        return new Metadata(version == null ? "" : version.trim(), iconPath);
    }

    private static JsonObject jsonObject(ZipFile zip, String path) {
        JsonElement root = json(zip, path);
        return root != null && root.isJsonObject() ? root.getAsJsonObject() : null;
    }

    private static JsonElement json(ZipFile zip, String path) {
        String text = readText(zip, path);
        if (text == null) {
            return null;
        }
        try {
            return JsonParser.parseString(text);
        } catch (RuntimeException e) {
            LOGGER.debug("解析 Mod 元数据失败: {}", path, e);
            return null;
        }
    }

    private static String readText(ZipFile zip, String path) {
        ZipEntry entry = zip.getEntry(path);
        if (entry == null) {
            return null;
        }
        try (InputStream input = zip.getInputStream(entry)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("读取 Mod 元数据失败: {}", path, e);
            return null;
        }
    }

    private static String manifestVersion(ZipFile zip) {
        ZipEntry entry = zip.getEntry("META-INF/MANIFEST.MF");
        if (entry == null) {
            return null;
        }
        try (InputStream input = zip.getInputStream(entry)) {
            return new Manifest(input).getMainAttributes().getValue("Implementation-Version");
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("解析 Mod manifest 版本失败", e);
            return null;
        }
    }

    private static String firstMatch(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String primitive(JsonElement value) {
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    private static String iconValue(JsonElement icon) {
        if (icon == null) {
            return null;
        }
        if (icon.isJsonPrimitive()) {
            return normalizeIconPath(icon.getAsString());
        }
        if (!icon.isJsonObject()) {
            return null;
        }
        return icon.getAsJsonObject().entrySet().stream()
                .filter(entry -> entry.getValue().isJsonPrimitive())
                .sorted(Comparator.comparingInt(entry -> sizeKey(entry.getKey())))
                .reduce((first, second) -> second)
                .map(Map.Entry::getValue)
                .map(JsonElement::getAsString)
                .map(ModMetadataReader::normalizeIconPath)
                .orElse(null);
    }

    private static int sizeKey(String key) {
        try {
            return Integer.parseInt(key);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static JsonObject object(JsonObject parent, String key) {
        if (parent == null) {
            return null;
        }
        JsonElement value = parent.get(key);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : null;
    }

    private static String normalizeIconPath(String path) {
        if (path == null || path.isBlank()) {
            return null;
        }
        String normalized = path.trim().replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        return normalized.isBlank() ? null : normalized;
    }
}
