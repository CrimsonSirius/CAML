package org.chs.camlauncher.front.viewmodel.download;

import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ContentInstallTargetTest {
    @Test
    void rejectsBlankInstanceIds(@TempDir Path gameDirectory) {
        String[] blanks = {" ", "\t", "\u3000", "\u2003"};
        for (String blank : blanks) {
            assertThrows(IllegalArgumentException.class,
                    () -> new ContentInstallTarget(
                            gameDirectory, blank, VersionIsolationMode.NONE),
                    "空白实例名应被拒绝: " + blank.codePoints()
                            .mapToObj(codePoint -> String.format("U+%04X", codePoint))
                            .toList());
        }
    }

    @Test
    void normalizesDirectoryAndTrimsInstanceId(@TempDir Path gameDirectory) {
        ContentInstallTarget target = new ContentInstallTarget(
                gameDirectory.resolve("."), "  pack-a  ", VersionIsolationMode.FULL);

        assertEquals(gameDirectory.toAbsolutePath().normalize(), target.gameDirectory());
        assertEquals("pack-a", target.instanceId());
        assertEquals(VersionIsolationMode.FULL, target.isolationMode());
    }
}
