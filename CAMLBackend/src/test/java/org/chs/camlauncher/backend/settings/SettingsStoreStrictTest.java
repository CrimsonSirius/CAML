package org.chs.camlauncher.backend.settings;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SettingsStoreStrictTest {
    private static final SettingsStore.TemporaryFileWriter REAL_WRITER =
            (file, content) -> Files.write(file, content);
    private static final SettingsStore.StrictPublisher REAL_PUBLISHER =
            (source, target) -> Files.move(
                    source,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);

    @TempDir
    Path dataDirectory;

    @Test
    void t01MissingFileReturnsEmptyWithoutCreatingDirectory() throws IOException {
        Path missingDirectory = dataDirectory.resolve("missing-directory");
        SettingsStore store = new SettingsStore(missingDirectory);

        Properties loaded = store.loadStrict();

        assertTrue(loaded.isEmpty());
        assertFalse(Files.exists(missingDirectory));
    }

    @Test
    void t02EmptyFileReturnsEmptyAndRemainsPresent() throws IOException {
        Files.createFile(settingsFile());

        Properties loaded = store().loadStrict();

        assertTrue(loaded.isEmpty());
        assertTrue(Files.isRegularFile(settingsFile()));
        assertEquals(0, Files.size(settingsFile()));
    }

    @Test
    void t03ValidPropertiesAreLoaded() throws IOException {
        writeRaw("alpha=1\nbeta=two\n");

        Properties loaded = store().loadStrict();

        assertEquals("1", loaded.getProperty("alpha"));
        assertEquals("two", loaded.getProperty("beta"));
    }

    @Test
    void t04UnicodeEscapedValueIsDecoded() throws IOException {
        writeRaw("greeting=\\u4e2d\\u6587\n");

        assertEquals("中文", store().loadStrict().getProperty("greeting"));
    }

    @Test
    void t05ContinuationLineIsLoaded() throws IOException {
        writeRaw("longValue=first\\\n  second\n");

        assertEquals("firstsecond", store().loadStrict().getProperty("longValue"));
    }

    @Test
    void t06CommentsAndBlankLinesAreLoaded() throws IOException {
        writeRaw("# comment\n! another comment\n\n  \nalpha=1\n");

        Properties loaded = store().loadStrict();

        assertEquals(Set.of("alpha"), loaded.stringPropertyNames());
        assertEquals("1", loaded.getProperty("alpha"));
    }

    @Test
    void t07InvalidUnicodeEscapeThrowsWithoutChangingOriginal() throws IOException {
        writeRaw("maxMemoryMb=8192\nbroken=\\u12\n");
        byte[] before = readSettings();

        IOException failure = assertThrows(IOException.class, () -> store().loadStrict());

        assertInstanceOf(IllegalArgumentException.class, failure.getCause());
        assertArrayEquals(before, readSettings());
    }

    @Test
    void t08CorruptSettingsDoNotCreateQuarantineFile() throws IOException {
        writeRaw("broken=\\uZZZZ\n");

        assertThrows(IOException.class, () -> store().loadStrict());

        assertEquals(List.of("settings.properties"), directoryEntries());
        assertFalse(Files.exists(settingsFile().resolveSibling(
                "settings.properties.corrupt-test")));
    }

    @Test
    void t09SettingsDirectoryIsRejected() throws IOException {
        Files.createDirectory(settingsFile());
        Path marker = Files.writeString(settingsFile().resolve("keep.txt"), "keep");

        IOException failure = assertThrows(IOException.class, () -> store().loadStrict());

        assertTrue(failure.getMessage().contains("普通文件"));
        assertTrue(Files.isDirectory(settingsFile()));
        assertEquals("keep", Files.readString(marker));
        assertEquals(List.of("settings.properties"), directoryEntries());
    }

    @Test
    void t10SettingsSymlinkIsRejected() throws IOException {
        Path real = dataDirectory.resolve("real-settings.properties");
        Files.writeString(real, "alpha=1\n", StandardCharsets.ISO_8859_1);
        createSymbolicLinkOrSkip(settingsFile(), real);

        IOException failure = assertThrows(IOException.class, () -> store().loadStrict());

        assertTrue(failure.getMessage().contains("符号链接"));
        assertTrue(Files.isSymbolicLink(settingsFile()));
        assertEquals("alpha=1\n", Files.readString(real));
    }

    @Test
    void t11DanglingSymlinkIsRejected() throws IOException {
        Path missingTarget = dataDirectory.resolve("missing-target.properties");
        createSymbolicLinkOrSkip(settingsFile(), missingTarget);

        IOException failure = assertThrows(IOException.class, () -> store().loadStrict());

        assertTrue(failure.getMessage().contains("符号链接"));
        assertTrue(Files.isSymbolicLink(settingsFile()));
        assertFalse(Files.exists(missingTarget));
    }

    @Test
    void t12ModifyingReturnedPropertiesDoesNotAffectNextStrictRead() throws IOException {
        writeRaw("alpha=1\n");
        byte[] before = readSettings();
        SettingsStore store = store();

        Properties first = store.loadStrict();
        first.setProperty("alpha", "changed");
        first.setProperty("added", "value");
        Properties second = store.loadStrict();

        assertEquals("1", second.getProperty("alpha"));
        assertNull(second.getProperty("added"));
        assertArrayEquals(before, readSettings());
    }

    @Test
    void t13DuplicateDisabledModsIsRejected() throws IOException {
        String content = "disabledMods=secret-value\ndisabledMods={}\n";
        IOException failure = assertDuplicateRejected(content);

        assertFalse(failure.getMessage().contains("secret-value"));
    }

    @Test
    void t14DuplicateWithSameValueIsRejected() throws IOException {
        assertDuplicateRejected("disabledMods={}\ndisabledMods={}\n");
    }

    @Test
    void t15DuplicateNormalPropertyIsRejected() throws IOException {
        assertDuplicateRejected("maxMemoryMb=4096\nmaxMemoryMb=8192\n");
    }

    @Test
    void t16DuplicateAccountBindingPropertyIsRejected() throws IOException {
        assertDuplicateRejected(
                "instanceAccounts={\"a\":\"b\"}\ninstanceAccounts={}\n");
    }

    @Test
    void t17DuplicateUnicodeEscapedKeyIsRejected() throws IOException {
        assertDuplicateRejected("disabledMods=bad\ndisabled\\u004dods={}\n");
    }

    @Test
    void t18DuplicateWithDifferentSeparatorsIsRejected() throws IOException {
        assertDuplicateRejected("disabledMods=bad\ndisabledMods: {}\n");
        assertDuplicateRejected("disabledMods=bad\ndisabledMods {}\n");
    }

    @Test
    void t19DuplicateAcrossContinuationLineIsRejected() throws IOException {
        assertDuplicateRejected("disabledMods=bad\ndisabled\\\n  Mods={}\n");
    }

    @Test
    void t20CommentMentioningPropertyIsNotDuplicate() throws IOException {
        writeRaw("# disabledMods=bad\n! disabledMods=bad\ndisabledMods={}\n");

        Properties loaded = store().loadStrict();

        assertEquals("{}", loaded.getProperty("disabledMods"));
    }

    @Test
    void t21PropertyTextInsideValueIsNotDuplicate() throws IOException {
        writeRaw("note=disabledMods=bad\ndisabledMods={}\n");

        Properties loaded = store().loadStrict();

        assertEquals("disabledMods=bad", loaded.getProperty("note"));
        assertEquals("{}", loaded.getProperty("disabledMods"));
    }

    @Test
    void t22DuplicateRejectionLeavesFileAndDirectoryUnchanged() throws IOException {
        writeRaw("alpha=1\nalpha=2\n");
        byte[] before = readSettings();
        List<String> entriesBefore = directoryEntries();

        assertThrows(IOException.class, () -> store().loadStrict());

        assertArrayEquals(before, readSettings());
        assertEquals(entriesBefore, directoryEntries());
        assertEquals(List.of("settings.properties"), directoryEntries());
    }

    @Test
    void t23ComputeStrictReplacesExistingProperty() throws IOException {
        writeRaw("maxMemoryMb=4096\n");

        store().computeStrict(properties -> {
            properties.setProperty("maxMemoryMb", "8192");
            return writeBack();
        });

        assertEquals("8192", store().loadStrict().getProperty("maxMemoryMb"));
    }

    @Test
    void t24ComputeStrictAddsProperty() throws IOException {
        writeRaw("alpha=1\n");

        store().computeStrict(properties -> {
            properties.setProperty("beta", "2");
            return writeBack();
        });

        Properties loaded = store().loadStrict();
        assertEquals("1", loaded.getProperty("alpha"));
        assertEquals("2", loaded.getProperty("beta"));
    }

    @Test
    void t25ComputeStrictRemovesProperty() throws IOException {
        writeRaw("alpha=1\nbeta=2\n");

        store().computeStrict(properties -> {
            properties.remove("alpha");
            return writeBack();
        });

        Properties loaded = store().loadStrict();
        assertNull(loaded.getProperty("alpha"));
        assertEquals("2", loaded.getProperty("beta"));
    }

    @Test
    void t26NonStringKeyOrValueIsRejectedBeforeCommit() throws IOException {
        writeRaw("alpha=1\n");
        byte[] before = readSettings();

        assertThrows(IOException.class, () -> store().computeStrict(properties -> {
            properties.put("badValue", 123);
            return writeBack();
        }));
        assertThrows(IOException.class, () -> store().computeStrict(properties -> {
            properties.put(123, "badKey");
            return writeBack();
        }));

        assertArrayEquals(before, readSettings());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t27NullStrictComputedIsRejected() throws IOException {
        writeRaw("alpha=1\n");
        byte[] before = readSettings();

        assertThrows(NullPointerException.class,
                () -> store().computeStrict(properties -> null));

        assertArrayEquals(before, readSettings());
    }

    @Test
    void t28WriteBackFalseWithBackupRequestIsRejected() throws IOException {
        assertThrows(IllegalArgumentException.class,
                () -> new SettingsStore.StrictComputed<>(null, false, true));
        writeRaw("alpha=1\n");
        byte[] before = readSettings();

        assertThrows(IllegalArgumentException.class,
                () -> store().computeStrict(
                        properties -> new SettingsStore.StrictComputed<>(null, false, true)));

        assertArrayEquals(before, readSettings());
    }

    @Test
    void t29StrictComputedNullValueIsAllowed() throws IOException {
        String readOnly = store().computeStrict(
                properties -> new SettingsStore.StrictComputed<>(null, false, false));
        assertNull(readOnly);

        writeRaw("alpha=1\n");
        String written = store().computeStrict(properties -> {
            properties.setProperty("beta", "2");
            return new SettingsStore.StrictComputed<>(null, true, false);
        });
        assertNull(written);
        assertEquals("2", store().loadStrict().getProperty("beta"));
    }

    @Test
    void t30WriteBackFalseDoesNotWriteMissingFile() throws IOException {
        SettingsStore store = store();

        store.computeStrict(properties -> noWriteBack());

        assertFalse(Files.exists(settingsFile()));
        assertTrue(directoryEntries().isEmpty());
    }

    @Test
    void t31WriteBackFalsePreservesModifiedWorkingCopyOnDisk() throws IOException {
        writeRaw("alpha=1\n");
        byte[] before = readSettings();

        store().computeStrict(properties -> {
            properties.setProperty("alpha", "2");
            properties.setProperty("added", "1");
            return noWriteBack();
        });

        assertArrayEquals(before, readSettings());
        assertTrue(backupFiles().isEmpty());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t32UnchangedContentSkipsWrite() throws IOException {
        writeRaw("alpha=1\n");
        byte[] before = readSettings();

        store().computeStrict(properties -> writeBack());

        assertArrayEquals(before, readSettings());
        assertTrue(backupFiles().isEmpty());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t33ModifiedThenRestoredValueSkipsWrite() throws IOException {
        writeRaw("alpha=1\n");
        byte[] before = readSettings();

        store().computeStrict(properties -> {
            properties.setProperty("alpha", "2");
            properties.setProperty("alpha", "1");
            return writeBack();
        });

        assertArrayEquals(before, readSettings());
    }

    @Test
    void t34UnchangedContentPreservesCommentsLineEndingsAndOrder() throws IOException {
        writeRaw("# keep this comment\r\nfirst=1\nsecond=2\r\n");
        byte[] before = readSettings();

        store().computeStrict(properties -> writeBack());

        assertArrayEquals(before, readSettings());
    }

    @Test
    void t35MissingConfigWithEmptyResultDoesNotCreateDirectory() throws IOException {
        Path missingDirectory = dataDirectory.resolve("still-missing");
        SettingsStore store = new SettingsStore(missingDirectory);

        store.computeStrict(properties -> new SettingsStore.StrictComputed<>(
                null, true, true));

        assertFalse(Files.exists(missingDirectory));
    }

    @Test
    void t36NoChangeWithBackupRequestDoesNotCreateBackup() throws IOException {
        writeRaw("alpha=1\n");
        byte[] before = readSettings();

        store().computeStrict(properties -> writeBackWithBackup());

        assertArrayEquals(before, readSettings());
        assertTrue(backupFiles().isEmpty());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t37BackupContainsExactOriginalBytes() throws IOException {
        writeRaw("# header\nalpha=old\nbeta=2\n");
        byte[] before = readSettings();

        store().computeStrict(properties -> {
            properties.setProperty("alpha", "new");
            return writeBackWithBackup();
        });

        List<Path> backups = backupFiles();
        assertEquals(1, backups.size());
        assertArrayEquals(before, Files.readAllBytes(backups.get(0)));
        assertOwnerOnlyIfPosix(backups.get(0));
        assertEquals("new", store().loadStrict().getProperty("alpha"));
    }

    @Test
    void t38BackupPreservesUnicodeEscapesAndSpecialCharacters() throws IOException {
        writeRaw("jvmArguments=-Dgreeting=\\u4e2d\\u6587 -Dpath=C\\:\\\\games\\\\minecraft\n");
        byte[] before = readSettings();

        store().computeStrict(properties -> {
            properties.setProperty("maxMemoryMb", "4096");
            return writeBackWithBackup();
        });

        List<Path> backups = backupFiles();
        assertEquals(1, backups.size());
        assertArrayEquals(before, Files.readAllBytes(backups.get(0)));
    }

    @Test
    void t39BackupPreservesMixedCrlfAndLf() throws IOException {
        writeRaw("alpha=1\r\nbeta=2\ngamma=3\r\n");
        byte[] before = readSettings();

        store().computeStrict(properties -> {
            properties.setProperty("alpha", "9");
            return writeBackWithBackup();
        });

        List<Path> backups = backupFiles();
        assertEquals(1, backups.size());
        assertArrayEquals(before, Files.readAllBytes(backups.get(0)));
    }

    @Test
    void t40ZeroByteExistingFileCreatesZeroByteBackup() throws IOException {
        Files.createFile(settingsFile());

        store().computeStrict(properties -> {
            properties.setProperty("alpha", "1");
            return writeBackWithBackup();
        });

        List<Path> backups = backupFiles();
        assertEquals(1, backups.size());
        assertEquals(0, Files.size(backups.get(0)));
        assertArrayEquals(new byte[0], Files.readAllBytes(backups.get(0)));
    }

    @Test
    void t41MissingOriginalCreatesNoEmptyBackup() throws IOException {
        store().computeStrict(properties -> {
            properties.setProperty("alpha", "1");
            return writeBackWithBackup();
        });

        assertTrue(backupFiles().isEmpty());
        assertEquals("1", store().loadStrict().getProperty("alpha"));
    }

    @Test
    void t42ExistingHistoricalBackupIsNotOverwritten() throws IOException {
        writeRaw("alpha=old\n");
        byte[] original = readSettings();
        Path historicalBackup = dataDirectory.resolve(
                "settings.properties.pre-update-existing.bak");
        byte[] historicalBytes = "historical-backup".getBytes(StandardCharsets.ISO_8859_1);
        Files.write(historicalBackup, historicalBytes);
        SettingsStore store = customStore(
                REAL_WRITER, REAL_PUBLISHER, settings -> historicalBackup);

        assertThrows(IOException.class, () -> store.computeStrict(properties -> {
            properties.setProperty("alpha", "new");
            return writeBackWithBackup();
        }));

        assertArrayEquals(historicalBytes, Files.readAllBytes(historicalBackup));
        assertArrayEquals(original, readSettings());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t43TwoExplicitBackupsCreateIndependentFiles() throws IOException {
        writeRaw("alpha=v1\n");
        byte[] v1 = readSettings();

        store().computeStrict(properties -> {
            properties.setProperty("alpha", "v2");
            return writeBackWithBackup();
        });
        byte[] v2 = readSettings();
        List<Path> firstBackups = backupFiles();
        assertEquals(1, firstBackups.size());

        store().computeStrict(properties -> {
            properties.setProperty("alpha", "v3");
            return writeBackWithBackup();
        });
        List<Path> allBackups = backupFiles();

        assertEquals(2, allBackups.size());
        List<byte[]> contents = new ArrayList<>();
        for (Path backup : allBackups) {
            contents.add(Files.readAllBytes(backup));
        }
        assertTrue(contents.stream().anyMatch(bytes -> java.util.Arrays.equals(v1, bytes)));
        assertTrue(contents.stream().anyMatch(bytes -> java.util.Arrays.equals(v2, bytes)));
        assertEquals("v3", store().loadStrict().getProperty("alpha"));
    }

    @Test
    void t44BackupDoesNotContainModifiedWorkingCopy() throws IOException {
        writeRaw("alpha=old\n");
        byte[] original = readSettings();

        store().computeStrict(properties -> {
            properties.setProperty("alpha", "modified");
            return writeBackWithBackup();
        });

        List<Path> backups = backupFiles();
        assertEquals(1, backups.size());
        assertArrayEquals(original, Files.readAllBytes(backups.get(0)));
    }

    @Test
    void t45BackupNotRequestedCreatesNoBackup() throws IOException {
        writeRaw("alpha=old\n");

        store().computeStrict(properties -> {
            properties.setProperty("alpha", "new");
            return writeBack();
        });

        assertTrue(backupFiles().isEmpty());
        assertEquals("new", store().loadStrict().getProperty("alpha"));
    }

    @Test
    void t46StrictChangeIOExceptionPropagatesOriginalException() throws IOException {
        writeRaw("alpha=old\n");
        byte[] before = readSettings();
        IOException boom = new IOException("change-io");

        IOException thrown = assertThrows(IOException.class,
                () -> store().computeStrict(properties -> {
                    throw boom;
                }));

        assertSame(boom, thrown);
        assertArrayEquals(before, readSettings());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t47StrictChangeRuntimeExceptionPropagatesOriginalException() throws IOException {
        writeRaw("alpha=old\n");
        byte[] before = readSettings();
        IllegalStateException boom = new IllegalStateException("change-runtime");

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> store().computeStrict(properties -> {
                    throw boom;
                }));

        assertSame(boom, thrown);
        assertArrayEquals(before, readSettings());
    }

    @Test
    void t48StrictChangeErrorPropagatesWithoutCommit() throws IOException {
        writeRaw("alpha=old\n");
        byte[] before = readSettings();
        AssertionError boom = new AssertionError("change-error");

        AssertionError thrown = assertThrows(AssertionError.class,
                () -> store().computeStrict(properties -> {
                    throw boom;
                }));

        assertSame(boom, thrown);
        assertArrayEquals(before, readSettings());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t49BackupPublishFailureDoesNotPublishNewConfig() throws IOException {
        writeRaw("alpha=old\n");
        byte[] before = readSettings();
        Path blockedBackup = dataDirectory.resolve(
                "settings.properties.pre-update-blocked.bak");
        Files.createDirectory(blockedBackup);
        Path marker = Files.writeString(blockedBackup.resolve("marker"), "keep");
        SettingsStore store = customStore(
                REAL_WRITER, REAL_PUBLISHER, settings -> blockedBackup);

        assertThrows(IOException.class, () -> store.computeStrict(properties -> {
            properties.setProperty("alpha", "new");
            return writeBackWithBackup();
        }));

        assertArrayEquals(before, readSettings());
        assertEquals("keep", Files.readString(marker));
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t50TemporaryWriteFailureLeavesOriginalIntact() throws IOException {
        writeRaw("alpha=old\n");
        byte[] before = readSettings();
        SettingsStore store = customStore(
                (file, content) -> {
                    throw new IOException("temp-write-failure");
                },
                REAL_PUBLISHER,
                SettingsStoreStrictTest::uuidBackupTarget
        );

        IOException failure = assertThrows(IOException.class,
                () -> store.computeStrict(properties -> {
                    properties.setProperty("alpha", "new");
                    return writeBack();
                }));

        assertEquals("temp-write-failure", failure.getMessage());
        assertArrayEquals(before, readSettings());
        assertTrue(backupFiles().isEmpty());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t51PublishFailureKeepsPublishedBackup() throws IOException {
        writeRaw("alpha=old\n");
        byte[] before = readSettings();
        IOException boom = new IOException("publish-failure");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    throw boom;
                },
                SettingsStoreStrictTest::uuidBackupTarget
        );

        IOException thrown = assertThrows(IOException.class,
                () -> store.computeStrict(properties -> {
                    properties.setProperty("alpha", "new");
                    return writeBackWithBackup();
                }));

        assertSame(boom, thrown);
        assertArrayEquals(before, readSettings());
        List<Path> backups = backupFiles();
        assertEquals(1, backups.size());
        assertArrayEquals(before, Files.readAllBytes(backups.get(0)));
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t52AtomicMoveNotSupportedIsNotDowngraded() throws IOException {
        writeRaw("alpha=old\n");
        byte[] before = readSettings();
        AtomicMoveNotSupportedException boom = new AtomicMoveNotSupportedException(
                "source", "target", "atomic move unsupported");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    throw boom;
                },
                SettingsStoreStrictTest::uuidBackupTarget
        );

        AtomicMoveNotSupportedException thrown = assertThrows(
                AtomicMoveNotSupportedException.class,
                () -> store.computeStrict(properties -> {
                    properties.setProperty("alpha", "new");
                    return writeBack();
                }));

        assertSame(boom, thrown);
        assertArrayEquals(before, readSettings());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t53CleanupFailureDoesNotOverridePrimaryException() throws IOException {
        writeRaw("alpha=old\n");
        byte[] before = readSettings();
        IOException primary = new IOException("primary-publish-failure");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    Files.delete(source);
                    Files.createDirectory(source);
                    Files.writeString(source.resolve("blocker"), "x");
                    throw primary;
                },
                SettingsStoreStrictTest::uuidBackupTarget
        );

        IOException thrown = assertThrows(IOException.class,
                () -> store.computeStrict(properties -> {
                    properties.setProperty("alpha", "new");
                    return writeBack();
                }));

        assertSame(primary, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        assertInstanceOf(IOException.class, thrown.getSuppressed()[0]);
        assertNotSame(primary, thrown.getSuppressed()[0]);
        assertArrayEquals(before, readSettings());
    }

    @Test
    void t54NextStrictUpdateSucceedsAfterFailure() throws IOException {
        writeRaw("alpha=old\n");
        byte[] before = readSettings();
        AtomicInteger attempts = new AtomicInteger();
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    if (attempts.getAndIncrement() == 0) {
                        throw new IOException("first-publish-failure");
                    }
                    Files.move(
                            source,
                            target,
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                },
                SettingsStoreStrictTest::uuidBackupTarget
        );

        assertThrows(IOException.class, () -> store.computeStrict(properties -> {
            properties.setProperty("alpha", "first");
            return writeBack();
        }));
        assertArrayEquals(before, readSettings());

        store.computeStrict(properties -> {
            properties.setProperty("alpha", "second");
            return writeBack();
        });

        assertEquals("second", store.loadStrict().getProperty("alpha"));
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t55UnknownFieldsSurviveSuccessfulStrictUpdate() throws IOException {
        writeRaw("maxMemoryMb=4096\nunknownKey=keepMe\ninstanceAccounts={}\n");

        store().computeStrict(properties -> {
            properties.setProperty("maxMemoryMb", "8192");
            return writeBack();
        });

        Properties loaded = store().loadStrict();
        assertEquals("8192", loaded.getProperty("maxMemoryMb"));
        assertEquals("keepMe", loaded.getProperty("unknownKey"));
        assertEquals("{}", loaded.getProperty("instanceAccounts"));
    }

    @Test
    void t56TwoStrictUpdatesKeepBothFields() throws Exception {
        SettingsStore store = store();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Void> first = executor.submit(() -> {
                start.await();
                return store.computeStrict(properties -> {
                    properties.setProperty("first", "1");
                    return writeBack();
                });
            });
            Future<Void> second = executor.submit(() -> {
                start.await();
                return store.computeStrict(properties -> {
                    properties.setProperty("second", "2");
                    return writeBack();
                });
            });

            start.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        Properties loaded = store.loadStrict();
        assertEquals("1", loaded.getProperty("first"));
        assertEquals("2", loaded.getProperty("second"));
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t57NormalUpdateAndStrictUpdateKeepBothFields() throws Exception {
        SettingsStore store = store();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> normal = executor.submit(() -> {
                start.await();
                store.update(properties -> properties.setProperty("normal", "1"));
                return null;
            });
            Future<Void> strict = executor.submit(() -> {
                start.await();
                return store.computeStrict(properties -> {
                    properties.setProperty("strict", "2");
                    return writeBack();
                });
            });

            start.countDown();
            normal.get(10, TimeUnit.SECONDS);
            strict.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        Properties loaded = store.loadStrict();
        assertEquals("1", loaded.getProperty("normal"));
        assertEquals("2", loaded.getProperty("strict"));
    }

    @Test
    void t58StrictUpdateBlocksConcurrentNormalUpdateUntilRelease() throws Exception {
        writeRaw("base=0\n");
        SettingsStore store = store();
        CountDownLatch strictEntered = new CountDownLatch(1);
        CountDownLatch releaseStrict = new CountDownLatch(1);
        CountDownLatch updateAttempted = new CountDownLatch(1);
        CountDownLatch updateAcquired = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Void> strict = executor.submit(() -> store.computeStrict(properties -> {
                strictEntered.countDown();
                try {
                    if (!releaseStrict.await(10, TimeUnit.SECONDS)) {
                        throw new IOException("等待严格事务释放超时");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("严格事务被中断", e);
                }
                properties.setProperty("strict", "1");
                return writeBack();
            }));
            assertTrue(strictEntered.await(10, TimeUnit.SECONDS));

            Future<?> normal = executor.submit(() -> {
                updateAttempted.countDown();
                store.update(properties -> {
                    properties.setProperty("normal", "1");
                    updateAcquired.countDown();
                });
                return null;
            });
            assertTrue(updateAttempted.await(10, TimeUnit.SECONDS));
            assertFalse(updateAcquired.await(200, TimeUnit.MILLISECONDS),
                    "普通 update 不应在严格事务持锁期间提前写入");

            releaseStrict.countDown();
            strict.get(10, TimeUnit.SECONDS);
            normal.get(10, TimeUnit.SECONDS);
        } finally {
            releaseStrict.countDown();
            executor.shutdownNow();
        }

        Properties loaded = store.loadStrict();
        assertEquals("1", loaded.getProperty("strict"));
        assertEquals("1", loaded.getProperty("normal"));
    }

    @Test
    void t59ConcurrentNormalUpdateSucceedsAfterStrictFailure() throws Exception {
        writeRaw("base=0\n");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    throw new IOException("strict-publish-failure");
                },
                SettingsStoreStrictTest::uuidBackupTarget
        );
        CountDownLatch strictEntered = new CountDownLatch(1);
        CountDownLatch releaseStrict = new CountDownLatch(1);
        CountDownLatch updateAttempted = new CountDownLatch(1);
        CountDownLatch updateAcquired = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Void> strict = executor.submit(() -> store.computeStrict(properties -> {
                strictEntered.countDown();
                try {
                    if (!releaseStrict.await(10, TimeUnit.SECONDS)) {
                        throw new IOException("等待严格事务释放超时");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("严格事务被中断", e);
                }
                properties.setProperty("strict", "1");
                return writeBack();
            }));
            assertTrue(strictEntered.await(10, TimeUnit.SECONDS));

            Future<?> normal = executor.submit(() -> {
                updateAttempted.countDown();
                store.update(properties -> {
                    properties.setProperty("normal", "1");
                    updateAcquired.countDown();
                });
                return null;
            });
            assertTrue(updateAttempted.await(10, TimeUnit.SECONDS));
            assertFalse(updateAcquired.await(200, TimeUnit.MILLISECONDS));

            releaseStrict.countDown();
            ExecutionException failure = assertThrows(
                    ExecutionException.class, () -> strict.get(10, TimeUnit.SECONDS));
            assertInstanceOf(IOException.class, failure.getCause());
            normal.get(10, TimeUnit.SECONDS);
        } finally {
            releaseStrict.countDown();
            executor.shutdownNow();
        }

        Properties loaded = store.loadStrict();
        assertNull(loaded.getProperty("strict"));
        assertEquals("1", loaded.getProperty("normal"));
    }

    @Test
    void t60NormalLoadStillQuarantinesCorruptSettings() throws IOException {
        writeRaw("jvmArguments=\\uZZZZ\n");

        Properties loaded = store().load();

        assertTrue(loaded.isEmpty());
        assertFalse(Files.exists(settingsFile()));
        assertTrue(directoryEntries().stream().anyMatch(name ->
                name.startsWith("settings.properties.corrupt-")));
    }

    @Test
    void t61NormalUpdateStillReplacesExistingProperty() throws IOException {
        writeRaw("maxMemoryMb=4096\n");

        store().update(properties -> properties.setProperty("maxMemoryMb", "8192"));

        assertEquals("8192", store().load().getProperty("maxMemoryMb"));
    }

    @Test
    void t62NormalComputeWriteBackFalseStillLeavesFileUnchanged() throws IOException {
        writeRaw("alpha=1\n");
        byte[] before = readSettings();

        store().compute(properties -> {
            properties.setProperty("alpha", "2");
            return new SettingsStore.Computed<>(null, false);
        });

        assertArrayEquals(before, readSettings());
    }

    @Test
    void t63NormalLoadStillUsesLastDuplicateValue() throws IOException {
        writeRaw("maxMemoryMb=4096\nmaxMemoryMb=8192\n");
        byte[] before = readSettings();

        Properties loaded = store().load();

        assertEquals("8192", loaded.getProperty("maxMemoryMb"));
        assertArrayEquals(before, readSettings());
        assertFalse(directoryEntries().stream().anyMatch(name ->
                name.startsWith("settings.properties.corrupt-")));
    }

    @Test
    void t64SuccessAndNormalFailureLeaveNoTemporaryFiles() throws IOException {
        writeRaw("alpha=old\n");

        store().computeStrict(properties -> {
            properties.setProperty("alpha", "written");
            return writeBackWithBackup();
        });
        SettingsStore failing = customStore(
                REAL_WRITER,
                (source, target) -> {
                    throw new IOException("publish-failure");
                },
                SettingsStoreStrictTest::uuidBackupTarget
        );
        assertThrows(IOException.class, () -> failing.computeStrict(properties -> {
            properties.setProperty("alpha", "not-written");
            return writeBack();
        }));

        assertEquals("written", store().loadStrict().getProperty("alpha"));
        assertEquals(1, backupFiles().size());
        assertTrue(temporaryFiles().isEmpty());
    }

    @Test
    void t65ComputeStrictNestedUpdateIsRejected() throws IOException {
        writeRaw("existing=keep\n");
        byte[] before = readSettings();
        AtomicInteger innerCalls = new AtomicInteger();
        SettingsStore store = store();

        Throwable thrown = catchThrowable(() -> store.computeStrict(properties -> {
            properties.setProperty("outer", "new");
            store.update(inner -> {
                innerCalls.incrementAndGet();
                inner.setProperty("inner", "new");
            });
            return writeBackWithBackup();
        }));

        assertAll(
                () -> assertInstanceOf(IllegalStateException.class, thrown),
                () -> assertEquals(0, innerCalls.get()),
                () -> assertArrayEquals(before, readSettings()),
                () -> assertTrue(backupFiles().isEmpty()),
                () -> assertTrue(temporaryFiles().isEmpty())
        );
    }

    @Test
    void t66ComputeStrictNestedComputeIsRejected() throws IOException {
        writeRaw("existing=keep\n");
        byte[] before = readSettings();
        AtomicInteger innerCalls = new AtomicInteger();
        SettingsStore store = store();

        Throwable thrown = catchThrowable(() -> store.computeStrict(properties -> {
            properties.setProperty("outer", "new");
            store.compute(inner -> {
                innerCalls.incrementAndGet();
                inner.setProperty("inner", "new");
                return new SettingsStore.Computed<>(null, true);
            });
            return writeBackWithBackup();
        }));

        assertAll(
                () -> assertInstanceOf(IllegalStateException.class, thrown),
                () -> assertEquals(0, innerCalls.get()),
                () -> assertArrayEquals(before, readSettings()),
                () -> assertTrue(backupFiles().isEmpty()),
                () -> assertTrue(temporaryFiles().isEmpty())
        );
    }

    @Test
    void t67ComputeStrictNestedComputeStrictIsRejected() throws IOException {
        writeRaw("existing=keep\n");
        byte[] before = readSettings();
        AtomicInteger innerCalls = new AtomicInteger();
        SettingsStore store = store();

        Throwable thrown = catchThrowable(() -> store.computeStrict(outer -> {
            outer.setProperty("outer", "new");
            store.computeStrict(inner -> {
                innerCalls.incrementAndGet();
                inner.setProperty("inner", "new");
                return writeBack();
            });
            return writeBackWithBackup();
        }));

        assertAll(
                () -> assertInstanceOf(IllegalStateException.class, thrown),
                () -> assertEquals(0, innerCalls.get()),
                () -> assertArrayEquals(before, readSettings()),
                () -> assertTrue(backupFiles().isEmpty()),
                () -> assertTrue(temporaryFiles().isEmpty())
        );
    }

    @Test
    void t68UpdateNestedComputeStrictIsRejected() throws IOException {
        writeRaw("existing=keep\n");
        byte[] before = readSettings();
        AtomicInteger innerCalls = new AtomicInteger();
        SettingsStore store = store();

        Throwable thrown = catchThrowable(() -> store.update(outer -> {
            outer.setProperty("outer", "new");
            try {
                store.computeStrict(inner -> {
                    innerCalls.incrementAndGet();
                    inner.setProperty("inner", "new");
                    return writeBackWithBackup();
                });
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }));

        assertAll(
                () -> assertInstanceOf(IllegalStateException.class, thrown),
                () -> assertEquals(0, innerCalls.get()),
                () -> assertArrayEquals(before, readSettings()),
                () -> assertTrue(backupFiles().isEmpty()),
                () -> assertTrue(temporaryFiles().isEmpty())
        );
    }

    @Test
    void t69ComputeNestedComputeStrictIsRejected() throws IOException {
        writeRaw("existing=keep\n");
        byte[] before = readSettings();
        AtomicInteger innerCalls = new AtomicInteger();
        SettingsStore store = store();

        Throwable thrown = catchThrowable(() -> store.compute(outer -> {
            outer.setProperty("outer", "new");
            try {
                store.computeStrict(inner -> {
                    innerCalls.incrementAndGet();
                    inner.setProperty("inner", "new");
                    return writeBackWithBackup();
                });
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return new SettingsStore.Computed<>(null, true);
        }));

        assertAll(
                () -> assertInstanceOf(IllegalStateException.class, thrown),
                () -> assertEquals(0, innerCalls.get()),
                () -> assertArrayEquals(before, readSettings()),
                () -> assertTrue(backupFiles().isEmpty()),
                () -> assertTrue(temporaryFiles().isEmpty())
        );
    }

    @Test
    void t70OuterStrictTransactionContinuesAfterCaughtReentry() throws IOException {
        writeRaw("existing=keep\n");
        byte[] before = readSettings();
        AtomicReference<Throwable> innerFailure = new AtomicReference<>();
        AtomicInteger innerCalls = new AtomicInteger();
        SettingsStore store = store();

        store.computeStrict(outer -> {
            outer.setProperty("outer", "new");
            try {
                store.update(inner -> {
                    innerCalls.incrementAndGet();
                    inner.setProperty("inner", "new");
                });
            } catch (IllegalStateException e) {
                innerFailure.set(e);
            }
            return writeBackWithBackup();
        });

        Properties loaded = store.loadStrict();
        List<Path> backups = backupFiles();
        assertAll(
                () -> assertInstanceOf(IllegalStateException.class, innerFailure.get()),
                () -> assertEquals(0, innerCalls.get()),
                () -> assertEquals("keep", loaded.getProperty("existing")),
                () -> assertEquals("new", loaded.getProperty("outer")),
                () -> assertNull(loaded.getProperty("inner")),
                () -> assertEquals(1, backups.size()),
                () -> assertArrayEquals(before, Files.readAllBytes(backups.get(0)))
        );
    }

    @Test
    void t71StrictMarkerIsClearedAfterReentryRejection() throws IOException {
        writeRaw("existing=keep\n");
        AtomicReference<Throwable> innerFailure = new AtomicReference<>();
        SettingsStore store = store();

        store.computeStrict(outer -> {
            try {
                store.computeStrict(inner -> {
                    inner.setProperty("inner", "new");
                    return writeBack();
                });
            } catch (IllegalStateException e) {
                innerFailure.set(e);
            }
            outer.setProperty("outer", "new");
            return writeBack();
        });
        store.update(properties -> properties.setProperty("afterUpdate", "1"));
        store.computeStrict(properties -> {
            properties.setProperty("afterStrict", "2");
            return writeBack();
        });

        Properties loaded = store.loadStrict();
        assertAll(
                () -> assertInstanceOf(IllegalStateException.class, innerFailure.get()),
                () -> assertNull(loaded.getProperty("inner")),
                () -> assertEquals("1", loaded.getProperty("afterUpdate")),
                () -> assertEquals("2", loaded.getProperty("afterStrict"))
        );
    }

    @Test
    void t72StrictMarkerIsReleasedOnEveryExitPath() throws IOException {
        Path writeBackFalseDirectory = subDir("t72-writeback-false");
        SettingsStore writeBackFalse = new SettingsStore(writeBackFalseDirectory);
        writeRaw(writeBackFalseDirectory, "base=0\n");
        writeBackFalse.computeStrict(properties -> noWriteBack());
        assertStrictWriteSucceeds(writeBackFalse, "afterWriteBackFalse");

        Path sameDirectory = subDir("t72-same");
        SettingsStore same = new SettingsStore(sameDirectory);
        writeRaw(sameDirectory, "base=0\n");
        same.computeStrict(properties -> writeBack());
        assertStrictWriteSucceeds(same, "afterSame");

        Path readFailureDirectory = subDir("t72-read-failure");
        SettingsStore readFailure = new SettingsStore(readFailureDirectory);
        writeRaw(readFailureDirectory, "broken=\\uZZZZ\n");
        assertThrows(IOException.class, () -> readFailure.computeStrict(properties -> {
            properties.setProperty("x", "1");
            return writeBack();
        }));
        writeRaw(readFailureDirectory, "base=0\n");
        assertStrictWriteSucceeds(readFailure, "afterReadFailure");

        Path ioDirectory = subDir("t72-io");
        SettingsStore ioFailure = new SettingsStore(ioDirectory);
        writeRaw(ioDirectory, "base=0\n");
        assertThrows(IOException.class, () -> ioFailure.computeStrict(properties -> {
            throw new IOException("io-change");
        }));
        assertStrictWriteSucceeds(ioFailure, "afterIo");

        Path runtimeDirectory = subDir("t72-runtime");
        SettingsStore runtimeFailure = new SettingsStore(runtimeDirectory);
        writeRaw(runtimeDirectory, "base=0\n");
        assertThrows(IllegalStateException.class,
                () -> runtimeFailure.computeStrict(properties -> {
                    throw new IllegalStateException("runtime-change");
                }));
        assertStrictWriteSucceeds(runtimeFailure, "afterRuntime");

        Path errorDirectory = subDir("t72-error");
        SettingsStore errorFailure = new SettingsStore(errorDirectory);
        writeRaw(errorDirectory, "base=0\n");
        assertThrows(AssertionError.class, () -> errorFailure.computeStrict(properties -> {
            throw new AssertionError("error-change");
        }));
        assertStrictWriteSucceeds(errorFailure, "afterError");

        Path publishDirectory = subDir("t72-publish");
        writeRaw(publishDirectory, "base=0\n");
        AtomicInteger publishAttempts = new AtomicInteger();
        SettingsStore publishFailure = new SettingsStore(
                publishDirectory,
                REAL_WRITER,
                (source, target) -> {
                    if (publishAttempts.getAndIncrement() == 0) {
                        throw new IOException("publish-error");
                    }
                    Files.move(
                            source,
                            target,
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                },
                SettingsStoreStrictTest::uuidBackupTarget
        );
        assertThrows(IOException.class, () -> publishFailure.computeStrict(properties -> {
            properties.setProperty("x", "1");
            return writeBack();
        }));
        assertStrictWriteSucceeds(publishFailure, "afterPublishFailure");
    }

    @Test
    void t73StrictTransactionReadsCommittedDiskContentOnly() throws IOException {
        writeRaw("existing=keep\n");
        SettingsStore store = store();
        AtomicReference<Properties> observed = new AtomicReference<>();

        store.computeStrict(outer -> {
            outer.setProperty("outer", "uncommitted");
            observed.set(store.loadStrict());
            return noWriteBack();
        });

        Properties readInside = observed.get();
        assertNotNull(readInside);
        assertEquals("keep", readInside.getProperty("existing"));
        assertNull(readInside.getProperty("outer"));
        assertNull(store.loadStrict().getProperty("outer"));
    }

    @Test
    void t74IndependentStoreIsNotBlockedByStrictTransaction() throws IOException {
        Path outerDirectory = subDir("t74-outer");
        Path otherDirectory = subDir("t74-other");
        writeRaw(outerDirectory, "outerExisting=keep\n");
        writeRaw(otherDirectory, "otherExisting=keep\n");
        SettingsStore outerStore = new SettingsStore(outerDirectory);
        SettingsStore otherStore = new SettingsStore(otherDirectory);

        outerStore.computeStrict(outer -> {
            otherStore.computeStrict(other -> {
                other.setProperty("other", "1");
                return writeBack();
            });
            outer.setProperty("outer", "1");
            return writeBack();
        });

        assertEquals("1", outerStore.loadStrict().getProperty("outer"));
        assertEquals("1", otherStore.loadStrict().getProperty("other"));
    }

    @Test
    void t75OtherThreadNormalUpdateWaitsForStrictTransaction() throws Exception {
        writeRaw("base=0\n");
        SettingsStore store = store();
        CountDownLatch strictEntered = new CountDownLatch(1);
        CountDownLatch releaseStrict = new CountDownLatch(1);
        CountDownLatch updateAttempted = new CountDownLatch(1);
        CountDownLatch updateAcquired = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Void> strict = executor.submit(() -> store.computeStrict(properties -> {
                strictEntered.countDown();
                awaitLatch(releaseStrict);
                properties.setProperty("strict", "1");
                return writeBack();
            }));
            assertTrue(strictEntered.await(10, TimeUnit.SECONDS));

            Future<?> normal = executor.submit(() -> {
                updateAttempted.countDown();
                store.update(properties -> {
                    properties.setProperty("normal", "1");
                    updateAcquired.countDown();
                });
                return null;
            });
            assertTrue(updateAttempted.await(10, TimeUnit.SECONDS));
            assertFalse(updateAcquired.await(200, TimeUnit.MILLISECONDS));

            releaseStrict.countDown();
            strict.get(10, TimeUnit.SECONDS);
            normal.get(10, TimeUnit.SECONDS);
        } finally {
            releaseStrict.countDown();
            executor.shutdownNow();
        }

        Properties loaded = store.loadStrict();
        assertEquals("1", loaded.getProperty("strict"));
        assertEquals("1", loaded.getProperty("normal"));
    }

    @Test
    void t76OtherThreadStrictTransactionWaitsAndSucceeds() throws Exception {
        writeRaw("base=0\n");
        SettingsStore store = store();
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondAttempted = new CountDownLatch(1);
        CountDownLatch secondAcquired = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Void> first = executor.submit(() -> store.computeStrict(properties -> {
                firstEntered.countDown();
                awaitLatch(releaseFirst);
                properties.setProperty("first", "1");
                return writeBack();
            }));
            assertTrue(firstEntered.await(10, TimeUnit.SECONDS));

            Future<Void> second = executor.submit(() -> {
                secondAttempted.countDown();
                return store.computeStrict(properties -> {
                    properties.setProperty("second", "1");
                    secondAcquired.countDown();
                    return writeBack();
                });
            });
            assertTrue(secondAttempted.await(10, TimeUnit.SECONDS));
            assertFalse(secondAcquired.await(200, TimeUnit.MILLISECONDS));

            releaseFirst.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        } finally {
            releaseFirst.countDown();
            executor.shutdownNow();
        }

        Properties loaded = store.loadStrict();
        assertEquals("1", loaded.getProperty("first"));
        assertEquals("1", loaded.getProperty("second"));
    }

    @Test
    void t77AssertionErrorAfterBackupTempWriteCleansTemporaryFile() throws IOException {
        writeRaw("alpha=old\n");
        byte[] before = readSettings();
        AssertionError injected = new AssertionError("backup-write-error");
        SettingsStore store = customStore(
                (file, content) -> {
                    Files.write(file, content);
                    throw injected;
                },
                REAL_PUBLISHER,
                SettingsStoreStrictTest::uuidBackupTarget
        );

        AssertionError thrown = assertThrows(AssertionError.class,
                () -> store.computeStrict(properties -> {
                    properties.setProperty("alpha", "new");
                    return writeBackWithBackup();
                }));

        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings());
        assertTrue(backupFiles().isEmpty());
        List<Path> remainingTemporaryFiles = temporaryFiles();
        assertTrue(remainingTemporaryFiles.isEmpty(),
                () -> "残留临时文件: " + remainingTemporaryFiles);
    }

    @Test
    void t78AssertionErrorAfterStrictTempWriteKeepsBackupAndCleansTemporaryFile()
            throws IOException {
        writeRaw("alpha=old\n");
        byte[] before = readSettings();
        AssertionError injected = new AssertionError("strict-write-error");
        SettingsStore store = customStore(
                (file, content) -> {
                    Files.write(file, content);
                    if (!file.getFileName().toString().startsWith(".caml-settings-backup-")) {
                        throw injected;
                    }
                },
                REAL_PUBLISHER,
                SettingsStoreStrictTest::uuidBackupTarget
        );

        AssertionError thrown = assertThrows(AssertionError.class,
                () -> store.computeStrict(properties -> {
                    properties.setProperty("alpha", "new");
                    return writeBackWithBackup();
                }));

        List<Path> backups = backupFiles();
        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings());
        assertEquals(1, backups.size());
        assertArrayEquals(before, Files.readAllBytes(backups.get(0)));
        List<Path> remainingTemporaryFiles = temporaryFiles();
        assertTrue(remainingTemporaryFiles.isEmpty(),
                () -> "残留临时文件: " + remainingTemporaryFiles);
    }

    @Test
    void t79AssertionErrorFromPublisherKeepsBackupAndCleansTemporaryFile() throws IOException {
        writeRaw("alpha=old\n");
        byte[] before = readSettings();
        AssertionError injected = new AssertionError("publish-error");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    throw injected;
                },
                SettingsStoreStrictTest::uuidBackupTarget
        );

        AssertionError thrown = assertThrows(AssertionError.class,
                () -> store.computeStrict(properties -> {
                    properties.setProperty("alpha", "new");
                    return writeBackWithBackup();
                }));

        List<Path> backups = backupFiles();
        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings());
        assertEquals(1, backups.size());
        assertArrayEquals(before, Files.readAllBytes(backups.get(0)));
        List<Path> remainingTemporaryFiles = temporaryFiles();
        assertTrue(remainingTemporaryFiles.isEmpty(),
                () -> "残留临时文件: " + remainingTemporaryFiles);
    }

    @Test
    void t80AssertionErrorWithCleanupFailureKeepsPrimaryAndSuppressed() throws IOException {
        writeRaw("alpha=old\n");
        byte[] before = readSettings();
        AssertionError primary = new AssertionError("primary-error");
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    Files.delete(source);
                    Files.createDirectory(source);
                    Files.writeString(source.resolve("blocker"), "x");
                    throw primary;
                },
                SettingsStoreStrictTest::uuidBackupTarget
        );

        AssertionError thrown = assertThrows(AssertionError.class,
                () -> store.computeStrict(properties -> {
                    properties.setProperty("alpha", "new");
                    return writeBack();
                }));

        assertSame(primary, thrown);
        assertEquals(1, thrown.getSuppressed().length,
                () -> "suppressed 数量: " + thrown.getSuppressed().length);
        assertInstanceOf(IOException.class, thrown.getSuppressed()[0]);
        assertNotSame(primary, thrown.getSuppressed()[0]);
        assertArrayEquals(before, readSettings());
    }

    @Test
    void t81StrictUpdateSucceedsAfterAssertionErrorPublishFailure() throws IOException {
        writeRaw("alpha=old\n");
        byte[] before = readSettings();
        AssertionError injected = new AssertionError("one-shot-error");
        AtomicInteger attempts = new AtomicInteger();
        SettingsStore store = customStore(
                REAL_WRITER,
                (source, target) -> {
                    if (attempts.getAndIncrement() == 0) {
                        throw injected;
                    }
                    Files.move(
                            source,
                            target,
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                },
                SettingsStoreStrictTest::uuidBackupTarget
        );

        AssertionError thrown = assertThrows(AssertionError.class,
                () -> store.computeStrict(properties -> {
                    properties.setProperty("alpha", "first");
                    return writeBack();
                }));
        assertSame(injected, thrown);
        assertArrayEquals(before, readSettings());

        store.computeStrict(properties -> {
            properties.setProperty("alpha", "second");
            return writeBack();
        });

        assertEquals("second", store.loadStrict().getProperty("alpha"));
        List<Path> remainingTemporaryFiles = temporaryFiles();
        assertTrue(remainingTemporaryFiles.isEmpty(),
                () -> "残留临时文件: " + remainingTemporaryFiles);
    }

    private Path settingsFile() {
        return dataDirectory.resolve("settings.properties");
    }

    private SettingsStore store() {
        return new SettingsStore(dataDirectory);
    }

    private SettingsStore customStore(
            SettingsStore.TemporaryFileWriter writer,
            SettingsStore.StrictPublisher publisher,
            SettingsStore.BackupTargetProvider backupTargetProvider
    ) {
        return new SettingsStore(dataDirectory, writer, publisher, backupTargetProvider);
    }

    private Path subDir(String name) throws IOException {
        Path directory = dataDirectory.resolve(name);
        Files.createDirectories(directory);
        return directory;
    }

    private static SettingsStore.StrictComputed<Void> writeBack() {
        return new SettingsStore.StrictComputed<>(null, true, false);
    }

    private static SettingsStore.StrictComputed<Void> writeBackWithBackup() {
        return new SettingsStore.StrictComputed<>(null, true, true);
    }

    private static SettingsStore.StrictComputed<Void> noWriteBack() {
        return new SettingsStore.StrictComputed<>(null, false, false);
    }

    private static Path uuidBackupTarget(Path settingsFile) {
        return settingsFile.resolveSibling(
                "settings.properties.pre-update-" + UUID.randomUUID() + ".bak");
    }

    private void writeRaw(String content) throws IOException {
        Files.createDirectories(settingsFile().getParent());
        Files.write(settingsFile(), content.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static void writeRaw(Path directory, String content) throws IOException {
        Files.createDirectories(directory);
        Files.write(directory.resolve("settings.properties"),
                content.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static void assertStrictWriteSucceeds(
            SettingsStore store,
            String propertyName
    ) throws IOException {
        store.update(properties -> properties.setProperty("afterNormal", "1"));
        assertEquals("1", store.loadStrict().getProperty("afterNormal"));
        store.computeStrict(properties -> {
            properties.setProperty(propertyName, "1");
            return writeBack();
        });
        assertEquals("1", store.loadStrict().getProperty(propertyName));
    }

    private static void awaitLatch(CountDownLatch latch) throws IOException {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IOException("等待超时");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("等待被中断", e);
        }
    }

    private static Throwable catchThrowable(Executable executable) {
        try {
            executable.execute();
            return null;
        } catch (Throwable thrown) {
            return thrown;
        }
    }

    private byte[] readSettings() throws IOException {
        return Files.readAllBytes(settingsFile());
    }

    private IOException assertDuplicateRejected(String content) throws IOException {
        writeRaw(content);
        byte[] before = readSettings();
        IOException failure = assertThrows(IOException.class, () -> store().loadStrict());
        assertNotNull(failure.getCause());
        assertArrayEquals(before, readSettings());
        return failure;
    }

    private List<String> directoryEntries() throws IOException {
        try (Stream<Path> entries = Files.list(dataDirectory)) {
            return entries
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    private List<Path> backupFiles() throws IOException {
        try (Stream<Path> entries = Files.list(dataDirectory)) {
            return entries
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.startsWith("settings.properties.pre-update-")
                                && name.endsWith(".bak");
                    })
                    .sorted()
                    .toList();
        }
    }

    private List<Path> temporaryFiles() throws IOException {
        try (Stream<Path> entries = Files.list(dataDirectory)) {
            return entries
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.startsWith(".caml-settings-")
                                || name.startsWith(".caml-atomic-");
                    })
                    .sorted()
                    .toList();
        }
    }

    private static void createSymbolicLinkOrSkip(Path link, Path target) throws IOException {
        Files.createDirectories(link.getParent());
        try {
            Files.createSymbolicLink(link, target.toAbsolutePath());
        } catch (UnsupportedOperationException | AccessDeniedException e) {
            Assumptions.assumeTrue(false, "文件系统不支持符号链接: " + e.getMessage());
        }
    }

    private static void assertOwnerOnlyIfPosix(Path file) throws IOException {
        Set<PosixFilePermission> permissions;
        try {
            permissions = Files.getPosixFilePermissions(file);
        } catch (UnsupportedOperationException ignored) {
            return;
        }
        assertFalse(permissions.contains(PosixFilePermission.GROUP_READ));
        assertFalse(permissions.contains(PosixFilePermission.GROUP_WRITE));
        assertFalse(permissions.contains(PosixFilePermission.GROUP_EXECUTE));
        assertFalse(permissions.contains(PosixFilePermission.OTHERS_READ));
        assertFalse(permissions.contains(PosixFilePermission.OTHERS_WRITE));
        assertFalse(permissions.contains(PosixFilePermission.OTHERS_EXECUTE));
    }
}
