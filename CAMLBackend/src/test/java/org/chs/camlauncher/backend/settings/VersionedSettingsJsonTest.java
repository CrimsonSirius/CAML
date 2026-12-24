package org.chs.camlauncher.backend.settings;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

class VersionedSettingsJsonTest {
    @Test
    void t01CurrentVersionOneIsReturned() throws IOException {
        assertEquals("1", VersionedSettingsJson.readPositiveVersion(
                "{\"version\":1,\"entries\":[]}"));
    }

    @Test
    void t02FutureVersionsReturnExactLexeme() throws IOException {
        assertEquals("2", VersionedSettingsJson.readPositiveVersion(
                "{\"version\":2}"));
        assertEquals("99", VersionedSettingsJson.readPositiveVersion(
                "{\"version\":99,\"future\":true}"));
    }

    @Test
    void t03VersionAtEndIsRecognized() throws IOException {
        assertEquals("1", VersionedSettingsJson.readPositiveVersion(
                "{\"entries\":[],\"version\":1}"));
        assertEquals("2", VersionedSettingsJson.readPositiveVersion(
                "{\"future\":[1,2],\"version\":2}"));
    }

    @Test
    void t04VersionAboveIntegerMaxValueKeepsRawText() throws IOException {
        assertEquals("2147483648", VersionedSettingsJson.readPositiveVersion(
                "{\"version\":2147483648}"));
    }

    @Test
    void t05VersionAboveLongMaxValueKeepsRawText() throws IOException {
        assertEquals("9223372036854775808", VersionedSettingsJson.readPositiveVersion(
                "{\"version\":9223372036854775808}"));
        assertEquals("999999999999999999999999999",
                VersionedSettingsJson.readPositiveVersion(
                        "{\"version\":999999999999999999999999999}"));
    }

    @Test
    void t06NonObjectRootIsRejected() {
        for (String raw : List.of(
                "[]", "123", "\"text\"", "true", "false", "null")) {
            assertRejected(raw);
        }
    }

    @Test
    void t07MissingVersionIsRejected() {
        for (String raw : List.of(
                "{}", "{\"entries\":[]}", "{\"versionless\":1}")) {
            assertRejected(raw);
        }
    }

    @Test
    void t08DuplicateVersionIsRejectedEvenWithSameValue() {
        for (String raw : List.of(
                "{\"version\":1,\"version\":1}",
                "{\"version\":2,\"version\":2}",
                "{\"version\":1,\"entries\":[],\"version\":1}")) {
            assertRejected(raw);
        }
    }

    @Test
    void t09DuplicateOtherRootFieldIsRejected() {
        for (String raw : List.of(
                "{\"version\":1,\"entries\":[],\"entries\":[]}",
                "{\"version\":2,\"future\":1,\"future\":2}")) {
            assertRejected(raw);
        }
    }

    @Test
    void t10NonNumberVersionTypesAreRejected() {
        for (String raw : List.of(
                "{\"version\":\"1\"}",
                "{\"version\":true}",
                "{\"version\":false}",
                "{\"version\":null}",
                "{\"version\":{}}",
                "{\"version\":[]}")) {
            assertRejected(raw);
        }
    }

    @Test
    void t11ZeroNegativeFractionAndExponentVersionsAreRejected() {
        for (String raw : List.of(
                "{\"version\":0}",
                "{\"version\":-1}",
                "{\"version\":-0}",
                "{\"version\":1.0}",
                "{\"version\":1e0}",
                "{\"version\":1E2}")) {
            assertRejected(raw);
        }
    }

    @Test
    void t12TruncatedObjectsAndArraysAreRejected() {
        for (String raw : List.of(
                "{\"version\":1",
                "{\"version\":1,\"entries\":[1,2",
                "{\"version\":2,\"future\":{\"a\":1")) {
            assertRejected(raw);
        }
    }

    @Test
    void t13SecondDocumentAndTrailingGarbageAreRejected() {
        for (String raw : List.of(
                "{\"version\":1}{\"version\":1}",
                "{\"version\":1} trailing",
                "{\"version\":2} 123",
                "{\"version\":2},\n")) {
            assertRejected(raw);
        }
    }

