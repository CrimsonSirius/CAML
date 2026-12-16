package org.chs.camlauncher.front.viewmodel.download;

import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.loader.install.LoaderSpec;
import org.chs.camlauncher.front.text.UiText;

/** 只映射显示文本，不选择安装器。 */
public final class InstallPresentation {
    private InstallPresentation() {}

    public static String description(InstallRequest request) {
        return switch (request.loader()) {
            case LoaderSpec.Vanilla v -> UiText.tr("download.description.vanilla", request.gameVersion());
            case LoaderSpec.Fabric f -> f.api().isEmpty()
                    ? UiText.tr("download.description.fabric", f.loaderVersion())
                    : UiText.tr("download.description.fabricWithApi", f.loaderVersion(),
                            f.api().orElseThrow().versionNumber());
            case LoaderSpec.Quilt q -> q.api().isEmpty()
                    ? UiText.tr("download.description.quilt", q.loaderVersion())
                    : UiText.tr("download.description.quiltWithApi", q.loaderVersion(),
                            q.api().orElseThrow().versionNumber());
            case LoaderSpec.Forge f -> f.optiFine().isEmpty()
                    ? UiText.tr("download.description.forge", f.version().version())
                    : UiText.tr("download.description.optifine", f.version().version(),
                            f.optiFine().orElseThrow().version());
            case LoaderSpec.OptiFine o -> UiText.tr(
                    "download.description.optifineStandalone", o.version().version());
            case LoaderSpec.NeoForge n -> UiText.tr("download.description.neoforge", n.version().version());
        };
    }

    static String operation(InstallRequest request) {
        String id = request.instanceId().value();
        return switch (request.loader()) {
            case LoaderSpec.Vanilla v -> UiText.tr("operation.installVanilla", id);
            case LoaderSpec.Fabric f -> UiText.tr("operation.installFabric", id);
            case LoaderSpec.Quilt q -> UiText.tr("operation.installQuilt", id);
            case LoaderSpec.Forge f -> UiText.tr("operation.installLoader", forgeLabel(f), id);
            case LoaderSpec.OptiFine o -> UiText.tr("operation.installLoader", "OptiFine", id);
            case LoaderSpec.NeoForge n -> UiText.tr("operation.installLoader", "NeoForge", id);
        };
    }

    static String success(InstallRequest request) {
        String id = request.instanceId().value();
        return switch (request.loader()) {
            case LoaderSpec.Vanilla v -> UiText.tr("log.download.installed.vanilla", id, request.gameVersion());
            case LoaderSpec.Fabric f -> UiText.tr("log.download.installed.fabric", id, f.loaderVersion());
            case LoaderSpec.Quilt q -> UiText.tr("log.download.installed.quilt", id, q.loaderVersion());
            case LoaderSpec.Forge f -> UiText.tr("log.download.installed.loader", forgeLabel(f), id);
            case LoaderSpec.OptiFine o -> UiText.tr("log.download.installed.loader", "OptiFine", id);
            case LoaderSpec.NeoForge n -> UiText.tr("log.download.installed.loader", "NeoForge", id);
        };
    }

    private static String forgeLabel(LoaderSpec.Forge forge) {
        return forge.optiFine().isPresent() ? "Forge + OptiFine" : "Forge";
    }
}
