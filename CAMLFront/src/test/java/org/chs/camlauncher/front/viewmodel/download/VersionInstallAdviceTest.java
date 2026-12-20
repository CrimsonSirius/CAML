package org.chs.camlauncher.front.viewmodel.download;

import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.backend.runtime.model.JavaCompatibilityCheck;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionInstallAdviceTest {
    private static final URI URL = URI.create("https://example.invalid/a.jar");

    @Test
    void skipsJavaCheckWhenAdviceIsNone(@TempDir Path root) throws Exception {
        try (TestEnvironment env = new TestEnvironment(root)) {
            InstallRequest request = new InstallRequest(
                    "1.12.2", InstanceId.of("vanilla"), root.resolve("game"),
                    new LoaderSpec.Vanilla());

            env.viewModel.startVersionInstall(request, task -> {
            }, check -> {
            }, message -> {
            });

            assertEquals(0, env.services.checks.size());
            assertEquals(1, env.services.downloads);
        }
    }

    @Test
    void gameAdviceChecksGameJavaAndContinuesOnceAfterWarning(@TempDir Path root)
            throws Exception {
        try (TestEnvironment env = new TestEnvironment(root)) {
            OptiFineVersion optiFine = new OptiFineVersion(
                    "1.12.2", "HD_U", "G5", "OptiFine_1.12.2_HD_U_G5.jar", null, URL);
            InstallRequest request = new InstallRequest(
                    "1.12.2", InstanceId.of("optifine"), root.resolve("game"),
                    new LoaderSpec.OptiFine(optiFine));
            List<JavaCompatibilityCheck> warnings = new ArrayList<>();

            env.viewModel.startVersionInstall(request, task -> {
            }, warnings::add, message -> {
            });

            assertEquals(1, env.services.checks.size());
            assertEquals(0, env.services.downloads);
            JavaCompatibilityCheck check = env.services.checks.get(0).completeFromSupplier();
            assertTrue(check.advice().stream().noneMatch(advice ->
                    "launch.javaAdvice.modded".equals(advice.code())));
            assertEquals(List.of(check), warnings);
            assertEquals(0, env.services.downloads);

            env.viewModel.startVersionInstallNow(request, task -> {
            });
            assertEquals(1, env.services.downloads);
        }
    }

    @Test
    void forgeAdviceUsesForgeJavaFlag(@TempDir Path root) throws Exception {
        try (TestEnvironment env = new TestEnvironment(root)) {
            ForgeVersion forge = new ForgeVersion("1.12.2", "14.23.5.2860", URL);
            InstallRequest request = new InstallRequest(
                    "1.12.2", InstanceId.of("forge"), root.resolve("game"),
                    new LoaderSpec.Forge(forge, Optional.empty()));
            List<JavaCompatibilityCheck> warnings = new ArrayList<>();

            env.viewModel.startVersionInstall(request, task -> {
            }, warnings::add, message -> {
            });

            JavaCompatibilityCheck check = env.services.checks.get(0).completeFromSupplier();
            assertTrue(check.advice().stream().anyMatch(advice ->
                    "launch.javaAdvice.modded".equals(advice.code())));
            assertEquals(List.of(check), warnings);
            assertEquals(0, env.services.downloads);

            env.viewModel.startVersionInstallNow(request, task -> {
            });
            assertEquals(1, env.services.downloads);
        }
    }

    @Test
    void cancellationPreventsLateCallbackFromStartingDownload(@TempDir Path root)
            throws Exception {
        try (TestEnvironment env = new TestEnvironment(root)) {
            InstallRequest request = optiFineRequest(root);
            List<JavaCompatibilityCheck> warnings = new ArrayList<>();

            env.viewModel.startVersionInstall(request, task -> {
            }, warnings::add, message -> {
            });
            CheckCall first = env.services.checks.get(0);
            env.viewModel.cancelJavaCompatibilityCheck();
            first.completeFromSupplier();

            assertEquals(0, env.services.downloads);
            assertTrue(warnings.isEmpty());
        }
    }

    @Test
    void sourceChangeDuringJavaCheckRequiresReselection(@TempDir Path root) throws Exception {
        try (TestEnvironment env = new TestEnvironment(root)) {
            InstallRequest request = optiFineRequest(root);
            List<JavaCompatibilityCheck> warnings = new ArrayList<>();
            List<String> errors = new ArrayList<>();

            env.viewModel.startVersionInstall(request, task -> {
            }, warnings::add, errors::add);
            env.backend.downloads().setDownloadSource(
                    DownloadSourceMode.CUSTOM, "http://127.0.0.1:9/changed");
            env.services.checks.get(0).completeFromSupplier();

            assertTrue(warnings.isEmpty());
            assertEquals(List.of(UiText.tr("download.setup.selectionExpired")), errors);
            assertEquals(0, env.services.downloads);
        }
    }

    @Test
    void checkInstallJavaSkipsAdviceWithoutSubmitting(@TempDir Path root) throws Exception {
        try (TestEnvironment env = new TestEnvironment(root)) {
            InstallRequest request = new InstallRequest(
                    "1.12.2", InstanceId.of("vanilla"), root.resolve("game"),
                    new LoaderSpec.Vanilla());
            List<String> errors = new ArrayList<>();
            boolean[] compatible = {false};

            env.viewModel.checkInstallJava(request, () -> compatible[0] = true,
                    check -> {
                    }, errors::add);

            assertTrue(compatible[0]);
            assertTrue(errors.isEmpty());
            assertEquals(0, env.services.checks.size());
            assertEquals(0, env.services.downloads);
        }
    }

    @Test
    void checkInstallJavaReportsWarningWithoutSubmitting(@TempDir Path root) throws Exception {
        try (TestEnvironment env = new TestEnvironment(root)) {
            List<JavaCompatibilityCheck> warnings = new ArrayList<>();
            boolean[] compatible = {false};

            env.viewModel.checkInstallJava(optiFineRequest(root), () -> compatible[0] = true,
                    warnings::add, message -> {
                    });

            assertEquals(1, env.services.checks.size());
            assertFalse(compatible[0]);
            assertTrue(warnings.isEmpty());
            env.services.checks.get(0).completeFromSupplier();
            assertEquals(1, warnings.size());
            assertFalse(compatible[0]);
            assertEquals(0, env.services.downloads);
        }
    }

    @Test
    void checkInstallJavaForwardsCheckFailure(@TempDir Path root) throws Exception {
        try (TestEnvironment env = new TestEnvironment(root)) {
            List<String> errors = new ArrayList<>();

            env.viewModel.checkInstallJava(optiFineRequest(root), () -> {
            }, check -> {
            }, errors::add);

            env.services.checks.get(0).fail("java check failed");
            assertEquals(List.of("java check failed"), errors);
            assertEquals(0, env.services.downloads);
        }
    }

    @Test
    void checkInstallJavaInvalidatesPreviousCheckBeforeNoAdvice(@TempDir Path root)
            throws Exception {
        try (TestEnvironment env = new TestEnvironment(root)) {
            List<JavaCompatibilityCheck> oldWarnings = new ArrayList<>();
            boolean[] newCompatible = {false};

            env.viewModel.checkInstallJava(optiFineRequest(root), () -> {
            }, oldWarnings::add, message -> {
            });
            InstallRequest vanilla = new InstallRequest(
                    "1.12.2", InstanceId.of("vanilla"), root.resolve("game"),
                    new LoaderSpec.Vanilla());
            env.viewModel.checkInstallJava(vanilla, () -> newCompatible[0] = true,
                    check -> {
                    }, message -> {
                    });

            assertTrue(newCompatible[0]);
            assertEquals(1, env.services.checks.size());
            env.services.checks.get(0).completeFromSupplier();
            assertTrue(oldWarnings.isEmpty());
            assertEquals(0, env.services.downloads);
        }
    }

    @Test
    void checkInstallJavaReportsNotSubmittedWhenHandleCancelled(@TempDir Path root)
            throws Exception {
        try (TestEnvironment env = new TestEnvironment(root)) {
            env.services.rejectNextCheck = true;
            boolean[] notSubmitted = {false};

            env.viewModel.checkInstallJava(optiFineRequest(root), () -> {
            }, check -> {
            }, message -> {
            }, () -> notSubmitted[0] = true);

            assertTrue(notSubmitted[0]);
            assertEquals(0, env.services.checks.size());
            assertEquals(0, env.services.downloads);
        }
    }

    @Test
    void staleCallbackDoesNotStartDownload(@TempDir Path root) throws Exception {
        try (TestEnvironment env = new TestEnvironment(root)) {
            InstallRequest request = optiFineRequest(root);
            List<JavaCompatibilityCheck> warnings = new ArrayList<>();

            env.viewModel.startVersionInstall(request, task -> {
            }, warnings::add, message -> {
            });
            CheckCall stale = env.services.checks.get(0);
            env.viewModel.cancelJavaCompatibilityCheck();
            env.viewModel.startVersionInstall(request, task -> {
            }, warnings::add, message -> {
            });
            CheckCall current = env.services.checks.get(1);

            stale.completeFromSupplier();
            assertEquals(0, env.services.downloads);
            assertTrue(warnings.isEmpty());

            current.completeFromSupplier();
            assertEquals(1, warnings.size());
            assertEquals(0, env.services.downloads);
        }
    }

    private static InstallRequest optiFineRequest(Path root) {
        OptiFineVersion optiFine = new OptiFineVersion(
                "1.12.2", "HD_U", "G5", "OptiFine_1.12.2_HD_U_G5.jar", null, URL);
        return new InstallRequest(
                "1.12.2", InstanceId.of("optifine"), root.resolve("game"),
                new LoaderSpec.OptiFine(optiFine));
    }

    private static Path currentJavaExecutable() {
        String executable = System.getProperty("os.name", "").toLowerCase(Locale.ROOT)
                .contains("win") ? "java.exe" : "java";
        return Path.of(System.getProperty("java.home"), "bin", executable);
    }

    private static final class TestEnvironment implements AutoCloseable {
        private final UiTextTestScope uiText;
        private final CAMLBackend backend;
        private final ControlledFrontendServices services;
        private final VersionInstallViewModel viewModel;

        private TestEnvironment(Path root) throws Exception {
            Path data = root.resolve("data");
            Path game = root.resolve("game");
            uiText = UiTextTestScope.initialize(data);
            backend = new CAMLBackend(new BackendConfig(data, game));
            backend.start();
            backend.java().setJavaSelection(
                    JavaSelectionMode.MANUAL, currentJavaExecutable());
            services = new ControlledFrontendServices(backend);
            LaunchSettings settings = new LaunchSettings(
                    2048, game, true, "selected", JavaSelectionMode.AUTO,
                    null, false, "");
            viewModel = new VersionInstallViewModel(
                    services, new DownloadTaskList(), () -> settings);
        }

        @Override
        public void close() {
            services.shutdown();
            backend.close();
            uiText.close();
        }
    }

    private static final class ControlledFrontendServices extends FrontendServices {
        private final List<CheckCall> checks = new ArrayList<>();
        private int downloads;
        private boolean rejectNextCheck;

        private ControlledFrontendServices(CAMLBackend backend) {
            super(backend);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> AsyncTaskHandle<T> runCheck(String operation, IoSupplier<T> supplier,
                Consumer<T> onSuccess, Consumer<String> onError) {
            if (rejectNextCheck) {
                rejectNextCheck = false;
                return AsyncTaskHandle.cancelled();
            }
            CompletableFuture<T> completion = new CompletableFuture<>();
            AsyncTaskHandle<T> handle = new AsyncTaskHandle<>(completion, completion);
            checks.add(new CheckCall(
                    supplier,
                    value -> onSuccess.accept((T) value),
                    onError,
                    () -> completion.complete(null)
            ));
            return handle;
        }

        @Override
        public <T> DownloadTask startManagedDownload(
                DownloadTask.Managed managed, String operation, IoSupplier<T> supplier,
                Consumer<T> onSuccess, Consumer<String> onError,
                Consumer<DownloadTask> onStarted, Consumer<DownloadTask> register) {
            downloads++;
            DownloadTask task = managed.task();
            register.accept(task);
            if (onStarted != null) {
                onStarted.accept(task);
            }
            return task;
        }
    }

    private static final class CheckCall {
        private final FrontendServices.IoSupplier<?> supplier;
        private final Consumer<Object> onSuccess;
        private final Consumer<String> onError;
        private final Runnable markDone;

        private CheckCall(FrontendServices.IoSupplier<?> supplier,
                Consumer<Object> onSuccess, Consumer<String> onError, Runnable markDone) {
            this.supplier = supplier;
            this.onSuccess = onSuccess;
            this.onError = onError;
            this.markDone = markDone;
        }

        private JavaCompatibilityCheck completeFromSupplier() {
            try {
                JavaCompatibilityCheck check = (JavaCompatibilityCheck) supplier.get();
                markDone.run();
                onSuccess.accept(check);
                return check;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        private void fail(String message) {
            onError.accept(message);
        }
    }
}
