package org.chs.camlauncher.front.viewmodel.home;

import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.text.AccountChoice;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HomeViewModelTest {
    @TempDir
    Path tempDirectory;

    private UiTextTestScope uiText;

    @AfterEach
    void restoreUiText() {
        if (uiText != null) {
            uiText.close();
        }
    }

    @Test
    void reportsMissingGameDirectoryBeforeStartingSession() throws Exception {
        try (CAMLBackend backend = backend()) {
            FrontendServices services = services(backend);
            try {
                HomeViewModel viewModel = new HomeViewModel(services);
                viewModel.attachLaunchSettings(settings(null, "1.21.4",
                        AccountChoice.DEFAULT));

                viewModel.launchGame("player");

                assertEquals(UiText.tr("home.error.noGameDirectory"),
                        viewModel.currentStatusProperty().get().message());
            } finally {
                services.shutdown();
            }
        }
    }

    @Test
    void reportsMissingInstanceBeforeStartingSession() throws Exception {
        try (CAMLBackend backend = backend()) {
            FrontendServices services = services(backend);
            try {
                Path game = Files.createDirectories(tempDirectory.resolve("game"));
                HomeViewModel viewModel = new HomeViewModel(services);
                LaunchSettings settings = settings(game, "1.21.4",
                        AccountChoice.DEFAULT);
                settings.setSelectedInstanceId("");
                viewModel.attachLaunchSettings(settings);

                viewModel.launchGame("player");

                assertEquals(UiText.tr("home.error.noInstance"),
                        viewModel.currentStatusProperty().get().message());
            } finally {
                services.shutdown();
            }
        }
    }

    @Test
    void reportsBlankOfflineUsernameBeforeStartingSession() throws Exception {
        try (CAMLBackend backend = backend()) {
            FrontendServices services = services(backend);
            try {
                Path game = Files.createDirectories(tempDirectory.resolve("game"));
                HomeViewModel viewModel = new HomeViewModel(services);
                viewModel.attachLaunchSettings(settings(game, "1.21.4",
                        AccountChoice.OFFLINE));

                viewModel.launchGame("   ");

                assertEquals(UiText.tr("home.error.noUsername"),
                        viewModel.currentStatusProperty().get().message());
            } finally {
                services.shutdown();
            }
        }
    }

    private CAMLBackend backend() {
        return new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data"), tempDirectory.resolve("game")));
    }

    private FrontendServices services(CAMLBackend backend) {
        backend.start();
        uiText = UiTextTestScope.adopt(backend.settings().languageService());
        return new FrontendServices(backend);
    }

    private static LaunchSettings settings(Path gameDirectory, String version,
                                           String accountChoice) {
        LaunchSettings settings = new LaunchSettings(
                1024, gameDirectory, false, version,
                JavaSelectionMode.AUTO, null, false, "");
        settings.setSelectedAccountChoice(accountChoice);
        return settings;
    }
}
