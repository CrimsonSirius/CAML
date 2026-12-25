package org.chs.camlauncher.front.view.download;

import javafx.scene.Node;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.loader.fabric.FabricApiVersion;
import org.chs.camlauncher.backend.loader.fabric.FabricLoaderVersion;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.loader.LoaderSupport;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersion;
import org.chs.camlauncher.backend.loader.optifine.OptiFineCompatibility;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltApiVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltLoaderVersion;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.GenerationGuard;
import org.chs.camlauncher.front.text.ErrorText;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.ViewScope;
import org.chs.camlauncher.front.viewmodel.download.DownloadsViewModel;
import org.chs.camlauncher.ui.control.CamlComboBox;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 下载设置页的加载器选择面板：版本加载、互斥联动和 OptiFine 兼容性。
 */
final class DownloadLoaderSelectors {
    private final CamlComboBox<FabricLoaderVersion> fabricLoaderSelector = new CamlComboBox<>();
    private final CamlComboBox<FabricApiVersion> fabricApiSelector = new CamlComboBox<>();
    private final CamlComboBox<ForgeVersion> forgeSelector = new CamlComboBox<>();
    private final CamlComboBox<OptiFineVersion> optiFineSelector = new CamlComboBox<>();
    private final CamlComboBox<NeoForgeVersion> neoForgeSelector = new CamlComboBox<>();
    private final CamlComboBox<QuiltLoaderVersion> quiltLoaderSelector = new CamlComboBox<>();
    private final CamlComboBox<QuiltApiVersion> quiltApiSelector = new CamlComboBox<>();
    private final String gameVersion;
    private final boolean fabricLoaderSupported;
    private final boolean fabricApiSupported;
    private final boolean forgeSupported;
    private final boolean neoForgeSupported;
    private final boolean quiltLoaderSupported;
    private final boolean quiltApiSupported;
    private final boolean optiFineSupported;
    private final DownloadsViewModel controller;
    private final Consumer<String> onAutoName;
    private final Runnable onSelectionChanged;
    private final BiConsumer<String, Boolean> onStatus;
    private final List<AsyncTaskHandle<?>> loaderTasks = new ArrayList<>();
    private final VBox options;
    private final ViewScope scope = new ViewScope();
    private final GenerationGuard loaderGuard = new GenerationGuard();
    private long batchSourceRevision;
    private boolean updatingLoaders;

    DownloadLoaderSelectors(String gameVersion, DownloadsViewModel controller,
                            Node versionInfoBar,
                            Consumer<String> onAutoName,
                            Runnable onSelectionChanged,
                            BiConsumer<String, Boolean> onStatus) {
        this.gameVersion = gameVersion;
        this.controller = controller;
        fabricLoaderSupported = LoaderSupport.isSupported(
                LoaderSupport.Kind.FABRIC_LOADER, gameVersion);
        fabricApiSupported = LoaderSupport.isSupported(
                LoaderSupport.Kind.FABRIC_API, gameVersion);
        forgeSupported = LoaderSupport.isSupported(LoaderSupport.Kind.FORGE, gameVersion);
        neoForgeSupported = LoaderSupport.isSupported(LoaderSupport.Kind.NEOFORGE, gameVersion);
        quiltLoaderSupported = LoaderSupport.isSupported(
                LoaderSupport.Kind.QUILT_LOADER, gameVersion);
        quiltApiSupported = LoaderSupport.isSupported(LoaderSupport.Kind.QUILT_API, gameVersion);
        optiFineSupported = LoaderSupport.isSupported(LoaderSupport.Kind.OPTIFINE, gameVersion);
        this.onAutoName = onAutoName;
        this.onSelectionChanged = onSelectionChanged;
        this.onStatus = onStatus;
        configureSelectors();
        applyLoaderAvailability();
        loadLoaderVersions();
        options = new VBox(
                versionInfoBar,
                DownloadSetupUi.selectorBar(UiText.tr("download.setup.option.forge"), forgeSelector,
                        () -> clearSelector(forgeSelector, UiText.tr("download.prompt.select.forge"))),
                DownloadSetupUi.selectorBar(UiText.tr("download.setup.option.optifine"), optiFineSelector,
                        () -> clearSelector(optiFineSelector,
                                UiText.tr("download.prompt.select.optifine"))),
                DownloadSetupUi.selectorBar(UiText.tr("download.setup.option.fabric"),
                        fabricLoaderSelector,
                        () -> clearSelector(fabricLoaderSelector,
                                UiText.tr("download.prompt.select.fabric"))),
                DownloadSetupUi.selectorBar(UiText.tr("download.setup.option.fabricApi"),
                        fabricApiSelector,
                        () -> clearSelector(fabricApiSelector,
                                UiText.tr("download.prompt.fabricFirst"))),
                DownloadSetupUi.selectorBar(UiText.tr("download.setup.option.quilt"), quiltLoaderSelector,
                        () -> clearSelector(quiltLoaderSelector,
                                UiText.tr("download.prompt.select.quilt"))),
                DownloadSetupUi.selectorBar(UiText.tr("download.setup.option.quiltApi"), quiltApiSelector,
                        () -> clearSelector(quiltApiSelector,
                                UiText.tr("download.prompt.quiltFirst"))),
                DownloadSetupUi.selectorBar(UiText.tr("download.setup.option.neoforge"), neoForgeSelector,
                        () -> clearSelector(neoForgeSelector,
                                UiText.tr("download.prompt.select.neoforge")))
        );
        options.getStyleClass().add("app-download-setup-options");
    }

