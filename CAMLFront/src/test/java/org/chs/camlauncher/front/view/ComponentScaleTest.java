package org.chs.camlauncher.front.view;

import javafx.scene.Scene;
import javafx.scene.layout.Pane;
import org.chs.camlauncher.ui.control.CamlIcon;
import org.chs.camlauncher.ui.control.CamlSlider;
import org.chs.camlauncher.ui.control.CamlSwitch;
import org.chs.camlauncher.ui.theme.CamlMetrics;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ComponentScaleTest {
    @BeforeAll
    static void startToolkit() throws Exception {
        FxTestSupport.ensureStarted();
    }

    @Test
    void componentsScaleWithTheirSceneMetrics() throws Exception {
        double[] sizes = onFxThread(() -> {
            CamlIcon icon = new CamlIcon(CamlIcon.Glyph.HOME, 24);
            CamlSlider slider = new CamlSlider(1, 10, 5);
            CamlSwitch toggle = new CamlSwitch();
            Scene scene = new Scene(new Pane(icon, slider, toggle), 400, 300);

            CamlMetrics.of(scene).setScale(1.5);
            return new double[]{
                    icon.prefWidth(-1),
                    slider.prefHeight(-1),
                    toggle.prefWidth(-1)
            };
        });

        assertEquals(36, sizes[0], 0.5);
        assertEquals(42, sizes[1], 0.5);
        assertEquals(78, sizes[2], 0.5);
    }

    @Test
    void scenesKeepIndependentScale() throws Exception {
        double[] sizes = onFxThread(() -> {
            CamlSwitch first = new CamlSwitch();
            CamlSwitch second = new CamlSwitch();
            Scene firstScene = new Scene(new Pane(first), 400, 300);
            Scene secondScene = new Scene(new Pane(second), 400, 300);
            assertNotSame(CamlMetrics.of(firstScene), CamlMetrics.of(secondScene));

            CamlMetrics.of(firstScene).setScale(1.5);
            CamlMetrics.of(secondScene).setScale(1.0);
            double firstScaled = first.prefWidth(-1);
            double secondScaled = second.prefWidth(-1);

            CamlMetrics.of(firstScene).setScale(1.0);
            return new double[]{firstScaled, secondScaled, first.prefWidth(-1)};
        });

        assertEquals(78, sizes[0], 0.5);
        assertEquals(52, sizes[1], 0.5);
        assertEquals(52, sizes[2], 0.5);
    }

    @Test
    void componentFollowsSceneChange() throws Exception {
        double[] sizes = onFxThread(() -> {
            CamlSwitch toggle = new CamlSwitch();
            Scene firstScene = new Scene(new Pane(toggle), 400, 300);
            Scene secondScene = new Scene(new Pane(), 400, 300);
            CamlMetrics.of(firstScene).setScale(1.5);
            CamlMetrics.of(secondScene).setScale(1.0);
            double beforeMove = toggle.prefWidth(-1);

            firstScene.setRoot(new Pane());
            secondScene.setRoot(new Pane(toggle));
            return new double[]{beforeMove, toggle.prefWidth(-1)};
        });

        assertEquals(78, sizes[0], 0.5);
        assertEquals(52, sizes[1], 0.5);
    }

    @Test
    void unattachedNodeCannotMutateSharedScale() throws Exception {
        onFxThread(() -> {
            CamlMetrics metrics = CamlMetrics.of(new Pane());
            assertEquals(1.0, metrics.scale(), 0.0);
            assertThrows(IllegalStateException.class, () -> metrics.setScale(1.5));
            return null;
        });
    }
}
