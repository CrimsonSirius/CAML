package org.chs.camlauncher.front.viewmodel.download;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.backend.mod.model.ModContentType;
import org.chs.camlauncher.backend.mod.model.ModDownloadResult;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModProjectDetail;
import org.chs.camlauncher.backend.mod.model.ModProjectSummary;
import org.chs.camlauncher.backend.mod.model.ModSource;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.task.DownloadTaskState;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.chs.camlauncher.front.view.content.ModDetailView;
import org.chs.camlauncher.front.view.download.DownloadProgressView;
import org.chs.camlauncher.front.viewmodel.InstallerApprovalRequest;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.MainViewModel;
import org.chs.camlauncher.front.viewmodel.content.ContentDetailViewModel;
import org.chs.camlauncher.ui.control.CamlButton;
import org.chs.camlauncher.ui.control.CamlTextField;
import org.chs.camlauncher.ui.theme.CamlTheme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.chs.camlauncher.front.view.FxTestSupport.addStylesheet;
import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadTaskIntegrationTest {
    private static final String MANIFEST_PATH = "/mc/game/version_manifest_v2.json";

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
    void contentInstallDispatchesAllFiveTypesAndHonorsIsolationMode() throws Exception {
        byte[] modBytes = "mod-bytes".getBytes(StandardCharsets.UTF_8);
        byte[] shaderBytes = "shader-bytes".getBytes(StandardCharsets.UTF_8);
        byte[] resourceBytes = "resource-bytes".getBytes(StandardCharsets.UTF_8);
        byte[] worldBytes = worldZip();
        byte[] packBytes = modpackZip();
        Path game = tempDirectory.resolve("game-five");
        try (TestServer server = new TestServer()) {
            serveFixture(server, "/a", versionFixture());
            server.serve("/mod.jar", modBytes);
            server.serve("/shader.zip", shaderBytes);
            server.serve("/resource.zip", resourceBytes);
            server.serve("/world.zip", worldBytes);
            server.serve("/pack.zip", packBytes);
            server.start();
            try (TestEnv env = openEnv("five", game, true, server)) {
                AtomicInteger notifications = new AtomicInteger();
                AtomicReference<Path> notifiedDirectory = new AtomicReference<>();
                AtomicReference<String> notifiedInstance = new AtomicReference<>();
                env.viewModel.setOnInstanceInstalled((directory, instanceId) -> {
                    notifications.incrementAndGet();
                    notifiedDirectory.set(directory);
                    notifiedInstance.set(instanceId);
                });
                AtomicInteger successes = new AtomicInteger();
                AtomicInteger errors = new AtomicInteger();

                ModFile mod = contentFile(ModContentType.MOD,
                        server.base() + "/mod.jar", "sample-mod.jar", modBytes);
                DownloadTask modTask = installContent(env, ModContentType.MOD, mod,
                        "target", successes, errors);
                assertTrue(modTask.snapshot().finished());
                assertTrue(Files.isRegularFile(game.resolve("versions/target/mods/sample-mod.jar")));
                assertEquals(UiText.tr("operation.downloadMod", mod.name()),
                        env.services.lastOperation());
                assertEquals(0, notifications.get());

                ModFile shader = contentFile(ModContentType.SHADER,
                        server.base() + "/shader.zip", "sample-shader.zip", shaderBytes);
                DownloadTask shaderTask = installContent(env, ModContentType.SHADER, shader,
                        "target", successes, errors);
                assertTrue(shaderTask.snapshot().finished());
                assertTrue(Files.isRegularFile(
                        game.resolve("versions/target/shaderpacks/sample-shader.zip")));
                assertEquals(UiText.tr("operation.downloadShader", shader.name()),
                        env.services.lastOperation());
                assertEquals(0, notifications.get());

                ModFile resourcePack = contentFile(ModContentType.RESOURCE_PACK,
                        server.base() + "/resource.zip", "sample-pack.zip", resourceBytes);
                DownloadTask resourceTask = installContent(env, ModContentType.RESOURCE_PACK,
                        resourcePack, "target", successes, errors);
                assertTrue(resourceTask.snapshot().finished());
                assertTrue(Files.isRegularFile(
                        game.resolve("versions/target/resourcepacks/sample-pack.zip")));
                assertEquals(UiText.tr("operation.downloadResourcePack", resourcePack.name()),
                        env.services.lastOperation());
                assertEquals(0, notifications.get());

                ModFile world = contentFile(ModContentType.WORLD,
                        server.base() + "/world.zip", "world-test.zip", worldBytes);
                DownloadTask worldTask = installContent(env, ModContentType.WORLD, world,
                        "target", successes, errors);
                assertTrue(worldTask.snapshot().finished());
                assertTrue(Files.isRegularFile(
                        game.resolve("versions/target/saves/world-test/level.dat")));
                assertEquals(UiText.tr("operation.downloadMap", world.name()),
                        env.services.lastOperation());
                assertEquals(0, notifications.get());

                ModFile pack = modpackFile(server.base() + "/pack.zip", packBytes);
                DownloadTask packTask = installContent(env, ModContentType.MODPACK, pack,
                        "pack-instance", successes, errors);
                assertTrue(packTask.snapshot().finished());
                assertTrue(Files.isDirectory(game.resolve("versions/pack-instance")));
                assertEquals(UiText.tr("operation.installModpack", pack.name()),
                        env.services.lastOperation());
                assertEquals(1, notifications.get());
                assertEquals(game.toAbsolutePath().normalize(), notifiedDirectory.get());
                assertEquals("pack-instance", notifiedInstance.get());
                assertEquals("pack-instance", onFxThread(env.settings::selectedInstanceId));
                assertEquals(5, successes.get());
                assertEquals(0, errors.get());
            }

            Path noneGame = tempDirectory.resolve("game-none");
            try (TestEnv noneEnv = openEnv("none", noneGame, false, null)) {
                AtomicInteger successes = new AtomicInteger();
                AtomicInteger errors = new AtomicInteger();
                ModFile noneMod = contentFile(ModContentType.MOD,
                        server.base() + "/mod.jar", "sample-mod-none.jar", modBytes);
                DownloadTask noneTask = installContent(noneEnv, ModContentType.MOD, noneMod,
                        "none-instance", successes, errors);
                assertTrue(noneTask.snapshot().finished());
                assertTrue(Files.isRegularFile(noneGame.resolve("mods/sample-mod-none.jar")));
                assertFalse(Files.exists(noneGame.resolve("versions/none-instance")));
            }
        }
    }

    @Test
    void modDetailBaselineDownloadWritesToCapturedTarget() throws Exception {
        byte[] content = "r7-baseline".getBytes(StandardCharsets.UTF_8);
        Path game = tempDirectory.resolve("r7-baseline-game");
        Files.createDirectories(game);
        try (TestServer server = new TestServer()) {
            server.serve("/frozen-baseline.jar", content);
            server.start();
            try (TestEnv env = openEnv("r7-baseline", game, false, server)) {
                onFxThread(() -> {
                    env.settings.setSelectedInstanceId("1.20.1");
                    return null;
                });
                ModFile file = contentFile(ModContentType.MOD,
                        server.base() + "/frozen-baseline.jar", "r7-baseline.jar", content);
                try (ModDetailFixture fixture = openModDetail(env, ModContentType.MOD,
                        contentSummary(ModContentType.MOD), file)) {
                    DownloadTask task = clickDownload(fixture);
                    awaitTerminal(task);

                    assertTrue(task.snapshot().finished());
                    Path installed = game.resolve("mods/r7-baseline.jar");
                    assertTrue(Files.isRegularFile(installed));
                    assertEquals("r7-baseline", Files.readString(installed, StandardCharsets.UTF_8));
                    assertEquals(1, env.services.operations.size());
                }
            }
        }
    }

    @Test
    void modDetailDownloadKeepsCapturedDirectoryWhenSettingChangesDuringButtonDisable()
            throws Exception {
        byte[] content = "r7-directory".getBytes(StandardCharsets.UTF_8);
        Path gameA = Files.createDirectories(tempDirectory.resolve("r7-directory-a"));
        Path gameB = Files.createDirectories(tempDirectory.resolve("r7-directory-b"));
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch releaseRequest = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serve("/frozen-directory.jar", exchange -> {
                requestStarted.countDown();
                try {
                    if (!releaseRequest.await(15, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting to release download");
                    }
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IOException(error);
                }
                respond(exchange, content);
            });
            server.start();
            try (TestEnv env = openEnv("r7-directory", gameA, false, server)) {
                onFxThread(() -> {
                    env.settings.setSelectedInstanceId("1.20.1");
                    return null;
                });
                ModFile file = contentFile(ModContentType.MOD,
                        server.base() + "/frozen-directory.jar", "r7-directory.jar", content);
                try (ModDetailFixture fixture = openModDetail(env, ModContentType.MOD,
                        contentSummary(ModContentType.MOD), file)) {
                    AtomicBoolean switched = new AtomicBoolean();
                    onFxThread(() -> {
                        fixture.button.disabledProperty().addListener(
                                (observable, oldValue, disabled) -> {
                                    if (disabled && switched.compareAndSet(false, true)) {
                                        env.settings.setGameDirectory(gameB);
                                    }
                                });
                        return null;
                    });

                    DownloadTask task = clickDownload(fixture);
                    try {
                        assertTrue(switched.get());
                        assertEquals(gameB, onFxThread(env.settings::gameDirectory));
                        assertEquals(List.of(new ActiveTargetSnapshot(
                                        gameA.toAbsolutePath().normalize(), "1.20.1", "NONE")),
                                activeTargets(fixture.view));
                        assertTrue(requestStarted.await(5, TimeUnit.SECONDS));
                    } finally {
                        releaseRequest.countDown();
                    }
                    awaitTerminal(task);

                    assertTrue(task.snapshot().finished());
                    Path installed = gameA.resolve("mods/r7-directory.jar");
                    assertTrue(Files.isRegularFile(installed));
                    assertEquals("r7-directory", Files.readString(installed, StandardCharsets.UTF_8));
                    assertFalse(Files.exists(gameB.resolve("mods/r7-directory.jar")));
                    assertEquals(1, env.services.operations.size());
                }
            }
        }
    }

    @Test
    void modDetailDownloadKeepsCapturedNoneIsolationWhenSettingChangesDuringButtonDisable()
            throws Exception {
        byte[] content = "r7-none".getBytes(StandardCharsets.UTF_8);
        Path game = Files.createDirectories(tempDirectory.resolve("r7-none-game"));
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch releaseRequest = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serve("/frozen-none.jar", exchange -> {
                requestStarted.countDown();
                try {
                    if (!releaseRequest.await(15, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting to release download");
                    }
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IOException(error);
                }
                respond(exchange, content);
            });
            server.start();
            try (TestEnv env = openEnv("r7-none", game, false, server)) {
                onFxThread(() -> {
                    env.settings.setSelectedInstanceId("1.20.1");
                    return null;
                });
                ModFile file = contentFile(ModContentType.MOD,
                        server.base() + "/frozen-none.jar", "r7-none.jar", content);
                try (ModDetailFixture fixture = openModDetail(env, ModContentType.MOD,
                        contentSummary(ModContentType.MOD), file)) {
                    AtomicBoolean switched = new AtomicBoolean();
                    onFxThread(() -> {
                        fixture.button.disabledProperty().addListener(
                                (observable, oldValue, disabled) -> {
                                    if (disabled && switched.compareAndSet(false, true)) {
                                        env.settings.setFullVersionIsolation(true);
                                    }
                                });
                        return null;
                    });

                    DownloadTask task = clickDownload(fixture);
                    try {
                        assertTrue(switched.get());
                        assertTrue(onFxThread(env.settings::fullVersionIsolation));
                        assertEquals(List.of(new ActiveTargetSnapshot(
                                        game.toAbsolutePath().normalize(), "1.20.1", "NONE")),
                                activeTargets(fixture.view));
                        assertTrue(requestStarted.await(5, TimeUnit.SECONDS));
                    } finally {
                        releaseRequest.countDown();
                    }
                    awaitTerminal(task);

                    assertTrue(task.snapshot().finished());
                    Path installed = game.resolve("mods/r7-none.jar");
                    assertTrue(Files.isRegularFile(installed));
                    assertEquals("r7-none", Files.readString(installed, StandardCharsets.UTF_8));
                    assertFalse(Files.exists(
                            game.resolve("versions/1.20.1/mods/r7-none.jar")));
                }
            }
        }
    }

    @Test
    void modDetailDownloadKeepsCapturedFullIsolationWhenSettingChangesDuringButtonDisable()
            throws Exception {
        byte[] content = "r7-full".getBytes(StandardCharsets.UTF_8);
        Path game = Files.createDirectories(tempDirectory.resolve("r7-full-game"));
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch releaseRequest = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            server.serve("/frozen-full.jar", exchange -> {
                requestStarted.countDown();
                try {
                    if (!releaseRequest.await(15, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting to release download");
                    }
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IOException(error);
                }
                respond(exchange, content);
            });
            server.start();
            try (TestEnv env = openEnv("r7-full", game, true, server)) {
                onFxThread(() -> {
                    env.settings.setSelectedInstanceId("1.20.1");
                    return null;
                });
                ModFile file = contentFile(ModContentType.MOD,
                        server.base() + "/frozen-full.jar", "r7-full.jar", content);
                try (ModDetailFixture fixture = openModDetail(env, ModContentType.MOD,
                        contentSummary(ModContentType.MOD), file)) {
                    AtomicBoolean switched = new AtomicBoolean();
                    onFxThread(() -> {
                        fixture.button.disabledProperty().addListener(
                                (observable, oldValue, disabled) -> {
                                    if (disabled && switched.compareAndSet(false, true)) {
                                        env.settings.setFullVersionIsolation(false);
                                    }
                                });
                        return null;
                    });

                    DownloadTask task = clickDownload(fixture);
                    try {
                        assertTrue(switched.get());
                        assertFalse(onFxThread(env.settings::fullVersionIsolation));
                        assertEquals(List.of(new ActiveTargetSnapshot(
                                        game.toAbsolutePath().normalize(), "1.20.1", "FULL")),
                                activeTargets(fixture.view));
                        assertTrue(requestStarted.await(5, TimeUnit.SECONDS));
                    } finally {
                        releaseRequest.countDown();
                    }
                    awaitTerminal(task);

                    assertTrue(task.snapshot().finished());
                    Path installed = game.resolve("versions/1.20.1/mods/r7-full.jar");
                    assertTrue(Files.isRegularFile(installed));
                    assertEquals("r7-full", Files.readString(installed, StandardCharsets.UTF_8));
                    assertFalse(Files.exists(game.resolve("mods/r7-full.jar")));
                }
            }
        }
    }

    @Test
    void modpackInstallKeepsCapturedDirectoryAndInstanceWhenSettingChangesDuringButtonDisable()
            throws Exception {
        byte[] packBytes = modpackZip();
        Path gameA = Files.createDirectories(tempDirectory.resolve("r7-pack-a"));
        Path gameB = Files.createDirectories(tempDirectory.resolve("r7-pack-b"));
        CountDownLatch requestStarted = new CountDownLatch(1);
        CountDownLatch releaseRequest = new CountDownLatch(1);
        try (TestServer server = new TestServer()) {
            serveFixture(server, "/a", versionFixture());
            server.serve("/pack.zip", exchange -> {
                requestStarted.countDown();
                try {
                    if (!releaseRequest.await(15, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting to release pack download");
                    }
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IOException(error);
                }
                respond(exchange, packBytes);
            });
            server.start();
            try (TestEnv env = openEnv("r7-pack", gameA, true, server)) {
                onFxThread(() -> {
                    env.settings.setSelectedInstanceId("selected-in-a");
                    return null;
                });
                ModFile pack = modpackFile(server.base() + "/pack.zip", packBytes);
                try (ModDetailFixture fixture = openModDetail(env, ModContentType.MODPACK,
                        contentSummary(ModContentType.MODPACK), pack)) {
                    setModpackName(fixture.view, "pack-a");
                    AtomicReference<Path> notifiedDirectory = new AtomicReference<>();
                    AtomicReference<String> notifiedInstance = new AtomicReference<>();
                    CountDownLatch notified = new CountDownLatch(1);
                    fixture.downloads.setOnInstanceInstalled((directory, instanceId) -> {
                        notifiedDirectory.set(directory);
                        notifiedInstance.set(instanceId);
                        notified.countDown();
                    });
                    AtomicBoolean switched = new AtomicBoolean();
                    onFxThread(() -> {
                        fixture.button.disabledProperty().addListener(
                                (observable, oldValue, disabled) -> {
                                    if (disabled && switched.compareAndSet(false, true)) {
                                        env.settings.setGameDirectory(gameB);
                                        env.settings.setSelectedInstanceId("selected-in-b");
                                    }
                                });
                        return null;
                    });

                    DownloadTask task;
                    try {
                        task = clickDownload(fixture);
                        assertTrue(switched.get());
                        assertEquals(gameB, onFxThread(env.settings::gameDirectory));
                        assertEquals("selected-in-b", onFxThread(env.settings::selectedInstanceId));
                        assertEquals(List.of(new ActiveTargetSnapshot(
                                        gameA.toAbsolutePath().normalize(), "pack-a", "FULL")),
                                activeTargets(fixture.view));
                        assertTrue(requestStarted.await(5, TimeUnit.SECONDS));
                    } finally {
                        releaseRequest.countDown();
                    }

                    assertTrue(notified.await(30, TimeUnit.SECONDS));
                    awaitTerminal(task);

                    assertTrue(task.snapshot().finished());
                    assertEquals(gameA.toAbsolutePath().normalize(),
                            notifiedDirectory.get().toAbsolutePath().normalize());
                    assertEquals("pack-a", notifiedInstance.get());
                    assertTrue(Files.isDirectory(gameA.resolve("versions/pack-a")));
                    assertFalse(Files.exists(gameB.resolve("versions/pack-a")));
                    assertEquals(gameB, onFxThread(env.settings::gameDirectory));
                    assertEquals("selected-in-b", onFxThread(env.settings::selectedInstanceId));
                }
            }
        }
    }

    @Test
    void legacyStringInstallEntryKeepsNoDirectoryErrorAndAsyncInstanceValidation()
            throws Exception {
        byte[] content = "r7-legacy".getBytes(StandardCharsets.UTF_8);
        Path game = Files.createDirectories(tempDirectory.resolve("r7-legacy-game"));
        try (TestServer server = new TestServer()) {
            server.serve("/legacy.jar", content);
            server.start();
            try (TestEnv env = openEnv("r7-legacy", game, false, server)) {
                ModFile file = contentFile(ModContentType.MOD,
                        server.base() + "/legacy.jar", "legacy.jar", content);

                onFxThread(() -> {
                    env.settings.setGameDirectory(null);
                    return null;
                });
                AtomicReference<DownloadTask> noDirTask = new AtomicReference<>();
                AtomicReference<String> noDirError = new AtomicReference<>();
                onFxThread(() -> {
                    noDirTask.set(env.viewModel.startContentInstall(
                            ModContentType.MOD, file, "legacy-target",
                            result -> {
                            },
                            noDirError::set));
                    return null;
                });
                assertNull(noDirTask.get());
                assertEquals(UiText.tr("mods.detail.noGameDirectory"), noDirError.get());
                assertTrue(env.viewModel.downloadTasks().isEmpty());

                onFxThread(() -> {
                    env.settings.setGameDirectory(game);
                    env.settings.setSelectedInstanceId("1.20.1");
                    return null;
                });
                Path installed = game.resolve("mods/legacy.jar");
                for (String blank : List.of(" ", "\t", "\u3000", "\u2003")) {
                    String label = blank.codePoints()
                            .mapToObj(codePoint -> String.format("U+%04X", codePoint))
                            .toList()
                            .toString();
                    AtomicReference<DownloadTask> invalidTask = new AtomicReference<>();
                    CountDownLatch invalidDone = new CountDownLatch(1);
                    AtomicInteger successCalls = new AtomicInteger();
                    AtomicInteger errorCalls = new AtomicInteger();
                    AtomicReference<String> invalidError = new AtomicReference<>();
                    onFxThread(() -> {
                        invalidTask.set(env.viewModel.startContentInstall(
                                ModContentType.MOD, file, blank,
                                result -> {
                                    successCalls.incrementAndGet();
                                    invalidDone.countDown();
                                },
                                message -> {
                                    errorCalls.incrementAndGet();
                                    invalidError.set(message);
                                    invalidDone.countDown();
                                }));
                        return null;
                    });
                    assertNotNull(invalidTask.get(), "空白输入必须异步创建任务: " + label);
                    assertTrue(invalidDone.await(30, TimeUnit.SECONDS),
                            "空白输入必须异步结束: " + label);
                    onFxThread(() -> null);
                    assertEquals(DownloadTaskState.FAILED, invalidTask.get().state(), label);
                    assertTrue(invalidTask.get().snapshot().failed(), label);
                    assertEquals(0, successCalls.get(), label);
                    assertEquals(1, errorCalls.get(), label);
                    assertNotNull(invalidError.get(), label);
                    assertFalse(invalidError.get().isBlank(), label);
                    assertFalse(Files.exists(installed), "空白输入不得写入目标文件: " + label);
                }

                AtomicInteger successes = new AtomicInteger();
                AtomicInteger errors = new AtomicInteger();
                DownloadTask validTask = installContent(env, ModContentType.MOD, file,
                        "legacy-target", successes, errors);
                assertTrue(validTask.snapshot().finished());
                assertTrue(Files.isRegularFile(installed));
                assertEquals("r7-legacy", Files.readString(installed, StandardCharsets.UTF_8));
                assertEquals(1, successes.get());
                assertEquals(0, errors.get());
            }
        }
    }

    @Test
    void confirmedVersionInstallPublishesInstanceOnce() throws Exception {
        Path game = tempDirectory.resolve("game-version");
        try (TestServer server = new TestServer()) {
            serveFixture(server, "/a", versionFixture());
            server.start();
            try (TestEnv env = openEnv("version", game, true, server)) {
                AtomicInteger notifications = new AtomicInteger();
                AtomicReference<Path> notifiedDirectory = new AtomicReference<>();
                AtomicReference<String> notifiedInstance = new AtomicReference<>();
                env.viewModel.setOnInstanceInstalled((directory, instanceId) -> {
                    notifications.incrementAndGet();
                    notifiedDirectory.set(directory);
                    notifiedInstance.set(instanceId);
                });

                InstallRequest request = new InstallRequest(
                        "1.21.5", InstanceId.of("confirmed"), game,
                        new LoaderSpec.Vanilla());
                DownloadTaskSnapshot snapshot = env.viewModel.captureTaskSnapshot();
                AtomicInteger started = new AtomicInteger();
                CountDownLatch terminal = new CountDownLatch(1);
                AtomicReference<DownloadTask> taskRef = new AtomicReference<>();
                onFxThread(() -> {
                    env.viewModel.startVersionInstallNow(request, snapshot, task -> {
                        taskRef.set(task);
                        started.incrementAndGet();
                        task.addListener(terminal::countDown);
                    });
                    return null;
                });

                DownloadTask task = taskRef.get();
                assertNotNull(task);
                assertTrue(terminal.await(30, TimeUnit.SECONDS));
                onFxThread(() -> null);
                assertTrue(task.snapshot().finished());
                assertEquals(1, started.get());
                assertEquals(1, notifications.get());
                assertEquals(game.toAbsolutePath().normalize(), notifiedDirectory.get());
                assertEquals("confirmed", notifiedInstance.get());
                assertEquals("confirmed", onFxThread(env.settings::selectedInstanceId));
                assertEquals(InstallPresentation.operation(request), env.services.lastOperation());
                assertTrue(Files.isDirectory(game.resolve("versions/confirmed")));
            }
        }
    }

    @Test
    void committedVersionInstallStillPublishesAfterCancellation() throws Exception {
        Path game = tempDirectory.resolve("game-committed-cancel");
        try (TestServer server = new TestServer()) {
            serveFixture(server, "/a", versionFixture());
            server.start();
            try (TestEnv env = openEnv("committed-cancel", game, true, server)) {
                ReturnGate returnGate = env.services.interceptReturnAfterBackendSuccess();
                AtomicInteger notifications = new AtomicInteger();
                AtomicReference<Path> notifiedDirectory = new AtomicReference<>();
                AtomicReference<String> notifiedInstance = new AtomicReference<>();
                env.viewModel.setOnInstanceInstalled((directory, instanceId) -> {
                    notifications.incrementAndGet();
                    notifiedDirectory.set(directory);
                    notifiedInstance.set(instanceId);
                });

                InstallRequest request = new InstallRequest(
                        "1.21.5", InstanceId.of("committed"), game,
                        new LoaderSpec.Vanilla());
                DownloadTaskSnapshot snapshot = env.viewModel.captureTaskSnapshot();
                AtomicBoolean terminalNotified = new AtomicBoolean();
                CountDownLatch terminal = new CountDownLatch(1);
                AtomicReference<DownloadTask> taskRef = new AtomicReference<>();
                onFxThread(() -> {
                    env.viewModel.startVersionInstallNow(request, snapshot, task -> {
                        taskRef.set(task);
                        task.addListener(() -> {
                            terminalNotified.set(true);
                            terminal.countDown();
                        });
                    });
                    return null;
                });

                DownloadTask task = taskRef.get();
                assertNotNull(task);
                try {
                    assertTrue(returnGate.awaitBackendReturned());
                    assertTrue(Files.isDirectory(game.resolve("versions/committed")));
                    assertTrue(onFxThread(task::cancel));
                    assertTrue(returnGate.awaitInterrupted());
                    assertEquals(DownloadTaskState.CANCELLING, task.state());
                    assertFalse(terminalNotified.get());
                    assertFalse(onFxThread(task::cancel));
                } finally {
                    returnGate.release();
                }

                assertTrue(terminal.await(10, TimeUnit.SECONDS));
                onFxThread(() -> null);
                assertEquals(DownloadTaskState.SUCCEEDED, task.state());
                assertTrue(Files.isDirectory(game.resolve("versions/committed")));
                assertEquals(1, notifications.get());
                assertEquals(game.toAbsolutePath().normalize(), notifiedDirectory.get());
                assertEquals("committed", notifiedInstance.get());
                assertEquals("committed", onFxThread(env.settings::selectedInstanceId));
                assertEquals(InstallPresentation.operation(request), env.services.lastOperation());
                assertFalse(onFxThread(task::cancel));
                assertEquals(DownloadTaskState.SUCCEEDED, task.state());
            }
        }
    }

    @Test
    void managedVersionAndContentShareQueueAndKeepCapturedDirectoryAndIsolation()
            throws Exception {
        byte[] modBytes = "queued-mod".getBytes(StandardCharsets.UTF_8);
        Path gameA = tempDirectory.resolve("game-queue-a");
        Path gameB = tempDirectory.resolve("game-queue-b");
        try (TestServer server = new TestServer()) {
            serveFixture(server, "/a", versionFixture());
            server.serve("/queued-mod.jar", modBytes);
            server.start();
            try (TestEnv env = openEnv("queue", gameA, true, server);
                 LaneBlocker blocker = LaneBlocker.block(env.services)) {
                InstallRequest request = new InstallRequest(
                        "1.21.5", InstanceId.of("queued-version"), gameA,
                        new LoaderSpec.Vanilla());
                DownloadTaskSnapshot snapshot = env.viewModel.captureTaskSnapshot();
                ModFile mod = contentFile(ModContentType.MOD,
                        server.base() + "/queued-mod.jar", "queued-mod.jar", modBytes);
                AtomicReference<DownloadTask> versionTaskRef = new AtomicReference<>();
                AtomicReference<DownloadTask> contentTaskRef = new AtomicReference<>();
                CountDownLatch versionDone = new CountDownLatch(1);
                CountDownLatch contentDone = new CountDownLatch(1);
                onFxThread(() -> {
                    env.viewModel.startVersionInstallNow(request, snapshot, task -> {
                        versionTaskRef.set(task);
                        task.addListener(versionDone::countDown);
                    });
                    contentTaskRef.set(env.viewModel.startContentInstall(
                            ModContentType.MOD, mod, "queued-content",
                            result -> contentDone.countDown(),
                            message -> contentDone.countDown()));
                    env.settings.setGameDirectory(gameB);
                    env.settings.setSelectedInstanceId("selected-b");
                    env.settings.setFullVersionIsolation(false);
                    return null;
                });

                DownloadTask versionTask = versionTaskRef.get();
                DownloadTask contentTask = contentTaskRef.get();
                assertNotNull(versionTask);
                assertNotNull(contentTask);
                assertTrue(versionTask.isQueued());
                assertTrue(versionTask.isActive());
                assertFalse(versionTask.isRunning());
                assertTrue(contentTask.isQueued());
                assertTrue(contentTask.isActive());
                assertFalse(contentTask.isRunning());

                blocker.release();
                assertTrue(versionDone.await(30, TimeUnit.SECONDS));
                assertTrue(contentDone.await(30, TimeUnit.SECONDS));
                onFxThread(() -> null);
                assertTrue(versionTask.snapshot().finished());
                assertTrue(contentTask.snapshot().finished());
                assertTrue(Files.isDirectory(gameA.resolve("versions/queued-version")));
                assertTrue(Files.isRegularFile(
                        gameA.resolve("versions/queued-content/mods/queued-mod.jar")));
                assertFalse(Files.exists(gameA.resolve("mods/queued-mod.jar")));
                assertFalse(Files.exists(gameB.resolve("versions/queued-content")));
                assertEquals(gameB, onFxThread(env.settings::gameDirectory));
                assertEquals("selected-b", onFxThread(env.settings::selectedInstanceId));
                assertEquals(2, env.services.operations.size());
                assertEquals(InstallPresentation.operation(request),
                        env.services.operations.get(0));
                assertEquals(UiText.tr("operation.downloadMod", mod.name()),
                        env.services.operations.get(1));
                List<String> requests = server.requests();
                int manifest = requests.indexOf("/a" + MANIFEST_PATH);
                int modRequest = requests.indexOf("/queued-mod.jar");
                assertTrue(manifest >= 0 && modRequest > manifest, requests.toString());
            }
        }
    }

    @Test
    void queuedProgressPageDisposalDoesNotCancelManagedTask() throws Exception {
        byte[] modBytes = "page-mod".getBytes(StandardCharsets.UTF_8);
        Path game = tempDirectory.resolve("game-page-close");
        try (TestServer server = new TestServer()) {
            server.serve("/page-mod.jar", modBytes);
            server.start();
            try (TestEnv env = openEnv("page-close", game, true, null);
                 LaneBlocker blocker = LaneBlocker.block(env.services)) {
                ModFile mod = contentFile(ModContentType.MOD,
                        server.base() + "/page-mod.jar", "page-mod.jar", modBytes);
                CountDownLatch success = new CountDownLatch(1);
                AtomicInteger errors = new AtomicInteger();
                AtomicReference<DownloadTask> taskRef = new AtomicReference<>();
                onFxThread(() -> {
                    taskRef.set(env.viewModel.startContentInstall(
                            ModContentType.MOD, mod, "page-instance",
                            result -> success.countDown(),
                            message -> errors.incrementAndGet()));
                    return null;
                });

                DownloadTask task = taskRef.get();
                assertNotNull(task);
                assertTrue(task.isQueued());
                DownloadProgressView view = onFxThread(() -> new DownloadProgressView(task));
                onFxThread(() -> {
                    view.dispose();
                    return null;
                });
                assertTrue(task.isQueued());
                assertTrue(task.isActive());

                blocker.release();
                assertTrue(success.await(30, TimeUnit.SECONDS));
                onFxThread(() -> null);
                assertTrue(task.snapshot().finished());
                assertEquals(0, errors.get());
                assertTrue(Files.isRegularFile(
                        game.resolve("versions/page-instance/mods/page-mod.jar")));
            }
        }
    }

    @Test
    void cancellingKeepsModDetailButtonDisabledUntilTerminal() throws Exception {
        Path game = tempDirectory.resolve("game-mod-detail");
        try (TestEnv env = openEnv("mod-detail", game, true, null)) {
            ModProjectSummary summary = new ModProjectSummary(
                    ModSource.MODRINTH, "project", "project", "Test Project", "Test summary",
                    "author", "", 0L, "2026-01-01T00:00:00Z", List.of(),
                    List.of("1.21.5"), List.of("fabric"), "");
            ModFile file = contentFile(ModContentType.MOD,
                    "http://127.0.0.1:9/mod.jar", "test-mod.jar",
                    "mod".getBytes(StandardCharsets.UTF_8));
            ControlledModDownloadsViewModel downloads =
                    new ControlledModDownloadsViewModel(env.services, summary, file);
            downloads.bindLaunchSettings(env.settings);
            ContentDetailViewModel contentViewModel = new ContentDetailViewModel(
                    downloads, ModContentType.MOD, summary);
            AtomicReference<ModDetailView> viewRef = new AtomicReference<>();
            AtomicReference<CamlButton> buttonRef = new AtomicReference<>();
            onFxThread(() -> {
                ModDetailView view = new ModDetailView(contentViewModel);
                StackPane host = new StackPane(view);
                Scene scene = new Scene(host, 1000, 800);
                CamlTheme.install(scene);
                addStylesheet(scene, "/themes/coffee.css");
                addStylesheet(scene, "/styles/app.css");
                host.applyCss();
                host.layout();
                Button header = (Button) view.lookup(".app-mod-group-header");
                assertNotNull(header);
                header.fire();
                view.applyCss();
                view.layout();
                CamlButton button = (CamlButton) findButton(
                        view, UiText.tr("mods.detail.download"));
                assertNotNull(button);
                viewRef.set(view);
                buttonRef.set(button);
                return null;
            });
            try {
                onFxThread(() -> {
                    buttonRef.get().fire();
                    return null;
                });
                DownloadTask task = downloads.managedRef.get().task();
                assertTrue(task.isCancelling());
                assertFalse(task.isTerminal());
                assertTrue(onFxThread(() -> buttonRef.get().isDisabled()));

                invokeRefreshDownloadState(viewRef.get(), task, buttonRef.get());
                assertTrue(onFxThread(() -> buttonRef.get().isDisabled()));

                onFxThread(() -> {
                    assertTrue(downloads.managedRef.get().control().tryCancelAfterExit());
                    assertTrue(downloads.managedRef.get().control().dispatchTerminalOnce());
                    return null;
                });
                assertTrue(task.isTerminal());
                assertFalse(onFxThread(() -> buttonRef.get().isDisabled()));
                assertEquals(UiText.tr("download.progress.cancelledHint"),
                        onFxThread(() -> {
                            Label status = (Label) viewRef.get().lookup(".app-mod-status");
                            assertNotNull(status);
                            return status.getText();
                        }));
            } finally {
                onFxThread(() -> {
                    viewRef.get().dispose();
                    return null;
                });
            }
        }
    }

    @Test
    void userCancelThenBackendSuccessKeepsSuccessAndRepeatedCancelIsIgnored()
            throws Exception {
        try (TestEnv env = openEnv("cancel-success", tempDirectory.resolve("game-cancel-success"),
                true, null)) {
            DownloadTaskList tasks = new DownloadTaskList();
            DownloadTaskRunner runner = new DownloadTaskRunner(tasks);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch success = new CountDownLatch(1);
            CountDownLatch terminal = new CountDownLatch(1);
            AtomicInteger successCalls = new AtomicInteger();
            AtomicInteger errorCalls = new AtomicInteger();
            AtomicInteger notifications = new AtomicInteger();
            DownloadTask task = onFxThread(() -> runner.startManaged(
                    env.services,
                    new DownloadTaskRunner.Spec(
                            "download.progress.title", new Object[]{"cancel-success"},
                            "cancel-success"),
                    "cancel-success",
                    (listener, token) -> {
                        entered.countDown();
                        boolean interrupted = false;
                        while (true) {
                            try {
                                if (release.await(15, TimeUnit.SECONDS)) {
                                    break;
                                }
                                throw new IOException("release timeout");
                            } catch (InterruptedException error) {
                                interrupted = true;
                            }
                        }
                        if (!interrupted) {
                            throw new IOException("work was not interrupted");
                        }
                        return "backend-success";
                    },
                    result -> {
                        successCalls.incrementAndGet();
                        success.countDown();
                    },
                    message -> errorCalls.incrementAndGet(),
                    started -> started.addListener(() -> {
                        notifications.incrementAndGet();
                        terminal.countDown();
                    })));

            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertTrue(onFxThread(task::cancel));
                assertEquals(DownloadTaskState.CANCELLING, task.state());
                assertFalse(onFxThread(task::cancel));
                assertFalse(onFxThread(task::cancel));
                assertEquals(DownloadTaskState.CANCELLING, task.state());
                assertFalse(task.canCancel());

                release.countDown();
                assertTrue(success.await(10, TimeUnit.SECONDS));
                assertTrue(terminal.await(10, TimeUnit.SECONDS));
                onFxThread(() -> null);
                assertEquals(DownloadTaskState.SUCCEEDED, task.state());
                assertEquals(1, successCalls.get());
                assertEquals(0, errorCalls.get());
                assertEquals(1, notifications.get());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void realBackendFailureMarksTaskFailedAndPublishesNothing() throws Exception {
        byte[] served = "served-bytes".getBytes(StandardCharsets.UTF_8);
        byte[] expected = "expected-bytes".getBytes(StandardCharsets.UTF_8);
        Path game = tempDirectory.resolve("game-failure");
        try (TestServer server = new TestServer()) {
            server.serve("/bad-mod.jar", served);
            server.start();
            try (TestEnv env = openEnv("failure", game, true, null)) {
                AtomicInteger notifications = new AtomicInteger();
                env.viewModel.setOnInstanceInstalled((directory, instanceId) ->
                        notifications.incrementAndGet());
                AtomicInteger successes = new AtomicInteger();
                AtomicInteger errors = new AtomicInteger();
                ModFile bad = new ModFile(
                        ModSource.MODRINTH, "project", "version", "Bad Mod", "1.0",
                        "bad-mod.jar", List.of(URI.create(server.base() + "/bad-mod.jar")),
                        sha1(expected), "", served.length, List.of("1.21.5"),
                        List.of("fabric"), List.of(), "2026-01-01T00:00:00Z", 0L);

                DownloadTask task = installContent(env, ModContentType.MOD, bad,
                        "fail-instance", successes, errors);

                assertTrue(task.snapshot().failed());
                assertTrue(task.isTerminal());
                assertFalse(task.snapshot().failureMessage().isBlank());
                assertEquals(0, successes.get());
                assertEquals(1, errors.get());
                assertEquals(0, notifications.get());
                assertFalse(Files.exists(
                        game.resolve("versions/fail-instance/mods/bad-mod.jar")));
            }
        }
    }

    @Test
    void modpackInstanceNotificationFailureStillDeliversContentSuccess() throws Exception {
        IllegalArgumentException instanceFailure =
                new IllegalArgumentException("instance notification failed");

        Throwable reported = runModpackCallbackCase(
                "modpack-instance-failure", instanceFailure, null);

        assertSame(instanceFailure, reported);
    }

    @Test
    void modpackContentSuccessCallbackFailureKeepsSelectionAndNotification() throws Exception {
        IllegalArgumentException successFailure =
                new IllegalArgumentException("content success failed");

        Throwable reported = runModpackCallbackCase(
                "modpack-content-failure", null, successFailure);

        assertSame(successFailure, reported);
    }

    @Test
    void modpackInstanceAndContentFailuresPreserveFirstAndSuppressSecond() throws Exception {
        IllegalArgumentException first = new IllegalArgumentException("first");
        IllegalStateException second = new IllegalStateException("second");

        Throwable reported = runModpackCallbackCase(
                "modpack-two-failures", first, second);

        assertSame(first, reported);
        assertEquals(1, first.getSuppressed().length);
        assertSame(second, first.getSuppressed()[0]);
    }

    @Test
    void modpackSameExceptionInBothCallbacksDoesNotSelfSuppress() throws Exception {
        IllegalStateException shared = new IllegalStateException("shared");

        Throwable reported = runModpackCallbackCase(
                "modpack-shared-failure", shared, shared);

        assertSame(shared, reported);
        assertEquals(0, shared.getSuppressed().length);
    }

    @Test
    void cancellingWhileWaitingInstallerApprovalExitsWorkAndRequestsFreshApproval()
            throws Exception {
        Path game = tempDirectory.resolve("game-approval");
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-approval"), game))) {
            backend.start();
            RecordingFrontendServices services = new RecordingFrontendServices(backend);
            WorkExitGate exitGate = services.interceptWorkExitOnCancellation();
            try {
                DownloadsViewModel viewModel = new DownloadsViewModel(services);
                LaunchSettings settings = new LaunchSettings(
                        2048, game, true, "selected", JavaSelectionMode.AUTO,
                        null, false, "");
                viewModel.bindLaunchSettings(settings);
                AtomicInteger approvalCalls = new AtomicInteger();
                List<CompletableFuture<Boolean>> approvals = new CopyOnWriteArrayList<>();
                CountDownLatch firstRequested = new CountDownLatch(1);
                CountDownLatch secondRequested = new CountDownLatch(1);
                viewModel.setInstallerApproval(installer -> {
                    int index = approvalCalls.incrementAndGet();
                    CompletableFuture<Boolean> decision = new CompletableFuture<>();
                    approvals.add(decision);
                    if (index == 1) {
                        firstRequested.countDown();
                    } else if (index == 2) {
                        secondRequested.countDown();
                    }
                    return decision;
                });
                AtomicInteger notifications = new AtomicInteger();
                viewModel.setOnInstanceInstalled((directory, instanceId) ->
                        notifications.incrementAndGet());
                AtomicBoolean terminalNotified = new AtomicBoolean();

                InstallRequest firstRequest = optiFineRequest("of-cancel", game);
                CountDownLatch firstTerminal = new CountDownLatch(1);
                AtomicReference<DownloadTask> firstTaskRef = new AtomicReference<>();
                onFxThread(() -> {
                    viewModel.startVersionInstallNow(firstRequest, task -> {
                        firstTaskRef.set(task);
                        task.addListener(() -> {
                            terminalNotified.set(true);
                            firstTerminal.countDown();
                        });
                    });
                    return null;
                });
                assertTrue(firstRequested.await(10, TimeUnit.SECONDS));
                DownloadTask firstTask = firstTaskRef.get();
                assertNotNull(firstTask);
                assertTrue(firstTask.isActive());
                assertTrue(onFxThread(firstTask::cancel));
                assertTrue(exitGate.awaitInterrupted());
                assertEquals(DownloadTaskState.CANCELLING, firstTask.state());
                assertFalse(terminalNotified.get());
                assertEquals(1, firstTerminal.getCount());
                assertFalse(onFxThread(firstTask::cancel));
                exitGate.release();
                assertTrue(firstTerminal.await(10, TimeUnit.SECONDS));
                onFxThread(() -> null);
                assertEquals(DownloadTaskState.CANCELLED, firstTask.state());

                CountDownLatch sentinel = new CountDownLatch(1);
                services.runDownload("after-approval-cancel", () -> {
                    sentinel.countDown();
                    return null;
                }, null, null);
                assertTrue(sentinel.await(10, TimeUnit.SECONDS));

                InstallRequest secondRequest = optiFineRequest("of-cancel-2", game);
                CountDownLatch secondTerminal = new CountDownLatch(1);
                AtomicReference<DownloadTask> secondTaskRef = new AtomicReference<>();
                onFxThread(() -> {
                    viewModel.startVersionInstallNow(secondRequest, task -> {
                        secondTaskRef.set(task);
                        task.addListener(secondTerminal::countDown);
                    });
                    return null;
                });
                assertTrue(secondRequested.await(10, TimeUnit.SECONDS));
                assertEquals(2, approvalCalls.get());
                DownloadTask secondTask = secondTaskRef.get();
                assertNotNull(secondTask);
                assertTrue(secondTask.isActive());

                assertTrue(approvals.get(0).complete(true));
                onFxThread(() -> null);
                assertTrue(secondTask.isActive());
                assertFalse(secondTask.isTerminal());

                assertTrue(onFxThread(secondTask::cancel));
                assertTrue(secondTerminal.await(10, TimeUnit.SECONDS));
                onFxThread(() -> null);
                assertEquals(DownloadTaskState.CANCELLED, secondTask.state());
                assertFalse(approvals.get(1).isDone());
                assertEquals(0, notifications.get());
            } finally {
                exitGate.release();
                services.shutdown();
            }
        }
    }

    @Test
    void approvalCancellationWithInterruptAlreadySetStillWaitsForExit() throws Exception {
        Path game = tempDirectory.resolve("game-approval-interrupt-set");
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-approval-interrupt-set"), game))) {
            backend.start();
            RecordingFrontendServices services = new RecordingFrontendServices(backend);
            WorkExitGate exitGate = services.interceptWorkExitOnCancellation();
            try {
                DownloadsViewModel viewModel = new DownloadsViewModel(services);
                LaunchSettings settings = new LaunchSettings(
                        2048, game, true, "selected", JavaSelectionMode.AUTO,
                        null, false, "");
                viewModel.bindLaunchSettings(settings);
                CountDownLatch approvalRequested = new CountDownLatch(1);
                CountDownLatch approvalInterrupted = new CountDownLatch(1);
                CountDownLatch allowApprovalReturn = new CountDownLatch(1);
                AtomicBoolean interruptedBeforeReturn = new AtomicBoolean();
                AtomicReference<CompletableFuture<Boolean>> decisionRef = new AtomicReference<>();
                viewModel.setInstallerApproval(installer -> {
                    CompletableFuture<Boolean> decision = new CompletableFuture<>();
                    decisionRef.set(decision);
                    approvalRequested.countDown();
                    boolean interrupted = false;
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                    while (true) {
                        try {
                            long remaining = deadline - System.nanoTime();
                            if (remaining <= 0) {
                                throw new AssertionError("approval return timeout");
                            }
                            if (allowApprovalReturn.await(remaining, TimeUnit.NANOSECONDS)) {
                                break;
                            }
                        } catch (InterruptedException ignored) {
                            interrupted = true;
                            approvalInterrupted.countDown();
                        }
                    }
                    if (interrupted) {
                        Thread.currentThread().interrupt();
                        interruptedBeforeReturn.set(Thread.currentThread().isInterrupted());
                    }
                    return decision;
                });
                AtomicInteger notifications = new AtomicInteger();
                viewModel.setOnInstanceInstalled((directory, instanceId) ->
                        notifications.incrementAndGet());
                AtomicBoolean terminalNotified = new AtomicBoolean();
                InstallRequest request = optiFineRequest("of-interrupt-set", game);
                CountDownLatch terminal = new CountDownLatch(1);
                AtomicReference<DownloadTask> taskRef = new AtomicReference<>();
                onFxThread(() -> {
                    viewModel.startVersionInstallNow(request, task -> {
                        taskRef.set(task);
                        task.addListener(() -> {
                            terminalNotified.set(true);
                            terminal.countDown();
                        });
                    });
                    return null;
                });

                DownloadTask task = taskRef.get();
                assertNotNull(task);
                try {
                    assertTrue(approvalRequested.await(10, TimeUnit.SECONDS));
                    assertTrue(task.isActive());
                    assertTrue(onFxThread(task::cancel));
                    assertTrue(approvalInterrupted.await(10, TimeUnit.SECONDS));
                    allowApprovalReturn.countDown();
                    assertTrue(exitGate.awaitInterrupted());
                    assertFalse(exitGate.awaitPrematureExit(1, TimeUnit.SECONDS),
                            "work exited before releaseExit was released");
                    assertTrue(interruptedBeforeReturn.get());
                    assertEquals(DownloadTaskState.CANCELLING, task.state());
                    assertFalse(terminalNotified.get());
                    assertEquals(1, terminal.getCount());
                    assertFalse(exitGate.isReleased());
                    assertFalse(onFxThread(task::cancel));
                    assertEquals(DownloadTaskState.CANCELLING, task.state());
                    assertFalse(decisionRef.get().isDone());
                } finally {
                    allowApprovalReturn.countDown();
                    exitGate.release();
                }

                assertTrue(terminal.await(10, TimeUnit.SECONDS));
                onFxThread(() -> null);
                assertEquals(DownloadTaskState.CANCELLED, task.state());
                assertEquals(0, notifications.get());
                assertEquals("selected", onFxThread(settings::selectedInstanceId));
                assertFalse(decisionRef.get().isDone());

                CountDownLatch sentinel = new CountDownLatch(1);
                services.runDownload("after-interrupt-set-cancel", () -> {
                    sentinel.countDown();
                    return null;
                }, null, null);
                assertTrue(sentinel.await(10, TimeUnit.SECONDS));
            } finally {
                exitGate.release();
                services.shutdown();
            }
        }
    }

    @Test
    void mainViewModelShutdownDeniesPendingInstallerApproval() throws Exception {
        Path game = tempDirectory.resolve("game-shutdown-approval");
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-shutdown-approval"), game))) {
            backend.start();
            LaunchSettings settings = new LaunchSettings(
                    2048, game, true, "selected", JavaSelectionMode.AUTO, null, false, "");
            MainViewModel main = new MainViewModel(backend, settings, List.of());
            boolean shutDown = false;
            try {
                CountDownLatch shown = new CountDownLatch(1);
                AtomicReference<InstallerApprovalRequest> pending = new AtomicReference<>();
                onFxThread(() -> {
                    main.installerApprovalProperty().addListener((observable, oldValue, newValue) -> {
                        if (newValue != null) {
                            pending.set(newValue);
                            shown.countDown();
                        }
                    });
                    return null;
                });
                InstallRequest request = optiFineRequest("of-shutdown", game);
                onFxThread(() -> {
                    main.downloadsViewModel().startVersionInstallNow(request, task -> {
                    });
                    return null;
                });

                assertTrue(shown.await(10, TimeUnit.SECONDS));
                InstallerApprovalRequest approval = pending.get();
                assertNotNull(approval);
                assertFalse(approval.decision().isDone());

                main.shutdown();
                shutDown = true;
                assertNull(onFxThread(() -> main.installerApprovalProperty().get()));
                assertTrue(approval.decision().isDone());
                assertFalse(approval.decision().getNow(true));
            } finally {
                if (!shutDown) {
                    main.shutdown();
                }
            }
        }
    }

    private TestEnv openEnv(String name, Path gameDirectory, boolean fullVersionIsolation,
                            TestServer server) throws Exception {
        CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data-" + name),
                tempDirectory.resolve("backend-game-" + name)));
        backend.start();
        if (server != null) {
            backend.downloads().setDownloadSource(
                    DownloadSourceMode.CUSTOM, server.base() + "/a");
        }
        RecordingFrontendServices services = new RecordingFrontendServices(backend);
        DownloadsViewModel viewModel = new DownloadsViewModel(services);
        LaunchSettings settings = new LaunchSettings(
                2048, gameDirectory, fullVersionIsolation, "selected",
                JavaSelectionMode.AUTO, null, false, "");
        viewModel.bindLaunchSettings(settings);
        return new TestEnv(backend, services, viewModel, settings);
    }

    private static DownloadTask installContent(TestEnv env, ModContentType type, ModFile file,
                                               String instanceId, AtomicInteger successes,
                                               AtomicInteger errors) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<String> messageRef = new AtomicReference<>();
        AtomicReference<DownloadTask> taskRef = new AtomicReference<>();
        onFxThread(() -> {
            taskRef.set(env.viewModel.startContentInstall(type, file, instanceId,
                    result -> {
                        successes.incrementAndGet();
                        done.countDown();
                    },
                    message -> {
                        errors.incrementAndGet();
                        messageRef.set(message);
                        done.countDown();
                    }));
            return null;
        });
        DownloadTask task = taskRef.get();
        assertNotNull(task);
        assertTrue(done.await(30, TimeUnit.SECONDS),
                () -> "content install timed out: " + task.snapshot()
                        + " error=" + messageRef.get());
        onFxThread(() -> null);
        return task;
    }

    private Throwable runModpackCallbackCase(String name,
                                             RuntimeException instanceFailure,
                                             RuntimeException successFailure) throws Exception {
        byte[] packBytes = modpackZip();
        Path game = tempDirectory.resolve("game-" + name);
        try (TestServer server = new TestServer()) {
            serveFixture(server, "/a", versionFixture());
            server.serve("/pack.zip", packBytes);
            server.start();
            try (UncaughtCapture uncaught = new UncaughtCapture();
                 TestEnv env = openEnv(name, game, true, server)) {
                AtomicInteger notifications = new AtomicInteger();
                AtomicInteger successes = new AtomicInteger();
                AtomicInteger errors = new AtomicInteger();
                env.viewModel.setOnInstanceInstalled((directory, instanceId) -> {
                    notifications.incrementAndGet();
                    if (instanceFailure != null) {
                        throw instanceFailure;
                    }
                });
                ModFile pack = modpackFile(server.base() + "/pack.zip", packBytes);
                AtomicReference<DownloadTask> taskRef = new AtomicReference<>();
                onFxThread(() -> {
                    taskRef.set(env.viewModel.startContentInstall(
                            ModContentType.MODPACK, pack, "callback-instance",
                            result -> {
                                successes.incrementAndGet();
                                if (successFailure != null) {
                                    throw successFailure;
                                }
                            },
                            message -> errors.incrementAndGet()));
                    return null;
                });

                DownloadTask task = taskRef.get();
                assertNotNull(task);
                assertTrue(uncaught.await(30, TimeUnit.SECONDS),
                        () -> "callback failure was not reported: " + task.snapshot());
                onFxThread(() -> null);
                assertEquals(DownloadTaskState.SUCCEEDED, task.state());
                assertTrue(Files.isDirectory(game.resolve("versions/callback-instance")));
                assertEquals(1, notifications.get());
                assertEquals(1, successes.get());
                assertEquals(0, errors.get());
                assertEquals("callback-instance",
                        onFxThread(env.settings::selectedInstanceId));
                return uncaught.failure();
            }
        }
    }

    private static InstallRequest optiFineRequest(String instanceId, Path gameDirectory) {
        OptiFineVersion optiFine = new OptiFineVersion(
                "1.21.5", "HD_U", "I6", "OptiFine_1.21.5_HD_U_I6.jar", null,
                URI.create("http://127.0.0.1:9/optifine.jar"));
        return new InstallRequest(
                "1.21.5", InstanceId.of(instanceId), gameDirectory,
                new LoaderSpec.OptiFine(optiFine));
    }

    private static ModDetailFixture openModDetail(TestEnv env, ModContentType type,
                                                  ModProjectSummary summary, ModFile file)
            throws Exception {
        FixtureContentDownloadsViewModel downloads =
                new FixtureContentDownloadsViewModel(env.services, summary, file);
        downloads.bindLaunchSettings(env.settings);
        ContentDetailViewModel content = new ContentDetailViewModel(downloads, type, summary);
        AtomicReference<ModDetailView> viewRef = new AtomicReference<>();
        AtomicReference<CamlButton> buttonRef = new AtomicReference<>();
        onFxThread(() -> {
            ModDetailView view = new ModDetailView(content);
            StackPane host = new StackPane(view);
            Scene scene = new Scene(host, 1000, 800);
            CamlTheme.install(scene);
            addStylesheet(scene, "/themes/coffee.css");
            addStylesheet(scene, "/styles/app.css");
            host.applyCss();
            host.layout();
            Button header = (Button) view.lookup(".app-mod-group-header");
            assertNotNull(header);
            header.fire();
            view.applyCss();
            view.layout();
            String label = UiText.tr(type == ModContentType.MODPACK
                    ? "modpacks.detail.install"
                    : "mods.detail.download");
            CamlButton button = (CamlButton) findButton(view, label);
            assertNotNull(button);
            viewRef.set(view);
            buttonRef.set(button);
            return null;
        });
        return new ModDetailFixture(viewRef.get(), buttonRef.get(), downloads);
    }

    private static ModProjectSummary contentSummary(ModContentType type) {
        return new ModProjectSummary(
                ModSource.MODRINTH,
                "project-" + type.name(),
                "project",
                "Test " + type.name(),
                "Test summary",
                "author",
                "",
                0L,
                "2026-01-01T00:00:00Z",
                List.of(),
                List.of("1.21.5"),
                type == ModContentType.MOD ? List.of("fabric") : List.of(),
                "");
    }

    private static DownloadTask clickDownload(ModDetailFixture fixture) throws Exception {
        return onFxThread(() -> {
            fixture.button.fire();
            assertEquals(1, fixture.downloads.downloadTasks().size());
            return fixture.downloads.downloadTasks().getLast();
        });
    }

    private static void awaitTerminal(DownloadTask task) throws Exception {
        CountDownLatch terminal = new CountDownLatch(1);
        Runnable signal = terminal::countDown;
        if (!task.snapshot().isTerminal()) {
            task.addListener(signal);
        }
        if (task.snapshot().isTerminal()) {
            signal.run();
        }
        assertTrue(terminal.await(30, TimeUnit.SECONDS),
                () -> "task terminal timeout: " + task.snapshot());
        onFxThread(() -> null);
    }

    private static List<ActiveTargetSnapshot> activeTargets(ModDetailView view) throws Exception {
        return onFxThread(() -> {
            @SuppressWarnings("unchecked")
            Map<Object, Object> active = (Map<Object, Object>)
                    readField(view, "activeContentOperations");
            List<ActiveTargetSnapshot> targets = new ArrayList<>();
            for (Object key : active.keySet()) {
                Object target = invokeMethod(key, "target");
                targets.add(new ActiveTargetSnapshot(
                        (Path) invokeMethod(target, "gameDirectory"),
                        (String) invokeMethod(target, "instanceId"),
                        invokeMethod(target, "isolationMode").toString()));
            }
            return targets;
        });
    }

    private static void setModpackName(ModDetailView view, String name) throws Exception {
        onFxThread(() -> {
            CamlTextField field = (CamlTextField) readField(view, "modpackNameField");
            field.setText(name);
            return null;
        });
    }

    private static Object readField(Object target, String name) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private static Object invokeMethod(Object target, String name) {
        try {
            Method method = target.getClass().getDeclaredMethod(name);
            method.setAccessible(true);
            return method.invoke(target);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private record ActiveTargetSnapshot(Path gameDirectory, String instanceId,
                                        String isolationMode) {
    }

    private static ModFile contentFile(ModContentType type, String url, String fileName,
                                       byte[] content) {
        return new ModFile(
                ModSource.MODRINTH,
                "project-" + type.name(),
                "version-" + type.name(),
                "Test " + type.name(),
                "1.0",
                fileName,
                List.of(URI.create(url)),
                sha1(content),
                "",
                content.length,
                List.of("1.21.5"),
                type == ModContentType.MOD ? List.of("fabric") : List.of(),
                List.of(),
                "2026-01-01T00:00:00Z",
                0L);
    }

    private static ModFile modpackFile(String url, byte[] content) {
        return new ModFile(
                ModSource.CURSEFORGE,
                "1",
                "1",
                "Test Pack",
                "1.0",
                "pack.zip",
                List.of(URI.create(url)),
                sha1(content),
                "",
                content.length,
                List.of("1.21.5"),
                List.of(),
                List.of(),
                "2026-01-01T00:00:00Z",
                0L);
    }

    private static void invokeRefreshDownloadState(ModDetailView view, DownloadTask task,
                                                   CamlButton button) throws Exception {
        Method method = ModDetailView.class.getDeclaredMethod(
                "refreshDownloadState", DownloadTask.class, CamlButton.class);
        method.setAccessible(true);
        onFxThread(() -> {
            try {
                method.invoke(view, task, button);
            } catch (InvocationTargetException error) {
                Throwable cause = error.getCause();
                if (cause instanceof RuntimeException runtime) {
                    throw runtime;
                }
                throw new IllegalStateException(cause);
            } catch (IllegalAccessException error) {
                throw new IllegalStateException(error);
            }
            return null;
        });
    }

    private static Button findButton(Node node, String text) {
        if (node instanceof Button button && text.equals(button.getText())) {
            return button;
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                Button found = findButton(child, text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static byte[] modpackZip() throws IOException {
        byte[] manifest = """
                {
                  "manifestType": "minecraftModpack",
                  "name": "Test Pack",
                  "version": "1.0",
                  "minecraft": {"version": "1.21.5"},
                  "files": [],
                  "overrides": "overrides"
                }
                """.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write(manifest);
            zip.closeEntry();
        }
        return output.toByteArray();
    }

    private static byte[] worldZip() throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("level.dat"));
            zip.write("level".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return output.toByteArray();
    }

    private static void serveFixture(TestServer server, String prefix, VersionFixture fixture) {
        server.serve(prefix + MANIFEST_PATH, fixture.manifest());
        server.serve(prefix + "/version.json", fixture.versionJson());
        server.serve(prefix + "/test.jar", fixture.client());
        server.serve(prefix + "/libraries/com/example/lib/1.0/lib-1.0.jar", fixture.library());
        server.serve(prefix + "/assets.json", fixture.assetIndex());
        server.servePrefix(prefix + "/assets/", exchange -> respond(exchange, fixture.asset()));
    }

    private static VersionFixture versionFixture() {
        byte[] client = "client".getBytes(StandardCharsets.UTF_8);
        byte[] library = "library".getBytes(StandardCharsets.UTF_8);
        byte[] asset = "asset-1".getBytes(StandardCharsets.UTF_8);
        String assetIndexJson = "{\"objects\": {\"test/1\": {\"hash\": \"%s\", \"size\": %d}}}"
                .formatted(sha1(asset), asset.length);
        byte[] assetIndex = assetIndexJson.getBytes(StandardCharsets.UTF_8);
        String versionJson = """
                {
                  "id": "1.21.5",
                  "type": "release",
                  "mainClass": "net.minecraft.client.main.Main",
                  "downloads": {
                    "client": {
                      "sha1": "%s",
                      "size": %d,
                      "url": "https://piston-data.mojang.com/test.jar"
                    }
                  },
                  "assetIndex": {
                    "id": "5",
                    "sha1": "%s",
                    "size": %d,
                    "totalSize": %d,
                    "url": "https://piston-meta.mojang.com/assets.json"
                  },
                  "libraries": [{
                    "name": "com.example:lib:1.0",
                    "downloads": {
                      "artifact": {
                        "path": "com/example/lib/1.0/lib-1.0.jar",
                        "sha1": "%s",
                        "size": %d,
                        "url": "https://libraries.minecraft.net/com/example/lib/1.0/lib-1.0.jar"
                      }
                    }
                  }]
                }
                """.formatted(
                sha1(client), client.length,
                sha1(assetIndex), assetIndex.length, assetIndex.length,
                sha1(library), library.length);
        byte[] versionBytes = versionJson.getBytes(StandardCharsets.UTF_8);
        String manifestJson = """
                {
                  "latest": {"release": "1.21.5", "snapshot": "1.21.5"},
                  "versions": [{
                    "id": "1.21.5",
                    "type": "release",
                    "url": "https://piston-meta.mojang.com/version.json",
                    "time": "2026-01-01T00:00:00+00:00",
                    "releaseTime": "2026-01-01T00:00:00+00:00",
                    "sha1": "%s"
                  }]
                }
                """.formatted(sha1(versionBytes));
        return new VersionFixture(client, library, asset, assetIndex, versionBytes,
                manifestJson.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha1(byte[] content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            return HexFormat.of().formatHex(digest.digest(content));
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    private static void respond(HttpExchange exchange, byte[] body) throws IOException {
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    private record VersionFixture(
            byte[] client,
            byte[] library,
            byte[] asset,
            byte[] assetIndex,
            byte[] versionJson,
            byte[] manifest
    ) {
    }

    private static final class UncaughtCapture implements AutoCloseable {
        private final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        private final CountDownLatch reported = new CountDownLatch(1);
        private final AtomicReference<Throwable> failure = new AtomicReference<>();

        private UncaughtCapture() {
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
                failure.compareAndSet(null, error);
                reported.countDown();
            });
        }

        private boolean await(long timeout, TimeUnit unit) throws InterruptedException {
            return reported.await(timeout, unit);
        }

        private Throwable failure() {
            return failure.get();
        }

        @Override
        public void close() {
            Thread.setDefaultUncaughtExceptionHandler(previous);
        }
    }

    private static final class RecordingFrontendServices extends FrontendServices {
        private final List<String> operations = new CopyOnWriteArrayList<>();
        private WorkExitGate workExitGate;
        private ReturnGate returnGate;

        private RecordingFrontendServices(CAMLBackend backend) {
            super(backend);
        }

        private WorkExitGate interceptWorkExitOnCancellation() {
            WorkExitGate gate = new WorkExitGate();
            workExitGate = gate;
            return gate;
        }

        private ReturnGate interceptReturnAfterBackendSuccess() {
            ReturnGate gate = new ReturnGate();
            returnGate = gate;
            return gate;
        }

        @Override
        public <T> DownloadTask startManagedDownload(
                DownloadTask.Managed managed, String operation, IoSupplier<T> supplier,
                Consumer<T> onSuccess, Consumer<String> onError,
                Consumer<DownloadTask> onStarted, Consumer<DownloadTask> register) {
            operations.add(operation);
            IoSupplier<T> intercepted = supplier;
            WorkExitGate exitGate = workExitGate;
            if (exitGate != null) {
                IoSupplier<T> delegate = intercepted;
                intercepted = () -> {
                    try {
                        return delegate.get();
                    } catch (InterruptedException failure) {
                        exitGate.holdAfterInterrupt(failure);
                        throw failure;
                    } catch (CancellationException failure) {
                        exitGate.holdAfterInterrupt(failure);
                        throw failure;
                    }
                };
            }
            ReturnGate returnGate = this.returnGate;
            if (returnGate != null) {
                IoSupplier<T> delegate = intercepted;
                intercepted = () -> returnGate.awaitReturn(delegate.get());
            }
            return super.startManagedDownload(managed, operation, intercepted, onSuccess, onError,
                    onStarted, register);
        }

        private String lastOperation() {
            return operations.getLast();
        }
    }

    private static final class WorkExitGate {
        private final CountDownLatch interrupted = new CountDownLatch(1);
        private final CountDownLatch releaseExit = new CountDownLatch(1);
        private final CountDownLatch prematureExit = new CountDownLatch(1);

        private void holdAfterInterrupt(Throwable failure) {
            boolean restoreInterrupt = Thread.interrupted()
                    || failure instanceof InterruptedException;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);

            interrupted.countDown();

            try {
                while (true) {
                    try {
                        long remaining = deadline - System.nanoTime();
                        if (remaining <= 0
                                || !releaseExit.await(remaining, TimeUnit.NANOSECONDS)) {
                            throw new AssertionError("releaseExit timeout", failure);
                        }
                        return;
                    } catch (InterruptedException further) {
                        restoreInterrupt = true;
                        if (further != failure) {
                            failure.addSuppressed(further);
                        }
                    }
                }
            } finally {
                if (releaseExit.getCount() != 0) {
                    prematureExit.countDown();
                }
                if (restoreInterrupt) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        private boolean awaitInterrupted() throws InterruptedException {
            return interrupted.await(10, TimeUnit.SECONDS);
        }

        private boolean awaitPrematureExit(long timeout, TimeUnit unit) throws InterruptedException {
            return prematureExit.await(timeout, unit);
        }

        private boolean isReleased() {
            return releaseExit.getCount() == 0;
        }

        private void release() {
            releaseExit.countDown();
        }
    }

    private static final class ReturnGate {
        private final CountDownLatch backendReturned = new CountDownLatch(1);
        private final CountDownLatch interrupted = new CountDownLatch(1);
        private final CountDownLatch releaseReturn = new CountDownLatch(1);

        private <T> T awaitReturn(T value) {
            backendReturned.countDown();
            boolean interruptedThread = false;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            try {
                while (true) {
                    try {
                        long remaining = deadline - System.nanoTime();
                        if (remaining <= 0) {
                            throw new AssertionError("releaseReturn timeout");
                        }
                        if (releaseReturn.await(remaining, TimeUnit.NANOSECONDS)) {
                            return value;
                        }
                    } catch (InterruptedException ignored) {
                        interruptedThread = true;
                        interrupted.countDown();
                    }
                }
            } finally {
                if (interruptedThread) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        private boolean awaitBackendReturned() throws InterruptedException {
            return backendReturned.await(30, TimeUnit.SECONDS);
        }

        private boolean awaitInterrupted() throws InterruptedException {
            return interrupted.await(10, TimeUnit.SECONDS);
        }

        private void release() {
            releaseReturn.countDown();
        }
    }

    private static final class ControlledModDownloadsViewModel extends DownloadsViewModel {
        private final ModProjectSummary summary;
        private final ModFile file;
        private final AtomicReference<DownloadTask.Managed> managedRef = new AtomicReference<>();

        private ControlledModDownloadsViewModel(FrontendServices services,
                                                ModProjectSummary summary, ModFile file) {
            super(services);
            this.summary = summary;
            this.file = file;
        }

        @Override
        public AsyncTaskHandle<ModProjectDetail> fetchContentProject(
                ModContentType type,
                ModSource source,
                String projectId,
                Consumer<ModProjectDetail> onLoaded,
                Consumer<String> onError) {
            ModProjectDetail detail = new ModProjectDetail(summary, "", List.of(file));
            onLoaded.accept(detail);
            CompletableFuture<ModProjectDetail> future = CompletableFuture.completedFuture(detail);
            return new AsyncTaskHandle<>(future, future);
        }

        @Override
        public DownloadTask startContentInstall(ModContentType type, ModFile contentFile,
                                                String instanceId,
                                                Consumer<ModDownloadResult> onSuccess,
                                                Consumer<String> onError) {
            return cancellingTask();
        }

        @Override
        public DownloadTask startContentInstallAtTarget(ModContentType type, ModFile contentFile,
                                                        ContentInstallTarget target,
                                                        Consumer<ModDownloadResult> onSuccess,
                                                        Consumer<String> onError) {
            return cancellingTask();
        }

        private DownloadTask cancellingTask() {
            DownloadTask.Managed managed = DownloadTask.createManaged(
                    "download.progress.title", new Object[]{"content"}, "content");
            assertTrue(managed.control().tryStart());
            assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING,
                    managed.control().requestCancel());
            managedRef.set(managed);
            registerDownloadTask(managed.task());
            return managed.task();
        }
    }

    private static final class FixtureContentDownloadsViewModel extends DownloadsViewModel {
        private final ModProjectSummary summary;
        private final ModFile file;

        private FixtureContentDownloadsViewModel(FrontendServices services,
                                                 ModProjectSummary summary, ModFile file) {
            super(services);
            this.summary = summary;
            this.file = file;
        }

        @Override
        public AsyncTaskHandle<ModProjectDetail> fetchContentProject(
                ModContentType type,
                ModSource source,
                String projectId,
                Consumer<ModProjectDetail> onLoaded,
                Consumer<String> onError) {
            ModProjectDetail detail = new ModProjectDetail(summary, "", List.of(file));
            onLoaded.accept(detail);
            CompletableFuture<ModProjectDetail> future = CompletableFuture.completedFuture(detail);
            return new AsyncTaskHandle<>(future, future);
        }
    }

    private static final class ModDetailFixture implements AutoCloseable {
        private final ModDetailView view;
        private final CamlButton button;
        private final FixtureContentDownloadsViewModel downloads;

        private ModDetailFixture(ModDetailView view, CamlButton button,
                                 FixtureContentDownloadsViewModel downloads) {
            this.view = view;
            this.button = button;
            this.downloads = downloads;
        }

        @Override
        public void close() throws Exception {
            onFxThread(() -> {
                view.dispose();
                return null;
            });
        }
    }

    private static final class TestEnv implements AutoCloseable {
        private final CAMLBackend backend;
        private final RecordingFrontendServices services;
        private final DownloadsViewModel viewModel;
        private final LaunchSettings settings;

        private TestEnv(CAMLBackend backend, RecordingFrontendServices services,
                        DownloadsViewModel viewModel, LaunchSettings settings) {
            this.backend = backend;
            this.services = services;
            this.viewModel = viewModel;
            this.settings = settings;
        }

        @Override
        public void close() {
            services.shutdown();
            backend.close();
        }
    }

    private static final class LaneBlocker implements AutoCloseable {
        private final CountDownLatch releaseLatch = new CountDownLatch(1);
        private final CountDownLatch finishedLatch = new CountDownLatch(1);

        private static LaneBlocker block(FrontendServices services) throws Exception {
            LaneBlocker blocker = new LaneBlocker();
            CountDownLatch entered = new CountDownLatch(1);
            services.runDownload("blocked-download", () -> {
                entered.countDown();
                try {
                    if (!blocker.releaseLatch.await(15, TimeUnit.SECONDS)) {
                        throw new IOException("timed out waiting to release blocker");
                    }
                    return null;
                } finally {
                    blocker.finishedLatch.countDown();
                }
            }, null, null);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            return blocker;
        }

        private void release() throws InterruptedException {
            releaseLatch.countDown();
            assertTrue(finishedLatch.await(5, TimeUnit.SECONDS));
        }

        @Override
        public void close() {
            releaseLatch.countDown();
        }
    }

    @FunctionalInterface
    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private static final class TestServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "download-task-integration-http");
            thread.setDaemon(true);
            return thread;
        });
        private final List<String> requests = new CopyOnWriteArrayList<>();
        private boolean started;

        private TestServer() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
        }

        private void serve(String path, byte[] body) {
            serve(path, exchange -> respond(exchange, body));
        }

        private void serve(String path, Handler handler) {
            server.createContext(path, exchange -> {
                requests.add(exchange.getRequestURI().getPath());
                handler.handle(exchange);
            });
        }

        private void servePrefix(String prefix, Handler handler) {
            serve(prefix, handler);
        }

        private void start() {
            server.start();
            started = true;
        }

        private String base() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private List<String> requests() {
            return List.copyOf(requests);
        }

        @Override
        public void close() {
            if (started) {
                server.stop(0);
            }
            executor.shutdownNow();
        }
    }
}