    VBox options() {
        return options;
    }

    ForgeVersion forge() {
        return forgeSelector.getValue();
    }

    FabricLoaderVersion fabricLoader() {
        return fabricLoaderSelector.getValue();
    }

    FabricApiVersion fabricApi() {
        return fabricApiSelector.getValue();
    }

    OptiFineVersion optiFine() {
        return optiFineSelector.getValue();
    }

    NeoForgeVersion neoForge() {
        return neoForgeSelector.getValue();
    }

    QuiltLoaderVersion quiltLoader() {
        return quiltLoaderSelector.getValue();
    }

    QuiltApiVersion quiltApi() {
        return quiltApiSelector.getValue();
    }

    boolean hasLoaderSelected() {
        return forgeSelector.getValue() != null
                || fabricLoaderSelector.getValue() != null
                || neoForgeSelector.getValue() != null
                || quiltLoaderSelector.getValue() != null
                || optiFineSelector.getValue() != null;
    }

    LoaderSpec selectedLoader() {
        return LoaderSelectionMapper.map(forge(), fabricLoader(), fabricApi(), optiFine(),
                neoForge(), quiltLoader(), quiltApi());
    }

    long batchSourceRevision() {
        return batchSourceRevision;
    }

    void refresh() {
        if (scope.isClosed()) {
            return;
        }
        loaderGuard.invalidate();
        cancelLoaderTasks();
        suppressLoaderEvents(() -> {
            DownloadSetupUi.resetSelector(fabricLoaderSelector,
                    UiText.tr("download.prompt.loading.fabric"));
            DownloadSetupUi.resetSelector(fabricApiSelector, UiText.tr("download.prompt.fabricFirst"));
            DownloadSetupUi.resetSelector(forgeSelector, UiText.tr("download.prompt.loading.forge"));
            DownloadSetupUi.resetSelector(optiFineSelector,
                    UiText.tr("download.prompt.select.optifine"));
            DownloadSetupUi.resetSelector(neoForgeSelector,
                    UiText.tr("download.prompt.loading.neoforge"));
            DownloadSetupUi.resetSelector(quiltLoaderSelector,
                    UiText.tr("download.prompt.loading.quilt"));
            DownloadSetupUi.resetSelector(quiltApiSelector, UiText.tr("download.prompt.quiltFirst"));
        });
        applyLoaderAvailability();
        onSelectionChanged.run();
        updateAutoName();
        loadLoaderVersions();
    }

    void dispose() {
        loaderGuard.invalidate();
        cancelLoaderTasks();
        scope.close();
    }

    private void suppressLoaderEvents(Runnable action) {
        boolean previous = updatingLoaders;
        updatingLoaders = true;
        try {
            action.run();
        } finally {
            updatingLoaders = previous;
        }
    }

    private void refreshDependentStates() {
        suppressLoaderEvents(() -> {
            updateFabricApiState();
            updateQuiltApiState();
            updateOptiFineState();
        });
    }

    private void applyLoaderAvailability() {
        suppressLoaderEvents(this::applyLoaderAvailabilityState);
        refreshDependentStates();
    }

