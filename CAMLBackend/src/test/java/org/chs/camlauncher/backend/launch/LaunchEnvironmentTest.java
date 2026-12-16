package org.chs.camlauncher.backend.launch;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LaunchEnvironmentTest {
    @Test
    void effectivePathPrefersLaunchOptionsOverride() {
        assertEquals(
                "/custom/bin",
                LaunchEnvironment.effectivePath(Map.of("PATH", "/custom/bin"))
        );
        assertEquals(System.getenv("PATH"), LaunchEnvironment.effectivePath(Map.of()));
    }
}
