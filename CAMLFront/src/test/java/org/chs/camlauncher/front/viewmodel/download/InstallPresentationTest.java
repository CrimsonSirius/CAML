package org.chs.camlauncher.front.viewmodel.download;

import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.loader.forge.ForgeVersion;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.backend.loader.optifine.OptiFineVersion;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.text.UiTextTestScope;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class InstallPresentationTest {
    @Test
    void keepsDescriptionAndLogArguments(@TempDir Path root) throws Exception {
        try (UiTextTestScope ignored = UiTextTestScope.initialize(root)) {
            URI uri = URI.create("https://example.invalid/test.jar");
            var forge = new ForgeVersion("1.20.1", "47.2.0", uri);
            var opti = new OptiFineVersion("1.20.1", "HD_U", "I6", "a", null, uri);
            var request = new InstallRequest("1.20.1", InstanceId.of("test"), root,
                    new LoaderSpec.Forge(forge, Optional.of(opti)));
            assertEquals("Forge 47.2.0 + OptiFine HD_U_I6", InstallPresentation.description(request));
            assertEquals(UiText.tr("operation.installLoader", "Forge + OptiFine", "test"),
                    InstallPresentation.operation(request));
            assertEquals(UiText.tr("log.download.installed.loader", "Forge + OptiFine", "test"),
                    InstallPresentation.success(request));
        }
    }

    @Test
    void doesNotSwitchAnUnrelatedDirectory(@TempDir Path root) {
        var settings = new LaunchSettings(2048, root.resolve("B"), false, "keep", null, null, false, "");
        var installed = new InstalledVersion("new-id", null, root.resolve("A"), null,
                null, null, null, null, null);
        VersionInstallViewModel.applySelectedVersion(settings, installed);
        assertEquals("keep", settings.selectedInstanceId());
        settings.setGameDirectory(root.resolve("A/."));
        VersionInstallViewModel.applySelectedVersion(settings, installed);
        assertEquals("new-id", settings.selectedInstanceId());
    }

    @Test
    void presentsStandaloneOptiFine(@TempDir Path root) throws Exception {
        try (UiTextTestScope ignored = UiTextTestScope.initialize(root)) {
            URI uri = URI.create("https://example.invalid/test.jar");
            var opti = new OptiFineVersion("1.20.1", "HD_U", "I6", "a.jar", null, uri);
            var request = new InstallRequest("1.20.1", InstanceId.of("my-optifine"), root,
                    new LoaderSpec.OptiFine(opti));
            assertEquals("OptiFine HD_U_I6", InstallPresentation.description(request));
            assertEquals(UiText.tr("operation.installLoader", "OptiFine", "my-optifine"),
                    InstallPresentation.operation(request));
            assertEquals(UiText.tr("log.download.installed.loader", "OptiFine", "my-optifine"),
                    InstallPresentation.success(request));
        }
    }
}
