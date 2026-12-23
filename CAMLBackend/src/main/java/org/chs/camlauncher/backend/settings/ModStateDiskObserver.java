package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.instance.content.ContentFileResolver;
import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.DiskState;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 只读观察实际 mods 目录中历史基础文件名对应的文件状态。
 */
final class ModStateDiskObserver {
    @FunctionalInterface
    interface AttributesReader {
        BasicFileAttributes readAttributes(Path path) throws IOException;
    }

    @FunctionalInterface
    interface DirectoryOpener {
        DirectoryStream<Path> openDirectory(Path directory) throws IOException;
    }

    private final AttributesReader attributesReader;
    private final DirectoryOpener directoryOpener;

    ModStateDiskObserver() {
        this(
                path -> Files.readAttributes(
                        path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS),
                path -> Files.newDirectoryStream(path)
        );
    }

    ModStateDiskObserver(AttributesReader attributesReader, DirectoryOpener directoryOpener) {
        this.attributesReader = Objects.requireNonNull(attributesReader, "attributesReader");
        this.directoryOpener = Objects.requireNonNull(directoryOpener, "directoryOpener");
    }

    Map<ModStateKey, DiskState> observe(Path modsDirectory, Set<String> baseFileNames) {
        Path directory = normalizeDirectory(modsDirectory);
        Objects.requireNonNull(baseFileNames, "baseFileNames");
        Map<String, ModStateKey> requestKeys = new LinkedHashMap<>();
        for (String baseFileName : baseFileNames) {
            Objects.requireNonNull(baseFileName, "baseFileName");
            ModStateKey key;
            try {
                key = ModStateKey.of(directory, baseFileName);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("非法基础文件名: " + baseFileName, e);
            }
            if (!key.baseFileName().equals(baseFileName)) {
                throw new IllegalArgumentException("基础文件名必须保持原样: " + baseFileName);
            }
            requestKeys.put(baseFileName, key);
        }
        if (requestKeys.isEmpty()) {
            return Map.of();
        }

        BasicFileAttributes directoryAttributes;
        try {
            directoryAttributes = attributesReader.readAttributes(directory);
        } catch (NoSuchFileException e) {
            return fill(requestKeys, DiskState.MISSING);
        } catch (IOException | SecurityException e) {
            return fill(requestKeys, DiskState.UNAVAILABLE);
        }
        if (directoryAttributes == null
                || directoryAttributes.isSymbolicLink()
                || !directoryAttributes.isDirectory()) {
            return fill(requestKeys, DiskState.UNAVAILABLE);
        }

        Map<String, List<String>> matches = new LinkedHashMap<>();
        for (String fileName : requestKeys.keySet()) {
            matches.put(fileName, new ArrayList<>(2));
        }
        Set<String> uncertainNames = new HashSet<>();
        try (DirectoryStream<Path> entries = directoryOpener.openDirectory(directory)) {
            if (entries == null) {
                throw new IOException("无法打开目录: " + directory);
            }
            for (Path entry : entries) {
                if (entry == null) {
                    throw new IOException("目录条目不可用: " + directory);
                }
                String entryName = losslessFileName(entry);
                if (entryName == null) {
                    Path rawName = entry.getFileName();
                    if (rawName == null || rawName.toString().isEmpty()) {
                        throw new IOException("无法识别目录条目");
                    }
                    String possibleBaseName =
                            ContentFileResolver.baseName(rawName.toString());
                    if (requestKeys.containsKey(possibleBaseName)) {
                        uncertainNames.add(possibleBaseName);
                    }
                    continue;
                }
                List<String> matched = matches.get(ContentFileResolver.baseName(entryName));
                if (matched != null) {
                    matched.add(entryName);
                }
            }
        } catch (IOException | DirectoryIteratorException | SecurityException e) {
            return fill(requestKeys, DiskState.UNAVAILABLE);
        }

        Map<ModStateKey, DiskState> result = new LinkedHashMap<>();
        for (Map.Entry<String, ModStateKey> request : requestKeys.entrySet()) {
            List<String> matchedNames = matches.get(request.getKey());
            DiskState state;
            if (matchedNames.size() > 1) {
                state = DiskState.CONFLICT;
            } else if (uncertainNames.contains(request.getKey())) {
                state = DiskState.UNAVAILABLE;
            } else if (matchedNames.isEmpty()) {
                state = DiskState.MISSING;
            } else {
                state = inspectSingleEntry(directory, matchedNames.get(0));
            }
            result.put(request.getValue(), state);
        }
        return Collections.unmodifiableMap(result);
    }

    private DiskState inspectSingleEntry(Path directory, String entryName) {
        Path entryPath = directory.resolve(entryName);
        if (!directory.equals(entryPath.getParent())) {
            return DiskState.UNAVAILABLE;
        }
        BasicFileAttributes attributes;
        try {
            attributes = attributesReader.readAttributes(entryPath);
        } catch (IOException | SecurityException e) {
            return DiskState.UNAVAILABLE;
        }
        if (attributes == null
                || attributes.isSymbolicLink()
                || !attributes.isRegularFile()) {
            return DiskState.UNAVAILABLE;
        }
        return ContentFileResolver.isDisabled(entryName)
                ? DiskState.DISABLED_FILE
                : DiskState.ENABLED_FILE;
    }

    private static String losslessFileName(Path entry) {
        Path fileName = entry.getFileName();
        if (fileName == null) {
            return null;
        }
        String text = fileName.toString();
        if (text.isEmpty()) {
            return null;
        }
        try {
            Path reparsed = Path.of(text);
            if (!reparsed.equals(fileName)
                    || !reparsed.toString().equals(text)) {
                return null;
            }
            return text;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private static Map<ModStateKey, DiskState> fill(
            Map<String, ModStateKey> requestKeys,
            DiskState state
    ) {
        Map<ModStateKey, DiskState> result = new LinkedHashMap<>();
        for (ModStateKey key : requestKeys.values()) {
            result.put(key, state);
        }
        return Collections.unmodifiableMap(result);
    }

    private static Path normalizeDirectory(Path directory) {
        Objects.requireNonNull(directory, "modsDirectory");
        if (!directory.isAbsolute()) {
            throw new IllegalArgumentException("modsDirectory 必须是绝对路径");
        }
        Path normalized = directory.normalize();
        String text = normalized.toString();
        Path reparsed;
        try {
            reparsed = Path.of(text);
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException("modsDirectory 不能无损编码", e);
        }
        if (!reparsed.isAbsolute()
                || !normalized.equals(reparsed)
                || !reparsed.normalize().toString().equals(text)) {
            throw new IllegalArgumentException("modsDirectory 不能无损编码");
        }
        return normalized;
    }
}