    private void applyLoaderAvailabilityState() {
        applyLoaderState(fabricLoaderSelector, fabricLoaderSupported,
                UiText.tr("download.prompt.empty.fabric"));
        applyLoaderState(forgeSelector, forgeSupported,
                UiText.tr("download.prompt.empty.forge"));
        applyLoaderState(neoForgeSelector, neoForgeSupported,
                UiText.tr("download.prompt.empty.neoforge"));
        applyLoaderState(quiltLoaderSelector, quiltLoaderSupported,
                UiText.tr("download.prompt.empty.quilt"));
        if (!fabricApiSupported) {
            DownloadSetupUi.resetSelector(fabricApiSelector,
                    UiText.tr("download.prompt.empty.fabricApi"));
        }
        if (!quiltApiSupported) {
            DownloadSetupUi.resetSelector(quiltApiSelector,
                    UiText.tr("download.prompt.empty.quiltApi"));
        }
        if (!optiFineSupported) {
            DownloadSetupUi.resetSelector(optiFineSelector,
                    UiText.tr("download.prompt.empty.optifine"));
        }
    }

    private static void applyLoaderState(CamlComboBox<?> selector, boolean supported,
                                         String emptyPrompt) {
        if (!supported) {
            DownloadSetupUi.resetSelector(selector, emptyPrompt);
        }
        selector.setDisable(!supported);
    }

    private void clearSelector(CamlComboBox<?> selector, String prompt) {
        suppressLoaderEvents(() -> DownloadSetupUi.clearSelection(selector, prompt));
        refreshDependentStates();
        onSelectionChanged.run();
        updateAutoName();
    }

    private void updateAutoName() {
        ForgeVersion forge = forgeSelector.getValue();
        OptiFineVersion optiFine = optiFineSelector.getValue();
        if (forge != null) {
            onAutoName.accept(forge.versionId()
                    + (optiFine == null ? "" : "-optifine-" + optiFine.version()));
        } else if (optiFine != null) {
            onAutoName.accept(standaloneOptiFineName(optiFine));
        } else if (fabricLoaderSelector.getValue() != null) {
            onAutoName.accept("fabric-loader-" + fabricLoaderSelector.getValue().version()
                    + "-" + gameVersion);
        } else if (quiltLoaderSelector.getValue() != null) {
            onAutoName.accept("quilt-loader-" + quiltLoaderSelector.getValue().version()
                    + "-" + gameVersion);
        } else if (neoForgeSelector.getValue() != null) {
            onAutoName.accept(neoForgeSelector.getValue().versionId());
        } else {
            onAutoName.accept(gameVersion);
        }
    }

    private void configureSelectors() {
        forgeSelector.setId("download-loader-forge");
        optiFineSelector.setId("download-loader-optifine");
        fabricLoaderSelector.setId("download-loader-fabric");
        fabricApiSelector.setId("download-loader-fabric-api");
        quiltLoaderSelector.setId("download-loader-quilt");
        quiltApiSelector.setId("download-loader-quilt-api");
        neoForgeSelector.setId("download-loader-neoforge");
        configureFabricSelectors();
        configureForgeSelector();
        configureOptiFineSelector();
        configureNeoForgeSelector();
        configureQuiltSelectors();
    }

    private void configureFabricSelectors() {
        fabricLoaderSelector.setPromptText(UiText.tr("download.prompt.loading.fabric"));
        fabricLoaderSelector.setConverter(new StringConverter<>() {
            @Override
            public String toString(FabricLoaderVersion loader) {
                return loader == null ? null : loader.version();
            }

            @Override
            public FabricLoaderVersion fromString(String value) {
                return DownloadSetupUi.findByLabel(
                        fabricLoaderSelector.getItems(), value, FabricLoaderVersion::version);
            }
        });
        fabricLoaderSelector.valueProperty().addListener((observable, oldValue, loader) -> {
            if (updatingLoaders) {
                return;
            }
            if (loader != null) {
                clearOtherLoaders(fabricLoaderSelector);
            }
            refreshDependentStates();
            onSelectionChanged.run();
            updateAutoName();
        });

        fabricApiSelector.setPromptText(UiText.tr("download.prompt.fabricFirst"));
        fabricApiSelector.setDisable(true);
        fabricApiSelector.setConverter(new StringConverter<>() {
            @Override
            public String toString(FabricApiVersion api) {
                return api == null ? null : api.versionNumber();
            }

            @Override
            public FabricApiVersion fromString(String value) {
                return DownloadSetupUi.findByLabel(
                        fabricApiSelector.getItems(), value, FabricApiVersion::versionNumber);
            }
        });
        fabricApiSelector.valueProperty().addListener((observable, oldValue, api) -> {
            if (updatingLoaders) {
                return;
            }
            onSelectionChanged.run();
        });
    }

