package org.chs.camlauncher.backend.settings;

import org.chs.camlauncher.backend.download.source.DownloadSourceMode;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.backend.language.contract.LanguageFallbackMode;
import org.chs.camlauncher.backend.language.contract.LanguageSelectionMode;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 启动器设置持久化门面。
 *
 * <p>文件锁与原子写入由 {@link SettingsStore} 负责，各领域读写拆分到独立仓库；
 * 本类保留原有公开 API。</p>
 */
public final class SettingsService {
    public static final int DEFAULT_MAX_MEMORY_MB = SettingsSchema.DEFAULT_MAX_MEMORY_MB;
    public static final int MIN_MAX_MEMORY_MB = SettingsSchema.MIN_MAX_MEMORY_MB;
    public static final String DEFAULT_JVM_ARGUMENTS = SettingsSchema.DEFAULT_JVM_ARGUMENTS;
    public static final VersionIsolationMode DEFAULT_VERSION_ISOLATION =
            SettingsSchema.DEFAULT_VERSION_ISOLATION;
    public static final int MIN_DOWNLOAD_CONCURRENCY = SettingsSchema.MIN_DOWNLOAD_CONCURRENCY;
    public static final int MAX_DOWNLOAD_CONCURRENCY = SettingsSchema.MAX_DOWNLOAD_CONCURRENCY;
    public static final int DEFAULT_DOWNLOAD_CONCURRENCY =
            SettingsSchema.DEFAULT_DOWNLOAD_CONCURRENCY;
    public static final DownloadSourceMode DEFAULT_DOWNLOAD_SOURCE =
            SettingsSchema.DEFAULT_DOWNLOAD_SOURCE;
    public static final UpdateCheckMode DEFAULT_UPDATE_CHECK_MODE =
            SettingsSchema.DEFAULT_UPDATE_CHECK_MODE;
    public static final int DEFAULT_ARCHIVE_MAX_ENTRIES =
            SettingsSchema.DEFAULT_ARCHIVE_MAX_ENTRIES;
    public static final long DEFAULT_ARCHIVE_MAX_ENTRY_MIB =
            SettingsSchema.DEFAULT_ARCHIVE_MAX_ENTRY_MIB;
    public static final long DEFAULT_ARCHIVE_MAX_TOTAL_MIB =
            SettingsSchema.DEFAULT_ARCHIVE_MAX_TOTAL_MIB;
    public static final int MIN_ARCHIVE_MAX_ENTRIES = SettingsSchema.MIN_ARCHIVE_MAX_ENTRIES;
    public static final int MAX_ARCHIVE_MAX_ENTRIES = SettingsSchema.MAX_ARCHIVE_MAX_ENTRIES;
    public static final long MIN_ARCHIVE_SIZE_MIB = SettingsSchema.MIN_ARCHIVE_SIZE_MIB;
    public static final long MAX_ARCHIVE_SIZE_MIB = SettingsSchema.MAX_ARCHIVE_SIZE_MIB;

    private final GeneralSettingsRepository general;
    private final GameLocationSettingsRepository gameLocations;
    private final DownloadSettingsRepository downloads;
    private final JavaSettingsRepository java;
    private final LanguageSettingsRepository language;
    private final ModStateSettingsRepository modState;
    private final AccountSettingsRepository accounts;

    public SettingsService(Path dataDirectory) {
        Objects.requireNonNull(dataDirectory, "dataDirectory");
        SettingsStore store = new SettingsStore(dataDirectory);
        general = new GeneralSettingsRepository(store);
        gameLocations = new GameLocationSettingsRepository(store);
        downloads = new DownloadSettingsRepository(store);
        java = new JavaSettingsRepository(store);
        language = new LanguageSettingsRepository(store);
        modState = new ModStateSettingsRepository(store);
        accounts = new AccountSettingsRepository(store);
    }

    public int maxMemoryMb() throws IOException {
        return general.maxMemoryMb();
    }

    public void setMaxMemoryMb(int value) throws IOException {
        general.setMaxMemoryMb(value);
    }

    public String jvmArguments() throws IOException {
        return general.jvmArguments();
    }

    public void setJvmArguments(String arguments) throws IOException {
        general.setJvmArguments(arguments);
    }

    public Optional<Path> gameDirectory() throws IOException {
        return gameLocations.gameDirectory();
    }

    public void setGameDirectory(Path directory) throws IOException {
        gameLocations.setGameDirectory(directory);
    }

