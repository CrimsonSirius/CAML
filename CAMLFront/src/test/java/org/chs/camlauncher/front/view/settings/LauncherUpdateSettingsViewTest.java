package org.chs.camlauncher.front.view.settings;

import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.backend.language.LanguageService;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.chs.camlauncher.language.contract.LanguageSelectionMode;
import org.chs.camlauncher.ui.theme.CamlTheme;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

import static org.chs.camlauncher.front.view.FxTestSupport.addStylesheet;
import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;

class LauncherUpdateSettingsViewTest {

    @TempDir
    Path dataDirectory;

    @BeforeAll
    static void startToolkit() throws Exception {
        FxTestSupport.ensureStarted();
    }

    @BeforeEach
    void useChineseLocale() throws Exception {
        LanguageService languageService = new LanguageService(
                dataDirectory, new SettingsService(dataDirectory));
        languageService.initialize();
        languageService.switchLanguage(LanguageSelectionMode.MANUAL, "zh_cn");
        UiText.initialize(languageService);
    }

    @Test
    void rendersUpdateGroupAndPlaceholderButtons() throws Exception {
        Rendered rendered = onFxThread(() -> {
            LauncherUpdateSettingsView view = new LauncherUpdateSettingsView();
            VBox root = new VBox(view);
            root.setPrefSize(900, 700);
            Scene scene = new Scene(root, 900, 700);
            CamlTheme.install(scene);
            addStylesheet(scene, "/themes/coffee.css");
            addStylesheet(scene, "/styles/app.css");
            root.applyCss();
            root.resize(900, 700);
            root.applyCss();
            root.layout();

            long updateTitles = view.lookupAll(".app-settings-group-title").stream()
                    .filter(node -> node instanceof Label label && "更新".equals(label.getText()))
                    .count();
            Set<String> buttonTexts = view.lookupAll(".caml-button").stream()
                    .filter(Button.class::isInstance)
                    .map(Button.class::cast)
                    .map(Button::getText)
                    .collect(Collectors.toSet());
            return new Rendered(updateTitles, buttonTexts);
        });

        assertEquals("启动器", UiText.tr("settings.section.launcher"));
        assertEquals(1, rendered.updateTitles(), "启动器页应包含“更新”分组");
        assertEquals(Set.of("检查更新", "跳转到官网"), rendered.buttonTexts());
    }

    private record Rendered(long updateTitles, Set<String> buttonTexts) {
    }
}
