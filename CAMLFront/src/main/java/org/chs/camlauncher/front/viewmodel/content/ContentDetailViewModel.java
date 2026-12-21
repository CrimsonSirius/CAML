package org.chs.camlauncher.front.viewmodel.content;

import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.beans.value.ObservableValue;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.mod.model.ModContentType;
import org.chs.camlauncher.backend.mod.model.ModDownloadResult;
import org.chs.camlauncher.backend.mod.model.ModFile;
import org.chs.camlauncher.backend.mod.model.ModProjectDetail;
import org.chs.camlauncher.backend.mod.model.ModProjectSummary;
import org.chs.camlauncher.front.task.AsyncTaskHandle;
import org.chs.camlauncher.front.task.GenerationGuard;
import org.chs.camlauncher.front.task.DownloadTask;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.download.DownloadsViewModel;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * 内容详情页的项目加载与安装入口。
 */
public final class ContentDetailViewModel {
    private final DownloadsViewModel downloads;
    private final ModContentType type;
    private final ModProjectSummary summary;
    private final ObjectProperty<ModProjectDetail> project = new SimpleObjectProperty<>();
    private final StringProperty error = new SimpleStringProperty("");
    private final ObservableValue<Path> noGameDirectory = new ReadOnlyObjectWrapper<>();
    private final ObservableValue<String> noSelectedInstance = new ReadOnlyStringWrapper("");
    private final ObservableValue<Boolean> noFullVersionIsolation =
            new ReadOnlyBooleanWrapper(false);
    private final GenerationGuard loadGuard = new GenerationGuard();
    private AsyncTaskHandle<ModProjectDetail> loadTask;
    private boolean disposed;

    public ContentDetailViewModel(DownloadsViewModel downloads, ModContentType type,
                                  ModProjectSummary summary) {
        this.downloads = Objects.requireNonNull(downloads, "downloads");
        this.type = Objects.requireNonNull(type, "type");
        this.summary = Objects.requireNonNull(summary, "summary");
    }

    public ModContentType type() {
        return type;
    }

    public ModProjectSummary summary() {
        return summary;
    }

    public ObjectProperty<ModProjectDetail> projectProperty() {
        return project;
    }

    public StringProperty errorProperty() {
        return error;
    }

    public ObservableValue<Path> gameDirectoryProperty() {
        LaunchSettings settings = downloads.boundLaunchSettings();
        return settings == null ? noGameDirectory : settings.gameDirectoryProperty();
    }

    public ObservableValue<String> selectedInstanceIdProperty() {
        LaunchSettings settings = downloads.boundLaunchSettings();
        return settings == null ? noSelectedInstance : settings.selectedInstanceIdProperty();
    }

    public ObservableValue<Boolean> fullVersionIsolationProperty() {
        LaunchSettings settings = downloads.boundLaunchSettings();
        return settings == null
                ? noFullVersionIsolation
                : settings.fullVersionIsolationProperty();
    }

    public List<ModFile> files() {
        ModProjectDetail current = project.get();
        return current == null ? List.of() : current.files();
    }

    public boolean hasGameDirectory() {
        LaunchSettings settings = downloads.boundLaunchSettings();
        return settings != null && settings.gameDirectory() != null;
    }

    public String selectedInstance() {
        LaunchSettings settings = downloads.boundLaunchSettings();
        return settings == null ? "" : settings.selectedInstanceId();
    }

    public Optional<InstallTarget> currentInstallTarget(String modpackInstanceName) {
        LaunchSettings settings = downloads.boundLaunchSettings();
        if (settings == null || settings.gameDirectory() == null) {
            return Optional.empty();
        }
        if (type == ModContentType.MODPACK) {
            String instance = modpackInstanceName == null ? "" : modpackInstanceName.trim();
            if (instance.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new InstallTarget(
                    settings.gameDirectory(), instance, VersionIsolationMode.FULL));
        }
        String instance = settings.selectedInstanceId();
        if (instance == null || instance.isBlank()) {
            return Optional.empty();
        }
        VersionIsolationMode isolation = settings.fullVersionIsolation()
                ? VersionIsolationMode.FULL
                : VersionIsolationMode.NONE;
        return Optional.of(new InstallTarget(
                settings.gameDirectory(), instance.trim(), isolation));
    }

    public void load() {
        if (disposed) {
            return;
        }
        if (loadTask != null) {
            loadTask.cancel();
        }
        long generation = loadGuard.next();
        error.set("");
        loadTask = downloads.fetchContentProject(type, summary.source(), summary.projectId(),
                loaded -> {
                    if (!disposed && loadGuard.isCurrent(generation)) {
                        project.set(loaded);
                    }
                },
                message -> {
                    if (!disposed && loadGuard.isCurrent(generation)) {
                        error.set(message);
                    }
                });
    }

    public DownloadTask install(ModFile file, String instanceId,
                                Consumer<ModDownloadResult> onSuccess,
                                Consumer<String> onError) {
        if (disposed) {
            return null;
        }
        return downloads.startContentInstall(type, file, instanceId, onSuccess, onError);
    }

    public static String defaultInstanceName(ModProjectSummary summary) {
        String name = summary.name() == null ? "modpack" : summary.name();
        String cleaned = name
                .replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_")
                .trim()
                .replaceAll("[. ]+$", "");
        return cleaned.isBlank() ? "modpack" : cleaned;
    }

    public record InstallTarget(Path gameDirectory, String instanceId,
                                VersionIsolationMode isolationMode) {
        public InstallTarget {
            gameDirectory = Objects.requireNonNull(gameDirectory, "gameDirectory")
                    .toAbsolutePath()
                    .normalize();
            instanceId = Objects.requireNonNull(instanceId, "instanceId").trim();
            isolationMode = Objects.requireNonNull(isolationMode, "isolationMode");
        }
    }

    public void dispose() {
        disposed = true;
        loadGuard.invalidate();
        if (loadTask != null) {
            loadTask.cancel();
            loadTask = null;
        }
    }
}
