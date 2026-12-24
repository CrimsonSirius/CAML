package org.chs.camlauncher.backend.settings;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;

import java.io.IOException;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 历史迁移处理凭据 JSON 的严格编解码器。
 */
final class ModStateMigrationHistoryCodec {
    private static final int CURRENT_VERSION = 1;

    private ModStateMigrationHistoryCodec() {
    }

    enum Status {
        ABSENT,
        VALID,
        INVALID,
        UNSUPPORTED_VERSION
    }

    record Decoded(
            Status status,
            Optional<ModStateMigrationHistory> history,
            List<String> problems
    ) {
        Decoded {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(history, "history");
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
                if (history.isEmpty() || !problems.isEmpty()) {
                    throw new IllegalArgumentException(
                            "VALID 必须包含历史记录且不能包含问题");
                }
            } else if (status == Status.ABSENT) {
                if (history.isPresent() || !problems.isEmpty()) {
                    throw new IllegalArgumentException(
                            "ABSENT 不能包含历史记录或问题");
                }
            } else if (history.isPresent() || problems.isEmpty()) {
                throw new IllegalArgumentException(
                        "INVALID 和 UNSUPPORTED_VERSION 不得包含历史记录且必须包含问题描述");
            }
        }
    }

    static String encode(ModStateMigrationHistory history) {
        Objects.requireNonNull(history, "history");
        List<LegacyModEntryKey> entries = new ArrayList<>(history.processed());
        entries.sort(Comparator
                .comparing(LegacyModEntryKey::legacyInstanceKey)
                .thenComparing(LegacyModEntryKey::legacyFileName));

        StringWriter output = new StringWriter();
        try (JsonWriter writer = new JsonWriter(output)) {
            writer.setStrictness(Strictness.STRICT);
            writer.beginObject();
            writer.name("version").value((long) CURRENT_VERSION);
            writer.name("processed").beginArray();
            for (LegacyModEntryKey entry : entries) {
                writer.beginObject();
                writer.name("legacyInstanceKey").value(entry.legacyInstanceKey());
                writer.name("legacyFileName").value(entry.legacyFileName());
                writer.endObject();
            }
            writer.endArray();
            writer.endObject();
        } catch (IOException e) {
            throw new IllegalStateException("无法编码 Mod 迁移历史", e);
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
            String version = VersionedSettingsJson.readPositiveVersion(raw);
            if (!Integer.toString(CURRENT_VERSION).equals(version)) {
                return unsupportedVersion("不支持的 Mod 迁移历史版本");
            }
            return parseCurrentDocument(raw);
        } catch (IOException e) {
            return invalid("JSON 语法错误");
        } catch (VersionedSettingsJson.InvalidDocumentException e) {
            return invalid(e.getMessage());
        }
    }

    private static Decoded parseCurrentDocument(String raw) throws IOException {
        Set<LegacyModEntryKey> processed = new LinkedHashSet<>();
        try (JsonReader reader = VersionedSettingsJson.createReader(raw)) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                throw invalidDocument("根必须是 JSON 对象");
            }
            reader.beginObject();
            Set<String> seenRootFields = new HashSet<>();
            boolean versionSeen = false;
            boolean processedSeen = false;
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
                    case "processed" -> {
                        readProcessed(reader, processed);
                        processedSeen = true;
                    }
                    default -> throw invalidDocument("根对象包含未知字段");
                }
            }
            reader.endObject();
            if (!versionSeen || !processedSeen) {
                throw invalidDocument("缺少必需的根字段");
            }
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw invalidDocument("文档包含尾随内容");
            }
        }
        return valid(ModStateMigrationHistory.of(processed));
    }

    private static void readProcessed(
            JsonReader reader,
            Set<LegacyModEntryKey> processed
    ) throws IOException {
        if (reader.peek() != JsonToken.BEGIN_ARRAY) {
            throw invalidDocument("processed 必须是 JSON 数组");
        }
        reader.beginArray();
        int index = 1;
        while (reader.hasNext()) {
            readEntry(reader, index, processed);
            index++;
        }
        reader.endArray();
    }

    private static void readEntry(
            JsonReader reader,
            int index,
            Set<LegacyModEntryKey> processed
    ) throws IOException {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            throw invalidDocument("条目 " + index + " 必须是 JSON 对象");
        }
        reader.beginObject();
        Set<String> seenFields = new HashSet<>();
        String rawLegacyInstanceKey = null;
        String rawLegacyFileName = null;
        while (reader.hasNext()) {
            String name = reader.nextName();
            if (!seenFields.add(name)) {
                throw invalidDocument("条目 " + index + " 包含重复字段");
            }
            switch (name) {
                case "legacyInstanceKey" -> rawLegacyInstanceKey =
                        readStringField(reader, index, "legacyInstanceKey");
                case "legacyFileName" -> rawLegacyFileName =
                        readStringField(reader, index, "legacyFileName");
                default -> throw invalidDocument("条目 " + index + " 包含未知字段");
            }
        }
        reader.endObject();
        if (rawLegacyInstanceKey == null || rawLegacyFileName == null) {
            throw invalidDocument("条目 " + index + " 缺少必需字段");
        }

        LegacyModEntryKey key;
        try {
            key = new LegacyModEntryKey(rawLegacyInstanceKey, rawLegacyFileName);
        } catch (IllegalArgumentException e) {
            throw new VersionedSettingsJson.InvalidDocumentException(
                    "条目 " + index + " 的历史身份非法", e);
        }
        if (!processed.add(key)) {
            throw invalidDocument("条目 " + index + " 包含重复历史记录");
        }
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

    private static Decoded valid(ModStateMigrationHistory history) {
        return new Decoded(Status.VALID, Optional.of(history), List.of());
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

    private static VersionedSettingsJson.InvalidDocumentException invalidDocument(
            String message
    ) {
        return new VersionedSettingsJson.InvalidDocumentException(message);
    }
}
