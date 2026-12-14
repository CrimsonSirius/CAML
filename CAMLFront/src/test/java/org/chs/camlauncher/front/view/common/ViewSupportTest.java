package org.chs.camlauncher.front.view.common;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ViewSupportTest {
    @Test
    void formatsBytesWithOneCanonicalScale() {
        assertEquals("512 B", ViewSupport.formatBytes(512));
        assertEquals("1.0 KB", ViewSupport.formatBytes(1024));
        assertEquals("100 KB", ViewSupport.formatBytes(100 * 1024L));
        assertEquals("1.0 GB", ViewSupport.formatBytes(1024L * 1024L * 1024L));
    }

    @Test
    void versionLabelFallsBackToQuestionMark() {
        assertEquals("?", ViewSupport.versionLabel(null));
        assertEquals("?", ViewSupport.versionLabel(" "));
        assertEquals("1.21.4", ViewSupport.versionLabel("1.21.4"));
    }

    @Test
    void pathTextHandlesNull() {
        assertEquals("", ViewSupport.pathText(null));
        Path path = Path.of("games", ".minecraft");
        assertEquals(path.toString(), ViewSupport.pathText(path));
    }
}
