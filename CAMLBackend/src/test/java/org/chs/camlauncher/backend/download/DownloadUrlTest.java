package org.chs.camlauncher.backend.download;

import org.junit.jupiter.api.Test;

import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class DownloadUrlTest {
    @Test
    void extractsFileNameWithoutQueryOrFragment() {
        assertEquals("client.jar", DownloadUrl.fileName(
                "https://example.com/path/client.jar?token=abc#section"));
        assertNull(DownloadUrl.fileName("https://example.com/path/"));
    }

    @Test
    void resolvesRelativeAgainstBase() {
        assertEquals(
                "https://resources.download.minecraft.net/aa/abcdef",
                DownloadUrl.resolve(
                        URI.create("https://resources.download.minecraft.net"),
                        "aa/abcdef"
                ).toString()
        );
    }

    @Test
    void rewritesOnlyMatchingOriginAndPathBoundary() {
        URI prefix = URI.create("https://libraries.minecraft.net");
        assertEquals(
                "https://mirror.example/libraries/com/a.jar?x=1",
                DownloadUrl.rewritePrefix(
                        URI.create("https://libraries.minecraft.net/com/a.jar?x=1"),
                        prefix,
                        "https://mirror.example/libraries"
                ).toString()
        );
        assertNull(DownloadUrl.rewritePrefix(
                URI.create("https://libraries.minecraft.net.evil/com/a.jar"),
                prefix,
                "https://mirror.example/libraries"
        ));
        assertNull(DownloadUrl.rewritePrefix(
                URI.create("https://maven.neoforged.net/releases-evil/a.jar"),
                URI.create("https://maven.neoforged.net/releases"),
                "https://mirror.example/maven"
        ));
    }
}
