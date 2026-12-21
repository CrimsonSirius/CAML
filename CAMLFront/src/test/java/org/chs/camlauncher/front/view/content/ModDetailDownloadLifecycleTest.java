package org.chs.camlauncher.front.view.content;

import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;
import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.mod.model.DownloadedFile;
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
import org.chs.camlauncher.front.task.DownloadTelemetry;
import org.chs.camlauncher.front.text.ErrorText;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.view.FxTestSupport;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.content.ContentDetailViewModel;
import org.chs.camlauncher.front.viewmodel.download.DownloadsViewModel;
import org.chs.camlauncher.ui.control.CamlButton;
import org.chs.camlauncher.ui.theme.CamlMotion;
import org.chs.camlauncher.ui.theme.CamlTheme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.chs.camlauncher.front.view.FxTestSupport.addStylesheet;
import static org.chs.camlauncher.front.view.FxTestSupport.onFxThread;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModDetailDownloadLifecycleTest {
    @TempDir
    Path tempDirectory;

    private UiTextTestScope uiText;
    private boolean previousReduceMotion;

    @BeforeAll
    static void startToolkit() throws Exception {
        FxTestSupport.ensureStarted();
    }

    @BeforeEach
    void initializeUiText() throws Exception {
        previousReduceMotion = CamlMotion.reduceMotion();
        CamlMotion.setReduceMotion(true);
        uiText = UiTextTestScope.initialize(tempDirectory.resolve("ui"));
    }

    @AfterEach
    void restoreUiText() {
        CamlMotion.setReduceMotion(previousReduceMotion);
        if (uiText != null) {
            uiText.close();
        }
    }

    @Test
    void asyncSuccessRestoresButtonAndKeepsSuccessStatus() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("async-success"), ModContentType.MOD)) {
            h.downloads.behavior = (type, file, instance, success, error) -> h.newTask();
            h.clickDownload();
            DownloadTask task = h.downloads.lastTask;
            assertNotNull(task);
            assertTrue(onFxThread(() -> h.downloadButton().isDisabled()));
            assertEquals(downloadingStatus(h.type, h.file.name()), h.statusText());
            assertEquals(1, taskListenerCount(task));

            Path resultPath = tempDirectory.resolve("result.jar");
            onFxThread(() -> {
                task.complete();
                h.downloads.lastSuccess.accept(new DownloadedFile(resultPath, h.file));
                return null;
            });

            assertFalse(onFxThread(() -> h.downloadButton().isDisabled()));
            assertEquals(successStatus(h.type, resultPath), h.statusText());
            assertEquals(1, h.downloads.downloadTasks().size());
            assertListenersCleaned(h.view, task);
        }
    }

    @Test
    void asyncFailureRestoresButtonAndDisplaysFailureMessage() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("async-failure"), ModContentType.MOD)) {
            h.downloads.behavior = (type, file, instance, success, error) -> h.newTask();
            h.clickDownload();
            DownloadTask task = h.downloads.lastTask;

            onFxThread(() -> {
                task.fail("network failure");
                h.downloads.lastError.accept("network failure");
                return null;
            });

            assertFalse(onFxThread(() -> h.downloadButton().isDisabled()));
            assertEquals(failureStatus(h.type, "network failure"), h.statusText());
            assertEquals(1, h.downloads.downloadTasks().size());
            assertListenersCleaned(h.view, task);
        }
    }

    @Test
    void asyncCancelRestoresButtonAndDisplaysCancelStatus() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("async-cancel"), ModContentType.MOD)) {
            h.downloads.behavior = (type, file, instance, success, error) -> {
                DownloadTask task = h.newTask();
                task.attach(() -> true);
                return task;
            };
            h.clickDownload();
            DownloadTask task = h.downloads.lastTask;

            onFxThread(() -> {
                assertTrue(task.cancel());
                return null;
            });

            assertFalse(onFxThread(() -> h.downloadButton().isDisabled()));
            assertEquals(UiText.tr("download.progress.cancelledHint"), h.statusText());
            assertTrue(task.snapshot().cancelled());
            assertListenersCleaned(h.view, task);
        }
    }

    @Test
    void alreadyCancelledTaskRestoresButton() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("pre-cancelled"), ModContentType.MOD)) {
            h.downloads.behavior = (type, file, instance, success, error) -> {
                DownloadTask task = h.newTask();
                task.attach(() -> true);
                task.cancel();
                return task;
            };

            h.clickDownload();

            DownloadTask task = h.downloads.lastTask;
            assertFalse(onFxThread(() -> h.downloadButton().isDisabled()));
            assertEquals(UiText.tr("download.progress.cancelledHint"), h.statusText());
            assertTrue(task.snapshot().cancelled());
            assertEquals(1, h.downloads.downloadTasks().size());
            assertListenersCleaned(h.view, task);
        }
    }

    @Test
    void cancellingTaskKeepsButtonDisabledUntilTerminal() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("cancelling"), ModContentType.MOD)) {
            AtomicReference<DownloadTask.Managed> managedRef = new AtomicReference<>();
            h.downloads.behavior = (type, file, instance, success, error) -> {
                DownloadTask.Managed managed = DownloadTask.createManaged(
                        "download.progress.title", new Object[]{"content"}, "content");
                assertTrue(managed.control().tryStart());
                assertEquals(DownloadTask.CancelResult.SIGNAL_RUNNING,
                        managed.control().requestCancel());
                managedRef.set(managed);
                h.downloads.registerDownloadTask(managed.task());
                return managed.task();
            };

            h.clickDownload();

            DownloadTask task = managedRef.get().task();
            assertTrue(task.isCancelling());
            assertFalse(task.isTerminal());
            assertTrue(onFxThread(() -> h.downloadButton().isDisabled()));
            assertEquals(downloadingStatus(h.type, h.file().name()), h.statusText());
            assertEquals(1, downloadTaskListeners(h.view).size());
            assertEquals(1, taskListenerCount(task));

            onFxThread(() -> {
                assertTrue(managedRef.get().control().tryCancelAfterExit());
                assertTrue(managedRef.get().control().dispatchTerminalOnce());
                return null;
            });

            assertTrue(task.isTerminal());
            assertFalse(onFxThread(() -> h.downloadButton().isDisabled()));
            assertEquals(UiText.tr("download.progress.cancelledHint"), h.statusText());
            assertListenersCleaned(h.view, task);
        }
    }

    @Test
    void alreadyFailedTaskRestoresButton() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("pre-failed"), ModContentType.MOD)) {
            h.downloads.behavior = (type, file, instance, success, error) -> {
                DownloadTask task = h.newTask();
                task.fail("pre-failed");
                return task;
            };

            h.clickDownload();

            DownloadTask task = h.downloads.lastTask;
            assertFalse(onFxThread(() -> h.downloadButton().isDisabled()));
            assertEquals(failureStatus(h.type, "pre-failed"), h.statusText());
            assertTrue(task.snapshot().failed());
            assertEquals(1, h.downloads.downloadTasks().size());
            assertListenersCleaned(h.view, task);
        }
    }

    @Test
    void alreadyFailedTaskKeepsExistingErrorCallbackText() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("pre-failed-error"), ModContentType.MOD)) {
            h.downloads.behavior = (type, file, instance, success, error) -> {
                DownloadTask task = h.newTask();
                task.fail("raw failure");
                error.accept("specific error");
                return task;
            };

            h.clickDownload();

            DownloadTask task = h.downloads.lastTask;
            assertFalse(onFxThread(() -> h.downloadButton().isDisabled()));
            assertEquals(failureStatus(h.type, "specific error"), h.statusText());
            assertListenersCleaned(h.view, task);
        }
    }

    @Test
    void alreadyCompletedTaskRestoresButtonAndPreservesSuccessStatus() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("pre-completed"), ModContentType.MOD)) {
            Path resultPath = tempDirectory.resolve("pre-completed.jar");
            h.downloads.behavior = (type, file, instance, success, error) -> {
                DownloadTask task = h.newTask();
                task.complete();
                success.accept(new DownloadedFile(resultPath, file));
                return task;
            };

            h.clickDownload();

            DownloadTask task = h.downloads.lastTask;
            assertFalse(onFxThread(() -> h.downloadButton().isDisabled()));
            assertEquals(successStatus(h.type, resultPath), h.statusText());
            assertTrue(task.snapshot().finished());
            assertListenersCleaned(h.view, task);
        }
    }

    @Test
    void synchronousInstallFailureRestoresButtonForAllContentTypes() throws Exception {
        for (ModContentType type : ModContentType.values()) {
            try (Harness h = new Harness(tempDirectory.resolve(
                    "sync-" + type.name().toLowerCase(Locale.ROOT)), type)) {
                AtomicReference<DownloadTask> registered = new AtomicReference<>();
                h.downloads.behavior = (contentType, file, instance, success, error) -> {
                    DownloadTask task = h.newTask();
                    task.fail("runner failure");
                    registered.set(task);
                    throw new IllegalStateException("sync failure");
                };

                h.clickDownload();

                IllegalStateException expected = new IllegalStateException("sync failure");
                assertFalse(onFxThread(() -> h.downloadButton().isDisabled()), type.name());
                assertEquals(ErrorText.translate(expected), h.statusText(), type.name());
                assertEquals(1, h.downloads.downloadTasks().size(), type.name());
                DownloadTask task = registered.get();
                assertNotNull(task);
                assertTrue(task.snapshot().failed());
                assertEquals("runner failure", task.snapshot().failureMessage());
                assertListenersCleaned(h.view, task);
            }
        }
    }

    @Test
    void alreadyCancelledTaskRestoresButtonForAllContentTypes() throws Exception {
        for (ModContentType type : ModContentType.values()) {
            try (Harness h = new Harness(tempDirectory.resolve(
                    "cancelled-" + type.name().toLowerCase(Locale.ROOT)), type)) {
                h.downloads.behavior = (contentType, file, instance, success, error) -> {
                    DownloadTask task = h.newTask();
                    task.markCancelled();
                    return task;
                };

                h.clickDownload();

                DownloadTask task = h.downloads.lastTask;
                assertFalse(onFxThread(() -> h.downloadButton().isDisabled()), type.name());
                assertEquals(UiText.tr("download.progress.cancelledHint"), h.statusText(), type.name());
                assertTrue(task.snapshot().cancelled());
                assertEquals(1, h.downloads.downloadTasks().size(), type.name());
                assertListenersCleaned(h.view, task);
            }
        }
    }

    @Test
    void nullInstallResultRestoresButton() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("null-result"), ModContentType.MOD)) {
            h.downloads.behavior = (type, file, instance, success, error) -> null;

            h.clickDownload();

            assertFalse(onFxThread(() -> h.downloadButton().isDisabled()));
            assertEquals(1, h.downloads.installCalls);
            assertTrue(h.downloads.downloadTasks().isEmpty());
            assertTrue(downloadTaskListeners(h.view).isEmpty());
        }
    }

    @Test
    void failureCanRetryDownload() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("retry-failure"), ModContentType.MOD)) {
            h.downloads.behavior = (type, file, instance, success, error) -> h.newTask();
            h.clickDownload();
            DownloadTask first = h.downloads.lastTask;
            onFxThread(() -> {
                first.fail("first failure");
                h.downloads.lastError.accept("first failure");
                return null;
            });
            assertFalse(onFxThread(() -> h.downloadButton().isDisabled()));

            Path resultPath = tempDirectory.resolve("retry.jar");
            h.downloads.behavior = (type, file, instance, success, error) -> h.newTask();
            h.clickDownload();
            DownloadTask second = h.downloads.lastTask;
            assertEquals(2, h.downloads.installCalls);
            assertTrue(onFxThread(() -> h.downloadButton().isDisabled()));
            onFxThread(() -> {
                second.complete();
                h.downloads.lastSuccess.accept(new DownloadedFile(resultPath, h.file));
                return null;
            });

            assertFalse(onFxThread(() -> h.downloadButton().isDisabled()));
            assertEquals(successStatus(h.type, resultPath), h.statusText());
            assertListenersCleaned(h.view, second);
        }
    }

    @Test
    void cancelCanRetryDownload() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("retry-cancel"), ModContentType.MOD)) {
            h.downloads.behavior = (type, file, instance, success, error) -> {
                DownloadTask task = h.newTask();
                task.attach(() -> true);
                return task;
            };
            h.clickDownload();
            DownloadTask first = h.downloads.lastTask;
            onFxThread(() -> {
                first.cancel();
                return null;
            });
            assertFalse(onFxThread(() -> h.downloadButton().isDisabled()));

            Path resultPath = tempDirectory.resolve("retry-cancel.jar");
            h.downloads.behavior = (type, file, instance, success, error) -> h.newTask();
            h.clickDownload();
            DownloadTask second = h.downloads.lastTask;
            assertEquals(2, h.downloads.installCalls);
            onFxThread(() -> {
                second.complete();
                h.downloads.lastSuccess.accept(new DownloadedFile(resultPath, h.file));
                return null;
            });

            assertFalse(onFxThread(() -> h.downloadButton().isDisabled()));
            assertEquals(successStatus(h.type, resultPath), h.statusText());
            assertListenersCleaned(h.view, second);
        }
    }

    @Test
    void oldTaskCompletionDoesNotRestoreButtonForNewTask() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("old-task"), ModContentType.MOD)) {
            AtomicReference<DownloadTask> firstTask = new AtomicReference<>();
            h.downloads.behavior = (type, file, instance, success, error) -> {
                DownloadTask task = h.newTask();
                firstTask.set(task);
                return task;
            };
            invokeStartDownload(h, h.file());
            DownloadTask first = firstTask.get();
            assertNotNull(first);

            h.downloads.behavior = (type, file, instance, success, error) -> h.newTask();
            invokeStartDownload(h, h.file());
            DownloadTask second = h.downloads.lastTask;
            assertEquals(2, h.downloads.installCalls);
            assertTrue(onFxThread(() -> h.downloadButton().isDisabled()));
            assertEquals(2, downloadTaskListeners(h.view).size());
            assertEquals(1, activeButtonTasks(h.view).size());

            onFxThread(() -> {
                first.fail("old task failure");
                return null;
            });

            assertTrue(onFxThread(() -> h.downloadButton().isDisabled()));
            assertEquals(downloadingStatus(h.type, h.file().name()), h.statusText());
            assertEquals(1, downloadTaskListeners(h.view).size());
            assertEquals(0, taskListenerCount(first));

            Path resultPath = tempDirectory.resolve("new-task.jar");
            onFxThread(() -> {
                second.complete();
                h.downloads.lastSuccess.accept(new DownloadedFile(resultPath, h.file()));
                return null;
            });

            assertFalse(onFxThread(() -> h.downloadButton().isDisabled()));
            assertEquals(successStatus(h.type, resultPath), h.statusText());
            assertListenersCleaned(h.view, second);
        }
    }

    @Test
    void lateCallbacksFromPreviousOperationDoNotOverwriteCurrentStatus() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("late-callbacks"), ModContentType.MOD)) {
            h.downloads.behavior = (type, file, instance, success, error) -> h.newTask();
            h.clickDownload();
            DownloadTask first = h.downloads.lastTask;
            Consumer<ModDownloadResult> firstSuccess = h.downloads.lastSuccess;
            Consumer<String> firstError = h.downloads.lastError;
            assertNotNull(first);

            invokeStartDownload(h, h.file());
            DownloadTask second = h.downloads.lastTask;
            assertNotNull(second);
            assertTrue(first != second);
            String secondStatus = h.statusText();
            assertEquals(downloadingStatus(h.type, h.file.name()), secondStatus);

            Path oldPath = tempDirectory.resolve("late-old.jar");
            onFxThread(() -> {
                firstSuccess.accept(new DownloadedFile(oldPath, h.file));
                firstError.accept("late old failure");
                return null;
            });
            assertEquals(secondStatus, h.statusText());

            Path resultPath = tempDirectory.resolve("latest.jar");
            onFxThread(() -> {
                first.complete();
                second.complete();
                h.downloads.lastSuccess.accept(new DownloadedFile(resultPath, h.file));
                return null;
            });
            assertFalse(onFxThread(() -> h.downloadButton().isDisabled()));
            assertEquals(successStatus(h.type, resultPath), h.statusText());
            assertListenersCleaned(h.view, second);
            assertEquals(0, taskListenerCount(first));
        }
    }

    @Test
    void differentFilesCompleteIndependentlyWithoutOverwritingNewStatus() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("different-files"), ModContentType.MOD)) {
            AtomicInteger calls = new AtomicInteger();
            AtomicReference<DownloadTask> firstRef = new AtomicReference<>();
            AtomicReference<DownloadTask> secondRef = new AtomicReference<>();
            h.downloads.behavior = (type, file, instance, success, error) -> {
                DownloadTask task = h.newTask();
                if (calls.getAndIncrement() == 0) {
                    firstRef.set(task);
                } else {
                    secondRef.set(task);
                }
                return task;
            };

            ModFile firstFile = createFile(ModContentType.MOD, "First Mod", "first-mod.jar");
            ModFile secondFile = createFile(ModContentType.MOD, "Second Mod", "second-mod.jar");
            CamlButton[] buttons = onFxThread(() -> new CamlButton[]{
                    CamlButton.filled("first"), CamlButton.filled("second")});
            invokeStartDownload(h, firstFile, buttons[0]);
            invokeStartDownload(h, secondFile, buttons[1]);
            DownloadTask first = firstRef.get();
            DownloadTask second = secondRef.get();
            assertNotNull(first);
            assertNotNull(second);
            assertTrue(first != second);
            assertTrue(onFxThread(buttons[0]::isDisabled));
            assertTrue(onFxThread(buttons[1]::isDisabled));
            String secondDownloading = downloadingStatus(ModContentType.MOD, secondFile.name());
            assertEquals(secondDownloading, h.statusText());

            onFxThread(() -> {
                first.complete();
                return null;
            });
            assertFalse(onFxThread(buttons[0]::isDisabled));
            assertTrue(onFxThread(buttons[1]::isDisabled));
            assertEquals(secondDownloading, h.statusText());

            Path resultPath = tempDirectory.resolve("second.jar");
            onFxThread(() -> {
                second.complete();
                h.downloads.lastSuccess.accept(new DownloadedFile(resultPath, secondFile));
                return null;
            });
            assertFalse(onFxThread(buttons[1]::isDisabled));
            assertEquals(successStatus(ModContentType.MOD, resultPath), h.statusText());
            assertTrue(downloadTaskListeners(h.view).isEmpty());
            assertTrue(activeButtonTasks(h.view).isEmpty());
        }
    }

    @Test
    void disposedPageDoesNotUpdateOnLateTaskCallback() throws Exception {
        try (Harness h = new Harness(tempDirectory.resolve("disposed"), ModContentType.MOD)) {
            h.downloads.behavior = (type, file, instance, success, error) -> h.newTask();
            h.clickDownload();
            DownloadTask task = h.downloads.lastTask;
            Button button = h.downloadButton();
            Label status = h.statusLabel();
            String downloading = h.statusText();
            assertTrue(onFxThread(button::isDisabled));
            assertEquals(1, downloadTaskListeners(h.view).size());
            assertEquals(1, activeButtonTasks(h.view).size());
            assertEquals(1, taskListenerCount(task));

            h.disposeView();
            onFxThread(() -> {
                task.fail("late failure");
                h.downloads.lastError.accept("late failure");
                return null;
            });

            assertTrue(onFxThread(button::isDisabled));
            assertEquals(downloading, onFxThread(status::getText));
            assertListenersCleaned(h.view, task);
        }
    }

    private static void assertListenersCleaned(ModDetailView view, DownloadTask task) throws Exception {
        assertEquals(0, downloadTaskListeners(view).size());
        assertEquals(0, activeButtonTasks(view).size());
        if (task != null) {
            assertEquals(0, taskListenerCount(task));
        }
    }

    private static void invokeStartDownload(Harness h, ModFile file) throws Exception {
        invokeStartDownload(h, file, (CamlButton) h.downloadButton());
    }

    private static void invokeStartDownload(Harness h, ModFile file, CamlButton button) throws Exception {
        Method method = ModDetailView.class.getDeclaredMethod(
                "startDownload", ModFile.class, CamlButton.class);
        method.setAccessible(true);
        onFxThread(() -> {
            try {
                method.invoke(h.view, file, button);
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

    @SuppressWarnings("unchecked")
    private static Map<DownloadTask, Runnable> downloadTaskListeners(ModDetailView view)
            throws Exception {
        Field field = ModDetailView.class.getDeclaredField("downloadTaskListeners");
        field.setAccessible(true);
        return (Map<DownloadTask, Runnable>) field.get(view);
    }

    @SuppressWarnings("unchecked")
    private static Map<Button, DownloadTask> activeButtonTasks(ModDetailView view) throws Exception {
        Field field = ModDetailView.class.getDeclaredField("activeButtonTasks");
        field.setAccessible(true);
        return (Map<Button, DownloadTask>) field.get(view);
    }

    private static int taskListenerCount(DownloadTask task) throws Exception {
        Field field = DownloadTask.class.getDeclaredField("listeners");
        field.setAccessible(true);
        return ((List<?>) field.get(task)).size();
    }

    private static String downloadingStatus(ModContentType type, String fileName) {
        return UiText.tr(type == ModContentType.MODPACK
                ? "modpacks.detail.installing"
                : "mods.detail.downloading", fileName);
    }

    private static String successStatus(ModContentType type, Path path) {
        return UiText.tr(type == ModContentType.MODPACK
                ? "modpacks.detail.installed"
                : "mods.detail.downloaded", path);
    }

    private static String failureStatus(ModContentType type, String message) {
        String prefix = switch (type) {
            case MOD -> "mods";
            case MODPACK -> "modpacks";
            case SHADER -> "shaders";
            case RESOURCE_PACK -> "resourcepacks";
            case WORLD -> "maps";
        };
        return UiText.tr(prefix + ".search.failed", message);
    }

    private static ModFile createFile(ModContentType type) {
        return createFile(type, "Test " + type.directoryName(),
                "test-" + type.modrinthProjectType() + ".jar");
    }

    private static ModFile createFile(ModContentType type, String name, String fileName) {
        return new ModFile(
                ModSource.MODRINTH,
                "project",
                "version",
                name,
                "1.0.0",
                fileName,
                List.of(URI.create("https://example.invalid/test.jar")),
                "hash",
                "",
                1L,
                List.of("1.20.1"),
                type == ModContentType.MOD ? List.of("fabric") : List.of(),
                List.of(),
                "2026-01-01T00:00:00Z",
                0L);
    }

    private static ModProjectSummary summary(ModContentType type) {
        return new ModProjectSummary(
                ModSource.MODRINTH,
                "project",
                "test-project",
                "Test Project " + type.modrinthProjectType(),
                "Test summary",
                "Test author",
                "",
                0L,
                "2026-01-01T00:00:00Z",
                List.of(),
                List.of("1.20.1"),
                type == ModContentType.MOD ? List.of("fabric") : List.of(),
                "");
    }

    private static final class ControlledDownloadsViewModel extends DownloadsViewModel {
        @FunctionalInterface
        private interface InstallBehavior {
            DownloadTask install(ModContentType type, ModFile file, String instanceId,
                                 Consumer<ModDownloadResult> onSuccess,
                                 Consumer<String> onError);
        }

        private final ModContentType type;
        private final ModProjectSummary summary;
        private final ModFile file;
        private InstallBehavior behavior = (contentType, contentFile, instance, success, error) -> null;
        private int installCalls;
        private DownloadTask lastTask;
        private Consumer<ModDownloadResult> lastSuccess;
        private Consumer<String> lastError;

        private ControlledDownloadsViewModel(FrontendServices services, ModContentType type,
                                             ModProjectSummary summary, ModFile file) {
            super(services);
            this.type = type;
            this.summary = summary;
            this.file = file;
        }

        @Override
        public AsyncTaskHandle<ModProjectDetail> fetchContentProject(
                ModContentType contentType, ModSource source, String projectId,
                Consumer<ModProjectDetail> onLoaded, Consumer<String> onError) {
            onLoaded.accept(new ModProjectDetail(summary, "", List.of(file)));
            return completed();
        }

        @Override
        public DownloadTask startContentInstall(ModContentType contentType, ModFile contentFile,
                                                String instanceId,
                                                Consumer<ModDownloadResult> onSuccess,
                                                Consumer<String> onError) {
            installCalls++;
            lastSuccess = onSuccess;
            lastError = onError;
            lastTask = behavior.install(contentType, contentFile, instanceId, onSuccess, onError);
            return lastTask;
        }

        private static <T> AsyncTaskHandle<T> completed() {
            CompletableFuture<T> future = CompletableFuture.completedFuture(null);
            return new AsyncTaskHandle<>(future, future);
        }
    }

    private static final class Harness implements AutoCloseable {
        private final CAMLBackend backend;
        private final FrontendServices services;
        private final ControlledDownloadsViewModel downloads;
        private final ModContentType type;
        private final ModFile file;
        private final ModDetailView view;
        private Button button;
        private boolean disposed;

        private Harness(Path root, ModContentType type) throws Exception {
            Path data = root.resolve("data");
            Path game = Files.createDirectories(root.resolve("game"));
            backend = new CAMLBackend(new BackendConfig(data, game));
            backend.start();
            services = new FrontendServices(backend);
            this.type = type;
            file = createFile(type);
            ModProjectSummary summary = summary(type);
            downloads = new ControlledDownloadsViewModel(services, type, summary, file);
            LaunchSettings settings = new LaunchSettings(
                    2048, game, false, "1.20.1",
                    JavaSelectionMode.AUTO, null, false, "");
            downloads.bindLaunchSettings(settings);
            ContentDetailViewModel content = new ContentDetailViewModel(downloads, type, summary);
            view = onFxThread(() -> {
                ModDetailView created = new ModDetailView(content);
                StackPane host = new StackPane(created);
                Scene scene = new Scene(host, 1000, 800);
                CamlTheme.install(scene);
                addStylesheet(scene, "/themes/coffee.css");
                addStylesheet(scene, "/styles/app.css");
                host.applyCss();
                host.layout();
                Button header = (Button) created.lookup(".app-mod-group-header");
                assertNotNull(header, "版本分组标题不存在");
                header.fire();
                created.applyCss();
                created.layout();
                String label = UiText.tr(type == ModContentType.MODPACK
                        ? "modpacks.detail.install"
                        : "mods.detail.download");
                button = findButton(created, label);
                assertNotNull(button, "下载按钮不存在: " + label);
                return created;
            });
        }

        private DownloadTask newTask() {
            DownloadTask task = new DownloadTask(
                    "download.progress.title", new Object[]{"content"}, "content",
                    new DownloadTelemetry(), new DownloadCancellationToken());
            downloads.registerDownloadTask(task);
            return task;
        }

        private ModFile file() {
            return file;
        }

        private Button downloadButton() {
            return button;
        }

        private void clickDownload() throws Exception {
            onFxThread(() -> {
                assertFalse(button.isDisabled(), "下载按钮不应处于禁用状态");
                button.fire();
                return null;
            });
        }

        private Label statusLabel() throws Exception {
            return onFxThread(() -> {
                Label label = (Label) view.lookup(".app-mod-status");
                assertNotNull(label, "状态标签不存在");
                return label;
            });
        }

        private String statusText() throws Exception {
            return onFxThread(() -> {
                Label label = (Label) view.lookup(".app-mod-status");
                assertNotNull(label, "状态标签不存在");
                return label.getText();
            });
        }

        private void disposeView() throws Exception {
            if (disposed) {
                return;
            }
            onFxThread(() -> {
                view.dispose();
                return null;
            });
            disposed = true;
        }

        @Override
        public void close() throws Exception {
            disposeView();
            services.shutdown();
            backend.close();
        }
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
}
