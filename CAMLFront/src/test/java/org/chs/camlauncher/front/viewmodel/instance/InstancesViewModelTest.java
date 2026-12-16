package org.chs.camlauncher.front.viewmodel.instance;

import org.chs.camlauncher.backend.api.CAMLBackend;
import org.chs.camlauncher.backend.config.BackendConfig;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.backend.settings.GameLocation;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.account.AccountViewModel;
import org.chs.camlauncher.front.viewmodel.home.HomeViewModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstancesViewModelTest {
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
    void navigatesBetweenListDetailAndContentPages() throws Exception {
        Path game = Files.createDirectories(tempDirectory.resolve("game"));
        try (CAMLBackend backend = new CAMLBackend(new BackendConfig(
                tempDirectory.resolve("data"), game))) {
            backend.start();
            uiText = UiTextTestScope.adopt(backend.settings().languageService());
            FrontendServices services = new FrontendServices(backend);
            try {
                HomeViewModel home = new HomeViewModel(services);
                AccountViewModel accounts = new AccountViewModel(services);
                LaunchSettings settings = new LaunchSettings(
                        1024, game, false, "1.21.4",
                        JavaSelectionMode.AUTO, null, false, "");
                InstancesViewModel viewModel = new InstancesViewModel(
                        home, accounts, settings,
                        List.of(new GameLocation("测试实例", game)));

                assertEquals(InstancesViewModel.Section.LIST,
                        viewModel.route().section());
                assertFalse(viewModel.canGoBack());

                viewModel.openDetail("1.21.4");
                assertEquals(InstancesViewModel.Section.DETAIL,
                        viewModel.route().section());
                assertTrue(viewModel.canGoBack());

                viewModel.openMods();
                assertEquals(InstancesViewModel.Section.MODS,
                        viewModel.route().section());

                viewModel.back();
                assertEquals(InstancesViewModel.Section.DETAIL,
                        viewModel.route().section());

                viewModel.back();
                assertEquals(InstancesViewModel.Section.LIST,
                        viewModel.route().section());
                assertFalse(viewModel.canGoBack());
            } finally {
                services.shutdown();
            }
        }
    }
}
