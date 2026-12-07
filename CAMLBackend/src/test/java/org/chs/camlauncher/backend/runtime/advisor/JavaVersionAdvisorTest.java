package org.chs.camlauncher.backend.runtime.advisor;

import org.chs.camlauncher.backend.metadata.model.JavaVersion;
import org.chs.camlauncher.backend.metadata.model.Library;
import org.chs.camlauncher.backend.metadata.model.VersionInfo;
import org.chs.camlauncher.backend.runtime.model.JavaRequirement;
import org.chs.camlauncher.backend.runtime.model.JavaRuntime;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JavaVersionAdvisorTest {
    @Test
    void recommendsNewerJavaForModernVanillaWithoutBlocking() {
        VersionInfo manifest = manifest("1.20.5", null, "net.minecraft.client.main.Main",
                new JavaVersion("java-runtime-delta", 21), List.of());
        JavaVersionAdvisor.Assessment assessment = JavaVersionAdvisor.assess(manifest);

        assertEquals(21, assessment.recommendedMajorVersion());
        assertEquals(21, assessment.minimumMajorVersion());
        assertFalse(JavaVersionAdvisor.evaluate(manifest, assessment, java(17)).isEmpty());
        assertTrue(JavaVersionAdvisor.evaluate(manifest, assessment, java(21)).isEmpty());
    }

    @Test
    void suggestsInsteadOfBlockingWhenJavaIsNewerThanRecommended() {
        VersionInfo manifest = manifest("1.20.1", null, "net.minecraft.client.main.Main",
                new JavaVersion("java-runtime-gamma", 17), List.of());
        JavaVersionAdvisor.Assessment assessment = JavaVersionAdvisor.assess(manifest);

        assertTrue(JavaVersionAdvisor.evaluate(manifest, assessment, java(25)).stream()
                .anyMatch(advice -> advice.code().equals("launch.javaAdvice.newer")));
    }

    @Test
    void recommendsJava17ForForge1201ButStillAllowsJava21() {
        VersionInfo manifest = manifest("1.20.1-forge", "1.20.1",
                "cpw.mods.bootstraplauncher.BootstrapLauncher",
                new JavaVersion("java-runtime-gamma", 17),
                List.of(library("net.minecraftforge:forge:1.20.1-47.4.26")));
        JavaVersionAdvisor.Assessment assessment = JavaVersionAdvisor.assess(manifest);

        assertEquals(17, assessment.recommendedMajorVersion());
        assertTrue(assessment.forgeRecommendation());
        assertTrue(JavaVersionAdvisor.evaluate(manifest, assessment, java(21)).stream()
                .anyMatch(advice -> advice.code().equals("launch.javaAdvice.modded")));
        assertEquals(17, JavaVersionAdvisor.selectBest(
                List.of(java(21), java(17)),
                new JavaRequirement(17, "x86_64", 64),
                assessment).orElseThrow().majorVersion());
    }

    @Test
    void suggestsJava8ForLegacyLaunchWrapper() {
        VersionInfo manifest = manifest("1.12.2", null,
                "net.minecraft.launchwrapper.Launch",
                new JavaVersion("jre-legacy", 8),
                List.of(library("net.minecraft:launchwrapper:1.12")));
        JavaVersionAdvisor.Assessment assessment = JavaVersionAdvisor.assess(manifest);

        assertTrue(assessment.launchWrapperLimit());
        assertEquals(8, assessment.maximumMajorVersion());
        assertTrue(JavaVersionAdvisor.evaluate(manifest, assessment, java(17)).stream()
                .anyMatch(advice -> advice.code().equals("launch.javaAdvice.launchWrapper")));
        assertTrue(JavaVersionAdvisor.evaluate(manifest, assessment, java(8)).isEmpty());
    }

    @Test
    void installAssessmentUsesGameVersionAndLoaderWithoutManifestJson() {
        JavaVersionAdvisor.Assessment assessment = JavaVersionAdvisor.assess("1.20.1", true);

        assertEquals(17, assessment.recommendedMajorVersion());
        assertTrue(JavaVersionAdvisor.evaluate(assessment, java(25)).stream()
                .anyMatch(advice -> advice.code().equals("launch.javaAdvice.modded")));
    }

    private static VersionInfo manifest(String id, String jar, String mainClass,
                                        JavaVersion javaVersion, List<Library> libraries) {
        return new VersionInfo(
                id, "release", null, mainClass, "5", null, null, null,
                null, javaVersion, libraries, null, null, null, null, null, jar
        );
    }

    private static Library library(String name) {
        return new Library(name, null, null, null, null, null, null,
                null, null, null, null);
    }

    private static JavaRuntime java(int major) {
        return new JavaRuntime(Path.of("/tmp/java-" + major), major + ".0",
                major, "test", "x86_64", 64, true);
    }
}
