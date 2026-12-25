package org.chs.camlauncher.backend.launch.classpath;import org.chs.camlauncher.backend.instance.install.InstalledVersion;


import org.chs.camlauncher.backend.auth.AuthSession;
import org.chs.camlauncher.backend.launch.LaunchOptions;
import org.chs.camlauncher.backend.launch.LaunchPlan;
import org.chs.camlauncher.backend.metadata.model.DownloadInfo;
import org.chs.camlauncher.backend.metadata.model.JavaVersion;
import org.chs.camlauncher.backend.metadata.model.Library;
import org.chs.camlauncher.backend.metadata.rule.Rule;
import org.chs.camlauncher.backend.metadata.rule.RuleEvaluator;
import org.chs.camlauncher.backend.metadata.model.VersionInfo;
import org.chs.camlauncher.backend.runtime.model.JavaRuntime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClasspathBuilderTest {
    @TempDir
    Path gameDirectory;

    @Test
    void buildsOrderedDeduplicatedClasspathWithClientJarLast() {
        Library base = library("org.example:base:1.0", "org/example/base/1.0/base-1.0.jar", List.of(), Map.of());
        Library nativeMain = new Library(
                "org.example:main:1.0",
                null,
                new Library.Downloads(
                        new DownloadInfo("org/example/main/1.0/main-1.0.jar", "main", 1L, "https://example.com/main.jar"),
                        Map.of("natives-linux", new DownloadInfo(
                                "org/example/main/1.0/main-1.0-natives-linux.jar",
                                "native", 1L, "https://example.com/native.jar"))
                ),
                Map.of("linux", "natives-linux"),
                null,
                List.of(),
                List.of(),
                null,
                null,
                null,
                null
        );
        Library nativeOnly = library(
                "org.example:native:1.0:natives-linux",
                "org/example/native/1.0/native-1.0-natives-linux.jar",
                List.of(),
                Map.of()
        );
        Library disallowed = library(
                "org.example:windows-only:1.0",
                "org/example/windows-only/1.0/windows-only-1.0.jar",
                List.of(new Rule(
                        Rule.Action.ALLOW,
                        new Rule.Os("windows", null, null),
                        Map.of()
                )),
                Map.of()
        );

        VersionInfo manifest = new VersionInfo(
                "1.20.1", "release", null, "net.minecraft.client.main.Main", "5", null, null, null,
                null, new JavaVersion("java-runtime-gamma", 17),
                List.of(base, nativeMain, base, nativeOnly, disallowed), null,
                null, null, null, null, null
        );

        InstalledVersion instance = new InstalledVersion(
                "1.20.1",
                manifest,
                gameDirectory,
                gameDirectory.resolve("versions/1.20.1"),
                gameDirectory.resolve("versions/1.20.1/1.20.1.json"),
                gameDirectory.resolve("versions/1.20.1/1.20.1.jar"),
                gameDirectory.resolve("libraries"),
                gameDirectory.resolve("assets"),
                null
        );
        LaunchPlan plan = new LaunchPlan(
                instance,
                manifest,
                new AuthSession("Steve", UUID.randomUUID(), "token", "legacy", "{}"),
                new JavaRuntime(Path.of("/tmp/java"), "17.0.1", 17, "test", "x86_64", 64, true),
                LaunchOptions.defaults(),
                gameDirectory,
                gameDirectory.resolve("assets"),
                gameDirectory.resolve("versions/1.20.1/natives")
        );

        ClasspathBuilder builder = new ClasspathBuilder(
                new RuleEvaluator("linux", "x86_64", "6.0", Map.of())
        );
        List<Path> classpath = builder.build(plan);

        assertEquals(3, classpath.size());
        assertEquals(
                gameDirectory.resolve("libraries/org/example/base/1.0/base-1.0.jar").toAbsolutePath().normalize(),
                classpath.get(0)
        );
        assertEquals(
                gameDirectory.resolve("libraries/org/example/main/1.0/main-1.0.jar").toAbsolutePath().normalize(),
                classpath.get(1)
        );
        assertEquals(
                gameDirectory.resolve("versions/1.20.1/1.20.1.jar").toAbsolutePath().normalize(),
                classpath.get(2)
        );
        assertTrue(builder.join(classpath).contains("base-1.0.jar"));
    }

    @Test
    void childCoordinateWinsAndLegacyLibraryIsIncluded() {
        Library child = library(
                "org.example:shared:2.0",
                "org/example/shared/2.0/shared-2.0.jar",
                List.of(),
                Map.of()
        );
        Library parent = library(
                "org.example:shared:1.0",
                "org/example/shared/1.0/shared-1.0.jar",
                List.of(),
                Map.of()
        );
        Library legacy = new Library(
                "jline:jline:2.13",
                "https://maven.example/repo/",
                null,
                Map.of(),
                null,
                List.of(),
                List.of("jline-sha1"),
                true,
                null,
                null,
                null
        );
        Library serverOnly = new Library(
                "server.only:library:1.0",
                "https://maven.example/repo/",
                null,
                Map.of(),
                null,
                List.of(),
                List.of(),
                true,
                false,
                null,
                null
        );

        VersionInfo manifest = new VersionInfo(
                "forge-instance", "release", null, "loader.Main", null, null, null, null,
                null, null, List.of(child, parent, legacy, serverOnly), null,
                null, null, null, null, "1.20.1"
        );
        InstalledVersion instance = new InstalledVersion(
                "forge-instance",
                manifest,
                gameDirectory,
                gameDirectory.resolve("versions/forge-instance"),
                gameDirectory.resolve("versions/forge-instance/forge-instance.json"),
                gameDirectory.resolve("versions/1.20.1/1.20.1.jar"),
                gameDirectory.resolve("libraries"),
                gameDirectory.resolve("assets"),
                null
        );
        LaunchPlan plan = new LaunchPlan(
                instance,
                manifest,
                new AuthSession("Steve", UUID.randomUUID(), "token", "legacy", "{}"),
                new JavaRuntime(Path.of("/tmp/java"), "21.0", 21, "test", "x86_64", 64, true),
                LaunchOptions.defaults(),
                gameDirectory,
                gameDirectory.resolve("assets"),
                gameDirectory.resolve("versions/forge-instance/natives")
        );

        List<Path> classpath = new ClasspathBuilder(
                new RuleEvaluator("linux", "x86_64", "6.0", Map.of())
        ).build(plan);

        assertEquals(3, classpath.size());
        assertEquals(
                gameDirectory.resolve("libraries/org/example/shared/2.0/shared-2.0.jar")
                        .toAbsolutePath().normalize(),
                classpath.get(0)
        );
        assertEquals(
                gameDirectory.resolve("libraries/jline/jline/2.13/jline-2.13.jar")
                        .toAbsolutePath().normalize(),
                classpath.get(1)
        );
        assertEquals(
                gameDirectory.resolve("versions/1.20.1/1.20.1.jar").toAbsolutePath().normalize(),
                classpath.get(2)
        );
    }

    @Test
    void omitsVanillaClientJarForBootstrapLauncher() {
        Library library = library(
                "org.example:loader:1.0",
                "org/example/loader/1.0/loader-1.0.jar",
                List.of(),
                Map.of()
        );
        VersionInfo manifest = new VersionInfo(
                "forge-instance", "release", null,
                "cpw.mods.bootstraplauncher.BootstrapLauncher",
                null, null, null, null, null, null, List.of(library), null,
                null, null, null, null, "1.20.1"
        );
        InstalledVersion instance = new InstalledVersion(
                "forge-instance",
                manifest,
                gameDirectory,
                gameDirectory.resolve("versions/forge-instance"),
                gameDirectory.resolve("versions/forge-instance/forge-instance.json"),
                gameDirectory.resolve("versions/1.20.1/1.20.1.jar"),
                gameDirectory.resolve("libraries"),
                gameDirectory.resolve("assets"),
                null
        );
        LaunchPlan plan = new LaunchPlan(
                instance,
                manifest,
                new AuthSession("Steve", UUID.randomUUID(), "token", "legacy", "{}"),
                new JavaRuntime(Path.of("/tmp/java"), "21.0", 21, "test", "x86_64", 64, true),
                LaunchOptions.defaults(),
                gameDirectory,
                gameDirectory.resolve("assets"),
                gameDirectory.resolve("versions/forge-instance/natives")
        );

        List<Path> classpath = new ClasspathBuilder(
                new RuleEvaluator("linux", "x86_64", "6.0", Map.of())
        ).build(plan);

        assertEquals(1, classpath.size());
        assertEquals(
                gameDirectory.resolve("libraries/org/example/loader/1.0/loader-1.0.jar")
                        .toAbsolutePath().normalize(),
                classpath.getFirst()
        );
    }

    @Test
    void placesOptiFineAfterClientJarForLegacyLaunchWrapper() {
        Library forge = library(
                "net.minecraftforge:forge:1.12.2-14.23.5.2861",
                "net/minecraftforge/forge/1.12.2-14.23.5.2861/forge-1.12.2-14.23.5.2861.jar",
                List.of(),
                Map.of()
        );
        Library optiFine = library(
                "optifine:OptiFine:1.12.2_HD_U_G5",
                "optifine/OptiFine/1.12.2_HD_U_G5/OptiFine-1.12.2_HD_U_G5.jar",
                List.of(),
                Map.of()
        );
        VersionInfo manifest = new VersionInfo(
                "forge-optifine", "release", null, "net.minecraft.launchwrapper.Launch",
                null, null, null, null, null, null, List.of(forge, optiFine), null,
                null, null, null, null, "1.12.2"
        );
        InstalledVersion instance = new InstalledVersion(
                "forge-optifine",
                manifest,
                gameDirectory,
                gameDirectory.resolve("versions/forge-optifine"),
                gameDirectory.resolve("versions/forge-optifine/forge-optifine.json"),
                gameDirectory.resolve("versions/1.12.2/1.12.2.jar"),
                gameDirectory.resolve("libraries"),
                gameDirectory.resolve("assets"),
                null
        );
        LaunchPlan plan = new LaunchPlan(
                instance,
                manifest,
                new AuthSession("Steve", UUID.randomUUID(), "token", "legacy", "{}"),
                new JavaRuntime(Path.of("/tmp/java"), "1.8.0", 8, "test", "x86_64", 64, true),
                LaunchOptions.defaults(),
                gameDirectory,
                gameDirectory.resolve("assets"),
                gameDirectory.resolve("versions/forge-optifine/natives")
        );

        List<Path> classpath = new ClasspathBuilder(
                new RuleEvaluator("linux", "x86_64", "6.0", Map.of())
        ).build(plan);

        Path forgeJar = gameDirectory.resolve(
                "libraries/net/minecraftforge/forge/1.12.2-14.23.5.2861/forge-1.12.2-14.23.5.2861.jar"
        ).toAbsolutePath().normalize();
        Path optiFineJar = gameDirectory.resolve(
                "libraries/optifine/OptiFine/1.12.2_HD_U_G5/OptiFine-1.12.2_HD_U_G5.jar"
        ).toAbsolutePath().normalize();
        Path clientJar = gameDirectory.resolve("versions/1.12.2/1.12.2.jar")
                .toAbsolutePath().normalize();

        assertEquals(List.of(forgeJar, clientJar, optiFineJar), classpath);
    }

    @Test
    void keepsOptiFineBeforeClientJarForStandaloneLegacyLaunchWrapper() {
        Library optiFine = library(
                "optifine:OptiFine:1.16.5_HD_U_G8",
                "optifine/OptiFine/1.16.5_HD_U_G8/OptiFine-1.16.5_HD_U_G8.jar",
                List.of(),
                Map.of()
        );
        VersionInfo manifest = new VersionInfo(
                "optifine-standalone", "release", null,
                "net.minecraft.launchwrapper.Launch",
                null, null, null, null, null, null, List.of(optiFine), null,
                null, null, null, null, "1.16.5"
        );
        InstalledVersion instance = new InstalledVersion(
                "optifine-standalone",
                manifest,
                gameDirectory,
                gameDirectory.resolve("versions/optifine-standalone"),
                gameDirectory.resolve("versions/optifine-standalone/optifine-standalone.json"),
                gameDirectory.resolve("versions/1.16.5/1.16.5.jar"),
                gameDirectory.resolve("libraries"),
                gameDirectory.resolve("assets"),
                null
        );
        LaunchPlan plan = new LaunchPlan(
                instance,
                manifest,
                new AuthSession("Steve", UUID.randomUUID(), "token", "legacy", "{}"),
                new JavaRuntime(Path.of("/tmp/java"), "1.8.0", 8, "test", "x86_64", 64, true),
                LaunchOptions.defaults(),
                gameDirectory,
                gameDirectory.resolve("assets"),
                gameDirectory.resolve("versions/optifine-standalone/natives")
        );

        List<Path> classpath = new ClasspathBuilder(
                new RuleEvaluator("linux", "x86_64", "6.0", Map.of())
        ).build(plan);

        Path optiFineJar = gameDirectory.resolve(
                "libraries/optifine/OptiFine/1.16.5_HD_U_G8/OptiFine-1.16.5_HD_U_G8.jar"
        ).toAbsolutePath().normalize();
        Path clientJar = gameDirectory.resolve("versions/1.16.5/1.16.5.jar")
                .toAbsolutePath().normalize();

        assertEquals(List.of(optiFineJar, clientJar), classpath);
    }

    private static Library library(
            String name,
            String path,
            List<Rule> rules,
            Map<String, String> natives
    ) {
        return new Library(
                name,
                null,
                new Library.Downloads(
                        new DownloadInfo(path, "sha1", 1L, "https://example.com/library.jar"),
                        Map.of()
                ),
                natives,
                null,
                rules,
                List.of(),
                null,
                null,
                null,
                null
        );
    }
}