    public GameLocation addGameLocation(Path directory, String displayName) throws IOException {
        return gameLocations.addGameLocation(directory, displayName);
    }

    public List<GameLocation> gameLocations(Path defaultDirectory, String defaultDisplayName)
            throws IOException {
        return gameLocations.gameLocations(defaultDirectory, defaultDisplayName);
    }

    public List<Path> knownGameDirectories(Path defaultDirectory) throws IOException {
        return gameLocations.knownGameDirectories(defaultDirectory);
    }

    public void setGameLocationDisplayName(Path directory, String displayName) throws IOException {
        gameLocations.setGameLocationDisplayName(directory, displayName);
    }

    public Optional<WindowState> windowState() throws IOException {
        return general.windowState();
    }

    public void setWindowState(WindowState state) throws IOException {
        general.setWindowState(state);
    }

    public VersionIsolationMode versionIsolationMode() throws IOException {
        return general.versionIsolationMode();
    }

    public VersionIsolationMode versionIsolationModeStrict() throws IOException {
        return general.versionIsolationModeStrict();
    }

    public void setVersionIsolationMode(VersionIsolationMode mode) throws IOException {
        general.setVersionIsolationMode(mode);
    }

    public UpdateCheckMode updateCheckMode() throws IOException {
        return general.updateCheckMode();
    }

    public void setUpdateCheckMode(UpdateCheckMode mode) throws IOException {
        general.setUpdateCheckMode(mode);
    }

    public int downloadConcurrency() throws IOException {
        return downloads.downloadConcurrency();
    }

    public void setDownloadConcurrency(int value) throws IOException {
        downloads.setDownloadConcurrency(value);
    }

    public int archiveMaxEntries() throws IOException {
        return downloads.archiveMaxEntries();
    }

    public long archiveMaxEntryMiB() throws IOException {
        return downloads.archiveMaxEntryMiB();
    }

    public long archiveMaxTotalMiB() throws IOException {
        return downloads.archiveMaxTotalMiB();
    }

    public void setArchiveExtractionLimits(int maxEntries, long maxEntryMiB, long maxTotalMiB)
            throws IOException {
        downloads.setArchiveExtractionLimits(maxEntries, maxEntryMiB, maxTotalMiB);
    }

    public DownloadSourceMode downloadSourceMode() throws IOException {
        return downloads.downloadSourceMode();
    }

    public String customDownloadApi() throws IOException {
        return downloads.customDownloadApi();
    }

    public void setDownloadSource(DownloadSourceMode mode, String customApi) throws IOException {
        downloads.setDownloadSource(mode, customApi);
    }

    public Optional<String> lastLaunchedInstanceId() throws IOException {
        return general.lastLaunchedInstanceId();
    }

    public void setLastLaunchedInstanceId(String instanceId) throws IOException {
        general.setLastLaunchedInstanceId(instanceId);
    }

    public JavaSelectionMode javaSelectionMode() throws IOException {
        return java.javaSelectionMode();
    }

    public Optional<Path> selectedJavaPath() throws IOException {
        return java.selectedJavaPath();
    }

    public List<Path> manualJavaPaths() throws IOException {
        return java.manualJavaPaths();
    }

    public void addManualJavaPath(Path path) throws IOException {
        java.addManualJavaPath(path);
    }

    public List<Path> disabledJavaPaths() throws IOException {
        return java.disabledJavaPaths();
    }

    public void setJavaDisabled(Path path, boolean disabled) throws IOException {
        java.setJavaDisabled(path, disabled);
    }

    public void setJavaSelection(JavaSelectionMode mode, Path selectedJavaPath) throws IOException {
        java.setJavaSelection(mode, selectedJavaPath);
    }

    public LanguageSelectionMode languageSelectionMode() throws IOException {
        return language.languageSelectionMode();
    }

    public Optional<String> language() throws IOException {
        return language.language();
    }

    public void setLanguage(LanguageSelectionMode mode, String locale) throws IOException {
        language.setLanguage(mode, locale);
    }

    public LanguageFallbackMode languageFallbackMode() throws IOException {
        return language.languageFallbackMode();
    }

    public Optional<String> languageFallbackLocale() throws IOException {
        return language.languageFallbackLocale();
    }

    public void setLanguageFallback(LanguageFallbackMode mode, String locale) throws IOException {
        language.setLanguageFallback(mode, locale);
    }

    public boolean autoGameLanguage() throws IOException {
        return language.autoGameLanguage();
    }

    public void setAutoGameLanguage(boolean enabled) throws IOException {
        language.setAutoGameLanguage(enabled);
    }