    private void configureForgeSelector() {
        forgeSelector.setPromptText(UiText.tr("download.prompt.loading.forge"));
        forgeSelector.setConverter(new StringConverter<>() {
            @Override
            public String toString(ForgeVersion forge) {
                return forge == null ? null : forge.version();
            }

            @Override
            public ForgeVersion fromString(String value) {
                return DownloadSetupUi.findByLabel(
                        forgeSelector.getItems(), value, ForgeVersion::version);
            }
        });
        forgeSelector.valueProperty().addListener((observable, oldValue, forge) -> {
            if (updatingLoaders) {
                return;
            }
            if (forge == null) {
                refreshDependentStates();
                onSelectionChanged.run();
                updateAutoName();
                return;
            }
            OptiFineVersion optiFine = optiFineSelector.getValue();
            if (optiFine != null && !OptiFineCompatibility.isForgeCompatible(forge, optiFine)) {
                suppressLoaderEvents(() -> DownloadSetupUi.clearSelection(
                        optiFineSelector, UiText.tr("download.prompt.select.optifine")));
                refreshDependentStates();
                onSelectionChanged.run();
                updateAutoName();
                onStatus.accept(ErrorText.translate(
                        OptiFineCompatibility.incompatibleError(forge, optiFine)), true);
                return;
            }
            clearOtherLoaders(forgeSelector);
            refreshDependentStates();
            onSelectionChanged.run();
            updateAutoName();
        });
    }

    private void configureOptiFineSelector() {
        optiFineSelector.setPromptText(UiText.tr("download.prompt.select.optifine"));
        optiFineSelector.setDisable(true);
        optiFineSelector.setConverter(new StringConverter<>() {
            @Override
            public String toString(OptiFineVersion optiFine) {
                return optiFine == null ? null : optiFine.version();
            }

            @Override
            public OptiFineVersion fromString(String value) {
                return DownloadSetupUi.findByLabel(
                        optiFineSelector.getItems(), value, OptiFineVersion::version);
            }
        });
        optiFineSelector.valueProperty().addListener((observable, oldValue, optiFine) -> {
            if (updatingLoaders) {
                return;
            }
            ForgeVersion forge = forgeSelector.getValue();
            if (optiFine == null) {
                refreshDependentStates();
                onSelectionChanged.run();
                updateAutoName();
                return;
            }
            if (forge == null) {
                clearOtherLoaders(optiFineSelector);
                refreshDependentStates();
                onSelectionChanged.run();
                updateAutoName();
                return;
            }
            if (!OptiFineCompatibility.isForgeCompatible(forge, optiFine)) {
                ForgeVersion compatible = forgeSelector.getItems().stream()
                        .filter(candidate -> OptiFineCompatibility.isForgeCompatible(candidate, optiFine))
                        .findFirst()
                        .orElse(null);
                if (compatible == null) {
                    suppressLoaderEvents(() -> DownloadSetupUi.clearSelection(
                            optiFineSelector,
                            UiText.tr("download.setup.noCompatibleOptiFine")));
                    refreshDependentStates();
                    onSelectionChanged.run();
                    updateAutoName();
                    onStatus.accept(ErrorText.translate(
                            OptiFineCompatibility.incompatibleError(forge, optiFine)), true);
                    return;
                }
                ForgeVersion target = compatible;
                suppressLoaderEvents(() -> forgeSelector.setValue(target));
                onStatus.accept(UiText.tr(
                        "download.setup.optifineSwitched", compatible.version()), false);
            }
            refreshDependentStates();
            onSelectionChanged.run();
            updateAutoName();
        });
    }

    private String standaloneOptiFineName(OptiFineVersion optiFine) {
        return gameVersion + "-OptiFine-" + optiFine.version();
    }

