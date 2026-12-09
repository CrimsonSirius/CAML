package org.chs.camlauncher.front.view;

import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.launch.process.GameExit;
import org.chs.camlauncher.backend.launch.process.GameExitType;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.backend.system.SystemMemoryInfo;
import org.chs.camlauncher.front.controller.HomeController;
import org.chs.camlauncher.front.controller.MainController;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.language.contract.LanguageFallbackMode;
import org.chs.camlauncher.language.contract.LanguageSelectionMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MainViewOverlayTest {
    @TempDir
    Path tempDirectory;

    @Test
    void blockingOverlayCannotBeDismissedByScrimClick() {
        VBox warning = new VBox();
        warning.getStyleClass().add("app-overlay-blocking");
        VBox nonBlocking = new VBox();

        assertTrue(MainView.blocksOverlayDismissal(warning));
        assertFalse(MainView.blocksOverlayDismissal(nonBlocking));
    }

    @Test
    void restoresCrashOverlayAfterViewRecreation() throws Exception {
        FxTestSupport.ensureStarted();
        Path dataDirectory = tempDirectory.resolve("data");
        Path gameDirectory = tempDirectory.resolve("game");
        Files.createDirectories(gameDirectory);
        try (CAMLBackend backend = new CAMLBackend(
                new BackendConfig(dataDirectory, gameDirectory))) {
            backend.start();
            onFxThread(() -> {
                UiText.initialize(backend.settings().languageService());
                MainController controller = new MainController(backend);
                MainView previous = createMainView(controller, gameDirectory);
                Scene scene = new Scene(previous, 1280, 800);
                previous.showGameExitOverlay(new HomeController.GameExitNotice(
                        "session-1",
                        new GameExit(1, GameExitType.GAME_CRASHED),
                        "1.21.4", gameDirectory, "游戏崩溃"));
                MainView.State state = previous.snapshotState();

                MainView recreated = recreateAndRestore(previous, state, scene, gameDirectory);

                assertNotNull(recreated.lookup(".app-launch-warning-dialog"));
                assertTrue(recreated.lookup(".app-overlay").isVisible());

                FlowPane actions = (FlowPane) recreated.lookup(".app-launch-warning-actions");
                ((Button) actions.getChildren().getLast()).fire();
                MainView afterClose = recreateAndRestore(
                        recreated, recreated.snapshotState(), scene, gameDirectory);
                assertFalse(afterClose.lookup(".app-overlay").isVisible());
                afterClose.dispose();
                return null;
            });
        }
    }

    private static MainView recreateAndRestore(MainView previous, MainView.State state,
                                               Scene scene, Path gameDirectory) {
        MainView recreated = previous.recreate(List.of(
                new GameLocation("测试实例", gameDirectory)));
        previous.dispose();
        scene.setRoot(recreated);
        recreated.restoreState(state);
        return recreated;
    }

    private static MainView createMainView(MainController controller, Path gameDirectory) {
        return new MainView(
                new Stage(), controller, 2048, new SystemMemoryInfo(8192, 4096),
                gameDirectory, List.of(new GameLocation("测试实例", gameDirectory)),
                true, "1.21.4", JavaSelectionMode.AUTO, null,
                true, "", LanguageSelectionMode.MANUAL, "zh_cn",
                LanguageFallbackMode.KEY, UiText.DEFAULT_LOCALE,
                (mode, locale) -> {
                }, (mode, locale) -> {
                }, false);
    }
}
