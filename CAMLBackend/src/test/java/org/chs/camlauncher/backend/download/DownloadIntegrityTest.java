package org.chs.camlauncher.backend.download;

import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadIntegrityTest {
    @TempDir
    Path directory;

    @Test
    void sha1TakesPrecedenceOverMd5() throws Exception {
        byte[] content = "content".getBytes(StandardCharsets.UTF_8);
        DownloadIntegrity integrity = DownloadIntegrity.of(
                HashVerifier.sha1(content), "wrong-md5");

        assertTrue(integrity.hasSha1());
        assertTrue(integrity.hasMd5());
        assertNull(integrity.validator("file.jar"));
        assertEquals(integrity.sha1(), integrity.downloadItem(
                "file.jar", java.util.List.of(java.net.URI.create("https://example.invalid/a")),
                directory.resolve("a.jar"), content.length, java.util.Map.of()).sha1());
    }

    @Test
    void md5FallsBackWhenSha1IsMissing() throws Exception {
        byte[] content = "content".getBytes(StandardCharsets.UTF_8);
        Path file = directory.resolve("file.jar");
        Files.write(file, content);
        DownloadIntegrity valid = DownloadIntegrity.of(null, HashVerifier.md5(content));
        DownloadIntegrity invalid = DownloadIntegrity.of("", HashVerifier.md5("other".getBytes(
                StandardCharsets.UTF_8)));

        assertNotNull(valid.validator("file.jar"));
        valid.validator("file.jar").validate(file);
        DownloadValidator validator = invalid.validator("file.jar");
        assertThrows(IOException.class, () -> validator.validate(file));
    }

    @Test
    void reportsWhenNoContentHashExists() {
        DownloadIntegrity integrity = DownloadIntegrity.of(" ", null);

        assertFalse(integrity.hasAny());
        assertNull(integrity.validator("file.jar"));
    }
}
