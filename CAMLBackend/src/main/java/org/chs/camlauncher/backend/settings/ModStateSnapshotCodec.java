package org.chs.camlauncher.backend.settings;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 新版 Mod 状态 JSON 的严格编解码器。
 */
final class ModStateSnapshotCodec {
    private static final int CURRENT_VERSION = 1;

    private ModStateSnapshotCodec() {
    }

    enum Status {
        ABSENT,
        VALID,
        INVALID,
        UNSUPPORTED_VERSION
    }

    record Decoded(
            Status status,
            Optional<ModStateSnapshot> snapshot,
            List<String> problems
    ) {
        Decoded {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(snapshot, "snapshot");
            Objects.requireNonNull(problems, "problems");

            List<String> copiedProblems = new ArrayList<>(problems.size());
            for (String problem : problems) {
                String value = Objects.requireNonNull(problem, "problem");
                if (value.isBlank()) {
                    throw new IllegalArgumentException("问题描述不能为空白");
                }
                copiedProblems.add(value);
            }
            problems = List.copyOf(copiedProblems);

            if (status == Status.VALID) {
                if (snapshot.isEmpty() || !problems.isEmpty()) {
                    throw new IllegalArgumentException(
                            "VALID 必须包含快照且不能包含问题");
                }
            } else if (status == Status.ABSENT) {
                if (snapshot.isPresent() || !problems.isEmpty()) {
                    throw new IllegalArgumentException(
                            "ABSENT 不能包含快照或问题");
                }
            } else if (snapshot.isPresent() || problems.isEmpty()) {
                throw new IllegalArgumentException(
                        "INVALID 和 UNSUPPORTED_VERSION 不得包含快照且必须包含问题描述");
            }
        }
    }

    static String encode(ModStateSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        List<Map.Entry<ModStateKey, ModEnabledState>> entries =
                new ArrayList<>(snapshot.states().entrySet());
        for (Map.Entry<ModStateKey, ModEnabledState> entry : entries) {
            directoryText(entry.getKey().modsDirectory());
        }
        entries.sort(Comparator
                .comparing((Map.Entry<ModStateKey, ModEnabledState> entry) ->
                        entry.getKey().modsDirectory().toString())
                .thenComparing(entry -> entry.getKey().baseFileName()));

        StringWriter output = new StringWriter();
        try (JsonWriter writer = new JsonWriter(output)) {
            writer.setStrictness(Strictness.STRICT);
            writer.beginObject();
            writer.name("version").value((long) CURRENT_VERSION);
            writer.name("entries").beginArray();
            for (Map.Entry<ModStateKey, ModEnabledState> entry : entries) {
                ModStateKey key = entry.getKey();
                writer.beginObject();
                writer.name("modsDirectory").value(directoryText(key.modsDirectory()));
                writer.name("baseFileName").value(key.baseFileName());
                writer.name("state").value(entry.getValue().name());
                writer.endObject();
            }
            writer.endArray();
            writer.endObject();
        } catch (IOException e) {
            throw new IllegalStateException("无法编码 Mod 状态快照", e);
        }
        return output.toString();
    }

    static Decoded decode(String raw) {
        if (raw == null) {
            return absent();
        }
        if (raw.isBlank()) {
            return invalid("文档为空或仅包含空白");
        }
        try {
            if (!isCurrentVersionDocument(raw)) {
                return unsupportedVersion("不支持的 Mod 状态版本");
            }
            return parseCurrentDocument(raw);
        } catch (IOException e) {
            return invalid("JSON 语法错误");
        } catch (InvalidDocumentException e) {
            return invalid(e.getMessage());
        }
    }