    @Test
    void t14RawControlCharactersInUnknownNamesAndValuesAreRejected() {
        for (char control : rawControlCharacters()) {
            assertRejected("{\"version\":2,\"a" + control + "b\":1}");
            assertRejected("{\"version\":2,\"future\":\"a" + control + "b\"}");
        }
    }

    @Test
    void t15EscapedControlCharactersAreAccepted() throws IOException {
        for (String escape : List.of("\\n", "\\r", "\\t", "\\u0000", "\\u001f")) {
            assertEquals("2", VersionedSettingsJson.readPositiveVersion(
                    "{\"version\":2,\"future\":\"a" + escape + "b\"}"));
            assertEquals("2", VersionedSettingsJson.readPositiveVersion(
                    "{\"version\":2,\"a" + escape + "b\":1}"));
        }
    }

    @Test
    void t16RawUnpairedSurrogatesAreRejected() {
        char high = (char) 0xD800;
        char low = (char) 0xDC00;
        assertRejected("{\"version\":2,\"future\":\"a" + high + "b\"}");
        assertRejected("{\"version\":2,\"future\":\"a" + low + "b\"}");
    }

    @Test
    void t17EscapedUnpairedSurrogatesAreRejected() {
        assertRejected("{\"version\":2,\"future\":\"a\\uD800b\"}");
        assertRejected("{\"version\":2,\"future\":\"a\\uDC00b\"}");
    }

    @Test
    void t18ValidEmojiAndEscapedSurrogatePairAreAccepted() throws IOException {
        String pair = new String(new char[] {(char) 0xD83D, (char) 0xDE00});
        assertEquals("2", VersionedSettingsJson.readPositiveVersion(
                "{\"version\":2,\"future\":\"a" + pair + "b\"}"));
        assertEquals("2", VersionedSettingsJson.readPositiveVersion(
                "{\"version\":2,\"future\":\"a\\uD83D\\uDE00b\"}"));
    }

    @Test
    void t19ComplexNestedUnknownValuesAreFullyConsumed() throws IOException {
        String future = "{\"object\":{\"nested\":[1,2,{\"deep\":true}]},"
                + "\"array\":[null,false,\"text\",1.5],"
                + "\"flag\":true,\"nothing\":null}";

        assertEquals("2", VersionedSettingsJson.readPositiveVersion(
                "{\"version\":2,\"future\":" + future + "}"));
        assertEquals("2", VersionedSettingsJson.readPositiveVersion(
                "{\"future\":" + future + ",\"version\":2}"));
    }

    @Test
    void t20InvalidUnicodeEscapesAreRejected() {
        for (String raw : List.of(
                "{\"version\":2,\"future\":\"\\x\"}",
                "{\"version\":2,\"future\":\"\\u00G1\"}",
                "{\"version\":2,\"future\":\"\\uD83\"}")) {
            assertRejected(raw);
        }
    }

    @Test
    void t21CommentsTrailingCommasAndSingleQuotesAreRejected() {
        for (String raw : List.of(
                "{\"version\":1,/*comment*/\"entries\":[]}",
                "{\"version\":1,\"entries\":[],}",
                "{\"version\":1,\"entries\":[,]}",
                "{'version':1,'entries':[]}")) {
            assertRejected(raw);
        }
    }

    @Test
    void t22DamageAfterVersionDoesNotReturnEarly() {
        for (String raw : List.of(
                "{\"version\":2,\"future\":[1,2",
                "{\"version\":2,\"future\":{\"a\":1",
                "{\"version\":2,\"future\":\"\\x\"}",
                "{\"version\":2,\"future\":\"a" + (char) 0x0001 + "b\"}",
                "{\"version\":2,\"future\":1} trailing")) {
            assertRejected(raw);
        }
    }

    private static void assertRejected(String raw) {
        try {
            VersionedSettingsJson.readPositiveVersion(raw);
            fail("应拒绝输入: " + raw);
        } catch (IOException | VersionedSettingsJson.InvalidDocumentException expected) {
        }
    }

    private static char[] rawControlCharacters() {
        return new char[] {'\0', '\t', '\n', '\r', '\u001f'};
    }
}
