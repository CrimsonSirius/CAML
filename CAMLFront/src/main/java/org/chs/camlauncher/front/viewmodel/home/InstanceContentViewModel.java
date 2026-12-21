package org.chs.camlauncher.front.viewmodel.home;

import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.instance.content.InstanceDetails;
import org.chs.camlauncher.backend.instance.content.InstanceModUpdate;
import org.chs.camlauncher.backend.mod.model.ModDownloadResult;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.front.model.FrontendServices;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.viewmodel.download.ContentInstallTarget;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 实例内容操作：检查、打开目录、Mod/资源包启停和更新。
 */
final class InstanceContentViewModel {
    private final FrontendServices context;

    InstanceContentViewModel(FrontendServices context) {
        this.context = Objects.requireNonNull(context, "context");
    }

    AsyncTaskHandle<InstanceDetails> inspectInstance(
            Path gameDirectory, String instanceId,
            Consumer<InstanceDetails> callback, Consumer<String> onError) {
        if (gameDirectory == null) {
            return null;
        }
        return context.runCheck(UiText.tr("operation.inspectInstance"),
                () -> context.instances().inspectInstance(gameDirectory, instanceId),
                callback, onError);
    }

    AsyncTaskHandle<Void> openInstanceFolder(
            Path gameDirectory, String instanceId,
            Runnable onOpened, Consumer<String> onError) {
        if (gameDirectory == null) {
            return null;
        }
        return context.runJava(UiText.tr("operation.openInstanceFolder"), () -> {
            context.instances().openInstanceFolder(gameDirectory, instanceId);
            return null;
        }, ignored -> {
            if (onOpened != null) {
                onOpened.run();
            }
        }, onError);
    }

    AsyncTaskHandle<Void> openInstanceContentFolder(
            Path gameDirectory, String instanceId, String directoryName,
            Runnable onOpened, Consumer<String> onError) {
        if (gameDirectory == null) {
            return null;
        }
        return context.runJava(UiText.tr("operation.openInstanceContentFolder"), () -> {
            context.instances().openInstanceContentFolder(
                    gameDirectory, instanceId, directoryName);
            return null;
        }, ignored -> {
            if (onOpened != null) {
                onOpened.run();
            }
        }, onError);
    }

    AsyncTaskHandle<Void> openInstanceContentFolder(
            ContentInstallTarget target, String directoryName,
            Runnable onOpened, Consumer<String> onError) {
        Objects.requireNonNull(target, "target");
        return context.runJava(UiText.tr("operation.openInstanceContentFolder"), () -> {
            context.instances().openInstanceContentFolder(
                    target.gameDirectory(), target.instanceId(), directoryName,
                    target.isolationMode());
            return null;
        }, ignored -> {
            if (onOpened != null) {
                onOpened.run();
            }
        }, onError);
    }

    AsyncTaskHandle<Void> openGameDataLogsFolder(
            Path gameDataDirectory,
            Runnable onOpened, Consumer<String> onError) {
        if (gameDataDirectory == null) {
            return null;
        }
        return context.runJava(UiText.tr("operation.openInstanceLogsFolder"), () -> {
            context.instances().openGameDataLogsFolder(gameDataDirectory);
            return null;
        }, ignored -> {
            if (onOpened != null) {
                onOpened.run();
            }
        }, onError);
    }

    AsyncTaskHandle<Void> openGameDataCrashReportsFolder(
            Path gameDataDirectory,
            Runnable onOpened, Consumer<String> onError) {
        if (gameDataDirectory == null) {
            return null;
        }
        return context.runJava(UiText.tr("operation.openInstanceCrashReportsFolder"), () -> {
            context.instances().openGameDataCrashReportsFolder(gameDataDirectory);
            return null;
        }, ignored -> {
            if (onOpened != null) {
                onOpened.run();
            }
        }, onError);
    }

    AsyncTaskHandle<Void> openLauncherLog(
            Runnable onOpened, Consumer<String> onError) {
        return context.runJava(UiText.tr("operation.openLauncherLog"), () -> {
            context.launch().openLauncherLog();
            return null;
        }, ignored -> {
            if (onOpened != null) {
                onOpened.run();
            }
        }, onError);
    }

