package org.chs.camlauncher.front;

import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.scene.Scene;
import javafx.scene.layout.Region;
import javafx.scene.paint.Paint;
import javafx.util.Duration;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.theme.ThemeInfo;
import org.chs.camlauncher.front.view.MainView;
import org.chs.camlauncher.front.viewmodel.MainViewModel;
import org.chs.camlauncher.ui.theme.CamlMotion;
import org.chs.camlauncher.ui.theme.CamlTheme;

import java.util.List;

final class ThemeSession {
    private final Logger logger;
    private final List<ThemeInfo> themes;
    private ThemeInfo activeTheme;
    private FadeTransition transition;

    ThemeSession(List<ThemeInfo> themes, ThemeInfo activeTheme, Logger logger) {
        this.themes = List.copyOf(themes);
        this.activeTheme = activeTheme;
        this.logger = logger;
    }

    List<ThemeInfo> themes() {
        return themes;
    }

    ThemeInfo activeTheme() {
        return activeTheme;
    }

    void applyInitial(Scene scene) {
        if (activeTheme == null) {
            return;
        }
        try {
            CamlTheme.applyTheme(scene, activeTheme.file());
        } catch (RuntimeException e) {
            logger.warn("无法应用主题: {}", activeTheme.file(), e);
        }
    }

    void configure(Scene scene, MainView view, MainViewModel viewModel) {
        view.configureThemes(themes, activeTheme, theme -> switchTheme(scene, theme, viewModel));
    }

    void switchTheme(Scene scene, ThemeInfo theme, MainViewModel viewModel) {
        if (CamlMotion.reduceMotion() || scene.getRoot() == null) {
            stopTransition(scene);
            applyTheme(scene, theme, viewModel);
            return;
        }

        stopTransition();
        if (scene.getRoot() instanceof Region region) {
            Paint fill = WindowSupport.backgroundFill(region);
            if (fill != null) {
                scene.setFill(fill);
            }
        }
        FadeTransition fadeOut = new FadeTransition(Duration.millis(90), scene.getRoot());
        fadeOut.setToValue(0.6);
        fadeOut.setInterpolator(Interpolator.EASE_IN);
        fadeOut.setOnFinished(event -> {
            if (!applyTheme(scene, theme, viewModel)) {
                scene.getRoot().setOpacity(1);
                transition = null;
                return;
            }
            if (scene.getRoot() instanceof Region region) {
                region.applyCss();
                Paint fill = WindowSupport.backgroundFill(region);
                if (fill != null) {
                    scene.setFill(fill);
                }
            }
            FadeTransition fadeIn = new FadeTransition(Duration.millis(180), scene.getRoot());
            fadeIn.setFromValue(0.6);
            fadeIn.setToValue(1);
            fadeIn.setInterpolator(Interpolator.EASE_OUT);
            fadeIn.setOnFinished(finished -> transition = null);
            transition = fadeIn;
            fadeIn.play();
        });
        transition = fadeOut;
        fadeOut.play();
    }

    void stop() {
        stopTransition();
    }

    private boolean applyTheme(Scene scene, ThemeInfo theme, MainViewModel viewModel) {
        try {
            CamlTheme.applyTheme(scene, theme.file());
        } catch (RuntimeException e) {
            logger.warn("无法应用主题: {}", theme.file(), e);
            return false;
        }
        activeTheme = theme;
        viewModel.settingsViewModel().saveThemeAsync(theme.id());
        return true;
    }

    private void stopTransition() {
        if (transition != null) {
            transition.stop();
            transition = null;
        }
    }

    private void stopTransition(Scene scene) {
        stopTransition();
        if (scene.getRoot() != null) {
            scene.getRoot().setOpacity(1);
        }
    }
}
