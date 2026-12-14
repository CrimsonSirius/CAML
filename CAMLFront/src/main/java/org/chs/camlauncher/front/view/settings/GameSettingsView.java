package org.chs.camlauncher.front.view.settings;

import javafx.animation.PauseTransition;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import org.chs.camlauncher.backend.system.SystemMemoryInfo;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.ViewScope;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.settings.SettingsViewModel;
import org.chs.camlauncher.ui.control.CamlMemorySlider;
import org.chs.camlauncher.ui.control.CamlRadioButton;

import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * 设置页中的“游戏设置”。
 */
public final class GameSettingsView extends VBox {
    private final LaunchSettings launchSettings;
    private final SettingsViewModel viewModel;
    private final IntConsumer onMemoryChanged;
    private final Consumer<Boolean> onVersionIsolationChanged;
    private final JavaSettingsView javaSettings;
    private final CamlMemorySlider memorySlider;
    private final Label memorySummary;
    private final PauseTransition saveDebounce = new PauseTransition(Duration.millis(300));
    private long totalMemoryMb;
    private long availableMemoryMb;
    private int usedMemoryMb;
    private boolean savePending;
    private final ViewScope scope = new ViewScope();

    public GameSettingsView(LaunchSettings launchSettings, IntConsumer onMemoryChanged,
                            Consumer<Boolean> onVersionIsolationChanged,
                            SystemMemoryInfo systemMemory, SettingsViewModel viewModel) {
        this.launchSettings = launchSettings;
        this.viewModel = viewModel;
        this.onMemoryChanged = onMemoryChanged;
        this.onVersionIsolationChanged = onVersionIsolationChanged;
        javaSettings = new JavaSettingsView(launchSettings, viewModel);

        totalMemoryMb = systemMemory.totalMb();
        availableMemoryMb = systemMemory.availableMb();

        int maxMemoryMb = (int) Math.max(1024L, Math.min(Integer.MAX_VALUE, totalMemoryMb));
        int initialMemoryMb = Math.max(512, Math.min(maxMemoryMb, launchSettings.maxMemoryMb()));
        usedMemoryMb = (int) Math.min(Integer.MAX_VALUE,
                Math.max(0, totalMemoryMb - availableMemoryMb));
        memorySlider = new CamlMemorySlider(512, maxMemoryMb, 256, initialMemoryMb, usedMemoryMb);
        memorySlider.setMaxWidth(Double.MAX_VALUE);
        memorySlider.setAccessibleText(UiText.tr("settings.game.memory.accessible"));

        memorySummary = new Label();
        memorySummary.getStyleClass().addAll("caml-body-medium", "app-memory-summary");
        memorySummary.setAlignment(Pos.CENTER);
        memorySummary.setMaxWidth(Double.MAX_VALUE);

        updateMemorySummary(memorySlider.getValue());
        saveDebounce.setOnFinished(event -> {
            savePending = false;
            onMemoryChanged.accept(memorySlider.getValue());
        });
        scope.listen(launchSettings.maxMemoryMbProperty(), newValue -> {
            if (memorySlider.getValue() != newValue.intValue()) {
                memorySlider.setValue(newValue.intValue());
            }
        });
        memorySlider.valueProperty().addListener((observable, oldValue, newValue) -> {
            int memoryMb = newValue.intValue();
            updateMemorySummary(memoryMb);
            savePending = true;
            saveDebounce.playFromStart();
        });

        buildLayout();
    }

    /**
     * 由 500ms 内存监视器在 JavaFX 线程调用。
     */
    public void updateSystemMemory(SystemMemoryInfo systemMemory) {
        if (scope.isClosed()) {
            return;
        }
        totalMemoryMb = systemMemory.totalMb();
        availableMemoryMb = Math.min(totalMemoryMb, systemMemory.availableMb());
        usedMemoryMb = (int) Math.min(Integer.MAX_VALUE,
                Math.max(0, totalMemoryMb - availableMemoryMb));
        memorySlider.setUsedMemoryMb(usedMemoryMb);
        updateMemorySummary(memorySlider.getValue());
    }

    /**
     * 关闭前立即提交仍在防抖窗口内的内存修改。
     */
    public void flushPendingSave() {
        if (scope.isClosed()) {
            return;
        }
        if (savePending) {
            savePending = false;
            saveDebounce.stop();
            onMemoryChanged.accept(launchSettings.maxMemoryMb());
        }
    }

