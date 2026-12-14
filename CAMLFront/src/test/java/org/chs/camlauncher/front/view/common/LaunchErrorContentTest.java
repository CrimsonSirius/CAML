package org.chs.camlauncher.front.view.common;

import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.backend.language.LanguageService;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LaunchErrorContentTest {
    @TempDir
    Path dataDirectory;

    @BeforeAll
    static void startToolkit() throws Exception {
        FxTestSupport.ensureStarted();
    }

    @Test
    void offersRetryAndCloseActions() throws Exception {
        SettingsService settings = new SettingsService(dataDirectory);
        LanguageService language = new LanguageService(dataDirectory, settings);
        language.initialize();
        UiText.initialize(language);
        AtomicBoolean retried = new AtomicBoolean();
        AtomicBoolean closed = new AtomicBoolean();

        Node content = onFxThread(() -> LaunchErrorContent.create(
                "boom", () -> retried.set(true), () -> closed.set(true)));

        VBox dialog = (VBox) content;
        HBox actions = (HBox) dialog.getChildren().getLast();
        Button retry = (Button) actions.getChildren().get(0);
        Button close = (Button) actions.getChildren().get(1);
        assertEquals(UiText.tr("common.retry"), retry.getText());
        assertEquals(UiText.tr("common.close"), close.getText());

        retry.fire();
        assertTrue(retried.get());
        assertFalse(closed.get());
        close.fire();
        assertTrue(closed.get());
    }
}
