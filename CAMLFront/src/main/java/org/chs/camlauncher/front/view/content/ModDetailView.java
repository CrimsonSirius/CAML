package org.chs.camlauncher.front.view.content;

import javafx.animation.FadeTransition;
import javafx.beans.binding.Bindings;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.*;
import javafx.util.Duration;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.mod.model.*;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.text.ErrorText;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.MinecraftVersionComparator;
import org.chs.camlauncher.front.view.common.PageLifecycle;
import org.chs.camlauncher.front.view.common.ViewScope;
import org.chs.camlauncher.front.view.common.ViewSupport;
import org.chs.camlauncher.front.viewmodel.content.ContentDetailViewModel;
import org.chs.camlauncher.ui.control.CamlButton;
import org.chs.camlauncher.ui.control.CamlComboBox;
import org.chs.camlauncher.ui.control.CamlTextField;
import org.chs.camlauncher.ui.theme.CamlMotion;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 单个 Mod 或光影包的详情、依赖和版本下载页面。
 */
public final class ModDetailView extends VBox implements PageLifecycle {
    private static final Logger LOGGER = LogManager.getLogger(ModDetailView.class);

    private final ContentDetailViewModel viewModel;
    private final ModContentType type;
    private final ModProjectSummary summary;
    private final Label statusLabel = new Label();
    private final Label titleLabel = new Label();
    private final Label metaLabel = new Label();
    private final Label summaryLabel = new Label();
    private final CamlComboBox<ModChoice<String>> versionBox = new CamlComboBox<>();
    private final CamlComboBox<ModChoice<String>> loaderBox = new CamlComboBox<>();
    private final CamlTextField modpackNameField = new CamlTextField();
    private final VBox headerCard;
    private final VBox filterHost = new VBox();
    private final VBox groupsBox = new VBox();
    private final ScrollPane scroll = new ScrollPane(groupsBox);
    private final Map<DownloadTask, Runnable> downloadTaskListeners = new LinkedHashMap<>();
    private final Map<CamlButton, DownloadTask> activeButtonTasks = new HashMap<>();
    private final Map<CamlButton, ModFile> buttonFiles = new WeakHashMap<>();
    private final Map<ContentOperationKey, ActiveContentOperation> activeContentOperations =
            new HashMap<>();
    private final Map<DownloadTask, ActiveContentOperation> taskOperations =
            new IdentityHashMap<>();
    private Object activeOperation;
    private ModDownloadLayout.Plan appliedPlan;
    private final ViewScope scope = new ViewScope();
    private List<ModFile> files = List.of();

    public ModDetailView(ContentDetailViewModel viewModel) {
        this.viewModel = viewModel;
        this.type = viewModel.type();
        this.summary = viewModel.summary();
        statusLabel.setText(text("detail.loading"));
        getStyleClass().add("app-download-content");
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);

        titleLabel.getStyleClass().add("app-mod-detail-title");
        titleLabel.setText(summary.name());
        titleLabel.setMinWidth(0);
        titleLabel.setMaxWidth(Double.MAX_VALUE);
        Label source = new Label(ModViewSupport.sourceLabel(summary.source()));
        source.getStyleClass().add("app-mod-source");
        source.setMinWidth(Region.USE_PREF_SIZE);
        HBox titleRow = new HBox(titleLabel, source);
        titleRow.getStyleClass().add("app-mod-title-row");
        titleRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(titleLabel, Priority.ALWAYS);

        summaryLabel.setText(summary.summary());
        summaryLabel.getStyleClass().add("app-mod-summary");
        summaryLabel.setWrapText(true);
        metaLabel.setText(UiText.tr("mods.detail.meta",
                ModViewSupport.downloads(summary.downloads()),
                ViewSupport.releaseDate(summary.updatedAt())));
        metaLabel.getStyleClass().add("app-mod-meta");

