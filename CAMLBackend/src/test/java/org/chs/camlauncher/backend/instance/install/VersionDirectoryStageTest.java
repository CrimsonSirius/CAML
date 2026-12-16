package org.chs.camlauncher.backend.instance.install;

import org.chs.camlauncher.backend.metadata.model.VersionInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionDirectoryStageTest {
    @TempDir
    Path gameDirectory;

    @Test
    void commitsStagedDirectoryToFinalInstancePath() throws Exception {
        InstalledVersion installed;
        try (VersionDirectoryStage stage = VersionDirectoryStage.create(gameDirectory, "demo")) {
            Files.writeString(stage.directory().resolve("demo.json"), "{}");
            installed = stage.commit(installedVersion("demo"));
        }

        Path target = gameDirectory.resolve("versions/demo");
        assertTrue(Files.isRegularFile(target.resolve("demo.json")));
        assertEquals(target.toAbsolutePath().normalize(), installed.versionDirectory());
        assertEquals(target.resolve("demo.json").toAbsolutePath().normalize(),
                installed.versionJson());
    }

    @Test
    void refusesToOverwriteExistingTargetAndCleansStageOnClose() throws Exception {
        Path target = gameDirectory.resolve("versions/demo");
        Files.createDirectories(target);
        Files.writeString(target.resolve("existing.txt"), "keep");

        Path staged;
        try (VersionDirectoryStage stage = VersionDirectoryStage.create(gameDirectory, "demo")) {
            staged = stage.directory();
            assertThrows(IOException.class, () -> stage.commit(installedVersion("demo")));
        }

        assertFalse(Files.exists(staged));
        assertEquals("keep", Files.readString(target.resolve("existing.txt")));
    }

    @Test
    void relocatesClientJarInsideVersionDirectory() throws Exception {
        Path target = gameDirectory.resolve("versions/demo");
        InstalledVersion installed;
        try (VersionDirectoryStage stage = VersionDirectoryStage.create(gameDirectory, "demo")) {
            Path stagedClientJar = stage.directory().resolve("demo.jar");
            Files.write(stagedClientJar, new byte[]{1});
            installed = stage.commit(new InstalledVersion(
                    "demo", manifest("demo"), gameDirectory, stage.directory(),
                    stage.directory().resolve("demo.json"), stagedClientJar,
                    null, null, null));
        }

        assertEquals(target.resolve("demo.jar").toAbsolutePath().normalize(),
                installed.clientJar());
        assertTrue(Files.isRegularFile(installed.clientJar()));
    }

    @Test
    void adoptsCallerCreatedStageAndPublishesItAtomically() throws Exception {
        Path staged = gameDirectory.resolve("versions/.stage-demo");
        Files.createDirectories(staged);
        Files.writeString(staged.resolve("demo.json"), "{}");
        Path target;

        try (VersionDirectoryStage stage = VersionDirectoryStage.adopt(
                gameDirectory, "demo", staged)) {
            target = stage.commitDirectory();
        }

        assertEquals(gameDirectory.resolve("versions/demo").toAbsolutePath().normalize(), target);
        assertTrue(Files.isRegularFile(target.resolve("demo.json")));
        assertFalse(Files.exists(staged));
    }

    @Test
    void rejectsStagingOutsideVersionsDirectoryAndTargetItself() throws Exception {
        Path outside = gameDirectory.resolve("libraries/stage");
        Files.createDirectories(outside);
        Path target = gameDirectory.resolve("versions/demo");
        Files.createDirectories(target);

        assertThrows(IOException.class,
                () -> VersionDirectoryStage.adopt(gameDirectory, "demo", outside));
        assertThrows(IOException.class,
                () -> VersionDirectoryStage.adopt(gameDirectory, "demo", gameDirectory));
        assertThrows(IOException.class,
                () -> VersionDirectoryStage.adopt(gameDirectory, "demo", target));
    }

    @Test
    void publishFailureKeepsCommittedLibrariesAndCleansAggregate() throws Exception {
        Path library = commitLibrary();
        Path target = gameDirectory.resolve("versions/demo");
        Files.createDirectories(target);
        Files.writeString(target.resolve("existing.txt"), "keep");
        Path staged;
        Path journal;

        try (VersionDirectoryStage stage = VersionDirectoryStage.create(gameDirectory, "demo")) {
            staged = stage.directory();
            journal = stage.journalFile();
            Files.writeString(staged.resolve("demo.json"), "{}");
            assertThrows(IOException.class, stage::commitDirectory);
        }

        assertEquals("library", Files.readString(library));
        assertEquals("keep", Files.readString(target.resolve("existing.txt")));
        assertFalse(Files.exists(staged));
        assertFalse(Files.exists(journal));
    }

    @Test
    void startupRecoveryDropsUnpublishedStagesAndKeepsCommittedLibraries() throws Exception {
        Path library = commitLibrary();
        VersionDirectoryStage crashed = VersionDirectoryStage.create(gameDirectory, "demo");
        Path staged = crashed.directory();
        Path journal = crashed.journalFile();
        Files.writeString(staged.resolve("demo.json"), "{}");
        Path legacyModpackStage = gameDirectory.resolve("versions/.caml-modpack-stage-legacy");
        Files.createDirectories(legacyModpackStage);
        Files.writeString(legacyModpackStage.resolve("partial.txt"), "partial");

        VersionDirectoryStage.recover(gameDirectory);

        assertEquals("library", Files.readString(library));
        assertFalse(Files.exists(staged));
        assertFalse(Files.exists(journal));
        assertFalse(Files.exists(legacyModpackStage));
        assertFalse(Files.exists(gameDirectory.resolve("versions/demo")));
    }

    @Test
    void startupRecoveryKeepsPublishedTargetAndCleansJournal() throws Exception {
        Path target;
        Path journal;
        try (VersionDirectoryStage stage = VersionDirectoryStage.create(gameDirectory, "demo")) {
            Files.writeString(stage.directory().resolve("demo.json"), "{}");
            target = stage.commitDirectory();
            journal = stage.journalFile();
        }
        assertFalse(Files.exists(journal));
        Files.writeString(journal, "demo\n");

        VersionDirectoryStage.recover(gameDirectory);

        assertEquals("{}", Files.readString(target.resolve("demo.json")));
        assertFalse(Files.exists(journal));
    }

    private Path commitLibrary() throws IOException, InterruptedException {
        Path stagedLibraries = gameDirectory.resolve("staged-libraries");
        Path source = stagedLibraries.resolve("org/example/demo/1.0/demo-1.0.jar");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "library");
        try (SharedLibraryTransaction transaction = SharedLibraryTransaction.begin(
                gameDirectory.resolve("libraries"))) {
            transaction.merge(stagedLibraries);
            transaction.commit();
        }
        return gameDirectory.resolve("libraries/org/example/demo/1.0/demo-1.0.jar");
    }

    private InstalledVersion installedVersion(String id) {
        return new InstalledVersion(id, manifest(id), gameDirectory, null, null,
                null, null, null, null);
    }

    private static VersionInfo manifest(String id) {
        return new VersionInfo(
                id, "release", null, "example.Main", null, null, null, null,
                null, null, null, null, null, null, null, null, null);
    }
}
