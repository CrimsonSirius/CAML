package org.chs.camlauncher.backend.download;

import org.junit.jupiter.api.Test;

import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DownloadUriLogFormatterTest {
    @Test
    void removesUserInfoQueryAndFragment() {
        assertEquals(
                "https://mirror.example:8443/root/client.jar",
                DownloadUriLogFormatter.format(URI.create(
                        "https://user:secret@mirror.example:8443/root/client.jar"
                                + "?token=TEST_MARKER#fragment"))
        );
        assertEquals(
                "http://127.0.0.1:1234/log",
                DownloadUriLogFormatter.format(
                        "http://127.0.0.1:1234/log?token=TEST_MARKER")
        );
        assertEquals(
                "http://[::1]:8080/path",
                DownloadUriLogFormatter.format(
                        URI.create("http://[::1]:8080/path?token=TEST_MARKER"))
        );
        assertEquals(
                "//127.0.0.1/bad link",
                DownloadUriLogFormatter.format(
                        "//user:USER_MARKER@127.0.0.1/bad link?token=REDIRECT_MARKER")
        );
        assertEquals(
                "//127.0.0.1:8080/path",
                DownloadUriLogFormatter.format(
                        URI.create("//user:secret@127.0.0.1:8080/path?token=TEST_MARKER"))
        );
    }

    @Test
    void handlesRelativeAndMalformedValues() {
        assertEquals(
                "/relative/path",
                DownloadUriLogFormatter.format(URI.create("/relative/path?token=secret#tail"))
        );
        assertEquals("not a uri", DownloadUriLogFormatter.format("not a uri?token=secret"));
        assertEquals("", DownloadUriLogFormatter.format((URI) null));
        assertEquals("", DownloadUriLogFormatter.format((String) null));
        assertEquals("", DownloadUriLogFormatter.format("   "));
    }
}
