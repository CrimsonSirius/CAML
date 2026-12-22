package org.chs.camlauncher.front.view.instance;

import javafx.beans.binding.DoubleBinding;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import org.chs.camlauncher.backend.instance.content.InstanceDetails;
import org.chs.camlauncher.backend.instance.content.InstanceMod;
import org.chs.camlauncher.backend.instance.content.InstanceModUpdate;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.front.viewmodel.home.HomeViewModel;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.text.ErrorText;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.PageLifecycle;
import org.chs.camlauncher.front.view.common.ViewScope;
import org.chs.camlauncher.front.view.common.ViewSupport;
import org.chs.camlauncher.front.viewmodel.download.ContentInstallTarget;
import org.chs.camlauncher.front.viewmodel.download.ModUpdateRequest;
import org.chs.camlauncher.ui.control.CamlButton;
import org.chs.camlauncher.ui.theme.CamlMetricsScope;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.*;

/**
 * 实例 Mod 管理页：显示实例 mods 列表并打开实例数据目录。
 */
public final class ManageInstancesView extends VBox implements PageLifecycle {
    private final HomeViewModel controller;
    private final Path gameDirectory;
    private final String instanceId;
    private final Label instanceLabel = new Label();
    private final Label pathLabel = new Label();
    private final Label statusLabel = ViewSupport.hintLabel();
    private final Label modsHeading = new Label(UiText.tr("instances.manage.manageMods"));
    private final VBox modsList = new VBox();
    private final ScrollPane modsScroll = new ScrollPane(modsList);
    private final CamlButton openFolderButton =
            CamlButton.outlined(UiText.tr("instances.manage.openModsFolder"));
    private final List<AsyncTaskHandle<byte[]>> iconTasks = new ArrayList<>();
    private final Map<String, ModRow> modRows = new LinkedHashMap<>();
    private final Map<DownloadTask, UpdateObservation> updateObservations = new IdentityHashMap<>();
    private final ViewScope scope = new ViewScope();
    private final CamlMetricsScope metricsScope;
    private AsyncTaskHandle<InstanceDetails> detailsTask;
    private AsyncTaskHandle<?> updateTask;
    private ContentInstallTarget currentTarget;
    private int loadGeneration;
    private int lastModCount;

    public ManageInstancesView(HomeViewModel controller, Path gameDirectory, String instanceId) {
        this.controller = controller;
        this.gameDirectory = gameDirectory;
        this.instanceId = instanceId;

        getStyleClass().add("app-instance-picker");
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        metricsScope = new CamlMetricsScope(this, this::requestLayout);

        Label title = new Label(UiText.tr("instances.manage.mods.pageTitle"));
        title.getStyleClass().add("caml-headline-small");

        instanceLabel.getStyleClass().addAll("caml-body-medium", "caml-on-surface-muted");
        pathLabel.getStyleClass().addAll("caml-body-small", "caml-on-surface-muted");
        pathLabel.setWrapText(true);

        VBox titles = new VBox(title, instanceLabel, pathLabel);
        titles.getStyleClass().add("app-instance-picker-titles");
        HBox header = new HBox(titles);
        header.getStyleClass().add("app-instance-picker-header");
        header.setAlignment(Pos.CENTER_LEFT);

        modsHeading.getStyleClass().add("caml-title-small");

        openFolderButton.setDisable(true);
        openFolderButton.setOnAction(event -> openFolder());
        HBox toolbar = new HBox(openFolderButton);
        toolbar.getStyleClass().add("app-instance-manage-toolbar");
        toolbar.setAlignment(Pos.CENTER_LEFT);

        modsList.getStyleClass().add("app-instance-mod-list");
        modsList.setMaxWidth(Double.MAX_VALUE);
        modsScroll.setFitToWidth(true);
        modsScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        modsScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        modsScroll.getStyleClass().add("app-instance-scroll");
        VBox.setVgrow(modsScroll, Priority.ALWAYS);

        getChildren().addAll(header, statusLabel, toolbar, modsHeading, modsScroll);
        loadInstance();
    }

