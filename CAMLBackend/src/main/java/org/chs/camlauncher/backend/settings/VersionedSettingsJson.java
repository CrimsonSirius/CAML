package org.chs.camlauncher.backend.settings;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.util.HashSet;
import java.util.Set;

/**
 * 带版本字段的严格 JSON 文档通用读取工具。
 */
final class VersionedSettingsJson {
    private VersionedSettingsJson() {
    }

    static JsonReader createReader(String raw) {
        JsonReader reader = new JsonReader(new StringReader(raw));
        reader.setStrictness(Strictness.STRICT);
        return reader;
    }

    static String readPositiveVersion(String raw) throws IOException {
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
        return versionLexeme;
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

    private static InvalidDocumentException invalidDocument(String message) {
        return new InvalidDocumentException(message);
    }

    static final class InvalidDocumentException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        InvalidDocumentException(String message) {
            super(message);
        }

        InvalidDocumentException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
