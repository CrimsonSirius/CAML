package org.chs.camlauncher.front.view.settings;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import org.chs.camlauncher.backend.runtime.model.JavaCandidate;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.front.controller.SettingsController;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.LaunchSettings;
import org.chs.camlauncher.ui.control.CamlComboBox;
import org.chs.camlauncher.ui.control.CamlRadioButton;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 设置页中的“Java”分组：自动选择或手动选择 Java。
 */
public final class JavaSettingsView extends VBox {
    private final LaunchSettings launchSettings;
    private final SettingsController controller;
    private final CamlRadioButton automatic = new CamlRadioButton(UiText.tr("settings.game.java.auto"));
    private final CamlRadioButton manual = new CamlRadioButton(UiText.tr("settings.game.java.manual"));
    private final CamlComboBox<JavaCandidate> javaBox = new CamlComboBox<>();
    private final Label detailLabel = new Label();
    private boolean scanning;
    private boolean updatingMode;

    public JavaSettingsView(LaunchSettings launchSettings, SettingsController controller) {
        this.launchSettings = launchSettings;
        this.controller = controller;

        Label heading = new Label(UiText.tr("settings.game.java.title"));
        heading.getStyleClass().add("app-settings-group-title");

        Label description = new Label(UiText.tr("settings.game.java.description"));
        description.getStyleClass().addAll("caml-body-medium", "caml-on-surface-muted");
        description.setWrapText(true);

        ToggleGroup modeGroup = new ToggleGroup();
        automatic.setToggleGroup(modeGroup);
        manual.setToggleGroup(modeGroup);
        automatic.setSelected(launchSettings.javaSelectionMode() != JavaSelectionMode.MANUAL);
        manual.setSelected(launchSettings.javaSelectionMode() == JavaSelectionMode.MANUAL);
        HBox modeRow = new HBox(automatic, manual);
        modeRow.getStyleClass().add("app-settings-row");
        modeRow.setAlignment(Pos.CENTER_LEFT);

        javaBox.setMaxWidth(Double.MAX_VALUE);
        javaBox.setPromptText(UiText.tr("settings.game.java.scanning"));
        javaBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(JavaCandidate candidate) {
                return candidate == null ? "" : candidate.executable().toString();
            }

            @Override
            public JavaCandidate fromString(String value) {
                if (value == null) {
                    return null;
                }
                return javaBox.getItems().stream()
                        .filter(candidate -> candidate.executable().toString().equals(value))
                        .findFirst()
                        .orElse(null);
            }
        });
        javaBox.getSelectionModel().selectedItemProperty().addListener((observable, oldValue, candidate) -> {
            if (candidate == null) {
                updateDetail();
                return;
            }
            launchSettings.setSelectedJavaPath(candidate.executable());
            updateDetail();
            if (manual.isSelected()) {
                saveSelection();
            }
        });

        detailLabel.getStyleClass().addAll("caml-body-small", "field-hint");
        detailLabel.setWrapText(true);

        VBox manualBlock = new VBox(javaBox, detailLabel);
        manualBlock.getStyleClass().add("app-settings-sublock");
        manualBlock.setMaxWidth(Double.MAX_VALUE);

        modeGroup.selectedToggleProperty().addListener((observable, oldValue, selected) -> {
            if (updatingMode || selected == null) {
                return;
            }
            applyMode(selected == manual, true);
        });

        setMaxWidth(Double.MAX_VALUE);
        getStyleClass().add("app-settings-group");
        getChildren().addAll(heading, description, modeRow, manualBlock);

        applyMode(launchSettings.javaSelectionMode() == JavaSelectionMode.MANUAL, false);
        scanJava();
    }

    private static JavaCandidate findByPath(List<JavaCandidate> candidates, Path path) {
        if (path == null) {
            return null;
        }
        return candidates.stream()
                .filter(candidate -> samePath(candidate.executable(), path))
                .findFirst()
                .orElse(null);
    }

    private static boolean samePath(Path left, Path right) {
        return left != null && right != null
                && left.toAbsolutePath().normalize().equals(right.toAbsolutePath().normalize());
    }

    private static void sortCandidates(List<JavaCandidate> candidates) {
        candidates.sort(Comparator
                .comparing(JavaCandidate::available).reversed()
                .thenComparing(Comparator.comparingInt(JavaCandidate::majorVersion).reversed())
                .thenComparing(candidate -> candidate.executable().toString()));
    }

    private void scanJava() {
        if (scanning) {
            return;
        }
        scanning = true;
        javaBox.setPromptText(UiText.tr("settings.game.java.scanning"));
        detailLabel.setText(UiText.tr("settings.game.java.scanningAll"));
        detailLabel.getStyleClass().remove("field-hint-error");
        controller.scanJavaCandidates(this::applyCandidates, message -> {
            scanning = false;
            javaBox.setPromptText(UiText.tr("settings.game.java.scanFailedPrompt"));
            detailLabel.setText(UiText.tr("settings.game.java.scanFailed", message));
            detailLabel.getStyleClass().remove("field-hint");
            detailLabel.getStyleClass().add("field-hint-error");
        });
    }

    private void applyCandidates(List<JavaCandidate> candidates) {
        scanning = false;
        Path desired = launchSettings.selectedJavaPath();
        List<JavaCandidate> sorted = new ArrayList<>(candidates.stream()
                .filter(candidate -> !candidate.disabled())
                .toList());
        sortCandidates(sorted);

        javaBox.getItems().setAll(sorted);
        javaBox.refreshDisplay();

        JavaCandidate selected = findByPath(sorted, desired);
        if (manual.isSelected()) {
            if (selected == null) {
                selected = sorted.stream()
                        .filter(JavaCandidate::available)
                        .findFirst()
                        .orElse(null);
            }
            if (selected != null) {
                javaBox.setValue(selected);
                launchSettings.setSelectedJavaPath(selected.executable());
                saveSelection();
            } else {
                javaBox.setValue(null);
                javaBox.setPromptText(sorted.isEmpty()
                        ? UiText.tr("settings.game.java.noneFound")
                        : UiText.tr("settings.game.java.select"));
                javaBox.refreshDisplay();
            }
        } else {
            javaBox.setValue(null);
            javaBox.setPromptText(UiText.tr("settings.game.java.autoSelected"));
            javaBox.refreshDisplay();
        }
        javaBox.setDisable(!manual.isSelected());
        updateDetail();
    }

    public void setCandidates(List<JavaCandidate> candidates) {
        applyCandidates(candidates);
    }

    private void applyMode(boolean manualMode, boolean persist) {
        launchSettings.setJavaSelectionMode(
                manualMode ? JavaSelectionMode.MANUAL : JavaSelectionMode.AUTO);
        javaBox.setDisable(!manualMode);
        if (manualMode) {
            if (javaBox.getValue() == null) {
                JavaCandidate saved = findByPath(javaBox.getItems(), launchSettings.selectedJavaPath());
                if (saved == null) {
                    saved = javaBox.getItems().stream()
                            .filter(JavaCandidate::available)
                            .findFirst()
                            .orElse(null);
                }
                if (saved != null) {
                    javaBox.setValue(saved);
                    launchSettings.setSelectedJavaPath(saved.executable());
                }
            }
        } else {
            javaBox.setValue(null);
            javaBox.setPromptText(UiText.tr("settings.game.java.autoSelected"));
            javaBox.refreshDisplay();
        }
        updateDetail();
        if (persist) {
            saveSelection();
        }
    }

    private void saveSelection() {
        controller.saveJavaSelectionAsync(
                launchSettings.javaSelectionMode(),
                launchSettings.selectedJavaPath()
        );
    }

    private void updateDetail() {
        JavaCandidate selected = javaBox.getValue();
        detailLabel.getStyleClass().removeAll("field-hint", "field-hint-error", "app-java-detail");
        detailLabel.getStyleClass().add("app-java-detail");
        if (!manual.isSelected()) {
            detailLabel.setText(UiText.tr("settings.game.java.autoHint"));
            return;
        }
        if (selected == null) {
            detailLabel.setText(UiText.tr("settings.game.java.select"));
            return;
        }
        if (!selected.available() || selected.disabled()) {
            detailLabel.setText(UiText.tr("settings.game.java.unavailable", selected.executable()));
            detailLabel.getStyleClass().add("field-hint-error");
            return;
        }
        detailLabel.setText(UiText.tr("settings.game.java.detail",
                selected.version(),
                selected.vendor(),
                selected.architecture(),
                selected.bits(),
                UiText.tr(selected.jdk() ? "settings.game.java.jdk" : "settings.game.java.jre")
        ));
        detailLabel.getStyleClass().add("field-hint");
    }
}