        headerCard = new VBox(titleRow, summaryLabel, metaLabel);
        if (type == ModContentType.MODPACK) {
            Label instanceLabel = new Label(UiText.tr("modpacks.install.instanceName"));
            instanceLabel.getStyleClass().add("caml-body-small");
            modpackNameField.setText(ContentDetailViewModel.defaultInstanceName(summary));
            modpackNameField.setPromptText(UiText.tr("modpacks.install.instanceName"));
            HBox nameRow = new HBox(8, instanceLabel, modpackNameField);
            nameRow.setAlignment(Pos.CENTER_LEFT);
            HBox.setHgrow(modpackNameField, Priority.ALWAYS);
            headerCard.getChildren().add(nameRow);
        }
        headerCard.getStyleClass().addAll("app-download-card", "app-mod-detail-header");
        headerCard.setMaxWidth(Double.MAX_VALUE);

        versionBox.setMaxWidth(Double.MAX_VALUE);
        loaderBox.setMaxWidth(Double.MAX_VALUE);
        versionBox.valueProperty().addListener((observable, oldValue, newValue) -> rebuildGroups());
        loaderBox.valueProperty().addListener((observable, oldValue, newValue) -> rebuildGroups());

        statusLabel.getStyleClass().addAll("caml-body-small", "field-hint", "app-mod-status");
        statusLabel.setWrapText(true);

        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scroll.getStyleClass().add("app-instance-scroll");
        VBox.setVgrow(scroll, Priority.ALWAYS);

        getChildren().addAll(headerCard, filterHost, statusLabel, scroll);

        // 首帧宽度与缩放尚未确定，先按宽屏规则摆放；尺寸可用后按断点与缩放校正。
        applyPlan(ModDownloadLayout.WIDE);
        ViewSupport.onLayoutMetricsChanged(this, this::updateLayout);

