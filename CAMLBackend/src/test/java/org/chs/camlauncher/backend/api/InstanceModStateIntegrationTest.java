package org.chs.camlauncher.backend.api;

import com.google.gson.Gson;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.hash.HashVerifier;
import org.chs.camlauncher.backend.instance.content.InstanceDetails;
import org.chs.camlauncher.backend.instance.content.InstanceMod;
import org.chs.camlauncher.backend.instance.content.InstanceModUpdate;
import org.chs.camlauncher.backend.instance.layout.GameDataLayout;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstanceModStateIntegrationTest {
    private static final Gson GSON = new Gson();

    @TempDir
    Path root;

    @Test
    void t01OrdinaryJarScanIsEnabled() throws Exception {
        Path game = game("t01");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");

        try (CAMLBackend backend = backend(dataDir("t01"), game)) {
            InstanceDetails details = backend.instances().inspectInstance(game, "A");

            assertEquals(1, details.modCount());
            assertTrue(mod(details, "demo.jar").enabled());
        }
    }

    @Test
    void t02DisabledSuffixScanIsDisabled() throws Exception {
        Path game = game("t02");
        writeText(versionMods(game, "A").resolve("demo.jar.disabled"), "raw");

        try (CAMLBackend backend = backend(dataDir("t02"), game)) {
            assertFalse(mod(backend.instances().inspectInstance(game, "A"),
                    "demo.jar").enabled());
        }
    }

    @Test
    void t03LegacyDisabledRecordScanIsDisabled() throws Exception {
        Path game = game("t03");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");
        Path data = dataDir("t03");
        new SettingsService(data).setModDisabled(game, "A", "demo.jar", true);

        try (CAMLBackend backend = backend(data, game)) {
            assertFalse(mod(backend.instances().inspectInstance(game, "A"),
                    "demo.jar").enabled());
        }
    }

    @Test
    void t04ExplicitEnabledOverridesLegacyOnScan() throws Exception {
        Path game = game("t04");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");
        Path data = dataDir("t04");
        SettingsService settings = new SettingsService(data);
        settings.setModDisabled(game, "A", "demo.jar", true);
        settings.setModDisabledForDirectory(mods, "demo.jar", false);

        try (CAMLBackend backend = backend(data, game)) {
            assertTrue(mod(backend.instances().inspectInstance(game, "A"),
                    "demo.jar").enabled());
            assertTrue(settings.configuredDisabledModsForDirectory(game, "A", mods).isEmpty());
            assertTrue(settings.disabledMods(game, "A").contains("demo.jar"));
        }
    }

    @Test
    void t05ExplicitDisabledMarksOrdinaryJarDisabled() throws Exception {
        Path game = game("t05");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");
        Path data = dataDir("t05");
        new SettingsService(data).setModDisabledForDirectory(mods, "demo.jar", true);

        try (CAMLBackend backend = backend(data, game)) {
            assertFalse(mod(backend.instances().inspectInstance(game, "A"),
                    "demo.jar").enabled());
        }
    }

    @Test
    void t06ExplicitEnabledDoesNotOverrideDisabledSuffix() throws Exception {
        Path game = game("t06");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar.disabled"), "raw");
        Path data = dataDir("t06");
        new SettingsService(data).setModDisabledForDirectory(mods, "demo.jar", false);

        try (CAMLBackend backend = backend(data, game)) {
            assertFalse(mod(backend.instances().inspectInstance(game, "A"),
                    "demo.jar").enabled());
        }
    }

    @Test
    void t07NoneModeUsesRootMods() throws Exception {
        Path game = game("t07");
        createInstanceDir(game, "A", false);
        writeText(rootMods(game).resolve("root.jar"), "root");
        writeText(versionMods(game, "A").resolve("version.jar"), "version");
        Path data = dataDir("t07");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);

        try (CAMLBackend backend = backend(data, game)) {
            InstanceDetails details = backend.instances().inspectInstance(game, "A");

            assertEquals(rootMods(game), details.modsDirectory());
            assertEquals(List.of("root.jar"), modNames(details));
        }
    }

    @Test
    void t08FullModeUsesVersionMods() throws Exception {
        Path game = game("t08");
        createInstanceDir(game, "A", false);
        writeText(rootMods(game).resolve("root.jar"), "root");
        writeText(versionMods(game, "A").resolve("version.jar"), "version");

        try (CAMLBackend backend = backend(dataDir("t08"), game)) {
            InstanceDetails details = backend.instances().inspectInstance(game, "A");

            assertEquals(versionMods(game, "A"), details.modsDirectory());
            assertEquals(List.of("version.jar"), modNames(details));
        }
    }

    @Test
    void t09NoneAndFullSameFileNameStatesStayIndependent() throws Exception {
        Path game = game("t09");
        createInstanceDir(game, "A", false);
        writeText(rootMods(game).resolve("same.jar"), "root");
        writeText(versionMods(game, "A").resolve("same.jar"), "full");
        Path data = dataDir("t09");
        SettingsService settings = new SettingsService(data);
        settings.setModDisabledForDirectory(rootMods(game), "same.jar", false);
        settings.setModDisabledForDirectory(versionMods(game, "A"), "same.jar", true);

        try (CAMLBackend backend = backend(data, game)) {
            settings.setVersionIsolationMode(VersionIsolationMode.FULL);
            assertFalse(mod(backend.instances().inspectInstance(game, "A"),
                    "same.jar").enabled());

            settings.setVersionIsolationMode(VersionIsolationMode.NONE);
            assertTrue(mod(backend.instances().inspectInstance(game, "A"),
                    "same.jar").enabled());
        }
    }

    @Test
    void t10ModpackMarkerForcesFullScan() throws Exception {
        Path game = game("t10");
        createInstanceDir(game, "A", true);
        writeText(rootMods(game).resolve("root.jar"), "root");
        writeText(versionMods(game, "A").resolve("pack.jar"), "pack");
        Path data = dataDir("t10");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);

        try (CAMLBackend backend = backend(data, game)) {
            InstanceDetails details = backend.instances().inspectInstance(game, "A");

            assertEquals(versionMods(game, "A"), details.modsDirectory());
            assertEquals(List.of("pack.jar"), modNames(details));
        }
    }

    @Test
    void t11TwoNoneInstancesShareDirectoryState() throws Exception {
        Path game = game("t11");
        createInstanceDir(game, "A", false);
        createInstanceDir(game, "B", false);
        Path rootMods = rootMods(game);
        writeText(rootMods.resolve("shared.jar"), "shared");
        Path data = dataDir("t11");
        SettingsService settings = new SettingsService(data);
        settings.setVersionIsolationMode(VersionIsolationMode.NONE);
        settings.setModDisabledForDirectory(rootMods, "shared.jar", true);

        try (CAMLBackend backend = backend(data, game)) {
            assertFalse(mod(backend.instances().inspectInstance(game, "A"),
                    "shared.jar").enabled());
            assertFalse(mod(backend.instances().inspectInstance(game, "B"),
                    "shared.jar").enabled());
        }
    }

    @Test
    void t12TwoFullInstancesReadIndependentStates() throws Exception {
        Path game = game("t12");
        createInstanceDir(game, "A", false);
        createInstanceDir(game, "B", false);
        writeText(versionMods(game, "A").resolve("same.jar"), "a");
        writeText(versionMods(game, "B").resolve("same.jar"), "b");
        Path data = dataDir("t12");
        SettingsService settings = new SettingsService(data);
        settings.setModDisabledForDirectory(versionMods(game, "A"), "same.jar", true);
        settings.setModDisabledForDirectory(versionMods(game, "B"), "same.jar", false);

        try (CAMLBackend backend = backend(data, game)) {
            assertFalse(mod(backend.instances().inspectInstance(game, "A"),
                    "same.jar").enabled());
            assertTrue(mod(backend.instances().inspectInstance(game, "B"),
                    "same.jar").enabled());
        }
    }

    @Test
    void t13ScanDoesNotWriteConfigOrCreateBackup() throws Exception {
        Path game = game("t13");
        writeText(versionMods(game, "A").resolve("demo.jar"), "raw");
        Path data = dataDir("t13");
        writeProperties(data, Map.of("customUnknown", "keep"));
        byte[] before = Files.readAllBytes(settingsFile(data));

        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().inspectInstance(game, "A");
        }

        assertArrayEquals(before, Files.readAllBytes(settingsFile(data)));
        assertNoConfigArtifacts(data);
    }

    @Test
    void t14UpdateCheckUsesSameDirectoryAsScan() throws Exception {
        Path game = game("t14");
        createInstanceDir(game, "A", false);
        writeText(rootMods(game).resolve("root.jar"), "root");
        writeText(versionMods(game, "A").resolve("full.jar"), "full");

        try (CAMLBackend backend = backend(dataDir("t14"), game)) {
            InstanceDetails details = backend.instances().inspectInstance(game, "A");
            List<InstanceModUpdate> updates =
                    backend.instances().checkInstanceModUpdates(game, "A");

            assertEquals(versionMods(game, "A"), details.modsDirectory());
            assertEquals(List.of("full.jar"), modNames(details));
            assertEquals(List.of("full.jar"), updates.stream()
                    .map(InstanceModUpdate::fileName).toList());
        }
    }

    @Test
    void t15InvalidConfigReadProducesNoPartialDetails() throws Exception {
        Path game = game("t15");
        writeText(versionMods(game, "A").resolve("demo.jar"), "raw");
        Path data = dataDir("t15");
        try (CAMLBackend backend = backend(data, game)) {
            byte[] config = writeCorruptSettings(data,
                    propertiesBytes(Map.of("disabledMods",
                            "{\"" + instanceKey(game, "A") + "\":[\"demo.jar\",1]}")));

            assertThrows(IOException.class,
                    () -> backend.instances().inspectInstance(game, "A"));
            assertArrayEquals(config, Files.readAllBytes(settingsFile(data)));
        }
    }

    @Test
    void t16FormalDisableWritesFileAndExplicitState() throws Exception {
        Path game = game("t16");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");
        Path data = dataDir("t16");

        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().setModDisabled(game, "A", "demo.jar", true);

            assertFalse(Files.exists(mods.resolve("demo.jar")));
            assertEquals("raw", readText(mods.resolve("demo.jar.disabled")));
            SettingsService settings = new SettingsService(data);
            assertEquals(Set.of("demo.jar"),
                    settings.configuredDisabledModsForDirectory(game, "A", mods));
            assertTrue(settings.disabledMods(game, "A").isEmpty());
            String snapshot = rawProperty(data, "modStateSnapshot");
            assertNotNull(snapshot);
            assertTrue(snapshot.contains("\"baseFileName\":\"demo.jar\""));
            assertTrue(snapshot.contains("\"state\":\"DISABLED\""));
            assertNoTransactionResidue(mods);
        }
    }

    @Test
    void t17FormalEnableWritesFileAndExplicitState() throws Exception {
        Path game = game("t17");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar.disabled"), "raw");
        Path data = dataDir("t17");

        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().setModDisabled(game, "A", "demo.jar", false);

            assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
            assertFalse(Files.exists(mods.resolve("demo.jar.disabled")));
            SettingsService settings = new SettingsService(data);
            assertTrue(settings.configuredDisabledModsForDirectory(game, "A", mods).isEmpty());
            String snapshot = rawProperty(data, "modStateSnapshot");
            assertNotNull(snapshot);
            assertTrue(snapshot.contains("\"baseFileName\":\"demo.jar\""));
            assertTrue(snapshot.contains("\"state\":\"ENABLED\""));
            assertNoTransactionResidue(mods);
        }
    }

    @Test
    void t18RepeatedEnableIsIdempotentAndPersistsState() throws Exception {
        Path game = game("t18");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");
        Path data = dataDir("t18");

        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().setModDisabled(game, "A", "demo.jar", false);
            byte[] afterFirst = Files.readAllBytes(settingsFile(data));
            backend.instances().setModDisabled(game, "A", "demo.jar", false);

            assertArrayEquals(afterFirst, Files.readAllBytes(settingsFile(data)));
            String snapshot = rawProperty(data, "modStateSnapshot");
            assertNotNull(snapshot);
            assertTrue(snapshot.contains("\"state\":\"ENABLED\""));
        }
    }

    @Test
    void t19RepeatedDisableIsIdempotentAndPersistsState() throws Exception {
        Path game = game("t19");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar.disabled"), "raw");
        Path data = dataDir("t19");

        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().setModDisabled(game, "A", "demo.jar", true);
            byte[] afterFirst = Files.readAllBytes(settingsFile(data));
            backend.instances().setModDisabled(game, "A", "demo.jar", true);

            assertArrayEquals(afterFirst, Files.readAllBytes(settingsFile(data)));
            String snapshot = rawProperty(data, "modStateSnapshot");
            assertNotNull(snapshot);
            assertTrue(snapshot.contains("\"state\":\"DISABLED\""));
        }
    }

    @Test
    void t20UppercaseDisabledSuffixRestoresBaseName() throws Exception {
        Path game = game("t20");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar.DISABLED"), "raw");
        Path data = dataDir("t20");

        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().setModDisabled(game, "A", "demo.jar", false);

            assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
            assertFalse(Files.exists(mods.resolve("demo.jar.DISABLED")));
            assertTrue(new SettingsService(data).configuredDisabledModsForDirectory(
                    game, "A", mods).isEmpty());
        }
    }

    @Test
    void t21LegacyDisabledCanBeExplicitlyEnabled() throws Exception {
        Path game = game("t21");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");
        Path data = dataDir("t21");
        SettingsService settings = new SettingsService(data);
        settings.setModDisabled(game, "A", "demo.jar", true);
        String legacyBefore = rawProperty(data, "disabledMods");

        try (CAMLBackend backend = backend(data, game)) {
            assertFalse(mod(backend.instances().inspectInstance(game, "A"),
                    "demo.jar").enabled());
            backend.instances().setModDisabled(game, "A", "demo.jar", false);

            assertTrue(mod(backend.instances().inspectInstance(game, "A"),
                    "demo.jar").enabled());
            assertTrue(settings.configuredDisabledModsForDirectory(game, "A", mods).isEmpty());
            assertEquals(legacyBefore, rawProperty(data, "disabledMods"));
        }
    }

    @Test
    void t22NoneToggleDoesNotModifyFullState() throws Exception {
        Path game = game("t22");
        createInstanceDir(game, "A", false);
        Path root = rootMods(game);
        writeText(root.resolve("demo.jar"), "root");
        writeText(versionMods(game, "A").resolve("demo.jar"), "full");
        Path data = dataDir("t22");
        SettingsService settings = new SettingsService(data);
        settings.setVersionIsolationMode(VersionIsolationMode.NONE);

        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().setModDisabled(game, "A", "demo.jar", true);

            assertTrue(Files.isRegularFile(root.resolve("demo.jar.disabled")));
            assertFalse(Files.exists(root.resolve("demo.jar")));
            assertTrue(Files.isRegularFile(versionMods(game, "A").resolve("demo.jar")));
            assertTrue(settings.configuredDisabledModsForDirectory(game, "A", root)
                    .contains("demo.jar"));
            assertTrue(settings.configuredDisabledModsForDirectory(
                    game, "A", versionMods(game, "A")).isEmpty());
        }
    }

    @Test
    void t23FullToggleDoesNotModifyNoneState() throws Exception {
        Path game = game("t23");
        createInstanceDir(game, "A", false);
        Path root = rootMods(game);
        Path full = versionMods(game, "A");
        writeText(root.resolve("demo.jar"), "root");
        writeText(full.resolve("demo.jar"), "full");
        Path data = dataDir("t23");
        SettingsService settings = new SettingsService(data);
        settings.setVersionIsolationMode(VersionIsolationMode.FULL);

        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().setModDisabled(game, "A", "demo.jar", true);

            assertTrue(Files.isRegularFile(full.resolve("demo.jar.disabled")));
            assertFalse(Files.exists(full.resolve("demo.jar")));
            assertTrue(Files.isRegularFile(root.resolve("demo.jar")));
            assertTrue(settings.configuredDisabledModsForDirectory(game, "A", full)
                    .contains("demo.jar"));
            assertTrue(settings.configuredDisabledModsForDirectory(game, "A", root).isEmpty());
        }
    }

    @Test
    void t24TwoNoneInstancesCanToggleSequentially() throws Exception {
        Path game = game("t24");
        createInstanceDir(game, "A", false);
        createInstanceDir(game, "B", false);
        Path root = rootMods(game);
        writeText(root.resolve("demo.jar"), "raw");
        Path data = dataDir("t24");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);

        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().setModDisabled(game, "A", "demo.jar", true);
            assertFalse(mod(backend.instances().inspectInstance(game, "B"),
                    "demo.jar").enabled());

            backend.instances().setModDisabled(game, "B", "demo.jar", false);
            assertTrue(mod(backend.instances().inspectInstance(game, "A"),
                    "demo.jar").enabled());
        }
    }

    @Test
    void t25ModpackForcedFullToggle() throws Exception {
        Path game = game("t25");
        createInstanceDir(game, "A", true);
        writeText(rootMods(game).resolve("pack.jar"), "root");
        writeText(versionMods(game, "A").resolve("pack.jar"), "full");
        Path data = dataDir("t25");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);

        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().setModDisabled(game, "A", "pack.jar", true);

            assertTrue(Files.isRegularFile(
                    versionMods(game, "A").resolve("pack.jar.disabled")));
            assertTrue(Files.isRegularFile(rootMods(game).resolve("pack.jar")));
        }
    }

    @Test
    void t26DoubleFileConflictLeavesConfigUntouched() throws Exception {
        Path game = game("t26");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar"), "enabled");
        writeText(mods.resolve("demo.jar.disabled"), "disabled");
        Path data = dataDir("t26");

        try (CAMLBackend backend = backend(data, game)) {
            assertThrows(IOException.class, () ->
                    backend.instances().setModDisabled(game, "A", "demo.jar", true));
        }

        assertEquals("enabled", readText(mods.resolve("demo.jar")));
        assertEquals("disabled", readText(mods.resolve("demo.jar.disabled")));
        assertFalse(Files.exists(settingsFile(data)));
        assertNoConfigArtifacts(data);
    }

    @Test
    void t27MissingFileLeavesConfigUntouched() throws Exception {
        Path game = game("t27");
        Path mods = versionMods(game, "A");
        Files.createDirectories(mods);
        Path data = dataDir("t27");

        try (CAMLBackend backend = backend(data, game)) {
            assertThrows(IOException.class, () ->
                    backend.instances().setModDisabled(game, "A", "missing.jar", true));
        }

        assertTrue(entryNames(mods).isEmpty());
        assertFalse(Files.exists(settingsFile(data)));
        assertNoConfigArtifacts(data);
    }

    @Test
    void t28RejectsNonRegularModDirectory() throws Exception {
        Path game = game("t28-directory");
        Path mods = versionMods(game, "A");
        Files.createDirectories(mods.resolve("directory.jar"));
        Path data = dataDir("t28-directory");

        try (CAMLBackend backend = backend(data, game)) {
            assertThrows(IOException.class, () ->
                    backend.instances().setModDisabled(game, "A", "directory.jar", true));
            assertTrue(Files.isDirectory(mods.resolve("directory.jar")));
        }

        assertFalse(Files.exists(settingsFile(data)));
        assertNoConfigArtifacts(data);
        assertNoTransactionResidue(mods);
    }

    @Test
    void t28RejectsSymbolicLinkMod() throws Exception {
        Path capability = root.resolve("capability-symlink-t28");
        Files.createDirectories(capability);
        ensureSymbolicLinkSupport(capability);

        Path game = game("t28-symlink");
        Path mods = versionMods(game, "A");
        Files.createDirectories(mods);
        Path target = root.resolve("t28-target.jar");
        writeText(target, "target");
        Path link = mods.resolve("link.jar");
        createVerifiedSymbolicLink(link, target);
        Path data = dataDir("t28-symlink");

        try (CAMLBackend backend = backend(data, game)) {
            assertThrows(IOException.class, () ->
                    backend.instances().setModDisabled(game, "A", "link.jar", true));
            assertTrue(Files.isSymbolicLink(link));
            assertEquals("target", readText(target));
            assertFalse(Files.exists(mods.resolve("link.jar.disabled")));
        }

        assertFalse(Files.exists(settingsFile(data)));
        assertNoConfigArtifacts(data);
        assertNoTransactionResidue(mods);
    }

    @Test
    void t121OnlyKnownSymlinkCapabilityFailuresAreSkippable() {
        assertTrue(isKnownSymlinkCapabilityFailure(
                new UnsupportedOperationException("unsupported")));
        assertTrue(isKnownSymlinkCapabilityFailure(new SecurityException("denied")));
        assertTrue(isKnownSymlinkCapabilityFailure(
                new AccessDeniedException("link")));
        assertTrue(isKnownSymlinkCapabilityFailure(
                new AccessDeniedException("link", "target", "Operation not permitted")));
        assertTrue(isKnownSymlinkCapabilityFailure(
                new FileSystemException("link", "target", "Function not implemented")));
        assertFalse(isKnownSymlinkCapabilityFailure(
                new FileAlreadyExistsException("link")));
        assertFalse(isKnownSymlinkCapabilityFailure(
                new FileSystemException("link", "target", "Unknown capability failure")));
        assertFalse(isKnownSymlinkCapabilityFailure(new IOException("ordinary")));
    }

    @Test
    void t122ExistingSymbolicLinkLocationThrowsFileAlreadyExists() throws Exception {
        Path capability = root.resolve("capability-symlink-t122");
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
    void t123UnknownSymlinkProbeIoFailurePropagates() throws Exception {
        Path capability = root.resolve("capability-symlink-t123");
        Files.createDirectories(capability);
        IOException expected = new IOException("unknown symlink probe failure");

        IOException thrown = assertThrows(IOException.class,
                () -> ensureSymbolicLinkSupport(capability, (link, target) -> {
                    throw expected;
                }));

        assertSame(expected, thrown);
        assertTrue(symlinkProbeEntries(capability).isEmpty());
    }

    @Test
    void t124BusinessSymlinkCreationIoFailureIsNotSkipped() throws Exception {
        Path capability = root.resolve("capability-symlink-t124");
        Files.createDirectories(capability);
        ensureSymbolicLinkSupport(capability);
        Path target = capability.resolve("target.jar");
        writeText(target, "target");
        Path link = capability.resolve("missing").resolve("link.jar");

        assertThrows(NoSuchFileException.class,
                () -> createVerifiedSymbolicLink(link, target));
    }

    @Test
    void t126SymlinkProbeLeavesNoTemporaryFiles() throws Exception {
        Path capability = root.resolve("capability-symlink-t126");
        Files.createDirectories(capability);

        ensureSymbolicLinkSupport(capability);

        assertTrue(symlinkProbeEntries(capability).isEmpty());
    }

    @Test
    void t30ToggleSurvivesBackendRecreation() throws Exception {
        Path game = game("t30");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar"), "raw");
        Path data = dataDir("t30");

        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().setModDisabled(game, "A", "demo.jar", true);
        }
        try (CAMLBackend backend = backend(data, game)) {
            assertFalse(mod(backend.instances().inspectInstance(game, "A"),
                    "demo.jar").enabled());
            backend.instances().setModDisabled(game, "A", "demo.jar", false);
        }
        try (CAMLBackend backend = backend(data, game)) {
            assertTrue(mod(backend.instances().inspectInstance(game, "A"),
                    "demo.jar").enabled());
            assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
        }
    }

    @Test
    void t31SameNameEnabledUpdate() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = game("t31");
            Path mods = versionMods(game, "A");
            writeText(mods.resolve("demo.jar"), "old");
            Path data = dataDir("t31");
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().updateInstanceMod(
                        game, "A", "demo.jar", latestFile(server, "demo.jar", content),
                        DownloadListener.NONE);

                assertEquals(1, requests.get());
                assertEquals("new-mod", readText(mods.resolve("demo.jar")));
                SettingsService settings = new SettingsService(data);
                assertTrue(settings.configuredDisabledModsForDirectory(game, "A", mods)
                        .isEmpty());
                String snapshot = rawProperty(data, "modStateSnapshot");
                assertTrue(snapshot.contains("\"baseFileName\":\"demo.jar\""));
                assertTrue(snapshot.contains("\"state\":\"ENABLED\""));
                assertNull(rawProperty(data, "disabledMods"));
                assertNoTransactionResidue(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t32SameNameDisabledUpdate() throws Exception {
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try {
            Path game = game("t32");
            Path mods = versionMods(game, "A");
            writeText(mods.resolve("demo.jar.disabled"), "old");
            Path data = dataDir("t32");
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().updateInstanceMod(
                        game, "A", "demo.jar", latestFile(server, "demo.jar", content),
                        DownloadListener.NONE);

                assertEquals("new-mod", readText(mods.resolve("demo.jar.disabled")));
                assertFalse(Files.exists(mods.resolve("demo.jar")));
                SettingsService settings = new SettingsService(data);
                assertTrue(settings.configuredDisabledModsForDirectory(game, "A", mods)
                        .contains("demo.jar"));
                String snapshot = rawProperty(data, "modStateSnapshot");
                assertTrue(snapshot.contains("\"state\":\"DISABLED\""));
                assertNoTransactionResidue(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t33DifferentNameEnabledUpdate() throws Exception {
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try {
            Path game = game("t33");
            Path mods = versionMods(game, "A");
            writeText(mods.resolve("old.jar"), "old");
            Path data = dataDir("t33");
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        DownloadListener.NONE);

                assertFalse(Files.exists(mods.resolve("old.jar")));
                assertEquals("new-mod", readText(mods.resolve("new.jar")));
                SettingsService settings = new SettingsService(data);
                assertTrue(settings.configuredDisabledModsForDirectory(game, "A", mods)
                        .isEmpty());
                String snapshot = rawProperty(data, "modStateSnapshot");
                assertTrue(snapshot.contains("\"baseFileName\":\"new.jar\""));
                assertTrue(snapshot.contains("\"state\":\"ENABLED\""));
                assertFalse(snapshot.contains("\"baseFileName\":\"old.jar\""));
                assertNull(rawProperty(data, "disabledMods"));
                assertNoTransactionResidue(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t34DifferentNameDisabledUpdate() throws Exception {
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try {
            Path game = game("t34");
            Path mods = versionMods(game, "A");
            writeText(mods.resolve("old.jar.disabled"), "old");
            Path data = dataDir("t34");
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        DownloadListener.NONE);

                assertEquals("new-mod", readText(mods.resolve("new.jar.disabled")));
                SettingsService settings = new SettingsService(data);
                Set<String> disabled = settings.configuredDisabledModsForDirectory(
                        game, "A", mods);
                assertTrue(disabled.contains("new.jar"));
                assertFalse(disabled.contains("old.jar"));
                String snapshot = rawProperty(data, "modStateSnapshot");
                assertTrue(snapshot.contains("\"baseFileName\":\"new.jar\""));
                assertTrue(snapshot.contains("\"state\":\"DISABLED\""));
                assertFalse(snapshot.contains("\"baseFileName\":\"old.jar\""));
                assertNoTransactionResidue(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t35LegacyDisabledOnlyDifferentNameUpdate() throws Exception {
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try {
            Path game = game("t35");
            Path mods = versionMods(game, "A");
            writeText(mods.resolve("old.jar"), "old");
            Path data = dataDir("t35");
            SettingsService settings = new SettingsService(data);
            settings.setModDisabled(game, "A", "old.jar", true);
            String legacyBefore = rawProperty(data, "disabledMods");
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        DownloadListener.NONE);

                assertEquals("new-mod", readText(mods.resolve("new.jar.disabled")));
                assertEquals(Set.of("old.jar", "new.jar"),
                        settings.configuredDisabledModsForDirectory(game, "A", mods));
                assertEquals(legacyBefore, rawProperty(data, "disabledMods"));
                assertNoTransactionResidue(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t36PhysicalDisabledUpdateWritesExplicitState() throws Exception {
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try {
            Path game = game("t36");
            Path mods = versionMods(game, "A");
            writeText(mods.resolve("old.jar.disabled"), "old");
            Path data = dataDir("t36");
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        DownloadListener.NONE);

                assertEquals("new-mod", readText(mods.resolve("new.jar.disabled")));
                SettingsService settings = new SettingsService(data);
                assertEquals(Set.of("new.jar"),
                        settings.configuredDisabledModsForDirectory(game, "A", mods));
                assertNull(rawProperty(data, "disabledMods"));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t37ExplicitEnabledOverridesLegacyOnUpdate() throws Exception {
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try {
            Path game = game("t37");
            Path mods = versionMods(game, "A");
            writeText(mods.resolve("old.jar"), "old");
            Path data = dataDir("t37");
            SettingsService settings = new SettingsService(data);
            settings.setModDisabled(game, "A", "old.jar", true);
            settings.setModDisabledForDirectory(mods, "old.jar", false);
            String legacyBefore = rawProperty(data, "disabledMods");
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        DownloadListener.NONE);

                assertEquals("new-mod", readText(mods.resolve("new.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar.disabled")));
                Set<String> disabled = settings.configuredDisabledModsForDirectory(
                        game, "A", mods);
                assertFalse(disabled.contains("new.jar"));
                assertEquals(legacyBefore, rawProperty(data, "disabledMods"));
                assertTrue(mod(backend.instances().inspectInstance(game, "A"),
                        "new.jar").enabled());
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t38UpdateSurvivesBackendRecreation() throws Exception {
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try {
            Path game = game("t38");
            Path mods = versionMods(game, "A");
            writeText(mods.resolve("old.jar"), "old");
            Path data = dataDir("t38");
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        DownloadListener.NONE);
            }
            try (CAMLBackend backend = backend(data, game)) {
                assertTrue(mod(backend.instances().inspectInstance(game, "A"),
                        "new.jar").enabled());
                assertEquals("new-mod", readText(mods.resolve("new.jar")));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t39NoneAndFullDifferentNameUpdatesStayIndependent() throws Exception {
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try {
            Path game = game("t39");
            createInstanceDir(game, "A", false);
            Path root = rootMods(game);
            Path full = versionMods(game, "A");
            writeText(root.resolve("old.jar"), "root-old");
            writeText(full.resolve("old.jar"), "full-old");
            Path data = dataDir("t39");
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.NONE, DownloadListener.NONE,
                        new DownloadCancellationToken());
                assertEquals("new-mod", readText(root.resolve("new.jar")));
                assertFalse(Files.exists(root.resolve("old.jar")));
                assertEquals("full-old", readText(full.resolve("old.jar")));
                assertFalse(Files.exists(full.resolve("new.jar")));

                backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        VersionIsolationMode.FULL, DownloadListener.NONE,
                        new DownloadCancellationToken());
                assertEquals("new-mod", readText(full.resolve("new.jar")));
                assertFalse(Files.exists(full.resolve("old.jar")));
                assertEquals("new-mod", readText(root.resolve("new.jar")));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t40ModpackForcedFullUpdate() throws Exception {
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try {
            Path game = game("t40");
            createInstanceDir(game, "A", true);
            writeText(rootMods(game).resolve("old.jar"), "root-old");
            writeText(versionMods(game, "A").resolve("old.jar"), "full-old");
            Path data = dataDir("t40");
            new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        DownloadListener.NONE);

                assertEquals("new-mod", readText(versionMods(game, "A").resolve("new.jar")));
                assertFalse(Files.exists(rootMods(game).resolve("new.jar")));
                assertEquals("root-old", readText(rootMods(game).resolve("old.jar")));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t41ExistingPhysicalTargetSkipsDownload() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = game("t41");
            Path mods = versionMods(game, "A");
            writeText(mods.resolve("old.jar"), "old");
            writeText(mods.resolve("new.jar"), "existing");
            Path data = dataDir("t41");
            try (CAMLBackend backend = backend(data, game)) {
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        DownloadListener.NONE));
            }
            assertEquals(0, requests.get());
            assertEquals("old", readText(mods.resolve("old.jar")));
            assertEquals("existing", readText(mods.resolve("new.jar")));
            assertFalse(Files.exists(settingsFile(data)));
            assertNoTransactionResidue(mods);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t42ConflictingTargetExplicitStateRollsBackAndPreservesState() throws Exception {
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try {
            Path game = game("t42");
            Path mods = versionMods(game, "A");
            writeText(mods.resolve("old.jar"), "old");
            Path data = dataDir("t42");
            SettingsService settings = new SettingsService(data);
            settings.setModDisabledForDirectory(mods, "new.jar", true);
            byte[] configBefore = Files.readAllBytes(settingsFile(data));
            try (CAMLBackend backend = backend(data, game)) {
                assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                        game, "A", "old.jar", latestFile(server, "new.jar", content),
                        DownloadListener.NONE));

                assertEquals(1, requests.get());
                assertEquals("old", readText(mods.resolve("old.jar")));
                assertFalse(Files.exists(mods.resolve("new.jar")));
                assertArrayEquals(configBefore, Files.readAllBytes(settingsFile(data)));
                assertEquals(Set.of("new.jar"),
                        settings.configuredDisabledModsForDirectory(game, "A", mods));
                assertNoTransactionResidue(mods);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t47ExplicitIsolationRemainsFixedWhenConfigChangesDuringDownload() throws Exception {
        byte[] content = utf8("new-mod");
        Path game = game("t47");
        createInstanceDir(game, "A", false);
        Path root = rootMods(game);
        writeText(root.resolve("old.jar"), "old");
        Path data = dataDir("t47");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.NONE);
        AtomicReference<IOException> configFailure = new AtomicReference<>();
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/new.jar", exchange -> {
            requests.incrementAndGet();
            try {
                new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.FULL);
                exchange.sendResponseHeaders(200, content.length);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(content);
                }
            } catch (IOException e) {
                configFailure.set(e);
                exchange.close();
            }
        });
        server.start();
        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().updateInstanceMod(
                    game, "A", "old.jar", latestFile(server, "new.jar", content),
                    VersionIsolationMode.NONE, DownloadListener.NONE,
                    new DownloadCancellationToken());

            assertNull(configFailure.get());
            assertEquals(1, requests.get());
            assertEquals(VersionIsolationMode.FULL,
                    new SettingsService(data).versionIsolationMode());
            assertEquals("new-mod", readText(root.resolve("new.jar")));
            assertFalse(Files.exists(root.resolve("old.jar")));
            assertFalse(Files.exists(versionMods(game, "A").resolve("new.jar")));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t48UnrelatedSettingChangeDuringDownloadIsPreserved() throws Exception {
        byte[] content = utf8("new-mod");
        Path game = game("t48");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("old.jar"), "old");
        Path data = dataDir("t48");
        writeProperties(data, Map.of(
                "customUnknown", "keep",
                "versionIsolation", "full"));
        AtomicReference<IOException> configFailure = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/new.jar", exchange -> {
            try {
                new SettingsService(data).setMaxMemoryMb(8192);
                exchange.sendResponseHeaders(200, content.length);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(content);
                }
            } catch (IOException e) {
                configFailure.set(e);
                exchange.close();
            }
        });
        server.start();
        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().updateInstanceMod(
                    game, "A", "old.jar", latestFile(server, "new.jar", content),
                    DownloadListener.NONE);

            assertNull(configFailure.get());
            assertEquals("new-mod", readText(mods.resolve("new.jar")));
            assertEquals("8192", rawProperty(data, "maxMemoryMb"));
            assertEquals("keep", rawProperty(data, "customUnknown"));
            assertTrue(new SettingsService(data).configuredDisabledModsForDirectory(
                    game, "A", mods).isEmpty());
            assertNoTransactionResidue(mods);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t49UnprocessedHistoryReappearsAfterRename() throws Exception {
        Path game = game("t49");
        String instance = "A";
        Path mods = versionMods(game, instance);
        writeText(mods.resolve("old.jar"), "old");
        Path data = dataDir("t49");
        writeProperties(data, Map.of("disabledMods", legacyJson(game, instance, "old.jar")));
        SettingsService settings = new SettingsService(data);
        settings.setModDisabledForDirectory(mods, "old.jar", false);
        String legacyBefore = rawProperty(data, "disabledMods");
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().updateInstanceMod(
                    game, instance, "old.jar", latestFile(server, "new.jar", content),
                    DownloadListener.NONE);

            assertEquals(Set.of("old.jar"),
                    settings.configuredDisabledModsForDirectory(game, instance, mods));
            assertEquals(List.of("new.jar"),
                    modNames(backend.instances().inspectInstance(game, instance)));
            assertEquals(legacyBefore, rawProperty(data, "disabledMods"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t50ProcessedHistoryDoesNotReappearAfterRename() throws Exception {
        Path game = game("t50");
        String instance = "A";
        Path mods = versionMods(game, instance);
        writeText(mods.resolve("old.jar"), "old");
        Path data = dataDir("t50");
        writeProperties(data, Map.of(
                "disabledMods", legacyJson(game, instance, "old.jar"),
                "modStateMigrationHistory", historyJson(game, instance, "old.jar")));
        SettingsService settings = new SettingsService(data);
        settings.setModDisabledForDirectory(mods, "old.jar", false);
        String historyBefore = rawProperty(data, "modStateMigrationHistory");
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().updateInstanceMod(
                    game, instance, "old.jar", latestFile(server, "new.jar", content),
                    DownloadListener.NONE);

            assertTrue(settings.configuredDisabledModsForDirectory(
                    game, instance, mods).isEmpty());
            assertEquals(List.of("new.jar"),
                    modNames(backend.instances().inspectInstance(game, instance)));
            assertEquals(historyBefore, rawProperty(data, "modStateMigrationHistory"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t51ReaddedOldJarWithUnprocessedHistoryIsDisabled() throws Exception {
        Path game = game("t51");
        String instance = "A";
        Path mods = versionMods(game, instance);
        writeText(mods.resolve("old.jar"), "old");
        Path data = dataDir("t51");
        writeProperties(data, Map.of("disabledMods", legacyJson(game, instance, "old.jar")));
        SettingsService settings = new SettingsService(data);
        settings.setModDisabledForDirectory(mods, "old.jar", false);
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().updateInstanceMod(
                    game, instance, "old.jar", latestFile(server, "new.jar", content),
                    DownloadListener.NONE);
            writeText(mods.resolve("old.jar"), "reappeared");

            InstanceDetails details = backend.instances().inspectInstance(game, instance);
            assertFalse(mod(details, "old.jar").enabled());
            assertTrue(mod(details, "new.jar").enabled());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t52ReaddedOldJarWithProcessedHistoryIsEnabled() throws Exception {
        Path game = game("t52");
        String instance = "A";
        Path mods = versionMods(game, instance);
        writeText(mods.resolve("old.jar"), "old");
        Path data = dataDir("t52");
        writeProperties(data, Map.of(
                "disabledMods", legacyJson(game, instance, "old.jar"),
                "modStateMigrationHistory", historyJson(game, instance, "old.jar")));
        SettingsService settings = new SettingsService(data);
        settings.setModDisabledForDirectory(mods, "old.jar", false);
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().updateInstanceMod(
                    game, instance, "old.jar", latestFile(server, "new.jar", content),
                    DownloadListener.NONE);
            writeText(mods.resolve("old.jar"), "reappeared");

            InstanceDetails details = backend.instances().inspectInstance(game, instance);
            assertTrue(mod(details, "old.jar").enabled());
            assertTrue(mod(details, "new.jar").enabled());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t53ReaddedOldJarCanBeExplicitlyEnabled() throws Exception {
        Path game = game("t53");
        String instance = "A";
        Path mods = versionMods(game, instance);
        writeText(mods.resolve("old.jar"), "old");
        Path data = dataDir("t53");
        writeProperties(data, Map.of("disabledMods", legacyJson(game, instance, "old.jar")));
        SettingsService settings = new SettingsService(data);
        settings.setModDisabledForDirectory(mods, "old.jar", false);
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().updateInstanceMod(
                    game, instance, "old.jar", latestFile(server, "new.jar", content),
                    DownloadListener.NONE);
            writeText(mods.resolve("old.jar"), "reappeared");
            settings.setModDisabledForDirectory(mods, "old.jar", false);

            assertTrue(mod(backend.instances().inspectInstance(game, instance),
                    "old.jar").enabled());
            assertFalse(settings.configuredDisabledModsForDirectory(
                    game, instance, mods).contains("old.jar"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t54DisabledSuffixWinsForReaddedOldJar() throws Exception {
        Path game = game("t54");
        String instance = "A";
        Path mods = versionMods(game, instance);
        writeText(mods.resolve("old.jar"), "old");
        Path data = dataDir("t54");
        writeProperties(data, Map.of("disabledMods", legacyJson(game, instance, "old.jar")));
        SettingsService settings = new SettingsService(data);
        settings.setModDisabledForDirectory(mods, "old.jar", false);
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().updateInstanceMod(
                    game, instance, "old.jar", latestFile(server, "new.jar", content),
                    DownloadListener.NONE);
            writeText(mods.resolve("old.jar.disabled"), "reappeared");

            InstanceDetails details = backend.instances().inspectInstance(game, instance);
            assertFalse(mod(details, "old.jar").enabled());
            assertTrue(mod(details, "new.jar").enabled());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t55LegacyDisabledNewNameIsOverriddenByExplicitEnabled() throws Exception {
        Path game = game("t55");
        String instance = "A";
        Path mods = versionMods(game, instance);
        writeText(mods.resolve("old.jar"), "old");
        Path data = dataDir("t55");
        writeProperties(data, Map.of("disabledMods", legacyJson(game, instance, "new.jar")));
        SettingsService settings = new SettingsService(data);
        String legacyBefore = rawProperty(data, "disabledMods");
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().updateInstanceMod(
                    game, instance, "old.jar", latestFile(server, "new.jar", content),
                    DownloadListener.NONE);

            assertTrue(mod(backend.instances().inspectInstance(game, instance),
                    "new.jar").enabled());
            assertFalse(settings.configuredDisabledModsForDirectory(
                    game, instance, mods).contains("new.jar"));
            assertEquals(legacyBefore, rawProperty(data, "disabledMods"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t56NonCanonicalHistoryRawStringRemainsUnchanged() throws Exception {
        Path game = game("t56");
        String instance = "A";
        Path mods = versionMods(game, instance);
        writeText(mods.resolve("toggle.jar"), "toggle");
        writeText(mods.resolve("old.jar"), "old");
        Path data = dataDir("t56");
        String nonCanonical = nonCanonicalHistoryJson(game, instance, "other.jar");
        writeProperties(data, Map.of("modStateMigrationHistory", nonCanonical));
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().inspectInstance(game, instance);
            backend.instances().setModDisabled(game, instance, "toggle.jar", true);
            backend.instances().updateInstanceMod(
                    game, instance, "old.jar", latestFile(server, "new.jar", content),
                    DownloadListener.NONE);

            assertEquals(nonCanonical, rawProperty(data, "modStateMigrationHistory"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t57AccountBindingsAndUnknownPropertiesRemainUnchanged() throws Exception {
        Path game = game("t57");
        String instance = "A";
        Path mods = versionMods(game, instance);
        writeText(mods.resolve("toggle.jar"), "toggle");
        writeText(mods.resolve("old.jar"), "old");
        Path data = dataDir("t57");
        String accounts = "{\"acc\":\"account-id\"}";
        writeProperties(data, Map.of(
                "instanceAccounts", accounts,
                "customUnknown", "unknown value"));
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().inspectInstance(game, instance);
            backend.instances().setModDisabled(game, instance, "toggle.jar", true);
            backend.instances().updateInstanceMod(
                    game, instance, "old.jar", latestFile(server, "new.jar", content),
                    DownloadListener.NONE);

            assertEquals(accounts, rawProperty(data, "instanceAccounts"));
            assertEquals("unknown value", rawProperty(data, "customUnknown"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t58ScanToggleAndUpdateDoNotAutoMigrate() throws Exception {
        Path game = game("t58");
        String instance = "A";
        Path mods = versionMods(game, instance);
        writeText(mods.resolve("scan.jar"), "scan");
        writeText(mods.resolve("old.jar"), "old");
        Path data = dataDir("t58");
        writeProperties(data, Map.of("disabledMods", legacyJson(game, instance, "old.jar")));
        String legacyBefore = rawProperty(data, "disabledMods");
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().inspectInstance(game, instance);
            backend.instances().setModDisabled(game, instance, "scan.jar", true);
            backend.instances().updateInstanceMod(
                    game, instance, "old.jar", latestFile(server, "new.jar", content),
                    DownloadListener.NONE);

            assertEquals(legacyBefore, rawProperty(data, "disabledMods"));
            assertNull(rawProperty(data, "modStateMigrationHistory"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t59ScanRejectsInvalidUnicodeEscapeStrictly() throws Exception {
        Path game = game("t59");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("old.jar"), "old-mod");
        Path data = dataDir("t59");
        try (CAMLBackend backend = backend(data, game)) {
            byte[] corrupt = writeCorruptSettings(data, invalidUnicodeBytes());

            assertThrows(IOException.class,
                    () -> backend.instances().inspectInstance(game, "A"));
            assertStrictFailurePreserved(data, mods, corrupt);
        }
    }

    @Test
    void t60ToggleRejectsInvalidUnicodeEscapeStrictly() throws Exception {
        Path game = game("t60");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("old.jar"), "old-mod");
        Path data = dataDir("t60");
        try (CAMLBackend backend = backend(data, game)) {
            byte[] corrupt = writeCorruptSettings(data, invalidUnicodeBytes());

            assertThrows(IOException.class,
                    () -> backend.instances().setModDisabled(game, "A", "old.jar", true));
            assertStrictFailurePreserved(data, mods, corrupt);
        }
    }

    @Test
    void t61UpdateRejectsInvalidUnicodeEscapeStrictly() throws Exception {
        Path game = game("t61");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("old.jar"), "old-mod");
        Path data = dataDir("t61");
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try (CAMLBackend backend = backend(data, game)) {
            byte[] corrupt = writeCorruptSettings(data, invalidUnicodeBytes());

            assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                    game, "A", "old.jar", latestFile(server, "new.jar", content),
                    DownloadListener.NONE));
            assertEquals(0, requests.get());
            assertStrictFailurePreserved(data, mods, corrupt);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t62QueryRejectsInvalidUnicodeEscapeStrictly() throws Exception {
        Path game = game("t62");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("old.jar"), "old-mod");
        Path data = dataDir("t62");
        try (CAMLBackend backend = backend(data, game)) {
            byte[] corrupt = writeCorruptSettings(data, invalidUnicodeBytes());

            assertThrows(IOException.class,
                    () -> backend.instances().checkInstanceModUpdates(game, "A"));
            assertThrows(IOException.class,
                    () -> backend.instances().loadInstanceModIcon(game, "A", "old.jar"));
            assertStrictFailurePreserved(data, mods, corrupt);
        }
    }

    @Test
    void t63DuplicatePropertiesRejectedStrictly() throws Exception {
        assertConfigRejectedAcrossModEntries("t63",
                "versionIsolation=full\nversionIsolation=none\n".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void t64LegacyInvalidRejected() throws Exception {
        assertConfigRejectedAcrossModEntries("t64",
                propertiesBytes(Map.of("disabledMods", "{not-json")));
    }

    @Test
    void t65LegacyPartialRejected() throws Exception {
        Path game = game("t65");
        assertConfigRejectedAcrossModEntries("t65",
                propertiesBytes(Map.of("disabledMods",
                        "{\"" + instanceKey(game, "A") + "\":[\"old.jar\",1]}")));
    }

    @Test
    void t66SnapshotInvalidRejected() throws Exception {
        assertConfigRejectedAcrossModEntries("t66",
                propertiesBytes(Map.of("modStateSnapshot", "{bad")));
    }

    @Test
    void t67SnapshotUnsupportedVersionRejected() throws Exception {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("version", 2);
        snapshot.put("entries", List.of());
        assertConfigRejectedAcrossModEntries("t67",
                propertiesBytes(Map.of("modStateSnapshot", GSON.toJson(snapshot))));
    }

    @Test
    void t68HistoryInvalidRejected() throws Exception {
        assertConfigRejectedAcrossModEntries("t68",
                propertiesBytes(Map.of("modStateMigrationHistory", "{bad")));
    }

    @Test
    void t69HistoryUnsupportedVersionRejected() throws Exception {
        Map<String, Object> history = new LinkedHashMap<>();
        history.put("version", 2);
        history.put("processed", List.of());
        assertConfigRejectedAcrossModEntries("t69",
                propertiesBytes(Map.of("modStateMigrationHistory", GSON.toJson(history))));
    }

    @Test
    void t70GeneralSettingsStillQuarantineCorruptProperties() throws Exception {
        Path game = game("t70");
        Files.createDirectories(versionMods(game, "A"));
        Path data = dataDir("t70");
        try (CAMLBackend backend = backend(data, game)) {
            writeCorruptSettings(data, invalidUnicodeBytes());
            SettingsService settings = new SettingsService(data);

            assertEquals(SettingsService.DEFAULT_MAX_MEMORY_MB, settings.maxMemoryMb());
            try (var entries = Files.list(data)) {
                assertTrue(entries.anyMatch(path -> path.getFileName().toString()
                        .startsWith("settings.properties.corrupt-")));
            }
        }
    }

    @Test
    void t80FirstSnapshotBackupIsExactAndNotRepeated() throws Exception {
        byte[] original = "# custom comment\r\ncustomUnknown=keep\r\n"
                .getBytes(StandardCharsets.UTF_8);
        Path game = game("t80");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("old.jar"), "old");
        Path data = dataDir("t80");
        Files.createDirectories(data);
        Files.write(settingsFile(data), original);
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().updateInstanceMod(
                    game, "A", "old.jar", latestFile(server, "new.jar", content),
                    DownloadListener.NONE);

            List<Path> backups = backupFiles(data);
            assertEquals(1, backups.size());
            assertArrayEquals(original, Files.readAllBytes(backups.getFirst()));
            assertEquals("keep", rawProperty(data, "customUnknown"));

            backend.instances().updateInstanceMod(
                    game, "A", "new.jar", latestFile(server, "next.jar", content),
                    DownloadListener.NONE);
            assertEquals(1, backupFiles(data).size());
            assertEquals("keep", rawProperty(data, "customUnknown"));
            assertTrue(Files.isRegularFile(mods.resolve("next.jar")));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t81PublicToggleOverloadsRemainPresent() {
        long count = Arrays.stream(BackendInstances.class.getMethods())
                .filter(method -> method.getName().equals("setModDisabled"))
                .count();
        assertEquals(2, count);
    }

    @Test
    void t82PublicUpdateOverloadsRemainPresent() {
        long count = Arrays.stream(BackendInstances.class.getMethods())
                .filter(method -> method.getName().equals("updateInstanceMod"))
                .count();
        assertEquals(2, count);
    }

    @Test
    void t85LegacyDisabledModsKeepsLegacySemantics() throws Exception {
        Path game = game("t85");
        Path mods = versionMods(game, "A");
        Path data = dataDir("t85");
        SettingsService settings = new SettingsService(data);
        settings.setModDisabled(game, "A", "legacy.jar", true);

        assertTrue(settings.disabledMods(game, "A").contains("legacy.jar"));
        settings.setModDisabledForDirectory(mods, "legacy.jar", false);
        assertTrue(settings.disabledMods(game, "A").contains("legacy.jar"));
        assertTrue(settings.configuredDisabledModsForDirectory(game, "A", mods).isEmpty());
    }

    @Test
    void t86LegacyReplaceModStateStillWorks() throws Exception {
        Path game = game("t86");
        Path data = dataDir("t86");
        SettingsService settings = new SettingsService(data);

        settings.replaceModState(game, "A", "old.jar", "new.jar", true);

        Set<String> disabled = settings.disabledMods(game, "A");
        assertTrue(disabled.contains("new.jar"));
        assertFalse(disabled.contains("old.jar"));
        assertNull(rawProperty(data, "modStateSnapshot"));
    }

    @Test
    void t90BackendUpdateWritesDirectorySnapshotAndSurvivesRecreation() throws Exception {
        byte[] content = utf8("new-mod");
        HttpServer server = server("/new.jar", content, new AtomicInteger());
        try {
            Path game = game("t90");
            String instance = "A";
            Path mods = versionMods(game, instance);
            writeText(mods.resolve("old.jar"), "old");
            Path data = dataDir("t90");
            SettingsService seed = new SettingsService(data);
            seed.setModDisabled(game, instance, "legacy-sentinel.jar", true);
            seed.setModDisabledForDirectory(mods, "old.jar", false);
            String legacyBefore = rawProperty(data, "disabledMods");
            try (CAMLBackend backend = backend(data, game)) {
                backend.instances().updateInstanceMod(
                        game, instance, "old.jar", latestFile(server, "new.jar", content),
                        DownloadListener.NONE);

                String snapshot = rawProperty(data, "modStateSnapshot");
                assertTrue(snapshot.contains("\"baseFileName\":\"new.jar\""));
                assertFalse(snapshot.contains("\"baseFileName\":\"old.jar\""));
                assertEquals(legacyBefore, rawProperty(data, "disabledMods"));
                assertEquals(List.of("new.jar"),
                        modNames(backend.instances().inspectInstance(game, instance)));
                assertTrue(mod(backend.instances().inspectInstance(game, instance),
                        "new.jar").enabled());
            }
            try (CAMLBackend reopened = backend(data, game)) {
                assertTrue(mod(reopened.instances().inspectInstance(game, instance),
                        "new.jar").enabled());
                assertEquals(List.of("new.jar"), entryNames(mods));
                assertEquals(legacyBefore, rawProperty(data, "disabledMods"));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t91NulFileNamesCannotTouchLegalFile() throws Exception {
        Path game = game("t91");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar"), "safe");
        Path data = dataDir("t91");
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try (CAMLBackend backend = backend(data, game)) {
            List<String> nulNames = List.of("\0demo.jar", "demo.jar\0", "demo\0.jar");
            for (String name : nulNames) {
                assertThrows(IllegalArgumentException.class, () ->
                        backend.instances().setModDisabled(game, "A", name, true));
            }
            assertEquals("safe", readText(mods.resolve("demo.jar")));
            assertFalse(Files.exists(mods.resolve("demo.jar.disabled")));

            for (String name : nulNames) {
                assertThrows(IllegalArgumentException.class, () ->
                        backend.instances().updateInstanceMod(
                                game, "A", name,
                                latestFile(server, "new.jar", content),
                                DownloadListener.NONE));
            }
            assertThrows(IllegalArgumentException.class, () ->
                    backend.instances().updateInstanceMod(
                            game, "A", "demo.jar",
                            latestFile(server, "\0new.jar", content),
                            DownloadListener.NONE));
            assertEquals(0, requests.get());
            assertEquals("safe", readText(mods.resolve("demo.jar")));
            assertFalse(Files.exists(settingsFile(data)));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t92DisabledSuffixNormalizationAndInvalidNames() throws Exception {
        Path game = game("t92");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar.disabled"), "raw");
        Path data = dataDir("t92");
        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().setModDisabled(game, "A", "demo.jar.disabled", false);
            assertTrue(Files.isRegularFile(mods.resolve("demo.jar")));
            assertFalse(Files.exists(mods.resolve("demo.jar.disabled")));

            backend.instances().setModDisabled(game, "A", "demo.jar.DISABLED", true);
            assertTrue(Files.isRegularFile(mods.resolve("demo.jar.disabled")));
            assertFalse(Files.exists(mods.resolve("demo.jar")));
            byte[] configBefore = Files.readAllBytes(settingsFile(data));

            for (String name : List.of(
                    "demo.jar.disabled.disabled", "../demo.jar", "a/b.jar",
                    "a\\b.jar", "C:demo.jar")) {
                assertThrows(IllegalArgumentException.class, () ->
                        backend.instances().setModDisabled(game, "A", name, true));
            }
            assertArrayEquals(configBefore, Files.readAllBytes(settingsFile(data)));
            assertEquals("raw", readText(mods.resolve("demo.jar.disabled")));
        }
    }

    @Test
    void t93LeadingSpaceDoubleFileDisableDoesNotTouchUnrelatedFile() throws Exception {
        Path game = game("t93");
        Path mods = versionMods(game, "A");
        Path selected = mods.resolve(" demo.jar");
        Path unrelated = mods.resolve("demo.jar");
        writeText(selected, "selected");
        writeText(unrelated, "unrelated");
        Path data = dataDir("t93");

        try (CAMLBackend backend = backend(data, game)) {
            InstanceDetails details = backend.instances().inspectInstance(game, "A");
            assertEquals(Set.of(" demo.jar", "demo.jar"), Set.copyOf(modNames(details)));

            assertThrows(IllegalArgumentException.class, () ->
                    backend.instances().setModDisabled(game, "A", " demo.jar", true));
        }

        assertEquals("selected", readText(selected));
        assertEquals("unrelated", readText(unrelated));
        assertFalse(Files.exists(mods.resolve(" demo.jar.disabled")));
        assertFalse(Files.exists(mods.resolve("demo.jar.disabled")));
        assertFalse(Files.exists(settingsFile(data)));
        assertNoConfigArtifacts(data);
        assertNoTransactionResidue(mods);
    }

    @Test
    void t94LeadingSpaceDoubleFileUpdateMakesNoRequestOrChanges() throws Exception {
        Path game = game("t94");
        Path mods = versionMods(game, "A");
        Path selected = mods.resolve(" demo.jar");
        Path unrelated = mods.resolve("demo.jar");
        writeText(selected, "selected");
        writeText(unrelated, "unrelated");
        Path data = dataDir("t94");
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try (CAMLBackend backend = backend(data, game)) {
            assertThrows(IllegalArgumentException.class, () ->
                    backend.instances().updateInstanceMod(
                            game, "A", " demo.jar",
                            latestFile(server, "new.jar", content),
                            DownloadListener.NONE));

            assertEquals(0, requests.get());
            assertEquals("selected", readText(selected));
            assertEquals("unrelated", readText(unrelated));
            assertFalse(Files.exists(mods.resolve("new.jar")));
            assertFalse(Files.exists(settingsFile(data)));
            assertNoConfigArtifacts(data);
            assertNoTransactionResidue(mods);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t95InvalidTargetNameIsNotTreatedAsSameNameUpdate() throws Exception {
        Path game = game("t95");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar"), "original");
        Path data = dataDir("t95");
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try (CAMLBackend backend = backend(data, game)) {
            assertThrows(IllegalArgumentException.class, () ->
                    backend.instances().updateInstanceMod(
                            game, "A", "demo.jar",
                            latestFile(server, " demo.jar", content),
                            DownloadListener.NONE));

            assertEquals(0, requests.get());
            assertEquals("original", readText(mods.resolve("demo.jar")));
            assertFalse(Files.exists(mods.resolve(" demo.jar")));
            assertFalse(Files.exists(settingsFile(data)));
            assertNoConfigArtifacts(data);
            assertNoTransactionResidue(mods);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t96LeadingSpaceNameRejectedWhenOnlyDemoExists() throws Exception {
        Path game = game("t96");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar"), "only");
        Path data = dataDir("t96");
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try (CAMLBackend backend = backend(data, game)) {
            assertThrows(IllegalArgumentException.class, () ->
                    backend.instances().setModDisabled(game, "A", " demo.jar", true));
            assertThrows(IllegalArgumentException.class, () ->
                    backend.instances().updateInstanceMod(
                            game, "A", " demo.jar",
                            latestFile(server, "new.jar", content),
                            DownloadListener.NONE));

            assertEquals(0, requests.get());
            assertEquals("only", readText(mods.resolve("demo.jar")));
            assertFalse(Files.exists(mods.resolve("demo.jar.disabled")));
            assertFalse(Files.exists(settingsFile(data)));
            assertNoTransactionResidue(mods);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t97LeadingAndTrailingTabsRejected() throws Exception {
        Path game = game("t97");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar"), "safe");
        Path data = dataDir("t97");
        try (CAMLBackend backend = backend(data, game)) {
            for (String name : List.of("\tdemo.jar", "demo.jar\t", "\tdemo.jar\t")) {
                assertThrows(IllegalArgumentException.class, () ->
                        backend.instances().setModDisabled(game, "A", name, true));
            }
            assertEquals("safe", readText(mods.resolve("demo.jar")));
            assertFalse(Files.exists(settingsFile(data)));
            assertNoTransactionResidue(mods);
        }
    }

    @Test
    void t98IsoControlCharactersRejectedAtStartMiddleAndEnd() throws Exception {
        Path game = game("t98");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar"), "safe");
        Path data = dataDir("t98");
        try (CAMLBackend backend = backend(data, game)) {
            for (String name : List.of(
                    "\u0001demo.jar", "demo\u0001.jar", "demo.jar\u0001",
                    "\u001Fdemo.jar", "demo\u001F.jar", "demo.jar\u001F")) {
                assertThrows(IllegalArgumentException.class, () ->
                        backend.instances().setModDisabled(game, "A", name, true));
            }
            assertEquals("safe", readText(mods.resolve("demo.jar")));
            assertFalse(Files.exists(settingsFile(data)));
            assertNoTransactionResidue(mods);
        }
    }

    @Test
    void t99UnicodeEdgeSpaceCharactersRejected() throws Exception {
        Path game = game("t99");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar"), "safe");
        Path data = dataDir("t99");
        try (CAMLBackend backend = backend(data, game)) {
            for (char space : List.of('\u3000', '\u2003', '\u00A0')) {
                for (String name : List.of(
                        space + "demo.jar", "demo.jar" + space)) {
                    assertThrows(IllegalArgumentException.class, () ->
                            backend.instances().setModDisabled(game, "A", name, true));
                }
            }
            assertEquals("safe", readText(mods.resolve("demo.jar")));
            assertFalse(Files.exists(settingsFile(data)));
            assertNoTransactionResidue(mods);
        }
    }

    @Test
    void t100InternalSpaceInFileNameRemainsSupported() throws Exception {
        Path game = game("t100");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("Example Mod.jar"), "raw");
        Path data = dataDir("t100");
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().setModDisabled(game, "A", "Example Mod.jar", true);
            assertTrue(Files.isRegularFile(mods.resolve("Example Mod.jar.disabled")));
            assertFalse(Files.exists(mods.resolve("Example Mod.jar")));
            SettingsService settings = new SettingsService(data);
            assertTrue(settings.configuredDisabledModsForDirectory(game, "A", mods)
                    .contains("Example Mod.jar"));

            backend.instances().setModDisabled(game, "A", "Example Mod.jar", false);
            assertTrue(Files.isRegularFile(mods.resolve("Example Mod.jar")));
            assertFalse(Files.exists(mods.resolve("Example Mod.jar.disabled")));

            backend.instances().updateInstanceMod(
                    game, "A", "Example Mod.jar",
                    latestFile(server, "Updated Mod.jar", content),
                    DownloadListener.NONE);
            assertFalse(Files.exists(mods.resolve("Example Mod.jar")));
            assertEquals("new-mod", readText(mods.resolve("Updated Mod.jar")));
            assertEquals(1, requests.get());
            assertTrue(settings.configuredDisabledModsForDirectory(game, "A", mods).isEmpty());
            assertNoTransactionResidue(mods);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t103LegacyAndExplicitOverloadsShareNameRejection() throws Exception {
        Path game = game("t103");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar"), "original");
        Path data = dataDir("t103");
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try (CAMLBackend backend = backend(data, game)) {
            ModFile latest = latestFile(server, "new.jar", content);
            assertThrows(IllegalArgumentException.class, () ->
                    backend.instances().setModDisabled(game, "A", " demo.jar", true));
            assertThrows(IllegalArgumentException.class, () ->
                    backend.instances().setModDisabled(
                            game, "A", " demo.jar", true, VersionIsolationMode.FULL));
            assertThrows(IllegalArgumentException.class, () ->
                    backend.instances().updateInstanceMod(
                            game, "A", " demo.jar", latest, DownloadListener.NONE));
            assertThrows(IllegalArgumentException.class, () ->
                    backend.instances().updateInstanceMod(
                            game, "A", " demo.jar", latest, VersionIsolationMode.FULL,
                            DownloadListener.NONE, new DownloadCancellationToken()));

            assertEquals(0, requests.get());
            assertEquals("original", readText(mods.resolve("demo.jar")));
            assertFalse(Files.exists(settingsFile(data)));
            assertNoTransactionResidue(mods);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t104LegalTaskSucceedsAfterInvalidNameRejection() throws Exception {
        Path game = game("t104");
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("demo.jar"), "original");
        Path data = dataDir("t104");
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try (CAMLBackend backend = backend(data, game)) {
            assertThrows(IllegalArgumentException.class, () ->
                    backend.instances().setModDisabled(game, "A", " demo.jar", true));
            assertThrows(IllegalArgumentException.class, () ->
                    backend.instances().updateInstanceMod(
                            game, "A", " demo.jar",
                            latestFile(server, "new.jar", content),
                            DownloadListener.NONE));

            backend.instances().setModDisabled(game, "A", "demo.jar", true);
            assertEquals("original", readText(mods.resolve("demo.jar.disabled")));
            backend.instances().updateInstanceMod(
                    game, "A", "demo.jar",
                    latestFile(server, "new.jar", content),
                    DownloadListener.NONE);

            assertEquals(1, requests.get());
            assertEquals("new-mod", readText(mods.resolve("new.jar.disabled")));
            assertFalse(Files.exists(mods.resolve("demo.jar")));
            assertFalse(Files.exists(mods.resolve("demo.jar.disabled")));
            assertNoTransactionResidue(mods);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t131LegalReplacementCharacterDisabledUpdatePersistsState() throws Exception {
        Path game = game("t131");
        Path mods = versionMods(game, "A");
        Path oldFile = mods.resolve("x-\uFFFD.jar.disabled");
        writeText(oldFile, "old-mod");
        Path data = dataDir("t131");
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().updateInstanceMod(
                    game, "A", "x-\uFFFD.jar",
                    latestFile(server, "new.jar", content), DownloadListener.NONE);

            assertEquals(1, requests.get());
            assertFalse(Files.exists(oldFile));
            assertFalse(Files.exists(mods.resolve("new.jar")));
            assertEquals("new-mod", readText(mods.resolve("new.jar.disabled")));
            assertEquals(Set.of("new.jar"), new SettingsService(data)
                    .configuredDisabledModsForDirectory(game, "A", mods));
            String snapshot = rawProperty(data, "modStateSnapshot");
            assertTrue(snapshot.contains("\"baseFileName\":\"new.jar\""));
            assertTrue(snapshot.contains("\"state\":\"DISABLED\""));
            assertNull(rawProperty(data, "disabledMods"));
            assertNoTransactionResidue(mods);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t134ScannedLegitimateNameReplacedByRawByteLookalikeRejected() throws Exception {
        Path game = game("t134");
        Path mods = versionMods(game, "A");
        requireRawByteFileNameSupport(mods);
        Path legitimate = mods.resolve("x-\uFFFD.jar");
        writeText(legitimate, "legitimate");
        Path moved = root.resolve("t134-moved").resolve("x-\uFFFD.jar");
        Files.createDirectories(moved.getParent());
        Path raw = rawBytePath(mods, "x-%FF.jar");
        Path data = dataDir("t134");
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try (CAMLBackend backend = backend(data, game)) {
            InstanceDetails details = backend.instances().inspectInstance(game, "A");
            String scannedName = mod(details, "x-\uFFFD.jar").fileName();
            Files.move(legitimate, moved);
            writeText(raw, "foreign");

            assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                    game, "A", scannedName,
                    latestFile(server, "new.jar", content), DownloadListener.NONE));

            assertEquals(0, requests.get());
            assertEquals("legitimate", readText(moved));
            assertEquals("foreign", readText(raw));
            assertFalse(Files.exists(legitimate));
            assertFalse(Files.exists(mods.resolve("new.jar")));
            assertFalse(Files.exists(settingsFile(data)));
            assertNoTransactionResidue(mods);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t136SourceReplacedByRawByteLookalikeDuringDownloadRejected() throws Exception {
        Path game = game("t136");
        Path mods = versionMods(game, "A");
        requireRawByteFileNameSupport(mods);
        Path legitimate = mods.resolve("x-\uFFFD.jar");
        writeText(legitimate, "old-mod");
        Path moved = root.resolve("t136-moved.jar");
        Path raw = rawBytePath(mods, "x-%FF.jar");
        Path data = dataDir("t136");
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<IOException> replacementFailure = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/new.jar", exchange -> {
            requests.incrementAndGet();
            try {
                Files.move(legitimate, moved);
                writeText(raw, "foreign");
                exchange.sendResponseHeaders(200, content.length);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(content);
                }
            } catch (IOException e) {
                replacementFailure.set(e);
                exchange.close();
            }
        });
        server.start();
        try (CAMLBackend backend = backend(data, game)) {
            assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                    game, "A", "x-\uFFFD.jar",
                    latestFile(server, "new.jar", content), DownloadListener.NONE));

            assertNull(replacementFailure.get());
            assertEquals(1, requests.get());
            assertEquals("old-mod", readText(moved));
            assertEquals("foreign", readText(raw));
            assertFalse(Files.exists(legitimate));
            assertFalse(Files.exists(mods.resolve("new.jar")));
            assertFalse(Files.exists(settingsFile(data)));
            assertNoTransactionResidue(mods);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t137RawByteTargetAppearsDuringDownloadRejected() throws Exception {
        Path game = game("t137");
        Path mods = versionMods(game, "A");
        requireRawByteFileNameSupport(mods);
        Path oldFile = mods.resolve("old.jar");
        writeText(oldFile, "old-mod");
        Path rawTarget = rawBytePath(mods, "x-%FF.jar");
        Path data = dataDir("t137");
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<IOException> targetFailure = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/new.jar", exchange -> {
            requests.incrementAndGet();
            try {
                writeText(rawTarget, "foreign");
                exchange.sendResponseHeaders(200, content.length);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(content);
                }
            } catch (IOException e) {
                targetFailure.set(e);
                exchange.close();
            }
        });
        server.start();
        try (CAMLBackend backend = backend(data, game)) {
            assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                    game, "A", "old.jar",
                    latestFile(server, "x-\uFFFD.jar", content), DownloadListener.NONE));

            assertNull(targetFailure.get());
            assertEquals(1, requests.get());
            assertEquals("old-mod", readText(oldFile));
            assertEquals("foreign", readText(rawTarget));
            assertFalse(Files.exists(mods.resolve("x-\uFFFD.jar")));
            assertFalse(Files.exists(settingsFile(data)));
            assertNoTransactionResidue(mods);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t140RejectedRawByteCandidateDoesNotBreakLaterBackendUpdate() throws Exception {
        Path game = game("t140");
        Path mods = versionMods(game, "A");
        requireRawByteFileNameSupport(mods);
        Path raw = rawBytePath(mods, "x-%FF.jar");
        writeText(raw, "foreign");
        Path normal = mods.resolve("normal.jar");
        writeText(normal, "old-mod");
        Path data = dataDir("t140");
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try (CAMLBackend backend = backend(data, game)) {
            assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                    game, "A", "x-\uFFFD.jar",
                    latestFile(server, "new.jar", content), DownloadListener.NONE));
            assertEquals(0, requests.get());

            backend.instances().updateInstanceMod(
                    game, "A", "normal.jar",
                    latestFile(server, "new.jar", content), DownloadListener.NONE);

            assertEquals(1, requests.get());
            assertFalse(Files.exists(normal));
            assertEquals("new-mod", readText(mods.resolve("new.jar")));
            assertEquals("foreign", readText(raw));
            assertTrue(new SettingsService(data).configuredDisabledModsForDirectory(
                    game, "A", mods).isEmpty());
            assertNoTransactionResidue(mods);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t141LegacyAndExplicitUpdateOverloadsRejectRawByteCandidate() throws Exception {
        Path game = game("t141");
        Path mods = versionMods(game, "A");
        requireRawByteFileNameSupport(mods);
        Path raw = rawBytePath(mods, "x-%FF.jar");
        writeText(raw, "foreign");
        Path data = dataDir("t141");
        new SettingsService(data).setVersionIsolationMode(VersionIsolationMode.FULL);
        byte[] configBefore = Files.readAllBytes(settingsFile(data));
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try (CAMLBackend backend = backend(data, game)) {
            ModFile latest = latestFile(server, "new.jar", content);
            assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                    game, "A", "x-\uFFFD.jar", latest, DownloadListener.NONE));
            assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                    game, "A", "x-\uFFFD.jar", latest, VersionIsolationMode.FULL,
                    DownloadListener.NONE, new DownloadCancellationToken()));

            assertEquals(0, requests.get());
            assertEquals("foreign", readText(raw));
            assertFalse(Files.exists(mods.resolve("new.jar")));
            assertArrayEquals(configBefore, Files.readAllBytes(settingsFile(data)));
            assertNoTransactionResidue(mods);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t142NoneAndFullRawByteCandidatesStayIsolated() throws Exception {
        Path game = game("t142");
        createInstanceDir(game, "A", false);
        Path rootDirectory = rootMods(game);
        Path fullDirectory = versionMods(game, "A");
        requireRawByteFileNameSupport(fullDirectory);
        Path rootLegitimate = rootDirectory.resolve("x-\uFFFD.jar");
        writeText(rootLegitimate, "root-legit");
        Path fullRaw = rawBytePath(fullDirectory, "x-%FF.jar");
        writeText(fullRaw, "full-foreign");
        Path data = dataDir("t142");
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try (CAMLBackend backend = backend(data, game)) {
            backend.instances().updateInstanceMod(
                    game, "A", "x-\uFFFD.jar",
                    latestFile(server, "new.jar", content),
                    VersionIsolationMode.NONE, DownloadListener.NONE,
                    new DownloadCancellationToken());

            assertEquals(1, requests.get());
            assertEquals("new-mod", readText(rootDirectory.resolve("new.jar")));
            assertFalse(Files.exists(rootLegitimate));
            assertEquals("full-foreign", readText(fullRaw));

            byte[] configBefore = Files.readAllBytes(settingsFile(data));
            assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                    game, "A", "x-\uFFFD.jar",
                    latestFile(server, "new.jar", content),
                    VersionIsolationMode.FULL, DownloadListener.NONE,
                    new DownloadCancellationToken()));

            assertEquals(1, requests.get());
            assertEquals("full-foreign", readText(fullRaw));
            assertFalse(Files.exists(fullDirectory.resolve("new.jar")));
            assertArrayEquals(configBefore, Files.readAllBytes(settingsFile(data)));
            assertNoTransactionResidue(rootDirectory);
            assertNoTransactionResidue(fullDirectory);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void t143RawByteRejectionKeepsConfigBytesBackupsAndHistoryUnchanged() throws Exception {
        Path game = game("t143");
        Path mods = versionMods(game, "A");
        requireRawByteFileNameSupport(mods);
        Path normal = mods.resolve("normal.jar");
        writeText(normal, "normal");
        Path raw = rawBytePath(mods, "x-%FF.jar");
        writeText(raw, "foreign");
        Path data = dataDir("t143");
        writeProperties(data, Map.of(
                "disabledMods", legacyJson(game, "A", "legacy.jar"),
                "modStateMigrationHistory", nonCanonicalHistoryJson(game, "A", "legacy.jar"),
                "instanceAccounts", "{\"acc\":\"account-id\"}",
                "customUnknown", "keep"));
        SettingsService settings = new SettingsService(data);
        settings.setModDisabledForDirectory(mods, "seed.jar", false);
        byte[] configBefore = Files.readAllBytes(settingsFile(data));
        int backupsBefore = backupFiles(data).size();
        String legacyBefore = rawProperty(data, "disabledMods");
        String historyBefore = rawProperty(data, "modStateMigrationHistory");
        String accountsBefore = rawProperty(data, "instanceAccounts");
        String unknownBefore = rawProperty(data, "customUnknown");
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try (CAMLBackend backend = backend(data, game)) {
            assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                    game, "A", "x-\uFFFD.jar",
                    latestFile(server, "new.jar", content), DownloadListener.NONE));

            assertEquals(0, requests.get());
            assertArrayEquals(configBefore, Files.readAllBytes(settingsFile(data)));
            assertEquals(backupsBefore, backupFiles(data).size());
            assertEquals(legacyBefore, rawProperty(data, "disabledMods"));
            assertEquals(historyBefore, rawProperty(data, "modStateMigrationHistory"));
            assertEquals(accountsBefore, rawProperty(data, "instanceAccounts"));
            assertEquals(unknownBefore, rawProperty(data, "customUnknown"));
            assertEquals("normal", readText(normal));
            assertEquals("foreign", readText(raw));
            assertFalse(Files.exists(mods.resolve("new.jar")));
            assertNoTransactionResidue(mods);
        } finally {
            server.stop(0);
        }
    }

    private void assertConfigRejectedAcrossModEntries(String scenario, byte[] configBytes)
            throws Exception {
        Path game = game(scenario);
        Path mods = versionMods(game, "A");
        writeText(mods.resolve("old.jar"), "old-mod");
        Path data = dataDir(scenario);
        byte[] content = utf8("new-mod");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server("/new.jar", content, requests);
        try (CAMLBackend backend = backend(data, game)) {
            writeCorruptSettings(data, configBytes);

            assertThrows(IOException.class,
                    () -> backend.instances().inspectInstance(game, "A"));
            assertThrows(IOException.class,
                    () -> backend.instances().setModDisabled(game, "A", "old.jar", true));
            assertThrows(IOException.class,
                    () -> backend.instances().checkInstanceModUpdates(game, "A"));
            assertThrows(IOException.class, () -> backend.instances().updateInstanceMod(
                    game, "A", "old.jar", latestFile(server, "new.jar", content),
                    DownloadListener.NONE));

            assertEquals(0, requests.get());
            assertStrictFailurePreserved(data, mods, configBytes);
        } finally {
            server.stop(0);
        }
    }

    private static void assertStrictFailurePreserved(Path data, Path mods, byte[] settingsBefore)
            throws IOException {
        assertArrayEquals(settingsBefore, Files.readAllBytes(settingsFile(data)));
        assertEquals(List.of("old.jar"), entryNames(mods));
        assertEquals("old-mod", readText(mods.resolve("old.jar")));
        assertNoConfigArtifacts(data);
        assertNoTransactionResidue(mods);
    }

    private static byte[] invalidUnicodeBytes() {
        return "versionIsolation=full\njvmArguments=\\uZZZZ\n"
                .getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] writeCorruptSettings(Path data, byte[] bytes) throws IOException {
        Files.createDirectories(data);
        Path settings = settingsFile(data);
        Files.write(settings, bytes);
        return Files.readAllBytes(settings);
    }

    private static void assertNoConfigArtifacts(Path data) throws IOException {
        if (!Files.isDirectory(data)) {
            return;
        }
        try (var entries = Files.list(data)) {
            assertTrue(entries.noneMatch(path -> {
                String name = path.getFileName().toString();
                return name.startsWith("settings.properties.corrupt-")
                        || name.startsWith("settings.properties.pre-update-")
                        || name.startsWith(".caml-settings-");
            }));
        }
    }

    private static void assertNoTransactionResidue(Path mods) throws IOException {
        if (!Files.isDirectory(mods)) {
            return;
        }
        try (var entries = Files.list(mods)) {
            assertTrue(entries.noneMatch(path -> {
                String name = path.getFileName().toString();
                return name.startsWith(".caml-mod-update-")
                        || name.startsWith(".caml-mod-toggle-");
            }));
        }
    }

    private static List<Path> backupFiles(Path data) throws IOException {
        try (var entries = Files.list(data)) {
            return entries
                    .filter(path -> path.getFileName().toString()
                            .startsWith("settings.properties.pre-update-"))
                    .toList();
        }
    }

    private static CAMLBackend backend(Path data, Path game) {
        return new CAMLBackend(new BackendConfig(data, game));
    }

    private Path game(String name) {
        return root.resolve(name).resolve("game").toAbsolutePath().normalize();
    }

    private Path dataDir(String name) {
        return root.resolve(name).resolve("data").toAbsolutePath().normalize();
    }

    private static Path versionDir(Path game, String instance) {
        return game.resolve("versions").resolve(instance);
    }

    private static Path versionMods(Path game, String instance) {
        return versionDir(game, instance).resolve("mods");
    }

    private static Path rootMods(Path game) {
        return game.resolve("mods");
    }

    private static void createInstanceDir(Path game, String instance, boolean modpack)
            throws IOException {
        Path version = versionDir(game, instance);
        Files.createDirectories(version);
        if (modpack) {
            Files.writeString(version.resolve(GameDataLayout.MODPACK_MARKER_FILE), "{}");
        }
    }

    private static Path settingsFile(Path data) {
        return data.resolve("settings.properties");
    }

    private static void writeProperties(Path data, Map<String, String> values) throws IOException {
        Files.createDirectories(data);
        try (OutputStream output = Files.newOutputStream(settingsFile(data))) {
            byte[] bytes = propertiesBytes(values);
            output.write(bytes);
        }
    }

    private static byte[] propertiesBytes(Map<String, String> values) throws IOException {
        Properties properties = new Properties();
        values.forEach(properties::setProperty);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        properties.store(output, null);
        return output.toByteArray();
    }

    private static Properties loadSettings(Path data) throws IOException {
        Path file = settingsFile(data);
        Properties properties = new Properties();
        if (!Files.exists(file)) {
            return properties;
        }
        try (InputStream input = Files.newInputStream(file)) {
            properties.load(input);
        }
        return properties;
    }

    private static String rawProperty(Path data, String key) throws IOException {
        return loadSettings(data).getProperty(key);
    }

    private static void requireRawByteFileNameSupport(Path mods) {
        Assumptions.assumeFalse(
                File.separatorChar == '\\',
                "Windows 文件系统不支持不可无损的原始字节文件名");
        Path raw = rawBytePath(mods, "probe-%FF.jar");
        Path name = raw.getFileName();
        Path decoded = name.getFileSystem().getPath(name.toString());
        assertFalse(name.equals(decoded), "当前平台应保留不可无损原始字节文件名");
        assertEquals(name.toString(), decoded.toString());
    }

    private static Path rawBytePath(Path directory, String rawSuffix) {
        String base = directory.toUri().toASCIIString();
        String separator = base.endsWith("/") ? "" : "/";
        return Path.of(URI.create(base + separator + rawSuffix));
    }

    private static void writeText(Path path, String value) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, value, StandardCharsets.UTF_8);
    }

    private static String readText(Path path) throws IOException {
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    private static List<String> entryNames(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (var entries = Files.list(directory)) {
            return entries
                    .map(path -> path.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }

    private static List<String> modNames(InstanceDetails details) {
        return details.mods().stream().map(InstanceMod::fileName).toList();
    }

    private static InstanceMod mod(InstanceDetails details, String fileName) {
        return details.mods().stream()
                .filter(mod -> mod.fileName().equals(fileName))
                .findFirst()
                .orElseThrow();
    }

    private static String instanceKey(Path game, String instance) {
        String value = game.toAbsolutePath().normalize() + "\n" + instance;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                value.getBytes(StandardCharsets.UTF_8));
    }

    private static String legacyJson(Path game, String instance, String... files) {
        return GSON.toJson(Map.of(instanceKey(game, instance), List.of(files)));
    }

    private static String historyJson(Path game, String instance, String... files) {
        List<Map<String, String>> processed = Arrays.stream(files)
                .map(file -> Map.of(
                        "legacyInstanceKey", instanceKey(game, instance),
                        "legacyFileName", file))
                .toList();
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("version", 1);
        document.put("processed", processed);
        return GSON.toJson(document);
    }

    private static String nonCanonicalHistoryJson(Path game, String instance, String... files) {
        String canonical = historyJson(game, instance, files);
        String nonCanonical = canonical.replace("\":", "\" : ").replace(",\"", ", \"");
        assertFalse(canonical.equals(nonCanonical));
        return nonCanonical;
    }

    private static void createVerifiedSymbolicLink(Path link, Path target) throws IOException {
        Files.createSymbolicLink(link, target.toAbsolutePath());
    }

    private static void ensureSymbolicLinkSupport(Path parent) throws IOException {
        ensureSymbolicLinkSupport(parent,
                (link, target) -> Files.createSymbolicLink(link, target));
    }

    private static void ensureSymbolicLinkSupport(Path parent, SymlinkCreator creator)
            throws IOException {
        Path probeDirectory = Files.createTempDirectory(parent, ".symlink-probe-");
        Path probeTarget = probeDirectory.resolve("probe-target");
        Path probeLink = probeDirectory.resolve("probe-link");
        try {
            Files.writeString(probeTarget, "probe", StandardCharsets.UTF_8);
            try {
                creator.create(probeLink, probeTarget);
            } catch (UnsupportedOperationException e) {
                Assumptions.assumeTrue(false,
                        "文件系统不支持符号链接: " + e.getMessage());
                return;
            } catch (AccessDeniedException e) {
                if (isKnownSymlinkCapabilityFailure(e)) {
                    Assumptions.assumeTrue(false,
                            "当前平台不允许创建符号链接: " + e.getMessage());
                    return;
                }
                throw e;
            } catch (SecurityException e) {
                Assumptions.assumeTrue(false,
                        "平台安全策略禁止创建符号链接: " + e.getMessage());
                return;
            } catch (FileSystemException e) {
                if (isKnownSymlinkCapabilityFailure(e)) {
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

    private static boolean isKnownSymlinkCapabilityFailure(Throwable failure) {
        if (failure instanceof UnsupportedOperationException
                || failure instanceof SecurityException) {
            return true;
        }
        if (failure instanceof AccessDeniedException accessDenied) {
            String reason = accessDenied.getReason();
            return reason == null || isKnownSymlinkUnsupportedReason(reason);
        }
        if (failure instanceof FileSystemException fileSystem) {
            return isKnownSymlinkUnsupportedReason(fileSystem.getReason());
        }
        return false;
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

    private static List<Path> symlinkProbeEntries(Path parent) throws IOException {
        try (var entries = Files.list(parent)) {
            return entries
                    .filter(path -> path.getFileName().toString()
                            .startsWith(".symlink-probe-"))
                    .toList();
        }
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static HttpServer server(String path, byte[] content, AtomicInteger requests)
            throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(path, exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, content.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(content);
            }
        });
        server.start();
        return server;
    }

    private static ModFile latestFile(HttpServer server, String fileName, byte[] content) {
        return new ModFile(
                ModSource.MODRINTH, "project", "version", "New", "2.0", fileName,
                List.of(URI.create("http://127.0.0.1:" + server.getAddress().getPort()
                        + "/new.jar")),
                HashVerifier.sha1(content), null, content.length,
                List.of("1.21.4"), List.of("fabric"), List.of(), "", 1);
    }

    @FunctionalInterface
    private interface SymlinkCreator {
        void create(Path link, Path target) throws IOException;
    }
}
