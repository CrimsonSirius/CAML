package org.chs.camlauncher.front.view.download;

import javafx.animation.PauseTransition;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.GenerationGuard;
import org.chs.camlauncher.front.text.ErrorText;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.ViewScope;
import org.chs.camlauncher.front.view.common.ViewSupport;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.download.DownloadsViewModel;
import org.chs.camlauncher.ui.control.CamlTextField;

import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 下载设置页的实例名输入、防抖校验和可用状态。
 */
final class DownloadInstanceNameField {
    private final CamlTextField field;
    private final Label hint = new Label();
    private final PauseTransition debounce = new PauseTransition(Duration.millis(500));
    private final DownloadsViewModel controller;
    private final LaunchSettings launchSettings;
    private final String gameVersion;
    private final BooleanSupplier hasLoaderSelected;
    private final Consumer<Boolean> onAvailabilityChanged;
    private final Runnable onValidationInvalidated;
    private final ViewScope scope = new ViewScope();
    private final VBox input;
    private String lastAutoName;
    private String availableInstanceName = "";
    private boolean initialized;
    private final GenerationGuard checkGuard = new GenerationGuard();
    private AsyncTaskHandle<?> task;

    DownloadInstanceNameField(String initialName, String gameVersion,
                              DownloadsViewModel controller, LaunchSettings launchSettings,
                              BooleanSupplier hasLoaderSelected,
                              Consumer<Boolean> onAvailabilityChanged) {
        this(initialName, gameVersion, controller, launchSettings, hasLoaderSelected,
                onAvailabilityChanged, () -> {
                });
    }

    DownloadInstanceNameField(String initialName, String gameVersion,
                              DownloadsViewModel controller, LaunchSettings launchSettings,
                              BooleanSupplier hasLoaderSelected,
                              Consumer<Boolean> onAvailabilityChanged,
                              Runnable onValidationInvalidated) {
        this.controller = controller;
        this.launchSettings = launchSettings;
        this.gameVersion = gameVersion;
        this.hasLoaderSelected = hasLoaderSelected;
        this.onAvailabilityChanged = onAvailabilityChanged;
        this.onValidationInvalidated = onValidationInvalidated == null
                ? () -> {
                }
                : onValidationInvalidated;
        field = new CamlTextField(initialName);
        field.setMaxWidth(Double.MAX_VALUE);
        hint.getStyleClass().addAll("caml-body-small", "field-hint");
        hint.setWrapText(true);
        hint.setVisible(false);
        hint.setManaged(false);
        input = new VBox(field, hint);
        input.getStyleClass().add("app-download-setup-name");
        HBox.setHgrow(input, Priority.ALWAYS);
        lastAutoName = gameVersion;

        debounce.setOnFinished(event -> checkNow());
        field.textProperty().addListener((observable, oldValue, newValue) ->
                scheduleCheck());
        scope.listen(launchSettings.gameDirectoryProperty(), value -> scheduleCheck());
        scheduleCheck();
        initialized = true;
    }

    VBox input() {
        return input;
    }

    String text() {
        return field.getText();
    }

    String availableName() {
        return availableInstanceName;
    }

    void autoUpdate(String newName) {
        if (field.getText().trim().equals(lastAutoName)) {
            field.setText(newName);
            lastAutoName = newName;
        }
    }

    void scheduleCheck() {
        if (scope.isClosed()) {
            return;
        }
        if (initialized) {
            onValidationInvalidated.run();
        }
        checkGuard.invalidate();
        availableInstanceName = "";
        onAvailabilityChanged.accept(false);
        String name = field.getText().trim();
        if (name.isEmpty()) {
            debounce.stop();
            showHint(UiText.tr("download.setup.nameEmpty"), true);
            return;
        }

        showHint("", false);
        debounce.playFromStart();
    }

    void dispose() {
        debounce.stop();
        checkGuard.invalidate();
        scope.close();
    }

    private void checkNow() {
        if (scope.isClosed()) {
            return;
        }
        String name = field.getText().trim();
        Path gameDirectory = launchSettings.gameDirectory();
        long currentGeneration = checkGuard.current();
        if (name.isEmpty()) {
            showHint(UiText.tr("download.setup.nameEmpty"), true);
            return;
        }
        if (gameDirectory == null) {
            showHint(UiText.tr("download.setup.noGameDirectory"), true);
            return;
        }

        showHint(UiText.tr("download.setup.checkingName"), false);
        if (task != null) {
            task.cancel();
        }
        task = controller.checkInstanceName(gameDirectory, name, check -> {
            if (scope.isClosed()) {
                return;
            }
            if (!checkGuard.isCurrent(currentGeneration)
                    || !name.equals(field.getText().trim())) {
                return;
            }
            if (!check.available()) {
                showHint(ErrorText.translate(check.error()), true);
                return;
            }
            if (hasLoaderSelected.getAsBoolean() && name.equals(gameVersion)) {
                showHint(UiText.tr("download.setup.nameSameAsLoader"), true);
                return;
            }
            availableInstanceName = name;
            onAvailabilityChanged.accept(true);
            showHint(UiText.tr("download.setup.nameAvailable"), false);
        }, message -> {
            if (!checkGuard.isCurrent(currentGeneration)
                    || !name.equals(field.getText().trim())) {
                return;
            }
            showHint(UiText.tr("download.setup.checkNameFailed", message), true);
        });
        scope.track(task);
    }

    private void showHint(String text, boolean error) {
        ViewSupport.showStatus(hint, text, error, text != null && !text.isBlank());
    }
}
