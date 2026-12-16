package org.chs.camlauncher.backend.auth;

import org.chs.camlauncher.backend.auth.yggdrasil.YggdrasilProfile;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UuidCodecTest {
    private static final String CANONICAL = "2c1f0b1d4c364f6c8c19ad0b9f77f0a1";
    private static final String DASHED = "2C1F0B1D-4C36-4F6C-8C19-AD0B9F77F0A1";

    @Test
    void canonicalizesProfileIdsAndUuids() {
        assertEquals(CANONICAL, UuidCodec.canonical(" " + DASHED + " "));
        assertEquals(CANONICAL, UuidCodec.canonicalOrNull(DASHED));
        assertEquals("", UuidCodec.canonical(null));
        assertNull(UuidCodec.canonicalOrNull("not-a-profile"));
    }

    @Test
    void convertsProfileIdToUuid() {
        UUID expected = UUID.fromString("2c1f0b1d-4c36-4f6c-8c19-ad0b9f77f0a1");
        assertEquals(expected, UuidCodec.toUuid(CANONICAL));
        assertEquals(expected, UuidCodec.toUuid(DASHED));
        assertThrows(IllegalArgumentException.class, () -> UuidCodec.toUuid(""));
    }

    @Test
    void comparesProfileIdsIgnoringCaseAndHyphens() {
        assertTrue(UuidCodec.sameId(CANONICAL, DASHED));
        assertTrue(new YggdrasilProfile(CANONICAL, "Steve").sameId(DASHED));
        assertFalse(UuidCodec.sameId(CANONICAL, null));
        assertFalse(UuidCodec.sameId(CANONICAL, " "));
        assertFalse(UuidCodec.sameId(CANONICAL, "ffffffffffffffffffffffffffffffff"));
    }
}
