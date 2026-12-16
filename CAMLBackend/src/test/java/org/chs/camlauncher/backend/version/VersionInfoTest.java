package org.chs.camlauncher.backend.version;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionInfoTest {

    @Test
    void bundlesNumericVersion() {
        assertEquals("1.2.3", VersionInfo.Resolution.normalize("1.2.3"));
        assertEquals("1", VersionInfo.Resolution.normalize("1"));
        assertEquals("0.0.1", VersionInfo.Resolution.normalize("0.0.1"));
    }

    @Test
    void stripsLeadingV() {
        assertEquals("1.2.3", VersionInfo.Resolution.normalize("v1.2.3"));
        assertEquals("1.2.3", VersionInfo.Resolution.normalize("V1.2.3"));
        assertEquals("1.2.3", VersionInfo.Resolution.normalize("  v1.2.3  "));
    }

    @Test
    void treatsBlankAsMissing() {
        assertNull(VersionInfo.Resolution.normalize(null));
        assertNull(VersionInfo.Resolution.normalize(""));
        assertNull(VersionInfo.Resolution.normalize("   "));
        assertNull(VersionInfo.Resolution.normalize("v"));
    }

    @Test
    void rejectsIllegalValues() {
        assertNull(VersionInfo.Resolution.normalize("1.0.0-SNAPSHOT"));
        assertNull(VersionInfo.Resolution.normalize("1.0.0-1"));
        assertNull(VersionInfo.Resolution.normalize("1.0.0+build"));
        assertNull(VersionInfo.Resolution.normalize("abc"));
        assertNull(VersionInfo.Resolution.normalize("1..2"));
    }

    @Test
    void acceptsDevAsExplicitValue() {
        assertEquals("dev", VersionInfo.Resolution.normalize("dev"));
    }

    @Test
    void systemPropertyWinsOverBundled() {
        VersionInfo.Resolution resolution = VersionInfo.Resolution.of("9.9.9", "1.2.3");
        assertEquals("9.9.9", resolution.version());
        assertEquals(VersionInfo.Source.SYSTEM_PROPERTY, resolution.source());
    }

    @Test
    void bundledUsedWhenPropertyMissing() {
        VersionInfo.Resolution resolution = VersionInfo.Resolution.of(null, "1.2.3");
        assertEquals("1.2.3", resolution.version());
        assertEquals(VersionInfo.Source.BUNDLED, resolution.source());
    }

    @Test
    void illegalPropertyFallsThroughToBundled() {
        VersionInfo.Resolution resolution = VersionInfo.Resolution.of("not-a-version", "1.2.3");
        assertEquals("1.2.3", resolution.version());
        assertEquals(VersionInfo.Source.BUNDLED, resolution.source());
    }

    @Test
    void fallsBackToDevWhenBothMissing() {
        VersionInfo.Resolution resolution = VersionInfo.Resolution.of(null, null);
        assertEquals(VersionInfo.FALLBACK_VERSION, resolution.version());
        assertEquals(VersionInfo.Source.FALLBACK, resolution.source());

        VersionInfo.Resolution blank = VersionInfo.Resolution.of("  ", "v");
        assertEquals(VersionInfo.FALLBACK_VERSION, blank.version());
        assertEquals(VersionInfo.Source.FALLBACK, blank.source());
    }

    @Test
    void exposesConsistentVersionAndUserAgent() {
        String version = VersionInfo.version();
        assertFalse(version.isBlank(), "版本号不能为空");
        assertEquals(VersionInfo.USER_AGENT_PREFIX + version, VersionInfo.userAgent());
        assertTrue(VersionInfo.userAgent().startsWith("CAML/"));
    }

    @Test
    void bundledResourceIsReadableInClasspathLayout() {
        assertTrue(
                BuildProperties.readVersion().isPresent(),
                "构建期必须生成 " + BuildProperties.resourceName());
    }
}
