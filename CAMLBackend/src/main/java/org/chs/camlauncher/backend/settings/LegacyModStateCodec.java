package org.chs.camlauncher.backend.settings;

import com.google.gson.Gson;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 旧 disabledMods 属性的宽容读取、严格校验与正常数据编码。
 */
final class LegacyModStateCodec {
    private static final Gson GSON = new Gson();
    private static final Decoded ABSENT =
            new Decoded(Status.ABSENT, Map.of(), List.of());

    private LegacyModStateCodec() {
    }

    enum Status {
        ABSENT,
        VALID,
        PARTIAL,
        INVALID
    }

    record Decoded(
            Status status,
            Map<String, List<String>> states,
            List<String> problems
    ) {
        Decoded {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(states, "states");
            Objects.requireNonNull(problems, "problems");
            Map<String, List<String>> copied = new LinkedHashMap<>();
            for (Map.Entry<String, List<String>> entry : states.entrySet()) {
                String key = Objects.requireNonNull(entry.getKey(), "state key");
                List<String> files = Objects.requireNonNull(entry.getValue(), "state files");
                copied.put(key, List.copyOf(files));
            }
            states = Collections.unmodifiableMap(copied);
            problems = List.copyOf(problems);
        }
    }

    static final class InvalidStateException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        InvalidStateException(String message) {
            super(message);
        }
    }

    static Decoded decode(String raw) {
        if (raw == null) {
            return ABSENT;
        }
        if (raw.isBlank()) {
            return invalid("disabledMods 属性为空白");
        }

        List<String> problems = new ArrayList<>();
        Map<String, List<String>> states = new LinkedHashMap<>();
        Set<String> duplicateKeys = new HashSet<>();
        try (JsonReader reader = new JsonReader(new StringReader(raw))) {
            reader.setStrictness(Strictness.STRICT);
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                return invalid("disabledMods 顶层必须是 JSON 对象");
            }
            reader.beginObject();
            Set<String> seenKeys = new HashSet<>();
            while (reader.hasNext()) {
                String key = reader.nextName();
                if (!seenKeys.add(key)) {
                    duplicateKeys.add(key);
                    problems.add("存在重复的实例键");
                    reader.skipValue();
                    continue;
                }
                readInstanceState(reader, key, states, problems);
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                return invalid("disabledMods 包含尾随内容");
            }
            for (String key : duplicateKeys) {
                states.remove(key);
            }
            if (!problems.isEmpty()) {
                return new Decoded(Status.PARTIAL, states, problems);
            }
            return new Decoded(Status.VALID, states, List.of());
        } catch (IOException | RuntimeException e) {
            return invalid("disabledMods 不是有效的 JSON 对象");
        }
    }

    static Set<String> disabledMods(String raw, String instanceKey) {
        List<String> files = decode(raw).states().get(instanceKey);
        if (files == null || files.isEmpty()) {
            return Set.of();
        }
        return Collections.unmodifiableSet(new LinkedHashSet<>(files));
    }

    static String updateModState(
            String raw,
            String instanceKey,
            String oldFileName,
            String newFileName,
            boolean disabled
    ) {
        Decoded decoded = decode(raw);
        if (decoded.status() != Status.ABSENT && decoded.status() != Status.VALID) {
            throw new InvalidStateException(
                    "disabledMods 配置状态为 " + decoded.status() + "，拒绝覆盖原始记录");
        }

        Map<String, List<String>> states = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : decoded.states().entrySet()) {
            states.put(entry.getKey(), new ArrayList<>(entry.getValue()));
        }
        LinkedHashSet<String> files = new LinkedHashSet<>(
                states.getOrDefault(instanceKey, List.of()));
        if (oldFileName != null) {
            files.remove(oldFileName);
        }
        if (disabled) {
            files.add(newFileName);
        } else {
            files.remove(newFileName);
        }
        if (files.isEmpty()) {
            states.remove(instanceKey);
        } else {
            states.put(instanceKey, List.copyOf(files));
        }
        if (states.isEmpty()) {
            return null;
        }
        return GSON.toJson(states);
    }

    private static void readInstanceState(
            JsonReader reader,
            String key,
            Map<String, List<String>> states,
            List<String> problems
    ) throws IOException {
        if (reader.peek() != JsonToken.BEGIN_ARRAY) {
            problems.add("实例状态不是字符串数组");
            reader.skipValue();
            return;
        }
        reader.beginArray();
        List<String> files = new ArrayList<>();
        boolean invalidElement = false;
        while (reader.hasNext()) {
            if (reader.peek() == JsonToken.STRING) {
                files.add(reader.nextString());
            } else {
                invalidElement = true;
                reader.skipValue();
            }
        }
        reader.endArray();
        if (invalidElement) {
            problems.add("实例状态数组包含非字符串元素");
        }
        states.put(key, List.copyOf(files));
    }

    private static Decoded invalid(String problem) {
        return new Decoded(Status.INVALID, Map.of(), List.of(problem));
    }
}
