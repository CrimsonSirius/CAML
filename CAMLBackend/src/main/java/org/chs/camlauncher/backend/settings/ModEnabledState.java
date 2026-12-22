package org.chs.camlauncher.backend.settings;

/**
 * Mod 的明确启停状态。
 */
enum ModEnabledState {
    ENABLED,
    DISABLED;

    boolean isDisabled() {
        return this == DISABLED;
    }

    boolean isEnabled() {
        return this == ENABLED;
    }

    static ModEnabledState fromDisabled(boolean disabled) {
        return disabled ? DISABLED : ENABLED;
    }
}