    private void configureNeoForgeSelector() {
        neoForgeSelector.setPromptText(UiText.tr("download.prompt.loading.neoforge"));
        neoForgeSelector.setConverter(new StringConverter<>() {
            @Override
            public String toString(NeoForgeVersion neoForge) {
                return neoForge == null ? null : neoForge.version();
            }

            @Override
            public NeoForgeVersion fromString(String value) {
                return DownloadSetupUi.findByLabel(
                        neoForgeSelector.getItems(), value, NeoForgeVersion::version);
            }
        });
        neoForgeSelector.valueProperty().addListener((observable, oldValue, neoForge) -> {
            if (updatingLoaders) {
                return;
            }
            if (neoForge != null) {
                clearOtherLoaders(neoForgeSelector);
            }
            refreshDependentStates();
            onSelectionChanged.run();
            updateAutoName();
        });
    }

    private void configureQuiltSelectors() {
        quiltLoaderSelector.setPromptText(UiText.tr("download.prompt.loading.quilt"));
        quiltLoaderSelector.setConverter(new StringConverter<>() {
            @Override
            public String toString(QuiltLoaderVersion loader) {
                return loader == null ? null : loader.version();
            }

            @Override
            public QuiltLoaderVersion fromString(String value) {
                return DownloadSetupUi.findByLabel(
                        quiltLoaderSelector.getItems(), value, QuiltLoaderVersion::version);
            }
        });
        quiltLoaderSelector.valueProperty().addListener((observable, oldValue, loader) -> {
            if (updatingLoaders) {
                return;
            }
            if (loader != null) {
                clearOtherLoaders(quiltLoaderSelector);
            }
            refreshDependentStates();
            onSelectionChanged.run();
            updateAutoName();
        });

        quiltApiSelector.setPromptText(UiText.tr("download.prompt.quiltFirst"));
        quiltApiSelector.setDisable(true);
        quiltApiSelector.setConverter(new StringConverter<>() {
            @Override
            public String toString(QuiltApiVersion api) {
                return api == null ? null : api.versionNumber();
            }

            @Override
            public QuiltApiVersion fromString(String value) {
                return DownloadSetupUi.findByLabel(
                        quiltApiSelector.getItems(), value, QuiltApiVersion::versionNumber);
            }
        });
        quiltApiSelector.valueProperty().addListener((observable, oldValue, api) -> {
            if (updatingLoaders) {
                return;
            }
            onSelectionChanged.run();
        });
    }

    private void clearOtherLoaders(CamlComboBox<?> selected) {
        suppressLoaderEvents(() -> {
            if (selected != forgeSelector) {
                DownloadSetupUi.clearSelection(
                        forgeSelector, UiText.tr(forgeSupported
                                ? "download.prompt.select.forge"
                                : "download.prompt.empty.forge"));
            }
            if (selected != neoForgeSelector) {
                DownloadSetupUi.clearSelection(
                        neoForgeSelector, UiText.tr(neoForgeSupported
                                ? "download.prompt.select.neoforge"
                                : "download.prompt.empty.neoforge"));
            }
            if (selected != fabricLoaderSelector) {
                DownloadSetupUi.clearSelection(
                        fabricLoaderSelector, UiText.tr(fabricLoaderSupported
                                ? "download.prompt.select.fabric"
                                : "download.prompt.empty.fabric"));
                DownloadSetupUi.clearSelection(
                        fabricApiSelector, UiText.tr(fabricApiSupported
                                ? "download.prompt.fabricFirst"
                                : "download.prompt.empty.fabricApi"));
            }
            if (selected != forgeSelector && selected != optiFineSelector) {
                DownloadSetupUi.clearSelection(
                        optiFineSelector, UiText.tr("download.prompt.select.optifine"));
            }
            if (selected != quiltLoaderSelector) {
                DownloadSetupUi.clearSelection(
                        quiltLoaderSelector, UiText.tr(quiltLoaderSupported
                                ? "download.prompt.select.quilt"
                                : "download.prompt.empty.quilt"));
                DownloadSetupUi.clearSelection(
                        quiltApiSelector, UiText.tr(quiltApiSupported
                                ? "download.prompt.quiltFirst"
                                : "download.prompt.empty.quiltApi"));
            }
        });
    }

