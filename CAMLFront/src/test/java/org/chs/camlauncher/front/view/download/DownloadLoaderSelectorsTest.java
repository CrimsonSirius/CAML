package org.chs.camlauncher.front.view.download;

import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.loader.fabric.FabricApiVersion;
import org.chs.camlauncher.backend.loader.fabric.FabricLoaderVersion;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersion;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltApiVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltLoaderVersion;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.chs.camlauncher.front.viewmodel.download.DownloadsViewModel;
import org.chs.camlauncher.ui.control.CamlComboBox;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadLoaderSelectorsTest {
    private static final URI URL = URI.create("https://example.invalid/test.jar");

    @TempDir
    Path tempDirectory;

    private UiTextTestScope uiText;

    @BeforeAll
    static void startToolkit() throws Exception {
        FxTestSupport.ensureStarted();
    }

    @BeforeEach
    void initializeUiText() throws Exception {
        uiText = UiTextTestScope.initialize(tempDirectory.resolve("ui"));
    }

    @AfterEach
    void restoreUiText() {
        if (uiText != null) {
            uiText.close();
        }
    }

    @Test
    void clearButtonsRestoreOptiFineAvailabilityAndStandaloneState() throws Exception {
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data"), tempDirectory.resolve("game")))) {
            FrontendServices services = new FrontendServices(backend);
            try {
                onFxThread(() -> {
                    StubDownloadsViewModel controller = new StubDownloadsViewModel(services);
                    AtomicReference<String> autoName = new AtomicReference<>();
                    DownloadLoaderSelectors selectors = new DownloadLoaderSelectors(
                            "1.20.1",
                            controller,
                            new Label("version"),
                            autoName::set,
                            () -> {
                            },
                            (message, error) -> {
                            }
                    );
                    try {
                        VBox root = new VBox(selectors.options());
                        Scene scene = new Scene(root, 900, 820);
                        root.applyCss();
                        root.layout();

                        for (String id : List.of(
                                "download-loader-forge",
                                "download-loader-optifine",
                                "download-loader-fabric",
                                "download-loader-fabric-api",
                                "download-loader-quilt",
                                "download-loader-quilt-api",
                                "download-loader-neoforge")) {
                            assertNotNull(root.lookup("#" + id + "-clear"), id + " clear button");
                        }

                        CamlComboBox<ForgeVersion> forge =
                                combo(root, "download-loader-forge");
                        CamlComboBox<OptiFineVersion> optiFine =
                                combo(root, "download-loader-optifine");
                        CamlComboBox<FabricLoaderVersion> fabric =
                                combo(root, "download-loader-fabric");
                        CamlComboBox<QuiltLoaderVersion> quilt =
                                combo(root, "download-loader-quilt");
                        CamlComboBox<NeoForgeVersion> neoForge =
                                combo(root, "download-loader-neoforge");
                        Button clearForge = button(root, "download-loader-forge");
                        Button clearOptiFine = button(root, "download-loader-optifine");
                        Button clearFabric = button(root, "download-loader-fabric");
                        Button clearQuilt = button(root, "download-loader-quilt");
                        Button clearNeoForge = button(root, "download-loader-neoforge");

                        assertEquals(1, optiFine.getItems().size());
                        assertFalse(optiFine.isDisabled());

                        optiFine.setValue(controller.optiFineVersion);
                        assertInstanceOf(LoaderSpec.OptiFine.class, selectors.selectedLoader());
                        assertEquals("1.20.1-OptiFine-HD_U_I6", autoName.get());

                        forge.setValue(controller.forgeVersion);
                        assertInstanceOf(LoaderSpec.Forge.class, selectors.selectedLoader());
                        assertEquals("1.20.1-forge-47.2.0-optifine-HD_U_I6", autoName.get());
                        assertFalse(clearForge.isDisabled());

                        clearForge.fire();
                        assertNull(forge.getValue());
                        assertSame(controller.optiFineVersion, optiFine.getValue());
                        assertFalse(optiFine.isDisabled());
                        assertInstanceOf(LoaderSpec.OptiFine.class, selectors.selectedLoader());
                        assertEquals("1.20.1-OptiFine-HD_U_I6", autoName.get());

                        clearOptiFine.fire();
                        assertNull(optiFine.getValue());
                        assertInstanceOf(LoaderSpec.Vanilla.class, selectors.selectedLoader());
                        assertEquals("1.20.1", autoName.get());

                        fabric.setValue(controller.fabricVersion);
                        assertNull(optiFine.getValue());
                        assertTrue(optiFine.isDisabled());
                        assertInstanceOf(LoaderSpec.Fabric.class, selectors.selectedLoader());
                        assertFalse(clearFabric.isDisabled());
                        clearFabric.fire();
                        assertNull(fabric.getValue());
                        assertFalse(optiFine.isDisabled());
                        assertEquals(1, optiFine.getItems().size());
                        assertInstanceOf(LoaderSpec.Vanilla.class, selectors.selectedLoader());

                        quilt.setValue(controller.quiltVersion);
                        assertTrue(optiFine.isDisabled());
                        clearQuilt.fire();
                        assertFalse(optiFine.isDisabled());
                        assertInstanceOf(LoaderSpec.Vanilla.class, selectors.selectedLoader());

                        neoForge.setValue(controller.neoForgeVersion);
                        assertTrue(optiFine.isDisabled());
                        clearNeoForge.fire();
                        assertFalse(optiFine.isDisabled());
                        assertInstanceOf(LoaderSpec.Vanilla.class, selectors.selectedLoader());

                        optiFine.setValue(controller.optiFineVersion);
                        assertInstanceOf(LoaderSpec.OptiFine.class, selectors.selectedLoader());
                    } finally {
                        selectors.dispose();
                    }
                    return null;
                });
            } finally {
                services.shutdown();
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> CamlComboBox<T> combo(Node root, String id) {
        CamlComboBox<T> combo = (CamlComboBox<T>) root.lookup("#" + id);
        assertNotNull(combo, id);
        return combo;
    }

    private static Button button(Node root, String selectorId) {
        Button button = (Button) root.lookup("#" + selectorId + "-clear");
        assertNotNull(button, selectorId + "-clear");
        return button;
    }

    private static final class StubDownloadsViewModel extends DownloadsViewModel {
        private final FabricLoaderVersion fabricVersion =
                new FabricLoaderVersion("0.16.10", true);
        private final FabricApiVersion fabricApiVersion =
                new FabricApiVersion("0.100.0", "Fabric API", "0.100.0", URL, "hash", 1, "");
        private final ForgeVersion forgeVersion = new ForgeVersion("1.20.1", "47.2.0", URL);
        private final OptiFineVersion optiFineVersion = new OptiFineVersion(
                "1.20.1", "HD_U", "I6", "OptiFine_1.20.1_HD_U_I6.jar", null, URL);
        private final NeoForgeVersion neoForgeVersion =
                new NeoForgeVersion("1.20.1", "21.0.1", URL);
        private final QuiltLoaderVersion quiltVersion = new QuiltLoaderVersion("0.25.0", 0);
        private final QuiltApiVersion quiltApiVersion =
                new QuiltApiVersion("0.25.0", "Quilt API", "0.25.0", URL, "hash", 1, "");

        StubDownloadsViewModel(FrontendServices context) {
            super(context);
        }

        @Override
        public AsyncTaskHandle<List<FabricLoaderVersion>> fetchFabricLoaderVersions(
                String gameVersion, Consumer<List<FabricLoaderVersion>> onLoaded,
                Consumer<String> onError) {
            onLoaded.accept(List.of(fabricVersion));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<FabricApiVersion>> fetchFabricApiVersions(
                String gameVersion, Consumer<List<FabricApiVersion>> onLoaded,
                Consumer<String> onError) {
            onLoaded.accept(List.of(fabricApiVersion));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<ForgeVersion>> fetchForgeVersions(
                String gameVersion, Consumer<List<ForgeVersion>> onLoaded,
                Consumer<String> onError) {
            onLoaded.accept(List.of(forgeVersion));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<NeoForgeVersion>> fetchNeoForgeVersions(
                String gameVersion, Consumer<List<NeoForgeVersion>> onLoaded,
                Consumer<String> onError) {
            onLoaded.accept(List.of(neoForgeVersion));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<OptiFineVersion>> fetchOptiFineVersions(
                String gameVersion, Consumer<List<OptiFineVersion>> onLoaded,
                Consumer<String> onError) {
            onLoaded.accept(List.of(optiFineVersion));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<QuiltLoaderVersion>> fetchQuiltLoaderVersions(
                String gameVersion, Consumer<List<QuiltLoaderVersion>> onLoaded,
                Consumer<String> onError) {
            onLoaded.accept(List.of(quiltVersion));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<QuiltApiVersion>> fetchQuiltApiVersions(
                String gameVersion, Consumer<List<QuiltApiVersion>> onLoaded,
                Consumer<String> onError) {
            onLoaded.accept(List.of(quiltApiVersion));
            return completed();
        }

        private static <T> AsyncTaskHandle<T> completed() {
            CompletableFuture<T> future = CompletableFuture.completedFuture(null);
            return new AsyncTaskHandle<>(future, future);
        }
    }
}