    private static void updateModToggleText(ToggleButton button, boolean enabled) {
        button.setText(UiText.tr(enabled
                ? "instances.manage.mods.enabled"
                : "instances.manage.mods.disabled"));
    }

    private static String versionText(InstanceModUpdate update) {
        String current = ViewSupport.versionLabel(update.currentVersion());
        String latest = ViewSupport.versionLabel(update.latestVersion());
        return update.updateAvailable() && !current.equals(latest)
                ? current + " → " + latest
                : current;
    }

    private static String initialOf(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "?";
        }
        return fileName.substring(0, 1).toUpperCase(Locale.ROOT);
    }

    private void applyModIcon(StackPane frame, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return;
        }
        double decodeSize = metricsScope.size(36);
        Image image = new Image(new ByteArrayInputStream(bytes), decodeSize, decodeSize, true, true);
        if (image.isError() || image.getWidth() <= 0) {
            return;
        }
        ImageView view = new ImageView(image);
        DoubleBinding size = metricsScope.scaleProperty().multiply(36);
        view.fitWidthProperty().bind(size);
        view.fitHeightProperty().bind(size);
        view.setPreserveRatio(true);
        view.setSmooth(true);
        frame.getChildren().setAll(view);
    }

    private void bindSquare(Region region, double designPx) {
        DoubleBinding size = metricsScope.scaleProperty().multiply(designPx);
        region.minWidthProperty().bind(size);
        region.minHeightProperty().bind(size);
        region.prefWidthProperty().bind(size);
        region.prefHeightProperty().bind(size);
        region.maxWidthProperty().bind(size);
        region.maxHeightProperty().bind(size);
    }

    private void loadInstance() {
        if (detailsTask != null) {
            detailsTask.cancel();
            detailsTask = null;
        }
        if (updateTask != null) {
            updateTask.cancel();
            updateTask = null;
        }
        if (scope.isClosed()) {
            return;
        }
        int generation = ++loadGeneration;
        if (gameDirectory == null) {
            setStatus(UiText.tr("instances.manage.noGameDirectory"), true);
            return;
        }
        if (instanceId == null || instanceId.isBlank()) {
            setStatus(UiText.tr("instances.manage.noInstance"), true);
            return;
        }

        currentTarget = null;
        openFolderButton.setDisable(true);
        instanceLabel.setText(UiText.tr("instances.manage.instance", instanceId));
        setContentVisible(true);
        setStatus(UiText.tr("instances.manage.mods.scanning"), false);
        long updateGeneration = controller.modUpdateGeneration(gameDirectory, instanceId);
        detailsTask = controller.inspectInstance(gameDirectory, instanceId,
                details -> {
                    if (scope.isClosed() || generation != loadGeneration) {
                        return;
                    }
                    detailsTask = null;
                    if (reloadIfUpdateCompleted(updateGeneration)) {
                        return;
                    }
                    applyDetails(details, generation, updateGeneration);
                },
                message -> {
                    if (scope.isClosed() || generation != loadGeneration) {
                        return;
                    }
                    detailsTask = null;
                    if (reloadIfUpdateCompleted(updateGeneration)) {
                        return;
                    }
                    setStatus(UiText.tr("instances.manage.mods.scanFailed", message), true);
                });
        scope.track(detailsTask);
    }

    private boolean reloadIfUpdateCompleted(long updateGeneration) {
        if (controller.modUpdateGeneration(gameDirectory, instanceId) != updateGeneration) {
            loadInstance();
            return true;
        }
        return false;
    }

    private void applyDetails(InstanceDetails details, int generation,
                              long updateGeneration) {
        if (scope.isClosed() || generation != loadGeneration) {
            return;
        }
        detailsTask = null;
        ContentInstallTarget target = resolveInstallTarget(details);
        if (details == null) {
            currentTarget = null;
            detachUpdateListeners();
            cancelIconTasks();
            modRows.clear();
            modsList.getChildren().clear();
            openFolderButton.setDisable(true);
            setStatus(UiText.tr("instances.manage.mods.scanFailed",
                    UiText.tr("error.unknown")), true);
            return;
        }
        instanceLabel.setText(UiText.tr("instances.manage.instance", details.instanceId()));
        pathLabel.setText(UiText.tr("instances.manage.folder", details.gameDataDirectory()));
        if (target == null) {
            currentTarget = null;
            detachUpdateListeners();
            cancelIconTasks();
            modRows.clear();
            modsList.getChildren().clear();
            lastModCount = details.modCount();
            openFolderButton.setDisable(true);
            setContentVisible(true);
            setStatus(UiText.tr("instances.manage.mods.scanFailed",
                    UiText.tr("error.unknown")), true);
            return;
        }
        currentTarget = target;
        openFolderButton.setDisable(false);
        populateMods(details, target, generation);
        if (scope.isClosed() || generation != loadGeneration) {
            return;
        }
        restoreActiveUpdates(target, generation, updateGeneration);
        if (scope.isClosed() || generation != loadGeneration) {
            return;
        }
        loadUpdates(generation, target, updateGeneration);
    }

    private ContentInstallTarget resolveInstallTarget(InstanceDetails details) {
        if (details == null || gameDirectory == null || instanceId == null) {
            return null;
        }
        String expectedInstance = instanceId.trim();
        if (expectedInstance.isBlank() || details.instanceId() == null
                || !details.instanceId().equals(expectedInstance)) {
            return null;
        }
        Path root = gameDirectory.toAbsolutePath().normalize();
        Path expectedVersion = root.resolve("versions").resolve(expectedInstance).normalize();
        Path versionDirectory = details.versionDirectory() == null
                ? null
                : details.versionDirectory().toAbsolutePath().normalize();
        Path dataDirectory = details.gameDataDirectory() == null
                ? null
                : details.gameDataDirectory().toAbsolutePath().normalize();
        Path modsDirectory = details.modsDirectory() == null
                ? null
                : details.modsDirectory().toAbsolutePath().normalize();
        if (!expectedVersion.equals(versionDirectory) || dataDirectory == null
                || !(dataDirectory.equals(root) || dataDirectory.equals(expectedVersion))) {
            return null;
        }
        if (modsDirectory == null
                || !modsDirectory.equals(dataDirectory.resolve("mods").normalize())) {
            return null;
        }
        VersionIsolationMode mode = dataDirectory.equals(root)
                ? VersionIsolationMode.NONE
                : VersionIsolationMode.FULL;
        return new ContentInstallTarget(root, expectedInstance, mode);
    }

    private void populateMods(InstanceDetails details, ContentInstallTarget target,
                              int generation) {
        detachUpdateListeners();
        cancelIconTasks();
        modRows.clear();
        modsList.getChildren().clear();
        lastModCount = details.modCount();
        if (details.mods().isEmpty()) {
            setContentVisible(false);
            return;
        }
        setContentVisible(true);

        for (InstanceMod mod : details.mods()) {
            StackPane iconFrame = new StackPane();
            iconFrame.getStyleClass().add("app-mod-icon-frame");
            bindSquare(iconFrame, 36);

            Label initial = new Label(initialOf(mod.fileName()));
            initial.getStyleClass().add("app-mod-icon-text");
            initial.setStyle("-fx-font-size: 1.05em;");
            StackPane placeholder = new StackPane(initial);
            placeholder.getStyleClass().add("app-mod-icon-placeholder");
            bindSquare(placeholder, 36);
            iconFrame.getChildren().add(placeholder);

            AsyncTaskHandle<byte[]> iconTask = controller.loadInstanceModIcon(
                    target, mod.fileName(),
                    bytes -> {
                        if (!scope.isClosed() && generation == loadGeneration) {
                            applyModIcon(iconFrame, bytes);
                        }
                    },
                    ignored -> {
                    });
            if (iconTask != null) {
                iconTasks.add(iconTask);
            }

            Label name = new Label(mod.fileName());
            name.getStyleClass().add("caml-body-medium");
            name.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(name, Priority.ALWAYS);

            Label version = new Label(ViewSupport.versionLabel(mod.version()));
            version.getStyleClass().add("app-instance-mod-version");
            version.setMinWidth(Region.USE_PREF_SIZE);

            HBox title = new HBox(name, version);
            title.getStyleClass().add("app-instance-mod-title-row");
            title.setAlignment(Pos.CENTER_LEFT);
            title.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(name, Priority.ALWAYS);

            Label size = new Label(ViewSupport.formatBytes(mod.sizeBytes()));
            size.getStyleClass().addAll("caml-body-small", "caml-on-surface-muted");

            CamlButton update = CamlButton.filled(UiText.tr("instances.manage.mods.update"));
            update.getStyleClass().add("app-instance-mod-update");
            update.setDisable(true);

            boolean[] enabledState = {mod.enabled()};
            ModRow modRow = new ModRow(mod, version, update, target);
            ToggleButton state = new ToggleButton();
            state.getStyleClass().add("app-instance-mod-toggle");
            state.setSelected(!enabledState[0]);
            updateModToggleText(state, enabledState[0]);
            state.setOnAction(event -> toggleMod(state, modRow, enabledState));

            modRows.put(mod.fileName(), modRow);

            HBox row = new HBox(iconFrame, title, size, update, state);
            row.getStyleClass().add("app-instance-mod-row");
            row.setAlignment(Pos.CENTER_LEFT);
            HBox.setHgrow(title, Priority.ALWAYS);
            modsList.getChildren().add(row);
        }
        setStatus(UiText.tr("instances.manage.mods.count", lastModCount), false);
    }

    private void restoreActiveUpdates(ContentInstallTarget target, int generation,
                                      long updateGeneration) {
        if (scope.isClosed() || generation != loadGeneration || target == null) {
            return;
        }
        for (ModRow row : new ArrayList<>(modRows.values())) {
            if (scope.isClosed() || generation != loadGeneration || !isCurrentRow(row)) {
                return;
            }
            DownloadTask active = controller.activeModUpdate(
                    target, row.mod().fileName()).orElse(null);
            if (active != null) {
                observeUpdate(row, active);
                if (!scope.isClosed() && generation == loadGeneration && isCurrentRow(row)
                        && row.activeTask() == active && !active.isTerminal()) {
                    setStatus(UiText.tr("instances.manage.mods.updating",
                            row.mod().fileName()), false);
                }
            }
        }
        if (!scope.isClosed() && generation == loadGeneration
                && controller.modUpdateGeneration(gameDirectory, instanceId)
                != updateGeneration) {
            loadInstance();
        }
    }

    private void loadUpdates(int generation, ContentInstallTarget target,
                             long updateGeneration) {
        if (scope.isClosed() || generation != loadGeneration || modRows.isEmpty()
                || target == null) {
            return;
        }
        if (controller.modUpdateGeneration(gameDirectory, instanceId) != updateGeneration) {
            loadInstance();
            return;
        }
        if (updateTask != null) {
            updateTask.cancel();
            updateTask = null;
        }
        updateTask = controller.checkInstanceModUpdates(target,
                updates -> {
                    if (scope.isClosed() || generation != loadGeneration) {
                        return;
                    }
                    updateTask = null;
                    if (controller.modUpdateGeneration(gameDirectory, instanceId)
                            != updateGeneration) {
                        loadInstance();
                        return;
                    }
                    applyUpdates(updates, generation, target, updateGeneration);
                },
                message -> {
                    if (scope.isClosed() || generation != loadGeneration) {
                        return;
                    }
                    updateTask = null;
                    if (controller.modUpdateGeneration(gameDirectory, instanceId)
                            != updateGeneration) {
                        loadInstance();
                        return;
                    }
                    setStatus(UiText.tr("instances.manage.mods.updateFailed", message), true);
                });
        scope.track(updateTask);
    }

    private void applyUpdates(List<InstanceModUpdate> updates, int generation,
                              ContentInstallTarget target, long updateGeneration) {
        if (scope.isClosed() || generation != loadGeneration) {
            return;
        }
        Map<String, InstanceModUpdate> byFile = new LinkedHashMap<>();
        for (InstanceModUpdate update : updates) {
            byFile.put(update.fileName(), update);
        }
        boolean hasAvailableUpdate = false;
        for (ModRow row : new ArrayList<>(modRows.values())) {
            if (scope.isClosed() || generation != loadGeneration) {
                return;
            }
            if (!isCurrentRow(row)) {
                continue;
            }
            InstanceModUpdate update = byFile.get(row.mod().fileName());
            row.update(update);
            if (update == null) {
                row.updateButton().setOnAction(null);
                refreshUpdateRow(row);
                continue;
            }
            row.versionLabel().setText(versionText(update));
            row.versionLabel().getStyleClass().remove("app-instance-mod-version-update");
            if (update.updateAvailable()) {
                row.versionLabel().getStyleClass().add("app-instance-mod-version-update");
            }
            ModUpdateRequest request = buildUpdateRequest(row);
            if (request == null) {
                row.updateButton().setOnAction(null);
                refreshUpdateRow(row);
                continue;
            }
            hasAvailableUpdate = true;
            row.updateButton().setOnAction(event -> updateMod(row));
            DownloadTask active = controller.activeModUpdate(
                    target, row.mod().fileName()).orElse(null);
            if (active != null) {
                observeUpdate(row, active);
                if (!scope.isClosed() && generation == loadGeneration && isCurrentRow(row)
                        && row.activeTask() == active && !active.isTerminal()) {
                    setStatus(UiText.tr("instances.manage.mods.updating",
                            row.mod().fileName()), false);
                }
            } else {
                refreshUpdateRow(row);
            }
            if (scope.isClosed() || generation != loadGeneration) {
                return;
            }
            if (controller.modUpdateGeneration(gameDirectory, instanceId)
                    != updateGeneration) {
                loadInstance();
                return;
            }
        }
        if (scope.isClosed() || generation != loadGeneration) {
            return;
        }
        if (controller.modUpdateGeneration(gameDirectory, instanceId)
                != updateGeneration) {
            loadInstance();
            return;
        }
        if (!controller.hasModUpdateBinding() && hasAvailableUpdate) {
            setStatus(UiText.tr("instances.manage.mods.updateFailed",
                    UiText.tr("error.unknown")), true);
        }
    }

    private void updateMod(ModRow row) {
        if (scope.isClosed() || !isCurrentRow(row)) {
            return;
        }
        if (row.activeTask() != null) {
            refreshUpdateRow(row);
            return;
        }
        ModUpdateRequest request = buildUpdateRequest(row);
        if (request == null) {
            refreshUpdateRow(row);
            return;
        }
        if (!controller.hasModUpdateBinding()) {
            refreshUpdateRow(row);
            setStatus(UiText.tr("instances.manage.mods.updateFailed",
                    UiText.tr("error.unknown")), true);
            return;
        }
        DownloadTask task;
        try {
            task = controller.startModUpdate(request);
        } catch (RuntimeException error) {
            refreshUpdateRow(row);
            if (!scope.isClosed() && isCurrentRow(row)) {
                setStatus(UiText.tr("instances.manage.mods.updateFailed",
                        ErrorText.translate(error)), true);
            }
            return;
        }
        if (task == null) {
            refreshUpdateRow(row);
            return;
        }
        if (scope.isClosed() || !isCurrentRow(row)) {
            return;
        }
        setStatus(UiText.tr("instances.manage.mods.updating", row.mod().fileName()), false);
        observeUpdate(row, task);
    }

    private void observeUpdate(ModRow row, DownloadTask task) {
        if (scope.isClosed() || task == null || !isCurrentRow(row)) {
            return;
        }
        UpdateObservation existing = updateObservations.get(task);
        if (existing != null && existing.row == row && row.activeTask() == task) {
            if (task.isTerminal()) {
                handleUpdateTerminal(row, task);
            } else {
                refreshUpdateRow(row);
            }
            return;
        }
        DownloadTask previous = row.activeTask();
        if (previous != null && previous != task) {
            detachObservation(previous, row);
        }
        if (existing != null) {
            detachObservation(task, existing.row);
        }
        row.activeTask(task);
        Runnable listener = () -> handleUpdateTerminal(row, task);
        updateObservations.put(task, new UpdateObservation(row, listener));
        task.addListener(listener);
        if (task.isTerminal()) {
            handleUpdateTerminal(row, task);
        } else {
            refreshUpdateRow(row);
        }
    }

    private void handleUpdateTerminal(ModRow row, DownloadTask task) {
        if (row == null || task == null || row.activeTask() != task) {
            return;
        }
        detachObservation(task, row);
        if (scope.isClosed() || !isCurrentRow(row)) {
            return;
        }
        DownloadTaskState state = task.state();
        if (state == DownloadTaskState.SUCCEEDED) {
            loadInstance();
        } else if (state == DownloadTaskState.FAILED) {
            String message = task.snapshot().failureMessage();
            if (message == null || message.isBlank()) {
                message = UiText.tr("error.unknown");
            }
            setStatus(UiText.tr("instances.manage.mods.updateFailed", message), true);
            refreshUpdateRow(row);
        } else if (state == DownloadTaskState.CANCELLED) {
            setStatus(UiText.tr("download.progress.cancelledHint"), false);
            refreshUpdateRow(row);
        } else {
            refreshUpdateRow(row);
        }
    }

    private void refreshUpdateRow(ModRow row) {
        if (scope.isClosed() || !isCurrentRow(row)) {
            return;
        }
        boolean eligible = controller.hasModUpdateBinding()
                && row.target() != null
                && row.update() != null
                && row.update().updateAvailable()
                && row.update().latestFile() != null
                && row.mod().fileName() != null
                && row.mod().fileName().equals(row.update().fileName())
                && row.update().latestFile().fileName() != null
                && !row.update().latestFile().fileName().isBlank();
        row.updateButton().setDisable(!eligible || row.activeTask() != null);
    }

    private ModUpdateRequest buildUpdateRequest(ModRow row) {
        if (row == null || !isCurrentRow(row) || row.target() == null
                || row.update() == null) {
            return null;
        }
        InstanceModUpdate update = row.update();
        ModFile latestFile = update.latestFile();
        String currentFileName = row.mod().fileName();
        if (currentFileName == null || currentFileName.isBlank()
                || !currentFileName.equals(update.fileName())
                || !update.updateAvailable()
                || latestFile == null
                || latestFile.fileName() == null || latestFile.fileName().isBlank()) {
            return null;
        }
        return new ModUpdateRequest(row.target(), currentFileName, latestFile);
    }

    private void detachUpdateListeners() {
        for (Map.Entry<DownloadTask, UpdateObservation> entry
                : new ArrayList<>(updateObservations.entrySet())) {
            entry.getKey().removeListener(entry.getValue().listener);
        }
        updateObservations.clear();
        for (ModRow row : modRows.values()) {
            row.activeTask(null);
        }
    }

    private void detachObservation(DownloadTask task, ModRow row) {
        UpdateObservation observation = updateObservations.get(task);
        if (observation != null && observation.row == row) {
            updateObservations.remove(task);
            task.removeListener(observation.listener);
        }
        if (row != null && row.activeTask() == task) {
            row.activeTask(null);
        }
    }

    private boolean isCurrentRow(ModRow row) {
        return row != null && modRows.get(row.mod().fileName()) == row;
    }

    private void openFolder() {
        ContentInstallTarget target = currentTarget;
        if (scope.isClosed() || target == null) {
            return;
        }
        openFolderButton.setDisable(true);
        if (scope.isClosed() || currentTarget != target) {
            return;
        }
        if (lastModCount > 0) {
            setStatus(UiText.tr("instances.manage.openContentFolder.opening"), false);
        }
        scope.track(controller.openInstanceContentFolder(target, "mods",
                () -> {
                    if (!scope.isClosed() && currentTarget == target) {
                        openFolderButton.setDisable(false);
                        if (!scope.isClosed() && currentTarget == target && lastModCount > 0) {
                            setStatus(UiText.tr("instances.manage.mods.count", lastModCount), false);
                        }
                    }
                },
                message -> {
                    if (!scope.isClosed() && currentTarget == target) {
                        openFolderButton.setDisable(false);
                        if (!scope.isClosed() && currentTarget == target) {
                            setStatus(UiText.tr(
                                    "instances.manage.openContentFolder.failed", message), true);
                        }
                    }
                }));
    }

    private void toggleMod(ToggleButton button, ModRow row, boolean[] enabledState) {
        if (scope.isClosed() || !isCurrentRow(row) || row.target() == null) {
            return;
        }
        boolean targetDisabled = button.isSelected();
        button.setDisable(true);
        if (scope.isClosed() || !isCurrentRow(row)) {
            return;
        }
        scope.track(controller.setModDisabled(row.target(), row.mod().fileName(), targetDisabled,
                () -> {
                    if (scope.isClosed() || !isCurrentRow(row)) {
                        return;
                    }
                    enabledState[0] = !targetDisabled;
                    button.setSelected(!enabledState[0]);
                    updateModToggleText(button, enabledState[0]);
                    button.setDisable(false);
                },
                message -> {
                    if (scope.isClosed() || !isCurrentRow(row)) {
                        return;
                    }
                    button.setSelected(!enabledState[0]);
                    updateModToggleText(button, enabledState[0]);
                    button.setDisable(false);
                    if (!scope.isClosed() && isCurrentRow(row)) {
                        setStatus(UiText.tr("instances.manage.mods.toggleFailed", message), true);
                    }
                }));
    }

    private void setStatus(String text, boolean error) {
        ViewSupport.showStatus(statusLabel, text, error, true);
    }

    private void setContentVisible(boolean visible) {
        modsHeading.setVisible(visible);
        modsHeading.setManaged(visible);
        modsScroll.setVisible(visible);
        modsScroll.setManaged(visible);
        statusLabel.setVisible(visible);
        statusLabel.setManaged(visible);
    }

    private void cancelIconTasks() {
        for (AsyncTaskHandle<byte[]> task : iconTasks) {
            task.cancel();
        }
        iconTasks.clear();
    }

    @Override
    public void dispose() {
        detachUpdateListeners();
        scope.close();
        cancelIconTasks();
        loadGeneration++;
        detailsTask = null;
        updateTask = null;
        currentTarget = null;
        modRows.clear();
    }

    private static final class ModRow {
        private final InstanceMod mod;
        private final Label versionLabel;
        private final CamlButton updateButton;
        private final ContentInstallTarget target;
        private InstanceModUpdate update;
        private DownloadTask activeTask;

        private ModRow(InstanceMod mod, Label versionLabel, CamlButton updateButton,
                       ContentInstallTarget target) {
            this.mod = mod;
            this.versionLabel = versionLabel;
            this.updateButton = updateButton;
            this.target = target;
        }

        private InstanceMod mod() {
            return mod;
        }

        private Label versionLabel() {
            return versionLabel;
        }

        private CamlButton updateButton() {
            return updateButton;
        }

        private ContentInstallTarget target() {
            return target;
        }

        private InstanceModUpdate update() {
            return update;
        }

        private void update(InstanceModUpdate update) {
            this.update = update;
        }

        private DownloadTask activeTask() {
            return activeTask;
        }

        private void activeTask(DownloadTask activeTask) {
            this.activeTask = activeTask;
        }
    }

    private static final class UpdateObservation {
        private final ModRow row;
        private final Runnable listener;

        private UpdateObservation(ModRow row, Runnable listener) {
            this.row = row;
            this.listener = listener;
        }
    }
}