    AsyncTaskHandle<byte[]> loadInstanceModIcon(
            Path gameDirectory, String instanceId, String fileName,
            Consumer<byte[]> onLoaded, Consumer<String> onError) {
        if (gameDirectory == null) {
            return null;
        }
        return context.runIcon(UiText.tr("operation.loadInstanceModIcon"),
                () -> context.instances().loadInstanceModIcon(gameDirectory, instanceId, fileName),
                onLoaded, onError);
    }

    AsyncTaskHandle<byte[]> loadInstanceModIcon(
            ContentInstallTarget target, String fileName,
            Consumer<byte[]> onLoaded, Consumer<String> onError) {
        Objects.requireNonNull(target, "target");
        return context.runIcon(UiText.tr("operation.loadInstanceModIcon"),
                () -> context.instances().loadInstanceModIcon(
                        target.gameDirectory(), target.instanceId(), fileName,
                        target.isolationMode()),
                onLoaded, onError);
    }

    AsyncTaskHandle<Void> setModDisabled(
            Path gameDirectory, String instanceId, String fileName, boolean disabled,
            Runnable onSuccess, Consumer<String> onError) {
        if (gameDirectory == null) {
            return null;
        }
        return context.runSettings(UiText.tr("operation.setModDisabled"), () -> {
            context.instances().setModDisabled(gameDirectory, instanceId, fileName, disabled);
            return null;
        }, ignored -> {
            if (onSuccess != null) {
                onSuccess.run();
            }
        }, onError);
    }

    AsyncTaskHandle<Void> setModDisabled(
            ContentInstallTarget target, String fileName, boolean disabled,
            Runnable onSuccess, Consumer<String> onError) {
        Objects.requireNonNull(target, "target");
        return context.runSettings(UiText.tr("operation.setModDisabled"), () -> {
            context.instances().setModDisabled(
                    target.gameDirectory(), target.instanceId(), fileName, disabled,
                    target.isolationMode());
            return null;
        }, ignored -> {
            if (onSuccess != null) {
                onSuccess.run();
            }
        }, onError);
    }

    AsyncTaskHandle<Void> setResourcePackDisabled(
            Path gameDirectory, String instanceId, String fileName, boolean disabled,
            Runnable onSuccess, Consumer<String> onError) {
        if (gameDirectory == null) {
            return null;
        }
        return context.runSettings(UiText.tr("operation.setResourcePackDisabled"), () -> {
            context.instances().setResourcePackDisabled(
                    gameDirectory, instanceId, fileName, disabled);
            return null;
        }, ignored -> {
            if (onSuccess != null) {
                onSuccess.run();
            }
        }, onError);
    }

    AsyncTaskHandle<List<InstanceModUpdate>> checkInstanceModUpdates(
            Path gameDirectory, String instanceId,
            Consumer<List<InstanceModUpdate>> onLoaded, Consumer<String> onError) {
        if (gameDirectory == null) {
            return null;
        }
        return context.runMetadata(UiText.tr("operation.checkModUpdates"),
                () -> context.instances().checkInstanceModUpdates(gameDirectory, instanceId),
                onLoaded, onError);
    }

    AsyncTaskHandle<List<InstanceModUpdate>> checkInstanceModUpdates(
            ContentInstallTarget target,
            Consumer<List<InstanceModUpdate>> onLoaded, Consumer<String> onError) {
        Objects.requireNonNull(target, "target");
        return context.runMetadata(UiText.tr("operation.checkModUpdates"),
                () -> context.instances().checkInstanceModUpdates(
                        target.gameDirectory(), target.instanceId(), target.isolationMode()),
                onLoaded, onError);
    }

    AsyncTaskHandle<ModDownloadResult> updateInstanceMod(
            Path gameDirectory, String instanceId, String currentFileName, ModFile latestFile,
            DownloadListener listener,
            Consumer<ModDownloadResult> onSuccess, Consumer<String> onError) {
        return context.runDownload(UiText.tr("operation.updateMod", currentFileName),
                () -> context.instances().updateInstanceMod(
                        gameDirectory, instanceId, currentFileName, latestFile, listener),
                onSuccess, onError);
    }
}
