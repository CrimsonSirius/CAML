package org.chs.camlauncher.front.viewmodel;

import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;


import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HomeViewModelIsolationTest {
    @Test
    void mapsBooleanChoiceToExplicitMode() {
        assertEquals(VersionIsolationMode.FULL, HomeViewModel.isolationMode(true));
        assertEquals(VersionIsolationMode.NONE, HomeViewModel.isolationMode(false));
    }
}
