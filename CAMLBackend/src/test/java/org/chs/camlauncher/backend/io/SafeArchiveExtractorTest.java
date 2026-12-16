package org.chs.camlauncher.backend.io;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SafeArchiveExtractorTest {
    @TempDir
    Path directory;

    @Test
    void extractsPrefixesIntoSharedTarget() throws Exception {
        Path archive = zip(Map.of(
                "overrides/config/a.txt", "one",
                "client-overrides/mods/b.jar", "two",
                "other/ignored.txt", "ignored"));
        Path output = directory.resolve("out");

        SafeArchiveExtractor.extractPrefixes(archive, output,
                List.of("overrides/", "client-overrides/"),
                new ArchiveExtractionGuard(), new DownloadCancellationToken());

        assertEquals("one", Files.readString(output.resolve("config/a.txt")));
        assertEquals("two", Files.readString(output.resolve("mods/b.jar")));
        assertFalse(Files.exists(output.resolve("other/ignored.txt")));
    }

    @Test
    void rejectsDuplicateResolvedTargets() throws Exception {
        Path archive = zip(Map.of(
                "overrides/config/a.txt", "one",
                "client-overrides/config/a.txt", "two"));

        assertThrows(IOException.class, () -> SafeArchiveExtractor.extractPrefixes(
                archive, directory.resolve("out"),
                List.of("overrides/", "client-overrides/"),
                new ArchiveExtractionGuard(), new DownloadCancellationToken()));
    }

    @Test
    void rejectsBackslashTraversal() throws Exception {
        Path archive = zip(Map.of("..\\evil.txt", "escape"));

        assertThrows(IllegalArgumentException.class, () -> SafeArchiveExtractor.extractAll(
                archive, directory.resolve("out"),
                new ArchiveExtractionGuard(), new DownloadCancellationToken()));
        assertFalse(Files.exists(directory.resolve("evil.txt")));
    }

    private Path zip(Map<String, String> entries) throws IOException {
        Path archive = directory.resolve("archive-" + System.nanoTime() + ".zip");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        Files.write(archive, output.toByteArray());
        return archive;
    }
}
