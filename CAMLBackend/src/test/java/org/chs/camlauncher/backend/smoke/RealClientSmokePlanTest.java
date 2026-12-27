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
    private static final String MOD_LAUNCHER =
            "ModLauncher running: args [--username, CAMLSmoke]";
    private static final String FORGE_MODERN =
            "Forge mod loading, version 47.2.18, for MC 1.20.1";
    private static final String NEOFORGE_MODERN =
            "NeoForge mod loading, version 21.1.72, for MC 1.20.1";
    private static final String LEGACY_FORGE =
            "[main/INFO]: Forge Mod Loader version 7.10.99.99 for Minecraft 1.7.10 loading";
    private static final String OPTIFINE = "[main/INFO]: [OptiFine] OptiFine ClassTransformer";
    private static final String GRAPHICS_START =
            "[Render thread/INFO]: Backend library: LWJGL version 3.3.3";
    private static final String ATLAS_READY =
            "[Render thread/INFO]: Created: 1024x512x4 minecraft:textures/atlas/blocks.png-atlas";
    private static final String OPENAL_READY = "[Render thread/INFO]: OpenAL initialized";
    private static final String SOUND_READY = "[Render thread/INFO]: Sound engine started";
    private static final String LWJGL_GRAPHICS_START =
            "[LWJGL] Pixel format info: r = 8, g = 8, b = 8, a = 0, "
                    + "depth = 24, stencil = 0, sample buffers = 0, samples = 0";
    private static final String NARRATOR = "[Render thread/INFO]: Narrator library for [en_us]";
    private static final String FABRIC_IDENTITY =
            "Loading Minecraft 1.20.1 with Fabric Loader 0.16.0";
    private static final String QUILT_IDENTITY =
            "Loading Minecraft 1.20.1 with Quilt Loader 0.25.0";
    private static final String WINDOW_FAILURE =
            "[Render thread/FATAL]: Failed to create window";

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
        assertTrue(RealClientSmokeMain.loaderStarted("forge", LEGACY_FORGE));
        assertFalse(RealClientSmokeMain.loaderStarted("forge", MOD_LAUNCHER));
        assertFalse(RealClientSmokeMain.loaderStarted("neoforge", MOD_LAUNCHER));
        assertTrue(RealClientSmokeMain.loaderStarted("forge", MOD_LAUNCHER + "\n" + FORGE_MODERN));
        assertFalse(RealClientSmokeMain.loaderStarted("neoforge",
                MOD_LAUNCHER + "\n" + FORGE_MODERN));
        assertFalse(RealClientSmokeMain.loaderStarted("forge", "Sound engine started"));
        assertFalse(RealClientSmokeMain.loaderStarted("neoforge", LEGACY_FORGE));
        assertTrue(RealClientSmokeMain.loaderStarted("neoforge",
                MOD_LAUNCHER + "\n" + NEOFORGE_MODERN));
        assertFalse(RealClientSmokeMain.loaderStarted("neoforge",
                MOD_LAUNCHER + "\n" + FORGE_MODERN));
        assertFalse(RealClientSmokeMain.loaderStarted("forge", NEOFORGE_MODERN));
        assertFalse(RealClientSmokeMain.loaderStarted("forge-optifine", LEGACY_FORGE));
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
        assertFalse(settingUserOnly.graphicsStarted());
        assertFalse(settingUserOnly.clientReady());
        assertFalse(settingUserOnly.ready("vanilla"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("vanilla", true, settingUserOnly));

        RealClientSmokeMain.SmokeReadiness readiness = new RealClientSmokeMain.SmokeReadiness();
        readiness.acceptOutput(MOD_LAUNCHER + "\n"
                + FORGE_MODERN + "\n"
                + "Setting user: CAMLSmoke");
        assertFalse(readiness.graphicsStarted());
        assertFalse(readiness.clientReady());
        assertTrue(readiness.loaderStarted("forge"));
        assertFalse(readiness.ready("forge"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("forge", true, readiness));

        readiness.acceptOutput(GRAPHICS_START);
        assertTrue(readiness.graphicsStarted());
        assertFalse(readiness.clientReady());
        assertFalse(readiness.ready("forge"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("forge", true, readiness));

        readiness.acceptOutput(ATLAS_READY);
        assertTrue(readiness.clientReady());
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
        assertFalse(readiness.loaderStarted("optifine"));
        assertFalse(readiness.ready("optifine"));
        RealClientSmokeMain.SmokeReadiness commandOnly =
                new RealClientSmokeMain.SmokeReadiness(true);
        commandOnly.acceptOutput(MOD_LAUNCHER + "\n" + GRAPHICS_START + "\n" + ATLAS_READY);
        assertFalse(commandOnly.loaderStarted("optifine"));
        assertFalse(commandOnly.ready("optifine"));
        assertFalse(commandOnly.ready("forge-optifine"));
        readiness.acceptOutput(
                LEGACY_FORGE + "\n"
                        + "LWJGL Version: 2.9.4");
        assertTrue(readiness.graphicsStarted());
        assertFalse(readiness.clientReady());
        assertFalse(readiness.loaderStarted("forge-optifine"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("forge-optifine", true, readiness));

        readiness.acceptOutput(OPTIFINE);
        assertTrue(readiness.loaderStarted("forge-optifine"));
        assertFalse(readiness.ready("forge-optifine"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("forge-optifine", true, readiness));

        readiness.acceptOutput(OPENAL_READY);
        assertTrue(readiness.clientReady());
        assertTrue(readiness.ready("forge-optifine"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("forge-optifine", true, readiness));
    }

    @Test
    void standaloneOptiFineRequiresRuntimeEvidenceNotModLauncher() {
        RealClientSmokeMain.SmokeReadiness readiness = new RealClientSmokeMain.SmokeReadiness();
        readiness.acceptOutput(MOD_LAUNCHER + "\n" + GRAPHICS_START);
        assertFalse(readiness.loaderStarted("optifine"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("optifine", true, readiness));

        readiness.acceptOutput(
                "[main/INFO]: [optifine.OptiFineTweaker:42]: [OptiFine] "
                        + "OptiFineTweaker: injectIntoClassLoader");
        assertTrue(readiness.loaderStarted("optifine"));
        assertFalse(readiness.ready("optifine"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("optifine", true, readiness));

        readiness.acceptOutput(SOUND_READY);
        assertTrue(readiness.ready("optifine"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("optifine", true, readiness));
    }

    @Test
    void modLauncherAndLaunchTargetDoNotConfirmLoaderIdentity() {
        RealClientSmokeMain.SmokeReadiness generic = new RealClientSmokeMain.SmokeReadiness();
        generic.acceptOutput(MOD_LAUNCHER + "\n" + ATLAS_READY);
        assertFalse(generic.loaderStarted("forge"));
        assertFalse(generic.loaderStarted("neoforge"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("forge", true, generic));

        RealClientSmokeMain.SmokeReadiness forgeTarget =
                new RealClientSmokeMain.SmokeReadiness();
        forgeTarget.acceptOutput("ModLauncher running: args [--username, CAMLSmoke, "
                + "--launchTarget, forgeclient]\n" + ATLAS_READY);
        assertFalse(forgeTarget.loaderStarted("forge"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("forge", true, forgeTarget));

        RealClientSmokeMain.SmokeReadiness neoForgeTarget =
                new RealClientSmokeMain.SmokeReadiness();
        neoForgeTarget.acceptOutput("ModLauncher running: args [--username, CAMLSmoke, "
                + "--launchTarget, neoforgeclient]\n" + SOUND_READY);
        assertFalse(neoForgeTarget.loaderStarted("neoforge"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("neoforge", true, neoForgeTarget));

        assertFalse(RealClientSmokeMain.loaderStarted("forge",
                "ModLauncher running: args [--username, CAMLSmoke, "
                        + "--launchTarget, neoforgeclient]\n" + FORGE_MODERN));
    }

    @Test
    void loaderSpecificRuntimeEvidenceIsDistinct() {
        String modernForge = MOD_LAUNCHER + "\n" + FORGE_MODERN;
        assertTrue(RealClientSmokeMain.loaderStarted("forge", modernForge));
        assertFalse(RealClientSmokeMain.loaderStarted("neoforge", modernForge));

        String neoForge = MOD_LAUNCHER + "\n" + NEOFORGE_MODERN;
        assertTrue(RealClientSmokeMain.loaderStarted("neoforge", neoForge));
        assertFalse(RealClientSmokeMain.loaderStarted("forge", neoForge));
        assertFalse(RealClientSmokeMain.loaderStarted("forge-optifine",
                neoForge + "\n" + OPTIFINE + "\n" + SOUND_READY));

        String combined = modernForge + "\n" + OPTIFINE + "\n" + GRAPHICS_START + "\n" + SOUND_READY;
        assertTrue(RealClientSmokeMain.loaderStarted("forge-optifine", combined));
        RealClientSmokeMain.SmokeReadiness combinedReadiness =
                new RealClientSmokeMain.SmokeReadiness();
        combinedReadiness.acceptOutput(combined);
        assertTrue(combinedReadiness.ready("forge-optifine"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("forge-optifine", true, combinedReadiness));
    }

    @Test
    void clientReadyRequiresResourceCompletionSignal() {
        RealClientSmokeMain.SmokeReadiness startOnly = new RealClientSmokeMain.SmokeReadiness();
        startOnly.acceptOutput(GRAPHICS_START);
        assertTrue(startOnly.graphicsStarted());
        assertFalse(startOnly.clientReady());
        assertFalse(startOnly.ready("vanilla"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("vanilla", true, startOnly));

        RealClientSmokeMain.SmokeReadiness lwjglOnly = new RealClientSmokeMain.SmokeReadiness();
        lwjglOnly.acceptOutput("LWJGL Version: 2.9.4");
        assertTrue(lwjglOnly.graphicsStarted());
        assertFalse(lwjglOnly.clientReady());
        assertFalse(lwjglOnly.ready("vanilla"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("vanilla", true, lwjglOnly));

        RealClientSmokeMain.SmokeReadiness legacy = new RealClientSmokeMain.SmokeReadiness();
        legacy.acceptOutput(LEGACY_FORGE + "\nLWJGL Version: 2.9.4\n" + OPENAL_READY);
        assertTrue(legacy.ready("forge"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("forge", true, legacy));

        RealClientSmokeMain.SmokeReadiness modern = new RealClientSmokeMain.SmokeReadiness();
        modern.acceptOutput(MOD_LAUNCHER + "\n" + FORGE_MODERN + "\n"
                + GRAPHICS_START + "\n" + ATLAS_READY);
        assertTrue(modern.ready("forge"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("forge", true, modern));

        RealClientSmokeMain.SmokeReadiness vanilla = new RealClientSmokeMain.SmokeReadiness();
        vanilla.acceptOutput("Setting user: CAMLSmoke\n" + GRAPHICS_START + "\n" + ATLAS_READY);
        assertTrue(vanilla.ready("vanilla"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("vanilla", true, vanilla));

        RealClientSmokeMain.SmokeReadiness fabric = new RealClientSmokeMain.SmokeReadiness();
        fabric.acceptOutput(FABRIC_IDENTITY + "\n" + GRAPHICS_START + "\n" + SOUND_READY);
        assertTrue(fabric.ready("fabric"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("fabric", true, fabric));

        RealClientSmokeMain.SmokeReadiness quilt = new RealClientSmokeMain.SmokeReadiness();
        quilt.acceptOutput(QUILT_IDENTITY + "\n" + ATLAS_READY);
        assertTrue(quilt.ready("quilt"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("quilt", true, quilt));
    }

    @Test
    void incompleteAudioAndNarratorEvidenceRemainWaiting() {
        RealClientSmokeMain.SmokeReadiness narratorOnly =
                new RealClientSmokeMain.SmokeReadiness();
        narratorOnly.acceptOutput(NARRATOR);
        assertFalse(narratorOnly.graphicsStarted());
        assertFalse(narratorOnly.clientReady());
        assertFalse(narratorOnly.ready("vanilla"));
        assertEquals(List.of("graphics-start", "client-ready"),
                narratorOnly.missingEvidence("vanilla"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("vanilla", true, narratorOnly));
        String narratorTimeout = RealClientSmokeMain.timeoutMessage("vanilla", narratorOnly);
        assertTrue(narratorTimeout.contains("graphicsStarted=false"));
        assertTrue(narratorTimeout.contains("clientReady=false"));
        assertTrue(narratorTimeout.contains("graphics-start"));
        assertTrue(narratorTimeout.contains("client-ready"));

        RealClientSmokeMain.SmokeReadiness openAlOnly =
                new RealClientSmokeMain.SmokeReadiness();
        openAlOnly.acceptOutput(OPENAL_READY);
        assertFalse(openAlOnly.graphicsStarted());
        assertTrue(openAlOnly.clientReady());
        assertFalse(openAlOnly.ready("vanilla"));
        assertEquals(List.of("graphics-start"), openAlOnly.missingEvidence("vanilla"));
        String openAlTimeout = RealClientSmokeMain.timeoutMessage("vanilla", openAlOnly);
        assertTrue(openAlTimeout.contains("graphicsStarted=false"));
        assertTrue(openAlTimeout.contains("clientReady=true"));
        assertTrue(openAlTimeout.contains("缺少证据: graphics-start"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("vanilla", true, openAlOnly));

        RealClientSmokeMain.SmokeReadiness soundOnly =
                new RealClientSmokeMain.SmokeReadiness();
        soundOnly.acceptOutput(SOUND_READY);
        assertFalse(soundOnly.graphicsStarted());
        assertTrue(soundOnly.clientReady());
        assertFalse(soundOnly.ready("vanilla"));
        assertEquals(List.of("graphics-start"), soundOnly.missingEvidence("vanilla"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("vanilla", true, soundOnly));

        RealClientSmokeMain.SmokeReadiness forgeNarrator =
                new RealClientSmokeMain.SmokeReadiness();
        forgeNarrator.acceptOutput(MOD_LAUNCHER + "\n" + FORGE_MODERN + "\n" + NARRATOR);
        assertTrue(forgeNarrator.loaderStarted("forge"));
        assertFalse(forgeNarrator.graphicsStarted());
        assertFalse(forgeNarrator.clientReady());
        assertFalse(forgeNarrator.ready("forge"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("forge", true, forgeNarrator));

        RealClientSmokeMain.SmokeReadiness fabricWithoutGraphics =
                new RealClientSmokeMain.SmokeReadiness();
        fabricWithoutGraphics.acceptOutput(FABRIC_IDENTITY + "\n" + SOUND_READY);
        assertTrue(fabricWithoutGraphics.loaderStarted("fabric"));
        assertFalse(fabricWithoutGraphics.graphicsStarted());
        assertTrue(fabricWithoutGraphics.clientReady());
        assertFalse(fabricWithoutGraphics.ready("fabric"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("fabric", true, fabricWithoutGraphics));

        RealClientSmokeMain.SmokeReadiness graphicsWithNarrator =
                new RealClientSmokeMain.SmokeReadiness();
        graphicsWithNarrator.acceptOutput(GRAPHICS_START + "\n" + NARRATOR);
        assertTrue(graphicsWithNarrator.graphicsStarted());
        assertFalse(graphicsWithNarrator.clientReady());
        assertFalse(graphicsWithNarrator.ready("vanilla"));
        assertEquals(List.of("client-ready"),
                graphicsWithNarrator.missingEvidence("vanilla"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("vanilla", true, graphicsWithNarrator));
    }

    @Test
    void splitEvidenceMatrixAcceptsOnlyCompleteReadiness() {
        RealClientSmokeMain.SmokeReadiness vanilla = new RealClientSmokeMain.SmokeReadiness();
        vanilla.acceptOutput(GRAPHICS_START + "\n" + SOUND_READY);
        assertTrue(vanilla.graphicsStarted());
        assertTrue(vanilla.clientReady());
        assertTrue(vanilla.ready("vanilla"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("vanilla", true, vanilla));

        RealClientSmokeMain.SmokeReadiness legacyForge = new RealClientSmokeMain.SmokeReadiness();
        legacyForge.acceptOutput(LEGACY_FORGE + "\nLWJGL Version: 2.9.4\n" + OPENAL_READY);
        assertTrue(legacyForge.graphicsStarted());
        assertTrue(legacyForge.clientReady());
        assertTrue(legacyForge.ready("forge"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("forge", true, legacyForge));

        RealClientSmokeMain.SmokeReadiness fabric = new RealClientSmokeMain.SmokeReadiness();
        fabric.acceptOutput(FABRIC_IDENTITY + "\n" + GRAPHICS_START + "\n" + SOUND_READY);
        assertTrue(fabric.graphicsStarted());
        assertTrue(fabric.clientReady());
        assertTrue(fabric.ready("fabric"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("fabric", true, fabric));

        RealClientSmokeMain.SmokeReadiness quilt = new RealClientSmokeMain.SmokeReadiness();
        quilt.acceptOutput(QUILT_IDENTITY + "\n" + ATLAS_READY);
        assertTrue(quilt.graphicsStarted());
        assertTrue(quilt.clientReady());
        assertTrue(quilt.ready("quilt"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("quilt", true, quilt));

        RealClientSmokeMain.SmokeReadiness forgeOptiFine =
                new RealClientSmokeMain.SmokeReadiness();
        forgeOptiFine.acceptOutput(MOD_LAUNCHER + "\n" + FORGE_MODERN + "\n" + OPTIFINE
                + "\n" + GRAPHICS_START + "\n" + SOUND_READY);
        assertTrue(forgeOptiFine.loaderStarted("forge-optifine"));
        assertTrue(forgeOptiFine.graphicsStarted());
        assertTrue(forgeOptiFine.clientReady());
        assertTrue(forgeOptiFine.ready("forge-optifine"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("forge-optifine", true, forgeOptiFine));

        RealClientSmokeMain.SmokeReadiness soundBeforeGraphics =
                new RealClientSmokeMain.SmokeReadiness();
        soundBeforeGraphics.acceptOutput(SOUND_READY + "\n" + GRAPHICS_START);
        assertTrue(soundBeforeGraphics.ready("vanilla"));
    }

    @Test
    void lwjglPixelFormatProvidesGraphicsEvidenceForLegacyClient() {
        RealClientSmokeMain.SmokeReadiness readiness = new RealClientSmokeMain.SmokeReadiness();
        readiness.acceptOutput(LWJGL_GRAPHICS_START);
        assertTrue(readiness.graphicsStarted());
        assertFalse(readiness.clientReady());
        assertEquals(List.of("client-ready"), readiness.missingEvidence("vanilla"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("vanilla", true, readiness));

        readiness.acceptOutput(OPENAL_READY);
        assertTrue(readiness.clientReady());
        assertTrue(readiness.ready("vanilla"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("vanilla", true, readiness));
    }

    @Test
    void fatalStartupFailuresOutrankReadyAndRemainSticky() {
        RealClientSmokeMain.SmokeReadiness windowFailure = new RealClientSmokeMain.SmokeReadiness();
        windowFailure.acceptOutput(GRAPHICS_START + "\n" + WINDOW_FAILURE);
        assertTrue(windowFailure.hasFatalFailure());
        assertEquals(RealClientSmokeMain.SmokeDecision.FAILED,
                RealClientSmokeMain.adjudicate("vanilla", true, windowFailure));

        RealClientSmokeMain.SmokeReadiness afterSuccess = new RealClientSmokeMain.SmokeReadiness();
        afterSuccess.acceptOutput(MOD_LAUNCHER + "\n" + FORGE_MODERN + "\n"
                + GRAPHICS_START + "\n" + SOUND_READY);
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("forge", true, afterSuccess));
        afterSuccess.acceptOutput(WINDOW_FAILURE);
        assertFalse(afterSuccess.ready("forge"));
        assertEquals(RealClientSmokeMain.SmokeDecision.FAILED,
                RealClientSmokeMain.adjudicate("forge", true, afterSuccess));

        RealClientSmokeMain.SmokeReadiness fatalThenSuccess =
                new RealClientSmokeMain.SmokeReadiness();
        fatalThenSuccess.acceptOutput(WINDOW_FAILURE + "\n" + MOD_LAUNCHER + "\n"
                + FORGE_MODERN + "\n" + ATLAS_READY);
        assertEquals(RealClientSmokeMain.SmokeDecision.FAILED,
                RealClientSmokeMain.adjudicate("forge", true, fatalThenSuccess));

        RealClientSmokeMain.SmokeReadiness readyThenExit = new RealClientSmokeMain.SmokeReadiness();
        readyThenExit.acceptOutput(MOD_LAUNCHER + "\n" + FORGE_MODERN + "\n" + ATLAS_READY);
        assertEquals(RealClientSmokeMain.SmokeDecision.EXITED,
                RealClientSmokeMain.adjudicate("forge", false, readyThenExit));

        RealClientSmokeMain.SmokeReadiness stderrFatal = new RealClientSmokeMain.SmokeReadiness();
        stderrFatal.acceptLine("Error occurred during initialization of VM", true);
        assertTrue(stderrFatal.hasFatalFailure());
        assertTrue(stderrFatal.failureEvidence().contains("Error occurred during initialization"));
        assertEquals(RealClientSmokeMain.SmokeDecision.FAILED,
                RealClientSmokeMain.adjudicate("vanilla", true, stderrFatal));
    }

    @Test
    void forgeSplashProgressDebugCrashReportIsNotFatal() {
        String splashHeader = "[12:36:03] [Client thread/INFO]: "
                + "[net.minecraftforge.fml.client.SplashProgress:start:246]: "
                + "---- Minecraft Crash Report ----";
        String splashBody = "// Loading screen debug info\n"
                + "Time: 12/26/26 12:36 PM\n"
                + "Description: \n"
                + "A detailed walkthrough of the error, its code path and all known details "
                + "is as follows:\n"
                + "-- System Details --\n"
                + "Minecraft Version: 1.8.9\n"
                + "GL error: 0";
        RealClientSmokeMain.SmokeReadiness waiting = new RealClientSmokeMain.SmokeReadiness();
        waiting.acceptOutput(splashHeader);
        assertFalse(waiting.hasFatalFailure());
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("forge", true, waiting));

        RealClientSmokeMain.SmokeReadiness readiness = new RealClientSmokeMain.SmokeReadiness();
        readiness.acceptOutput(splashHeader + "\n" + splashBody + "\n"
                + "[main/INFO] [FML]: Forge Mod Loader version 11.15.1.2318 "
                + "for Minecraft 1.8.9 loading\n"
                + "LWJGL Version: 2.9.4\n" + OPENAL_READY);
        assertFalse(readiness.hasFatalFailure());
        assertTrue(readiness.ready("forge"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("forge", true, readiness));
    }

    @Test
    void splashProgressDebugHeaderAllowsDifferentTimestampAndLineNumber() {
        for (String header : List.of(
                splashProgressDebugHeader("18:20:47", "246"),
                splashProgressDebugHeader("07:08:09", "12345"))) {
            RealClientSmokeMain.SmokeReadiness waiting = new RealClientSmokeMain.SmokeReadiness();
            waiting.acceptOutput(header);
            assertFalse(waiting.hasFatalFailure(), header);
            assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                    RealClientSmokeMain.adjudicate("forge", true, waiting), header);

            RealClientSmokeMain.SmokeReadiness ready = readyForge();
            ready.acceptOutput(header);
            assertFalse(ready.hasFatalFailure(), header);
            assertTrue(ready.ready("forge"), header);
            assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                    RealClientSmokeMain.adjudicate("forge", true, ready), header);
        }
    }

    @Test
    void normalSplashProgressDebugHeaderProvidesNoReadinessEvidence() {
        RealClientSmokeMain.SmokeReadiness readiness = new RealClientSmokeMain.SmokeReadiness();
        readiness.acceptOutput(splashProgressDebugHeader("12:36:03", "246"));

        assertFalse(readiness.hasFatalFailure());
        assertFalse(readiness.loaderStarted("forge"));
        assertFalse(readiness.graphicsStarted());
        assertFalse(readiness.clientReady());
        assertFalse(readiness.ready("forge"));
        assertEquals(List.of("forge-runtime", "graphics-start", "client-ready"),
                readiness.missingEvidence("forge"));
        assertEquals(RealClientSmokeMain.SmokeDecision.WAITING,
                RealClientSmokeMain.adjudicate("forge", true, readiness));
    }

    @Test
    void errorAndFatalSplashProgressCrashHeadersAreFatal() {
        List<String> fatalHeaders = List.of(
                "[Client thread/ERROR] [net.minecraftforge.fml.client.SplashProgress]: "
                        + "---- Minecraft Crash Report ----",
                "[Client thread/FATAL] [CrashReport]: "
                        + "---- Minecraft Crash Report ---- "
                        + "(net.minecraftforge.fml.client.SplashProgress)",
                splashProgressHeader("12:36:03", "ERROR", "start", "246"),
                splashProgressHeader("18:20:47", "FATAL", "start", "999"));
        for (String header : fatalHeaders) {
            assertFatalAfterReady(header);
        }
    }

    @Test
    void splashProgressCrashHeaderRequiresExactKnownStructure() {
        List<String> invalidHeaders = List.of(
                "[Client thread/INFO]: [net.minecraft.crash.CrashReport]: "
                        + "---- Minecraft Crash Report ---- "
                        + "(net.minecraftforge.fml.client.SplashProgress)",
                "[net.minecraftforge.fml.client.SplashProgress] [Client thread/INFO]: "
                        + "[net.minecraft.crash.CrashReport]: ---- Minecraft Crash Report ----",
                "[12:36:03] [Client thread/INFO]: "
                        + "[net.minecraftforge.fml.client.SplashProgressWrapper:start:246]: "
                        + "---- Minecraft Crash Report ----",
                "[12:36:03] [Client thread/INFO]: "
                        + "[net.minecraftforge.fml.client.SplashProgressExtra:start:246]: "
                        + "---- Minecraft Crash Report ----",
                "[12:36:03] [Client thread/INFO]: "
                        + "[net.minecraftforge.fml.client.SplashProgress:stop:246]: "
                        + "---- Minecraft Crash Report ----",
                "[12:36:03] [Client thread/INFO]: "
                        + "[net.minecraftforge.fml.client.SplashProgress:startup:246]: "
                        + "---- Minecraft Crash Report ----",
                "[12:36:03] [Client thread/INFO]: "
                        + "[net.minecraftforge.fml.client.SplashProgress:start]: "
                        + "---- Minecraft Crash Report ----",
                "[12:36:03] [Client thread/INFO]: "
                        + "[net.minecraftforge.fml.client.SplashProgress:start:abc]: "
                        + "---- Minecraft Crash Report ----",
                "[12:36:03] [Client thread/INFO]: "
                        + "[net.minecraftforge.fml.client.SplashProgress:start:0]: "
                        + "---- Minecraft Crash Report ----",
                "[12:36:03] [Client thread/INFO]: "
                        + "[net.minecraftforge.fml.client.SplashProgress:start:-1]: "
                        + "---- Minecraft Crash Report ----");
        for (String header : invalidHeaders) {
            assertFatalAfterReady(header);
        }
    }

    @Test
    void stderrCrashReportHeadersRemainFatal() {
        RealClientSmokeMain.SmokeReadiness realCrash = readyForge();
        realCrash.acceptLine(
                "[Client thread/ERROR]: [net.minecraft.crash.CrashReport]: "
                        + "---- Minecraft Crash Report ----",
                true);
        assertTrue(realCrash.hasFatalFailure());
        assertEquals(RealClientSmokeMain.SmokeDecision.FAILED,
                RealClientSmokeMain.adjudicate("forge", true, realCrash));

        RealClientSmokeMain.SmokeReadiness plainCrash = new RealClientSmokeMain.SmokeReadiness();
        plainCrash.acceptLine("---- Minecraft Crash Report ----", true);
        assertTrue(plainCrash.hasFatalFailure());
        assertEquals(RealClientSmokeMain.SmokeDecision.FAILED,
                RealClientSmokeMain.adjudicate("forge", true, plainCrash));

        RealClientSmokeMain.SmokeReadiness splashOnStderr = readyForge();
        splashOnStderr.acceptLine(splashProgressDebugHeader("12:36:03", "246"), true);
        assertEquals(RealClientSmokeMain.SmokeDecision.FAILED,
                RealClientSmokeMain.adjudicate("forge", true, splashOnStderr));
        assertTrue(splashOnStderr.hasFatalFailure());
    }

    @Test
    void fatalStartupMarkerOutranksSplashProgressContext() {
        List<String> lines = List.of(
                "[12:36:03] [Client thread/INFO]: "
                        + "[net.minecraftforge.fml.client.SplashProgress:start:246]: "
                        + "Failed to create window",
                "[Client thread/FATAL] [net.minecraftforge.fml.client.SplashProgress]: "
                        + "---- Minecraft Crash Report ----");
        for (String line : lines) {
            RealClientSmokeMain.SmokeReadiness readiness = readyForge();
            readiness.acceptOutput(line);
            assertEquals(RealClientSmokeMain.SmokeDecision.FAILED,
                    RealClientSmokeMain.adjudicate("forge", true, readiness), line);
            assertTrue(readiness.hasFatalFailure(), line);
        }
    }

    @Test
    void readyThenCrashHeaderFailsAndKeepsFirstFailureEvidence() {
        RealClientSmokeMain.SmokeReadiness readiness = readyForge();
        String firstFatal = "[Client thread/INFO]: [net.minecraft.crash.CrashReport]: "
                + "---- Minecraft Crash Report ----";
        readiness.acceptOutput(firstFatal);

        assertFalse(readiness.ready("forge"));
        assertEquals(RealClientSmokeMain.SmokeDecision.FAILED,
                RealClientSmokeMain.adjudicate("forge", true, readiness));
        String firstEvidence = readiness.failureEvidence();
        assertEquals(firstFatal, firstEvidence);

        readiness.acceptOutput(splashProgressDebugHeader("18:20:47", "999"));
        assertTrue(readiness.hasFatalFailure());
        assertEquals(RealClientSmokeMain.SmokeDecision.FAILED,
                RealClientSmokeMain.adjudicate("forge", true, readiness));
        assertEquals(firstEvidence, readiness.failureEvidence());

        readiness.acceptLine(WINDOW_FAILURE, false);
        assertEquals(firstEvidence, readiness.failureEvidence());
        assertEquals(RealClientSmokeMain.SmokeDecision.FAILED,
                RealClientSmokeMain.adjudicate("forge", false, readiness));
    }

    @Test
    void acceptOutputAndAcceptLineAgreeForSplashProgressLogs() {
        String readyLog = splashProgressDebugHeader("12:36:03", "246") + "\n"
                + MOD_LAUNCHER + "\n" + FORGE_MODERN + "\n"
                + GRAPHICS_START + "\n" + SOUND_READY;
        RealClientSmokeMain.SmokeReadiness buffered = new RealClientSmokeMain.SmokeReadiness();
        buffered.acceptOutput(readyLog);
        RealClientSmokeMain.SmokeReadiness incremental =
                new RealClientSmokeMain.SmokeReadiness();
        for (String line : readyLog.split("\\R")) {
            incremental.acceptLine(line, false);
        }
        assertEquals(buffered.hasFatalFailure(), incremental.hasFatalFailure());
        assertEquals(buffered.ready("forge"), incremental.ready("forge"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("forge", true, incremental));
        assertEquals(RealClientSmokeMain.adjudicate("forge", true, buffered),
                RealClientSmokeMain.adjudicate("forge", true, incremental));

        String fatalLog = MOD_LAUNCHER + "\n" + FORGE_MODERN + "\n"
                + GRAPHICS_START + "\n" + SOUND_READY + "\n"
                + splashProgressHeader("18:20:47", "ERROR", "start", "246");
        RealClientSmokeMain.SmokeReadiness bufferedFatal = new RealClientSmokeMain.SmokeReadiness();
        bufferedFatal.acceptOutput(fatalLog);
        RealClientSmokeMain.SmokeReadiness incrementalFatal =
                new RealClientSmokeMain.SmokeReadiness();
        for (String line : fatalLog.split("\\R")) {
            incrementalFatal.acceptLine(line, false);
        }
        assertEquals(RealClientSmokeMain.SmokeDecision.FAILED,
                RealClientSmokeMain.adjudicate("forge", true, incrementalFatal));
        assertTrue(bufferedFatal.hasFatalFailure());
        assertEquals(bufferedFatal.hasFatalFailure(), incrementalFatal.hasFatalFailure());
        assertEquals(bufferedFatal.ready("forge"), incrementalFatal.ready("forge"));
        assertEquals(RealClientSmokeMain.adjudicate("forge", true, bufferedFatal),
                RealClientSmokeMain.adjudicate("forge", true, incrementalFatal));
    }

    @Test
    void realCrashReportHeaderRemainsFatal() {
        RealClientSmokeMain.SmokeReadiness realCrash = new RealClientSmokeMain.SmokeReadiness();
        realCrash.acceptOutput("[Client thread/INFO]: [net.minecraft.crash.CrashReport]: "
                + "---- Minecraft Crash Report ----\nDescription: Initializing game\n"
                + "java.lang.IllegalStateException: boom");
        assertTrue(realCrash.hasFatalFailure());
        assertEquals(RealClientSmokeMain.SmokeDecision.FAILED,
                RealClientSmokeMain.adjudicate("vanilla", true, realCrash));
    }

    @Test
    void nonFatalWarningsAndStderrDoNotBlockReady() {
        RealClientSmokeMain.SmokeReadiness warning = new RealClientSmokeMain.SmokeReadiness();
        warning.acceptOutput(MOD_LAUNCHER + "\n" + FORGE_MODERN + "\n"
                + "[Render thread/WARN]: Failed to parse optional config\n" + ATLAS_READY);
        assertFalse(warning.hasFatalFailure());
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("forge", true, warning));

        RealClientSmokeMain.SmokeReadiness stderr = new RealClientSmokeMain.SmokeReadiness();
        stderr.acceptLine("java.lang.IllegalStateException: optional probe skipped", true);
        stderr.acceptOutput(MOD_LAUNCHER + "\n" + FORGE_MODERN + "\n"
                + GRAPHICS_START + "\n" + SOUND_READY);
        assertFalse(stderr.hasFatalFailure());
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("forge", true, stderr));
    }

    @Test
    void timeoutReportsMissingEvidence() {
        RealClientSmokeMain.SmokeReadiness partial = new RealClientSmokeMain.SmokeReadiness();
        partial.acceptOutput(MOD_LAUNCHER + "\n" + GRAPHICS_START);
        List<String> missing = partial.missingEvidence("forge");
        assertTrue(missing.contains("forge-runtime"));
        assertFalse(missing.contains("graphics-start"));
        assertTrue(missing.contains("client-ready"));
        String timeout = RealClientSmokeMain.timeoutMessage("forge", partial);
        assertTrue(timeout.contains("缺少证据"));
        assertTrue(timeout.contains("forge-runtime"));
        assertTrue(timeout.contains("client-ready"));
    }

    @Test
    void incrementalAndBufferedLogsPreserveEvidence() {
        String full = MOD_LAUNCHER + "\n" + FORGE_MODERN + "\n"
                + GRAPHICS_START + "\n" + ATLAS_READY;
        RealClientSmokeMain.SmokeReadiness whole = new RealClientSmokeMain.SmokeReadiness();
        whole.acceptOutput(full);
        RealClientSmokeMain.SmokeReadiness incremental = new RealClientSmokeMain.SmokeReadiness();
        for (String line : full.split("\\R")) {
            incremental.acceptLine(line, false);
        }
        assertEquals(whole.summary("forge"), incremental.summary("forge"));
        assertEquals(whole.missingEvidence("forge"), incremental.missingEvidence("forge"));
        assertEquals(RealClientSmokeMain.adjudicate("forge", true, whole),
                RealClientSmokeMain.adjudicate("forge", true, incremental));

        RealClientSmokeMain.SmokeReadiness bufferedReadiness =
                new RealClientSmokeMain.SmokeReadiness();
        RealClientSmokeMain.LogCollector collector =
                new RealClientSmokeMain.LogCollector(bufferedReadiness, 64);
        collector.onLog(FORGE_MODERN, false);
        collector.onLog(GRAPHICS_START, false);
        collector.onLog(SOUND_READY, false);
        for (int index = 0; index < 20; index++) {
            collector.onLog("filler line " + index, false);
        }
        assertTrue(collector.text().length() <= 64);
        assertFalse(collector.text().contains("Forge mod loading"));
        assertTrue(collector.readiness().ready("forge"));
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("forge", true, collector.readiness()));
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

    private static String splashProgressDebugHeader(String timestamp, String lineNumber) {
        return splashProgressHeader(timestamp, "INFO", "start", lineNumber);
    }

    private static String splashProgressHeader(
            String timestamp, String level, String method, String lineNumber) {
        return "[" + timestamp + "] [Client thread/" + level + "]: "
                + "[net.minecraftforge.fml.client.SplashProgress:" + method + ":" + lineNumber
                + "]: ---- Minecraft Crash Report ----";
    }

    private static RealClientSmokeMain.SmokeReadiness readyForge() {
        RealClientSmokeMain.SmokeReadiness readiness = new RealClientSmokeMain.SmokeReadiness();
        readiness.acceptOutput(MOD_LAUNCHER + "\n" + FORGE_MODERN + "\n"
                + GRAPHICS_START + "\n" + SOUND_READY);
        return readiness;
    }

    private static void assertFatalAfterReady(String header) {
        RealClientSmokeMain.SmokeReadiness readiness = readyForge();
        assertEquals(RealClientSmokeMain.SmokeDecision.READY,
                RealClientSmokeMain.adjudicate("forge", true, readiness), header);
        readiness.acceptOutput(header);
        assertEquals(RealClientSmokeMain.SmokeDecision.FAILED,
                RealClientSmokeMain.adjudicate("forge", true, readiness), header);
        assertTrue(readiness.hasFatalFailure(), "应判定致命: " + header);
        assertFalse(readiness.ready("forge"), "致命失败后不应就绪: " + header);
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