    public Set<String> disabledMods(Path gameDirectory, String instanceId) throws IOException {
        return modState.disabledMods(gameDirectory, instanceId);
    }

    /**
     * 读取实际 mods 目录对应的配置层禁用文件名。
     *
     * <p>调用方须先使用 {@code InstanceNameRules} 或 {@code InstanceId} 校验实例 ID，
     * 并将同一个规范化值用于目录布局和本方法；历史实例键按该值精确匹配。</p>
     */
    public Set<String> configuredDisabledModsForDirectory(
            Path gameDirectory,
            String instanceId,
            Path modsDirectory
    ) throws IOException {
        return modState.configuredDisabledModsForDirectory(
                gameDirectory, instanceId, modsDirectory);
    }

    /**
     * 按实际 mods 目录持久化单个 Mod 的显式启停状态。
     *
     * <p>该方法只写配置层状态，不移动、创建、删除或检查任何 Mod 文件。
     * 调用方负责传入已经确定的实际 mods 目录。显式 ENABLED 仅覆盖配置层禁用记录，
     * 实际启用状态仍需要结合物理文件后缀判断；正式启停事务由外层文件事务组织。</p>
     */
    public void setModDisabledForDirectory(
            Path modsDirectory,
            String baseFileName,
            boolean disabled
    ) throws IOException {
        modState.setModDisabledForDirectory(modsDirectory, baseFileName, disabled);
    }

    /**
     * 按实际 mods 目录将旧基础文件名的显式状态替换为新基础文件名的最终状态。
     *
     * <p>调用方必须传入已经确定的实际 mods 目录；两个文件名均须为不含禁用后缀的基础文件名。
     * {@code disabled} 表示更新完成后应保存的最终配置状态，显式 ENABLED 会覆盖旧配置层禁用记录。
     * 本方法只负责配置层持久化，不创建或移动 Mod 文件，文件移动、事务与回滚由外层调用方负责。
     * 异名更新遇到目标已有显式状态时拒绝提交；本方法不消费、不迁移也不改写历史记录。</p>
     */
    public void replaceModStateForDirectory(
            Path modsDirectory,
            String oldBaseFileName,
            String newBaseFileName,
            boolean disabled
    ) throws IOException {
        modState.replaceModStateForDirectory(
                modsDirectory,
                oldBaseFileName,
                newBaseFileName,
                disabled);
    }

    public void setModDisabled(Path gameDirectory, String instanceId, String fileName,
                               boolean disabled) throws IOException {
        modState.setModDisabled(gameDirectory, instanceId, fileName, disabled);
    }

    public void replaceModState(Path gameDirectory, String instanceId,
                                String oldFileName, String newFileName, boolean disabled)
            throws IOException {
        modState.replaceModState(gameDirectory, instanceId,
                oldFileName, newFileName, disabled);
    }

    public Optional<String> defaultAccountId() throws IOException {
        return accounts.defaultAccountId();
    }

    public void setDefaultAccountId(String accountId) throws IOException {
        accounts.setDefaultAccountId(accountId);
    }

    public Optional<String> instanceAccountId(Path gameDirectory, String instanceId)
            throws IOException {
        return accounts.instanceAccountId(gameDirectory, instanceId);
    }

    public void setInstanceAccountId(Path gameDirectory, String instanceId, String accountId)
            throws IOException {
        accounts.setInstanceAccountId(gameDirectory, instanceId, accountId);
    }

    public void clearInstanceAccount(String accountId) throws IOException {
        accounts.clearInstanceAccount(accountId);
    }

    public List<InstanceAccountBinding> instanceAccountBindings() throws IOException {
        return accounts.instanceAccountBindings();
    }

    public int moveInstanceAccountBindings(Path fromDirectory, Path toDirectory,
                                           List<String> instances) throws IOException {
        return accounts.moveInstanceAccountBindings(fromDirectory, toDirectory, instances);
    }

    public String clientToken() throws IOException {
        return accounts.clientToken();
    }

    public Optional<Path> authlibInjectorPath() throws IOException {
        return accounts.authlibInjectorPath();
    }

    public void setAuthlibInjectorPath(Path jar) throws IOException {
        accounts.setAuthlibInjectorPath(jar);
    }

    /**
     * 一条实例账号绑定：所属游戏目录 + 实例名 + 账号 id。
     */
    public record InstanceAccountBinding(Path gameDirectory, String instanceId, String accountId) {
    }
}
