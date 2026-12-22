package org.chs.camlauncher.backend.settings;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.chs.camlauncher.backend.instance.layout.InstanceLayout;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModStateSnapshotCodecTest {
    private static final Gson GSON = new Gson();
    private static final String VALID_EMPTY = "{\"version\":1,\"entries\":[]}";

    @TempDir
    Path temp;

    @Test
    void t01EmptySnapshotEncodesExactJson() {
        assertEquals(VALID_EMPTY, encode(ModStateSnapshot.empty()));
    }

    @Test
    void t02ValidEmptyDocumentDecodesToPresentEmptySnapshot() {
        ModStateSnapshotCodec.Decoded decoded = decode(VALID_EMPTY);
        ModStateSnapshot snapshot = assertValid(decoded);

        assertTrue(snapshot.isEmpty());
        assertEquals(0, snapshot.size());
    }

    @Test
    void t03SingleEnabledEntryRoundTripsAsExplicitEnabled() {
        ModStateKey key = key(mods("roundtrip-enabled"), "enabled.jar");
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(key, ModEnabledState.ENABLED);

        ModStateSnapshot decoded = assertValid(decode(encode(snapshot)));

        assertEquals(Optional.of(ModEnabledState.ENABLED), decoded.find(key));
        assertTrue(decoded.contains(key));
        assertEquals(1, decoded.size());
    }

    @Test
    void t04SingleDisabledEntryRoundTripsAsExplicitDisabled() {
        ModStateKey key = key(mods("roundtrip-disabled"), "disabled.jar");
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(key, ModEnabledState.DISABLED);

        ModStateSnapshot decoded = assertValid(decode(encode(snapshot)));

        assertEquals(Optional.of(ModEnabledState.DISABLED), decoded.find(key));
        assertTrue(decoded.contains(key));
        assertEquals(1, decoded.size());
    }

    @Test
    void t05MultipleFilesInSameDirectoryRoundTrip() {
        Path directory = mods("roundtrip-multiple");
        ModStateKey first = key(directory, "first.jar");
        ModStateKey second = key(directory, "second.jar");
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(first, ModEnabledState.ENABLED)
                .with(second, ModEnabledState.DISABLED);

        ModStateSnapshot decoded = assertValid(decode(encode(snapshot)));

        assertEquals(snapshot, decoded);
        assertEquals(Optional.of(ModEnabledState.ENABLED), decoded.find(first));
        assertEquals(Optional.of(ModEnabledState.DISABLED), decoded.find(second));
    }

    @Test
    void t06SameFileNameInDifferentDirectoriesDoesNotOverwrite() {
        ModStateKey first = key(mods("directory-a"), "example.jar");
        ModStateKey second = key(mods("directory-b"), "example.jar");
        assertNotEquals(first, second);
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(first, ModEnabledState.ENABLED)
                .with(second, ModEnabledState.DISABLED);

        ModStateSnapshot decoded = assertValid(decode(encode(snapshot)));

        assertEquals(snapshot, decoded);
        assertEquals(Optional.of(ModEnabledState.ENABLED), decoded.find(first));
        assertEquals(Optional.of(ModEnabledState.DISABLED), decoded.find(second));
    }

    @Test
    void t07SharedNoneDirectoryUsesSameKeyOnRoundTrip() {
        Path game = temp.resolve("games/none-shared");
        Path modsA = InstanceLayout.of(game, "A")
                .contentDirectory("mods", VersionIsolationMode.NONE);
        Path modsB = InstanceLayout.of(game, "B")
                .contentDirectory("mods", VersionIsolationMode.NONE);
        ModStateKey keyA = key(modsA, "shared.jar");
        ModStateKey keyB = key(modsB, "shared.jar");
        assertEquals(keyA, keyB);
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(keyA, ModEnabledState.DISABLED);

        ModStateSnapshot decoded = assertValid(decode(encode(snapshot)));

        assertEquals(1, decoded.size());
        assertEquals(Optional.of(ModEnabledState.DISABLED), decoded.find(keyB));
    }

    @Test
    void t08TwoFullDirectoriesKeepSameNamedFilesSeparately() {
        Path game = temp.resolve("games/two-full");
        ModStateKey keyA = key(
                InstanceLayout.of(game, "A")
                        .contentDirectory("mods", VersionIsolationMode.FULL),
                "shared.jar");
        ModStateKey keyB = key(
                InstanceLayout.of(game, "B")
                        .contentDirectory("mods", VersionIsolationMode.FULL),
                "shared.jar");
        assertNotEquals(keyA, keyB);
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(keyA, ModEnabledState.ENABLED)
                .with(keyB, ModEnabledState.DISABLED);

        ModStateSnapshot decoded = assertValid(decode(encode(snapshot)));

        assertEquals(snapshot, decoded);
        assertEquals(Optional.of(ModEnabledState.ENABLED), decoded.find(keyA));
        assertEquals(Optional.of(ModEnabledState.DISABLED), decoded.find(keyB));
    }

    @Test
    void t09UnicodeDirectoryAndFileNameRoundTrip() {
        Path directory = temp.resolve("游戏目录").resolve("模组")
                .toAbsolutePath()
                .normalize();
        ModStateKey key = key(directory, "示例.jar");
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(key, ModEnabledState.ENABLED);

        ModStateSnapshot decoded = assertValid(decode(encode(snapshot)));

        assertEquals(snapshot, decoded);
        assertEquals(Optional.of(ModEnabledState.ENABLED), decoded.find(key));
    }

    @Test
    void t10FileNameCaseIsPreserved() {
        Path directory = mods("case-sensitive");
        ModStateKey upper = key(directory, "Example.jar");
        ModStateKey lower = key(directory, "example.jar");
        assertNotEquals(upper, lower);
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(upper, ModEnabledState.ENABLED)
                .with(lower, ModEnabledState.DISABLED);

        ModStateSnapshot decoded = assertValid(decode(encode(snapshot)));

        Map<String, ModEnabledState> states = decoded.statesForDirectory(directory);
        assertEquals(2, states.size());
        assertEquals(ModEnabledState.ENABLED, states.get("Example.jar"));
        assertEquals(ModEnabledState.DISABLED, states.get("example.jar"));
    }

    @Test
    void t11DifferentInsertionOrdersEncodeIdentically() {
        ModStateKey first = key(mods("encoding-order-a"), "b.jar");
        ModStateKey second = key(mods("encoding-order-b"), "a.jar");
        Map<ModStateKey, ModEnabledState> firstOrder = new LinkedHashMap<>();
        firstOrder.put(second, ModEnabledState.DISABLED);
        firstOrder.put(first, ModEnabledState.ENABLED);
        Map<ModStateKey, ModEnabledState> secondOrder = new LinkedHashMap<>();
        secondOrder.put(first, ModEnabledState.ENABLED);
        secondOrder.put(second, ModEnabledState.DISABLED);

        assertEquals(
                encode(ModStateSnapshot.of(firstOrder)),
                encode(ModStateSnapshot.of(secondOrder)));
    }

    @Test
    void t12RepeatedEncodingIsStable() {
        Path directory = mods("encoding-stable");
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(key(directory, "second.jar"), ModEnabledState.DISABLED)
                .with(key(directory, "first.jar"), ModEnabledState.ENABLED);
        String expected = encode(snapshot);

        for (int iteration = 0; iteration < 100; iteration++) {
            assertEquals(expected, encode(snapshot));
        }
    }

    @Test
    void t13EncodeDecodeEncodeIsStable() {
        Path directory = mods("reencode");
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(key(directory, "first.jar"), ModEnabledState.ENABLED)
                .with(key(directory, "second.jar"), ModEnabledState.DISABLED);
        String firstEncoding = encode(snapshot);

        ModStateSnapshot decoded = assertValid(decode(firstEncoding));

        assertEquals(firstEncoding, encode(decoded));
    }

    @Test
    void t14ChangedRootAndEntryFieldOrderStillDecodes() {
        Path directory = mods("field-order");
        String directoryJson = jsonString(directory.toString());
        String raw = "{\"entries\":["
                + "{\"state\":\"DISABLED\",\"modsDirectory\":" + directoryJson
                + ",\"baseFileName\":\"b.jar\"},"
                + "{\"baseFileName\":\"a.jar\",\"state\":\"ENABLED\",\"modsDirectory\":"
                + directoryJson + "}"
                + "],\"version\":1}";

        ModStateSnapshot decoded = assertValid(decode(raw));

        assertEquals(Optional.of(ModEnabledState.DISABLED),
                decoded.find(key(directory, "b.jar")));
        assertEquals(Optional.of(ModEnabledState.ENABLED),
                decoded.find(key(directory, "a.jar")));
        assertEquals(2, decoded.size());
    }

    @Test
    void t15JavaNullReturnsAbsent() {
        ModStateSnapshotCodec.Decoded decoded = decode(null);

        assertEquals(ModStateSnapshotCodec.Status.ABSENT, decoded.status());
        assertTrue(decoded.snapshot().isEmpty());
        assertTrue(decoded.problems().isEmpty());
    }

    @Test
    void t16EmptyAndBlankTextReturnsInvalid() {
        for (String raw : List.of("", "   ", "\t\n")) {
            assertInvalid(raw);
        }
    }

    @Test
    void t17JsonNullReturnsInvalid() {
        assertInvalid("null");
    }

    @Test
    void t18NonObjectRootsReturnInvalid() {
        for (String raw : List.of("[]", "123", "\"text\"", "true", "false")) {
            assertInvalid(raw);
        }
    }

    @Test
    void t19MissingVersionReturnsInvalid() {
        assertInvalid("{\"entries\":[]}");
    }

    @Test
    void t20MissingEntriesReturnsInvalid() {
        assertInvalid("{\"version\":1}");
    }

    @Test
    void t21NonNumberVersionReturnsInvalid() {
        for (String raw : List.of(
                "{\"version\":\"1\",\"entries\":[]}",
                "{\"version\":null,\"entries\":[]}",
                "{\"version\":true,\"entries\":[]}")) {
            assertInvalid(raw);
        }
    }

    @Test
    void t22ZeroNegativeFractionAndExponentVersionsReturnInvalid() {
        for (String raw : List.of(
                "{\"version\":0,\"entries\":[]}",
                "{\"version\":-1,\"entries\":[]}",
                "{\"version\":1.0,\"entries\":[]}",
                "{\"version\":1e0,\"entries\":[]}")) {
            assertInvalid(raw);
        }
    }

    @Test
    void t23FuturePositiveVersionsReturnUnsupportedVersion() {
        assertUnsupportedVersion("{\"version\":2,\"entries\":[]}");
        assertUnsupportedVersion("{\"version\":99,\"entries\":[]}");
    }

    @Test
    void t24FutureVersionAllowsUnknownFieldsAndDifferentEntriesShape() {
        assertUnsupportedVersion(
                "{\"version\":2,\"entries\":{\"future\":true},\"extra\":[\"x\"]}");
        assertUnsupportedVersion(
                "{\"version\":99,\"entries\":\"future\",\"extra\":123}");
    }

    @Test
    void t25VersionAfterEntriesStillDetectsFutureVersion() {
        assertUnsupportedVersion(
                "{\"entries\":{\"future\":[]},\"version\":2}");
        assertUnsupportedVersion(
                "{\"extra\":true,\"entries\":42,\"version\":99}");
    }

    @Test
    void t26DuplicateVersionFieldReturnsInvalid() {
        assertInvalid("{\"version\":1,\"version\":1,\"entries\":[]}");
    }

    @Test
    void t27DuplicateEntriesFieldReturnsInvalid() {
        assertInvalid("{\"version\":1,\"entries\":[],\"entries\":[]}");
    }

    @Test
    void t28DuplicateEntryFieldsReturnInvalid() {
        String directoryJson = jsonString(mods("duplicate-entry-fields").toString());
        String modsField = "\"modsDirectory\":" + directoryJson;
        String baseField = "\"baseFileName\":\"old.jar\"";
        String stateField = "\"state\":\"DISABLED\"";

        assertInvalid(documentWithEntry(
                "{" + modsField + "," + modsField + "," + baseField + "," + stateField + "}"));
        assertInvalid(documentWithEntry(
                "{" + modsField + "," + baseField + "," + baseField + "," + stateField + "}"));
        assertInvalid(documentWithEntry(
                "{" + modsField + "," + baseField + "," + stateField + "," + stateField + "}"));
    }

    @Test
    void t29UnknownRootFieldReturnsInvalid() {
        assertInvalid("{\"version\":1,\"entries\":[],\"extra\":true}");
    }

    @Test
    void t30UnknownEntryFieldReturnsInvalid() {
        Path directory = mods("unknown-entry-field");
        assertInvalid(documentWithEntry(
                "{\"modsDirectory\":" + jsonString(directory.toString())
                        + ",\"baseFileName\":\"old.jar\",\"state\":\"DISABLED\","
                        + "\"extra\":true}"));
    }

    @Test
    void t31NonArrayEntriesReturnsInvalid() {
        for (String value : List.of("{}", "null", "\"text\"", "123")) {
            assertInvalid("{\"version\":1,\"entries\":" + value + "}");
        }
    }

    @Test
    void t32InvalidArrayElementsReturnInvalid() {
        for (String element : List.of("null", "123", "[]", "\"text\"")) {
            assertInvalid("{\"version\":1,\"entries\":[" + element + "]}");
        }
    }

    @Test
    void t33EntryMissingAnyRequiredFieldReturnsInvalid() {
        String directoryJson = jsonString(mods("missing-entry-fields").toString());

        assertInvalid(documentWithEntry(
                "{\"baseFileName\":\"old.jar\",\"state\":\"DISABLED\"}"));
        assertInvalid(documentWithEntry(
                "{\"modsDirectory\":" + directoryJson + ",\"state\":\"DISABLED\"}"));
        assertInvalid(documentWithEntry(
                "{\"modsDirectory\":" + directoryJson
                        + ",\"baseFileName\":\"old.jar\"}"));
    }

    @Test
    void t34EntryFieldWrongTypesReturnInvalid() {
        String directoryJson = jsonString(mods("wrong-field-types").toString());
        for (String invalidValue : List.of("null", "123", "true")) {
            assertInvalid(documentWithEntry(
                    "{\"modsDirectory\":" + invalidValue
                            + ",\"baseFileName\":\"old.jar\",\"state\":\"DISABLED\"}"));
            assertInvalid(documentWithEntry(
                    "{\"modsDirectory\":" + directoryJson
                            + ",\"baseFileName\":" + invalidValue
                            + ",\"state\":\"DISABLED\"}"));
            assertInvalid(documentWithEntry(
                    "{\"modsDirectory\":" + directoryJson
                            + ",\"baseFileName\":\"old.jar\",\"state\":"
                            + invalidValue + "}"));
        }
    }

    @Test
    void t35InvalidStateValuesReturnInvalid() {
        String directoryJson = jsonString(mods("invalid-state-values").toString());
        List<String> invalidStates = List.of(
                "enabled",
                "disabled",
                "Enabled",
                "Disabled",
                "true",
                "false",
                "0",
                "1",
                "UNKNOWN",
                "UNRESOLVED",
                "",
                " ENABLED",
                "ENABLED ");

        for (String state : invalidStates) {
            assertInvalid(documentWithEntry(
                    "{\"modsDirectory\":" + directoryJson
                            + ",\"baseFileName\":\"old.jar\",\"state\":"
                            + jsonString(state) + "}"));
        }
    }

    @Test
    void t36TruncatedTrailingAndSecondDocumentsReturnInvalid() {
        assertInvalid("{\"version\":1,\"entries\":[]");
        assertInvalid(VALID_EMPTY + " trailing");
        assertInvalid(VALID_EMPTY + "{}");
        assertInvalid(VALID_EMPTY + " []");
    }

    @Test
    void t37NonStandardJsonSyntaxReturnsInvalid() {
        assertInvalid("/*comment*/" + VALID_EMPTY);
        assertInvalid("{'version':1,'entries':[]}");
        assertInvalid("{\"version\":1,\"entries\":[],}");
        assertInvalid("{\"version\":1,\"entries\":[,]}");
    }

    @Test
    void t38RelativeEmptyAndNulDirectoriesReturnInvalid() {
        Path directory = mods("invalid-directory");
        String withNul = directory.toString() + '\0';

        assertInvalid(documentWithRawDirectory("game/mods", "old.jar", "ENABLED"));
        assertInvalid(documentWithRawDirectory("", "old.jar", "ENABLED"));
        assertInvalid(documentWithRawDirectory("   ", "old.jar", "ENABLED"));
        assertTrue(jsonString(withNul).contains("\\u0000"));
        assertInvalid(documentWithRawDirectory(withNul, "old.jar", "ENABLED"));
    }

    @Test
    void t39UnnormalizedAbsoluteDirectoryReturnsInvalid() {
        Path directory = mods("unnormalized-directory");

        assertInvalid(documentWithRawDirectory(
                directory.resolve(".").toString(), "old.jar", "ENABLED"));
        assertInvalid(documentWithRawDirectory(
                directory.resolve("..").resolve(directory.getFileName()).toString(),
                "old.jar", "ENABLED"));
    }

    @Test
    void t40InvalidBaseFileNamesReturnInvalid() {
        Path directory = mods("invalid-base-files");
        List<String> invalidNames = List.of(
                "../old.jar",
                "sub/old.jar",
                "sub\\old.jar",
                "/tmp/old.jar",
                "old.zip",
                "",
                "old.jar.disabled.disabled");

        for (String name : invalidNames) {
            assertInvalid(document(directory, name, "DISABLED"));
        }
    }

    @Test
    void t41DisabledSuffixAndWhitespaceInBaseFileNameReturnInvalid() {
        Path directory = mods("noncanonical-base-files");
        for (String name : List.of(
                "old.jar.disabled",
                "old.jar.DISABLED",
                " old.jar",
                "old.jar ",
                " old.jar.disabled ")) {
            assertInvalid(document(directory, name, "DISABLED"));
        }
    }

    @Test
    void t42NulInBaseFileNameReturnsInvalid() {
        Path directory = mods("nul-base-files");
        List<String> invalidNames = List.of(
                "\0old.jar",
                "ol\0d.jar",
                "old.jar\0",
                "old.jar.disabled\0",
                "old.jar\0.disabled",
                "\0old.jar.DISABLED\0");

        for (String name : invalidNames) {
            String raw = document(directory, name, "DISABLED");
            assertTrue(raw.contains("\\u0000"), "NUL 必须由 JSON 转义表示");
            assertInvalid(raw);
        }
    }

    @Test
    void t43DuplicateBusinessKeyWithSameStateReturnsInvalid() {
        String entry = entryJson(mods("duplicate-same-state"), "dup.jar", "DISABLED");

        assertInvalid("{\"version\":1,\"entries\":[" + entry + "," + entry + "]}");
    }

    @Test
    void t44DuplicateBusinessKeyWithDifferentStateReturnsInvalid() {
        Path directory = mods("duplicate-different-state");
        String disabled = entryJson(directory, "dup.jar", "DISABLED");
        String enabled = entryJson(directory, "dup.jar", "ENABLED");

        assertInvalid("{\"version\":1,\"entries\":[" + disabled + "," + enabled + "]}");
    }

    @Test
    void t45SingleInvalidEntryRejectsWholeDocument() {
        Path directory = mods("all-or-nothing");
        String first = entryJson(directory, "a.jar", "ENABLED");
        String second = entryJson(directory, "b.jar", "DISABLED");
        String invalid = entryJson(directory, "c.jar", "BROKEN");
        ModStateSnapshotCodec.Decoded decoded = decode(
                "{\"version\":1,\"entries\":[" + first + "," + second + "," + invalid + "]}");

        assertEquals(ModStateSnapshotCodec.Status.INVALID, decoded.status());
        assertTrue(decoded.snapshot().isEmpty());
        assertFalse(decoded.problems().isEmpty());
    }

    @Test
    void t46DecodedProblemsAreDefensivelyCopiedAndImmutable() {
        List<String> mutableProblems = new ArrayList<>();
        mutableProblems.add("损坏文档");
        ModStateSnapshotCodec.Decoded decoded = new ModStateSnapshotCodec.Decoded(
                ModStateSnapshotCodec.Status.INVALID,
                Optional.empty(),
                mutableProblems);
        mutableProblems.add("后来修改");

        assertEquals(List.of("损坏文档"), decoded.problems());
        assertThrows(UnsupportedOperationException.class,
                () -> decoded.problems().add("另一个问题"));
    }

    @Test
    void t47InvalidDecodedCombinationsAndNullEncodeAreRejected() {
        ModStateSnapshot emptySnapshot = ModStateSnapshot.empty();

        assertAll(
                () -> assertThrows(NullPointerException.class, () ->
                        new ModStateSnapshotCodec.Decoded(
                                null, Optional.empty(), List.of())),
                () -> assertThrows(NullPointerException.class, () ->
                        new ModStateSnapshotCodec.Decoded(
                                ModStateSnapshotCodec.Status.VALID, null, List.of())),
                () -> assertThrows(NullPointerException.class, () ->
                        new ModStateSnapshotCodec.Decoded(
                                ModStateSnapshotCodec.Status.VALID,
                                Optional.of(emptySnapshot), null)),
                () -> assertThrows(IllegalArgumentException.class, () ->
                        new ModStateSnapshotCodec.Decoded(
                                ModStateSnapshotCodec.Status.VALID,
                                Optional.empty(), List.of())),
                () -> assertThrows(IllegalArgumentException.class, () ->
                        new ModStateSnapshotCodec.Decoded(
                                ModStateSnapshotCodec.Status.VALID,
                                Optional.of(emptySnapshot), List.of("问题"))),
                () -> assertThrows(IllegalArgumentException.class, () ->
                        new ModStateSnapshotCodec.Decoded(
                                ModStateSnapshotCodec.Status.ABSENT,
                                Optional.of(emptySnapshot), List.of())),
                () -> assertThrows(IllegalArgumentException.class, () ->
                        new ModStateSnapshotCodec.Decoded(
                                ModStateSnapshotCodec.Status.ABSENT,
                                Optional.empty(), List.of("问题"))),
                () -> assertThrows(IllegalArgumentException.class, () ->
                        new ModStateSnapshotCodec.Decoded(
                                ModStateSnapshotCodec.Status.INVALID,
                                Optional.of(emptySnapshot), List.of("问题"))),
                () -> assertThrows(IllegalArgumentException.class, () ->
                        new ModStateSnapshotCodec.Decoded(
                                ModStateSnapshotCodec.Status.INVALID,
                                Optional.empty(), List.of())),
                () -> assertThrows(IllegalArgumentException.class, () ->
                        new ModStateSnapshotCodec.Decoded(
                                ModStateSnapshotCodec.Status.UNSUPPORTED_VERSION,
                                Optional.of(emptySnapshot), List.of("问题"))),
                () -> assertThrows(IllegalArgumentException.class, () ->
                        new ModStateSnapshotCodec.Decoded(
                                ModStateSnapshotCodec.Status.UNSUPPORTED_VERSION,
                                Optional.empty(), List.of())),
                () -> assertThrows(IllegalArgumentException.class, () ->
                        new ModStateSnapshotCodec.Decoded(
                                ModStateSnapshotCodec.Status.INVALID,
                                Optional.empty(), List.of(" "))),
                () -> assertThrows(NullPointerException.class, () ->
                        new ModStateSnapshotCodec.Decoded(
                                ModStateSnapshotCodec.Status.INVALID,
                                Optional.empty(), Arrays.asList("合法问题", null))),
                () -> assertThrows(NullPointerException.class, () -> encode(null))
        );
    }

    @Test
    void t48NonexistentAbsoluteDirectoryRoundTripsWithoutSideEffects() {
        Path directory = temp.resolve("missing-root").resolve("mods")
                .toAbsolutePath()
                .normalize();
        assertFalse(Files.exists(directory));
        ModStateKey key = key(directory, "old.jar");
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(key, ModEnabledState.DISABLED);

        ModStateSnapshot decoded = assertValid(decode(encode(snapshot)));

        assertEquals(Optional.of(ModEnabledState.DISABLED), decoded.find(key));
        assertFalse(Files.exists(directory));
        assertFalse(Files.exists(directory.getParent()));
    }

    @Test
    void t49LossyDirectoryIdentityIsRejectedByEncode() {
        LossyPathFixture fixture = lossyPathFixture();
        assertNotEquals(fixture.original(), fixture.reparsed());
        assertEquals(fixture.original().toString(), fixture.reparsed().toString());

        ModStateKey originalKey = key(fixture.original(), "old.jar");
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(originalKey, ModEnabledState.DISABLED);

        assertThrows(IllegalArgumentException.class, () -> encode(snapshot));
    }

    @Test
    void t50LossyDirectoryConflictIsRejectedByEncode() {
        LossyPathFixture fixture = lossyPathFixture();
        ModStateKey originalKey = key(fixture.original(), "same.jar");
        ModStateKey reparsedKey = key(fixture.reparsed(), "same.jar");
        assertNotEquals(originalKey, reparsedKey);
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(originalKey, ModEnabledState.ENABLED)
                .with(reparsedKey, ModEnabledState.DISABLED);
        assertEquals(2, snapshot.size());

        assertThrows(IllegalArgumentException.class, () -> encode(snapshot));
    }

    @Test
    void t51LegalReplacementCharacterDirectoryRoundTrips() {
        Path directory = temp.resolve("合法\uFFFD目录").resolve("mods")
                .toAbsolutePath()
                .normalize();
        ModStateKey key = key(directory, "example.jar");
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(key, ModEnabledState.DISABLED);

        ModStateSnapshot decoded = assertValid(decode(encode(snapshot)));

        assertEquals(snapshot, decoded);
    }

    @Test
    void t52ChineseAndEmojiPathsRoundTripWithBothStates() {
        Path directory = temp.resolve("中文目录-🚀").resolve("mods")
                .toAbsolutePath()
                .normalize();
        ModStateKey enabledKey = key(directory, "启用😀.jar");
        ModStateKey disabledKey = key(directory, "禁用模组.jar");
        ModStateSnapshot snapshot = ModStateSnapshot.empty()
                .with(enabledKey, ModEnabledState.ENABLED)
                .with(disabledKey, ModEnabledState.DISABLED);

        ModStateSnapshot decoded = assertValid(decode(encode(snapshot)));

        assertEquals(snapshot, decoded);
        assertEquals(Optional.of(ModEnabledState.ENABLED), decoded.find(enabledKey));
        assertEquals(Optional.of(ModEnabledState.DISABLED), decoded.find(disabledKey));
    }

    @Test
    void t53FutureVersionUnknownStringWithRawControlCharactersIsInvalid() {
        for (char control : rawControlCharacters()) {
            assertInvalid("{\"version\":2,\"future\":\"a" + control + "b\"}");
        }
    }

    @Test
    void t54NestedFutureVersionValuesAndNamesWithRawControlCharactersAreInvalid() {
        for (char control : rawControlCharacters()) {
            assertInvalid(
                    "{\"future\":[{\"x\":[\"a" + control + "b\"]}],\"version\":2}");
            assertInvalid(
                    "{\"future\":[{\"a" + control + "b\":2}],\"version\":2}");
        }
    }

    @Test
    void t55EscapedControlCharactersInFutureVersionRemainUnsupported() {
        for (String escape : List.of("\\n", "\\r", "\\t", "\\u0000", "\\u001f")) {
            assertTrue(escape.startsWith("\\"));
            assertUnsupportedVersion(
                    "{\"version\":2,\"future\":\"a" + escape + "b\"}");
        }
    }

    @Test
    void t56ComplexFutureVersionWithVersionFirstOrLastIsUnsupported() {
        String future = "{\"object\":{\"nested\":[1,2,{\"deep\":true}]},"
                + "\"array\":[null,false,\"text\",1.5],"
                + "\"flag\":true,\"nothing\":null}";

        assertUnsupportedVersion("{\"version\":2,\"future\":" + future + "}");
        assertUnsupportedVersion("{\"future\":" + future + ",\"version\":2}");
    }

    @Test
    void t57DamagedFutureVersionDocumentsAreInvalid() {
        List<String> documents = List.of(
                "{\"version\":2,\"future\":[1,2",
                "{\"version\":2,\"future\":{\"a\":1",
                "{\"version\":2,\"future\":\"\\x\"}",
                "{\"version\":2,\"future\":\"\\u00G1\"}",
                "{\"version\":2}{\"version\":2}",
                "{\"version\":2} trailing",
                "{\"version\":2,\"version\":2}"
        );

        for (String raw : documents) {
            assertInvalid(raw);
        }
    }

    @Test
    void t58UnpairedSurrogatesInFutureVersionAreInvalid() {
        char high = (char) 0xD800;
        char low = (char) 0xDC00;
        assertInvalid("{\"version\":2,\"future\":\"a" + high + "b\"}");
        assertInvalid("{\"version\":2,\"future\":\"a" + low + "b\"}");
        assertInvalid("{\"version\":2,\"future\":\"a\\uD800b\"}");
        assertInvalid("{\"version\":2,\"future\":\"a\\uDC00b\"}");

        String pair = new String(new char[] {(char) 0xD83D, (char) 0xDE00});
        assertUnsupportedVersion("{\"version\":2,\"future\":\"a" + pair + "b\"}");
        assertUnsupportedVersion(
                "{\"version\":2,\"future\":\"a\\uD83D\\uDE00b\"}");
    }

    @Test
    void t59VersionOneParsingRemainsStrict() {
        Path directory = mods("version-one-regression");
        String validEntry = entryJson(directory, "ok.jar", "ENABLED");

        ModStateSnapshot valid = assertValid(decode(documentWithEntry(validEntry)));
        assertEquals(Optional.of(ModEnabledState.ENABLED),
                valid.find(key(directory, "ok.jar")));
        assertValid(decode(VALID_EMPTY));

        assertInvalid(documentWithEntry(entryJson(directory, "bad\0.jar", "ENABLED")));
        assertInvalid(documentWithEntry(validEntry + "," + validEntry));
        assertInvalid("{\"version\":1,\"entries\":[],\"extra\":true}");

        String mixed = "{\"version\":1,\"entries\":["
                + validEntry + ","
                + entryJson(directory, "broken.jar", "BROKEN")
                + "]}";
        ModStateSnapshotCodec.Decoded decoded = decode(mixed);
        assertEquals(ModStateSnapshotCodec.Status.INVALID, decoded.status());
        assertTrue(decoded.snapshot().isEmpty());
        assertFalse(decoded.problems().isEmpty());
    }

    @Test
    void t60EncodingUsesDeterministicTwoLevelOrderingAndFieldOrder() {
        Path directoryA = mods("sort-directory-a");
        Path directoryB = mods("sort-directory-b");
        assertTrue(directoryA.toString().compareTo(directoryB.toString()) < 0);

        ModStateKey aZ = key(directoryA, "z.jar");
        ModStateKey aA = key(directoryA, "a.jar");
        ModStateKey aB = key(directoryA, "B.jar");
        ModStateKey bC = key(directoryB, "c.jar");
        ModStateKey bA = key(directoryB, "a.jar");

        Map<ModStateKey, ModEnabledState> states = new LinkedHashMap<>();
        states.put(bC, ModEnabledState.ENABLED);
        states.put(aZ, ModEnabledState.DISABLED);
        states.put(bA, ModEnabledState.DISABLED);
        states.put(aA, ModEnabledState.ENABLED);
        states.put(aB, ModEnabledState.DISABLED);
        String encoded = encode(ModStateSnapshot.of(states));

        int versionIndex = encoded.indexOf("\"version\"");
        int entriesIndex = encoded.indexOf("\"entries\"");
        assertTrue(versionIndex >= 0 && versionIndex < entriesIndex);

        JsonObject root = JsonParser.parseString(encoded).getAsJsonObject();
        JsonArray entries = root.getAsJsonArray("entries");
        List<String> actualOrder = new ArrayList<>();
        for (int index = 0; index < entries.size(); index++) {
            JsonObject entry = entries.get(index).getAsJsonObject();
            actualOrder.add(
                    entry.get("modsDirectory").getAsString()
                            + "|" + entry.get("baseFileName").getAsString());
        }
        assertEquals(List.of(
                directoryA + "|B.jar",
                directoryA + "|a.jar",
                directoryA + "|z.jar",
                directoryB + "|a.jar",
                directoryB + "|c.jar"
        ), actualOrder);

        int directoryIndex = encoded.indexOf("\"modsDirectory\"");
        int baseNameIndex = encoded.indexOf("\"baseFileName\"");
        int stateIndex = encoded.indexOf("\"state\"");
        assertTrue(directoryIndex >= 0
                && directoryIndex < baseNameIndex
                && baseNameIndex < stateIndex);
    }

    private Path mods(String name) {
        return temp.resolve("games").resolve(name).resolve("mods")
                .toAbsolutePath()
                .normalize();
    }

    private static ModStateKey key(Path directory, String baseFileName) {
        return ModStateKey.of(directory, baseFileName);
    }

    private static String jsonString(String value) {
        return GSON.toJson(value);
    }

    private static String entryJson(Path directory, String baseFileName, String state) {
        return "{\"modsDirectory\":" + jsonString(directory.toString())
                + ",\"baseFileName\":" + jsonString(baseFileName)
                + ",\"state\":" + jsonString(state) + "}";
    }

    private static String document(Path directory, String baseFileName, String state) {
        return documentWithEntry(entryJson(directory, baseFileName, state));
    }

    private static String documentWithEntry(String entry) {
        return "{\"version\":1,\"entries\":[" + entry + "]}";
    }

    private static String documentWithRawDirectory(
            String rawDirectory,
            String baseFileName,
            String state
    ) {
        return documentWithEntry(
                "{\"modsDirectory\":" + jsonString(rawDirectory)
                        + ",\"baseFileName\":" + jsonString(baseFileName)
                        + ",\"state\":" + jsonString(state) + "}");
    }

    private static String encode(ModStateSnapshot snapshot) {
        return ModStateSnapshotCodec.encode(snapshot);
    }

    private static ModStateSnapshotCodec.Decoded decode(String raw) {
        return ModStateSnapshotCodec.decode(raw);
    }

    private static ModStateSnapshot assertValid(ModStateSnapshotCodec.Decoded decoded) {
        assertEquals(ModStateSnapshotCodec.Status.VALID, decoded.status());
        assertTrue(decoded.snapshot().isPresent());
        assertTrue(decoded.problems().isEmpty());
        return decoded.snapshot().get();
    }

    private static void assertInvalid(String raw) {
        ModStateSnapshotCodec.Decoded decoded = decode(raw);
        assertEquals(ModStateSnapshotCodec.Status.INVALID, decoded.status());
        assertTrue(decoded.snapshot().isEmpty());
        assertFalse(decoded.problems().isEmpty());
    }

    private static void assertUnsupportedVersion(String raw) {
        ModStateSnapshotCodec.Decoded decoded = decode(raw);
        assertEquals(
                ModStateSnapshotCodec.Status.UNSUPPORTED_VERSION,
                decoded.status());
        assertTrue(decoded.snapshot().isEmpty());
        assertFalse(decoded.problems().isEmpty());
    }

    private static char[] rawControlCharacters() {
        return new char[] {'\0', '\t', '\n', '\r', '\u001f'};
    }

    private static LossyPathFixture lossyPathFixture() {
        Path original;
        Path reparsed;
        try {
            original = Path.of(URI.create("file:///tmp/caml-codec-%FF/mods"));
            reparsed = Path.of(original.toString());
        } catch (RuntimeException e) {
            if (isLinux()) {
                throw new AssertionError(
                        "Linux 环境应能构造包含非法 UTF-8 字节的路径", e);
            }
            Assumptions.assumeTrue(false,
                    "当前平台不支持构造包含非法 UTF-8 字节的路径: " + e.getMessage());
            throw new AssertionError(e);
        }
        if (!isLinux()
                && (original.equals(reparsed)
                        || !original.toString().equals(reparsed.toString()))) {
            Assumptions.assumeTrue(false,
                    "当前平台无法复现路径文本往返身份变化");
        }
        return new LossyPathFixture(original, reparsed);
    }

    private static boolean isLinux() {
        return System.getProperty("os.name", "")
                .toLowerCase(Locale.ROOT)
                .contains("linux");
    }

    private record LossyPathFixture(Path original, Path reparsed) {
    }
}
