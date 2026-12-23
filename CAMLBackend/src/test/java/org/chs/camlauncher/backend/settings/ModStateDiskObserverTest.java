package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.settings.ModStateMigrationPlanner.DiskState;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModStateDiskObserverTest {
    @TempDir
    Path temp;

    @Test
    void t01MissingDirectoryYieldsMissingWithoutCreatingDirectory() {
        Path mods = temp.resolve("t01/game/mods");

        Map<ModStateKey, DiskState> result = observe(
                new ModStateDiskObserver(), mods, "old.jar", "other.jar");

        assertEquals(DiskState.MISSING, result.get(ModStateKey.of(mods, "old.jar")));
        assertEquals(DiskState.MISSING, result.get(ModStateKey.of(mods, "other.jar")));
        assertFalse(Files.exists(mods));
        assertFalse(Files.exists(mods.getParent()));
    }

    @Test
    void t02ExistingEmptyDirectoryYieldsMissing() throws IOException {
        Path mods = temp.resolve("t02/mods");
        Files.createDirectories(mods);

        assertEquals(DiskState.MISSING, observeSingle(new ModStateDiskObserver(), mods, "old.jar"));
    }

    @Test
    void t03EnabledFileIsObserved() throws IOException {
        Path mods = temp.resolve("t03/mods");
        write(mods.resolve("old.jar"), "enabled");

        assertEquals(DiskState.ENABLED_FILE,
                observeSingle(new ModStateDiskObserver(), mods, "old.jar"));
    }

    @Test
    void t04LowercaseDisabledSuffixIsObserved() throws IOException {
        Path mods = temp.resolve("t04/mods");
        write(mods.resolve("old.jar.disabled"), "disabled");

        assertEquals(DiskState.DISABLED_FILE,
                observeSingle(new ModStateDiskObserver(), mods, "old.jar"));
    }

    @Test
    void t05UppercaseDisabledSuffixIsObserved() throws IOException {
        Path mods = temp.resolve("t05/mods");
        write(mods.resolve("old.jar.DISABLED"), "disabled");

        assertEquals(DiskState.DISABLED_FILE,
                observeSingle(new ModStateDiskObserver(), mods, "old.jar"));
    }

    @Test
    void t06MixedCaseDisabledSuffixIsObserved() throws IOException {
        Path mods = temp.resolve("t06/mods");
        write(mods.resolve("old.jar.DiSaBlEd"), "disabled");

        assertEquals(DiskState.DISABLED_FILE,
                observeSingle(new ModStateDiskObserver(), mods, "old.jar"));
    }

    @Test
    void t07MultipleIndependentFilesGetIndividualStates() throws IOException {
        Path mods = temp.resolve("t07/mods");
        write(mods.resolve("enabled.jar"), "enabled");
        write(mods.resolve("disabled.jar.disabled"), "disabled");
        write(mods.resolve("conflict.jar"), "enabled");
        write(mods.resolve("conflict.jar.disabled"), "disabled");

        Map<ModStateKey, DiskState> result = observe(
                new ModStateDiskObserver(),
                mods,
                "enabled.jar",
                "disabled.jar",
                "conflict.jar",
                "missing.jar"
        );

        assertEquals(DiskState.ENABLED_FILE, result.get(ModStateKey.of(mods, "enabled.jar")));
        assertEquals(DiskState.DISABLED_FILE, result.get(ModStateKey.of(mods, "disabled.jar")));
        assertEquals(DiskState.CONFLICT, result.get(ModStateKey.of(mods, "conflict.jar")));
        assertEquals(DiskState.MISSING, result.get(ModStateKey.of(mods, "missing.jar")));
    }

    @Test
    void t08UnrelatedFilesDoNotAffectTarget() throws IOException {
        Path mods = temp.resolve("t08/mods");
        write(mods.resolve("unrelated.jar"), "unrelated");
        write(mods.resolve("old.jar.bak"), "bak");
        write(mods.resolve("old.jar.tmp"), "tmp");
        write(mods.resolve("old.jar.txt"), "txt");

        assertEquals(DiskState.MISSING,
                observeSingle(new ModStateDiskObserver(), mods, "old.jar"));
    }

    @Test
    void t09DoubleDisabledSuffixIsNotRecognizedAsBaseFile() throws IOException {
        Path mods = temp.resolve("t09/mods");
        write(mods.resolve("old.jar.disabled.disabled"), "disabled");

        assertEquals(DiskState.MISSING,
                observeSingle(new ModStateDiskObserver(), mods, "old.jar"));
    }

    @Test
    void t10BaseFileNameIsCaseSensitive() throws IOException {
        Path mods = temp.resolve("t10/mods");
        write(mods.resolve("OLD.JAR"), "enabled");
        if (Files.exists(mods.resolve("old.jar"))) {
            Assumptions.assumeTrue(false, "文件系统不区分基础文件名大小写");
        }

        assertEquals(DiskState.MISSING,
                observeSingle(new ModStateDiskObserver(), mods, "old.jar"));
    }

    @Test
    void t11EnabledAndDisabledFileConflict() throws IOException {
        Path mods = temp.resolve("t11/mods");
        write(mods.resolve("old.jar"), "enabled");
        write(mods.resolve("old.jar.disabled"), "disabled");

        assertEquals(DiskState.CONFLICT,
                observeSingle(new ModStateDiskObserver(), mods, "old.jar"));
    }

    @Test
    void t12EnabledAndUppercaseDisabledFileConflict() throws IOException {
        Path mods = temp.resolve("t12/mods");
        write(mods.resolve("old.jar"), "enabled");
        write(mods.resolve("old.jar.DISABLED"), "disabled");

        assertEquals(DiskState.CONFLICT,
                observeSingle(new ModStateDiskObserver(), mods, "old.jar"));
    }

    @Test
    void t13MultipleDisabledCaseVariantsConflict() throws IOException {
        Path mods = temp.resolve("t13/mods");
        assumeCaseSensitiveFileNames();
        Path lower = mods.resolve("old.jar.disabled");
        Path upper = mods.resolve("old.jar.DISABLED");
        write(lower, "disabled-lower");
        write(upper, "disabled-upper");
        assertFalse(Files.isSameFile(lower, upper));
        assertTrue(Files.isRegularFile(lower));
        assertTrue(Files.isRegularFile(upper));

        assertEquals(DiskState.CONFLICT,
                observeSingle(new ModStateDiskObserver(), mods, "old.jar"));
    }

    @Test
    void t14TargetDirectoryAndFileVariantConflict() throws IOException {
        Path mods = temp.resolve("t14/mods");
        Files.createDirectories(mods.resolve("old.jar"));
        write(mods.resolve("old.jar.disabled"), "disabled");

        assertEquals(DiskState.CONFLICT,
                observeSingle(new ModStateDiskObserver(), mods, "old.jar"));
    }

    @Test
    void t15SymlinkAndFileVariantConflictWithoutUniqueCandidate() throws IOException {
        Path mods = temp.resolve("t15/mods");
        Files.createDirectories(mods);
        Path external = temp.resolve("t15/external.jar");
        write(external, "external");
        createSymbolicLinkOrSkip(mods.resolve("old.jar"), external);
        write(mods.resolve("old.jar.disabled"), "disabled");

        assertEquals(DiskState.CONFLICT,
                observeSingle(new ModStateDiskObserver(), mods, "old.jar"));
    }

    @Test
    void t16ModsDirectoryRegularFileIsUnavailable() throws IOException {
        Path mods = temp.resolve("t16/mods");
        write(mods, "not-a-directory");

        Map<ModStateKey, DiskState> result = observe(
                new ModStateDiskObserver(), mods, "old.jar", "other.jar");

        assertEquals(DiskState.UNAVAILABLE, result.get(ModStateKey.of(mods, "old.jar")));
        assertEquals(DiskState.UNAVAILABLE, result.get(ModStateKey.of(mods, "other.jar")));
    }

    @Test
    void t17ModsDirectorySymlinkIsUnavailableWithoutFollowing() throws IOException {
        Path realMods = temp.resolve("t17/real-mods");
        write(realMods.resolve("old.jar"), "enabled");
        Path mods = temp.resolve("t17/mods");
        createSymbolicLinkOrSkip(mods, realMods);

        assertEquals(DiskState.UNAVAILABLE,
                observeSingle(new ModStateDiskObserver(), mods, "old.jar"));
        assertTrue(Files.isRegularFile(realMods.resolve("old.jar")));
    }

    @Test
    void t18MatchingDirectoryIsUnavailable() throws IOException {
        Path mods = temp.resolve("t18/mods");
        Files.createDirectories(mods.resolve("old.jar"));

        assertEquals(DiskState.UNAVAILABLE,
                observeSingle(new ModStateDiskObserver(), mods, "old.jar"));
    }

    @Test
    void t19MatchingSymlinkIsUnavailableWithoutFollowing() throws IOException {
        Path mods = temp.resolve("t19/mods");
        Files.createDirectories(mods);
        Path external = temp.resolve("t19/external.jar");
        write(external, "external");
        createSymbolicLinkOrSkip(mods.resolve("old.jar"), external);

        assertEquals(DiskState.UNAVAILABLE,
                observeSingle(new ModStateDiskObserver(), mods, "old.jar"));
        assertEquals("external", Files.readString(external, StandardCharsets.UTF_8));
    }

    @Test
    void t20DanglingSymlinkIsUnavailable() throws IOException {
        Path mods = temp.resolve("t20/mods");
        Files.createDirectories(mods);
        createSymbolicLinkOrSkip(
                mods.resolve("old.jar"), temp.resolve("t20/missing.jar"));

        assertEquals(DiskState.UNAVAILABLE,
                observeSingle(new ModStateDiskObserver(), mods, "old.jar"));
    }

    @Test
    void t21AccessDeniedExceptionIsUnavailable() {
        Path mods = temp.resolve("t21/mods");
        ModStateDiskObserver observer = new ModStateDiskObserver(
                path -> {
                    throw new AccessDeniedException(path.toString());
                },
                path -> Files.newDirectoryStream(path)
        );

        assertEquals(DiskState.UNAVAILABLE, observeSingle(observer, mods, "old.jar"));
        assertFalse(Files.exists(mods));
    }

    @Test
    void t22UnknownIOExceptionIsUnavailable() {
        Path mods = temp.resolve("t22/mods");
        ModStateDiskObserver observer = new ModStateDiskObserver(
                path -> {
                    throw new IOException("未知读取异常");
                },
                path -> Files.newDirectoryStream(path)
        );

        assertEquals(DiskState.UNAVAILABLE, observeSingle(observer, mods, "old.jar"));
    }

    @Test
    void t23DirectoryOpenFailureMarksAllUnavailable() throws IOException {
        Path mods = temp.resolve("t23/mods");
        write(mods.resolve("old.jar"), "enabled");
        write(mods.resolve("other.jar"), "enabled");
        ModStateDiskObserver observer = new ModStateDiskObserver(
                ModStateDiskObserverTest::realAttributes,
                path -> {
                    throw new IOException("目录打开失败");
                }
        );

        Map<ModStateKey, DiskState> result = observe(observer, mods, "old.jar", "other.jar");

        assertEquals(DiskState.UNAVAILABLE, result.get(ModStateKey.of(mods, "old.jar")));
        assertEquals(DiskState.UNAVAILABLE, result.get(ModStateKey.of(mods, "other.jar")));
        assertEquals("enabled", Files.readString(mods.resolve("old.jar"), StandardCharsets.UTF_8));
    }

    @Test
    void t24MidEnumerationFailureDiscardsPartialMatches() throws IOException {
        Path mods = temp.resolve("t24/mods");
        write(mods.resolve("a.jar"), "a");
        write(mods.resolve("b.jar"), "b");
        List<Path> entries = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(mods)) {
            for (Path entry : stream) {
                entries.add(entry);
            }
        }
        assertEquals(2, entries.size());

        DirectoryStream<Path> failingStream = new DirectoryStream<>() {
            @Override
            public Iterator<Path> iterator() {
                Iterator<Path> delegate = entries.iterator();
                return new Iterator<>() {
                    private int returned;

                    @Override
                    public boolean hasNext() {
                        return delegate.hasNext();
                    }

                    @Override
                    public Path next() {
                        if (returned >= 1) {
                            throw new DirectoryIteratorException(
                                    new IOException("枚举中途失败"));
                        }
                        returned++;
                        return delegate.next();
                    }
                };
            }

            @Override
            public void close() {
            }
        };
        ModStateDiskObserver observer = new ModStateDiskObserver(
                ModStateDiskObserverTest::realAttributes,
                directory -> failingStream
        );

        Map<ModStateKey, DiskState> result = observe(observer, mods, "a.jar", "b.jar");

        assertEquals(DiskState.UNAVAILABLE, result.get(ModStateKey.of(mods, "a.jar")));
        assertEquals(DiskState.UNAVAILABLE, result.get(ModStateKey.of(mods, "b.jar")));
    }

    @Test
    void t25SingleEntryAttributeFailureDoesNotPoisonOtherEntries() throws IOException {
        Path mods = temp.resolve("t25/mods");
        write(mods.resolve("bad.jar"), "bad");
        write(mods.resolve("good.jar"), "good");
        Path bad = mods.resolve("bad.jar");
        ModStateDiskObserver observer = new ModStateDiskObserver(
                path -> {
                    if (path.equals(bad)) {
                        throw new IOException("单个文件属性读取失败");
                    }
                    return realAttributes(path);
                },
                path -> Files.newDirectoryStream(path)
        );

        Map<ModStateKey, DiskState> result = observe(
                observer, mods, "bad.jar", "good.jar", "missing.jar");

        assertEquals(DiskState.UNAVAILABLE, result.get(ModStateKey.of(mods, "bad.jar")));
        assertEquals(DiskState.ENABLED_FILE, result.get(ModStateKey.of(mods, "good.jar")));
        assertEquals(DiskState.MISSING, result.get(ModStateKey.of(mods, "missing.jar")));
    }

    @Test
    void t26EntryDisappearingAfterEnumerationIsUnavailable() throws IOException {
        Path mods = temp.resolve("t26/mods");
        Path target = mods.resolve("old.jar");
        write(target, "enabled");
        ModStateDiskObserver observer = new ModStateDiskObserver(
                ModStateDiskObserverTest::realAttributes,
                directory -> {
                    DirectoryStream<Path> real = Files.newDirectoryStream(directory);
                    return new DirectoryStream<>() {
                        @Override
                        public Iterator<Path> iterator() {
                            return real.iterator();
                        }

                        @Override
                        public void close() throws IOException {
                            real.close();
                            Files.deleteIfExists(target);
                        }
                    };
                }
        );

        assertEquals(DiskState.UNAVAILABLE, observeSingle(observer, mods, "old.jar"));
        assertFalse(Files.exists(target));
    }

    @Test
    void t27DirectoryCloseFailureMarksAllUnavailable() throws IOException {
        Path mods = temp.resolve("t27/mods");
        write(mods.resolve("old.jar"), "enabled");
        AtomicBoolean delegateClosed = new AtomicBoolean();
        ModStateDiskObserver observer = new ModStateDiskObserver(
                ModStateDiskObserverTest::realAttributes,
                directory -> {
                    DirectoryStream<Path> real = Files.newDirectoryStream(directory);
                    return new DirectoryStream<>() {
                        @Override
                        public Iterator<Path> iterator() {
                            return real.iterator();
                        }

                        @Override
                        public void close() throws IOException {
                            real.close();
                            delegateClosed.set(true);
                            throw new IOException("目录关闭失败");
                        }
                    };
                }
        );

        assertEquals(DiskState.UNAVAILABLE, observeSingle(observer, mods, "old.jar"));
        assertTrue(delegateClosed.get());
        assertTrue(Files.isRegularFile(mods.resolve("old.jar")));
    }

    @Test
    void t28EmptyRequestDoesNotTouchFileSystem() {
        Path mods = temp.resolve("t28/mods");
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger opens = new AtomicInteger();
        ModStateDiskObserver observer = new ModStateDiskObserver(
                path -> {
                    reads.incrementAndGet();
                    throw new AssertionError("不应读取属性");
                },
                path -> {
                    opens.incrementAndGet();
                    throw new AssertionError("不应打开目录");
                }
        );

        Map<ModStateKey, DiskState> result = observer.observe(mods, Set.of());

        assertTrue(result.isEmpty());
        assertEquals(0, reads.get());
        assertEquals(0, opens.get());
        assertThrows(UnsupportedOperationException.class,
                () -> result.put(ModStateKey.of(mods, "old.jar"), DiskState.MISSING));
        assertFalse(Files.exists(mods));
    }

    @Test
    void t29InvalidBaseFileNamesAreRejected() {
        Path mods = temp.resolve("t29/mods");
        ModStateDiskObserver observer = new ModStateDiskObserver();
        List<String> invalidNames = List.of(
                "",
                "   ",
                ".",
                "..",
                "../old.jar",
                "sub/old.jar",
                "sub\\old.jar",
                "/tmp/old.jar",
                "old.zip",
                "old.jar.disabled",
                "old.jar.DISABLED",
                "old.jar.DiSaBlEd",
                " old.jar",
                "old.jar ",
                "old.jar\n",
                "bad\0.jar",
                "\0old.jar",
                "old.jar\0",
                "old.jar.disabled.disabled"
        );

        for (String name : invalidNames) {
            assertThrows(IllegalArgumentException.class,
                    () -> observer.observe(mods, Set.of(name)), name);
        }
        assertThrows(NullPointerException.class,
                () -> observer.observe(mods, Collections.<String>singleton(null)));
        assertFalse(Files.exists(mods));
    }

    @Test
    void t30RelativeDirectoryIsRejected() {
        ModStateDiskObserver observer = new ModStateDiskObserver();

        assertThrows(IllegalArgumentException.class,
                () -> observer.observe(Path.of("relative/mods"), Set.of("old.jar")));
        assertThrows(IllegalArgumentException.class,
                () -> observer.observe(Path.of("mods"), Set.of("old.jar")));
    }

    @Test
    void t31ResultMapIsUnmodifiable() throws IOException {
        Path mods = temp.resolve("t31/mods");
        write(mods.resolve("old.jar"), "enabled");
        Map<ModStateKey, DiskState> result = observe(
                new ModStateDiskObserver(), mods, "old.jar");

        assertFalse(result.isEmpty());
        assertThrows(UnsupportedOperationException.class,
                () -> result.put(ModStateKey.of(mods, "other.jar"), DiskState.MISSING));
        assertThrows(UnsupportedOperationException.class, result::clear);
    }

    @Test
    void t32HundredRequestsEnumerateDirectoryOnce() throws IOException {
        Path mods = temp.resolve("t32/mods");
        Files.createDirectories(mods);
        Set<String> names = new LinkedHashSet<>();
        for (int index = 0; index < 100; index++) {
            String name = String.format("mod-%03d.jar", index);
            names.add(name);
            if (index % 2 == 0) {
                write(mods.resolve(name), "mod-" + index);
            }
        }
        AtomicInteger opens = new AtomicInteger();
        ModStateDiskObserver observer = new ModStateDiskObserver(
                ModStateDiskObserverTest::realAttributes,
                directory -> {
                    opens.incrementAndGet();
                    return Files.newDirectoryStream(directory);
                }
        );

        Map<ModStateKey, DiskState> result = observer.observe(mods, names);

        assertEquals(1, opens.get());
        assertEquals(100, result.size());
        assertEquals(DiskState.ENABLED_FILE,
                result.get(ModStateKey.of(mods, "mod-000.jar")));
        assertEquals(DiskState.MISSING,
                result.get(ModStateKey.of(mods, "mod-001.jar")));
    }

    @Test
    void t33DirectoryStreamIsClosedAndDirectoryCanMove() throws IOException {
        Path mods = temp.resolve("t33/mods");
        write(mods.resolve("old.jar"), "enabled");
        AtomicBoolean closed = new AtomicBoolean();
        ModStateDiskObserver observer = new ModStateDiskObserver(
                ModStateDiskObserverTest::realAttributes,
                directory -> {
                    DirectoryStream<Path> real = Files.newDirectoryStream(directory);
                    return new DirectoryStream<>() {
                        @Override
                        public Iterator<Path> iterator() {
                            return real.iterator();
                        }

                        @Override
                        public void close() throws IOException {
                            try {
                                real.close();
                            } finally {
                                closed.set(true);
                            }
                        }
                    };
                }
        );

        assertEquals(DiskState.ENABLED_FILE, observeSingle(observer, mods, "old.jar"));
        assertTrue(closed.get());

        Path moved = mods.resolveSibling("moved-mods");
        Files.move(mods, moved);
        assertFalse(Files.exists(mods));
        assertTrue(Files.isRegularFile(moved.resolve("old.jar")));
    }

    @Test
    void t34ObservationDoesNotChangeFiles() throws IOException {
        Path mods = temp.resolve("t34/mods");
        write(mods.resolve("old.jar"), "enabled-content");
        write(mods.resolve("old.jar.disabled"), "disabled-content");
        write(mods.resolve("unrelated.txt"), "unrelated-content");
        Files.createDirectories(mods.resolve("subdir"));
        Map<String, String> before = snapshotTree(mods);

        Map<ModStateKey, DiskState> result = observe(
                new ModStateDiskObserver(), mods, "old.jar", "unrelated.jar");

        assertEquals(DiskState.CONFLICT, result.get(ModStateKey.of(mods, "old.jar")));
        assertEquals(DiskState.MISSING, result.get(ModStateKey.of(mods, "unrelated.jar")));
        assertEquals(before, snapshotTree(mods));
    }

    @Test
    void t35UnicodeDirectoryAndFileNamesAreObserved() throws IOException {
        Path mods = temp.resolve("t35").resolve("游戏 目录").resolve("mods");
        write(mods.resolve("模组.jar"), "enabled");
        write(mods.resolve("禁用.jar.disabled"), "disabled");

        Map<ModStateKey, DiskState> result = observe(
                new ModStateDiskObserver(), mods, "模组.jar", "禁用.jar", "缺失.jar");

        assertEquals(DiskState.ENABLED_FILE,
                result.get(ModStateKey.of(mods, "模组.jar")));
        assertEquals(DiskState.DISABLED_FILE,
                result.get(ModStateKey.of(mods, "禁用.jar")));
        assertEquals(DiskState.MISSING,
                result.get(ModStateKey.of(mods, "缺失.jar")));
    }

    @Test
    void t79LossyEnabledFileNameIsUnavailable() throws IOException {
        Path mods = temp.resolve("t79/mods");
        Path lossy = lossyPathOrSkip(mods, "bad-%FF.jar", "bad-\uFFFD.jar");
        Files.writeString(lossy, "enabled", StandardCharsets.UTF_8);

        assertEquals(DiskState.UNAVAILABLE,
                observeSingle(new ModStateDiskObserver(), mods, "bad-\uFFFD.jar"));
    }

    @Test
    void t80LossyDisabledFileNameIsUnavailable() throws IOException {
        Path mods = temp.resolve("t80/mods");
        Path lossy = lossyPathOrSkip(
                mods, "bad-%FF.jar.DISABLED", "bad-\uFFFD.jar.DISABLED");
        Files.writeString(lossy, "disabled", StandardCharsets.UTF_8);

        assertEquals(DiskState.UNAVAILABLE,
                observeSingle(new ModStateDiskObserver(), mods, "bad-\uFFFD.jar"));
    }

    @Test
    void t81LegalReplacementCharacterFileNameIsObserved() throws IOException {
        Path mods = temp.resolve("t81/mods");
        write(mods.resolve("bad-\uFFFD.jar"), "enabled");

        assertEquals(DiskState.ENABLED_FILE,
                observeSingle(new ModStateDiskObserver(), mods, "bad-\uFFFD.jar"));
    }

    @Test
    void t82LegalAndLossyFilesWithSameDisplayNameAreUnavailable() throws IOException {
        Path mods = temp.resolve("t82/mods");
        Path lossy = lossyPathOrSkip(mods, "bad-%FF.jar", "bad-\uFFFD.jar");
        Files.writeString(lossy, "lossy", StandardCharsets.UTF_8);
        write(mods.resolve("bad-\uFFFD.jar"), "enabled");

        assertEquals(DiskState.UNAVAILABLE,
                observeSingle(new ModStateDiskObserver(), mods, "bad-\uFFFD.jar"));
    }

    @Test
    void t83UnrelatedLossyFileDoesNotAffectTarget() throws IOException {
        Path presentMods = temp.resolve("t83/present/mods");
        Path presentLossy = lossyPathOrSkip(
                presentMods, "other-%FF.jar", "other-\uFFFD.jar");
        Files.writeString(presentLossy, "other", StandardCharsets.UTF_8);
        write(presentMods.resolve("normal.jar"), "normal");

        assertEquals(DiskState.ENABLED_FILE,
                observeSingle(new ModStateDiskObserver(), presentMods, "normal.jar"));

        Path missingMods = temp.resolve("t83/missing/mods");
        Path missingLossy = lossyPathOrSkip(
                missingMods, "other-%FF.jar", "other-\uFFFD.jar");
        Files.writeString(missingLossy, "other", StandardCharsets.UTF_8);

        assertEquals(DiskState.MISSING,
                observeSingle(new ModStateDiskObserver(), missingMods, "normal.jar"));
    }

    @Test
    void t84ExplicitConflictKeepsPriorityOverLossyEntry() throws IOException {
        Path mods = temp.resolve("t84/mods");
        Path lossy = lossyPathOrSkip(mods, "bad-%FF.jar", "bad-\uFFFD.jar");
        Files.writeString(lossy, "lossy", StandardCharsets.UTF_8);
        write(mods.resolve("bad-\uFFFD.jar"), "enabled");
        write(mods.resolve("bad-\uFFFD.jar.disabled"), "disabled");

        assertEquals(DiskState.CONFLICT,
                observeSingle(new ModStateDiskObserver(), mods, "bad-\uFFFD.jar"));
    }

    @Test
    void t92ExistingSymlinkTargetPathFailsWithoutSkip() throws IOException {
        Path root = temp.resolve("t92");
        Path existing = root.resolve("existing.jar");
        write(existing, "existing");
        Path target = root.resolve("target.jar");
        write(target, "target");

        ensureSymbolicLinkSupport(root);
        assertThrows(FileAlreadyExistsException.class,
                () -> createVerifiedSymbolicLink(existing, target));
    }

    @Test
    void t93SymlinkParentRegularFileFailsWithoutSkip() throws IOException {
        Path root = temp.resolve("t93");
        Path parentFile = root.resolve("parent-file");
        write(parentFile, "not-a-directory");
        Path target = root.resolve("target.jar");
        write(target, "target");

        assertThrows(FileAlreadyExistsException.class,
                () -> createSymbolicLinkOrSkip(parentFile.resolve("link.jar"), target));
    }

    private static Map<ModStateKey, DiskState> observe(
            ModStateDiskObserver observer,
            Path modsDirectory,
            String... names
    ) {
        return observer.observe(modsDirectory, new LinkedHashSet<>(List.of(names)));
    }

    private static DiskState observeSingle(
            ModStateDiskObserver observer,
            Path modsDirectory,
            String name
    ) {
        return observe(observer, modsDirectory, name).get(ModStateKey.of(modsDirectory, name));
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static BasicFileAttributes realAttributes(Path path) throws IOException {
        return Files.readAttributes(
                path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    private static Path lossyPathOrSkip(
            Path directory,
            String rawFileName,
            String expectedDisplayName
    ) throws IOException {
        Files.createDirectories(directory);
        Path path;
        try {
            path = Path.of(URI.create(directory.toUri().toASCIIString() + rawFileName));
        } catch (IllegalArgumentException | FileSystemNotFoundException | SecurityException e) {
            Assumptions.assumeTrue(false,
                    "当前平台无法构造不可无损表示的路径: " + e.getMessage());
            return null;
        }
        Path fileName = Objects.requireNonNull(path.getFileName(), "fileName");
        String displayName = fileName.toString();
        if (fileName.equals(Path.of(displayName))) {
            Assumptions.assumeTrue(false,
                    "当前平台将目录条目无损表示为字符串，无法复现不可无损文件名");
        }
        assertNotEquals(fileName, Path.of(displayName));
        assertEquals(expectedDisplayName, displayName);
        return path;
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
        Path probeDirectory = Files.createTempDirectory(parent, ".symlink-probe-");
        Path probeTarget = probeDirectory.resolve("target");
        Path probeLink = probeDirectory.resolve("link");
        try {
            Files.writeString(probeTarget, "probe", StandardCharsets.UTF_8);
            try {
                Files.createSymbolicLink(probeLink, probeTarget);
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

    private void assumeCaseSensitiveFileNames() throws IOException {
        Path probeDirectory = Files.createTempDirectory(temp, "case-probe-");
        Path lower = probeDirectory.resolve("probe.txt");
        Path upper = probeDirectory.resolve("PROBE.TXT");
        Files.createFile(lower);
        if (Files.exists(upper)) {
            if (Files.isSameFile(lower, upper)) {
                Assumptions.assumeTrue(false,
                        "文件系统不区分文件名大小写，无法创建大小写变体");
            }
            throw new IOException("大小写探针出现意外的独立文件: " + upper);
        }
        Files.createFile(upper);
        if (Files.isSameFile(lower, upper)) {
            Assumptions.assumeTrue(false,
                    "文件系统不区分文件名大小写，无法创建大小写变体");
        }
    }

    private static Map<String, String> snapshotTree(Path root) throws IOException {
        Map<String, String> snapshot = new TreeMap<>();
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.toList()) {
                String relative = root.relativize(path).toString();
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    snapshot.put(relative, "DIR");
                } else if (Files.isSymbolicLink(path)) {
                    snapshot.put(relative, "LINK:" + Files.readSymbolicLink(path));
                } else {
                    snapshot.put(relative,
                            "FILE:" + Files.readString(path, StandardCharsets.UTF_8));
                }
            }
        }
        return snapshot;
    }
}
