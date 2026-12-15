package org.chs.camlauncher.backend.io;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AtomicFilesTest {
    @TempDir
    Path root;

    @Test
    void replaceMovesSourceOverExistingTarget() throws Exception {
        Path source = root.resolve("source.tmp");
        Path target = root.resolve("nested/dir/target.txt");
        Files.writeString(source, "new", StandardCharsets.UTF_8);
        Files.createDirectories(target.getParent());
        Files.writeString(target, "old", StandardCharsets.UTF_8);

        AtomicFiles.replace(source, target);

        assertEquals("new", Files.readString(target));
        assertFalse(Files.exists(source));
    }

    @Test
    void createOnlyRejectsExistingTargetWithoutOverwritingIt() throws Exception {
        Path source = root.resolve("source.tmp");
        Path target = root.resolve("target.txt");
        Files.writeString(source, "new", StandardCharsets.UTF_8);
        Files.writeString(target, "old", StandardCharsets.UTF_8);

        assertThrows(FileAlreadyExistsException.class, () -> AtomicFiles.createOnly(source, target));

        assertEquals("old", Files.readString(target));
        assertTrue(Files.exists(source));
    }

    @Test
    void createOnlyMovesWhenTargetIsMissing() throws Exception {
        Path source = root.resolve("source.tmp");
        Path target = root.resolve("nested/target.txt");
        Files.writeString(source, "created", StandardCharsets.UTF_8);

        AtomicFiles.createOnly(source, target);

        assertEquals("created", Files.readString(target));
        assertFalse(Files.exists(source));
    }

    @Test
    void writeStringAndBytesReplaceContentAndCleanTemporaryFiles() throws Exception {
        Path directory = root.resolve("files");
        Path text = directory.resolve("text.txt");
        Path bytes = directory.resolve("bytes.bin");
        Files.createDirectories(directory);
        Files.writeString(text, "old", StandardCharsets.UTF_8);
        Files.write(bytes, new byte[]{1});

        AtomicFiles.writeString(text, "new");
        AtomicFiles.writeBytes(bytes, new byte[]{2, 3});

        assertEquals("new", Files.readString(text));
        assertEquals(2, Files.readAllBytes(bytes).length);
        assertNoTemporaryFiles(directory);
    }

    @Test
    void copyReplacingCopiesAndCleansTemporaryFiles() throws Exception {
        Path source = root.resolve("source.bin");
        Path directory = root.resolve("copied");
        Path target = directory.resolve("target.bin");
        Files.write(source, new byte[]{4, 5, 6});
        Files.createDirectories(directory);
        Files.write(target, new byte[]{1});

        AtomicFiles.copyReplacing(source, target);

        assertEquals(3, Files.readAllBytes(target).length);
        assertEquals(4, Files.readAllBytes(target)[0]);
        assertNoTemporaryFiles(directory);
    }

    @Test
    void copyCreateOnlyWritesOnceAndCleansTemporaryFiles() throws Exception {
        Path directory = root.resolve("themes");
        Path target = directory.resolve("night.css");

        assertTrue(AtomicFiles.copyCreateOnly(stream("first"), target));
        assertFalse(AtomicFiles.copyCreateOnly(stream("second"), target));

        assertEquals("first", Files.readString(target));
        assertNoTemporaryFiles(directory);
    }

    @Test
    void writeStringCleansTemporaryFileWhenCommitFails() throws Exception {
        Path directory = root.resolve("failed");
        Path target = directory.resolve("occupied");
        Files.createDirectories(target);

        assertThrows(IOException.class, () -> AtomicFiles.writeString(target, "content"));

        assertNoTemporaryFiles(directory);
    }

    private static void assertNoTemporaryFiles(Path directory) throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            assertTrue(files.noneMatch(path -> path.getFileName().toString()
                    .startsWith(".caml-atomic-")));
        }
    }

    private static ByteArrayInputStream stream(String value) {
        return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
    }
}
