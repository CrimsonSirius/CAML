package org.chs.camlauncher.backend.instance;

import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.model.VersionInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class VersionInheritanceResolverTest {
    @TempDir
    Path gameDirectory;

    @Test
    void strictResolutionRejectsMissingParent() {
        VersionInfo child = manifest("""
                {"id":"child","inheritsFrom":"missing"}
                """);

        assertThrows(IOException.class, () -> new VersionInheritanceResolver(new MetadataService())
                .resolve(child, gameDirectory));
    }

    @Test
    void strictResolutionRejectsCircularInheritance() throws Exception {
        writeVersion("parent-a", """
                {"id":"parent-a","inheritsFrom":"parent-b"}
                """);
        writeVersion("parent-b", """
                {"id":"parent-b","inheritsFrom":"parent-a"}
                """);
        VersionInfo child = manifest("""
                {"id":"child","inheritsFrom":"parent-a"}
                """);

        assertThrows(IllegalArgumentException.class,
                () -> new VersionInheritanceResolver(new MetadataService())
                        .resolve(child, gameDirectory));
    }

    @Test
    void tolerantChainKeepsMissingParentIdWithoutThrowing() throws Exception {
        VersionInfo root = manifest("""
                {"id":"child","inheritsFrom":"missing"}
                """);

        VersionInheritanceResolver.VersionChain chain =
                new VersionInheritanceResolver(new MetadataService()).readChain(root, gameDirectory);

        assertEquals(1, chain.versions().size());
        assertEquals("missing", chain.missingParentId());
    }

    private VersionInfo manifest(String json) {
        return new MetadataService().parseVersionInfo(json);
    }

    private void writeVersion(String id, String json) throws Exception {
        Path directory = gameDirectory.resolve("versions").resolve(id);
        Files.createDirectories(directory);
        Files.writeString(directory.resolve(id + ".json"), json);
    }
}
