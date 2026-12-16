package org.chs.camlauncher.backend.version;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionTest {

    @Test
    void parsesNumericVersionsAndStripsLeadingV() {
        assertEquals("1.2.3", Version.parse("1.2.3").orElseThrow().toString());
        assertEquals("1.2.3", Version.parse(" v1.2.3 ").orElseThrow().toString());
        assertEquals("1.2.3", Version.parse("V1.2.3").orElseThrow().toString());
        assertEquals("1", Version.parse("1").orElseThrow().toString());
    }

    @Test
    void rejectsValuesThatAreNotComparable() {
        assertTrue(Version.parse(null).isEmpty());
        assertTrue(Version.parse("").isEmpty());
        assertTrue(Version.parse("   ").isEmpty());
        assertTrue(Version.parse("v").isEmpty());
        assertTrue(Version.parse("dev").isEmpty());
        assertTrue(Version.parse("1.0.0-SNAPSHOT").isEmpty());
        assertTrue(Version.parse("1.0.0+build").isEmpty());
        assertTrue(Version.parse("1..2").isEmpty());
        assertTrue(Version.parse("1.0.0.0.0.0.0.0.0.0").isPresent(), "多点版本号合法");
    }

    @Test
    void comparesSegmentBySegmentNumerically() {
        assertTrue(version("1.10.0").compareTo(version("1.9.0")) > 0);
        assertTrue(version("1.9.0").compareTo(version("1.10.0")) < 0);
        assertEquals(0, version("1.2.3").compareTo(version("1.2.3")));
        assertTrue(version("2").compareTo(version("1.99.99")) > 0);
    }

    @Test
    void padsMissingSegmentsWithZero() {
        assertEquals(0, version("1.0").compareTo(version("1.0.0")));
        assertEquals(0, version("1").compareTo(version("1.0.0.0")));
        assertTrue(version("1.0.1").compareTo(version("1")) > 0);
    }

    @Test
    void handlesSegmentsWiderThanLong() {
        // 每段用 BigInteger，60 位数字不会溢出成负数。
        assertTrue(version("1.123456789012345678901234567890123456789012345678901234567890")
                .compareTo(version("1.9")) > 0);
        assertTrue(version("1.00000000000000000000000000000000000001")
                .compareTo(version("1")) > 0);
    }

    @Test
    void equalityFollowsComparisonNotRawText() {
        assertEquals(version("1.2"), version("1.02"));
        assertEquals(version("1.2").hashCode(), version("1.02").hashCode());
        assertNotEquals(version("1.2"), version("1.2.1"));
        assertNotEquals(version("1.20").hashCode(), version("1.2").hashCode());
    }

    @Test
    void keepsOriginalTextForDisplay() {
        assertEquals("1.02", version("1.02").toString());
        assertEquals("1.2.3", version("v1.2.3").toString());
    }

    private static Version version(String raw) {
        Optional<Version> parsed = Version.parse(raw);
        assertFalse(parsed.isEmpty(), "应当能解析：" + raw);
        return parsed.orElseThrow();
    }
}
