package org.chs.camlauncher.front.view.common;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackNavigationSupportTest {
    @Test
    void actionStateAndNavigationAreCentralized() {
        BackNavigationSupport navigation = new BackNavigationSupport();
        List<String> events = new ArrayList<>();
        navigation.setBackStateListener(() -> events.add("state"));
        events.clear();

        assertFalse(navigation.canGoBack());
        navigation.setBackAction(() -> events.add("back"));

        assertTrue(navigation.canGoBack());
        assertEquals(List.of("state"), events);
        navigation.goBack();
        assertEquals(List.of("state", "back"), events);
    }

    @Test
    void clearingListenerDoesNotBreakNotifications() {
        BackNavigationSupport navigation = new BackNavigationSupport();
        navigation.setBackStateListener(null);
        navigation.notifyStateChanged();
        assertFalse(navigation.canGoBack());
    }
}