    private void loadLoaderVersions() {
        if (scope.isClosed()) {
            return;
        }
        long generation = loaderGuard.next();
        DownloadTaskSnapshot snapshot = controller.captureTaskSnapshot();
        batchSourceRevision = snapshot.sourceRevision();
        if (fabricLoaderSupported) {
            loaderTasks.add(controller.fetchFabricLoaderVersions(gameVersion, snapshot,
                    versions -> acceptLoaderResult(generation, () -> showFabricLoaders(versions)),
                    message -> acceptLoaderResult(generation,
                            () -> fabricLoaderSelector.setPromptText(
                                    UiText.tr("download.prompt.error.fabric")))));
        }
        if (fabricApiSupported) {
            loaderTasks.add(controller.fetchFabricApiVersions(gameVersion, snapshot,
                    versions -> acceptLoaderResult(generation, () -> showFabricApiVersions(versions)),
                    message -> acceptLoaderResult(generation,
                            () -> fabricApiSelector.setPromptText(
                                    UiText.tr("download.prompt.error.fabricApi")))));
        }
        if (forgeSupported) {
            loaderTasks.add(controller.fetchForgeVersions(gameVersion, snapshot,
                    versions -> acceptLoaderResult(generation, () -> showForgeVersions(versions)),
                    message -> acceptLoaderResult(generation,
                            () -> forgeSelector.setPromptText(
                                    UiText.tr("download.prompt.error.forge")))));
        }
        if (neoForgeSupported) {
            loaderTasks.add(controller.fetchNeoForgeVersions(gameVersion, snapshot,
                    versions -> acceptLoaderResult(generation, () -> showNeoForgeVersions(versions)),
                    message -> acceptLoaderResult(generation,
                            () -> neoForgeSelector.setPromptText(
                                    UiText.tr("download.prompt.error.neoforge")))));
        }
        if (optiFineSupported) {
            loaderTasks.add(controller.fetchOptiFineVersions(gameVersion, snapshot,
                    versions -> acceptLoaderResult(generation, () -> showOptiFineVersions(versions)),
                    message -> acceptLoaderResult(generation, () -> {
                        optiFineSelector.setPromptText(UiText.tr("download.prompt.error.optifine"));
                        optiFineSelector.setDisable(true);
                    })));
        }
        if (quiltLoaderSupported) {
            loaderTasks.add(controller.fetchQuiltLoaderVersions(gameVersion, snapshot,
                    versions -> acceptLoaderResult(generation, () -> showQuiltLoaders(versions)),
                    message -> acceptLoaderResult(generation,
                            () -> quiltLoaderSelector.setPromptText(
                                    UiText.tr("download.prompt.error.quilt")))));
        }
        if (quiltApiSupported) {
            loaderTasks.add(controller.fetchQuiltApiVersions(gameVersion, snapshot,
                    versions -> acceptLoaderResult(generation, () -> showQuiltApiVersions(versions)),
                    message -> acceptLoaderResult(generation,
                            () -> quiltApiSelector.setPromptText(
                                    UiText.tr("download.prompt.error.quiltApi")))));
        }
    }

    private void acceptLoaderResult(long generation, Runnable action) {
        if (!scope.isClosed() && loaderGuard.isCurrent(generation)) {
            action.run();
        }
    }

    private void cancelLoaderTasks() {
        for (AsyncTaskHandle<?> task : loaderTasks) {
            task.cancel();
        }
        loaderTasks.clear();
    }

    private void showFabricLoaders(List<FabricLoaderVersion> loaders) {
        if (scope.isClosed()) {
            return;
        }
        fabricLoaderSelector.getItems().setAll(loaders);
        fabricLoaderSelector.setPromptText(loaders.isEmpty()
                ? UiText.tr("download.prompt.empty.fabric")
                : UiText.tr("download.prompt.select.fabric"));
        updateFabricApiState();
    }

    private void showFabricApiVersions(List<FabricApiVersion> versions) {
        if (scope.isClosed()) {
            return;
        }
        fabricApiSelector.getItems().setAll(versions);
        fabricApiSelector.setPromptText(versions.isEmpty()
                ? UiText.tr("download.prompt.empty.fabricApi")
                : UiText.tr("download.prompt.select.fabricApi"));
        updateFabricApiState();
    }

    private void showForgeVersions(List<ForgeVersion> versions) {
        if (scope.isClosed()) {
            return;
        }
        forgeSelector.getItems().setAll(versions);
        forgeSelector.setPromptText(versions.isEmpty()
                ? UiText.tr("download.prompt.empty.forge")
                : UiText.tr("download.prompt.select.forge"));
    }

