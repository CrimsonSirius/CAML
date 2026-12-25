package org.chs.camlauncher.backend.smoke;

import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.backend.metadata.model.JavaVersion;
import org.chs.camlauncher.backend.metadata.model.VersionInfo;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RealClientSmokePlanTest {
    @Test
    void allExpandsToVanillaAndEverySupportedLoader() {
        List<String> all = RealClientSmokeMain.parseLoaders("all");
        assertEquals(List.of("vanilla", "fabric", "quilt", "forge", "neoforge", "optifine"), all);
        assertFalse(all.contains("forge-optifine"));
        assertEquals(List.of("vanilla", "fabric"),
                RealClientSmokeMain.parseLoaders("VANILLA, fabric, fabric"));
        assertEquals(List.of("forge-optifine"),
                RealClientSmokeMain.parseLoaders("forge-optifine"));
    }

    @Test
    void rejectsInvalidLoaderLists() {
        assertThrows(IllegalArgumentException.class,
                () -> RealClientSmokeMain.parseLoaders("all,fabric"));
        assertThrows(IllegalArgumentException.class,
                () -> RealClientSmokeMain.parseLoaders(" "));
        assertThrows(IllegalArgumentException.class,
                () -> RealClientSmokeMain.parseLoaders("unknown"));
    }

    @Test
    void loaderAvailabilityCoversSnapshotsAndOldVersions() {
        assertTrue(RealClientSmokeMain.supportsLoader("vanilla", "b1.7.3"));
        assertTrue(RealClientSmokeMain.supportsLoader("vanilla", "18w43b"));
        assertFalse(RealClientSmokeMain.supportsLoader("fabric", "1.13.2"));
        assertTrue(RealClientSmokeMain.supportsLoader("fabric", "18w43b"));
        assertFalse(RealClientSmokeMain.supportsLoader("quilt", "1.14.3"));
        assertTrue(RealClientSmokeMain.supportsLoader("quilt", "19w36a"));
        assertFalse(RealClientSmokeMain.supportsLoader("neoforge", "1.20"));
        assertTrue(RealClientSmokeMain.supportsLoader("neoforge", "1.20.1"));
        assertTrue(RealClientSmokeMain.supportsLoader("neoforge", "26.1-snapshot-1"));
        assertFalse(RealClientSmokeMain.supportsLoader("forge", "1.0"));
        assertFalse(RealClientSmokeMain.supportsLoader("forge", "1.1"));
        assertFalse(RealClientSmokeMain.supportsLoader("forge", "1.5.1"));
        assertTrue(RealClientSmokeMain.supportsLoader("forge", "1.5.2"));
        assertTrue(RealClientSmokeMain.supportsLoader("forge-optifine", "1.20.1"));
        assertFalse(RealClientSmokeMain.supportsLoader("forge-optifine", "18w43b"));
        assertTrue(RealClientSmokeMain.supportsLoader("optifine", "1.7.2"));
        assertFalse(RealClientSmokeMain.supportsLoader("optifine", "18w43b"));
        for (String version : List.of("1.RV-Pre1", "3D Shareware v1.34")) {
            assertTrue(RealClientSmokeMain.supportsLoader("vanilla", version));
            for (String loader : List.of(
                    "fabric", "quilt", "forge", "neoforge", "optifine", "forge-optifine")) {
                assertFalse(RealClientSmokeMain.supportsLoader(loader, version),
                        loader + " " + version);
            }
        }
    }

    @Test
    void instanceAndLogPartsStayFilesystemSafe() {
        assertEquals("1_14_Pre-Release_1",
                RealClientSmokeMain.safeVersionPart("1.14 Pre-Release 1"));
        assertEquals("26_4-snapshot-10",
                RealClientSmokeMain.safeVersionPart("26.4-snapshot-10"));
        assertEquals("b1_7_3", RealClientSmokeMain.safeVersionPart("b1.7.3"));
    }

    @Test
    void gameJavaFollowsManifestAndDefaultsToEight() {
        assertEquals(8, RealClientSmokeMain.gameJavaMajor(installedWithJava(8)));
        assertEquals(16, RealClientSmokeMain.gameJavaMajor(installedWithJava(16)));
        assertEquals(17, RealClientSmokeMain.gameJavaMajor(installedWithJava(17)));
        assertEquals(21, RealClientSmokeMain.gameJavaMajor(installedWithJava(21)));
        assertEquals(25, RealClientSmokeMain.gameJavaMajor(installedWithJava(25)));
        assertEquals(8, RealClientSmokeMain.gameJavaMajor(installedWithJava(null)));
    }

    @Test
    void recognizesLegacyAndModernForgeLoaderOutput() {
        assertTrue(RealClientSmokeMain.loaderStarted("forge",
                "[main/INFO]: Forge Mod Loader version 7.10.99.99 for Minecraft 1.7.10 loading"));
        assertTrue(RealClientSmokeMain.loaderStarted("forge",
                "ModLauncher running: args [--username, CAMLSmoke]"));
        assertFalse(RealClientSmokeMain.loaderStarted("forge", "Sound engine started"));
        assertTrue(RealClientSmokeMain.loaderStarted("neoforge",
                "ModLauncher running: args [--username, CAMLSmoke]"));
        assertFalse(RealClientSmokeMain.loaderStarted("neoforge",
                "Forge Mod Loader version 7.10.99.99 for Minecraft 1.7.10 loading"));
        assertTrue(RealClientSmokeMain.loaderStarted("neoforge",
                "ModLauncher running: args [--username, CAMLSmoke]\n"
                        + "NeoForge mod loading, version 21.1.72, for MC 1.20.1"));
        assertFalse(RealClientSmokeMain.loaderStarted("neoforge",
                "ModLauncher running: args [--username, CAMLSmoke]\n"
                        + "Forge mod loading, version 47.2.18, for MC 1.20.1"));
        assertFalse(RealClientSmokeMain.loaderStarted("forge",
                "NeoForge mod loading, version 21.1.72, for MC 1.20.1"));
        assertFalse(RealClientSmokeMain.loaderStarted("forge-optifine",
                "Forge Mod Loader version 7.10.99.99 for Minecraft 1.7.10 loading"));
    }

    @Test
    void rejectsIncompleteOrErroneousOptiFineAndForgeEvidence() {
        String legacyForge =
                "[main/INFO]: Forge Mod Loader version 7.10.99.99 for Minecraft 1.7.10 loading";
        String optiFineLoaded = "[main/INFO]: [OptiFine] OptiFine ClassTransformer";

        assertFalse(RealClientSmokeMain.loaderStarted("optifine",
                "ModLauncher running: args [--username, CAMLSmoke]"));
        assertFalse(RealClientSmokeMain.loaderStarted("optifine", "OptiFine"));
        assertFalse(RealClientSmokeMain.loaderStarted("optifine",
                "java.io.FileNotFoundException: OptiFine_1.20.1_HD_U_I6.jar"));
        assertFalse(RealClientSmokeMain.loaderStarted("optifine",
                "[main/ERROR]: [OptiFine] OptiFine ClassTransformer failed"));
        assertFalse(RealClientSmokeMain.loaderStarted("forge-optifine", optiFineLoaded));
        assertFalse(RealClientSmokeMain.loaderStarted("forge-optifine",
                legacyForge + "\n[main/ERROR]: [OptiFine] OptiFine ClassTransformer failed"));

        assertTrue(RealClientSmokeMain.loaderStarted("optifine", optiFineLoaded));
        assertTrue(RealClientSmokeMain.loaderStarted("forge-optifine",
                legacyForge + "\n" + optiFineLoaded));
    }

    @Test
    void readinessRequiresLoaderGraphicsAndAliveProcess() {
        RealClientSmokeMain.SmokeReadiness settingUserOnly =
                new RealClientSmokeMain.SmokeReadiness();
        settingUserOnly.acceptOutput("[Render thread/INFO]: Setting user: CAMLSmoke");
        assertFalse(settingUserOnly.graphicsReady());
        assertFalse(settingUserOnly.ready("vanilla"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("vanilla", true, settingUserOnly));

        RealClientSmokeMain.SmokeReadiness readiness = new RealClientSmokeMain.SmokeReadiness();
        readiness.acceptOutput("ModLauncher running: args [--username, CAMLSmoke]\n"
                + "Forge mod loading, version 47.2.18, for MC 1.20.1\n"
                + "Setting user: CAMLSmoke\n"
                + "Sound engine started");
        assertFalse(readiness.graphicsReady());
        assertFalse(readiness.ready("forge"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("forge", true, readiness));

        readiness.acceptOutput("[Render thread/INFO]: Backend library: LWJGL version 3.3.3");
        assertTrue(readiness.graphicsReady());
        assertTrue(readiness.ready("forge"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("forge", true, readiness));
        assertEquals(RealClientSmokeMain.SmokeDecision.EXITED,
                RealClientSmokeMain.adjudicate("forge", false, readiness));
    }

    @Test
    void legacyGraphicsAndTweakerRequestDoNotReplaceRuntimeEvidence() {
        assertTrue(RealClientSmokeMain.commandRequestsOptiFineTweaker(
                List.of("java", "--tweakClass", "optifine.OptiFineForgeTweaker")));
        RealClientSmokeMain.SmokeReadiness readiness =
                new RealClientSmokeMain.SmokeReadiness(true);
        readiness.acceptOutput(
                "Forge Mod Loader version 7.10.99.99 for Minecraft 1.7.10 loading\n"
                        + "LWJGL Version: 2.9.4");
        assertTrue(readiness.graphicsReady());
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("forge-optifine", true, readiness));

        readiness.acceptOutput("[main/INFO]: [OptiFine] OptiFine ClassTransformer");
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("forge-optifine", true, readiness));
    }

    @Test
    void standaloneOptiFineRequiresRuntimeEvidenceNotModLauncher() {
        RealClientSmokeMain.SmokeReadiness readiness = new RealClientSmokeMain.SmokeReadiness();
        readiness.acceptOutput("ModLauncher running: args [--username, CAMLSmoke]\n"
                + "Backend library: LWJGL version 3.3.3");
        assertFalse(readiness.loaderStarted("optifine"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("optifine", true, readiness));

        readiness.acceptOutput(
                "[main/INFO]: [optifine.OptiFineTweaker:42]: [OptiFine] "
                        + "OptiFineTweaker: injectIntoClassLoader");
        assertTrue(readiness.ready("optifine"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("optifine", true, readiness));
    }

    @Test
    void selectsForgeByNormalVersionAndLegacyBuildNumber() {
        OptiFineVersion legacy = optiFine("1.7.10", "HD_U", "E7", "Forge #1614");
        ForgeVersion legacyForge = forge("1.7.10", "10.13.4.1614-1.7.10");
        ForgeVersion wrongBuild = forge("1.7.10", "10.13.4.16140-1.7.10");
        assertTrue(RealClientSmokeMain.matchesForgeBuild(legacyForge, "1614"));
        assertFalse(RealClientSmokeMain.matchesForgeBuild(legacyForge, "614"));
        assertFalse(RealClientSmokeMain.matchesForgeBuild(wrongBuild, "1614"));
        assertEquals(Optional.of(legacyForge),
                RealClientSmokeMain.chooseOptiFineForge(
                        List.of(wrongBuild, legacyForge), legacy, null));

        OptiFineVersion modern = optiFine("1.20.1", "HD_U", "I6", "Forge 47.2.18");
        ForgeVersion compatible = forge("1.20.1", "47.2.18");
        ForgeVersion suffix = forge("1.20.1", "47.2.18-1.20.1");
        assertEquals(Optional.of(compatible),
                RealClientSmokeMain.chooseOptiFineForge(List.of(compatible), modern, null));
        assertEquals(Optional.of(suffix),
                RealClientSmokeMain.chooseOptiFineForge(List.of(suffix), modern, null));
    }

    @Test
    void rejectsIncompatibleOrMissingExplicitForgeSelection() {
        OptiFineVersion optiFine = optiFine("1.20.1", "HD_U", "I6", "Forge 47.4.27");
        ForgeVersion incompatible = forge("1.20.1", "47.4.27");
        ForgeVersion compatible = forge("1.20.1", "47.4.26");

        IllegalStateException automaticConflict = assertThrows(IllegalStateException.class,
                () -> RealClientSmokeMain.chooseOptiFineForge(
                        List.of(incompatible), optiFine, null));
        assertTrue(automaticConflict.getMessage().contains("不兼容"));

        IllegalStateException explicitConflict = assertThrows(IllegalStateException.class,
                () -> RealClientSmokeMain.chooseOptiFineForge(
                        List.of(incompatible), optiFine, "47.4.27"));
        assertTrue(explicitConflict.getMessage().contains("不兼容"));

        IllegalStateException explicitMissing = assertThrows(IllegalStateException.class,
                () -> RealClientSmokeMain.chooseOptiFineForge(
                        List.of(compatible), optiFine, "47.4.27"));
        assertTrue(explicitMissing.getMessage().contains("找不到 OptiFine 兼容 Forge 版本 47.4.27"));
    }

    @Test
    void selectedForgeOptiFineCombinationIsCarriedIntoLoaderSpec() {
        OptiFineVersion optiFine = optiFine("1.20.1", "HD_U", "I6", "Forge 47.2.18");
        ForgeVersion forge = forge("1.20.1", "47.2.18");
        ForgeVersion selected = RealClientSmokeMain.chooseOptiFineForge(
                List.of(forge), optiFine, null).orElseThrow();

        LoaderSpec.Forge loaderSpec =
                RealClientSmokeMain.forgeLoaderSpec(selected, Optional.of(optiFine));
        assertSame(selected, loaderSpec.version());
        assertSame(optiFine, loaderSpec.optiFine().orElseThrow());
    }

    private static ForgeVersion forge(String gameVersion, String version) {
        return new ForgeVersion(gameVersion, version, URI.create("https://example.invalid/forge.jar"));
    }

    private static OptiFineVersion optiFine(
            String gameVersion, String type, String patch, String forgeVersion) {
        return new OptiFineVersion(
                gameVersion,
                type,
                patch,
                "OptiFine_" + gameVersion + "_" + type + "_" + patch + ".jar",
                forgeVersion,
                URI.create("https://example.invalid/optifine.jar")
        );
    }

    private static InstalledVersion installedWithJava(Integer major) {
        JavaVersion javaVersion = major == null ? null : new JavaVersion("test", major);
        VersionInfo manifest = new VersionInfo(
                "test", "release", null, null, null, null, null, null, null,
                javaVersion, null, null, null, null, null, null, null);
        Path game = Path.of("game");
        return new InstalledVersion("test", manifest, game, game.resolve("versions/test"),
                game.resolve("versions/test/test.json"), null, game.resolve("libraries"),
                game.resolve("assets"), null);
    }
}
