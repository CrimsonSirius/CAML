package org.chs.camlauncher.backend.loader.optifine;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptiFineModFileNamesTest {
    @Test
    void recognizesOfficialReleasePreviewAndInstallerMavenNames() {
        assertMatch("OptiFine_1.19.4_HD_U_I3.jar",
                OptiFineModFileNames.Kind.OFFICIAL, false, true);
        assertMatch("preview_OptiFine_1.20.1_HD_U_I6_pre1.jar",
                OptiFineModFileNames.Kind.PREVIEW, false, true);
        assertMatch("OptiFine-1.20.1_HD_U_I6.jar",
                OptiFineModFileNames.Kind.MAVEN, false, true);
        assertMatch("OptiFine-1.20.1_HD_U_I6_pre1.jar",
                OptiFineModFileNames.Kind.MAVEN, false, true);
    }

    @Test
    void recognizesDisabledOptiFineFilesWithoutTreatingThemAsActive() {
        assertMatch("OptiFine_1.19.4_HD_U_I3.jar.disabled",
                OptiFineModFileNames.Kind.OFFICIAL, true, false);
        assertMatch("preview_OptiFine_1.20.1_HD_U_I6_pre1.jar.disabled",
                OptiFineModFileNames.Kind.PREVIEW, true, false);
        assertMatch("OptiFine-1.20.1_HD_U_I6.jar.disabled",
                OptiFineModFileNames.Kind.MAVEN, true, false);
    }

    @Test
    void rejectsSimilarNamesThatAreNotOptiFineMods() {
        for (String name : new String[]{
                "OptiFineHelper.jar",
                "OptiFine.jar",
                "preview_OptiFine.jar",
                "OptiFineHelper.jar.disabled",
                "OptiFine-1.20.1.jar",
                "OptiFine_1.20.1.jar",
                "OptiFine_1.20.1_HD.jar",
                "other-forge-installer.jar"
        }) {
            OptiFineModFileNames.Match match = OptiFineModFileNames.match(name);
            assertEquals(OptiFineModFileNames.Kind.NONE, match.kind(), name);
            assertFalse(match.recognized(), name);
            assertFalse(match.active(), name);
        }
        assertFalse(OptiFineModFileNames.match(null).recognized());
        assertFalse(OptiFineModFileNames.match("  ").recognized());
    }

    @Test
    void matchingIsCaseInsensitive() {
        assertMatch("optifine-1.20.1_hd_u_i6.JAR",
                OptiFineModFileNames.Kind.MAVEN, false, true);
        assertMatch("PREVIEW_OPTIFINE_1.20.1_HD_U_I6_PRE1.JAR",
                OptiFineModFileNames.Kind.PREVIEW, false, true);
        assertMatch("OPTIFINE_1.19.4_HD_U_I3.JAR.DISABLED",
                OptiFineModFileNames.Kind.OFFICIAL, true, false);
    }

    private static void assertMatch(String name, OptiFineModFileNames.Kind kind,
            boolean disabled, boolean active) {
        OptiFineModFileNames.Match match = OptiFineModFileNames.match(name);
        assertEquals(kind, match.kind(), name);
        assertEquals(disabled, match.disabled(), name);
        assertTrue(match.recognized(), name);
        assertEquals(active, match.active(), name);
        assertEquals(active, OptiFineModFileNames.isActiveOptiFineMod(name), name);
    }
}
