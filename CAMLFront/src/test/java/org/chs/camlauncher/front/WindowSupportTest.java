package org.chs.camlauncher.front;

import javafx.geometry.Rectangle2D;
import org.chs.camlauncher.backend.settings.WindowState;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WindowSupportTest {

    private static final Rectangle2D PRIMARY = new Rectangle2D(0, 0, 1920, 1040);

    @Test
    void usesPrimaryScreenWhenNoSavedState() {
        WindowSupport.WindowPlacement placement =
                WindowSupport.resolvePlacement(null, PRIMARY, List.of(PRIMARY));

        WindowSizePlanner.WindowMetrics expected =
                WindowSizePlanner.compute(0, 0, 1920, 1040);
        assertEquals(PRIMARY, placement.screen());
        assertEquals(expected, placement.metrics());
        assertEquals(expected.window(), placement.geometry());
        assertFalse(placement.maximized());
    }

    @Test
    void restoresSavedWindowOnSecondaryScreen() {
        Rectangle2D secondary = new Rectangle2D(1920, 0, 1920, 1040);
        WindowState saved = new WindowState(2000, 100, 1200, 800, true);

        WindowSupport.WindowPlacement placement = WindowSupport.resolvePlacement(
                saved, PRIMARY, List.of(PRIMARY, secondary));

        assertEquals(secondary, placement.screen());
        assertEquals(saved.x(), placement.geometry().x());
        assertEquals(saved.y(), placement.geometry().y());
        assertEquals(saved.width(), placement.geometry().width());
        assertEquals(saved.height(), placement.geometry().height());
        assertTrue(placement.maximized());
    }

    @Test
    void fallsBackToPrimaryWhenSavedWindowIsOffscreen() {
        WindowState saved = new WindowState(5000, 5000, 800, 600, true);

        WindowSupport.WindowPlacement placement = WindowSupport.resolvePlacement(
                saved, PRIMARY, List.of(PRIMARY));

        assertEquals(PRIMARY, placement.screen());
        assertEquals(WindowSizePlanner.compute(0, 0, 1920, 1040).window(),
                placement.geometry());
        assertFalse(placement.maximized(), "无效状态不应恢复最大化");
    }

    @Test
    void clampsOversizedSavedWindowIntoPrimaryScreen() {
        WindowState saved = new WindowState(-500, -300, 3000, 2000, false);

        WindowSupport.WindowPlacement placement = WindowSupport.resolvePlacement(
                saved, PRIMARY, List.of(PRIMARY));

        assertEquals(0, placement.geometry().x());
        assertEquals(0, placement.geometry().y());
        assertEquals(PRIMARY.getWidth(), placement.geometry().width());
        assertEquals(PRIMARY.getHeight(), placement.geometry().height());
    }
}