    public JavaSettingsView javaSettings() {
        return javaSettings;
    }

    public void dispose() {
        scope.close();
        saveDebounce.stop();
        javaSettings.dispose();
    }

    private void buildLayout() {
        Label heading = new Label(UiText.tr("settings.game.memory.title"));
        heading.getStyleClass().add("app-settings-group-title");

        Label description = new Label(UiText.tr("settings.game.memory.description"));
        description.getStyleClass().addAll("caml-body-medium", "caml-on-surface-muted");
        description.setWrapText(true);

        Label memoryLabel = new Label(UiText.tr("settings.game.memory.label"));
        memoryLabel.getStyleClass().add("caml-label-medium");
        memoryLabel.setLabelFor(memorySlider);

        VBox memoryBlock = new VBox(memoryLabel, memorySummary, memorySlider);
        memoryBlock.getStyleClass().add("app-memory-block");

        Label hint = new Label(UiText.tr("settings.game.memory.hint"));
        hint.getStyleClass().addAll("caml-body-small", "field-hint");
        hint.setWrapText(true);

        VBox group = new VBox(heading, description, memoryBlock, hint);
        group.getStyleClass().add("app-settings-group");
        group.setMaxWidth(Double.MAX_VALUE);

        Label languageHeading = new Label(UiText.tr("settings.game.language.title"));
        languageHeading.getStyleClass().add("app-settings-group-title");
        Label languageDescription = new Label(
                UiText.tr("settings.game.language.description"));
        languageDescription.getStyleClass().addAll("caml-body-medium", "caml-on-surface-muted");
        languageDescription.setWrapText(true);
        CamlRadioButton languageEnabled = new CamlRadioButton(
                UiText.tr("settings.game.language.enabled"));
        CamlRadioButton languageDisabled = new CamlRadioButton(
                UiText.tr("settings.game.language.disabled"));
        ToggleGroup languageToggle = new ToggleGroup();
        languageEnabled.setToggleGroup(languageToggle);
        languageDisabled.setToggleGroup(languageToggle);
        languageEnabled.setSelected(launchSettings.autoGameLanguage());
        languageDisabled.setSelected(!launchSettings.autoGameLanguage());
        HBox languageModes = new HBox(languageEnabled, languageDisabled);
        languageModes.getStyleClass().add("app-settings-row");
        languageModes.setAlignment(Pos.CENTER_LEFT);
        languageToggle.selectedToggleProperty().addListener((observable, oldValue, selected) -> {
            if (selected == null) {
                return;
            }
            boolean enabled = selected == languageEnabled;
            viewModel.saveAutoGameLanguageAsync(enabled);
        });
        launchSettings.autoGameLanguageProperty().addListener((observable, oldValue, enabled) -> {
            if (enabled && !languageEnabled.isSelected()) {
                languageEnabled.setSelected(true);
            } else if (!enabled && !languageDisabled.isSelected()) {
                languageDisabled.setSelected(true);
            }
        });
        Label languageHint = new Label(UiText.tr("settings.game.language.hint"));
        languageHint.getStyleClass().addAll("caml-body-small", "field-hint");
        languageHint.setWrapText(true);
        VBox languageGroup = new VBox(
                languageHeading, languageDescription, languageModes, languageHint);
        languageGroup.getStyleClass().add("app-settings-group");
        languageGroup.setMaxWidth(Double.MAX_VALUE);

        // 间距、宽度与内边距由 app.css 的 .app-settings-content / .app-settings-group 控制；
        // 内容宽度在 SettingsView 中按滚动视口重新设置。
        setMinWidth(0);
        setMaxWidth(Double.MAX_VALUE);
        getStyleClass().add("app-settings-content");
        getChildren().addAll(
                new VersionIsolationSettingsView(launchSettings, onVersionIsolationChanged),
                languageGroup,
                javaSettings,
                group,
                new JvmArgumentsSettingsView(launchSettings, viewModel)
        );
    }

    private void updateMemorySummary(int value) {
        memorySummary.setText(UiText.tr("settings.game.memory.summary",
                usedMemoryMb, value, availableMemoryMb, totalMemoryMb));
    }

}
