package org.chs.camlauncher.backend.settings;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;

/**
 * 当前游戏目录与历史游戏位置。
 */
final class GameLocationSettingsRepository {
    private final SettingsStore store;

    GameLocationSettingsRepository(SettingsStore store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    Optional<Path> gameDirectory() throws IOException {
        String raw = store.load().getProperty(SettingsSchema.GAME_DIRECTORY_KEY);
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(Path.of(raw).toAbsolutePath().normalize());
        } catch (InvalidPathException ignored) {
            return Optional.empty();
        }
    }

    void setGameDirectory(Path directory) throws IOException {
        Objects.requireNonNull(directory, "directory");
        Path normalized = directory.toAbsolutePath().normalize();
        store.update(properties -> {
            properties.setProperty(SettingsSchema.GAME_DIRECTORY_KEY, normalized.toString());
            List<GameLocation> locations = new ArrayList<>(
                    SettingsCodec.readGameLocations(properties));
            if (locations.stream().noneMatch(location -> location.path().equals(normalized))) {
                locations.add(new GameLocation(null, normalized));
            }
            SettingsCodec.writeGameLocations(properties, locations);
        });
    }

    GameLocation addGameLocation(Path directory, String displayName) throws IOException {
        Objects.requireNonNull(directory, "directory");
        Path normalized = directory.toAbsolutePath().normalize();
        GameLocation added = new GameLocation(displayName, normalized);
        store.update(properties -> {
            properties.setProperty(SettingsSchema.GAME_DIRECTORY_KEY, normalized.toString());
            List<GameLocation> locations = new ArrayList<>(
                    SettingsCodec.readGameLocations(properties));
            for (int index = 0; index < locations.size(); index++) {
                if (locations.get(index).path().equals(normalized)) {
                    locations.set(index, added);
                    SettingsCodec.writeGameLocations(properties, locations);
                    return;
                }
            }
            locations.add(added);
            SettingsCodec.writeGameLocations(properties, locations);
        });
        return added;
    }

    List<GameLocation> gameLocations(Path defaultDirectory, String defaultDisplayName)
            throws IOException {
        Objects.requireNonNull(defaultDirectory, "defaultDirectory");
        Path defaultPath = defaultDirectory.toAbsolutePath().normalize();
        String localizedDefaultName = defaultDisplayName == null || defaultDisplayName.isBlank()
                ? GameLocation.defaultName(defaultPath)
                : defaultDisplayName;
        Properties properties = store.load();
        List<GameLocation> stored = SettingsCodec.readGameLocations(properties);
        Map<Path, GameLocation> storedByPath = new LinkedHashMap<>();
        for (GameLocation location : stored) {
            storedByPath.putIfAbsent(location.path(), location);
        }

        Map<Path, GameLocation> merged = new LinkedHashMap<>();
        String defaultFolderName = GameLocation.defaultName(defaultPath);
        GameLocation storedDefault = storedByPath.get(defaultPath);
        boolean hasCustomDefaultName = storedDefault != null
                && !storedDefault.displayName().equals(defaultFolderName);
        GameLocation defaultLocation = hasCustomDefaultName
                ? new GameLocation(storedDefault.displayName(), defaultPath)
                : new GameLocation(localizedDefaultName, defaultPath);
        merged.put(defaultPath, defaultLocation);
        SettingsCodec.parsePath(properties.getProperty(SettingsSchema.GAME_DIRECTORY_KEY))
                .ifPresent(current -> {
                    GameLocation currentLocation = storedByPath.get(current);
                    merged.putIfAbsent(current, currentLocation == null
                            ? new GameLocation(null, current)
                            : currentLocation);
                });
        for (GameLocation location : stored) {
            merged.putIfAbsent(location.path(), location);
        }

        List<GameLocation> result = List.copyOf(merged.values());
        List<GameLocation> persisted = new ArrayList<>(result.size());
        for (GameLocation location : result) {
            if (!hasCustomDefaultName && location.path().equals(defaultPath)) {
                persisted.add(new GameLocation(null, defaultPath));
            } else {
                persisted.add(location);
            }
        }
        if (!SettingsCodec.sameLocations(persisted, stored)) {
            store.update(current -> SettingsCodec.writeGameLocations(current, persisted));
        }
        return result;
    }

    List<Path> knownGameDirectories(Path defaultDirectory) throws IOException {
        Objects.requireNonNull(defaultDirectory, "defaultDirectory");
        Properties properties = store.load();
        Set<Path> directories = new LinkedHashSet<>();
        directories.add(defaultDirectory.toAbsolutePath().normalize());
        SettingsCodec.parsePath(properties.getProperty(SettingsSchema.GAME_DIRECTORY_KEY))
                .ifPresent(directories::add);
        for (GameLocation location : SettingsCodec.readGameLocations(properties)) {
            directories.add(location.path());
        }
        return List.copyOf(directories);
    }

    void setGameLocationDisplayName(Path directory, String displayName) throws IOException {
        Objects.requireNonNull(directory, "directory");
        Path normalized = directory.toAbsolutePath().normalize();
        store.update(properties -> {
            List<GameLocation> locations = new ArrayList<>(
                    SettingsCodec.readGameLocations(properties));
            for (int index = 0; index < locations.size(); index++) {
                if (locations.get(index).path().equals(normalized)) {
                    locations.set(index, new GameLocation(displayName, normalized));
                    SettingsCodec.writeGameLocations(properties, locations);
                    return;
                }
            }
            locations.add(new GameLocation(displayName, normalized));
            SettingsCodec.writeGameLocations(properties, locations);
        });
    }
}
