package org.chs.camlauncher.backend.settings;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModEnabledStateTest {
    @Test
    void t19EnabledReportsEnabledAndNotDisabled() {
        assertTrue(ModEnabledState.ENABLED.isEnabled());
        assertFalse(ModEnabledState.ENABLED.isDisabled());
    }

    @Test
    void t20DisabledReportsDisabledAndNotEnabled() {
        assertFalse(ModEnabledState.DISABLED.isEnabled());
        assertTrue(ModEnabledState.DISABLED.isDisabled());
    }

    @Test
    void t21FromDisabledMapsBooleanToState() {
        assertEquals(ModEnabledState.DISABLED, ModEnabledState.fromDisabled(true));
        assertEquals(ModEnabledState.ENABLED, ModEnabledState.fromDisabled(false));
    }

    @Test
    void t22EnumContainsOnlyEnabledAndDisabled() {
        assertEquals(List.of(ModEnabledState.ENABLED, ModEnabledState.DISABLED),
                List.of(ModEnabledState.values()));
    }
}
