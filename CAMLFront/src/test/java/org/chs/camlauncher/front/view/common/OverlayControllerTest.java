package org.chs.camlauncher.front.view.common;

import javafx.scene.layout.Pane;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OverlayControllerTest {
    @Test
    void sameOwnerReplacesInsteadOfStacking() {
        OverlayController controller = new OverlayController();
        Pane first = new Pane();
        Pane second = new Pane();

        controller.show(OverlayOwner.JAVA_WARNING, first, true);
        controller.show(OverlayOwner.JAVA_WARNING, second, true);

        assertEquals(second, controller.top().content());
    }

    @Test
    void differentOwnersStackAndTopDismissRevealsLower() {
        OverlayController controller = new OverlayController();
        List<String> events = new ArrayList<>();
        controller.setListener(entry -> events.add(entry == null ? "none" : entry.owner().name()));
        events.clear();
        Pane exit = new Pane();
        Pane approval = new Pane();

        controller.show(OverlayOwner.GAME_EXIT, exit, true);
        controller.show(OverlayOwner.INSTALLER_APPROVAL, approval, true);
        controller.dismissTop();

        assertEquals(OverlayOwner.GAME_EXIT, controller.top().owner());
        assertEquals(List.of("GAME_EXIT", "INSTALLER_APPROVAL", "GAME_EXIT"), events);
    }

    @Test
    void dismissByOwnerKeepsOtherEntries() {
        OverlayController controller = new OverlayController();
        controller.show(OverlayOwner.GAME_EXIT, new Pane(), true);
        controller.show(OverlayOwner.JAVA_WARNING, new Pane(), true);

        controller.dismiss(OverlayOwner.GAME_EXIT);

        assertEquals(OverlayOwner.JAVA_WARNING, controller.top().owner());
        assertTrue(controller.contains(OverlayOwner.JAVA_WARNING));
    }

    @Test
    void clearRemovesAllEntries() {
        OverlayController controller = new OverlayController();
        controller.show(OverlayOwner.GAME_EXIT, new Pane(), true);
        controller.clear();

        assertNull(controller.top());
    }
}