        scope.listen(viewModel.projectProperty(), project -> {
            if (project != null) {
                showProject(project);
            }
        });
        scope.listen(viewModel.errorProperty(), message -> {
            if (message != null && !message.isBlank()) {
                setStatus(UiText.tr("mods.detail.failed", message), true);
            }
        });
        viewModel.load();
    }

    /**
     * Quilt 版本默认不参与“全部加载器”列表。
     *
     * <p>只有用户明确筛选 Quilt，或该 Mod 完全没有任何非 Quilt 版本时，才显示
     * Quilt 分组。一个文件同时声明 Fabric + Quilt 时仍视为存在非 Quilt 版本。</p>
     */
    public static boolean shouldShowQuilt(String loaderFilter, List<ModFile> files) {
        if (ModLoader.QUILT.apiName().equalsIgnoreCase(loaderFilter)) {
            return true;
        }
        for (ModFile file : files) {
            if (file.loaders().isEmpty()) {
                return false;
            }
            for (String loader : file.loaders()) {
                if (!ModLoader.QUILT.apiName().equalsIgnoreCase(loader)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static String dependencyText(List<ModDependency> dependencies) {
        if (dependencies.isEmpty()) {
            return UiText.tr("mods.detail.noDependencies");
        }
        return UiText.tr("mods.detail.dependencies") + " "
                + dependencies.stream()
                .map(dependency -> dependency.name() + " ("
                        + ModViewSupport.dependencyType(dependency.type()) + ")")
                .collect(Collectors.joining(", "));
    }

    private static String selectedValue(CamlComboBox<ModChoice<String>> box) {
        return box.getValue() == null ? null : box.getValue().value();
    }

    private void updateLayout() {
        double width = getWidth();
        if (width <= 0) {
            return;
        }
        applyPlan(ModDownloadLayout.plan(width, ViewSupport.uiFactor(this)));
    }

    private void applyPlan(ModDownloadLayout.Plan plan) {
        if (plan.equals(appliedPlan)) {
            return;
        }
        boolean scaleChanged = appliedPlan != null && appliedPlan.factor() != plan.factor();
        appliedPlan = plan;

        setPadding(new Insets(plan.contentPaddingVertical(), plan.contentPaddingHorizontal(),
                plan.contentPaddingVertical(), plan.contentPaddingHorizontal()));
        setSpacing(plan.sectionSpacing());
        headerCard.setPadding(new Insets(plan.cardPadding()));
        headerCard.setSpacing(plan.cardSpacing());
        filterHost.setSpacing(plan.formGap());
        filterHost.getChildren().setAll(buildFilterLayout(plan));
        groupsBox.setSpacing(plan.listSpacing());

        if (scaleChanged) {
            // 版本组标题的图标、箭头间距和下载按钮宽度在创建时就写进了节点，需要一并重建。
            rebuildGroups();
        }
    }

    private Pane buildFilterLayout(ModDownloadLayout.Plan plan) {
        if (type != ModContentType.MOD) {
            return switch (plan.mode()) {
                case INLINE -> ModViewSupport.inlineField(
                        plan, "mods.detail.versionFilter", versionBox);
                case GRID, STACKED -> ModViewSupport.stackedField(
                        "mods.detail.versionFilter", versionBox);
            };
        }
        return switch (plan.mode()) {
            case INLINE -> ModViewSupport.weightedRow(plan,
                    ModViewSupport.inlineField(plan, "mods.detail.versionFilter", versionBox),
                    ModViewSupport.inlineField(plan, "mods.detail.loaderFilter", loaderBox));
            case GRID -> {
                GridPane grid = ModViewSupport.evenGrid(plan, 2);
                grid.add(ModViewSupport.stackedField("mods.detail.versionFilter", versionBox), 0, 0);
                grid.add(ModViewSupport.stackedField("mods.detail.loaderFilter", loaderBox), 1, 0);
                yield grid;
            }
            case STACKED -> new VBox(plan.formGap(),
                    ModViewSupport.stackedField("mods.detail.versionFilter", versionBox),
                    ModViewSupport.stackedField("mods.detail.loaderFilter", loaderBox));
        };
    }

    private void showProject(ModProjectDetail project) {
        if (scope.isClosed()) {
            return;
        }
        files = project.files();
        populateFilters();
        rebuildGroups();
        setStatus(UiText.tr("mods.detail.count", files.size()), false);
    }

    private void populateFilters() {
        Set<String> versions = new LinkedHashSet<>();
        Set<String> loaders = new LinkedHashSet<>();
        for (ModFile file : files) {
            versions.addAll(file.gameVersions());
            loaders.addAll(file.loaders());
        }
        List<String> sortedVersions = new ArrayList<>(versions);
        sortedVersions.sort(MinecraftVersionComparator.NEWEST_FIRST);
        List<String> sortedLoaders = new ArrayList<>(loaders);
        sortedLoaders.sort(String::compareTo);

        versionBox.getItems().setAll(List.of(
                new ModChoice<>(UiText.tr("mods.detail.allVersions"), null)));
        sortedVersions.forEach(version -> versionBox.getItems().add(
                new ModChoice<>(version, version)));
        versionBox.setValue(versionBox.getItems().getFirst());

        if (type == ModContentType.MOD) {
            loaderBox.getItems().setAll(List.of(
                    new ModChoice<>(UiText.tr("mods.detail.allLoaders"), null)));
            sortedLoaders.forEach(loader -> loaderBox.getItems().add(
                    new ModChoice<>(ModViewSupport.loaderLabel(loader), loader)));
            loaderBox.setValue(loaderBox.getItems().getFirst());
        }
    }

    private void rebuildGroups() {
        if (scope.isClosed()) {
            return;
        }
        String versionFilter = selectedValue(versionBox);
        String loaderFilter = selectedValue(loaderBox);
        Map<String, List<ModFile>> groups = type != ModContentType.MOD
                ? versionGroups(versionFilter)
                : modGroups(versionFilter, loaderFilter);
        groupsBox.getChildren().clear();
        if (groups.isEmpty()) {
            groupsBox.getChildren().add(new Label(UiText.tr("mods.detail.empty")));
            return;
        }
        groups.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(MinecraftVersionComparator.GROUP_NEWEST_FIRST))
                .forEach(entry -> groupsBox.getChildren().add(
                        groupCard(entry.getKey(), entry.getValue())));
    }

    private Map<String, List<ModFile>> versionGroups(String versionFilter) {
        Map<String, List<ModFile>> groups = new LinkedHashMap<>();
        for (ModFile file : files) {
            List<String> versions = file.gameVersions().isEmpty()
                    ? List.of(UiText.tr("mods.value.unknown"))
                    : file.gameVersions();
            for (String version : versions) {
                if (versionFilter != null && !versionFilter.equals(version)) {
                    continue;
                }
                groups.computeIfAbsent(version, ignored -> new ArrayList<>()).add(file);
            }
        }
        return groups;
    }

    private Map<String, List<ModFile>> modGroups(String versionFilter, String loaderFilter) {
        boolean showQuilt = shouldShowQuilt(loaderFilter, files);
        Map<String, List<ModFile>> groups = new LinkedHashMap<>();
        for (ModFile file : files) {
            List<String> versions = file.gameVersions().isEmpty()
                    ? List.of(UiText.tr("mods.value.unknown"))
                    : file.gameVersions();
            List<String> loaders = file.loaders().isEmpty()
                    ? List.of(UiText.tr("mods.value.unknown"))
                    : file.loaders();
            for (String version : versions) {
                if (versionFilter != null && !versionFilter.equals(version)) {
                    continue;
                }
                for (String loader : loaders) {
                    if (loaderFilter != null && !loaderFilter.equals(loader)) {
                        continue;
                    }
                    if (ModLoader.QUILT.apiName().equalsIgnoreCase(loader) && !showQuilt) {
                        continue;
                    }
                    // 分组标题和排序都以游戏版本为主、加载器为辅。
                    String key = version + " " + ModViewSupport.loaderLabel(loader);
                    groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(file);
                }
            }
        }
        return groups;
    }

    private VBox groupCard(String title, List<ModFile> groupFiles) {
        Label titleLabel = new Label(title);
        titleLabel.getStyleClass().add("app-mod-group-title");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Label arrow = new Label("▶");
        arrow.getStyleClass().add("app-mod-group-arrow");
        HBox headerGraphic = new HBox(titleLabel, spacer, arrow);
        headerGraphic.getStyleClass().add("app-mod-group-header-content");
        headerGraphic.setAlignment(Pos.CENTER_LEFT);

        CamlButton header = CamlButton.outlined("");
        header.getStyleClass().add("app-mod-group-header");
        header.setMaxWidth(Double.MAX_VALUE);
        header.setContentDisplay(javafx.scene.control.ContentDisplay.GRAPHIC_ONLY);
        header.setGraphic(headerGraphic);
        header.setAccessibleText(title);
        // 图形宽度 = 按钮宽度 - 按钮左右内边距；内边距来自 CSS 的 em，缩放后自动跟上。
        headerGraphic.prefWidthProperty().bind(Bindings.createDoubleBinding(() -> {
            Insets padding = header.getPadding();
            return Math.max(0, header.getWidth() - padding.getLeft() - padding.getRight());
        }, header.widthProperty(), header.paddingProperty()));

        VBox content = new VBox();
        content.getStyleClass().add("app-mod-group-content");
        content.setVisible(false);
        content.setManaged(false);

        boolean[] expanded = {false};
        header.setOnAction(event -> {
            expanded[0] = !expanded[0];
            if (expanded[0] && content.getChildren().isEmpty()) {
                for (ModFile file : groupFiles) {
                    content.getChildren().add(versionRow(file));
                }
            }
            content.setManaged(expanded[0]);
            content.setVisible(expanded[0]);
            arrow.setText(expanded[0] ? "▼" : "▶");
            if (expanded[0] && !CamlMotion.reduceMotion()) {
                FadeTransition fade = new FadeTransition(Duration.millis(120), content);
                fade.setFromValue(0.25);
                fade.setToValue(1);
                fade.play();
            }
        });

        VBox card = new VBox(header, content);
        card.getStyleClass().add("app-mod-group");
        return card;
    }

    private VBox versionRow(ModFile file) {
        Label title = new Label(file.name() + " · " + file.versionNumber());
        title.getStyleClass().add("app-mod-version-title");
        title.setWrapText(true);
        Label meta = new Label(UiText.tr("mods.detail.versionMeta",
                ViewSupport.releaseDate(file.publishedAt()),
                ModViewSupport.downloads(file.downloads()),
                file.fileName()));
        meta.getStyleClass().add("app-mod-meta");
        meta.setWrapText(true);
        HBox top = new HBox(title, meta);
        top.getStyleClass().add("app-mod-version-top");
        top.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(title, Priority.ALWAYS);

        CamlButton download = CamlButton.filled(UiText.tr(
                type == ModContentType.MODPACK
                        ? "modpacks.detail.install"
                        : "mods.detail.download"));
        download.setMinWidth(plan().paginationButtonWidth());
        buttonFiles.put(download, file);
        ContentOperationKey operationKey = contentOperationKey(file);
        download.setDisable(!file.hasDownloadUri()
                || (operationKey != null
                && activeContentOperations.containsKey(operationKey)));
        download.setOnAction(event -> handleDownloadClick(file, download));
        HBox actions;
        if (type != ModContentType.MOD) {
            actions = new HBox(download);
        } else {
            Label dependencies = new Label(dependencyText(file.dependencies()));
            dependencies.getStyleClass().add("app-mod-dependency");
            dependencies.setWrapText(true);
            actions = new HBox(dependencies, download);
            HBox.setHgrow(dependencies, Priority.ALWAYS);
        }
        actions.getStyleClass().add("app-mod-version-actions");
        actions.setAlignment(Pos.CENTER_LEFT);

        VBox row = new VBox(top, actions);
        row.getStyleClass().add("app-mod-version-row");
        return row;
    }

    private ModDownloadLayout.Plan plan() {
        return appliedPlan == null ? ModDownloadLayout.WIDE : appliedPlan;
    }

    private void handleDownloadClick(ModFile file, CamlButton button) {
        ContentOperationKey key = contentOperationKey(file);
        if (key != null && activeContentOperations.containsKey(key)) {
            disableRelatedButtons(key);
            return;
        }
        startDownload(file, button);
    }

    private void startDownload(ModFile file, CamlButton button) {
        boolean modpack = type == ModContentType.MODPACK;
        String instance = modpack
                ? modpackNameField.getText().trim()
                : viewModel.selectedInstance();
        if (!viewModel.hasGameDirectory()) {
            setStatus(UiText.tr("mods.detail.noGameDirectory"), true);
            return;
        }
        if (modpack && instance.isBlank()) {
            setStatus(UiText.tr("modpacks.install.instanceNameEmpty"), true);
            return;
        }
        if (instance == null || instance.isBlank()) {
            setStatus(UiText.tr("mods.detail.noInstance"), true);
            return;
        }

        ContentOperationKey key = new ContentOperationKey(file, instance);
        ActiveContentOperation operation = new ActiveContentOperation(key, new Object());
        activeContentOperations.put(key, operation);
        activeOperation = operation.token();
        setStatus(UiText.tr(modpack
                ? "modpacks.detail.installing"
                : "mods.detail.downloading", file.name()), false);
        disableRelatedButtons(key);
        if (!button.isDisabled()) {
            button.setDisable(true);
        }
        if (scope.isClosed() || activeContentOperations.get(key) != operation) {
            return;
        }

        DownloadTask task;
        try {
            task = viewModel.install(file, instance,
                    scope.live(result -> {
                        if (activeOperation == operation.token()) {
                            setStatus(UiText.tr(modpack
                                    ? "modpacks.detail.installed"
                                    : "mods.detail.downloaded", result.path()), false);
                        }
                    }),
                    scope.live(message -> {
                        if (activeOperation == operation.token()) {
                            setStatus(text("search.failed", message), true);
                        }
                    }));
        } catch (RuntimeException error) {
            LOGGER.warn("启动内容下载失败: {}", file.fileName(), error);
            releaseFailedStart(operation);
            restoreRelatedButtons(key);
            restoreOwnerButton(button, key);
            if (!scope.isClosed() && activeOperation == null) {
                setStatus(ErrorText.translate(error), true);
            }
            return;
        }
        if (task == null) {
            releaseFailedStart(operation);
            restoreRelatedButtons(key);
            restoreOwnerButton(button, key);
            return;
        }
        if (scope.isClosed()) {
            return;
        }
        if (activeContentOperations.get(key) == operation) {
            activeButtonTasks.put(button, task);
        }
        taskOperations.put(task, operation);
        Runnable listener = scope.live(() -> refreshDownloadState(task, button));
        task.addListener(listener);
        downloadTaskListeners.put(task, listener);
        refreshDownloadState(task, button);
    }

    private void refreshDownloadState(DownloadTask task, CamlButton button) {
        var snapshot = task.snapshot();
        if (!snapshot.isTerminal()) {
            return;
        }
        unregisterTaskListener(task);
        boolean owner = activeButtonTasks.get(button) == task;
        if (owner) {
            activeButtonTasks.remove(button, task);
        }
        ActiveContentOperation operation = taskOperations.remove(task);
        if (operation == null) {
            return;
        }
        if (activeContentOperations.remove(operation.key(), operation)) {
            restoreRelatedButtons(operation.key());
        }
        if (owner) {
            restoreOwnerButton(button, operation.key());
        }
        boolean current = activeOperation == operation.token();
        if (!scope.isClosed() && current && activeOperation == operation.token()) {
            if (snapshot.failed()
                    && !statusLabel.getStyleClass().contains("field-hint-error")) {
                setStatus(text("search.failed", snapshot.failureMessage()), true);
            } else if (snapshot.cancelled()) {
                setStatus(UiText.tr("download.progress.cancelledHint"), false);
            }
        }
    }

    private void releaseFailedStart(ActiveContentOperation operation) {
        activeContentOperations.remove(operation.key(), operation);
        if (activeOperation == operation.token()) {
            activeOperation = null;
        }
    }

    private ContentOperationKey contentOperationKey(ModFile file) {
        String instance = currentInstallTarget();
        return instance.isBlank() ? null : new ContentOperationKey(file, instance);
    }

    private String currentInstallTarget() {
        if (type == ModContentType.MODPACK) {
            String value = modpackNameField.getText();
            return value == null ? "" : value.trim();
        }
        String value = viewModel.selectedInstance();
        return value == null ? "" : value;
    }

    private List<CamlButton> relatedButtons(ContentOperationKey key) {
        List<CamlButton> related = new ArrayList<>();
        for (Map.Entry<CamlButton, ModFile> entry : buttonFiles.entrySet()) {
            CamlButton candidate = entry.getKey();
            ModFile file = entry.getValue();
            if (candidate == null || file == null) {
                continue;
            }
            if (key.equals(contentOperationKey(file))) {
                related.add(candidate);
            }
        }
        return related;
    }

    private void disableRelatedButtons(ContentOperationKey key) {
        for (CamlButton candidate : relatedButtons(key)) {
            if (scope.isClosed()) {
                return;
            }
            if (!candidate.isDisabled()) {
                candidate.setDisable(true);
            }
        }
    }

    private void restoreRelatedButtons(ContentOperationKey key) {
        boolean disabled = !key.file().hasDownloadUri();
        for (CamlButton candidate : relatedButtons(key)) {
            if (scope.isClosed() || activeContentOperations.containsKey(key)) {
                return;
            }
            if (activeButtonTasks.containsKey(candidate)) {
                continue;
            }
            if (candidate.isDisabled() != disabled) {
                candidate.setDisable(disabled);
            }
            if (scope.isClosed() || activeContentOperations.containsKey(key)) {
                return;
            }
        }
    }

    private void restoreOwnerButton(CamlButton button, ContentOperationKey key) {
        if (scope.isClosed()
                || activeContentOperations.containsKey(key)
                || activeButtonTasks.containsKey(button)) {
            return;
        }
        boolean disabled = !key.file().hasDownloadUri();
        if (button.isDisabled() != disabled) {
            button.setDisable(disabled);
        }
    }

    private void unregisterTaskListener(DownloadTask task) {
        Runnable listener = downloadTaskListeners.remove(task);
        if (listener != null) {
            task.removeListener(listener);
        }
    }

    private String text(String suffix, Object... arguments) {
        String prefix = switch (type) {
            case MOD -> "mods";
            case MODPACK -> "modpacks";
            case SHADER -> "shaders";
            case RESOURCE_PACK -> "resourcepacks";
            case WORLD -> "maps";
        };
        return UiText.tr(prefix + "." + suffix, arguments);
    }

    private void setStatus(String text, boolean error) {
        ViewSupport.showStatus(statusLabel, text, error);
    }

    @Override
    public void dispose() {
        scope.close();
        for (Map.Entry<DownloadTask, Runnable> entry : downloadTaskListeners.entrySet()) {
            entry.getKey().removeListener(entry.getValue());
        }
        downloadTaskListeners.clear();
        activeButtonTasks.clear();
        buttonFiles.clear();
        activeContentOperations.clear();
        taskOperations.clear();
        activeOperation = null;
        viewModel.dispose();
    }

    private record ContentOperationKey(ModFile file, String instanceId) {
    }

    private record ActiveContentOperation(ContentOperationKey key, Object token) {
    }
}
