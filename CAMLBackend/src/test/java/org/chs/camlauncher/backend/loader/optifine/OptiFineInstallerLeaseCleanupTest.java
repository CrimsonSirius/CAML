package org.chs.camlauncher.backend.loader.optifine;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.plan.AssetDownloadPlanner;
import org.chs.camlauncher.backend.download.plan.DownloadPlanner;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.install.VersionDirectoryStage;
import org.chs.camlauncher.backend.instance.install.VersionInstaller;
import org.chs.camlauncher.backend.loader.ExternalLoaderInstaller;
import org.chs.camlauncher.backend.loader.InstallerApprovalService;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.VersionManifestService;
import org.chs.camlauncher.backend.runtime.locator.JavaLocator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptiFineInstallerLeaseCleanupTest {
    @Test
    void closesPendingOutcomeWhenReadLeaseCloseFails(@TempDir Path root) throws Exception {
        Path gameDirectory = Files.createDirectories(root.resolve("game"));
        Path source = Files.createDirectories(root.resolve("generated"))
                .resolve("OptiFine-1.20.1_HD_U_I6.jar");
        Files.writeString(source, "pending-mod", StandardCharsets.UTF_8);
        Path target = gameDirectory.resolve("mods/OptiFine-1.20.1_HD_U_I6.jar");
        InstallerApprovalService approval = new InstallerApprovalService();
        approval.setApproval(installer -> CompletableFuture.completedFuture(true));
        OptiFineInstaller installer = installer(root, approval);

        Class<?> actionClass = null;
        Class<?> outcomeClass = null;
        Class<?> executionClass = null;
        for (Class<?> nested : OptiFineInstaller.class.getDeclaredClasses()) {
            if ("InstallAction".equals(nested.getSimpleName())) {
                actionClass = nested;
            } else if ("InstallOutcome".equals(nested.getSimpleName())) {
                outcomeClass = nested;
            } else if ("InstallExecution".equals(nested.getSimpleName())) {
                executionClass = nested;
            }
        }
        assertNotNull(actionClass, "InstallAction");
        assertNotNull(outcomeClass, "InstallOutcome");
        assertNotNull(executionClass, "InstallExecution");
        Method executeInstallation = OptiFineInstaller.class.getDeclaredMethod(
                "executeInstallation",
                String.class,
                String.class,
                OptiFineVersion.class,
                Path.class,
                executionClass,
                DownloadCancellationToken.class,
                actionClass
        );
        executeInstallation.setAccessible(true);
        Method explicitExecution = executionClass.getDeclaredMethod(
                "explicit", DownloadTaskSnapshot.class);
        explicitExecution.setAccessible(true);
        Object execution = explicitExecution.invoke(null, DownloadTaskSnapshot.defaults());
        Constructor<?> outcomeConstructor = outcomeClass.getDeclaredConstructor(
                InstalledVersion.class, PendingOptiFineMod.class);
        outcomeConstructor.setAccessible(true);
        AtomicReference<Path> temporaryFile = new AtomicReference<>();
        Object action = Proxy.newProxyInstance(
                OptiFineInstaller.class.getClassLoader(),
                new Class<?>[]{actionClass},
                (proxy, method, arguments) -> {
                    if (!"execute".equals(method.getName())) {
                        return null;
                    }
                    VersionDirectoryStage stage = (VersionDirectoryStage) arguments[3];
                    PendingOptiFineMod pending = PendingOptiFineMod.prepare(
                            source, gameDirectory, target);
                    temporaryFile.set(findTempFile(gameDirectory));
                    closeSharedLibraryReaderChannel(gameDirectory.resolve("libraries"));
                    InstalledVersion installed = new InstalledVersion(
                            "LeakCheck", null, gameDirectory, stage.directory(),
                            stage.directory().resolve("LeakCheck.json"),
                            null, gameDirectory.resolve("libraries"), null, null);
                    return outcomeConstructor.newInstance(installed, pending);
                });

        OptiFineVersion optiFine = new OptiFineVersion(
                "1.20.1", "HD_U", "I6", "OptiFine_1.20.1_HD_U_I6.jar", null,
                URI.create("http://127.0.0.1:1/optifine-installer.jar"));
        InvocationTargetException thrown = assertThrows(InvocationTargetException.class, () ->
                executeInstallation.invoke(
                        installer,
                        "1.20.1",
                        "LeakCheck",
                        optiFine,
                        gameDirectory,
                        execution,
                        new DownloadCancellationToken(),
                        action));

        assertInstanceOf(ClosedChannelException.class, thrown.getCause());
        assertNotNull(temporaryFile.get(), "pending temporary file must be created");
        assertFalse(Files.exists(temporaryFile.get()), "pending temporary file must be cleaned");
        assertFalse(Files.exists(target));
        assertFalse(Files.exists(gameDirectory.resolve("versions/LeakCheck")));
    }

    private static OptiFineInstaller installer(Path root, InstallerApprovalService approval) {
        DownloadSourceProvider sources = DownloadSourceProvider.defaults();
        FileDownloader fileDownloader = new FileDownloader();
        MetadataService metadata = new MetadataService();
        VersionInstaller versionInstaller = new VersionInstaller(
                metadata,
                new VersionManifestService(sources),
                new DownloadPlanner(sources),
                new AssetDownloadPlanner(sources),
                fileDownloader
        );
        JavaLocator javaLocator = new JavaLocator(root.resolve("managed-java"));
        URI manifestUri = URI.create("https://example.invalid/version_manifest_v2.json");
        Path manifestCache = root.resolve("manifest-cache.json");
        ExternalLoaderInstaller externalLoaderInstaller = new ExternalLoaderInstaller(
                versionInstaller, javaLocator, fileDownloader, metadata,
                manifestUri, manifestCache, approval, sources);
        return new OptiFineInstaller(
                versionInstaller, externalLoaderInstaller, javaLocator, fileDownloader,
                manifestUri, manifestCache, new OptiFineService(), approval, sources);
    }

    private static Path findTempFile(Path gameDirectory) throws Exception {
        try (var paths = Files.list(gameDirectory)) {
            return paths.filter(path -> path.getFileName().toString()
                            .startsWith(".caml-optifine-mod-"))
                    .findFirst()
                    .orElse(null);
        }
    }

    private static void closeSharedLibraryReaderChannel(Path librariesRoot) throws Exception {
        Class<?> lockClass = Class.forName(
                "org.chs.camlauncher.backend.instance.install.SharedLibraryLock");
        Field locksField = lockClass.getDeclaredField("LOCKS");
        locksField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<Path, Object> locks = (Map<Path, Object>) locksField.get(null);
        Object lock = locks.get(librariesRoot.toAbsolutePath().normalize());
        assertNotNull(lock, "shared library lock must be acquired");
        Field channelField = lockClass.getDeclaredField("readerChannel");
        channelField.setAccessible(true);
        FileChannel channel = (FileChannel) channelField.get(lock);
        assertNotNull(channel, "reader channel must be open");
        channel.close();
    }
}
