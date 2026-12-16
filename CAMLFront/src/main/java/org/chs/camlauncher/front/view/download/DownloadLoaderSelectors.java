package org.chs.camlauncher.front.view.download;

import javafx.scene.Node;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import org.chs.camlauncher.backend.loader.fabric.FabricApiVersion;
import org.chs.camlauncher.backend.loader.fabric.FabricLoaderVersion;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersion;
import org.chs.camlauncher.backend.loader.optifine.OptiFineCompatibility;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltApiVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltLoaderVersion;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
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
    private final DownloadsViewModel controller;
    private final Consumer<String> onAutoName;
    private final Runnable onSelectionChanged;
    private final BiConsumer<String, Boolean> onStatus;
    private final List<AsyncTaskHandle<?>> loaderTasks = new ArrayList<>();
    private final VBox options;
    private final ViewScope scope = new ViewScope();
    private boolean updatingLoaders;

    DownloadLoaderSelectors(String gameVersion, DownloadsViewModel controller,
                            Node versionInfoBar,
                            Consumer<String> onAutoName,
                            Runnable onSelectionChanged,
                            BiConsumer<String, Boolean> onStatus) {
        this.gameVersion = gameVersion;
        this.controller = controller;
        this.onAutoName = onAutoName;
        this.onSelectionChanged = onSelectionChanged;
        this.onStatus = onStatus;
        configureSelectors();
        loadLoaderVersions();
        options = new VBox(
                versionInfoBar,
                DownloadSetupUi.optionBar(UiText.tr("download.setup.option.forge"), forgeSelector),
                DownloadSetupUi.optionBar(UiText.tr("download.setup.option.optifine"), optiFineSelector),
                DownloadSetupUi.optionBar(UiText.tr("download.setup.option.fabric"), fabricLoaderSelector),
                DownloadSetupUi.optionBar(UiText.tr("download.setup.option.fabricApi"), fabricApiSelector),
                DownloadSetupUi.optionBar(UiText.tr("download.setup.option.quilt"), quiltLoaderSelector),
                DownloadSetupUi.optionBar(UiText.tr("download.setup.option.quiltApi"), quiltApiSelector),
                DownloadSetupUi.optionBar(UiText.tr("download.setup.option.neoforge"), neoForgeSelector)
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

    void refresh() {
        if (scope.isClosed()) {
            return;
        }
        cancelLoaderTasks();
        updatingLoaders = true;
        DownloadSetupUi.resetSelector(fabricLoaderSelector, UiText.tr("download.prompt.loading.fabric"));
        DownloadSetupUi.resetSelector(fabricApiSelector, UiText.tr("download.prompt.fabricFirst"));
        DownloadSetupUi.resetSelector(forgeSelector, UiText.tr("download.prompt.loading.forge"));
        DownloadSetupUi.resetSelector(optiFineSelector, UiText.tr("download.prompt.select.optifine"));
        DownloadSetupUi.resetSelector(neoForgeSelector, UiText.tr("download.prompt.loading.neoforge"));
        DownloadSetupUi.resetSelector(quiltLoaderSelector, UiText.tr("download.prompt.loading.quilt"));
        DownloadSetupUi.resetSelector(quiltApiSelector, UiText.tr("download.prompt.quiltFirst"));
        updatingLoaders = false;
        updateFabricApiState();
        updateOptiFineState();
        updateQuiltApiState();
        loadLoaderVersions();
    }

    void dispose() {
        cancelLoaderTasks();
        scope.close();
    }

    private void configureSelectors() {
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
            onSelectionChanged.run();
            if (loader == null) {
                updateFabricApiState();
                return;
            }
            clearOtherLoaders(fabricLoaderSelector);
            updateFabricApiState();
            onAutoName.accept("fabric-loader-" + loader.version() + "-" + gameVersion);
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
            onSelectionChanged.run();
            if (forge == null) {
                updateFabricApiState();
                updateOptiFineState();
                updateQuiltApiState();
                OptiFineVersion standalone = optiFineSelector.getValue();
                onAutoName.accept(standalone == null
                        ? gameVersion : standaloneOptiFineName(standalone));
                return;
            }
            OptiFineVersion optiFine = optiFineSelector.getValue();
            if (optiFine != null && !OptiFineCompatibility.isForgeCompatible(forge, optiFine)) {
                updatingLoaders = true;
                DownloadSetupUi.clearSelection(
                        optiFineSelector, UiText.tr("download.prompt.select.optifine"));
                updatingLoaders = false;
                updateOptiFineState();
                onAutoName.accept(forge.versionId());
                onStatus.accept(ErrorText.translate(
                        OptiFineCompatibility.incompatibleError(forge, optiFine)), true);
                return;
            }
            updatingLoaders = true;
            DownloadSetupUi.clearSelection(
                    fabricLoaderSelector, UiText.tr("download.prompt.select.fabric"));
            DownloadSetupUi.clearSelection(
                    fabricApiSelector, UiText.tr("download.prompt.fabricFirst"));
            DownloadSetupUi.clearSelection(
                    neoForgeSelector, UiText.tr("download.prompt.select.neoforge"));
            DownloadSetupUi.clearSelection(
                    quiltLoaderSelector, UiText.tr("download.prompt.select.quilt"));
            DownloadSetupUi.clearSelection(
                    quiltApiSelector, UiText.tr("download.prompt.quiltFirst"));
            updatingLoaders = false;
            updateFabricApiState();
            updateOptiFineState();
            updateQuiltApiState();
            onAutoName.accept(forge.versionId()
                    + (optiFine == null ? "" : "-optifine-" + optiFine.version()));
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
                onSelectionChanged.run();
                onAutoName.accept(forge == null ? gameVersion : forge.versionId());
                return;
            }
            if (forge == null) {
                clearOtherLoaders(optiFineSelector);
                updateFabricApiState();
                updateQuiltApiState();
                onSelectionChanged.run();
                onAutoName.accept(standaloneOptiFineName(optiFine));
                return;
            }
            if (!OptiFineCompatibility.isForgeCompatible(forge, optiFine)) {
                ForgeVersion compatible = forgeSelector.getItems().stream()
                        .filter(candidate -> OptiFineCompatibility.isForgeCompatible(candidate, optiFine))
                        .findFirst()
                        .orElse(null);
                if (compatible == null) {
                    DownloadSetupUi.clearSelection(
                            optiFineSelector, UiText.tr("download.setup.noCompatibleOptiFine"));
                    onStatus.accept(ErrorText.translate(
                            OptiFineCompatibility.incompatibleError(forge, optiFine)), true);
                    return;
                }
                updatingLoaders = true;
                forgeSelector.setValue(compatible);
                updatingLoaders = false;
                forge = compatible;
                onStatus.accept(UiText.tr(
                        "download.setup.optifineSwitched", compatible.version()), false);
            }
            onAutoName.accept(forge.versionId() + "-optifine-" + optiFine.version());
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
            if (updatingLoaders || neoForge == null) {
                return;
            }
            onSelectionChanged.run();
            updatingLoaders = true;
            DownloadSetupUi.clearSelection(
                    forgeSelector, UiText.tr("download.prompt.select.forge"));
            DownloadSetupUi.clearSelection(
                    fabricLoaderSelector, UiText.tr("download.prompt.select.fabric"));
            DownloadSetupUi.clearSelection(
                    fabricApiSelector, UiText.tr("download.prompt.fabricFirst"));
            DownloadSetupUi.clearSelection(
                    optiFineSelector, UiText.tr("download.prompt.select.optifine"));
            DownloadSetupUi.clearSelection(
                    quiltLoaderSelector, UiText.tr("download.prompt.select.quilt"));
            DownloadSetupUi.clearSelection(
                    quiltApiSelector, UiText.tr("download.prompt.quiltFirst"));
            updatingLoaders = false;
            updateFabricApiState();
            updateOptiFineState();
            updateQuiltApiState();
            onAutoName.accept(neoForge.versionId());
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
            onSelectionChanged.run();
            if (loader == null) {
                updateQuiltApiState();
                return;
            }
            clearOtherLoaders(quiltLoaderSelector);
            updateFabricApiState();
            updateQuiltApiState();
            onAutoName.accept("quilt-loader-" + loader.version() + "-" + gameVersion);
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
    }

    private void clearOtherLoaders(CamlComboBox<?> selected) {
        updatingLoaders = true;
        if (selected != forgeSelector) {
            DownloadSetupUi.clearSelection(
                    forgeSelector, UiText.tr("download.prompt.select.forge"));
        }
        if (selected != neoForgeSelector) {
            DownloadSetupUi.clearSelection(
                    neoForgeSelector, UiText.tr("download.prompt.select.neoforge"));
        }
        if (selected != fabricLoaderSelector) {
            DownloadSetupUi.clearSelection(
                    fabricLoaderSelector, UiText.tr("download.prompt.select.fabric"));
            DownloadSetupUi.clearSelection(
                    fabricApiSelector, UiText.tr("download.prompt.fabricFirst"));
        }
        if (selected != forgeSelector && selected != optiFineSelector) {
            DownloadSetupUi.clearSelection(
                    optiFineSelector, UiText.tr("download.prompt.select.optifine"));
        }
        if (selected != quiltLoaderSelector) {
            DownloadSetupUi.clearSelection(
                    quiltLoaderSelector, UiText.tr("download.prompt.select.quilt"));
            DownloadSetupUi.clearSelection(
                    quiltApiSelector, UiText.tr("download.prompt.quiltFirst"));
        }
        updatingLoaders = false;
        updateOptiFineState();
        updateQuiltApiState();
    }

    private void loadLoaderVersions() {
        loaderTasks.add(controller.fetchFabricLoaderVersions(gameVersion, this::showFabricLoaders,
                message -> fabricLoaderSelector.setPromptText(
                        UiText.tr("download.prompt.error.fabric"))));
        loaderTasks.add(controller.fetchFabricApiVersions(gameVersion, this::showFabricApiVersions,
                message -> fabricApiSelector.setPromptText(
                        UiText.tr("download.prompt.error.fabricApi"))));
        loaderTasks.add(controller.fetchForgeVersions(gameVersion, this::showForgeVersions,
                message -> forgeSelector.setPromptText(
                        UiText.tr("download.prompt.error.forge"))));
        loaderTasks.add(controller.fetchNeoForgeVersions(gameVersion, this::showNeoForgeVersions,
                message -> neoForgeSelector.setPromptText(
                        UiText.tr("download.prompt.error.neoforge"))));
        loaderTasks.add(controller.fetchOptiFineVersions(gameVersion, this::showOptiFineVersions,
                message -> {
                    optiFineSelector.setPromptText(UiText.tr("download.prompt.error.optifine"));
                    optiFineSelector.setDisable(true);
                }));
        loaderTasks.add(controller.fetchQuiltLoaderVersions(gameVersion, this::showQuiltLoaders,
                message -> quiltLoaderSelector.setPromptText(
                        UiText.tr("download.prompt.error.quilt"))));
        loaderTasks.add(controller.fetchQuiltApiVersions(gameVersion, this::showQuiltApiVersions,
                message -> quiltApiSelector.setPromptText(
                        UiText.tr("download.prompt.error.quiltApi"))));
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
        boolean conflictingLoader = fabricLoaderSelector.getValue() != null
                || neoForgeSelector.getValue() != null
                || quiltLoaderSelector.getValue() != null;
        if (conflictingLoader) {
            DownloadSetupUi.clearSelection(
                    optiFineSelector, UiText.tr("download.prompt.select.optifine"));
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
        if (!hasFabric) {
            DownloadSetupUi.clearSelection(
                    fabricApiSelector, UiText.tr("download.prompt.fabricFirst"));
        } else if (fabricApiSelector.getValue() == null && !fabricApiSelector.getItems().isEmpty()) {
            fabricApiSelector.setPromptText(UiText.tr("download.prompt.select.fabricApi"));
        }
        fabricApiSelector.setDisable(!hasFabric || fabricApiSelector.getItems().isEmpty());
    }

    private void updateQuiltApiState() {
        boolean hasQuilt = quiltLoaderSelector.getValue() != null
                && forgeSelector.getValue() == null
                && neoForgeSelector.getValue() == null
                && fabricLoaderSelector.getValue() == null;
        if (!hasQuilt) {
            DownloadSetupUi.clearSelection(
                    quiltApiSelector, UiText.tr("download.prompt.quiltFirst"));
        } else if (quiltApiSelector.getValue() == null && !quiltApiSelector.getItems().isEmpty()) {
            quiltApiSelector.setPromptText(UiText.tr("download.prompt.select.quiltApi"));
        }
        quiltApiSelector.setDisable(!hasQuilt || quiltApiSelector.getItems().isEmpty());
    }
}
