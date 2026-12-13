package org.chs.camlauncher.backend.settings;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;

/**
 * settings.properties 中复杂值的编解码与校验。
 */
final class SettingsCodec {
    private static final Logger LOGGER = LogManager.getLogger(SettingsCodec.class);
    private static final Gson GSON = new Gson();
    private static final Type DISABLED_MODS_TYPE =
            new TypeToken<Map<String, List<String>>>() {
            }.getType();
    private static final Type INSTANCE_ACCOUNTS_TYPE =
            new TypeToken<Map<String, String>>() {
            }.getType();

    private SettingsCodec() {
    }

    static void updateModState(Properties properties, Path gameDirectory,
                               String instanceId, String oldFileName,
                               String newFileName, boolean disabled) {
        Map<String, List<String>> states = parseDisabledMods(
                properties.getProperty(SettingsSchema.DISABLED_MODS_KEY));
        String key = instanceKey(gameDirectory, instanceId);
        LinkedHashSet<String> files = new LinkedHashSet<>(
                states.getOrDefault(key, List.of()));
        if (oldFileName != null) {
            files.remove(oldFileName);
        }
        if (disabled) {
            files.add(newFileName);
        } else {
            files.remove(newFileName);
        }
        if (files.isEmpty()) {
            states.remove(key);
        } else {
            states.put(key, List.copyOf(files));
        }
        if (states.isEmpty()) {
            properties.remove(SettingsSchema.DISABLED_MODS_KEY);
        } else {
            properties.setProperty(SettingsSchema.DISABLED_MODS_KEY, GSON.toJson(states));
        }
    }

    static SettingsService.InstanceAccountBinding decodeBinding(String key, String accountId) {
        if (key == null || key.isBlank() || accountId == null || accountId.isBlank()) {
            return null;
        }
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(key), StandardCharsets.UTF_8);
            int separator = decoded.lastIndexOf('\n');
            if (separator <= 0 || separator == decoded.length() - 1) {
                return null;
            }
            Path directory;
            try {
                directory = Path.of(decoded.substring(0, separator)).toAbsolutePath().normalize();
            } catch (InvalidPathException e) {
                return null;
            }
            return new SettingsService.InstanceAccountBinding(
                    directory, decoded.substring(separator + 1), accountId);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static Map<String, String> parseInstanceAccounts(String raw) {
        if (raw == null || raw.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, String> parsed = GSON.fromJson(raw, INSTANCE_ACCOUNTS_TYPE);
            return parsed == null ? new LinkedHashMap<>() : new LinkedHashMap<>(parsed);
        } catch (RuntimeException ignored) {
            return new LinkedHashMap<>();
        }
    }

    static String instanceAccountsJson(Map<String, String> states) {
        return GSON.toJson(states);
    }

    static Map<String, List<String>> parseDisabledMods(String raw) {
        if (raw == null || raw.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, List<String>> parsed = GSON.fromJson(raw, DISABLED_MODS_TYPE);
            return parsed == null ? new LinkedHashMap<>() : new LinkedHashMap<>(parsed);
        } catch (RuntimeException ignored) {
            return new LinkedHashMap<>();
        }
    }

    static String instanceKey(Path gameDirectory, String instanceId) {
        Objects.requireNonNull(gameDirectory, "gameDirectory");
        Objects.requireNonNull(instanceId, "instanceId");
        String value = gameDirectory.toAbsolutePath().normalize() + "\n" + instanceId;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                value.getBytes(StandardCharsets.UTF_8));
    }

    static List<GameLocation> readGameLocations(Properties properties) {
        String raw = properties.getProperty(SettingsSchema.GAME_LOCATIONS_KEY);
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            JsonElement parsed = JsonParser.parseString(raw);
            if (!parsed.isJsonArray()) {
                return List.of();
            }
            List<GameLocation> result = new ArrayList<>();
            for (JsonElement element : parsed.getAsJsonArray()) {
                if (!element.isJsonObject()) {
                    continue;
                }
                JsonObject entry = element.getAsJsonObject();
                String path = jsonString(entry, "path");
                if (path == null || path.isBlank()) {
                    continue;
                }
                String displayName = jsonString(entry, "displayName");
                if (displayName == null || displayName.isBlank()) {
                    displayName = jsonString(entry, "name");
                }
                try {
                    result.add(new GameLocation(
                            displayName, Path.of(path).toAbsolutePath().normalize()));
                } catch (InvalidPathException ignored) {
                    // 跳过损坏的历史路径，保留其它游戏位置。
                }
            }
            return List.copyOf(result);
        } catch (RuntimeException e) {
            LOGGER.warn("无法解析游戏位置列表，将使用当前目录和默认目录", e);
            return List.of();
        }
    }

    static void writeGameLocations(Properties properties, List<GameLocation> locations) {
        if (locations == null || locations.isEmpty()) {
            properties.remove(SettingsSchema.GAME_LOCATIONS_KEY);
            return;
        }
        JsonArray stored = new JsonArray();
        for (GameLocation location : locations) {
            JsonObject entry = new JsonObject();
            entry.addProperty("displayName", location.displayName());
            entry.addProperty("path", location.path().toString());
            stored.add(entry);
        }
        properties.setProperty(SettingsSchema.GAME_LOCATIONS_KEY, GSON.toJson(stored));
    }

    static boolean sameLocations(List<GameLocation> left, List<GameLocation> right) {
        if (left.size() != right.size()) {
            return false;
        }
        for (int index = 0; index < left.size(); index++) {
            GameLocation first = left.get(index);
            GameLocation second = right.get(index);
            if (!first.path().equals(second.path())
                    || !first.displayName().equals(second.displayName())) {
                return false;
            }
        }
        return true;
    }

    static String jsonString(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    static Optional<Path> parsePath(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(Path.of(raw.trim()).toAbsolutePath().normalize());
        } catch (InvalidPathException ignored) {
            return Optional.empty();
        }
    }

    static int parseArchiveEntries(String raw) {
        if (raw == null) {
            return SettingsSchema.DEFAULT_ARCHIVE_MAX_ENTRIES;
        }
        try {
            int value = Integer.parseInt(raw.trim());
            return value >= SettingsSchema.MIN_ARCHIVE_MAX_ENTRIES
                    && value <= SettingsSchema.MAX_ARCHIVE_MAX_ENTRIES
                    ? value : SettingsSchema.DEFAULT_ARCHIVE_MAX_ENTRIES;
        } catch (NumberFormatException ignored) {
            return SettingsSchema.DEFAULT_ARCHIVE_MAX_ENTRIES;
        }
    }

    static long parseArchiveSize(String raw, long defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        try {
            long value = Long.parseLong(raw.trim());
            return value >= SettingsSchema.MIN_ARCHIVE_SIZE_MIB
                    && value <= SettingsSchema.MAX_ARCHIVE_SIZE_MIB
                    ? value : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }
}