    private static boolean isCurrentVersionDocument(String raw) throws IOException {
        Set<String> seenRootFields = new HashSet<>();
        boolean duplicateRootField = false;
        boolean versionSeen = false;
        boolean versionValid = true;
        String versionLexeme = null;

        try (JsonReader reader = createReader(raw)) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                throw invalidDocument("根必须是 JSON 对象");
            }
            reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName();
                if (!seenRootFields.add(name)) {
                    duplicateRootField = true;
                    consumeStrictValue(reader);
                    continue;
                }
                if (!"version".equals(name)) {
                    consumeStrictValue(reader);
                    continue;
                }
                versionSeen = true;
                if (reader.peek() != JsonToken.NUMBER) {
                    versionValid = false;
                    consumeStrictValue(reader);
                    continue;
                }
                String lexeme = reader.nextString();
                if (!isIntegerLexeme(lexeme)) {
                    versionValid = false;
                } else {
                    versionLexeme = lexeme;
                }
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw invalidDocument("文档包含尾随内容");
            }
        }

        if (duplicateRootField) {
            throw invalidDocument("根对象包含重复字段");
        }
        if (!versionSeen) {
            throw invalidDocument("缺少 version 字段");
        }
        if (!versionValid || versionLexeme == null) {
            throw invalidDocument("version 必须是 JSON 整数");
        }
        if (versionLexeme.startsWith("-") || "0".equals(versionLexeme)) {
            throw invalidDocument("version 必须为正整数");
        }
        return Integer.toString(CURRENT_VERSION).equals(versionLexeme);
    }

    private static void consumeStrictValue(JsonReader reader) throws IOException {
        JsonToken firstToken = reader.peek();
        if (firstToken == JsonToken.BEGIN_OBJECT
                || firstToken == JsonToken.BEGIN_ARRAY) {
            int depth = 0;
            do {
                switch (reader.peek()) {
                    case BEGIN_OBJECT -> {
                        reader.beginObject();
                        depth++;
                    }
                    case BEGIN_ARRAY -> {
                        reader.beginArray();
                        depth++;
                    }
                    case END_OBJECT -> {
                        reader.endObject();
                        depth--;
                    }
                    case END_ARRAY -> {
                        reader.endArray();
                        depth--;
                    }
                    case NAME -> reader.nextName();
                    case STRING, NUMBER -> reader.nextString();
                    case BOOLEAN -> reader.nextBoolean();
                    case NULL -> reader.nextNull();
                    case END_DOCUMENT -> throw invalidDocument("未读完 JSON 值");
                }
            } while (depth > 0);
            return;
        }

        switch (firstToken) {
            case STRING, NUMBER -> reader.nextString();
            case BOOLEAN -> reader.nextBoolean();
            case NULL -> reader.nextNull();
            default -> throw invalidDocument("缺少 JSON 值");
        }
    }

    private static Decoded parseCurrentDocument(String raw) throws IOException {
        Map<ModStateKey, ModEnabledState> states = new LinkedHashMap<>();
        try (JsonReader reader = createReader(raw)) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                throw invalidDocument("根必须是 JSON 对象");
            }
            reader.beginObject();
            Set<String> seenRootFields = new HashSet<>();
            boolean versionSeen = false;
            boolean entriesSeen = false;
            while (reader.hasNext()) {
                String name = reader.nextName();
                if (!seenRootFields.add(name)) {
                    throw invalidDocument("根对象包含重复字段");
                }
                switch (name) {
                    case "version" -> {
                        if (reader.peek() != JsonToken.NUMBER) {
                            throw invalidDocument("version 必须是 JSON 整数");
                        }
                        String lexeme = reader.nextString();
                        if (!Integer.toString(CURRENT_VERSION).equals(lexeme)) {
                            throw invalidDocument("version 必须为 1");
                        }
                        versionSeen = true;
                    }
                    case "entries" -> {
                        readEntries(reader, states);
                        entriesSeen = true;
                    }
                    default -> throw invalidDocument("根对象包含未知字段");
                }
            }
            reader.endObject();
            if (!versionSeen || !entriesSeen) {
                throw invalidDocument("缺少必需的根字段");
            }
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw invalidDocument("文档包含尾随内容");
            }
        }
        return valid(ModStateSnapshot.of(states));
    }

    private static void readEntries(
            JsonReader reader,
            Map<ModStateKey, ModEnabledState> states
    ) throws IOException {
        if (reader.peek() != JsonToken.BEGIN_ARRAY) {
            throw invalidDocument("entries 必须是 JSON 数组");
        }
        reader.beginArray();
        int index = 1;
        while (reader.hasNext()) {
            readEntry(reader, index, states);
            index++;
        }
        reader.endArray();
    }

    private static void readEntry(
            JsonReader reader,
            int index,
            Map<ModStateKey, ModEnabledState> states
    ) throws IOException {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            throw invalidDocument("条目 " + index + " 必须是 JSON 对象");
        }
        reader.beginObject();
        Set<String> seenFields = new HashSet<>();
        String rawDirectory = null;
        String rawBaseFileName = null;
        String rawState = null;
        while (reader.hasNext()) {
            String name = reader.nextName();
            if (!seenFields.add(name)) {
                throw invalidDocument("条目 " + index + " 包含重复字段");
            }
            switch (name) {
                case "modsDirectory" ->
                        rawDirectory = readStringField(reader, index, "modsDirectory");
                case "baseFileName" ->
                        rawBaseFileName = readStringField(reader, index, "baseFileName");
                case "state" ->
                        rawState = readStringField(reader, index, "state");
                default -> throw invalidDocument("条目 " + index + " 包含未知字段");
            }
        }
        reader.endObject();
        if (rawDirectory == null || rawBaseFileName == null || rawState == null) {
            throw invalidDocument("条目 " + index + " 缺少必需字段");
        }

        Path directory = parseModsDirectory(rawDirectory, index);
        ModStateKey key = parseKey(directory, rawBaseFileName, index);
        ModEnabledState state = parseState(rawState, index);
        if (states.containsKey(key)) {
            throw invalidDocument("条目 " + index + " 包含重复状态键");
        }
        states.put(key, state);
    }

    private static String readStringField(
            JsonReader reader,
            int index,
            String field
    ) throws IOException {
        if (reader.peek() != JsonToken.STRING) {
            throw invalidDocument(
                    "条目 " + index + " 的 " + field + " 必须是字符串");
        }
        return reader.nextString();
    }

    private static Path parseModsDirectory(String rawDirectory, int index) {
        if (rawDirectory == null || rawDirectory.isBlank()) {
            throw invalidDocument("条目 " + index + " 的 modsDirectory 不能为空");
        }
        if (rawDirectory.indexOf('\0') >= 0) {
            throw invalidDocument("条目 " + index + " 的 modsDirectory 不能包含 NUL");
        }
        Path path;
        try {
            path = Path.of(rawDirectory);
        } catch (InvalidPathException e) {
            throw new InvalidDocumentException(
                    "条目 " + index + " 的 modsDirectory 非法", e);
        }
        if (!path.isAbsolute()) {
            throw invalidDocument(
                    "条目 " + index + " 的 modsDirectory 必须是绝对路径");
        }
        Path normalized = path.toAbsolutePath().normalize();
        if (!normalized.toString().equals(rawDirectory)) {
            throw invalidDocument(
                    "条目 " + index + " 的 modsDirectory 未规范化");
        }
        return normalized;
    }

    private static ModStateKey parseKey(
            Path directory,
            String rawBaseFileName,
            int index
    ) {
        if (rawBaseFileName == null || rawBaseFileName.isBlank()) {
            throw invalidDocument("条目 " + index + " 的 baseFileName 不能为空");
        }
        ModStateKey key;
        try {
            key = ModStateKey.of(directory, rawBaseFileName);
        } catch (IllegalArgumentException e) {
            throw new InvalidDocumentException(
                    "条目 " + index + " 的 baseFileName 非法", e);
        }
        if (!key.baseFileName().equals(rawBaseFileName)) {
            throw invalidDocument(
                    "条目 " + index + " 的 baseFileName 不是规范化基础文件名");
        }
        return key;
    }

    private static ModEnabledState parseState(String rawState, int index) {
        return switch (rawState) {
            case "ENABLED" -> ModEnabledState.ENABLED;
            case "DISABLED" -> ModEnabledState.DISABLED;
            default -> throw invalidDocument(
                    "条目 " + index + " 的 state 必须为 ENABLED 或 DISABLED");
        };
    }

    private static JsonReader createReader(String raw) {
        JsonReader reader = new JsonReader(new StringReader(raw));
        reader.setStrictness(Strictness.STRICT);
        return reader;
    }

    private static String directoryText(Path original) {
        String text = original.toString();
        Path parsed = Path.of(text);

        if (!parsed.isAbsolute()
                || !original.equals(parsed)
                || !parsed.normalize().toString().equals(text)) {
            throw new IllegalArgumentException("Mod 目录不能无损编码");
        }

        return text;
    }

    private static boolean isIntegerLexeme(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        int start = value.charAt(0) == '-' ? 1 : 0;
        if (start == value.length()) {
            return false;
        }
        if (value.length() - start > 1 && value.charAt(start) == '0') {
            return false;
        }
        for (int index = start; index < value.length(); index++) {
            char character = value.charAt(index);
            if (character < '0' || character > '9') {
                return false;
            }
        }
        return true;
    }

    private static Decoded valid(ModStateSnapshot snapshot) {
        return new Decoded(Status.VALID, Optional.of(snapshot), List.of());
    }

    private static Decoded absent() {
        return new Decoded(Status.ABSENT, Optional.empty(), List.of());
    }

    private static Decoded invalid(String problem) {
        return new Decoded(Status.INVALID, Optional.empty(), List.of(problem));
    }

    private static Decoded unsupportedVersion(String problem) {
        return new Decoded(
                Status.UNSUPPORTED_VERSION, Optional.empty(), List.of(problem));
    }

    private static InvalidDocumentException invalidDocument(String message) {
        return new InvalidDocumentException(message);
    }

    private static final class InvalidDocumentException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        InvalidDocumentException(String message) {
            super(message);
        }

        InvalidDocumentException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
