package org.chs.camlauncher.front.view.settings;

import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.backend.language.LanguageService;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.chs.camlauncher.backend.settings.UpdateCheckMode;
import org.chs.camlauncher.backend.update.UpdateCheckResult;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.chs.camlauncher.front.view.common.OverlayController;
import org.chs.camlauncher.backend.language.contract.LanguageSelectionMode;
import org.chs.camlauncher.ui.theme.CamlTheme;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.chs.camlauncher.front.view.FxTestSupport.addStylesheet;
import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
    void rendersUpdateModeAndUpdateGroups() throws Exception {
        AtomicBoolean opened = new AtomicBoolean();
        ViewState state = onFxThread(() -> render(
                UpdateCheckMode.AUTO, mode -> { }, () -> opened.set(true),
                (onChecked, onError) -> { }));

        Set<String> titles = state.titleTexts();
        assertEquals(Set.of("检查更新模式", "更新"), titles);
        assertEquals(Set.of("AUTO", "MANUAL"), state.radioTexts());
        assertEquals(Set.of("检查更新", "跳转到官网"), state.buttonTexts());

        state.openWebsiteButton().fire();
        assertTrue(opened.get(), "官网按钮应触发打开动作");
    }

    @Test
    void modeSelectionIsReported() throws Exception {
        AtomicReference<UpdateCheckMode> selected = new AtomicReference<>();
        ViewState state = onFxThread(() -> render(
                UpdateCheckMode.AUTO, selected::set, () -> { },
                (onChecked, onError) -> { }));

        onFxThread(() -> {
            state.radio("MANUAL").fire();
            return null;
        });
        assertEquals(UpdateCheckMode.MANUAL, selected.get());
    }

    @Test
    void automaticModeChecksOnceOnStartup() throws Exception {
        AtomicInteger checks = new AtomicInteger();
        ViewState state = onFxThread(() -> render(
                UpdateCheckMode.AUTO, mode -> { }, () -> { },
                (onChecked, onError) -> {
                    checks.incrementAndGet();
                    onChecked.accept(new UpdateCheckResult(
                            UpdateCheckResult.Status.UP_TO_DATE, "1.0.0", "1.0.0"));
                }));

        onFxThread(() -> {
            state.view().checkForUpdatesOnStartup();
            state.view().checkForUpdatesOnStartup();
            return null;
        });
        assertEquals(1, checks.get());
    }

    @Test
    void manualModeDoesNotCheckOnStartup() throws Exception {
        AtomicInteger checks = new AtomicInteger();
        ViewState state = onFxThread(() -> render(
                UpdateCheckMode.MANUAL, mode -> { }, () -> { },
                (onChecked, onError) -> checks.incrementAndGet()));

        onFxThread(() -> {
            state.view().checkForUpdatesOnStartup();
            return null;
        });
        assertEquals(0, checks.get());
    }

    @Test
    void failedCheckRemainsOnTheRight() throws Exception {
        ViewState state = onFxThread(() -> render(
                UpdateCheckMode.MANUAL, mode -> { }, () -> { },
                (onChecked, onError) -> onError.accept("network error")));

        onFxThread(() -> {
            state.checkButton().fire();
            return null;
        });
        assertEquals("检查更新失败", state.status().getText());
        assertTrue(state.status().isVisible());
        assertFalse(state.overlay.get() != null, "失败不应显示遮罩卡片");
    }

    @Test
    void newVersionUsesOverlayInsteadOfRightStatus() throws Exception {
        ViewState state = onFxThread(() -> render(
                UpdateCheckMode.MANUAL, mode -> { }, () -> { },
                (onChecked, onError) -> onChecked.accept(new UpdateCheckResult(
                        UpdateCheckResult.Status.UPDATE_AVAILABLE, "1.0.0", "1.1.0"))));

        onFxThread(() -> {
            state.checkButton().fire();
            return null;
        });

        Node overlay = state.overlay.get();
        assertTrue(overlay instanceof VBox, "应显示遮罩卡片");
        assertEquals("", state.status().getText());
        assertFalse(state.status().isVisible());
        assertTrue(overlay.lookupAll(".app-launch-warning-title").stream()
                .anyMatch(node -> node instanceof Label label
                        && "检查到新版本".equals(label.getText())));
        Set<String> buttons = overlay.lookupAll(".app-launch-warning-actions .caml-button").stream()
                .filter(Button.class::isInstance)
                .map(Button.class::cast)
                .map(Button::getText)
                .collect(Collectors.toSet());
        assertEquals(Set.of("关闭", "更新"), buttons);
    }

    @Test
    void upToDateClearsRightStatusAndDoesNotShowOverlay() throws Exception {
        ViewState state = onFxThread(() -> render(
                UpdateCheckMode.MANUAL, mode -> { }, () -> { },
                (onChecked, onError) -> onChecked.accept(new UpdateCheckResult(
                        UpdateCheckResult.Status.UP_TO_DATE, "1.0.0", "1.0.0"))));

        onFxThread(() -> {
            state.checkButton().fire();
            return null;
        });
        assertEquals("", state.status().getText());
        assertFalse(state.status().isVisible());
        assertFalse(state.overlay.get() != null, "已是最新不应显示遮罩卡片");
    }

    private static ViewState render(UpdateCheckMode mode,
                                    java.util.function.Consumer<UpdateCheckMode> onModeChanged,
                                    Runnable openWebsite,
                                    LauncherUpdateSettingsView.UpdateCheckAction checkAction) {
        AtomicReference<Node> overlay = new AtomicReference<>();
        OverlayController overlays = new OverlayController();
        overlays.setListener(entry -> overlay.set(entry == null ? null : entry.content()));
        LauncherUpdateSettingsView view = new LauncherUpdateSettingsView(
                mode, onModeChanged, openWebsite, checkAction, overlays);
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
        return new ViewState(view, root, overlay);
    }

    private record ViewState(LauncherUpdateSettingsView view, VBox root,
                             AtomicReference<Node> overlay) {
        Set<String> titleTexts() {
            return root.lookupAll(".app-settings-group-title").stream()
                    .filter(Label.class::isInstance)
                    .map(Label.class::cast)
                    .map(Label::getText)
                    .collect(Collectors.toSet());
        }

        Set<String> radioTexts() {
            return root.lookupAll(".caml-radio-button").stream()
                    .filter(RadioButton.class::isInstance)
                    .map(RadioButton.class::cast)
                    .map(RadioButton::getText)
                    .collect(Collectors.toSet());
        }

        Set<String> buttonTexts() {
            return root.lookupAll(".caml-button").stream()
                    .filter(Button.class::isInstance)
                    .map(Button.class::cast)
                    .map(Button::getText)
                    .collect(Collectors.toSet());
        }

        RadioButton radio(String text) {
            return root.lookupAll(".caml-radio-button").stream()
                    .filter(RadioButton.class::isInstance)
                    .map(RadioButton.class::cast)
                    .filter(radio -> text.equals(radio.getText()))
                    .findFirst()
                    .orElseThrow();
        }

        Button checkButton() {
            return root.lookupAll(".caml-button").stream()
                    .filter(Button.class::isInstance)
                    .map(Button.class::cast)
                    .filter(button -> "检查更新".equals(button.getText()))
                    .findFirst()
                    .orElseThrow();
        }

        Button openWebsiteButton() {
            return root.lookupAll(".caml-button").stream()
                    .filter(Button.class::isInstance)
                    .map(Button.class::cast)
                    .filter(button -> "跳转到官网".equals(button.getText()))
                    .findFirst()
                    .orElseThrow();
        }

        Label status() {
            return (Label) root.lookup(".app-launcher-update-status");
        }
    }
}
