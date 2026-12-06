package org.chs.camlauncher.backend.launch.command;

import org.junit.jupiter.api.Test;
import org.chs.camlauncher.backend.error.BackendRuntimeException;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PlaceholderResolverTest {
    @Test
    void replacesKnownPlaceholders() {
        String result = PlaceholderResolver.resolve("${auth_player_name}-${version_name}",
                Map.of("auth_player_name", "Steve", "version_name", "1.20.1"));

        assertEquals("Steve-1.20.1", result);
    }

    @Test
    void rejectsUnknownPlaceholdersBeforeLaunch() {
        assertThrows(BackendRuntimeException.class, () -> PlaceholderResolver.resolve(
                "${unknown}", Map.of("auth_player_name", "Steve")));
    }
}
