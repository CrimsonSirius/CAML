package org.chs.camlauncher.backend.api;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.launch.GameLaunchService;
import org.chs.camlauncher.backend.runtime.install.JavaDownloadService;
import org.chs.camlauncher.backend.runtime.install.ManagedJavaRepository;
import org.chs.camlauncher.backend.runtime.locator.JavaLocator;
import org.chs.camlauncher.backend.runtime.model.JavaCandidate;
import org.chs.camlauncher.backend.runtime.model.JavaDistributionOption;
import org.chs.camlauncher.backend.runtime.model.JavaDownloadOption;
import org.chs.camlauncher.backend.runtime.model.JavaPackageType;
import org.chs.camlauncher.backend.runtime.model.JavaRuntime;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.backend.settings.SettingsService;
import org.chs.camlauncher.backend.system.DirectoryOpener;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

/**
 * Java 运行时发现、安装和选择入口。
 */
public final class BackendJava {
    private static final Logger LOGGER = LogManager.getLogger(BackendJava.class);

    private final JavaLocator javaLocator;
    private final ManagedJavaRepository managedJavaRepository;
    private final JavaDownloadService javaDownloadService;
    private final SettingsService settingsService;
    private final GameLaunchService gameLaunchService;

    BackendJava(
            JavaLocator javaLocator,
            ManagedJavaRepository managedJavaRepository,
            JavaDownloadService javaDownloadService,
            SettingsService settingsService,
            GameLaunchService gameLaunchService
    ) {
        this.javaLocator = Objects.requireNonNull(javaLocator, "javaLocator");
        this.managedJavaRepository = Objects.requireNonNull(
                managedJavaRepository, "managedJavaRepository");
        this.javaDownloadService = Objects.requireNonNull(
                javaDownloadService, "javaDownloadService");
        this.settingsService = Objects.requireNonNull(settingsService, "settingsService");
        this.gameLaunchService = Objects.requireNonNull(gameLaunchService, "gameLaunchService");
    }

    private static boolean isDisabled(JavaCandidate candidate, List<Path> disabledPaths) {
        Path executable = candidate.executable().toAbsolutePath().normalize();
        return disabledPaths.stream()
                .map(path -> path.toAbsolutePath().normalize())
                .anyMatch(executable::equals);
    }

    void initialize() {
        try {
            javaLocator.setManualPaths(settingsService.manualJavaPaths());
            javaLocator.setDisabledPaths(settingsService.disabledJavaPaths());
            gameLaunchService.setJavaSelection(
                    settingsService.javaSelectionMode(),
                    settingsService.selectedJavaPath().orElse(null)
            );
        } catch (IOException e) {
            LOGGER.warn("无法读取 Java 选择设置，使用自动选择", e);
            gameLaunchService.setJavaSelection(JavaSelectionMode.AUTO, null);
        }
    }

    public JavaSelectionMode javaSelectionMode() throws IOException {
        return settingsService.javaSelectionMode();
    }

    public Optional<Path> selectedJavaPath() throws IOException {
        return settingsService.selectedJavaPath();
    }

    public List<Path> manualJavaPaths() throws IOException {
        return settingsService.manualJavaPaths();
    }

    public List<Path> disabledJavaPaths() throws IOException {
        return settingsService.disabledJavaPaths();
    }

    public List<JavaCandidate> listJavaCandidates() throws IOException {
        // 这个入口就是设置页的“重新扫描”，因此先丢弃启动流程使用的扫描缓存。
        javaLocator.invalidate();
        Map<String, JavaCandidate> candidates = new LinkedHashMap<>();
        List<Path> disabledPaths = settingsService.disabledJavaPaths();
        for (JavaCandidate candidate : javaLocator.discoverCandidates(
                settingsService.manualJavaPaths(),
                disabledPaths,
                settingsService.selectedJavaPath().orElse(null)
        )) {
            candidates.put(candidate.executable().toAbsolutePath().normalize().toString(), candidate);
        }
        for (JavaCandidate candidate : managedJavaRepository.listCandidates()) {
            if (isDisabled(candidate, disabledPaths)) {
                candidate = candidate.withDisabled(true);
            }
            candidates.putIfAbsent(
                    candidate.executable().toAbsolutePath().normalize().toString(), candidate);
        }
        List<JavaCandidate> result = new ArrayList<>(candidates.values());
        result.sort(Comparator
                .comparing(JavaCandidate::available).reversed()
                .thenComparing(Comparator.comparingInt(JavaCandidate::majorVersion).reversed())
                .thenComparing(candidate -> candidate.executable().toString()));
        return List.copyOf(result);
    }

    public List<JavaDistributionOption> javaDownloadDistributions() {
        return javaDownloadService.distributions();
    }

    public List<JavaDownloadOption> listJavaDownloadOptions(
            String distributionId, JavaPackageType packageType)
            throws IOException, InterruptedException {
        return javaDownloadService.listOptions(distributionId, packageType);
    }

    public JavaCandidate downloadAndInstallJava(
            JavaDownloadOption option, String name,
            DownloadListener listener, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        JavaCandidate installed =
                javaDownloadService.downloadAndInstall(option, name, listener, token);
        // 新装的运行时必须马上能被自动选择看到，否则要等缓存过期才会被选中。
        javaLocator.invalidate();
        return installed;
    }

    public void setJavaDisabled(Path executable, boolean disabled) throws IOException {
        Path normalized = Objects.requireNonNull(executable, "executable")
                .toAbsolutePath()
                .normalize();
        settingsService.setJavaDisabled(normalized, disabled);
        javaLocator.setDisabledPaths(settingsService.disabledJavaPaths());
        if (disabled) {
            Path selected = settingsService.selectedJavaPath().orElse(null);
            if (selected != null && selected.equals(normalized)) {
                settingsService.setJavaSelection(JavaSelectionMode.AUTO, null);
                gameLaunchService.setJavaSelection(JavaSelectionMode.AUTO, null);
            }
        }
    }

    public JavaCandidate addManualJavaPath(Path executable) throws IOException {
        Objects.requireNonNull(executable, "executable");
        Path normalized = executable.toAbsolutePath().normalize();
        JavaRuntime runtime = javaLocator.inspect(normalized)
                .orElseThrow(() -> new IOException("不是有效的 Java 可执行文件：" + normalized));
        settingsService.setJavaDisabled(normalized, false);
        settingsService.addManualJavaPath(normalized);
        javaLocator.setManualPaths(settingsService.manualJavaPaths());
        javaLocator.setDisabledPaths(settingsService.disabledJavaPaths());
        return JavaCandidate.from(runtime, true, false);
    }

    public void setJavaSelection(JavaSelectionMode mode, Path selectedJavaPath) throws IOException {
        Objects.requireNonNull(mode, "mode");
        Path normalized = selectedJavaPath == null
                ? null
                : selectedJavaPath.toAbsolutePath().normalize();
        settingsService.setJavaSelection(mode, normalized);
        gameLaunchService.setJavaSelection(mode, normalized);
    }

    public void openJavaFolder(Path executable) throws IOException {
        Path normalized = Objects.requireNonNull(executable, "executable")
                .toAbsolutePath()
                .normalize();
        Path folder = normalized.getParent();
        if (folder == null) {
            throw new IOException("无法确定 Java 所在目录: " + normalized);
        }
        DirectoryOpener.open(folder);
    }
}
