package org.chs.camlauncher.backend.settings;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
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
import java.util.stream.Stream;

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
