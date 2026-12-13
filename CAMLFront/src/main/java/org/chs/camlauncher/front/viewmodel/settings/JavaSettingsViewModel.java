package org.chs.camlauncher.front.viewmodel.settings;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.runtime.model.JavaCandidate;
import org.chs.camlauncher.backend.runtime.model.JavaDistributionOption;
import org.chs.camlauncher.backend.runtime.model.JavaDownloadOption;
import org.chs.camlauncher.backend.runtime.model.JavaPackageType;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 设置页的 Java 扫描、安装、选择与目录操作。
 */
final class JavaSettingsViewModel {
    private final FrontendServices services;
    private final Supplier<LaunchSettings> launchSettings;
    private final SettingsSaveSupport saves;

    JavaSettingsViewModel(FrontendServices services, Supplier<LaunchSettings> launchSettings,
                          SettingsSaveSupport saves) {
        this.services = services;
        this.launchSettings = launchSettings;
        this.saves = saves;
    }

    AsyncTaskHandle<List<JavaCandidate>> scanJavaCandidates(
            Consumer<List<JavaCandidate>> onLoaded, Consumer<String> onError) {
        return services.runJava(UiText.tr("operation.scanJava"),
                () -> services.java().listJavaCandidates(), onLoaded, onError);
    }

    AsyncTaskHandle<JavaCandidate> addManualJava(
            Path executable, Consumer<JavaCandidate> onAdded, Consumer<String> onError) {
        return services.runJava(UiText.tr("operation.addManualJava"),
                () -> services.java().addManualJavaPath(executable), onAdded, onError);
    }

    AsyncTaskHandle<Void> setJavaDisabled(
            Path executable, boolean disabled, Runnable onDone, Consumer<String> onError) {
        return services.runJava(UiText.tr("operation.setJavaDisabled"),
                () -> {
                    services.java().setJavaDisabled(executable, disabled);
                    return null;
                },
                result -> onDone.run(), onError);
    }

    List<JavaDistributionOption> javaDownloadDistributions() {
        return services.java().javaDownloadDistributions();
    }

    AsyncTaskHandle<List<JavaDownloadOption>> listJavaDownloadOptions(
            String distributionId, JavaPackageType packageType,
            Consumer<List<JavaDownloadOption>> onLoaded, Consumer<String> onError) {
        return services.runMetadata(
                UiText.tr("operation.fetchJavaDownloadList", distributionId),
                () -> services.java().listJavaDownloadOptions(distributionId, packageType),
                onLoaded, onError);
    }

    AsyncTaskHandle<JavaCandidate> downloadJava(
            JavaDownloadOption option, String name, DownloadListener listener,
            Consumer<JavaCandidate> onInstalled, Consumer<String> onError) {
        return services.runJava(UiText.tr("operation.downloadJava", option.javaVersion()),
                () -> services.java().downloadAndInstallJava(
                        option, name, listener,
                        new DownloadCancellationToken()),
                onInstalled, onError);
    }

    AsyncTaskHandle<Void> openJavaFolder(
            Path executable, Runnable onOpened, Consumer<String> onError) {
        return services.runJava(UiText.tr("operation.openJavaFolder"), () -> {
            services.java().openJavaFolder(executable);
            return null;
        }, ignored -> {
            if (onOpened != null) {
                onOpened.run();
            }
        }, onError);
    }

    void saveJavaSelectionAsync(JavaSelectionMode mode, Path selectedJavaPath) {
        LaunchSettings settings = launchSettings.get();
        if (settings == null) {
            return;
        }
        JavaSelectionMode previousMode = settings.javaSelectionMode();
        Path previousPath = settings.selectedJavaPath();
        settings.setJavaSelectionMode(mode);
        settings.setSelectedJavaPath(selectedJavaPath);
        saves.saveWithRollback(UiText.tr("operation.saveJavaSelection"),
                () -> services.java().setJavaSelection(mode, selectedJavaPath),
                () -> {
                    if (settings.javaSelectionMode() == mode
                            && Objects.equals(settings.selectedJavaPath(), selectedJavaPath)) {
                        settings.setJavaSelectionMode(previousMode);
                        settings.setSelectedJavaPath(previousPath);
                    }
                });
    }

    void clearJavaSelectionIfDisabled(Path executable, boolean disabled) {
        LaunchSettings settings = launchSettings.get();
        if (settings != null && disabled
                && SettingsViewModel.samePath(settings.selectedJavaPath(), executable)) {
            saveJavaSelectionAsync(JavaSelectionMode.AUTO, null);
        }
    }
}
