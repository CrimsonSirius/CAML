package org.chs.camlauncher.front.view.download;

import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadPolicy;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.download.source.DownloadSourceSnapshot;
import org.chs.camlauncher.backend.instance.name.InstanceNameCheck;
import org.chs.camlauncher.backend.loader.fabric.FabricApiVersion;
import org.chs.camlauncher.backend.loader.fabric.FabricLoaderVersion;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.loader.neoforge.NeoForgeVersion;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltApiVersion;
import org.chs.camlauncher.backend.loader.quilt.QuiltLoaderVersion;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.download.DownloadsViewModel;
import org.chs.camlauncher.ui.control.CamlComboBox;
import org.chs.camlauncher.ui.control.CamlTextField;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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

    @Test
    void refreshUsesOneSnapshotBatchAndIgnoresStaleCallbacks() throws Exception {
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-batch"), tempDirectory.resolve("game-batch")))) {
            FrontendServices services = new FrontendServices(backend);
            try {
                DownloadTaskSnapshot snapshotA = snapshot(1);
                DownloadTaskSnapshot snapshotB = snapshot(2);
                ControlledDownloadsViewModel controller =
                        new ControlledDownloadsViewModel(services);
                controller.currentSnapshot = snapshotA;
                controller.deferChecks = true;
                Harness harness = createHarness(controller, tempDirectory.resolve("game-batch"));

                assertEquals(1, controller.captureCalls);
                assertEquals(7, controller.queries.size());
                for (PendingQuery query : controller.queries) {
                    assertSame(snapshotA, query.snapshot);
                }
                assertEquals(snapshotA.sourceRevision(),
                        harness.selectors.batchSourceRevision());
                List<PendingQuery> firstBatch = List.copyOf(controller.queries);

                PendingCheck initialCheck = requireCheck(controller);
                onFxThread(() -> {
                    initialCheck.complete(InstanceNameCheck.valid());
                    return null;
                });
                onFxThread(() -> {
                    assertEquals("1.20.1", harness.nameField.availableName());
                    completeAll(controller, firstBatch);
                    CamlComboBox<OptiFineVersion> optiFine =
                            combo(harness.root, "download-loader-optifine");
                    optiFine.setValue(controller.optiFineVersion);
                    return null;
                });
                assertEquals("1.20.1-OptiFine-HD_U_I6", harness.autoName.get());
                onFxThread(() -> {
                    assertEquals("1.20.1-OptiFine-HD_U_I6", harness.nameField.text());
                    return null;
                });

                controller.currentSnapshot = snapshotB;
                onFxThread(() -> {
                    harness.selectors.refresh();
                    return null;
                });

                assertEquals(2, controller.captureCalls);
                assertEquals(14, controller.queries.size());
                List<PendingQuery> secondBatch = List.copyOf(controller.queries.subList(7, 14));
                for (PendingQuery query : secondBatch) {
                    assertSame(snapshotB, query.snapshot);
                }
                assertEquals(snapshotB.sourceRevision(),
                        harness.selectors.batchSourceRevision());
                for (PendingQuery query : firstBatch) {
                    assertTrue(query.handle.isCancelled());
                }
                onFxThread(() -> {
                    assertEquals("", harness.nameField.availableName());
                    assertEquals("1.20.1", harness.nameField.text());
                    CamlComboBox<FabricLoaderVersion> fabric =
                            combo(harness.root, "download-loader-fabric");
                    CamlComboBox<OptiFineVersion> optiFine =
                            combo(harness.root, "download-loader-optifine");
                    assertTrue(fabric.getItems().isEmpty());
                    assertTrue(optiFine.isDisabled());

                    String promptAfterRefresh = fabric.getPromptText();
                    completeOne(firstBatch.get(0), controller);
                    firstBatch.get(1).fail("late failure");
                    assertTrue(fabric.getItems().isEmpty());
                    assertEquals(promptAfterRefresh, fabric.getPromptText());
                    assertTrue(optiFine.isDisabled());

                    completeAll(controller, secondBatch);
                    assertFalse(fabric.getItems().isEmpty());
                    assertFalse(optiFine.isDisabled());
                    return null;
                });

                onFxThread(() -> {
                    harness.selectors.refresh();
                    return null;
                });
                assertEquals(3, controller.captureCalls);
                List<PendingQuery> thirdBatch = List.copyOf(controller.queries.subList(14, 21));
                onFxThread(() -> {
                    harness.selectors.dispose();
                    harness.nameField.dispose();
                    completeOne(thirdBatch.get(0), controller);
                    thirdBatch.get(1).fail("after dispose");
                    CamlComboBox<FabricLoaderVersion> fabric =
                            combo(harness.root, "download-loader-fabric");
                    assertTrue(fabric.getItems().isEmpty());
                    harness.selectors.refresh();
                    return null;
                });
                assertEquals(3, controller.captureCalls);
            } finally {
                services.shutdown();
            }
        }
    }

    @Test
    void apiSelectionChangesNotifySelectionChange() throws Exception {
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-api"), tempDirectory.resolve("game-api")))) {
            FrontendServices services = new FrontendServices(backend);
            try {
                ControlledDownloadsViewModel controller =
                        new ControlledDownloadsViewModel(services);
                controller.currentSnapshot = snapshot(1);
                controller.deferChecks = true;
                Harness harness = createHarness(controller, tempDirectory.resolve("game-api"));
                List<PendingQuery> batch = List.copyOf(controller.queries);

                onFxThread(() -> {
                    completeAll(controller, batch);
                    CamlComboBox<FabricLoaderVersion> fabric =
                            combo(harness.root, "download-loader-fabric");
                    CamlComboBox<FabricApiVersion> fabricApi =
                            combo(harness.root, "download-loader-fabric-api");
                    fabric.setValue(controller.fabricVersion);
                    int afterFabric = harness.selectionChanges.get();
                    fabricApi.setValue(controller.fabricApiVersion);
                    assertTrue(harness.selectionChanges.get() > afterFabric);

                    CamlComboBox<QuiltLoaderVersion> quilt =
                            combo(harness.root, "download-loader-quilt");
                    CamlComboBox<QuiltApiVersion> quiltApi =
                            combo(harness.root, "download-loader-quilt-api");
                    quilt.setValue(controller.quiltVersion);
                    int afterQuilt = harness.selectionChanges.get();
                    quiltApi.setValue(controller.quiltApiVersion);
                    assertTrue(harness.selectionChanges.get() > afterQuilt);
                    return null;
                });

                onFxThread(() -> {
                    harness.selectors.dispose();
                    harness.nameField.dispose();
                    return null;
                });
            } finally {
                services.shutdown();
            }
        }
    }

    @Test
    void refreshInvalidatesPendingNameCheckAndPreservesManualName() throws Exception {
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-name"), tempDirectory.resolve("game-name")))) {
            FrontendServices services = new FrontendServices(backend);
            try {
                ControlledDownloadsViewModel controller =
                        new ControlledDownloadsViewModel(services);
                controller.currentSnapshot = snapshot(1);
                controller.deferChecks = true;
                Harness harness = createHarness(controller, tempDirectory.resolve("game-name"));
                List<PendingQuery> initialBatch = List.copyOf(controller.queries);

                PendingCheck initialCheck = requireCheck(controller);
                onFxThread(() -> {
                    initialCheck.complete(InstanceNameCheck.valid());
                    completeAll(controller, initialBatch);
                    CamlComboBox<OptiFineVersion> optiFine =
                            combo(harness.root, "download-loader-optifine");
                    optiFine.setValue(controller.optiFineVersion);
                    assertEquals("1.20.1-OptiFine-HD_U_I6", harness.autoName.get());
                    textField(harness.nameField).setText("manual-name");
                    return null;
                });
                PendingCheck staleCheck = requireCheck(controller);
                onFxThread(() -> {
                    assertEquals("", harness.nameField.availableName());
                    harness.selectors.refresh();
                    return null;
                });
                PendingCheck currentCheck = requireCheck(controller);

                onFxThread(() -> {
                    staleCheck.complete(InstanceNameCheck.valid());
                    assertEquals("", harness.nameField.availableName());
                    currentCheck.complete(InstanceNameCheck.valid());
                    assertEquals("manual-name", harness.nameField.availableName());
                    assertEquals("manual-name", harness.nameField.text());
                    assertInstanceOf(LoaderSpec.Vanilla.class,
                            harness.selectors.selectedLoader());
                    return null;
                });
            } finally {
                services.shutdown();
            }
        }
    }

    @Test
    void lowVersionDisablesUnsupportedLoadersAndSkipsTheirRequests() throws Exception {
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-low"), tempDirectory.resolve("game-low")))) {
            FrontendServices services = new FrontendServices(backend);
            try {
                ControlledDownloadsViewModel controller =
                        new ControlledDownloadsViewModel(services);
                controller.currentSnapshot = snapshot(1);
                controller.deferChecks = true;
                Harness harness = createHarness(controller, tempDirectory.resolve("game-low"), "1.13.2");
                assertEquals(List.of("forge", "optifine"), queryKinds(controller));
                List<PendingQuery> batch = List.copyOf(controller.queries);

                onFxThread(() -> {
                    completeAll(controller, batch);
                    assertTrue(combo(harness.root, "download-loader-fabric").isDisabled());
                    assertTrue(combo(harness.root, "download-loader-fabric-api").isDisabled());
                    assertTrue(combo(harness.root, "download-loader-quilt").isDisabled());
                    assertTrue(combo(harness.root, "download-loader-quilt-api").isDisabled());
                    assertTrue(combo(harness.root, "download-loader-neoforge").isDisabled());
                    assertFalse(combo(harness.root, "download-loader-forge").isDisabled());
                    assertFalse(combo(harness.root, "download-loader-optifine").isDisabled());
                    assertTrue(button(harness.root, "download-loader-fabric").isDisabled());
                    assertTrue(button(harness.root, "download-loader-quilt").isDisabled());
                    assertTrue(button(harness.root, "download-loader-neoforge").isDisabled());
                    return null;
                });
                onFxThread(() -> {
                    harness.selectors.dispose();
                    harness.nameField.dispose();
                    return null;
                });
            } finally {
                services.shutdown();
            }
        }
    }

    @Test
    void versionsWithoutSupportedLoadersDisableAllLoadersAndSkipRequests() throws Exception {
        List<String> selectorIds = List.of(
                "download-loader-forge",
                "download-loader-optifine",
                "download-loader-fabric",
                "download-loader-fabric-api",
                "download-loader-quilt",
                "download-loader-quilt-api",
                "download-loader-neoforge"
        );
        int index = 0;
        for (String gameVersion : List.of("1.1", "1.5.1", "1.RV-Pre1", "3D Shareware v1.34")) {
            Path data = tempDirectory.resolve("data-special-" + index);
            Path game = tempDirectory.resolve("game-special-" + index);
            try (CAMLBackend backend = new CAMLBackend(new BackendConfig(data, game))) {
                FrontendServices services = new FrontendServices(backend);
                try {
                    ControlledDownloadsViewModel controller =
                            new ControlledDownloadsViewModel(services);
                    controller.currentSnapshot = snapshot(1);
                    controller.deferChecks = true;
                    Harness harness = createHarness(controller, game, gameVersion);
                    assertTrue(controller.queries.isEmpty(), gameVersion);

                    onFxThread(() -> {
                        for (String id : selectorIds) {
                            assertTrue(combo(harness.root, id).isDisabled(),
                                    gameVersion + " " + id);
                            assertTrue(button(harness.root, id).isDisabled(),
                                    gameVersion + " " + id + " clear");
                        }
                        return null;
                    });

                    onFxThread(() -> {
                        harness.selectors.dispose();
                        harness.nameField.dispose();
                        return null;
                    });
                } finally {
                    services.shutdown();
                }
            }
            index++;
        }
    }

    @Test
    void loaderSupportFacadeMatchesBackendRulesForUnsupportedVersions() throws Exception {
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-facade"), tempDirectory.resolve("game-facade")))) {
            FrontendServices services = new FrontendServices(backend);
            try {
                onFxThread(() -> {
                    DownloadsViewModel viewModel = new DownloadsViewModel(services);
                    List<String> loaders = List.of(
                            "fabric",
                            "fabric-api",
                            "quilt",
                            "quilt-api",
                            "forge",
                            "neoforge",
                            "optifine"
                    );
                    for (String gameVersion : List.of(
                            "1.1", "1.5.1", "1.RV-Pre1", "3D Shareware v1.34")) {
                        for (String loader : loaders) {
                            boolean backendSupported =
                                    backend.downloads().isLoaderSupported(loader, gameVersion);
                            assertFalse(backendSupported, gameVersion + " " + loader);
                            assertEquals(backendSupported,
                                    viewModel.isLoaderSupported(loader, gameVersion),
                                    gameVersion + " " + loader);
                        }
                    }
                    for (String loader : loaders) {
                        assertEquals(
                                backend.downloads().isLoaderSupported(loader, "18w43b"),
                                viewModel.isLoaderSupported(loader, "18w43b"),
                                "18w43b " + loader
                        );
                    }
                    return null;
                });
            } finally {
                services.shutdown();
            }
        }
    }

    @Test
    void quiltApiStaysDisabledWhenOnlyLoaderMinimumIsMet() throws Exception {
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-quilt-api"), tempDirectory.resolve("game-quilt-api")))) {
            FrontendServices services = new FrontendServices(backend);
            try {
                ControlledDownloadsViewModel controller =
                        new ControlledDownloadsViewModel(services);
                controller.currentSnapshot = snapshot(1);
                controller.deferChecks = true;
                Harness harness = createHarness(controller,
                        tempDirectory.resolve("game-quilt-api"), "1.18.1");
                assertEquals(List.of("fabric-loader", "fabric-api", "forge", "optifine", "quilt-loader"),
                        queryKinds(controller));
                List<PendingQuery> batch = List.copyOf(controller.queries);

                onFxThread(() -> {
                    completeAll(controller, batch);
                    CamlComboBox<QuiltLoaderVersion> quilt =
                            combo(harness.root, "download-loader-quilt");
                    CamlComboBox<QuiltApiVersion> quiltApi =
                            combo(harness.root, "download-loader-quilt-api");
                    assertFalse(quilt.isDisabled());
                    assertTrue(quiltApi.isDisabled());
                    assertTrue(combo(harness.root, "download-loader-neoforge").isDisabled());
                    quilt.setValue(controller.quiltVersion);
                    assertTrue(quiltApi.isDisabled());
                    return null;
                });
                onFxThread(() -> {
                    harness.selectors.dispose();
                    harness.nameField.dispose();
                    return null;
                });
            } finally {
                services.shutdown();
            }
        }
    }

    @Test
    void snapshotMinimumsAreAppliedPerLoader() throws Exception {
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-snapshot"), tempDirectory.resolve("game-snapshot")))) {
            FrontendServices services = new FrontendServices(backend);
            try {
                ControlledDownloadsViewModel controller =
                        new ControlledDownloadsViewModel(services);
                controller.currentSnapshot = snapshot(1);
                controller.deferChecks = true;
                Harness harness = createHarness(controller,
                        tempDirectory.resolve("game-snapshot"), "18w43b");
                assertEquals(List.of("fabric-loader"), queryKinds(controller));
                List<PendingQuery> batch = List.copyOf(controller.queries);

                onFxThread(() -> {
                    completeAll(controller, batch);
                    CamlComboBox<FabricLoaderVersion> fabric =
                            combo(harness.root, "download-loader-fabric");
                    CamlComboBox<FabricApiVersion> fabricApi =
                            combo(harness.root, "download-loader-fabric-api");
                    assertFalse(fabric.isDisabled());
                    assertTrue(fabricApi.isDisabled());
                    assertTrue(combo(harness.root, "download-loader-forge").isDisabled());
                    assertTrue(combo(harness.root, "download-loader-neoforge").isDisabled());
                    assertTrue(combo(harness.root, "download-loader-quilt").isDisabled());
                    assertTrue(combo(harness.root, "download-loader-optifine").isDisabled());
                    fabric.setValue(controller.fabricVersion);
                    assertTrue(fabricApi.isDisabled());
                    return null;
                });
                onFxThread(() -> {
                    harness.selectors.dispose();
                    harness.nameField.dispose();
                    return null;
                });
            } finally {
                services.shutdown();
            }
        }
    }

    private static DownloadTaskSnapshot snapshot(long revision) {
        return DownloadTaskSnapshot.of(DownloadPolicy.defaults(),
                DownloadSourceSnapshot.create(DownloadSourceMode.OFFICIAL, ""), revision);
    }

    private static Harness createHarness(ControlledDownloadsViewModel controller,
                                         Path gameDirectory) throws Exception {
        return createHarness(controller, gameDirectory, "1.20.1");
    }

    private static Harness createHarness(ControlledDownloadsViewModel controller,
                                         Path gameDirectory,
                                         String gameVersion) throws Exception {
        return onFxThread(() -> {
            AtomicReference<DownloadLoaderSelectors> selectorsRef = new AtomicReference<>();
            AtomicReference<String> autoName = new AtomicReference<>();
            AtomicInteger selectionChanges = new AtomicInteger();
            List<String> statuses = new ArrayList<>();
            LaunchSettings launchSettings = new LaunchSettings(
                    2048, gameDirectory, false, gameVersion,
                    JavaSelectionMode.AUTO, null, false, "");
            DownloadInstanceNameField nameField = new DownloadInstanceNameField(
                    gameVersion, gameVersion, controller, launchSettings,
                    () -> {
                        DownloadLoaderSelectors selectors = selectorsRef.get();
                        return selectors != null && selectors.hasLoaderSelected();
                    },
                    available -> {
                    });
            DownloadLoaderSelectors selectors = new DownloadLoaderSelectors(
                    gameVersion, controller, new Label("version"),
                    name -> {
                        autoName.set(name);
                        nameField.autoUpdate(name);
                    },
                    () -> {
                        selectionChanges.incrementAndGet();
                        nameField.scheduleCheck();
                    },
                    (message, error) -> statuses.add(message));
            selectorsRef.set(selectors);
            VBox root = new VBox(selectors.options(), nameField.input());
            Scene scene = new Scene(root, 900, 820);
            root.applyCss();
            root.layout();
            return new Harness(controller, nameField, selectors, root,
                    autoName, selectionChanges, statuses);
        });
    }

    private static List<String> queryKinds(ControlledDownloadsViewModel controller) {
        return controller.queries.stream().map(query -> query.kind).toList();
    }

    private static PendingCheck requireCheck(ControlledDownloadsViewModel controller)
            throws InterruptedException {
        PendingCheck check = controller.checkQueue.poll(5, TimeUnit.SECONDS);
        assertNotNull(check, "instance name check was not requested");
        return check;
    }

    private static CamlTextField textField(DownloadInstanceNameField field) {
        return (CamlTextField) field.input().getChildren().get(0);
    }

    @SuppressWarnings("unchecked")
    private static void completeOne(PendingQuery query, ControlledDownloadsViewModel controller) {
        Object value = switch (query.kind) {
            case "fabric-loader" -> List.of(controller.fabricVersion);
            case "fabric-api" -> List.of(controller.fabricApiVersion);
            case "forge" -> List.of(controller.forgeVersion);
            case "neoforge" -> List.of(controller.neoForgeVersion);
            case "optifine" -> List.of(controller.optiFineVersion);
            case "quilt-loader" -> List.of(controller.quiltVersion);
            case "quilt-api" -> List.of(controller.quiltApiVersion);
            default -> throw new AssertionError(query.kind);
        };
        query.succeed(value);
    }

    private static void completeAll(ControlledDownloadsViewModel controller,
                                    List<PendingQuery> queries) {
        for (PendingQuery query : queries) {
            completeOne(query, controller);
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

    private record Harness(
            ControlledDownloadsViewModel controller,
            DownloadInstanceNameField nameField,
            DownloadLoaderSelectors selectors,
            VBox root,
            AtomicReference<String> autoName,
            AtomicInteger selectionChanges,
            List<String> statuses
    ) {
    }

    private record PendingCheck(String name, Consumer<InstanceNameCheck> onChecked) {
        void complete(InstanceNameCheck check) {
            onChecked.accept(check);
        }
    }

    private static final class PendingQuery {
        private final String kind;
        private final DownloadTaskSnapshot snapshot;
        private final AsyncTaskHandle<?> handle;
        private final Consumer<Object> onLoaded;
        private final Consumer<String> onError;

        private PendingQuery(String kind, DownloadTaskSnapshot snapshot,
                             AsyncTaskHandle<?> handle, Consumer<Object> onLoaded,
                             Consumer<String> onError) {
            this.kind = kind;
            this.snapshot = snapshot;
            this.handle = handle;
            this.onLoaded = onLoaded;
            this.onError = onError;
        }

        private void succeed(Object value) {
            onLoaded.accept(value);
        }

        private void fail(String message) {
            onError.accept(message);
        }
    }

    private static final class ControlledDownloadsViewModel extends DownloadsViewModel {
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
        private final List<PendingQuery> queries = new ArrayList<>();
        private final LinkedBlockingQueue<PendingCheck> checkQueue = new LinkedBlockingQueue<>();
        private DownloadTaskSnapshot currentSnapshot = DownloadTaskSnapshot.defaults();
        private boolean deferChecks;
        private int captureCalls;

        private ControlledDownloadsViewModel(FrontendServices context) {
            super(context);
        }

        @Override
        public DownloadTaskSnapshot captureTaskSnapshot() {
            captureCalls++;
            return currentSnapshot;
        }

        @Override
        public AsyncTaskHandle<InstanceNameCheck> checkInstanceName(
                Path gameDirectory, String instanceId,
                Consumer<InstanceNameCheck> onChecked, Consumer<String> onError) {
            if (deferChecks) {
                checkQueue.add(new PendingCheck(instanceId, onChecked));
            } else {
                onChecked.accept(InstanceNameCheck.valid());
            }
            CompletableFuture<InstanceNameCheck> future = new CompletableFuture<>();
            return new AsyncTaskHandle<>(future, future);
        }

        @Override
        public AsyncTaskHandle<List<FabricLoaderVersion>> fetchFabricLoaderVersions(
                String gameVersion, Consumer<List<FabricLoaderVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchFabricLoaderVersions(gameVersion, captureTaskSnapshot(),
                    onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<FabricLoaderVersion>> fetchFabricLoaderVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<FabricLoaderVersion>> onLoaded, Consumer<String> onError) {
            return query("fabric-loader", snapshot, onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<FabricApiVersion>> fetchFabricApiVersions(
                String gameVersion, Consumer<List<FabricApiVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchFabricApiVersions(gameVersion, captureTaskSnapshot(), onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<FabricApiVersion>> fetchFabricApiVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<FabricApiVersion>> onLoaded, Consumer<String> onError) {
            return query("fabric-api", snapshot, onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<ForgeVersion>> fetchForgeVersions(
                String gameVersion, Consumer<List<ForgeVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchForgeVersions(gameVersion, captureTaskSnapshot(), onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<ForgeVersion>> fetchForgeVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<ForgeVersion>> onLoaded, Consumer<String> onError) {
            return query("forge", snapshot, onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<NeoForgeVersion>> fetchNeoForgeVersions(
                String gameVersion, Consumer<List<NeoForgeVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchNeoForgeVersions(gameVersion, captureTaskSnapshot(), onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<NeoForgeVersion>> fetchNeoForgeVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<NeoForgeVersion>> onLoaded, Consumer<String> onError) {
            return query("neoforge", snapshot, onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<OptiFineVersion>> fetchOptiFineVersions(
                String gameVersion, Consumer<List<OptiFineVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchOptiFineVersions(gameVersion, captureTaskSnapshot(), onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<OptiFineVersion>> fetchOptiFineVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<OptiFineVersion>> onLoaded, Consumer<String> onError) {
            return query("optifine", snapshot, onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<QuiltLoaderVersion>> fetchQuiltLoaderVersions(
                String gameVersion, Consumer<List<QuiltLoaderVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchQuiltLoaderVersions(gameVersion, captureTaskSnapshot(), onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<QuiltLoaderVersion>> fetchQuiltLoaderVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<QuiltLoaderVersion>> onLoaded, Consumer<String> onError) {
            return query("quilt-loader", snapshot, onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<QuiltApiVersion>> fetchQuiltApiVersions(
                String gameVersion, Consumer<List<QuiltApiVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchQuiltApiVersions(gameVersion, captureTaskSnapshot(), onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<QuiltApiVersion>> fetchQuiltApiVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<QuiltApiVersion>> onLoaded, Consumer<String> onError) {
            return query("quilt-api", snapshot, onLoaded, onError);
        }

        @SuppressWarnings("unchecked")
        private <T> AsyncTaskHandle<List<T>> query(
                String kind, DownloadTaskSnapshot snapshot,
                Consumer<List<T>> onLoaded, Consumer<String> onError) {
            CompletableFuture<List<T>> future = new CompletableFuture<>();
            AsyncTaskHandle<List<T>> handle = new AsyncTaskHandle<>(future, future);
            queries.add(new PendingQuery(kind, snapshot, handle,
                    value -> onLoaded.accept((List<T>) value), onError));
            return handle;
        }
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
        public DownloadTaskSnapshot captureTaskSnapshot() {
            return DownloadTaskSnapshot.defaults();
        }

        @Override
        public AsyncTaskHandle<List<FabricLoaderVersion>> fetchFabricLoaderVersions(
                String gameVersion, Consumer<List<FabricLoaderVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchFabricLoaderVersions(gameVersion, captureTaskSnapshot(),
                    onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<FabricLoaderVersion>> fetchFabricLoaderVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<FabricLoaderVersion>> onLoaded, Consumer<String> onError) {
            onLoaded.accept(List.of(fabricVersion));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<FabricApiVersion>> fetchFabricApiVersions(
                String gameVersion, Consumer<List<FabricApiVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchFabricApiVersions(gameVersion, captureTaskSnapshot(), onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<FabricApiVersion>> fetchFabricApiVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<FabricApiVersion>> onLoaded, Consumer<String> onError) {
            onLoaded.accept(List.of(fabricApiVersion));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<ForgeVersion>> fetchForgeVersions(
                String gameVersion, Consumer<List<ForgeVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchForgeVersions(gameVersion, captureTaskSnapshot(), onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<ForgeVersion>> fetchForgeVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<ForgeVersion>> onLoaded, Consumer<String> onError) {
            onLoaded.accept(List.of(forgeVersion));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<NeoForgeVersion>> fetchNeoForgeVersions(
                String gameVersion, Consumer<List<NeoForgeVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchNeoForgeVersions(gameVersion, captureTaskSnapshot(), onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<NeoForgeVersion>> fetchNeoForgeVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<NeoForgeVersion>> onLoaded, Consumer<String> onError) {
            onLoaded.accept(List.of(neoForgeVersion));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<OptiFineVersion>> fetchOptiFineVersions(
                String gameVersion, Consumer<List<OptiFineVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchOptiFineVersions(gameVersion, captureTaskSnapshot(), onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<OptiFineVersion>> fetchOptiFineVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<OptiFineVersion>> onLoaded, Consumer<String> onError) {
            onLoaded.accept(List.of(optiFineVersion));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<QuiltLoaderVersion>> fetchQuiltLoaderVersions(
                String gameVersion, Consumer<List<QuiltLoaderVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchQuiltLoaderVersions(gameVersion, captureTaskSnapshot(), onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<QuiltLoaderVersion>> fetchQuiltLoaderVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<QuiltLoaderVersion>> onLoaded, Consumer<String> onError) {
            onLoaded.accept(List.of(quiltVersion));
            return completed();
        }

        @Override
        public AsyncTaskHandle<List<QuiltApiVersion>> fetchQuiltApiVersions(
                String gameVersion, Consumer<List<QuiltApiVersion>> onLoaded,
                Consumer<String> onError) {
            return fetchQuiltApiVersions(gameVersion, captureTaskSnapshot(), onLoaded, onError);
        }

        @Override
        public AsyncTaskHandle<List<QuiltApiVersion>> fetchQuiltApiVersions(
                String gameVersion, DownloadTaskSnapshot snapshot,
                Consumer<List<QuiltApiVersion>> onLoaded, Consumer<String> onError) {
            onLoaded.accept(List.of(quiltApiVersion));
            return completed();
        }

        private static <T> AsyncTaskHandle<T> completed() {
            CompletableFuture<T> future = CompletableFuture.completedFuture(null);
            return new AsyncTaskHandle<>(future, future);
        }
    }
}
