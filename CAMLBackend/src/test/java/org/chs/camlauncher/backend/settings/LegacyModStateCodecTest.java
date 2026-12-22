package org.chs.camlauncher.backend.settings;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyModStateCodecTest {
    @Test
    void t01MissingPropertyIsAbsentAndWritable() {
        LegacyModStateCodec.Decoded decoded = LegacyModStateCodec.decode(null);

        assertEquals(LegacyModStateCodec.Status.ABSENT, decoded.status());
        assertTrue(decoded.states().isEmpty());
        assertTrue(decoded.problems().isEmpty());

        String updated = LegacyModStateCodec.updateModState(
                null, "instance", null, "added.jar", true);
        LegacyModStateCodec.Decoded written = LegacyModStateCodec.decode(updated);
        assertEquals(LegacyModStateCodec.Status.VALID, written.status());
        assertEquals(List.of("added.jar"), written.states().get("instance"));
    }

    @Test
    void t02EmptyObjectIsValidAndWritable() {
        LegacyModStateCodec.Decoded decoded = LegacyModStateCodec.decode("{}");

        assertEquals(LegacyModStateCodec.Status.VALID, decoded.status());
        assertTrue(decoded.states().isEmpty());
        assertTrue(decoded.problems().isEmpty());

        String updated = LegacyModStateCodec.updateModState(
                "{}", "instance", null, "added.jar", true);
        assertEquals(LegacyModStateCodec.Status.VALID,
                LegacyModStateCodec.decode(updated).status());
    }

    @Test
    void t03MultipleValidInstancesRemainReadable() {
        LegacyModStateCodec.Decoded decoded = LegacyModStateCodec.decode(
                "{\"first\":[\"a.jar\"],\"second\":[\"b.jar\",\"c.jar\"],"
                        + "\"empty\":[],\"unknown-key\":[\"d.jar\"]}");

        assertEquals(LegacyModStateCodec.Status.VALID, decoded.status());
        assertEquals(List.of("a.jar"), decoded.states().get("first"));
        assertEquals(List.of("b.jar", "c.jar"), decoded.states().get("second"));
        assertEquals(List.of(), decoded.states().get("empty"));
        assertEquals(List.of("d.jar"), decoded.states().get("unknown-key"));
        assertEquals(List.of("first", "second", "empty", "unknown-key"),
                List.copyOf(decoded.states().keySet()));
    }

    @Test
    void t04EmptyOrBlankPropertyIsInvalidAndUnwritable() {
        for (String raw : List.of("", " ", " \t\n")) {
            LegacyModStateCodec.Decoded decoded = LegacyModStateCodec.decode(raw);

            assertEquals(LegacyModStateCodec.Status.INVALID, decoded.status());
            assertTrue(decoded.states().isEmpty());
            assertFalse(decoded.problems().isEmpty());
            assertUpdateRejected(raw);
        }
    }

    @Test
    void t05InvalidJsonIsInvalidAndUnwritable() {
        for (String raw : List.of("{not-json", "{\"instance\":[\"a.jar\"],", "not json")) {
            LegacyModStateCodec.Decoded decoded = LegacyModStateCodec.decode(raw);

            assertEquals(LegacyModStateCodec.Status.INVALID, decoded.status());
            assertTrue(decoded.states().isEmpty());
            assertFalse(decoded.problems().isEmpty());
            assertUpdateRejected(raw);
        }
    }

    @Test
    void t06TopLevelNullIsInvalidAndUnwritable() {
        LegacyModStateCodec.Decoded decoded = LegacyModStateCodec.decode("null");

        assertEquals(LegacyModStateCodec.Status.INVALID, decoded.status());
        assertTrue(decoded.states().isEmpty());
        assertFalse(decoded.problems().isEmpty());
        assertUpdateRejected("null");
    }

    @Test
    void t07TopLevelNonObjectValuesAreInvalidAndUnwritable() {
        for (String raw : List.of("[]", "[{}]", "123", "true", "false", "\"text\"")) {
            LegacyModStateCodec.Decoded decoded = LegacyModStateCodec.decode(raw);

            assertEquals(LegacyModStateCodec.Status.INVALID, decoded.status());
            assertTrue(decoded.states().isEmpty());
            assertFalse(decoded.problems().isEmpty());
            assertUpdateRejected(raw);
        }
    }

    @Test
    void t08NullInstanceValueIsPartialWithoutNpe() {
        String raw = "{\"bad\":null,\"good\":[\"keep.jar\"]}";
        LegacyModStateCodec.Decoded decoded = LegacyModStateCodec.decode(raw);

        assertEquals(LegacyModStateCodec.Status.PARTIAL, decoded.status());
        assertFalse(decoded.states().containsKey("bad"));
        assertEquals(List.of("keep.jar"), decoded.states().get("good"));
        assertFalse(decoded.problems().isEmpty());
        assertUpdateRejected(raw);
    }

    @Test
    void t09NonArrayInstanceValuesArePartialAndKeepOtherInstances() {
        for (String value : List.of("\"x.jar\"", "123", "true", "{\"nested\":[\"x.jar\"]}")) {
            String raw = "{\"bad\":" + value + ",\"good\":[\"keep.jar\"]}";
            LegacyModStateCodec.Decoded decoded = LegacyModStateCodec.decode(raw);

            assertEquals(LegacyModStateCodec.Status.PARTIAL, decoded.status());
            assertFalse(decoded.states().containsKey("bad"));
            assertEquals(List.of("keep.jar"), decoded.states().get("good"));
            assertFalse(decoded.problems().isEmpty());
            assertUpdateRejected(raw);
        }
    }

    @Test
    void t10NullArrayElementsArePartialAndKeepValidStrings() {
        String raw = "{\"instance\":[\"a.jar\",null,\"b.jar\"]}";
        LegacyModStateCodec.Decoded decoded = LegacyModStateCodec.decode(raw);

        assertEquals(LegacyModStateCodec.Status.PARTIAL, decoded.status());
        assertEquals(List.of("a.jar", "b.jar"), decoded.states().get("instance"));
        assertFalse(decoded.problems().isEmpty());
        assertUpdateRejected(raw);
    }

    @Test
    void t11NonStringArrayElementsAreNotConverted() {
        String raw = "{\"instance\":[\"a.jar\",1,true,{},[\"nested\"]]}";
        LegacyModStateCodec.Decoded decoded = LegacyModStateCodec.decode(raw);

        assertEquals(LegacyModStateCodec.Status.PARTIAL, decoded.status());
        assertEquals(List.of("a.jar"), decoded.states().get("instance"));
        assertFalse(decoded.problems().isEmpty());
        assertUpdateRejected(raw);
    }

    @Test
    void t12UnknownValidKeyIsPreservedOnWrite() {
        String raw = "{\"unknown-key\":[\"foo.jar\"],\"instance\":[\"old.jar\"]}";
        LegacyModStateCodec.Decoded decoded = LegacyModStateCodec.decode(raw);

        assertEquals(LegacyModStateCodec.Status.VALID, decoded.status());
        assertEquals(List.of("foo.jar"), decoded.states().get("unknown-key"));

        String updated = LegacyModStateCodec.updateModState(
                raw, "instance", "old.jar", "new.jar", true);
        LegacyModStateCodec.Decoded written = LegacyModStateCodec.decode(updated);
        assertEquals(LegacyModStateCodec.Status.VALID, written.status());
        assertEquals(List.of("foo.jar"), written.states().get("unknown-key"));
        assertEquals(List.of("new.jar"), written.states().get("instance"));
        assertEquals(List.of("unknown-key", "instance"),
                List.copyOf(written.states().keySet()));
    }

    @Test
    void t13DuplicateKeysArePartialAndUnwritable() {
        String raw = "{\"duplicate\":[\"a.jar\"],\"duplicate\":[\"b.jar\"],"
                + "\"other\":[\"keep.jar\"]}";
        LegacyModStateCodec.Decoded decoded = LegacyModStateCodec.decode(raw);

        assertEquals(LegacyModStateCodec.Status.PARTIAL, decoded.status());
        assertFalse(decoded.states().containsKey("duplicate"));
        assertEquals(List.of("keep.jar"), decoded.states().get("other"));
        assertFalse(decoded.problems().isEmpty());
        assertUpdateRejected(raw);
    }

    @Test
    void t14TrailingGarbageInvalidatesWholeProperty() {
        for (String raw : List.of(
                "{\"instance\":[\"a.jar\"]} trailing",
                "{\"instance\":[\"a.jar\"]}{}",
                "{\"instance\":[\"a.jar\"]}]")) {
            LegacyModStateCodec.Decoded decoded = LegacyModStateCodec.decode(raw);

            assertEquals(LegacyModStateCodec.Status.INVALID, decoded.status());
            assertTrue(decoded.states().isEmpty());
            assertFalse(decoded.problems().isEmpty());
            assertUpdateRejected(raw);
        }
    }

    @Test
    void t15DecodedCollectionsAreImmutable() {
        LegacyModStateCodec.Decoded valid =
                LegacyModStateCodec.decode("{\"instance\":[\"a.jar\"]}");
        assertThrows(UnsupportedOperationException.class,
                () -> valid.states().put("other", List.of("b.jar")));
        assertThrows(UnsupportedOperationException.class,
                () -> valid.states().get("instance").add("b.jar"));

        LegacyModStateCodec.Decoded partial = LegacyModStateCodec.decode("{\"bad\":null}");
        assertThrows(UnsupportedOperationException.class,
                () -> partial.problems().add("another problem"));
    }

    private static void assertUpdateRejected(String raw) {
        assertThrows(LegacyModStateCodec.InvalidStateException.class,
                () -> LegacyModStateCodec.updateModState(
                        raw, "instance", null, "new.jar", true));
    }
}