    private void showNeoForgeVersions(List<NeoForgeVersion> versions) {
        if (scope.isClosed()) {
            return;
        }
        neoForgeSelector.getItems().setAll(versions);
        neoForgeSelector.setPromptText(versions.isEmpty()
                ? UiText.tr("download.prompt.empty.neoforge")
                : UiText.tr("download.prompt.select.neoforge"));
    }

    private void showOptiFineVersions(List<OptiFineVersion> versions) {
        if (scope.isClosed()) {
            return;
        }
        optiFineSelector.getItems().setAll(versions);
        optiFineSelector.setPromptText(versions.isEmpty()
                ? UiText.tr("download.prompt.empty.optifine")
                : UiText.tr("download.prompt.select.optifine"));
        updateOptiFineState();
    }

    private void showQuiltLoaders(List<QuiltLoaderVersion> loaders) {
        if (scope.isClosed()) {
            return;
        }
        quiltLoaderSelector.getItems().setAll(loaders);
        quiltLoaderSelector.setPromptText(loaders.isEmpty()
                ? UiText.tr("download.prompt.empty.quilt")
                : UiText.tr("download.prompt.select.quilt"));
        updateQuiltApiState();
    }

    private void showQuiltApiVersions(List<QuiltApiVersion> versions) {
        if (scope.isClosed()) {
            return;
        }
        quiltApiSelector.getItems().setAll(versions);
        quiltApiSelector.setPromptText(versions.isEmpty()
                ? UiText.tr("download.prompt.empty.quiltApi")
                : UiText.tr("download.prompt.quiltFirst"));
        updateQuiltApiState();
    }

    private void updateOptiFineState() {
        if (!optiFineSupported) {
            suppressLoaderEvents(() -> DownloadSetupUi.clearSelection(
                    optiFineSelector, UiText.tr("download.prompt.empty.optifine")));
            optiFineSelector.setDisable(true);
            return;
        }
        boolean conflictingLoader = fabricLoaderSelector.getValue() != null
                || neoForgeSelector.getValue() != null
                || quiltLoaderSelector.getValue() != null;
        if (conflictingLoader) {
            suppressLoaderEvents(() -> DownloadSetupUi.clearSelection(
                    optiFineSelector, UiText.tr("download.prompt.select.optifine")));
            optiFineSelector.setDisable(true);
            return;
        }

        optiFineSelector.setDisable(optiFineSelector.getItems().isEmpty());
        if (!optiFineSelector.getItems().isEmpty() && optiFineSelector.getValue() == null) {
            optiFineSelector.setPromptText(UiText.tr("download.prompt.select.optifine"));
        }
    }

    private void updateFabricApiState() {
        boolean hasFabric = fabricLoaderSelector.getValue() != null
                && forgeSelector.getValue() == null
                && neoForgeSelector.getValue() == null
                && quiltLoaderSelector.getValue() == null;
        boolean apiAvailable = hasFabric && fabricApiSupported;
        if (!apiAvailable) {
            DownloadSetupUi.clearSelection(
                    fabricApiSelector, fabricApiSupported
                            ? UiText.tr("download.prompt.fabricFirst")
                            : UiText.tr("download.prompt.empty.fabricApi"));
        } else if (fabricApiSelector.getValue() == null
                && !fabricApiSelector.getItems().isEmpty()) {
            fabricApiSelector.setPromptText(UiText.tr("download.prompt.select.fabricApi"));
        }
        fabricApiSelector.setDisable(!apiAvailable || fabricApiSelector.getItems().isEmpty());
    }

    private void updateQuiltApiState() {
        boolean hasQuilt = quiltLoaderSelector.getValue() != null
                && forgeSelector.getValue() == null
                && neoForgeSelector.getValue() == null
                && fabricLoaderSelector.getValue() == null;
        boolean apiAvailable = hasQuilt && quiltApiSupported;
        if (!apiAvailable) {
            DownloadSetupUi.clearSelection(
                    quiltApiSelector, quiltApiSupported
                            ? UiText.tr("download.prompt.quiltFirst")
                            : UiText.tr("download.prompt.empty.quiltApi"));
        } else if (quiltApiSelector.getValue() == null
                && !quiltApiSelector.getItems().isEmpty()) {
            quiltApiSelector.setPromptText(UiText.tr("download.prompt.select.quiltApi"));
        }
        quiltApiSelector.setDisable(!apiAvailable || quiltApiSelector.getItems().isEmpty());
    }
}
