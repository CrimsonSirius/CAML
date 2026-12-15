package org.chs.camlauncher.backend.io;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DurableFilesTest {
    @TempDir
    Path root;

    @Test
    void copyReplacingCopiesContentAndCleansTemporaryFiles() throws Exception {
        Path source = root.resolve("source.bin");
        Path directory = root.resolve("targets");
        Path target = directory.resolve("target.bin");
        Files.write(source, new byte[]{7, 8});
        Files.createDirectories(directory);

        DurableFiles.copyReplacing(source, target);

        assertEquals(8, Files.readAllBytes(target)[1]);
        assertNoTemporaryFiles(directory);
    }

    @Test
    void writeStringCreateOnlyNeverOverwritesExistingTarget() throws Exception {
        Path directory = root.resolve("markers");
        Path target = directory.resolve("committed");
        Files.createDirectories(directory);

        DurableFiles.writeStringCreateOnly(target, "first\n");
        assertThrows(FileAlreadyExistsException.class,
                () -> DurableFiles.writeStringCreateOnly(target, "second\n"));

        assertEquals("first\n", Files.readString(target, StandardCharsets.UTF_8));
        assertNoTemporaryFiles(directory);
    }

    @Test
    void forceFileAndDirectorySucceedOnRegularPaths() throws Exception {
        Path file = root.resolve("data.bin");
        Files.writeString(file, "data", StandardCharsets.UTF_8);

        DurableFiles.forceFile(file);
        DurableFiles.forceDirectory(root);

        assertTrue(Files.isRegularFile(file));
    }

    private static void assertNoTemporaryFiles(Path directory) throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            assertTrue(files.noneMatch(path -> path.getFileName().toString()
                    .startsWith(".caml-durable-")));
        }
    }
}
