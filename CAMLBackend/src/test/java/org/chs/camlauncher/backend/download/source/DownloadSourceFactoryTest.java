package org.chs.camlauncher.backend.download.source;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DownloadSourceFactoryTest {
    @Test
    void normalizesValidCustomApiWhitespaceAndOneTrailingSlash() {
        assertEquals("", DownloadSourceFactory.normalizeCustomApi(null));
        assertEquals("", DownloadSourceFactory.normalizeCustomApi("   "));
        assertEquals("https://mirror.example",
                DownloadSourceFactory.normalizeCustomApi("  https://mirror.example/  "));
        assertEquals("https://mirror.example",
                DownloadSourceFactory.normalizeCustomApi("https://mirror.example"));
        assertEquals("https://mirror.example/",
                DownloadSourceFactory.normalizeCustomApi("https://mirror.example//"));
    }

    @Test
    void keepsInvalidCustomApiExceptWhitespaceTrim() {
        assertEquals("not a url/",
                DownloadSourceFactory.normalizeCustomApi("  not a url/  "));
        assertEquals("ftp://mirror.example/",
                DownloadSourceFactory.normalizeCustomApi("ftp://mirror.example/"));
    }
}
