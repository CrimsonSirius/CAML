package org.chs.camlauncher.backend.loader.optifine;

import org.chs.camlauncher.backend.runtime.advisor.JavaVersionAdvisor;
import org.chs.camlauncher.backend.runtime.model.JavaRequirement;
import org.chs.camlauncher.backend.runtime.model.JavaRuntime;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptiFineInstallerRunnerTest {
    @Test
    void selectsJava17OrNewerForInstallerProcess() {
        JavaRuntime java8 = runtime(8);
        JavaRuntime java16 = runtime(16);
        JavaRuntime java17 = runtime(17);
        JavaRuntime java21 = runtime(21);
        JavaRequirement requirement = new JavaRequirement(8, "amd64", 64);
        JavaVersionAdvisor.Assessment assessment = JavaVersionAdvisor.assess("1.12.2", false);

        var selected = OptiFineInstallerRunner.selectInstallerJava(
                List.of(java8, java16, java17, java21), requirement, assessment);
        assertEquals(java17, selected.orElseThrow());

        assertTrue(OptiFineInstallerRunner.selectInstallerJava(
                List.of(java8, java16), requirement, assessment).isEmpty());
    }

    @Test
    void prefersRuntimeMatchingGameRequirementWhenBothAreEligible() {
        JavaRequirement requirement = new JavaRequirement(21, "amd64", 64);
        JavaVersionAdvisor.Assessment assessment = JavaVersionAdvisor.assess("1.21", false);

        var selected = OptiFineInstallerRunner.selectInstallerJava(
                List.of(runtime(17), runtime(21)), requirement, assessment);

        assertEquals(21, selected.orElseThrow().majorVersion());
    }

    private static JavaRuntime runtime(int major) {
        return new JavaRuntime(
                Path.of("/jdks", "java" + major, "bin", "java"),
                "java-" + major,
                major,
                "Test",
                "amd64",
                64,
                true
        );
    }
}
