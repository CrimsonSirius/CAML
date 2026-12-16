package org.chs.camlauncher.backend.version;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionOrderTest {

    @Test
    void numericDottedComparesValuesAndPadsMissingSegments() {
        assertTrue(VersionOrder.NUMERIC_DOTTED.compare("1.9", "1.10") < 0);
        assertTrue(VersionOrder.NUMERIC_DOTTED.compare("47.4.27", "47.4.26") > 0);
        assertEquals(0, VersionOrder.NUMERIC_DOTTED.compare("1.20", "1.20.0"));
        assertEquals(0, VersionOrder.NUMERIC_DOTTED.compare("v1.2.3", "1.02.3"));
        assertEquals(0, VersionOrder.NUMERIC_DOTTED.compare("v 1.2.3", "1.2.3"));
        assertTrue(VersionOrder.NUMERIC_DOTTED.compare("21.0.2+13", "21.0.2+9") > 0);
    }

    @Test
    void numericDottedHandlesWideSegmentsAndNulls() {
        String wide = "1.123456789012345678901234567890123456789012345678901234567890";
        assertTrue(VersionOrder.NUMERIC_DOTTED.compare(wide, "1.9") > 0);
        assertTrue(VersionOrder.NUMERIC_DOTTED.compare(null, "1.0") < 0);
        assertTrue(VersionOrder.NUMERIC_DOTTED.compare("   ", "1.0") < 0);
        assertEquals(0, VersionOrder.NUMERIC_DOTTED.compare(null, ""));
    }

    @Test
    void semverOrdersPrereleasesBelowMatchingRelease() {
        assertTrue(VersionOrder.SEMVER.compare("1.20.5", "1.20.5-rc1") > 0);
        assertTrue(VersionOrder.SEMVER.compare("1.20.5-rc1", "1.20.5-pre2") > 0);
        assertTrue(VersionOrder.SEMVER.compare("1.20.5-pre2", "1.20.5-pre1") > 0);
        assertTrue(VersionOrder.SEMVER.compare("1.20.5-pre1", "1.20.5-pre") > 0);
        assertTrue(VersionOrder.SEMVER.compare("1.20", "1.20-pre") > 0);
        assertTrue(VersionOrder.SEMVER.compare("1.20", "1.20.5") < 0);
        assertTrue(VersionOrder.SEMVER.compare("1.20.5", "1.20-pre") > 0);
    }

    @Test
    void semverHandlesLoaderSnapshotsAndWideSegments() {
        assertTrue(VersionOrder.SEMVER.compare("0.29.2", "0.29.2-beta.5") > 0);
        assertTrue(VersionOrder.SEMVER.compare("0.20.0-beta.9", "0.20.0-beta.10") < 0);
        assertTrue(VersionOrder.SEMVER.compare("0.30.0", "0.9.0") > 0);
        assertTrue(VersionOrder.SEMVER.compare("1.0-1", "1.0-alpha") < 0);
        assertTrue(VersionOrder.SEMVER.compare("1.0-alpha", "1.0-alpha.1") < 0);
        assertTrue(VersionOrder.SEMVER.compare("1.0-alpha.1", "1.0-alpha.beta") < 0);
        assertTrue(VersionOrder.SEMVER.compare("24w14b", "24w14a") > 0);
        assertTrue(VersionOrder.SEMVER.compare("HD_U_I10", "HD_U_I9") > 0);
        assertEquals(0, VersionOrder.SEMVER.compare("1.0.0-RC1", "1.0.0-rc1"));
        assertEquals(0, VersionOrder.SEMVER.compare("1.20", "1.20.0"));
        assertTrue(VersionOrder.SEMVER.compare(
                "1.123456789012345678901234567890123456789012345678901234567890", "1.9") > 0);
    }

    @Test
    void semverComparatorIsTransitiveAndTotal() {
        assertTrue(VersionOrder.SEMVER.compare("1.20", "1.20.5") < 0);
        assertTrue(VersionOrder.SEMVER.compare("1.20", "1.20-pre") > 0);
        assertTrue(VersionOrder.SEMVER.compare("1.20.5", "1.20-pre") > 0);

        List<String> versions = new ArrayList<>(List.of("1.20-pre", "1.20.5", "1.20"));
        versions.sort(VersionOrder.SEMVER.reversed());
        assertEquals(List.of("1.20.5", "1.20", "1.20-pre"), versions);
    }
}
