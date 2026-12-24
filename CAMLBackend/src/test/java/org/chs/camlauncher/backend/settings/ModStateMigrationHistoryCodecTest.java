package org.chs.camlauncher.backend.settings;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModStateMigrationHistoryCodecTest {
    private static final Gson GSON = new Gson();

    @Test
    void t23EncodeNullHistoryIsRejected() {
        assertThrows(NullPointerException.class,
                () -> ModStateMigrationHistoryCodec.encode(null));
    }

    @Test
    void t24EmptyHistoryEncodesCanonicalJson() {
        String encoded = encode(ModStateMigrationHistory.empty());

        assertEquals("{\"version\":1,\"processed\":[]}", encoded);
        ModStateMigrationHistory decoded = assertValid(decode(encoded));
        assertTrue(decoded.isEmpty());
    }

    @Test
    void t25SingleHistoricalRecordRoundTrips() {
        LegacyModEntryKey entry = entry("instance-a", "old.jar");
        ModStateMigrationHistory history = ModStateMigrationHistory.empty().with(entry);

        ModStateMigrationHistory decoded = assertRoundTrip(history);

        assertEquals(1, decoded.size());
        assertTrue(decoded.contains(entry));
    }

    @Test
    void t26MultipleHistoricalRecordsRoundTrip() {
        ModStateMigrationHistory history = ModStateMigrationHistory.empty()
                .withAll(List.of(
                        entry("instance-a", "old.jar"),
                        entry("instance-b", "other.jar")));

        ModStateMigrationHistory decoded = assertRoundTrip(history);

        assertEquals(2, decoded.size());
        assertEquals(history, decoded);
    }

    @Test
    void t27SameInstanceMultipleFilesRoundTrip() {
        LegacyModEntryKey oldEntry = entry("instance-a", "old.jar");
        LegacyModEntryKey newEntry = entry("instance-a", "new.jar");
        ModStateMigrationHistory history = ModStateMigrationHistory.empty()
                .withAll(List.of(oldEntry, newEntry));

        ModStateMigrationHistory decoded = assertRoundTrip(history);

        assertEquals(2, decoded.size());
        assertTrue(decoded.contains(oldEntry));
        assertTrue(decoded.contains(newEntry));
    }

    @Test
    void t28DifferentInstancesWithSameFileNameRoundTrip() {
        LegacyModEntryKey first = entry("instance-a", "old.jar");
        LegacyModEntryKey second = entry("instance-b", "old.jar");
        ModStateMigrationHistory history = ModStateMigrationHistory.empty()
                .withAll(List.of(first, second));

        ModStateMigrationHistory decoded = assertRoundTrip(history);

        assertEquals(2, decoded.size());
        assertTrue(decoded.contains(first));
        assertTrue(decoded.contains(second));
    }

    @Test
    void t29InstanceKeyCaseIsPreservedAndDistinct() {
        LegacyModEntryKey lower = entry("instance-a", "old.jar");
        LegacyModEntryKey upper = entry("INSTANCE-A", "old.jar");
        ModStateMigrationHistory history = ModStateMigrationHistory.empty()
                .withAll(List.of(lower, upper));

        ModStateMigrationHistory decoded = assertRoundTrip(history);

        assertEquals(2, decoded.size());
        assertTrue(decoded.contains(lower));
        assertTrue(decoded.contains(upper));
    }

    @Test
    void t30FileNameCaseIsPreservedAndDistinct() {
        LegacyModEntryKey lower = entry("instance-a", "old.jar");
        LegacyModEntryKey upper = entry("instance-a", "OLD.jar");
        ModStateMigrationHistory history = ModStateMigrationHistory.empty()
                .withAll(List.of(lower, upper));

        ModStateMigrationHistory decoded = assertRoundTrip(history);

        assertEquals(2, decoded.size());
        assertTrue(decoded.contains(lower));
        assertTrue(decoded.contains(upper));
    }

    @Test
    void t31ChineseIdentityRoundTrips() {
        LegacyModEntryKey entry = entry("实例-中文", "中文.jar");
        ModStateMigrationHistory decoded = assertRoundTrip(
                ModStateMigrationHistory.empty().with(entry));
        LegacyModEntryKey reloaded = decoded.processed().iterator().next();

        assertEquals("实例-中文", reloaded.legacyInstanceKey());
        assertEquals("中文.jar", reloaded.legacyFileName());
    }

    @Test
    void t32EmojiIdentityRoundTrips() {
        LegacyModEntryKey entry = entry("instance-😀", "😀.jar");
        ModStateMigrationHistory decoded = assertRoundTrip(
                ModStateMigrationHistory.empty().with(entry));
        LegacyModEntryKey reloaded = decoded.processed().iterator().next();

        assertEquals("instance-😀", reloaded.legacyInstanceKey());
        assertEquals("😀.jar", reloaded.legacyFileName());
    }

    @Test
    void t33ComposedAndPrecomposedUnicodeStayDistinct() {
        LegacyModEntryKey precomposed = entry("é", "é.jar");
        LegacyModEntryKey decomposed = entry("e\u0301", "e\u0301.jar");
        ModStateMigrationHistory history = ModStateMigrationHistory.empty()
                .withAll(List.of(precomposed, decomposed));

        ModStateMigrationHistory decoded = assertRoundTrip(history);

        assertEquals(2, decoded.size());
        assertTrue(decoded.contains(precomposed));
        assertTrue(decoded.contains(decomposed));
    }

    @Test
    void t34UnknownLegalInstanceKeyRoundTrips() {
        LegacyModEntryKey entry = entry("unknown-key-%%%", "old.jar");
        ModStateMigrationHistory decoded = assertRoundTrip(
                ModStateMigrationHistory.empty().with(entry));

        assertTrue(decoded.contains(entry));
    }

    @Test
    void t35SpacedLegalInstanceKeyIsPreserved() {
        LegacyModEntryKey entry = entry(" legacy ", "old.jar");
        ModStateMigrationHistory decoded = assertRoundTrip(
                ModStateMigrationHistory.empty().with(entry));
        LegacyModEntryKey reloaded = decoded.processed().iterator().next();

        assertEquals(" legacy ", reloaded.legacyInstanceKey());
    }

    @Test
    void t36PaddedLegalInstanceKeyIsPreserved() {
        LegacyModEntryKey entry = entry("abc==", "old.jar");
        ModStateMigrationHistory decoded = assertRoundTrip(
                ModStateMigrationHistory.empty().with(entry));
        LegacyModEntryKey reloaded = decoded.processed().iterator().next();

        assertEquals("abc==", reloaded.legacyInstanceKey());
    }

    @Test
    void t37QuotesBackslashesNewlinesAndTabsAreEscapedAndRestored() {
        String tricky = "a\"b\\c\nd\te";
        LegacyModEntryKey entry = entry(tricky, "old.jar");
        ModStateMigrationHistory history = ModStateMigrationHistory.empty().with(entry);

        String encoded = encode(history);
        assertFalse(encoded.contains("\n"));
        assertFalse(encoded.contains("\t"));
        JsonObject root = JsonParser.parseString(encoded).getAsJsonObject();
        assertEquals(tricky, root.getAsJsonArray("processed")
                .get(0).getAsJsonObject()
                .get("legacyInstanceKey").getAsString());

        ModStateMigrationHistory decoded = assertValid(decode(encoded));
        assertEquals(history, decoded);
        assertEquals(tricky, decoded.processed().iterator().next().legacyInstanceKey());
    }

    @Test
    void t38NonAsciiNonDrivePrefixFileNamesRoundTrip() {
        List<String> names = List.of(
                "中:old.jar",
                "é:old.jar",
                "Ω:old.jar",
                "Ａ:old.jar",
                "𐐀:old.jar");
        ModStateMigrationHistory history = ModStateMigrationHistory.empty();
        for (String name : names) {
            history = history.with(entry("instance-a", name));
        }

        ModStateMigrationHistory decoded = assertRoundTrip(history);

        assertEquals(names.size(), decoded.size());
        for (String name : names) {
            assertTrue(decoded.contains(entry("instance-a", name)));
        }
    }

    @Test
    void t39DifferentInsertionOrderProducesIdenticalEncoding() {
        LegacyModEntryKey first = entry("instance-b", "a.jar");
        LegacyModEntryKey second = entry("instance-a", "z.jar");
        LegacyModEntryKey third = entry("instance-a", "B.jar");
        ModStateMigrationHistory forward = ModStateMigrationHistory.empty()
                .withAll(List.of(first, second, third));
        ModStateMigrationHistory reversed = ModStateMigrationHistory.empty()
                .withAll(List.of(third, second, first));

        assertEquals(encode(forward), encode(reversed));
    }

    @Test
    void t40EncodedJsonFieldOrderIsStable() {
        String encoded = encode(ModStateMigrationHistory.empty()
                .with(entry("instance-a", "old.jar")));

        JsonObject root = JsonParser.parseString(encoded).getAsJsonObject();
        assertEquals(List.of("version", "processed"),
                new ArrayList<>(root.keySet()));
        JsonObject entry = root.getAsJsonArray("processed")
                .get(0).getAsJsonObject();
        assertEquals(List.of("legacyInstanceKey", "legacyFileName"),
                new ArrayList<>(entry.keySet()));
        assertTrue(encoded.indexOf("\"version\"") < encoded.indexOf("\"processed\""));
        assertTrue(encoded.indexOf("\"legacyInstanceKey\"")
                < encoded.indexOf("\"legacyFileName\""));
    }

    @Test
    void t41EncodingUsesIndependentTwoLevelNaturalOrder() {
        ModStateMigrationHistory history = ModStateMigrationHistory.empty()
                .withAll(List.of(
                        entry("instance-b", "a.jar"),
                        entry("instance-a", "z.jar"),
                        entry("instance-a", "B.jar"),
                        entry("instance-a", "a.jar")));

        String encoded = encode(history);
        JsonArray processed = JsonParser.parseString(encoded)
                .getAsJsonObject().getAsJsonArray("processed");
        List<String> actualOrder = new ArrayList<>();
        for (int index = 0; index < processed.size(); index++) {
            JsonObject item = processed.get(index).getAsJsonObject();
            actualOrder.add(item.get("legacyInstanceKey").getAsString()
                    + "|" + item.get("legacyFileName").getAsString());
        }

        assertEquals(List.of(
                "instance-a|B.jar",
                "instance-a|a.jar",
                "instance-a|z.jar",
                "instance-b|a.jar"), actualOrder);
    }

    @Test
    void t42NullRawDecodesToAbsent() {
        ModStateMigrationHistoryCodec.Decoded decoded = decode(null);

        assertEquals(ModStateMigrationHistoryCodec.Status.ABSENT, decoded.status());
        assertTrue(decoded.history().isEmpty());
        assertTrue(decoded.problems().isEmpty());
    }

    @Test
    void t43EmptyAndBlankRawAreInvalid() {
        for (String raw : List.of("", "   ", "\t\n")) {
            assertInvalid(raw);
        }
    }

    @Test
    void t44JsonNullRootIsInvalid() {
        assertInvalid("null");
    }

    @Test
    void t45NonObjectRootsAreInvalid() {
        for (String raw : List.of("[]", "123", "\"text\"", "true", "false")) {
            assertInvalid(raw);
        }
    }

    @Test
    void t46MissingVersionIsInvalid() {
        assertInvalid("{\"processed\":[]}");
    }

    @Test
    void t47MissingProcessedIsInvalid() {
        assertInvalid("{\"version\":1}");
    }

    @Test
    void t48NonArrayProcessedIsInvalid() {
        for (String value : List.of("{}", "\"text\"", "123", "true", "false", "null")) {
            assertInvalid("{\"version\":1,\"processed\":" + value + "}");
        }
    }

    @Test
    void t49UnknownVersionOneRootFieldIsInvalid() {
        assertInvalid("{\"version\":1,\"processed\":[],\"extra\":true}");
    }

    @Test
    void t50DuplicateRootFieldsAreInvalid() {
        assertInvalid("{\"version\":1,\"version\":1,\"processed\":[]}");
        assertInvalid("{\"version\":1,\"processed\":[],\"processed\":[]}");
    }

    @Test
    void t51VersionAfterProcessedStillDecodes() {
        LegacyModEntryKey entry = entry("instance-a", "old.jar");
        String raw = "{\"processed\":[" + jsonEntry(entry) + "],\"version\":1}";

        ModStateMigrationHistory decoded = assertValid(decode(raw));

        assertTrue(decoded.contains(entry));
    }

    @Test
    void t52EmptyProcessedArrayIsValidEmptyHistory() {
        ModStateMigrationHistory decoded = assertValid(
                decode("{\"version\":1,\"processed\":[]}"));

        assertTrue(decoded.isEmpty());
        assertEquals(0, decoded.size());
    }

    @Test
    void t53NonObjectEntriesAreInvalid() {
        for (String element : List.of(
                "null", "\"text\"", "123", "true", "false", "[]")) {
            assertInvalid(document(element));
        }
    }

    @Test
    void t54MissingLegacyInstanceKeyIsInvalid() {
        assertInvalid(document("{\"legacyFileName\":\"old.jar\"}"));
    }

    @Test
    void t55MissingLegacyFileNameIsInvalid() {
        assertInvalid(document("{\"legacyInstanceKey\":\"instance-a\"}"));
    }

    @Test
    void t56DuplicateLegacyInstanceKeyFieldIsInvalid() {
        assertInvalid(document(
                "{\"legacyInstanceKey\":\"instance-a\","
                        + "\"legacyInstanceKey\":\"instance-b\","
                        + "\"legacyFileName\":\"old.jar\"}"));
    }

    @Test
    void t57DuplicateLegacyFileNameFieldIsInvalid() {
        assertInvalid(document(
                "{\"legacyInstanceKey\":\"instance-a\","
                        + "\"legacyFileName\":\"old.jar\","
                        + "\"legacyFileName\":\"new.jar\"}"));
    }

    @Test
    void t58UnknownEntryFieldIsInvalid() {
        assertInvalid(document(
                "{\"legacyInstanceKey\":\"instance-a\","
                        + "\"legacyFileName\":\"old.jar\","
                        + "\"extra\":true}"));
    }

    @Test
    void t59NonStringFieldTypesAreInvalid() {
        for (String value : List.of(
                "null", "true", "false", "1", "1.5", "{}", "[]")) {
            assertInvalid(document(rawEntry(value, "\"old.jar\"")));
            assertInvalid(document(rawEntry("\"instance-a\"", value)));
        }
    }

    @Test
    void t60NullBlankAndIllegalInstanceKeysAreInvalid() {
        for (String value : List.of(
                "null", "\"\"", "\" \"", "\"\\t\"", "\"a\\u0000b\"")) {
            assertInvalid(document(rawEntry(value, "\"old.jar\"")));
        }
    }

    @Test
    void t61IllegalLegacyFileNamesAreInvalid() {
        List<String> names = List.of(
                " old.jar",
                "old.jar ",
                "old\0.jar",
                "old\u0001.jar",
                "../old.jar",
                "dir/old.jar",
                "dir\\old.jar",
                "C:old.jar",
                "old.jar.disabled",
                "old.jar.DISABLED",
                "old.zip");
        for (String name : names) {
            assertInvalid(document(rawEntry(
                    "\"instance-a\"", jsonString(name))));
        }
    }

    @Test
    void t62UnpairedSurrogatesAreInvalid() {
        char high = (char) 0xD800;
        char low = (char) 0xDC00;
        assertInvalid(document(rawEntry(
                "\"instance-a\"", "\"a" + high + "b.jar\"")));
        assertInvalid(document(rawEntry(
                "\"instance-a\"", "\"a" + low + "b.jar\"")));
        assertInvalid(document(rawEntry(
                "\"instance-a\"", "\"a\\uD800b.jar\"")));
        assertInvalid(document(rawEntry(
                "\"instance-a\"", "\"a\\uDC00b.jar\"")));
        assertInvalid(document(rawEntry(
                "\"a" + high + "b\"", "\"old.jar\"")));
        assertInvalid(document(rawEntry(
                "\"a\\uDC00b\"", "\"old.jar\"")));
    }

    @Test
    void t63ExactDuplicateHistoricalRecordIsInvalid() {
        String entryJson = jsonEntry(entry("instance-a", "old.jar"));

        assertInvalid(document(entryJson, entryJson));
    }

    @Test
    void t64DifferentJsonEscapesDecodingToSameRecordAreInvalid() {
        String first =
                "{\"legacyInstanceKey\":\"instance-a\",\"legacyFileName\":\"old.jar\"}";
        String second =
                "{\"legacyInstanceKey\":\"instance-\\u0061\","
                        + "\"legacyFileName\":\"old\\u002ejar\"}";

        assertInvalid(document(first, second));
    }

    @Test
    void t65OneInvalidRecordAmongValidRecordsInvalidatesWholeDocument() {
        String validFirst = jsonEntry(entry("instance-a", "a.jar"));
        String invalid = "{\"legacyInstanceKey\":\"instance-b\"}";
        String validSecond = jsonEntry(entry("instance-c", "c.jar"));

        ModStateMigrationHistoryCodec.Decoded decoded =
                decode(document(validFirst, invalid, validSecond));

        assertEquals(ModStateMigrationHistoryCodec.Status.INVALID, decoded.status());
        assertTrue(decoded.history().isEmpty());
        assertFalse(decoded.problems().isEmpty());
    }

    @Test
    void t66FutureVersionReturnsUnsupportedVersion() {
        assertUnsupported("{\"version\":2,\"processed\":[]}");
        assertUnsupported("{\"version\":99,\"processed\":[]}");
    }

    @Test
    void t67FutureVersionWithoutProcessedIsUnsupported() {
        assertUnsupported("{\"version\":2}");
    }

    @Test
    void t68FutureVersionDifferentProcessedShapeIsUnsupported() {
        assertUnsupported("{\"version\":2,\"processed\":{}}");
        assertUnsupported("{\"version\":2,\"processed\":\"future\"}");
    }

    @Test
    void t69FutureVersionComplexUnknownStructureIsUnsupported() {
        String raw = "{\"version\":2,\"processed\":["
                + "{\"legacyInstanceKey\":\"future\","
                + "\"legacyFileName\":\"future.jar\",\"extra\":true}],"
                + "\"extra\":{\"nested\":[1,2,{\"deep\":null}]}}";

        assertUnsupported(raw);
    }

    @Test
    void t70FutureVersionFieldLastIsUnsupported() {
        assertUnsupported("{\"processed\":{\"future\":[]},\"version\":2}");
    }

    @Test
    void t71DamagedFutureDocumentsAreInvalid() {
        List<String> documents = List.of(
                "{\"version\":2,\"processed\":[{\"legacyInstanceKey\":\"a\"",
                "{\"version\":2,\"processed\":[{\"legacyInstanceKey\":\"a\","
                        + "\"legacyFileName\":\"old.jar\"}",
                "{\"version\":2,\"future\":\"\\x\"}",
                "{\"version\":2,\"future\":\"a" + (char) 0x0001 + "b\"}",
                "{\"version\":2}{\"version\":2}",
                "{\"version\":2} trailing");

        for (String raw : documents) {
            assertInvalid(raw);
        }
    }

    @Test
    void t72FutureVersionDuplicateRootFieldsAreInvalid() {
        assertInvalid("{\"version\":2,\"version\":2}");
        assertInvalid("{\"version\":2,\"processed\":[],\"processed\":[]}");
    }

    @Test
    void t73HugeFuturePositiveVersionsAreUnsupported() {
        assertUnsupported("{\"version\":2147483648}");
        assertUnsupported("{\"version\":9223372036854775808}");
    }

    @Test
    void t74DecodedRejectsNullFields() {
        assertThrows(NullPointerException.class,
                () -> new ModStateMigrationHistoryCodec.Decoded(
                        null, Optional.empty(), List.of()));
        assertThrows(NullPointerException.class,
                () -> new ModStateMigrationHistoryCodec.Decoded(
                        ModStateMigrationHistoryCodec.Status.INVALID,
                        null,
                        List.of("问题")));
        assertThrows(NullPointerException.class,
                () -> new ModStateMigrationHistoryCodec.Decoded(
                        ModStateMigrationHistoryCodec.Status.INVALID,
                        Optional.empty(),
                        null));
    }

    @Test
    void t75ValidResultRequiresHistoryAndNoProblems() {
        ModStateMigrationHistory empty = ModStateMigrationHistory.empty();
        assertThrows(IllegalArgumentException.class,
                () -> new ModStateMigrationHistoryCodec.Decoded(
                        ModStateMigrationHistoryCodec.Status.VALID,
                        Optional.empty(),
                        List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new ModStateMigrationHistoryCodec.Decoded(
                        ModStateMigrationHistoryCodec.Status.VALID,
                        Optional.of(empty),
                        List.of("问题")));

        ModStateMigrationHistoryCodec.Decoded valid =
                new ModStateMigrationHistoryCodec.Decoded(
                        ModStateMigrationHistoryCodec.Status.VALID,
                        Optional.of(empty),
                        List.of());
        assertEquals(ModStateMigrationHistoryCodec.Status.VALID, valid.status());
    }

    @Test
    void t76AbsentResultRequiresNoHistoryAndNoProblems() {
        ModStateMigrationHistory empty = ModStateMigrationHistory.empty();
        assertThrows(IllegalArgumentException.class,
                () -> new ModStateMigrationHistoryCodec.Decoded(
                        ModStateMigrationHistoryCodec.Status.ABSENT,
                        Optional.of(empty),
                        List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new ModStateMigrationHistoryCodec.Decoded(
                        ModStateMigrationHistoryCodec.Status.ABSENT,
                        Optional.empty(),
                        List.of("问题")));

        ModStateMigrationHistoryCodec.Decoded absent =
                new ModStateMigrationHistoryCodec.Decoded(
                        ModStateMigrationHistoryCodec.Status.ABSENT,
                        Optional.empty(),
                        List.of());
        assertEquals(ModStateMigrationHistoryCodec.Status.ABSENT, absent.status());
    }

    @Test
    void t77InvalidAndUnsupportedRequireNoHistoryAndProblems() {
        ModStateMigrationHistory empty = ModStateMigrationHistory.empty();
        for (ModStateMigrationHistoryCodec.Status status : List.of(
                ModStateMigrationHistoryCodec.Status.INVALID,
                ModStateMigrationHistoryCodec.Status.UNSUPPORTED_VERSION)) {
            assertThrows(IllegalArgumentException.class,
                    () -> new ModStateMigrationHistoryCodec.Decoded(
                            status, Optional.of(empty), List.of("问题")));
            assertThrows(IllegalArgumentException.class,
                    () -> new ModStateMigrationHistoryCodec.Decoded(
                            status, Optional.empty(), List.of()));
            ModStateMigrationHistoryCodec.Decoded valid =
                    new ModStateMigrationHistoryCodec.Decoded(
                            status, Optional.empty(), List.of("问题"));
            assertEquals(status, valid.status());
        }
    }

    @Test
    void t78ProblemsAreDefensivelyCopied() {
        List<String> input = new ArrayList<>();
        input.add("问题一");

        ModStateMigrationHistoryCodec.Decoded decoded =
                new ModStateMigrationHistoryCodec.Decoded(
                        ModStateMigrationHistoryCodec.Status.INVALID,
                        Optional.empty(),
                        input);
        input.add("问题二");

        assertEquals(List.of("问题一"), decoded.problems());
    }

    @Test
    void t79ProblemsAreUnmodifiable() {
        ModStateMigrationHistoryCodec.Decoded decoded = decode("null");

        assertThrows(UnsupportedOperationException.class,
                () -> decoded.problems().add("额外"));
        assertThrows(UnsupportedOperationException.class,
                () -> decoded.problems().clear());
    }

    @Test
    void t80ProblemsRejectNullAndBlankElements() {
        List<String> withNull = new ArrayList<>();
        withNull.add("问题一");
        withNull.add(null);
        assertThrows(NullPointerException.class,
                () -> new ModStateMigrationHistoryCodec.Decoded(
                        ModStateMigrationHistoryCodec.Status.INVALID,
                        Optional.empty(),
                        withNull));

        for (String blank : List.of("", " ", "\t")) {
            assertThrows(IllegalArgumentException.class,
                    () -> new ModStateMigrationHistoryCodec.Decoded(
                            ModStateMigrationHistoryCodec.Status.INVALID,
                            Optional.empty(),
                            List.of(blank)));
        }
    }

    @Test
    void t81FiveThousandRecordsRoundTripDeterministically() {
        int count = 5000;
        List<LegacyModEntryKey> entries = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            entries.add(entry("legacy-" + index, "mod-" + index + ".jar"));
        }
        ModStateMigrationHistory history = ModStateMigrationHistory.empty()
                .withAll(entries);
        Set<LegacyModEntryKey> before = history.processed();

        String encoded = encode(history);
        ModStateMigrationHistory decoded = assertValid(decode(encoded));

        assertEquals(count, decoded.size());
        assertEquals(history, decoded);
        assertTrue(decoded.processed().containsAll(entries));
        assertEquals(encoded, encode(decoded));
        assertEquals(count, history.size());
        assertEquals(before, history.processed());
    }

    @Test
    void t82RepeatedCodecCallsDoNotDependOnPreviousState() {
        ModStateMigrationHistory first = ModStateMigrationHistory.empty()
                .with(entry("instance-a", "a.jar"));
        ModStateMigrationHistory second = ModStateMigrationHistory.empty()
                .with(entry("instance-b", "b.jar"));
        String firstEncoded = encode(first);
        String secondEncoded = encode(second);

        ModStateMigrationHistory firstDecodedOnce = assertValid(decode(firstEncoded));
        ModStateMigrationHistory secondDecoded = assertValid(decode(secondEncoded));
        ModStateMigrationHistory firstDecodedTwice = assertValid(decode(firstEncoded));

        assertEquals(first, firstDecodedOnce);
        assertEquals(firstDecodedOnce, firstDecodedTwice);
        assertEquals(second, secondDecoded);
        assertEquals(firstEncoded, encode(firstDecodedTwice));
        assertEquals(secondEncoded, encode(secondDecoded));
    }

    @Test
    void t83HistoryAndSnapshotCodecsDoNotAcceptEachOtherDocuments() {
        String snapshotDocument = ModStateSnapshotCodec.encode(
                ModStateSnapshot.empty());
        ModStateMigrationHistoryCodec.Decoded historyFromSnapshot =
                decode(snapshotDocument);
        assertEquals(ModStateMigrationHistoryCodec.Status.INVALID,
                historyFromSnapshot.status());
        assertTrue(historyFromSnapshot.history().isEmpty());

        String historyDocument = encode(ModStateMigrationHistory.empty()
                .with(entry("instance-a", "old.jar")));
        ModStateSnapshotCodec.Decoded snapshotFromHistory =
                ModStateSnapshotCodec.decode(historyDocument);
        assertEquals(ModStateSnapshotCodec.Status.INVALID,
                snapshotFromHistory.status());
        assertTrue(snapshotFromHistory.snapshot().isEmpty());
    }

    @Test
    void t84DamagedFutureDocumentsAreInvalidInBothCodecs() {
        List<String> damaged = List.of(
                "{\"version\":2,\"future\":[1,2",
                "{\"version\":2,\"future\":{\"a\":1",
                "{\"version\":2,\"future\":\"\\x\"}",
                "{\"version\":2,\"future\":\"a" + (char) 0x0001 + "b\"}",
                "{\"version\":2}{\"version\":2}",
                "{\"version\":2} trailing",
                "{\"version\":2,\"version\":2}");

        for (String raw : damaged) {
            assertEquals(ModStateSnapshotCodec.Status.INVALID,
                    ModStateSnapshotCodec.decode(raw).status());
            assertEquals(ModStateMigrationHistoryCodec.Status.INVALID,
                    decode(raw).status());
        }
    }

    private static LegacyModEntryKey entry(String instanceKey, String fileName) {
        return new LegacyModEntryKey(instanceKey, fileName);
    }

    private static String encode(ModStateMigrationHistory history) {
        return ModStateMigrationHistoryCodec.encode(history);
    }

    private static ModStateMigrationHistoryCodec.Decoded decode(String raw) {
        return ModStateMigrationHistoryCodec.decode(raw);
    }

    private static ModStateMigrationHistory assertValid(
            ModStateMigrationHistoryCodec.Decoded decoded
    ) {
        assertEquals(ModStateMigrationHistoryCodec.Status.VALID, decoded.status());
        assertTrue(decoded.history().isPresent());
        assertTrue(decoded.problems().isEmpty());
        return decoded.history().orElseThrow();
    }

    private static ModStateMigrationHistory assertRoundTrip(
            ModStateMigrationHistory history
    ) {
        String encoded = encode(history);
        ModStateMigrationHistory decoded = assertValid(decode(encoded));
        assertEquals(history, decoded);
        return decoded;
    }

    private static void assertInvalid(String raw) {
        ModStateMigrationHistoryCodec.Decoded decoded = decode(raw);
        assertEquals(ModStateMigrationHistoryCodec.Status.INVALID, decoded.status());
        assertTrue(decoded.history().isEmpty());
        assertFalse(decoded.problems().isEmpty());
    }

    private static void assertUnsupported(String raw) {
        ModStateMigrationHistoryCodec.Decoded decoded = decode(raw);
        assertEquals(
                ModStateMigrationHistoryCodec.Status.UNSUPPORTED_VERSION,
                decoded.status());
        assertTrue(decoded.history().isEmpty());
        assertFalse(decoded.problems().isEmpty());
    }

    private static String jsonString(String value) {
        return GSON.toJson(value);
    }

    private static String jsonEntry(LegacyModEntryKey entry) {
        return "{\"legacyInstanceKey\":" + jsonString(entry.legacyInstanceKey())
                + ",\"legacyFileName\":" + jsonString(entry.legacyFileName()) + "}";
    }

    private static String document(String... rawEntries) {
        return "{\"version\":1,\"processed\":["
                + String.join(",", rawEntries) + "]}";
    }

    private static String rawEntry(String instanceKeyJson, String fileNameJson) {
        return "{\"legacyInstanceKey\":" + instanceKeyJson
                + ",\"legacyFileName\":" + fileNameJson + "}";
    }
}
