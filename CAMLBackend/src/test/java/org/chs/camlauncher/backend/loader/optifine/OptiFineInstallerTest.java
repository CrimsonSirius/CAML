package org.chs.camlauncher.backend.loader.optifine;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.engine.FileDownloader;
import org.chs.camlauncher.backend.download.plan.AssetDownloadPlanner;
import org.chs.camlauncher.backend.download.plan.DownloadPlanner;
import org.chs.camlauncher.backend.download.source.DownloadSourceProvider;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.instance.install.VersionInstaller;
import org.chs.camlauncher.backend.loader.ExternalLoaderInstaller;
import org.chs.camlauncher.backend.loader.InstallerApprovalService;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.metadata.MetadataService;
import org.chs.camlauncher.backend.metadata.VersionManifestService;
import org.chs.camlauncher.backend.runtime.locator.JavaLocator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptiFineInstallerTest {
    @Test
    void mergesLibrariesAndForgeTweakerForLaunchWrapper() {
        JsonObject forge = JsonParser.parseString("""
                {
                  "mainClass": "net.minecraft.launchwrapper.Launch",
                  "libraries": [{"name":"net.minecraftforge:forge:1.12.2"}],
                  "arguments": {"game":["--username","Steve"]}
                }
                """).getAsJsonObject();
        JsonObject optiFine = JsonParser.parseString("""
                {
                  "libraries": [
                    {"name":"optifine:OptiFine:1.12.2_HD_U_F5",
                     "downloads":{"artifact":{"path":"optifine/OptiFine/1.12.2_HD_U_F5/OptiFine-1.12.2_HD_U_F5.jar","sha1":"abc","size":123}}},
                    {"name":"optifine:launchwrapper-of:2.1"}
                  ]
                }
                """).getAsJsonObject();

        OptiFineForgeIntegration.mergeManifest(forge, optiFine);

        JsonArray libraries = forge.getAsJsonArray("libraries");
        assertEquals(3, libraries.size());
        assertEquals("optifine:OptiFine:1.12.2_HD_U_F5",
                libraries.get(1).getAsJsonObject().get("name").getAsString());
        assertFalse(libraries.get(1).getAsJsonObject()
                .getAsJsonObject("downloads").getAsJsonObject("artifact").has("sha1"));
        JsonArray gameArguments = forge.getAsJsonObject("arguments").getAsJsonArray("game");
        assertTrue(gameArguments.toString().contains("--tweakClass"));
        assertTrue(gameArguments.toString().contains("optifine.OptiFineForgeTweaker"));
    }

    @Test
    void keepsModernForgeMainClassWithoutTweakClass() {
        JsonObject forge = JsonParser.parseString("""
                {
                  "mainClass": "cpw.mods.bootstraplauncher.BootstrapLauncher",
                  "libraries": []
                }
                """).getAsJsonObject();
        JsonObject optiFine = JsonParser.parseString("""
                {"libraries":[{"name":"optifine:OptiFine:1.20.1_HD_U_I6"}]}
                """).getAsJsonObject();

        OptiFineForgeIntegration.mergeManifest(forge, optiFine);

        assertFalse(forge.has("arguments"));
        assertEquals("cpw.mods.bootstraplauncher.BootstrapLauncher",
                forge.get("mainClass").getAsString());
        assertEquals(1, forge.getAsJsonArray("libraries").size());
    }

    @Test
    void forgePathApprovesOptiFineOnceAndKeepsForgeConfirmation(@TempDir Path root)
            throws Exception {
        Path gameDirectory = Files.createDirectories(root.resolve("game"));
        List<String> approvals = new ArrayList<>();
        InstallerApprovalService approval = new InstallerApprovalService();
        approval.setApproval(installer -> {
            approvals.add(installer.loaderName());
            return CompletableFuture.completedFuture(
                    "OptiFine".equals(installer.loaderName()));
        });
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        try {
            URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            ForgeVersion forge = new ForgeVersion("1.20.1", "47.4.26",
                    base.resolve("/forge-installer.jar"));
            OptiFineVersion optiFine = new OptiFineVersion("1.20.1", "HD_U", "I6",
                    "OptiFine_1.20.1_HD_U_I6.jar", null,
                    base.resolve("/optifine-installer.jar"));
            OptiFineInstaller installer = installer(root, approval);

            BackendException error = assertThrows(BackendException.class, () ->
                    installer.install("1.20.1", "ForgeOptiFine", forge, optiFine,
                            gameDirectory, DownloadListener.NONE,
                            new DownloadCancellationToken()));

            assertEquals("loader.installer.unverifiedRejected", error.error().code());
            assertEquals(List.of("OptiFine", "Forge"), approvals);
            assertFalse(Files.exists(gameDirectory.resolve("versions/ForgeOptiFine")));
            assertFalse(Files.exists(gameDirectory.resolve("versions/1.20.1")));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void forgeExplicitSnapshotPathApprovesOptiFineBeforeForge(@TempDir Path root)
            throws Exception {
        Path gameDirectory = Files.createDirectories(root.resolve("game"));
        List<String> approvals = new ArrayList<>();
        InstallerApprovalService approval = new InstallerApprovalService();
        approval.setApproval(installer -> {
            approvals.add(installer.loaderName());
            return CompletableFuture.completedFuture(
                    "OptiFine".equals(installer.loaderName()));
        });
        URI base = URI.create("http://127.0.0.1:1");
        ForgeVersion forge = new ForgeVersion("1.20.1", "47.4.26",
                base.resolve("/forge-installer.jar"));
        OptiFineVersion optiFine = new OptiFineVersion("1.20.1", "HD_U", "I6",
                "OptiFine_1.20.1_HD_U_I6.jar", null,
                base.resolve("/optifine-installer.jar"));
        OptiFineInstaller installer = installer(root, approval);

        BackendException error = assertThrows(BackendException.class, () ->
                installer.install(
                        "1.20.1",
                        "ForgeOptiFineExplicit",
                        forge,
                        optiFine,
                        gameDirectory,
                        DownloadTaskSnapshot.defaults(),
                        DownloadListener.NONE,
                        new DownloadCancellationToken()));

        assertEquals("loader.installer.unverifiedRejected", error.error().code());
        assertEquals(List.of("OptiFine", "Forge"), approvals);
        assertFalse(Files.exists(gameDirectory.resolve("versions/ForgeOptiFineExplicit")));
        assertFalse(Files.exists(gameDirectory.resolve("versions/1.20.1")));
    }

    @Test
    void forgePathRejectsOptiFineBeforeApprovingForge(@TempDir Path root) throws Exception {
        Path gameDirectory = Files.createDirectories(root.resolve("game"));
        List<String> approvals = new ArrayList<>();
        InstallerApprovalService approval = new InstallerApprovalService();
        approval.setApproval(installer -> {
            approvals.add(installer.loaderName());
            return CompletableFuture.completedFuture(false);
        });
        URI base = URI.create("http://127.0.0.1:1");
        ForgeVersion forge = new ForgeVersion("1.20.1", "47.4.26",
                base.resolve("/forge-installer.jar"));
        OptiFineVersion optiFine = new OptiFineVersion("1.20.1", "HD_U", "I6",
                "OptiFine_1.20.1_HD_U_I6.jar", null,
                base.resolve("/optifine-installer.jar"));
        OptiFineInstaller installer = installer(root, approval);

        BackendException error = assertThrows(BackendException.class, () ->
                installer.install("1.20.1", "ForgeOptiFine", forge, optiFine,
                        gameDirectory, DownloadListener.NONE, new DownloadCancellationToken()));

        assertEquals("loader.installer.unverifiedRejected", error.error().code());
        assertEquals(List.of("OptiFine"), approvals);
        assertFalse(Files.exists(gameDirectory.resolve("versions/ForgeOptiFine")));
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
}
