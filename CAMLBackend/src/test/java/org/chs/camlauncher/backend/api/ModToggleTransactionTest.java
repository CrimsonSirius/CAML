package org.chs.camlauncher.backend.api;

import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.instance.content.ContentFileResolver;
import org.chs.camlauncher.backend.instance.content.InstanceDetails;
import org.chs.camlauncher.backend.instance.content.InstanceInspector;
import org.chs.camlauncher.backend.instance.content.InstanceMod;
import org.chs.camlauncher.backend.instance.install.InstanceInstallLock;
import org.chs.camlauncher.backend.instance.layout.GameDataLayout;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModToggleTransactionTest {
    private static final String DISABLED_MODS_KEY = "disabledMods";
    private static final String SNAPSHOT_KEY = "modStateSnapshot";
    private static final String HISTORY_KEY = "modStateMigrationHistory";
    private static final String IDENTITY_LINK_PREFIX = ".caml-mod-toggle-identity-";
    private static final String AUXILIARY_LINK_PREFIX = ".caml-mod-toggle-anchor-";

    @TempDir
    Path root;

    @Test
    void t01DisabledEnableFileSucceeds() throws Exception {
        Path game = game("t01");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");
        SettingsService settings = new SettingsService(data("t01"));

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings);

        assertFalse(Files.exists(mods.resolve("demo.jar")));
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar.disabled")));
        assertEquals("raw", readText(mods.resolve("demo.jar.disabled")));
        assertTrue(settings.configuredDisabledModsForDirectory(
                game, "A", mods).contains("demo.jar"));
        assertNoTransactionTempFiles(mods);
    }

    @Test
    void t02DisabledFileEnableSucceeds() throws Exception {
        Path game = game("t02");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar.disabled"), "raw");
        SettingsService settings = new SettingsService(data("t02"));

        runLocked(game, "A", "demo.jar", false, VersionIsolationMode.FULL, settings);

        assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
        assertFalse(Files.exists(mods.resolve("demo.jar.disabled")));
        assertEquals("raw", readText(mods.resolve("demo.jar")));
        assertFalse(settings.configuredDisabledModsForDirectory(
                game, "A", mods).contains("demo.jar"));
    }

    @Test
    void t03UppercaseDisabledSuffixEnableSucceeds() throws Exception {
        Path game = game("t03");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar.DISABLED"), "raw");

        runLocked(game, "A", "demo.jar", false, VersionIsolationMode.FULL,
                new SettingsService(data("t03")));

        assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
        assertFalse(Files.exists(mods.resolve("demo.jar.DISABLED")));
        assertEquals("raw", readText(mods.resolve("demo.jar")));
    }

    @Test
    void t04MixedCaseDisabledSuffixEnableSucceeds() throws Exception {
        Path game = game("t04");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar.DiSaBlEd"), "raw");

        runLocked(game, "A", "demo.jar", false, VersionIsolationMode.FULL,
                new SettingsService(data("t04")));

        assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
        assertFalse(Files.exists(mods.resolve("demo.jar.DiSaBlEd")));
    }

    @Test
    void t05AlreadyEnabledEnableDoesNotMoveButPersists() throws Exception {
        Path game = game("t05");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<Path> capturedMods = new AtomicReference<>();
        AtomicReference<String> capturedName = new AtomicReference<>();
        AtomicReference<Boolean> capturedDisabled = new AtomicReference<>();

        runLocked(game, "A", "demo.jar", false, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    calls.incrementAndGet();
                    capturedMods.set(modsDirectory);
                    capturedName.set(baseFileName);
                    capturedDisabled.set(disabled);
                });

        assertEquals(1, calls.get());
        assertEquals(mods, capturedMods.get());
        assertEquals("demo.jar", capturedName.get());
        assertEquals(Boolean.FALSE, capturedDisabled.get());
        assertEquals("raw", readText(mods.resolve("demo.jar")));
        assertFalse(Files.exists(mods.resolve("demo.jar.disabled")));
    }

    @Test
    void t06AlreadyDisabledDisableDoesNotMoveButPersists() throws Exception {
        Path game = game("t06");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar.disabled"), "raw");
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<Path> capturedMods = new AtomicReference<>();
        AtomicReference<String> capturedName = new AtomicReference<>();
        AtomicReference<Boolean> capturedDisabled = new AtomicReference<>();

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    calls.incrementAndGet();
                    capturedMods.set(modsDirectory);
                    capturedName.set(baseFileName);
                    capturedDisabled.set(disabled);
                });

        assertEquals(1, calls.get());
        assertEquals(mods, capturedMods.get());
        assertEquals("demo.jar", capturedName.get());
        assertEquals(Boolean.TRUE, capturedDisabled.get());
        assertEquals("raw", readText(mods.resolve("demo.jar.disabled")));
    }

    @Test
    void t07UppercaseDisabledDisableKeepsOriginalPath() throws Exception {
        Path game = game("t07");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar.DISABLED"), "raw");
        AtomicInteger calls = new AtomicInteger();

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> calls.incrementAndGet());

        assertEquals(1, calls.get());
        assertEquals(List.of("demo.jar.DISABLED"), entryNames(mods));
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar.DISABLED")));
        assertEquals("raw", readText(mods.resolve("demo.jar.DISABLED")));
        assertFalse(Files.exists(mods.resolve("demo.jar")));
        assertNoTransactionTempFiles(mods);
    }

    @Test
    void t08RepeatedDisableEnableKeepsBytesIdentical() throws Exception {
        Path game = game("t08");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        byte[] content = utf8("stable-mod-content");
        Files.createDirectories(mods);
        Files.write(mods.resolve("demo.jar"), content);
        SettingsService settings = new SettingsService(data("t08"));

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings);
        assertArrayEquals(content, Files.readAllBytes(mods.resolve("demo.jar.disabled")));
        runLocked(game, "A", "demo.jar", false, VersionIsolationMode.FULL, settings);
        assertArrayEquals(content, Files.readAllBytes(mods.resolve("demo.jar")));
        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings);
        assertArrayEquals(content, Files.readAllBytes(mods.resolve("demo.jar.disabled")));
        assertFalse(Files.exists(mods.resolve("demo.jar")));
    }

    @Test
    void t09DifferentBaseNameCasingIsPreserved() throws Exception {
        Path game = game("t09");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("Demo.JAR"), "mixed");
        writeText(mods.resolve("Other.JAR"), "other");
        SettingsService settings = new SettingsService(data("t09"));

        runLocked(game, "A", "Demo.JAR", true, VersionIsolationMode.FULL, settings);

        assertEquals(List.of("Demo.JAR.disabled", "Other.JAR"), entryNames(mods));
        assertTrue(Files.isRegularFile(mods.resolve("Demo.JAR.disabled")));
        assertTrue(Files.isRegularFile(mods.resolve("Other.JAR")));
        assertEquals("other", readText(mods.resolve("Other.JAR")));
        runLocked(game, "A", "Demo.JAR", false, VersionIsolationMode.FULL, settings);
        assertEquals(List.of("Demo.JAR", "Other.JAR"), entryNames(mods));
        assertTrue(Files.isRegularFile(mods.resolve("Demo.JAR")));
        assertEquals("mixed", readText(mods.resolve("Demo.JAR")));
        assertNoTransactionTempFiles(mods);
    }

    @Test
    void t10SuccessLeavesNoTransactionTempFiles() throws Exception {
        Path game = game("t10");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                new SettingsService(data("t10")));

        assertEquals(List.of("demo.jar.disabled"), entryNames(mods));
        assertNoTransactionTempFiles(mods);
    }

    @Test
    void t11EnabledAndDisabledConflictRejectsDisable() throws Exception {
        Path game = game("t11");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "enabled");
        writeText(mods.resolve("demo.jar.disabled"), "disabled");
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t11"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", true,
                        VersionIsolationMode.FULL, counting(calls)));
    }

    @Test
    void t12EnabledAndDisabledConflictRejectsEnable() throws Exception {
        Path game = game("t12");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "enabled");
        writeText(mods.resolve("demo.jar.disabled"), "disabled");
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t12"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", false,
                        VersionIsolationMode.FULL, counting(calls)));
    }

    @Test
    void t13EnabledAndUppercaseDisabledConflictRejects() throws Exception {
        Path game = game("t13");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "enabled");
        writeText(mods.resolve("demo.jar.DISABLED"), "disabled");
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t13"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", true,
                        VersionIsolationMode.FULL, counting(calls)));
    }

    @Test
    void t14TwoDisabledCaseVariantsConflictRejects() throws Exception {
        requireCaseSensitiveFileNames(root.resolve("capability-case-t14"));
        Path game = game("t14");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar.disabled"), "lower");
        writeText(mods.resolve("demo.jar.DISABLED"), "upper");
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t14"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", false,
                        VersionIsolationMode.FULL, counting(calls)));
    }

    @Test
    void t15ThreeVariantsConflictReject() throws Exception {
        requireCaseSensitiveFileNames(root.resolve("capability-case-t15"));
        Path game = game("t15");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "enabled");
        writeText(mods.resolve("demo.jar.disabled"), "lower");
        writeText(mods.resolve("demo.jar.DISABLED"), "upper");
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t15"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", true,
                        VersionIsolationMode.FULL, counting(calls)));
    }

    @Test
    void t16IdenticalContentCandidatesStillConflict() throws Exception {
        Path game = game("t16");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "same-bytes");
        writeText(mods.resolve("demo.jar.disabled"), "same-bytes");
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t16"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", true,
                        VersionIsolationMode.FULL, counting(calls)));
    }

    @Test
    void t17HardLinkCandidatesStillConflict() throws Exception {
        requireHardLinks(root.resolve("capability-hardlink-t17"));
        Path game = game("t17");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "hardlinked");
        Files.createLink(mods.resolve("demo.jar.disabled"), mods.resolve("demo.jar"));
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t17"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", false,
                        VersionIsolationMode.FULL, counting(calls)));
    }

    @Test
    void t18MissingSourceFileRejected() throws Exception {
        Path game = game("t18");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        Files.createDirectories(mods);
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t18"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", true,
                        VersionIsolationMode.FULL, counting(calls)));
    }

    @Test
    void t19MissingModsDirectoryRejectedWithoutCreating() throws Exception {
        Path game = game("t19");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t19"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", true,
                        VersionIsolationMode.FULL, counting(calls)));
        assertTrue(Files.notExists(mods));
    }

    @Test
    void t20OnlyUnrelatedModKeepsFileUnchanged() throws Exception {
        Path game = game("t20");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("other.jar"), "other");
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t20"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", true,
                        VersionIsolationMode.FULL, counting(calls)));
        assertEquals("other", readText(mods.resolve("other.jar")));
    }

    @Test
    void t21DoubleDisabledSuffixIsNotCandidateForBaseName() throws Exception {
        Path game = game("t21");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar.disabled.disabled"), "double");
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t21"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", false,
                        VersionIsolationMode.FULL, counting(calls)));
    }

    @Test
    void t22DifferentBaseNameCasingIsNotMisoperated() throws Exception {
        Path game = game("t22");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("DEMO.jar"), "upper");
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t22"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", true,
                        VersionIsolationMode.FULL, counting(calls)));
        assertEquals("upper", readText(mods.resolve("DEMO.jar")));

        runLocked(game, "A", "DEMO.jar", true, VersionIsolationMode.FULL,
                new SettingsService(data("t22")));
        assertTrue(Files.isRegularFile(mods.resolve("DEMO.jar.disabled")));
        assertFalse(Files.exists(mods.resolve("DEMO.jar")));
    }

    @Test
    void t23ModsPathIsRegularFileRejectsWithoutCommit() throws Exception {
        Path game = game("t23");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods, "not-a-directory");
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t23"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", true,
                        VersionIsolationMode.FULL, counting(calls)));
        assertEquals("not-a-directory", readText(mods));
    }

    @Test
    void t24SourceDirectoryRejected() throws Exception {
        Path game = game("t24");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        Files.createDirectories(mods.resolve("demo.jar"));
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t24"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", true,
                        VersionIsolationMode.FULL, counting(calls)));
        assertTrue(Files.isDirectory(mods.resolve("demo.jar")));
    }

    @Test
    void t25TargetDirectoryRejected() throws Exception {
        Path game = game("t25");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");
        Files.createDirectories(mods.resolve("demo.jar.disabled"));
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t25"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", true,
                        VersionIsolationMode.FULL, counting(calls)));
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
        assertTrue(Files.isDirectory(mods.resolve("demo.jar.disabled")));
    }

    @Test
    void t26SourceSymbolicLinkRejected() throws Exception {
        requireSymbolicLinks(root.resolve("capability-symlink-t26"));
        Path game = game("t26");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        Path external = root.resolve("t26/external.jar");
        writeText(external, "external");
        Files.createDirectories(mods);
        Files.createSymbolicLink(mods.resolve("demo.jar"), external.toAbsolutePath());
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t26"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", true,
                        VersionIsolationMode.FULL, counting(calls)));
        assertTrue(Files.isSymbolicLink(mods.resolve("demo.jar")));
        assertEquals("external", readText(external));
        assertFalse(Files.exists(mods.resolve("demo.jar.disabled"), LinkOption.NOFOLLOW_LINKS));
    }

    @Test
    void t27TargetSymbolicLinkRejected() throws Exception {
        requireSymbolicLinks(root.resolve("capability-symlink-t27"));
        Path game = game("t27");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        Path external = root.resolve("t27/external.jar");
        writeText(external, "external");
        Files.createDirectories(mods);
        Files.createSymbolicLink(
                mods.resolve("demo.jar.disabled"), external.toAbsolutePath());
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t27"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", false,
                        VersionIsolationMode.FULL, counting(calls)));
        assertTrue(Files.isSymbolicLink(mods.resolve("demo.jar.disabled")));
        assertEquals("external", readText(external));
    }

    @Test
    void t28DanglingSymbolicLinkRejected() throws Exception {
        requireSymbolicLinks(root.resolve("capability-symlink-t28"));
        Path game = game("t28");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        Files.createDirectories(mods);
        Files.createSymbolicLink(
                mods.resolve("demo.jar"), mods.resolve("missing-target"));
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t28"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", true,
                        VersionIsolationMode.FULL, counting(calls)));
        assertTrue(Files.isSymbolicLink(mods.resolve("demo.jar")));
    }

    @Test
    void t29ModsDirectorySymbolicLinkRejected() throws Exception {
        requireSymbolicLinks(root.resolve("capability-symlink-t29"));
        Path game = game("t29");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        Path externalMods = root.resolve("t29/external-mods");
        writeText(externalMods.resolve("demo.jar"), "external");
        Files.createDirectories(mods.getParent());
        Files.createSymbolicLink(mods, externalMods.toAbsolutePath());
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t29"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", true,
                        VersionIsolationMode.FULL, counting(calls)));
        assertTrue(Files.isSymbolicLink(mods));
        assertEquals("external", readText(externalMods.resolve("demo.jar")));
        assertFalse(Files.exists(externalMods.resolve("demo.jar.disabled")));
    }

    @Test
    void t30SymbolicLinkAndRegularFileConflictRejected() throws Exception {
        requireSymbolicLinks(root.resolve("capability-symlink-t30"));
        Path game = game("t30");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        Path external = root.resolve("t30/external.jar");
        writeText(external, "external");
        writeText(mods.resolve("demo.jar"), "raw");
        Files.createSymbolicLink(
                mods.resolve("demo.jar.disabled"), external.toAbsolutePath());
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t30"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", true,
                        VersionIsolationMode.FULL, counting(calls)));
        assertEquals("external", readText(external));
        assertEquals("raw", readText(mods.resolve("demo.jar")));
    }

    @Test
    void t31PathTraversalAndSeparatorsRejected() throws Exception {
        Path game = game("t31");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");
        AtomicInteger calls = new AtomicInteger();

        for (String name : List.of("../demo.jar", "a/b.jar", "a\\b.jar", "a/../demo.jar")) {
            assertRejected(IllegalArgumentException.class, data("t31"), mods, calls,
                    () -> runLocked(game, "A", name, true,
                            VersionIsolationMode.FULL, counting(calls)));
        }
        assertEquals("raw", readText(mods.resolve("demo.jar")));
    }

    @Test
    void t32LeadingOrTrailingWhitespaceRejectedWithoutTouchingCleanFile()
            throws Exception {
        Path game = game("t32");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "clean");
        writeText(mods.resolve(" demo.jar"), "raw");
        AtomicInteger calls = new AtomicInteger();

        for (String name : List.of(
                " demo.jar", "demo.jar ",
                "\tdemo.jar", "demo.jar\t",
                "\u3000demo.jar", "demo.jar\u3000",
                "\u2003demo.jar", "demo.jar\u2003",
                "\u00A0demo.jar", "demo.jar\u00A0")) {
            assertRejected(IllegalArgumentException.class, data("t32"), mods, calls,
                    () -> runLocked(game, "A", name, true,
                            VersionIsolationMode.FULL, counting(calls)));
        }
        assertEquals("clean", readText(mods.resolve("demo.jar")));
        assertEquals("raw", readText(mods.resolve(" demo.jar")));
    }

    @Test
    void t33NulAndDriveLetterPathsRejected() throws Exception {
        Path game = game("t33");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");
        AtomicInteger calls = new AtomicInteger();

        for (String name : List.of(
                "demo\0.jar", "C:demo.jar", "c:demo.jar", "Z:demo.jar")) {
            assertRejected(IllegalArgumentException.class, data("t33"), mods, calls,
                    () -> runLocked(game, "A", name, true,
                            VersionIsolationMode.FULL, counting(calls)));
        }
        assertEquals("raw", readText(mods.resolve("demo.jar")));
    }

    @Test
    void t34DisabledSuffixInputRejected() throws Exception {
        Path game = game("t34");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");
        AtomicInteger calls = new AtomicInteger();

        for (String name : List.of(
                "demo.jar.disabled",
                "demo.jar.DISABLED",
                "demo.jar.disabled.disabled")) {
            assertRejected(IllegalArgumentException.class, data("t34"), mods, calls,
                    () -> runLocked(game, "A", name, true,
                            VersionIsolationMode.FULL, counting(calls)));
        }
        assertEquals("raw", readText(mods.resolve("demo.jar")));
    }

    @Test
    void t35UnicodeEmojiAndInnerSpaceFileNameToggleSucceeds() throws Exception {
        Path game = game("t35");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        String name = "中文 模组😀.jar";
        writeText(mods.resolve(name), "unicode-content");
        SettingsService settings = new SettingsService(data("t35"));

        runLocked(game, "A", name, true, VersionIsolationMode.FULL, settings);
        assertTrue(Files.isRegularFile(mods.resolve(name + ".disabled")));
        assertFalse(Files.exists(mods.resolve(name)));

        runLocked(game, "A", name, false, VersionIsolationMode.FULL, settings);
        assertTrue(Files.isRegularFile(mods.resolve(name)));
        assertEquals("unicode-content", readText(mods.resolve(name)));
        assertFalse(Files.exists(mods.resolve(name + ".disabled")));
        assertNoTransactionTempFiles(mods);
    }

    @Test
    void t36WithoutInstanceLockRejected() throws Exception {
        Path game = game("t36");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IllegalStateException.class, data("t36"), mods, calls,
                () -> ModToggleTransaction.execute(
                        game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                        counting(calls)));
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
    }

    @Test
    void t37HoldingOtherInstanceLockRejected() throws Exception {
        Path game = game("t37");
        createInstance(game, "A");
        createInstance(game, "B");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");
        AtomicInteger calls = new AtomicInteger();

        try (InstanceInstallLock ignored = InstanceInstallLock.acquire(game, "B")) {
            assertRejected(IllegalStateException.class, data("t37"), mods, calls,
                    () -> ModToggleTransaction.execute(
                            game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                            counting(calls)));
        }
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
    }

    @Test
    void t38HoldingOtherGameDirectoryLockRejected() throws Exception {
        Path game = game("t38");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");
        Path otherGame = root.resolve("t38/other-game");
        createInstance(otherGame, "A");
        AtomicInteger calls = new AtomicInteger();

        try (InstanceInstallLock ignored = InstanceInstallLock.acquire(otherGame, "A")) {
            assertRejected(IllegalStateException.class, data("t38"), mods, calls,
                    () -> ModToggleTransaction.execute(
                            game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                            counting(calls)));
        }
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
    }

    @Test
    void t39CorrectInstanceLockAllowsExecute() throws Exception {
        Path game = game("t39");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                new SettingsService(data("t39")));

        assertTrue(Files.isRegularFile(mods.resolve("demo.jar.disabled")));
        assertFalse(Files.exists(mods.resolve("demo.jar")));
    }

    @Test
    void t40NoneModeOperatesGameRootMods() throws Exception {
        Path game = game("t40");
        createInstance(game, "A");
        Path rootMods = modsNone(game);
        writeText(rootMods.resolve("demo.jar"), "root");
        Path versionMods = modsFull(game, "A");

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.NONE,
                new SettingsService(data("t40")));

        assertTrue(Files.isRegularFile(rootMods.resolve("demo.jar.disabled")));
        assertFalse(Files.exists(rootMods.resolve("demo.jar")));
        assertTrue(Files.notExists(versionMods));
    }

    @Test
    void t41FullModeOperatesInstanceMods() throws Exception {
        Path game = game("t41");
        createInstance(game, "A");
        Path versionMods = modsFull(game, "A");
        writeText(versionMods.resolve("demo.jar"), "isolated");
        Path rootMods = modsNone(game);

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                new SettingsService(data("t41")));

        assertTrue(Files.isRegularFile(versionMods.resolve("demo.jar.disabled")));
        assertFalse(Files.exists(versionMods.resolve("demo.jar")));
        assertTrue(Files.notExists(rootMods));
    }

    @Test
    void t42ModpackForcesFullEvenWhenNoneExplicitlyPassed() throws Exception {
        Path game = game("t42");
        createInstance(game, "A");
        writeText(
                game.resolve("versions/A").resolve(GameDataLayout.MODPACK_MARKER_FILE),
                "{}");
        Path versionMods = modsFull(game, "A");
        writeText(versionMods.resolve("demo.jar"), "pack");
        Path rootMods = modsNone(game);

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.NONE,
                new SettingsService(data("t42")));

        assertTrue(Files.isRegularFile(versionMods.resolve("demo.jar.disabled")));
        assertFalse(Files.exists(versionMods.resolve("demo.jar")));
        assertTrue(Files.notExists(rootMods));
    }

    @Test
    void t43TwoFullInstancesDoNotPolluteEachOther() throws Exception {
        Path game = game("t43");
        createInstance(game, "A");
        createInstance(game, "B");
        Path modsA = modsFull(game, "A");
        Path modsB = modsFull(game, "B");
        writeText(modsA.resolve("demo.jar"), "mod-a");
        writeText(modsB.resolve("demo.jar"), "mod-b");
        SettingsService settings = new SettingsService(data("t43"));

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings);
        runLocked(game, "B", "demo.jar", false, VersionIsolationMode.FULL, settings);

        assertTrue(Files.isRegularFile(modsA.resolve("demo.jar.disabled")));
        assertFalse(Files.exists(modsA.resolve("demo.jar")));
        assertTrue(Files.isRegularFile(modsB.resolve("demo.jar")));
        assertEquals("mod-b", readText(modsB.resolve("demo.jar")));
        assertTrue(settings.configuredDisabledModsForDirectory(
                game, "A", modsA).contains("demo.jar"));
        assertFalse(settings.configuredDisabledModsForDirectory(
                game, "B", modsB).contains("demo.jar"));
    }

    @Test
    void t44TwoNoneInstancesShareExplicitStateSequentially() throws Exception {
        Path game = game("t44");
        createInstance(game, "A");
        createInstance(game, "B");
        Path shared = modsNone(game);
        writeText(shared.resolve("demo.jar"), "shared");
        SettingsService settings = new SettingsService(data("t44"));

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.NONE, settings);
        assertTrue(Files.isRegularFile(shared.resolve("demo.jar.disabled")));

        runLocked(game, "B", "demo.jar", false, VersionIsolationMode.NONE, settings);
        assertTrue(Files.isRegularFile(shared.resolve("demo.jar")));
        assertFalse(Files.exists(shared.resolve("demo.jar.disabled")));
        assertFalse(settings.configuredDisabledModsForDirectory(
                game, "A", shared).contains("demo.jar"));
        assertFalse(settings.configuredDisabledModsForDirectory(
                game, "B", shared).contains("demo.jar"));
    }

    @Test
    void t45ExplicitIsolationWinsOverGlobalSetting() throws Exception {
        Path game = game("t45");
        createInstance(game, "A");
        Path rootMods = modsNone(game);
        Path versionMods = modsFull(game, "A");
        writeText(rootMods.resolve("root.jar"), "root");
        writeText(versionMods.resolve("full.jar"), "full");
        Path dataDirectory = data("t45");
        SettingsService settings = new SettingsService(dataDirectory);
        settings.setVersionIsolationMode(VersionIsolationMode.FULL);

        runLocked(game, "A", "root.jar", true, VersionIsolationMode.NONE, settings);
        assertTrue(Files.isRegularFile(rootMods.resolve("root.jar.disabled")));
        assertTrue(Files.notExists(versionMods.resolve("root.jar")));

        settings.setVersionIsolationMode(VersionIsolationMode.NONE);
        runLocked(game, "A", "full.jar", true, VersionIsolationMode.FULL, settings);
        assertTrue(Files.isRegularFile(versionMods.resolve("full.jar.disabled")));
        assertFalse(Files.exists(rootMods.resolve("full.jar")));
        assertEquals(VersionIsolationMode.NONE, settings.versionIsolationMode());
    }

    @Test
    void t46DisablePersistIOExceptionRollsBackToEnabledFile() throws Exception {
        Path game = game("t46");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        byte[] content = utf8("raw-46");
        Files.createDirectories(mods);
        Files.write(mods.resolve("demo.jar"), content);
        IOException injected = new IOException("persist disable failed");
        AtomicInteger calls = new AtomicInteger();

        IOException thrown = assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    calls.incrementAndGet();
                    throw injected;
                }));

        assertSame(injected, thrown);
        assertEquals(1, calls.get());
        assertEquals(0, thrown.getSuppressed().length);
        assertRestoredMod(mods, "demo.jar", "demo.jar.disabled", content);
    }

    @Test
    void t47EnablePersistIOExceptionRollsBackToDisabledFile() throws Exception {
        Path game = game("t47");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        byte[] content = utf8("raw-47");
        Files.createDirectories(mods);
        Files.write(mods.resolve("demo.jar.disabled"), content);
        IOException injected = new IOException("persist enable failed");

        IOException thrown = assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", false, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    throw injected;
                }));

        assertSame(injected, thrown);
        assertEquals(0, thrown.getSuppressed().length);
        assertRestoredMod(mods, "demo.jar.disabled", "demo.jar", content);
    }

    @Test
    void t48UppercaseDisabledRollbackRestoresOriginalSuffix() throws Exception {
        Path game = game("t48");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        byte[] content = utf8("raw-48");
        Files.createDirectories(mods);
        Files.write(mods.resolve("demo.jar.DISABLED"), content);
        IOException injected = new IOException("persist uppercase failed");

        IOException thrown = assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", false, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    throw injected;
                }));

        assertSame(injected, thrown);
        assertRestoredMod(mods, "demo.jar.DISABLED", "demo.jar", content);
        assertEquals(List.of("demo.jar.DISABLED"), entryNames(mods));
    }

    @Test
    void t49MixedCaseDisabledRollbackRestoresExactName() throws Exception {
        Path game = game("t49");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        byte[] content = utf8("raw-49");
        Files.createDirectories(mods);
        Files.write(mods.resolve("demo.jar.DiSaBlEd"), content);
        IOException injected = new IOException("persist mixed failed");

        IOException thrown = assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", false, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    throw injected;
                }));

        assertSame(injected, thrown);
        assertRestoredMod(mods, "demo.jar.DiSaBlEd", "demo.jar", content);
        assertEquals(List.of("demo.jar.DiSaBlEd"), entryNames(mods));
    }

    @Test
    void t50DisablePersistRuntimeExceptionPropagatesAndRollsBack() throws Exception {
        Path game = game("t50");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        byte[] content = utf8("raw-50");
        Files.createDirectories(mods);
        Files.write(mods.resolve("demo.jar"), content);
        IllegalStateException injected = new IllegalStateException("runtime disable");

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                        (modsDirectory, baseFileName, disabled) -> {
                            throw injected;
                        }));

        assertSame(injected, thrown);
        assertRestoredMod(mods, "demo.jar", "demo.jar.disabled", content);
        if (canObserveOpenFileDescriptors()) {
            assertFalse(hasOpenFileDescriptorFor(mods.resolve("demo.jar")));
        }
    }

    @Test
    void t51EnablePersistRuntimeExceptionPropagatesAndRollsBack() throws Exception {
        Path game = game("t51");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        byte[] content = utf8("raw-51");
        Files.createDirectories(mods);
        Files.write(mods.resolve("demo.jar.disabled"), content);
        IllegalStateException injected = new IllegalStateException("runtime enable");

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> runLocked(game, "A", "demo.jar", false, VersionIsolationMode.FULL,
                        (modsDirectory, baseFileName, disabled) -> {
                            throw injected;
                        }));

        assertSame(injected, thrown);
        assertRestoredMod(mods, "demo.jar.disabled", "demo.jar", content);
        if (canObserveOpenFileDescriptors()) {
            assertFalse(hasOpenFileDescriptorFor(mods.resolve("demo.jar.disabled")));
        }
    }

    @Test
    void t52DisablePersistAssertionErrorRollsBackAndPropagates() throws Exception {
        Path game = game("t52");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        byte[] content = utf8("raw-52");
        Files.createDirectories(mods);
        Files.write(mods.resolve("demo.jar"), content);
        AssertionError injected = new AssertionError("assertion disable");

        AssertionError thrown = assertThrows(AssertionError.class,
                () -> runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                        (modsDirectory, baseFileName, disabled) -> {
                            throw injected;
                        }));

        assertSame(injected, thrown);
        assertRestoredMod(mods, "demo.jar", "demo.jar.disabled", content);
        if (canObserveOpenFileDescriptors()) {
            assertFalse(hasOpenFileDescriptorFor(mods.resolve("demo.jar")));
        }
    }

    @Test
    void t53EnablePersistAssertionErrorRollsBackAndPropagates() throws Exception {
        Path game = game("t53");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        byte[] content = utf8("raw-53");
        Files.createDirectories(mods);
        Files.write(mods.resolve("demo.jar.disabled"), content);
        AssertionError injected = new AssertionError("assertion enable");

        AssertionError thrown = assertThrows(AssertionError.class,
                () -> runLocked(game, "A", "demo.jar", false, VersionIsolationMode.FULL,
                        (modsDirectory, baseFileName, disabled) -> {
                            throw injected;
                        }));

        assertSame(injected, thrown);
        assertRestoredMod(mods, "demo.jar.disabled", "demo.jar", content);
        if (canObserveOpenFileDescriptors()) {
            assertFalse(hasOpenFileDescriptorFor(mods.resolve("demo.jar.disabled")));
        }
    }

    @Test
    void t54NoMoveEnabledPersistFailureKeepsFile() throws Exception {
        Path game = game("t54");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        byte[] content = utf8("raw-54");
        Files.createDirectories(mods);
        Files.write(mods.resolve("demo.jar"), content);
        IOException injected = new IOException("persist no-move enable");

        IOException thrown = assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", false, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    throw injected;
                }));

        assertSame(injected, thrown);
        assertEquals(0, thrown.getSuppressed().length);
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
        assertArrayEquals(content, Files.readAllBytes(mods.resolve("demo.jar")));
        assertFalse(Files.exists(mods.resolve("demo.jar.disabled")));
        assertNoTransactionTempFiles(mods);
    }

    @Test
    void t55NoMoveDisabledPersistFailureKeepsFile() throws Exception {
        Path game = game("t55");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        byte[] content = utf8("raw-55");
        Files.createDirectories(mods);
        Files.write(mods.resolve("demo.jar.disabled"), content);
        IOException injected = new IOException("persist no-move disable");

        IOException thrown = assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    throw injected;
                }));

        assertSame(injected, thrown);
        assertEquals(0, thrown.getSuppressed().length);
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar.disabled")));
        assertArrayEquals(content, Files.readAllBytes(mods.resolve("demo.jar.disabled")));
        assertFalse(Files.exists(mods.resolve("demo.jar")));
        assertNoTransactionTempFiles(mods);
    }

    @Test
    void t56CorruptLegacyConfigRollsBackAndKeepsConfigBytes() throws Exception {
        Path game = game("t56");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        byte[] content = utf8("raw-56");
        Files.createDirectories(mods);
        Files.write(mods.resolve("demo.jar"), content);
        Path dataDirectory = data("t56");
        writeProperties(dataDirectory, Map.of(DISABLED_MODS_KEY, "{not-json"));
        byte[] settingsBefore = settingsBytes(dataDirectory);
        SettingsService settings = new SettingsService(dataDirectory);

        assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings));

        assertRestoredMod(mods, "demo.jar", "demo.jar.disabled", content);
        assertArrayEquals(settingsBefore, settingsBytes(dataDirectory));
    }

    @Test
    void t57CorruptSnapshotRollsBackAndKeepsConfigBytes() throws Exception {
        Path game = game("t57");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        byte[] content = utf8("raw-57");
        Files.createDirectories(mods);
        Files.write(mods.resolve("demo.jar.disabled"), content);
        Path dataDirectory = data("t57");
        writeProperties(dataDirectory, Map.of(SNAPSHOT_KEY, "{bad"));
        byte[] settingsBefore = settingsBytes(dataDirectory);
        SettingsService settings = new SettingsService(dataDirectory);

        assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", false, VersionIsolationMode.FULL, settings));

        assertRestoredMod(mods, "demo.jar.disabled", "demo.jar", content);
        assertArrayEquals(settingsBefore, settingsBytes(dataDirectory));
    }

    @Test
    void t58CorruptOrFutureHistoryRollsBackAndKeepsConfigBytes() throws Exception {
        int index = 0;
        for (String historyRaw : List.of(
                "{bad", "{\"version\":2,\"processed\":[]}")) {
            index++;
            String name = "t58-" + index;
            Path game = game(name);
            createInstance(game, "A");
            Path mods = modsFull(game, "A");
            byte[] content = utf8("raw-58-" + index);
            Files.createDirectories(mods);
            Files.write(mods.resolve("demo.jar"), content);
            Path dataDirectory = data(name);
            writeProperties(dataDirectory, Map.of(HISTORY_KEY, historyRaw));
            byte[] settingsBefore = settingsBytes(dataDirectory);
            SettingsService settings = new SettingsService(dataDirectory);

            assertThrows(IOException.class, () -> runLocked(
                    game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings));

            assertRestoredMod(mods, "demo.jar", "demo.jar.disabled", content);
            assertArrayEquals(settingsBefore, settingsBytes(dataDirectory));
        }
    }

    @Test
    void t59ForeignFileAtOriginalSourcePreventsRollbackOverwrite() throws Exception {
        runRollbackConflictScenario("t59", new IOException("persist t59"));
    }

    @Test
    void t60TargetReplacedByDifferentForeignFilePreventsRollback() throws Exception {
        Path game = game("t60");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "original-60");
        boolean fileKeyAvailable = fileKeyAvailable(mods.resolve("demo.jar"));
        IOException injected = new IOException("persist t60");

        IOException thrown = assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    Path foreign = modsDirectory.resolve("foreign60.tmp");
                    writeText(foreign, "foreign-60-different");
                    Files.move(
                            foreign,
                            modsDirectory.resolve("demo.jar.disabled"),
                            StandardCopyOption.REPLACE_EXISTING);
                    throw injected;
                }));

        assertSame(injected, thrown);
        assertTrue(thrown.getSuppressed().length >= 1);
        assertTrue(thrown.getSuppressed()[0] instanceof IOException);
        assertEquals("foreign-60-different", readText(mods.resolve("demo.jar.disabled")));
        assertFalse(Files.exists(mods.resolve("demo.jar")));
        assertRollbackConflictResidue(
                mods,
                fileKeyAvailable,
                "original-60",
                null,
                mods.resolve("demo.jar.disabled"));
    }

    @Test
    void t61TargetReplacedBySameContentForeignFilePreventsRollback() throws Exception {
        Path game = game("t61");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "same-content-61");
        boolean fileKeyAvailable = fileKeyAvailable(mods.resolve("demo.jar"));
        IOException injected = new IOException("persist t61");

        IOException thrown = assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    Path foreign = modsDirectory.resolve("foreign61.tmp");
                    writeText(foreign, "same-content-61");
                    Files.move(
                            foreign,
                            modsDirectory.resolve("demo.jar.disabled"),
                            StandardCopyOption.REPLACE_EXISTING);
                    throw injected;
                }));

        assertSame(injected, thrown);
        assertTrue(thrown.getSuppressed().length >= 1);
        assertTrue(thrown.getSuppressed()[0] instanceof IOException);
        assertEquals("same-content-61", readText(mods.resolve("demo.jar.disabled")));
        assertFalse(Files.exists(mods.resolve("demo.jar")));
        assertRollbackConflictResidue(
                mods,
                fileKeyAvailable,
                "same-content-61",
                null,
                mods.resolve("demo.jar.disabled"));
    }

    @Test
    void t62InPlaceModificationOfSameFileBlocksRollbackBySha256() throws Exception {
        Path game = game("t62");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "original-aaaa");
        boolean fileKeyAvailable = fileKeyAvailable(mods.resolve("demo.jar"));
        IOException injected = new IOException("persist t62");

        IOException thrown = assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    Files.writeString(
                            modsDirectory.resolve("demo.jar.disabled"),
                            "original-bbbb",
                            StandardCharsets.UTF_8,
                            StandardOpenOption.TRUNCATE_EXISTING);
                    throw injected;
                }));

        assertSame(injected, thrown);
        assertTrue(thrown.getSuppressed().length >= 1);
        assertTrue(thrown.getSuppressed()[0] instanceof IOException);
        assertTrue(thrown.getSuppressed()[0].getMessage().contains("内容已变化"));
        assertEquals("original-bbbb", readText(mods.resolve("demo.jar.disabled")));
        assertFalse(Files.exists(mods.resolve("demo.jar")));
        assertRollbackConflictResidue(
                mods,
                fileKeyAvailable,
                "original-bbbb",
                mods.resolve("demo.jar.disabled"),
                null);
    }

    @Test
    void t63TargetTurnedIntoSymbolicLinkKeepsExternalFileUnchanged() throws Exception {
        requireSymbolicLinks(root.resolve("capability-symlink-t63"));
        Path game = game("t63");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "original-63");
        boolean fileKeyAvailable = fileKeyAvailable(mods.resolve("demo.jar"));
        Path external = root.resolve("t63/external.jar");
        writeText(external, "external-63");
        IOException injected = new IOException("persist t63");

        IOException thrown = assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    Files.delete(modsDirectory.resolve("demo.jar.disabled"));
                    Files.createSymbolicLink(
                            modsDirectory.resolve("demo.jar.disabled"),
                            external.toAbsolutePath());
                    throw injected;
                }));

        assertSame(injected, thrown);
        assertTrue(thrown.getSuppressed().length >= 1);
        assertTrue(Files.isSymbolicLink(mods.resolve("demo.jar.disabled")));
        assertEquals("external-63", readText(external));
        assertFalse(Files.exists(mods.resolve("demo.jar")));
        assertRollbackConflictResidue(
                mods,
                fileKeyAvailable,
                "original-63",
                null,
                mods.resolve("demo.jar.disabled"));
    }

    @Test
    void t64TargetMovedAwayDoesNotFakeRollbackSuccess() throws Exception {
        Path game = game("t64");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "original-64");
        boolean fileKeyAvailable = fileKeyAvailable(mods.resolve("demo.jar"));
        IOException injected = new IOException("persist t64");

        IOException thrown = assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    Files.move(
                            modsDirectory.resolve("demo.jar.disabled"),
                            modsDirectory.resolve("moved64.tmp"));
                    throw injected;
                }));

        assertSame(injected, thrown);
        assertTrue(thrown.getSuppressed().length >= 1);
        assertTrue(thrown.getSuppressed()[0] instanceof IOException);
        Path moved = mods.resolve("moved64.tmp");
        assertEquals("original-64", readText(moved));
        assertFalse(Files.exists(mods.resolve("demo.jar.disabled")));
        assertFalse(Files.exists(mods.resolve("demo.jar")));
        assertRollbackConflictResidue(
                mods,
                fileKeyAvailable,
                "original-64",
                moved,
                null);
    }

    @Test
    void t65RollbackConflictPreservesOriginalIOExceptionWithSuppressed() throws Exception {
        IOException injected = new IOException("persist t65");
        Throwable thrown = runRollbackConflictScenario("t65", injected);
        assertEquals(1, thrown.getSuppressed().length);
        assertTrue(thrown.getSuppressed()[0] instanceof IOException);
        assertTrue(thrown.getSuppressed()[0].getMessage().contains("已被占用"));
    }

    @Test
    void t66RuntimeExceptionPrimaryWithRollbackConflict() throws Exception {
        IllegalStateException injected = new IllegalStateException("persist t66");
        Throwable thrown = runRollbackConflictScenario("t66", injected);
        assertSame(injected, thrown);
        assertTrue(thrown.getSuppressed()[0] instanceof IOException);
    }

    @Test
    void t67AssertionErrorPrimaryWithRollbackConflict() throws Exception {
        AssertionError injected = new AssertionError("persist t67");
        Throwable thrown = runRollbackConflictScenario("t67", injected);
        assertSame(injected, thrown);
        assertTrue(thrown.getSuppressed()[0] instanceof IOException);
    }

    private Throwable runRollbackConflictScenario(String name, Throwable injected)
            throws Exception {
        Path game = game(name);
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "original-" + name);
        boolean fileKeyAvailable = fileKeyAvailable(mods.resolve("demo.jar"));
        Throwable thrown = assertThrows(Throwable.class, () -> runLocked(
                game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    writeText(modsDirectory.resolve("demo.jar"), "foreign-" + name);
                    throwUnchecked(injected);
                }));
        assertSame(injected, thrown);
        assertTrue(thrown.getSuppressed().length >= 1);
        assertTrue(thrown.getSuppressed()[0] instanceof IOException);
        assertTrue(thrown.getSuppressed()[0].getMessage().contains("已被占用"));
        assertEquals("foreign-" + name, readText(mods.resolve("demo.jar")));
        assertEquals("original-" + name, readText(mods.resolve("demo.jar.disabled")));
        assertRollbackConflictResidue(
                mods,
                fileKeyAvailable,
                "original-" + name,
                mods.resolve("demo.jar.disabled"),
                mods.resolve("demo.jar"));
        return thrown;
    }

    private static void throwUnchecked(Throwable failure) throws IOException {
        if (failure instanceof IOException io) {
            throw io;
        }
        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        throw new IOException(failure);
    }

    private static void assertRestoredMod(
            Path modsDirectory,
            String expectedName,
            String absentName,
            byte[] expectedBytes
    ) throws IOException {
        assertTrue(Files.isRegularFile(modsDirectory.resolve(expectedName)));
        assertArrayEquals(
                expectedBytes,
                Files.readAllBytes(modsDirectory.resolve(expectedName)));
        assertFalse(Files.exists(
                modsDirectory.resolve(absentName), LinkOption.NOFOLLOW_LINKS));
        assertNoTransactionTempFiles(modsDirectory);
    }

    @Test
    void t69NewConfigMissingDisableCreatesExplicitDisabled() throws Exception {
        Path game = game("t69");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");
        Path dataDirectory = data("t69");
        SettingsService settings = new SettingsService(dataDirectory);

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings);

        assertTrue(settings.configuredDisabledModsForDirectory(
                game, "A", mods).contains("demo.jar"));
        String snapshot = readProperties(dataDirectory).getProperty(SNAPSHOT_KEY);
        assertNotNull(snapshot);
        assertTrue(snapshot.contains("demo.jar"));
        assertTrue(snapshot.contains("DISABLED"));
    }

    @Test
    void t70NewConfigMissingEnableCreatesExplicitEnabled() throws Exception {
        Path game = game("t70");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar.disabled"), "raw");
        Path dataDirectory = data("t70");
        SettingsService settings = new SettingsService(dataDirectory);

        runLocked(game, "A", "demo.jar", false, VersionIsolationMode.FULL, settings);

        assertFalse(settings.configuredDisabledModsForDirectory(
                game, "A", mods).contains("demo.jar"));
        String snapshot = readProperties(dataDirectory).getProperty(SNAPSHOT_KEY);
        assertNotNull(snapshot);
        assertTrue(snapshot.contains("demo.jar"));
        assertTrue(snapshot.contains("ENABLED"));
    }

    @Test
    void t71ExplicitEnabledOverridesLegacyDisabledRecord() throws Exception {
        Path game = game("t71");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        Path dataDirectory = data("t71");
        SettingsService settings = new SettingsService(dataDirectory);
        settings.setModDisabled(game, "A", "demo.jar", true);
        assertTrue(settings.disabledMods(game, "A").contains("demo.jar"));
        writeText(mods.resolve("demo.jar.disabled"), "raw");

        runLocked(game, "A", "demo.jar", false, VersionIsolationMode.FULL, settings);

        assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
        assertFalse(settings.configuredDisabledModsForDirectory(
                game, "A", mods).contains("demo.jar"));
    }

    @Test
    void t72LegacyRawStringStaysUnchangedAfterToggle() throws Exception {
        Path game = game("t72");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        Path dataDirectory = data("t72");
        SettingsService settings = new SettingsService(dataDirectory);
        settings.setModDisabled(game, "A", "legacy.jar", true);
        String legacyBefore = readProperties(dataDirectory).getProperty(DISABLED_MODS_KEY);
        assertNotNull(legacyBefore);
        writeText(mods.resolve("demo.jar.disabled"), "raw");

        runLocked(game, "A", "demo.jar", false, VersionIsolationMode.FULL, settings);

        assertEquals(legacyBefore,
                readProperties(dataDirectory).getProperty(DISABLED_MODS_KEY));
    }

    @Test
    void t73HistoryRawStringStaysUnchangedAfterToggle() throws Exception {
        Path game = game("t73");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        Path dataDirectory = data("t73");
        String historyBefore = "{\"version\":1,\"processed\":[{\"legacyInstanceKey\":"
                + "\"legacy-key\",\"legacyFileName\":\"old.jar\"}]}";
        writeProperties(dataDirectory, Map.of(HISTORY_KEY, historyBefore));
        SettingsService settings = new SettingsService(dataDirectory);
        writeText(mods.resolve("demo.jar"), "raw");

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings);

        assertEquals(historyBefore,
                readProperties(dataDirectory).getProperty(HISTORY_KEY));
    }

    @Test
    void t74ToggleDoesNotCreateMigrationHistory() throws Exception {
        Path game = game("t74");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        Path dataDirectory = data("t74");
        SettingsService settings = new SettingsService(dataDirectory);
        writeText(mods.resolve("demo.jar"), "raw");

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings);
        runLocked(game, "A", "demo.jar", false, VersionIsolationMode.FULL, settings);

        assertNull(readProperties(dataDirectory).getProperty(HISTORY_KEY));
    }

    @Test
    void t75NoneAndFullSameFileStatesStayIndependent() throws Exception {
        Path game = game("t75");
        createInstance(game, "A");
        Path noneMods = modsNone(game);
        Path fullMods = modsFull(game, "A");
        writeText(noneMods.resolve("demo.jar"), "none");
        writeText(fullMods.resolve("demo.jar"), "full");
        SettingsService settings = new SettingsService(data("t75"));

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.NONE, settings);
        runLocked(game, "A", "demo.jar", false, VersionIsolationMode.FULL, settings);

        assertTrue(Files.isRegularFile(noneMods.resolve("demo.jar.disabled")));
        assertTrue(settings.configuredDisabledModsForDirectory(
                game, "A", noneMods).contains("demo.jar"));
        assertTrue(Files.isRegularFile(fullMods.resolve("demo.jar")));
        assertFalse(settings.configuredDisabledModsForDirectory(
                game, "A", fullMods).contains("demo.jar"));
    }

    @Test
    void t76InspectorShowsToggleDisabledResult() throws Exception {
        Path game = game("t76");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");
        SettingsService settings = new SettingsService(data("t76"));

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings);

        InstanceDetails details = InstanceInspector.inspectWithModState(
                game,
                "A",
                VersionIsolationMode.FULL,
                modsDirectory -> settings.configuredDisabledModsForDirectory(
                        game, "A", modsDirectory));
        assertFalse(findMod(details, "demo.jar").enabled());
    }

    @Test
    void t77InspectorShowsToggleEnabledResult() throws Exception {
        Path game = game("t77");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar.disabled"), "raw");
        SettingsService settings = new SettingsService(data("t77"));

        runLocked(game, "A", "demo.jar", false, VersionIsolationMode.FULL, settings);

        InstanceDetails details = InstanceInspector.inspectWithModState(
                game,
                "A",
                VersionIsolationMode.FULL,
                modsDirectory -> settings.configuredDisabledModsForDirectory(
                        game, "A", modsDirectory));
        assertTrue(findMod(details, "demo.jar").enabled());
    }

    @Test
    void t78UnrelatedSettingsOtherModsAndExistingBackupsStayUnchanged() throws Exception {
        Path game = game("t78");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "demo");
        writeText(mods.resolve("other.jar"), "other");
        Path dataDirectory = data("t78");
        String accountsJson = "{\"instance\":\"account-78\"}";
        writeProperties(dataDirectory, Map.of(
                "defaultAccountId", "account-78",
                "instanceAccounts", accountsJson,
                "downloadConcurrency", "4",
                "unknownKey", "keep-me"));
        Path existingBackup = dataDirectory.resolve(
                "settings.properties.pre-update-existing.bak");
        Files.writeString(existingBackup, "existing-backup");
        byte[] backupBefore = Files.readAllBytes(existingBackup);
        SettingsService settings = new SettingsService(dataDirectory);

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings);
        runLocked(game, "A", "demo.jar", false, VersionIsolationMode.FULL, settings);
        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings);

        assertEquals("other", readText(mods.resolve("other.jar")));
        Properties loaded = readProperties(dataDirectory);
        assertEquals("account-78", loaded.getProperty("defaultAccountId"));
        assertEquals(accountsJson, loaded.getProperty("instanceAccounts"));
        assertEquals("4", loaded.getProperty("downloadConcurrency"));
        assertEquals("keep-me", loaded.getProperty("unknownKey"));
        assertArrayEquals(backupBefore, Files.readAllBytes(existingBackup));
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar.disabled")));
        assertNoTransactionTempFiles(mods);
    }

    @Test
    void t79FileKeyPreservedAcrossMove() throws Exception {
        Path game = game("t79");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw-79");
        String shaBefore = HashVerifier.sha256(mods.resolve("demo.jar"));
        BasicFileAttributes before = Files.readAttributes(
                mods.resolve("demo.jar"),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        Assumptions.assumeTrue(fileKeyForTest(before) != null,
                "当前平台不提供 fileKey，T79 身份记录在隔离副本验证");

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                new SettingsService(data("t79")));

        BasicFileAttributes after = Files.readAttributes(
                mods.resolve("demo.jar.disabled"),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        assertEquals(fileKeyForTest(before), fileKeyForTest(after));
        assertEquals(before.size(), after.size());
        assertEquals(
                shaBefore,
                HashVerifier.sha256(mods.resolve("demo.jar.disabled")));
        assertEquals(List.of("demo.jar.disabled"), entryNames(mods));
        assertNoTransactionTempFiles(mods);
    }

    @Test
    void t80FileKeyUnavailableUsesHardLinkAndRollsBackNormally() throws Exception {
        requireNoFileKey(root.resolve("capability-nofilekey-t80"));
        requireHardLinks(root.resolve("capability-hardlink-t80"));
        Path game = game("t80");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw-80");
        IOException injected = new IOException("persist t80");

        IOException thrown = assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    throw injected;
                }));

        assertSame(injected, thrown);
        assertEquals(0, thrown.getSuppressed().length);
        assertRestoredMod(mods, "demo.jar", "demo.jar.disabled", utf8("raw-80"));
    }

    @Test
    void t81FileKeyUnavailableSameContentForeignTargetBlocksRollback() throws Exception {
        requireNoFileKey(root.resolve("capability-nofilekey-t81"));
        requireHardLinks(root.resolve("capability-hardlink-t81"));
        Path game = game("t81");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "same-81");
        boolean fileKeyAvailable = fileKeyAvailable(mods.resolve("demo.jar"));
        IOException injected = new IOException("persist t81");

        IOException thrown = assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    Path foreign = modsDirectory.resolve("foreign81.tmp");
                    writeText(foreign, "same-81");
                    Files.move(
                            foreign,
                            modsDirectory.resolve("demo.jar.disabled"),
                            StandardCopyOption.REPLACE_EXISTING);
                    throw injected;
                }));

        assertSame(injected, thrown);
        assertTrue(thrown.getSuppressed().length >= 1);
        assertEquals("same-81", readText(mods.resolve("demo.jar.disabled")));
        assertFalse(Files.exists(mods.resolve("demo.jar")));
        assertRollbackConflictResidue(
                mods,
                fileKeyAvailable,
                "same-81",
                null,
                mods.resolve("demo.jar.disabled"));
    }

    @Test
    void t82FileKeyUnavailableAndHardLinkUnsupportedConservativelyRejects()
            throws Exception {
        requireNoFileKey(root.resolve("capability-nofilekey-t82"));
        requireHardLinksUnsupported(root.resolve("capability-hardlink-t82"));
        Path game = game("t82");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw-82");
        AtomicInteger calls = new AtomicInteger();

        assertRejected(IOException.class, data("t82"), mods, calls,
                () -> runLocked(game, "A", "demo.jar", true,
                        VersionIsolationMode.FULL, counting(calls)));
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
        assertEquals("raw-82", readText(mods.resolve("demo.jar")));
        assertFalse(Files.exists(mods.resolve("demo.jar.disabled")));
    }

    @Test
    void t84OperationRecoversAfterFailure() throws Exception {
        Path game = game("t84");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw-84");
        Path dataDirectory = data("t84");
        SettingsService settings = new SettingsService(dataDirectory);

        assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    throw new IOException("inject once");
                }));
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings);

        assertTrue(Files.isRegularFile(mods.resolve("demo.jar.disabled")));
        assertFalse(Files.exists(mods.resolve("demo.jar")));
        assertTrue(settings.configuredDisabledModsForDirectory(
                game, "A", mods).contains("demo.jar"));
        assertNoTransactionTempFiles(mods);
    }

    @Test
    void t85UnicodeEmojiAndBackslashSpecialDirectoryWorks() throws Exception {
        Path specialRoot = root.resolve("特殊-😀");
        Path game = specialRoot.resolve("游戏\\目录").toAbsolutePath().normalize();
        Path dataDirectory = specialRoot.resolve("配置\\数据")
                .toAbsolutePath().normalize();
        String instance = "实例😀";
        createInstance(game, instance);
        Path mods = modsFull(game, instance);
        String name = "中文 模组😀.jar";
        writeText(mods.resolve(name), "special-85");
        SettingsService settings = new SettingsService(dataDirectory);

        runLocked(game, instance, name, true, VersionIsolationMode.FULL, settings);
        assertTrue(Files.isRegularFile(mods.resolve(name + ".disabled")));
        assertFalse(Files.exists(mods.resolve(name)));

        runLocked(game, instance, name, false, VersionIsolationMode.FULL, settings);
        assertTrue(Files.isRegularFile(mods.resolve(name)));
        assertEquals("special-85", readText(mods.resolve(name)));
        assertNoTransactionTempFiles(mods);
    }

    @Test
    void t89SymlinkProbeExistingTargetFailsWithoutSkip() throws Exception {
        Path capability = root.resolve("capability-symlink-t89");
        Files.createDirectories(capability);
        ensureSymbolicLinkSupport(capability);
        Path existing = capability.resolve("existing.jar");
        Path target = capability.resolve("target.jar");
        writeText(existing, "existing");
        writeText(target, "target");

        assertThrows(FileAlreadyExistsException.class,
                () -> createVerifiedSymbolicLink(existing, target));
    }

    @Test
    void t90SymlinkProbeOrdinaryIOExceptionIsNotSwallowed() throws Exception {
        Path rootT90 = root.resolve("t90");
        Path parentFile = rootT90.resolve("parent-file");
        Path target = rootT90.resolve("target.jar");
        writeText(parentFile, "not-a-directory");
        writeText(target, "target");

        assertThrows(FileAlreadyExistsException.class,
                () -> createSymbolicLinkOrSkip(parentFile.resolve("link.jar"), target));

        Path probeDirectory = rootT90.resolve("io-probe");
        Files.createDirectories(probeDirectory);
        IOException ordinary = new IOException("ordinary symlink probe failure");
        IOException thrown = assertThrows(IOException.class,
                () -> ensureSymbolicLinkSupport(probeDirectory,
                        (link, linkTarget) -> {
                            throw ordinary;
                        }));
        assertSame(ordinary, thrown);
        assertEquals(List.of(), entryNames(probeDirectory));
    }

    @Test
    void t91FileKeyUnavailableWithHardLinkCompletesWithoutFalseFailure()
            throws Exception {
        requireNoFileKey(root.resolve("capability-nofilekey-t91"));
        requireHardLinks(root.resolve("capability-hardlink-t91"));
        Path game = game("t91");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw-91");
        SettingsService settings = new SettingsService(data("t91"));

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings);

        assertEquals(List.of("demo.jar.disabled"), entryNames(mods));
        assertEquals("raw-91", readText(mods.resolve("demo.jar.disabled")));
        assertTrue(settings.configuredDisabledModsForDirectory(
                game, "A", mods).contains("demo.jar"));
        assertNoTransactionTempFiles(mods);
    }

    @Test
    void t93DeleteRecreateSameContentDisableDoesNotRollbackForeign() throws Exception {
        runDeleteRecreateRollbackScenario(
                "t93", true, "demo.jar", "demo.jar.disabled");
    }

    @Test
    void t94DeleteRecreateSameContentEnableDoesNotRollbackForeign() throws Exception {
        runDeleteRecreateRollbackScenario(
                "t94", false, "demo.jar.disabled", "demo.jar");
    }

    @Test
    void t95SameSizeContentForeignWithIndependentWitnessRejected() throws Exception {
        requireHardLinks(root.resolve("capability-hardlink-t95"));
        Path game = game("t95");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        String content = "same-95";
        writeText(mods.resolve("demo.jar"), content);
        BasicFileAttributes originalAttributes = Files.readAttributes(
                mods.resolve("demo.jar"),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        Object originalFileKey = fileKeyForTest(originalAttributes);
        boolean fileKeyAvailable = originalFileKey != null;
        Path witness = root.resolve("t95/foreign-witness.jar");
        writeText(witness, content);
        if (fileKeyAvailable) {
            Object witnessFileKey = fileKeyForTest(Files.readAttributes(
                    witness, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
            assertNotNull(witnessFileKey);
            assertFalse(originalFileKey.equals(witnessFileKey));
        }
        IOException injected = new IOException("persist t95");

        IOException thrown = assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    Path target = modsDirectory.resolve("demo.jar.disabled");
                    Files.delete(target);
                    Files.createLink(target, witness);
                    throw injected;
                }));

        assertSame(injected, thrown);
        assertTrue(thrown.getSuppressed().length >= 1);
        Path target = mods.resolve("demo.jar.disabled");
        assertEquals(content, readText(target));
        assertEquals(content, readText(witness));
        assertTrue(Files.isSameFile(target, witness));
        assertFalse(Files.exists(mods.resolve("demo.jar"), LinkOption.NOFOLLOW_LINKS));
        assertRollbackConflictResidue(mods, fileKeyAvailable, content, null, target);
    }

    @Test
    void t96SourceChannelHeldDuringPersistAndClosedAfter() throws Exception {
        Assumptions.assumeTrue(canObserveOpenFileDescriptors(),
                "当前平台无法通过 /proc/self/fd 观察只读句柄");
        Path game = game("t96");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw-96");
        Path target = mods.resolve("demo.jar.disabled");
        AtomicBoolean observed = new AtomicBoolean();

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    assertTrue(hasOpenFileDescriptorFor(target),
                            "配置回调期间必须保持源文件只读句柄");
                    observed.set(true);
                });

        assertTrue(observed.get());
        assertFalse(hasOpenFileDescriptorFor(target),
                "完整事务结束后必须释放源文件只读句柄");
        assertEquals(List.of("demo.jar.disabled"), entryNames(mods));
        assertNoTransactionTempFiles(mods);
    }

    @Test
    void t97FileRemainsOperableAfterSuccess() throws Exception {
        Path game = game("t97");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw-97");
        SettingsService settings = new SettingsService(data("t97"));

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings);
        Path disabled = mods.resolve("demo.jar.disabled");
        assertTrue(Files.isRegularFile(disabled));
        assertNoTransactionTempFiles(mods);
        if (canObserveOpenFileDescriptors()) {
            assertFalse(hasOpenFileDescriptorFor(disabled));
        }

        Path moved = mods.resolve("moved-97.tmp");
        Files.move(disabled, moved);
        assertEquals("raw-97", readText(moved));
        Files.move(moved, disabled);
        Files.delete(disabled);
        writeText(mods.resolve("demo.jar"), "raw-97b");

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings);
        assertTrue(Files.isRegularFile(disabled));
        runLocked(game, "A", "demo.jar", false, VersionIsolationMode.FULL, settings);
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
        assertEquals("raw-97b", readText(mods.resolve("demo.jar")));
        assertFalse(settings.configuredDisabledModsForDirectory(
                game, "A", mods).contains("demo.jar"));
        assertNoTransactionTempFiles(mods);
    }

    @Test
    void t98FileRemainsOperableAfterRollback() throws Exception {
        Path game = game("t98");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        byte[] content = utf8("raw-98");
        Files.createDirectories(mods);
        Files.write(mods.resolve("demo.jar.disabled"), content);
        SettingsService settings = new SettingsService(data("t98"));
        IOException injected = new IOException("persist t98");

        IOException thrown = assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", false, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    throw injected;
                }));

        assertSame(injected, thrown);
        assertRestoredMod(mods, "demo.jar.disabled", "demo.jar", content);
        if (canObserveOpenFileDescriptors()) {
            assertFalse(hasOpenFileDescriptorFor(mods.resolve("demo.jar.disabled")));
        }

        runLocked(game, "A", "demo.jar", false, VersionIsolationMode.FULL, settings);
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings);
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar.disabled")));
        assertNoTransactionTempFiles(mods);
    }

    @Test
    void t99PreMoveFailureReleasesResources() throws Exception {
        Path game = game("t99");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw-99");
        Files.createDirectories(mods.resolve("demo.jar.disabled"));
        AtomicInteger calls = new AtomicInteger();

        assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                counting(calls)));

        assertEquals(0, calls.get());
        assertEquals(List.of("demo.jar", "demo.jar.disabled"), entryNames(mods));
        assertEquals("raw-99", readText(mods.resolve("demo.jar")));
        assertTrue(Files.isDirectory(mods.resolve("demo.jar.disabled")));
        assertNoTransactionTempFiles(mods);
        if (canObserveOpenFileDescriptors()) {
            assertFalse(hasOpenFileDescriptorFor(mods.resolve("demo.jar")));
        }

        Files.delete(mods.resolve("demo.jar.disabled"));
        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                new SettingsService(data("t99")));
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar.disabled")));
        assertFalse(Files.exists(mods.resolve("demo.jar")));
        assertNoTransactionTempFiles(mods);
    }

    @Test
    void t100CommitCleanupDoesNotDeleteReplacedIdentityFile() throws Exception {
        CommitTamperFixture fixture = runCommitWithCredentialTamper(
                "t100", "raw-100", IDENTITY_LINK_PREFIX,
                (credential, modsDirectory) -> {
                    Files.delete(credential);
                    writeText(credential, "foreign-100");
                });

        assertTrue(Files.isRegularFile(fixture.identityLink()));
        assertEquals("foreign-100", readText(fixture.identityLink()));
        assertCredentialMatches(fixture.auxiliaryLink(), fixture.target(), "raw-100");
        assertNoAtomicTempFiles(fixture.mods());
    }

    @Test
    void t101CommitCleanupDoesNotDeleteReplacedIdentityDirectory() throws Exception {
        CommitTamperFixture fixture = runCommitWithCredentialTamper(
                "t101", "raw-101", IDENTITY_LINK_PREFIX,
                (credential, modsDirectory) -> {
                    Files.delete(credential);
                    Files.createDirectory(credential);
                });

        assertTrue(Files.isDirectory(fixture.identityLink()));
        assertEquals(List.of(), entryNames(fixture.identityLink()));
        assertCredentialMatches(fixture.auxiliaryLink(), fixture.target(), "raw-101");
        assertNoAtomicTempFiles(fixture.mods());
    }

    @Test
    void t102CommitCleanupDoesNotDeleteReplacedIdentitySymlink() throws Exception {
        requireSymbolicLinks(root.resolve("capability-symlink-t102"));
        Path external = root.resolve("t102/external.jar");
        writeText(external, "external-102");
        CommitTamperFixture fixture = runCommitWithCredentialTamper(
                "t102", "raw-102", IDENTITY_LINK_PREFIX,
                (credential, modsDirectory) -> {
                    Files.delete(credential);
                    Files.createSymbolicLink(credential, external.toAbsolutePath());
                });

        assertTrue(Files.isSymbolicLink(fixture.identityLink()));
        assertEquals("external-102", readText(external));
        assertCredentialMatches(fixture.auxiliaryLink(), fixture.target(), "raw-102");
        assertNoAtomicTempFiles(fixture.mods());
    }

    @Test
    void t103CommitCleanupDoesNotDeleteDanglingIdentitySymlink() throws Exception {
        requireSymbolicLinks(root.resolve("capability-symlink-t103"));
        Path missingTarget = root.resolve("t103/missing.jar");
        CommitTamperFixture fixture = runCommitWithCredentialTamper(
                "t103", "raw-103", IDENTITY_LINK_PREFIX,
                (credential, modsDirectory) -> {
                    Files.delete(credential);
                    Files.createSymbolicLink(credential, missingTarget.toAbsolutePath());
                });

        assertTrue(Files.isSymbolicLink(fixture.identityLink()));
        assertFalse(Files.exists(fixture.identityLink()));
        assertCredentialMatches(fixture.auxiliaryLink(), fixture.target(), "raw-103");
        assertNoAtomicTempFiles(fixture.mods());
    }

    @Test
    void t104CommitCleanupDoesNotDeleteSameContentForeignIdentityFile()
            throws Exception {
        CommitTamperFixture fixture = runCommitWithCredentialTamper(
                "t104", "raw-104", IDENTITY_LINK_PREFIX,
                (credential, modsDirectory) -> {
                    Path foreign = modsDirectory.resolve("foreign104.tmp");
                    writeText(foreign, "raw-104");
                    Files.delete(credential);
                    Files.move(foreign, credential);
                });

        assertTrue(Files.isRegularFile(fixture.identityLink()));
        assertEquals("raw-104", readText(fixture.identityLink()));
        assertFalse(Files.isSameFile(fixture.identityLink(), fixture.target()));
        assertCredentialMatches(fixture.auxiliaryLink(), fixture.target(), "raw-104");
        assertNoAtomicTempFiles(fixture.mods());
    }

    @Test
    void t105CommitCleanupDoesNotDeleteOtherFileWhenIdentityDisappeared()
            throws Exception {
        CommitTamperFixture fixture = runCommitWithCredentialTamper(
                "t105", "raw-105", IDENTITY_LINK_PREFIX,
                (credential, modsDirectory) -> {
                    Files.delete(credential);
                    writeText(modsDirectory.resolve("other105.jar"), "other-105");
                });

        assertFalse(Files.exists(fixture.identityLink(), LinkOption.NOFOLLOW_LINKS));
        assertEquals("other-105", readText(fixture.mods().resolve("other105.jar")));
        assertCredentialMatches(fixture.auxiliaryLink(), fixture.target(), "raw-105");
        assertNoAtomicTempFiles(fixture.mods());
    }

    @Test
    void t106RollbackRejectsTargetAndIdentityReplacedBySameForeignHardLinks()
            throws Exception {
        IOException injected = new IOException("persist t106");
        RollbackTamperFixture fixture = runRollbackWithCredentialTamper(
                "t106", "same-106",
                (modsDirectory, target, identityLink, auxiliaryLink) -> {
                    Path foreign = modsDirectory.resolve("foreign106.tmp");
                    writeText(foreign, "same-106");
                    Files.delete(target);
                    Files.delete(identityLink);
                    Files.createLink(target, foreign);
                    Files.createLink(identityLink, foreign);
                    Files.delete(foreign);
                },
                injected);

        assertTrue(Files.isRegularFile(fixture.target()));
        assertEquals("same-106", readText(fixture.target()));
        assertTrue(Files.isRegularFile(fixture.identityLink()));
        assertTrue(Files.isSameFile(fixture.target(), fixture.identityLink()));
        assertFalse(Files.isSameFile(fixture.target(), fixture.auxiliaryLink()));
        assertEquals("same-106", readText(fixture.auxiliaryLink()));
        assertNoAtomicTempFiles(fixture.mods());
    }

    @Test
    void t107RollbackPreservesRecoveryCredentialWhenOnlyTargetReplaced()
            throws Exception {
        IOException injected = new IOException("persist t107");
        RollbackTamperFixture fixture = runRollbackWithCredentialTamper(
                "t107", "raw-107",
                (modsDirectory, target, identityLink, auxiliaryLink) -> {
                    Path foreign = modsDirectory.resolve("foreign107.tmp");
                    writeText(foreign, "foreign-107");
                    Files.delete(target);
                    Files.move(foreign, target);
                },
                injected);

        assertEquals("foreign-107", readText(fixture.target()));
        assertTrue(Files.isRegularFile(fixture.identityLink()));
        assertTrue(Files.isRegularFile(fixture.auxiliaryLink()));
        assertEquals("raw-107", readText(fixture.identityLink()));
        assertEquals("raw-107", readText(fixture.auxiliaryLink()));
        assertTrue(Files.isSameFile(fixture.identityLink(), fixture.auxiliaryLink()));
        assertFalse(Files.isSameFile(fixture.identityLink(), fixture.target()));
        assertNoAtomicTempFiles(fixture.mods());
    }

    @Test
    void t108RollbackDoesNotDeleteReplacedIdentityCredential() throws Exception {
        IOException injected = new IOException("persist t108");
        RollbackTamperFixture fixture = runRollbackWithCredentialTamper(
                "t108", "raw-108",
                (modsDirectory, target, identityLink, auxiliaryLink) -> {
                    Files.delete(identityLink);
                    writeText(identityLink, "foreign-108");
                },
                injected);

        assertEquals("raw-108", readText(fixture.target()));
        assertTrue(Files.isRegularFile(fixture.identityLink()));
        assertEquals("foreign-108", readText(fixture.identityLink()));
        assertFalse(Files.isSameFile(fixture.identityLink(), fixture.target()));
        assertCredentialMatches(fixture.auxiliaryLink(), fixture.target(), "raw-108");
        assertNoAtomicTempFiles(fixture.mods());
    }

    @Test
    void t113SuccessFailureSuccessKeepsConsistentState() throws Exception {
        Path game = game("t113");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw-113");
        SettingsService settings = new SettingsService(data("t113"));

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings);
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar.disabled")));
        assertTrue(settings.configuredDisabledModsForDirectory(
                game, "A", mods).contains("demo.jar"));

        IOException injected = new IOException("persist t113");
        IOException thrown = assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", false, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    throw injected;
                }));
        assertSame(injected, thrown);
        assertRestoredMod(mods, "demo.jar.disabled", "demo.jar", utf8("raw-113"));
        assertTrue(settings.configuredDisabledModsForDirectory(
                game, "A", mods).contains("demo.jar"));

        runLocked(game, "A", "demo.jar", false, VersionIsolationMode.FULL, settings);
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
        assertEquals("raw-113", readText(mods.resolve("demo.jar")));
        assertFalse(settings.configuredDisabledModsForDirectory(
                game, "A", mods).contains("demo.jar"));
        assertNoTransactionTempFiles(mods);
    }

    @Test
    void t116FileKeyUnavailableHardLinkLifecycle() throws Exception {
        requireNoFileKey(root.resolve("capability-nofilekey-t116"));
        requireHardLinks(root.resolve("capability-hardlink-t116"));
        Path game = game("t116");
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), "raw-116");
        SettingsService settings = new SettingsService(data("t116"));

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL, settings);
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar.disabled")));
        assertTrue(settings.configuredDisabledModsForDirectory(
                game, "A", mods).contains("demo.jar"));
        assertNoTransactionTempFiles(mods);

        IOException injected = new IOException("persist t116");
        IOException thrown = assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", false, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    throw injected;
                }));
        assertSame(injected, thrown);
        assertEquals(0, thrown.getSuppressed().length);
        assertRestoredMod(mods, "demo.jar.disabled", "demo.jar", utf8("raw-116"));
        assertTrue(settings.configuredDisabledModsForDirectory(
                game, "A", mods).contains("demo.jar"));

        runLocked(game, "A", "demo.jar", false, VersionIsolationMode.FULL, settings);
        assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
        assertEquals("raw-116", readText(mods.resolve("demo.jar")));
        assertFalse(settings.configuredDisabledModsForDirectory(
                game, "A", mods).contains("demo.jar"));
        assertNoTransactionTempFiles(mods);
    }

    @Test
    void t117CommitCleanupDoesNotDeleteReplacedAuxiliaryCredential()
            throws Exception {
        CommitTamperFixture fixture = runCommitWithCredentialTamper(
                "t117", "raw-117", AUXILIARY_LINK_PREFIX,
                (credential, modsDirectory) -> {
                    Files.delete(credential);
                    writeText(credential, "foreign-117");
                });

        assertTrue(Files.isRegularFile(fixture.auxiliaryLink()));
        assertEquals("foreign-117", readText(fixture.auxiliaryLink()));
        assertFalse(Files.isSameFile(fixture.auxiliaryLink(), fixture.target()));
        assertCredentialMatches(fixture.identityLink(), fixture.target(), "raw-117");
        assertNoAtomicTempFiles(fixture.mods());
    }

    @Test
    void t118CommitCleanupFailureDoesNotRollbackCommittedState() throws Exception {
        CommitTamperFixture fixture = runCommitWithCredentialTamper(
                "t118", "raw-118", IDENTITY_LINK_PREFIX,
                (credential, modsDirectory) -> {
                    Files.delete(credential);
                    Files.createDirectory(credential);
                    writeText(credential.resolve("child.txt"), "keep-118");
                });

        assertTrue(Files.isDirectory(fixture.identityLink()));
        assertEquals("keep-118", readText(fixture.identityLink().resolve("child.txt")));
        assertCredentialMatches(fixture.auxiliaryLink(), fixture.target(), "raw-118");
        assertTrue(fixture.settings().configuredDisabledModsForDirectory(
                fixture.game(), "A", fixture.mods()).contains("demo.jar"));
        assertNoAtomicTempFiles(fixture.mods());
    }

    @Test
    void t139HardLinkProbeIoFailureIsNotSwallowed() throws Exception {
        requireHardLinks(root.resolve("capability-hardlink-t139-independent"));
        Path probeDirectory = root.resolve("capability-hardlink-t139");
        Files.createDirectories(probeDirectory);
        writeText(probeDirectory.resolve("hardlink-source"), "probe");
        writeText(probeDirectory.resolve("hardlink-link"), "existing");

        assertThrows(FileAlreadyExistsException.class,
                () -> requireHardLinks(probeDirectory));
    }

    private static InstanceMod findMod(InstanceDetails details, String fileName) {
        return details.mods().stream()
                .filter(mod -> mod.fileName().equals(fileName))
                .findFirst()
                .orElseThrow();
    }

    private void runDeleteRecreateRollbackScenario(
            String name,
            boolean disabled,
            String initialName,
            String targetName
    ) throws Exception {
        Path game = game(name);
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        String content = "same-" + name;
        writeText(mods.resolve(initialName), content);
        BasicFileAttributes originalAttributes = Files.readAttributes(
                mods.resolve(initialName),
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        Object originalFileKey = fileKeyForTest(originalAttributes);
        boolean fileKeyAvailable = originalFileKey != null;
        if (!fileKeyAvailable) {
            requireHardLinks(root.resolve("capability-hardlink-" + name));
        }
        AtomicReference<Object> recreatedFileKey = new AtomicReference<>();
        IOException injected = new IOException("persist " + name);

        IOException thrown = assertThrows(IOException.class, () -> runLocked(
                game, "A", "demo.jar", disabled, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, value) -> {
                    Path target = modsDirectory.resolve(targetName);
                    Files.delete(target);
                    writeText(target, content);
                    BasicFileAttributes recreated = Files.readAttributes(
                            target,
                            BasicFileAttributes.class,
                            LinkOption.NOFOLLOW_LINKS);
                    recreatedFileKey.set(fileKeyForTest(recreated));
                    throw injected;
                }));

        assertSame(injected, thrown);
        assertTrue(thrown.getSuppressed().length >= 1);
        if (fileKeyAvailable) {
            assertNotNull(recreatedFileKey.get());
            assertFalse(originalFileKey.equals(recreatedFileKey.get()),
                    "持有只读句柄期间重新创建的文件不应复用原始 fileKey");
        }
        Path target = mods.resolve(targetName);
        assertEquals(content, readText(target));
        assertFalse(Files.exists(
                mods.resolve(initialName), LinkOption.NOFOLLOW_LINKS));
        assertRollbackConflictResidue(mods, fileKeyAvailable, content, null, target);
    }

    private CommitTamperFixture runCommitWithCredentialTamper(
            String name,
            String content,
            String tamperedPrefix,
            CredentialMutation mutation
    ) throws Exception {
        requireNoFileKey(root.resolve("capability-nofilekey-" + name));
        requireHardLinks(root.resolve("capability-hardlink-" + name));
        Path game = game(name);
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), content);
        SettingsService settings = new SettingsService(data(name));
        AtomicReference<Path> identityReference = new AtomicReference<>();
        AtomicReference<Path> auxiliaryReference = new AtomicReference<>();

        runLocked(game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    Path identityLink = singleCredential(
                            modsDirectory, IDENTITY_LINK_PREFIX);
                    Path auxiliaryLink = singleCredential(
                            modsDirectory, AUXILIARY_LINK_PREFIX);
                    identityReference.set(identityLink);
                    auxiliaryReference.set(auxiliaryLink);
                    Path tampered = IDENTITY_LINK_PREFIX.equals(tamperedPrefix)
                            ? identityLink
                            : auxiliaryLink;
                    mutation.apply(tampered, modsDirectory);
                    settings.setModDisabledForDirectory(
                            modsDirectory, baseFileName, disabled);
                });

        Path target = mods.resolve("demo.jar.disabled");
        assertEquals(content, readText(target));
        assertTrue(settings.configuredDisabledModsForDirectory(
                game, "A", mods).contains("demo.jar"));
        assertNoAtomicTempFiles(mods);
        return new CommitTamperFixture(
                game,
                mods,
                target,
                identityReference.get(),
                auxiliaryReference.get(),
                settings);
    }

    private RollbackTamperFixture runRollbackWithCredentialTamper(
            String name,
            String content,
            RollbackMutation mutation,
            Throwable injected
    ) throws Exception {
        requireNoFileKey(root.resolve("capability-nofilekey-" + name));
        requireHardLinks(root.resolve("capability-hardlink-" + name));
        Path game = game(name);
        createInstance(game, "A");
        Path mods = modsFull(game, "A");
        writeText(mods.resolve("demo.jar"), content);
        AtomicReference<Path> identityReference = new AtomicReference<>();
        AtomicReference<Path> auxiliaryReference = new AtomicReference<>();

        Throwable thrown = assertThrows(Throwable.class, () -> runLocked(
                game, "A", "demo.jar", true, VersionIsolationMode.FULL,
                (modsDirectory, baseFileName, disabled) -> {
                    Path target = modsDirectory.resolve("demo.jar.disabled");
                    Path identityLink = singleCredential(
                            modsDirectory, IDENTITY_LINK_PREFIX);
                    Path auxiliaryLink = singleCredential(
                            modsDirectory, AUXILIARY_LINK_PREFIX);
                    identityReference.set(identityLink);
                    auxiliaryReference.set(auxiliaryLink);
                    mutation.apply(modsDirectory, target, identityLink, auxiliaryLink);
                    throwUnchecked(injected);
                }));

        assertSame(injected, thrown);
        assertTrue(thrown.getSuppressed().length >= 1);
        assertTrue(thrown.getSuppressed()[0] instanceof IOException);
        Path source = mods.resolve("demo.jar");
        assertFalse(Files.exists(source, LinkOption.NOFOLLOW_LINKS));
        assertNoAtomicTempFiles(mods);
        return new RollbackTamperFixture(
                mods,
                source,
                mods.resolve("demo.jar.disabled"),
                identityReference.get(),
                auxiliaryReference.get());
    }

    private static void assertCredentialMatches(
            Path credential,
            Path target,
            String expectedContent
    ) throws IOException {
        assertTrue(Files.isRegularFile(credential, LinkOption.NOFOLLOW_LINKS));
        assertEquals(expectedContent, readText(credential));
        assertTrue(Files.isSameFile(credential, target));
    }

    private static boolean canObserveOpenFileDescriptors() {
        Path descriptorDirectory = Path.of("/proc/self/fd");
        return Files.isDirectory(descriptorDirectory)
                && Files.isReadable(descriptorDirectory);
    }

    private static boolean hasOpenFileDescriptorFor(Path file) throws IOException {
        Path descriptorDirectory = Path.of("/proc/self/fd");
        Path normalizedFile = file.toAbsolutePath().normalize();
        try (Stream<Path> descriptors = Files.list(descriptorDirectory)) {
            for (Path descriptor : descriptors.toList()) {
                try {
                    Path target = Files.readSymbolicLink(descriptor);
                    if (target.isAbsolute()
                            && target.normalize().equals(normalizedFile)) {
                        return true;
                    }
                } catch (NoSuchFileException ignored) {
                    continue;
                }
            }
        }
        return false;
    }

    private record CommitTamperFixture(
            Path game,
            Path mods,
            Path target,
            Path identityLink,
            Path auxiliaryLink,
            SettingsService settings
    ) {
    }

    private record RollbackTamperFixture(
            Path mods,
            Path source,
            Path target,
            Path identityLink,
            Path auxiliaryLink
    ) {
    }

    @FunctionalInterface
    private interface CredentialMutation {
        void apply(Path credentialLink, Path modsDirectory) throws IOException;
    }

    @FunctionalInterface
    private interface RollbackMutation {
        void apply(
                Path modsDirectory,
                Path target,
                Path identityLink,
                Path auxiliaryLink
        ) throws IOException;
    }

    private static void requireNoFileKey(Path probeDirectory) throws IOException {
        Path probe = probeDirectory.resolve("filekey-probe");
        Files.createDirectories(probeDirectory);
        Files.writeString(probe, "probe", StandardCharsets.UTF_8);
        BasicFileAttributes attributes = Files.readAttributes(
                probe, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        Assumptions.assumeTrue(fileKeyForTest(attributes) == null,
                "当前平台提供文件标识，fileKey 不可用路径通过仓库外隔离副本故障注入验证");
    }

    private static boolean fileKeyAvailable(Path file) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(
                file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        return fileKeyForTest(attributes) != null;
    }

    private static Object fileKeyForTest(BasicFileAttributes attributes) {
        return attributes.fileKey();
    }

    private static void assertRollbackConflictResidue(
            Path modsDirectory,
            boolean fileKeyAvailable,
            String expectedIdentityContent,
            Path expectedSameFileAs,
            Path expectedDifferentFrom
    ) throws IOException {
        List<String> names = entryNames(modsDirectory);
        List<String> identityNames = names.stream()
                .filter(name -> name.startsWith(IDENTITY_LINK_PREFIX))
                .toList();
        List<String> auxiliaryNames = names.stream()
                .filter(name -> name.startsWith(AUXILIARY_LINK_PREFIX))
                .toList();
        assertNoAtomicTempFiles(modsDirectory);
        if (fileKeyAvailable) {
            assertTrue(identityNames.isEmpty(),
                    "fileKey 可用时不应残留身份链接: " + identityNames);
            assertTrue(auxiliaryNames.isEmpty(),
                    "fileKey 可用时不应残留辅助身份凭据: " + auxiliaryNames);
            return;
        }
        assertEquals(1, identityNames.size(),
                "回滚冲突应保留恰好一个恢复身份链接: " + identityNames);
        assertEquals(1, auxiliaryNames.size(),
                "回滚冲突应保留恰好一个辅助身份凭据: " + auxiliaryNames);
        Path identityLink = assertValidCredential(
                modsDirectory, identityNames.get(0), "身份链接");
        Path auxiliaryLink = assertValidCredential(
                modsDirectory, auxiliaryNames.get(0), "辅助身份凭据");
        assertEquals(expectedIdentityContent, readText(identityLink));
        assertEquals(expectedIdentityContent, readText(auxiliaryLink));
        assertTrue(Files.isSameFile(identityLink, auxiliaryLink),
                "身份链接与辅助身份凭据未指向同一原文件");
        if (expectedSameFileAs != null) {
            assertTrue(Files.isSameFile(identityLink, expectedSameFileAs),
                    "身份链接未指向原 Mod 文件: " + identityLink);
            assertTrue(Files.isSameFile(auxiliaryLink, expectedSameFileAs),
                    "辅助身份凭据未指向原 Mod 文件: " + auxiliaryLink);
        }
        if (expectedDifferentFrom != null) {
            assertFalse(Files.isSameFile(identityLink, expectedDifferentFrom),
                    "身份链接不应指向外来目标: " + identityLink);
            assertFalse(Files.isSameFile(auxiliaryLink, expectedDifferentFrom),
                    "辅助身份凭据不应指向外来目标: " + auxiliaryLink);
        }
    }

    private static Path assertValidCredential(
            Path modsDirectory,
            String credentialName,
            String label
    ) throws IOException {
        assertTrue(credentialName.endsWith(".identity"),
                label + "后缀错误: " + credentialName);
        Path credential = modsDirectory.resolve(credentialName);
        BasicFileAttributes attributes = Files.readAttributes(
                credential, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        assertTrue(attributes.isRegularFile(), label + "应为普通文件: " + credential);
        assertFalse(attributes.isSymbolicLink(), label + "不应是符号链接: " + credential);
        return credential;
    }

    private static ModToggleTransaction.PersistState counting(AtomicInteger calls) {
        return (modsDirectory, baseFileName, disabled) -> calls.incrementAndGet();
    }

    private Path game(String name) {
        return root.resolve(name).resolve("game").toAbsolutePath().normalize();
    }

    private Path data(String name) {
        return root.resolve(name).resolve("data").toAbsolutePath().normalize();
    }

    private static Path modsFull(Path game, String instance) {
        return game.resolve("versions").resolve(instance).resolve("mods");
    }

    private static Path modsNone(Path game) {
        return game.resolve("mods");
    }

    private static void createInstance(Path game, String instance) throws IOException {
        Path version = game.resolve("versions").resolve(instance);
        Files.createDirectories(version);
        Files.writeString(
                version.resolve(instance + ".json"), "{}", StandardCharsets.UTF_8);
    }

    private static void runLocked(
            Path game,
            String instance,
            String baseFileName,
            boolean disabled,
            VersionIsolationMode isolationMode,
            SettingsService settingsService
    ) throws IOException, InterruptedException {
        try (InstanceInstallLock ignored = InstanceInstallLock.acquire(game, instance)) {
            ModToggleTransaction.execute(
                    game, instance, baseFileName, disabled, isolationMode, settingsService);
        }
    }

    private static void runLocked(
            Path game,
            String instance,
            String baseFileName,
            boolean disabled,
            VersionIsolationMode isolationMode,
            ModToggleTransaction.PersistState persistState
    ) throws IOException, InterruptedException {
        try (InstanceInstallLock ignored = InstanceInstallLock.acquire(game, instance)) {
            ModToggleTransaction.execute(
                    game, instance, baseFileName, disabled, isolationMode, persistState);
        }
    }

    private static void writeText(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static String readText(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static List<String> entryNames(Path directory) throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return List.of("<not-directory>");
        }
        try (Stream<Path> entries = Files.list(directory)) {
            return entries
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    private static Map<String, byte[]> fileContents(Path directory) throws IOException {
        Map<String, byte[]> result = new LinkedHashMap<>();
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return result;
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                result.put(
                        directory.relativize(path).toString(),
                        Files.readAllBytes(path));
            }
        }
        return result;
    }

    private static void assertSameContents(
            Map<String, byte[]> expected,
            Map<String, byte[]> actual
    ) {
        assertEquals(expected.keySet(), actual.keySet());
        expected.forEach((name, bytes) ->
                assertArrayEquals(bytes, actual.get(name), name));
    }

    private static void assertNoTransactionTempFiles(Path directory) throws IOException {
        assertNoAtomicTempFiles(directory);
        for (String name : entryNames(directory)) {
            assertFalse(name.startsWith(IDENTITY_LINK_PREFIX),
                    "存在身份链接残留: " + name);
            assertFalse(name.startsWith(AUXILIARY_LINK_PREFIX),
                    "存在辅助身份凭据残留: " + name);
        }
    }

    private static void assertNoAtomicTempFiles(Path directory) throws IOException {
        for (String name : entryNames(directory)) {
            assertFalse(name.startsWith(".caml-atomic-"),
                    "存在原子临时文件残留: " + name);
        }
    }

    private static Path singleCredential(Path modsDirectory, String prefix)
            throws IOException {
        List<Path> credentials = entryNames(modsDirectory).stream()
                .filter(name -> name.startsWith(prefix))
                .map(modsDirectory::resolve)
                .toList();
        assertEquals(1, credentials.size(),
                "应存在恰好一个凭据: prefix=" + prefix + ", actual=" + credentials);
        return credentials.get(0);
    }

    private Path settingsFile(Path dataDirectory) {
        return dataDirectory.resolve("settings.properties");
    }

    private void writeProperties(Path dataDirectory, Map<String, String> values)
            throws IOException {
        Files.createDirectories(dataDirectory);
        Properties properties = new Properties();
        values.forEach(properties::setProperty);
        try (OutputStream output = Files.newOutputStream(settingsFile(dataDirectory))) {
            properties.store(output, null);
        }
        Properties loaded = new Properties();
        try (InputStream input = Files.newInputStream(settingsFile(dataDirectory))) {
            loaded.load(input);
        }
        assertEquals(properties, loaded);
    }

    private Properties readProperties(Path dataDirectory) throws IOException {
        Properties properties = new Properties();
        Path file = settingsFile(dataDirectory);
        if (!Files.exists(file)) {
            return properties;
        }
        try (InputStream input = Files.newInputStream(file)) {
            properties.load(input);
        }
        return properties;
    }

    private byte[] settingsBytes(Path dataDirectory) throws IOException {
        Path file = settingsFile(dataDirectory);
        return Files.exists(file) ? Files.readAllBytes(file) : null;
    }

    private void assertRejected(
            Class<? extends Throwable> expectedType,
            Path dataDirectory,
            Path modsDirectory,
            AtomicInteger persistCalls,
            Executable action
    ) throws IOException {
        List<String> namesBefore = entryNames(modsDirectory);
        Map<String, byte[]> contentsBefore = fileContents(modsDirectory);
        byte[] settingsBefore = settingsBytes(dataDirectory);

        Throwable thrown = assertThrows(expectedType, action);

        assertNotNull(thrown);
        assertEquals(0, persistCalls.get());
        assertEquals(namesBefore, entryNames(modsDirectory));
        assertSameContents(contentsBefore, fileContents(modsDirectory));
        assertSameNullableBytes(settingsBefore, settingsBytes(dataDirectory));
        assertNoTransactionTempFiles(modsDirectory);
    }

    private static void assertSameNullableBytes(byte[] expected, byte[] actual) {
        if (expected == null) {
            assertNull(actual);
            return;
        }
        assertNotNull(actual);
        assertArrayEquals(expected, actual);
    }

    private static void requireCaseSensitiveFileNames(Path probeDirectory)
            throws IOException {
        Files.createDirectories(probeDirectory);
        Path lower = probeDirectory.resolve("case-probe");
        Path upper = probeDirectory.resolve("CASE-PROBE");
        try {
            Files.writeString(lower, "lower", StandardCharsets.UTF_8);
        } catch (UnsupportedOperationException e) {
            Assumptions.assumeTrue(false, "当前平台无法创建大小写探针: " + e.getMessage());
            return;
        }
        try {
            Files.readAttributes(
                    upper, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            Assumptions.assumeTrue(false, "当前平台文件系统大小写不敏感");
        } catch (NoSuchFileException expected) {
            // 大小写敏感，继续。
        }
    }

    private static void requireHardLinks(Path probeDirectory) throws IOException {
        try {
            createHardLinkProbe(probeDirectory);
        } catch (UnsupportedOperationException e) {
            Assumptions.assumeTrue(false, "当前平台不支持硬链接");
        } catch (FileSystemException e) {
            if (ModUpdateTransaction.isHardLinkUnsupported(e)) {
                Assumptions.assumeTrue(false, "当前平台不支持硬链接: " + e.getReason());
            }
            throw e;
        }
    }

    private static void requireHardLinksUnsupported(Path probeDirectory) throws IOException {
        try {
            createHardLinkProbe(probeDirectory);
        } catch (UnsupportedOperationException e) {
            return;
        } catch (FileSystemException e) {
            if (ModUpdateTransaction.isHardLinkUnsupported(e)) {
                return;
            }
            throw e;
        }
        Assumptions.assumeTrue(false,
                "当前平台支持硬链接，T82 硬链接明确不支持条件不满足");
    }

    private static void createHardLinkProbe(Path probeDirectory) throws IOException {
        Files.createDirectories(probeDirectory);
        Path source = probeDirectory.resolve("hardlink-source");
        Path link = probeDirectory.resolve("hardlink-link");
        Files.writeString(source, "probe", StandardCharsets.UTF_8);
        Files.createLink(link, source);
        assertTrue(Files.isSameFile(source, link));
    }

    private static void requireSymbolicLinks(Path probeDirectory) throws IOException {
        Files.createDirectories(probeDirectory);
        ensureSymbolicLinkSupport(probeDirectory);
    }

    private static void createSymbolicLinkOrSkip(Path link, Path target) throws IOException {
        Files.createDirectories(link.getParent());
        ensureSymbolicLinkSupport(link.getParent());
        createVerifiedSymbolicLink(link, target);
    }

    private static void createVerifiedSymbolicLink(Path link, Path target) throws IOException {
        Files.createSymbolicLink(link, target.toAbsolutePath());
    }

    private static void ensureSymbolicLinkSupport(Path parent) throws IOException {
        ensureSymbolicLinkSupport(parent, (link, target) -> Files.createSymbolicLink(link, target));
    }

    private static void ensureSymbolicLinkSupport(
            Path parent,
            SymlinkCreator creator
    ) throws IOException {
        Path probeDirectory = Files.createTempDirectory(parent, ".symlink-probe-");
        Path probeTarget = probeDirectory.resolve("probe-target");
        Path probeLink = probeDirectory.resolve("probe-link");
        try {
            Files.writeString(probeTarget, "probe", StandardCharsets.UTF_8);
            try {
                creator.create(probeLink, probeTarget);
            } catch (UnsupportedOperationException e) {
                Assumptions.assumeTrue(false, "文件系统不支持符号链接: " + e.getMessage());
                return;
            } catch (AccessDeniedException e) {
                Assumptions.assumeTrue(false, "当前平台不允许创建符号链接: " + e.getMessage());
                return;
            } catch (SecurityException e) {
                Assumptions.assumeTrue(false,
                        "平台安全策略禁止创建符号链接: " + e.getMessage());
                return;
            } catch (FileSystemException e) {
                if (isKnownSymlinkUnsupportedReason(e.getReason())) {
                    Assumptions.assumeTrue(false,
                            "当前平台或文件系统不支持符号链接: " + e.getReason());
                    return;
                }
                throw e;
            }
            assertTrue(Files.isSymbolicLink(probeLink));
        } finally {
            Files.deleteIfExists(probeLink);
            Files.deleteIfExists(probeTarget);
            Files.deleteIfExists(probeDirectory);
        }
    }

    private static boolean isKnownSymlinkUnsupportedReason(String reason) {
        if (reason == null) {
            return false;
        }
        return switch (reason) {
            case "Operation not permitted",
                    "Operation not supported",
                    "Function not implemented",
                    "A required privilege is not held by the client",
                    "The request is not supported" -> true;
            default -> false;
        };
    }

    @FunctionalInterface
    private interface SymlinkCreator {
        void create(Path link, Path target) throws IOException;
    }
}
