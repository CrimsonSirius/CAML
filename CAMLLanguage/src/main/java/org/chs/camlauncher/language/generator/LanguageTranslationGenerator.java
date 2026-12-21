package org.chs.camlauncher.language.generator;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * CAML 翻译文件生成器基类。
 *
 * <p>每种语言实现一个子类（例如 {@code ZHCNGenerator}），在 {@link #populate(TranslationTable)}
 * 中以 {@code t.put(key, value)} 登记翻译键和文案。{@link #generate(Path)} 统一校验、排序并写出
 * 同名的 {@code <locale>.json}，确保翻译文件始终由代码生成而不是手工维护。</p>
 */
public abstract class LanguageTranslationGenerator {
    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();

    /**
     * 语言标识，同时作为输出文件名，例如 {@code zh_cn}。
     */
    protected abstract String locale();

    /**
     * 登记当前语言的全部翻译键；重复键会抛出异常。
     */
    protected abstract void populate(TranslationTable translations);

    /**
     * 可选：先由子类登记本地化文案，再由此方法补齐尚未登记的键。
     *
     * <p>账号相关文案数量多、更新频繁，缺少翻译时统一回退到英文，
     * 保证各语言键集合一致；子类只要在 {@link #populate(TranslationTable)} 中
     * 登记同名键即可覆盖这里的默认值。</p>
     */
    protected void populateSharedDefaults(TranslationTable translations) {
        WorkspaceTexts.populateDefaults(translations);
        AccountTexts.populateDefaults(translations);
        AboutTexts.populateDefaults(translations);
        JavaManagementTexts.populateDefaults(translations);
        ModpackTexts.populateDefaults(translations);
        translations.putIfAbsent("launch.warning.java.title",
                "Java version may be incompatible");
        translations.putIfAbsent("launch.warning.java.message",
                "This game requires Java %s, but Java %s is selected. Force launching may fail.");
        translations.putIfAbsent("launch.warning.java.stop", "Stop");
        translations.putIfAbsent("launch.warning.java.force", "Force launch");
        translations.putIfAbsent("launch.warning.java.forceInstall", "Force install");
        translations.putIfAbsent("launch.placeholderUnresolved",
                "Unresolved launch placeholder: ${%s}");
        translations.putIfAbsent("launch.sessionAlreadyActive",
                "Instance %s already has an active game session.");
        translations.putIfAbsent("metadata.versionJsonSha1Missing",
                "Version JSON has no SHA-1: %s");
        translations.putIfAbsent("mod.error.hashMissing",
                "Download has no SHA-1 or MD5 checksum: %s");
        translations.putIfAbsent("log.gameProcess.exit.normal",
                "Game process exited normally (code %d)");
        translations.putIfAbsent("log.gameProcess.exit.userStopped",
                "Game process stopped by user (code %d)");
        translations.putIfAbsent("log.gameProcess.exit.jvmStartFailed",
                "Game failed to start because the JVM could not initialize (code %d)");
        translations.putIfAbsent("log.gameProcess.exit.crashed",
                "Game crashed (code %d)");
        translations.putIfAbsent("log.gameProcess.exit.permission",
                "Game exited because of a permission error (code %d)");
        translations.putIfAbsent("log.gameProcess.exit.unknown",
                "Game process exited unexpectedly (code %d)");
        translations.putIfAbsent("crash.analysis.finding", "[Crash analysis] %s");
        translations.putIfAbsent("crash.exit.title", "Game exited unexpectedly");
        translations.putIfAbsent("crash.exit.instance", "Instance: %s");
        translations.putIfAbsent("crash.exit.analysisTitle", "Crash analysis");
        translations.putIfAbsent("crash.exit.openLogs", "Open game logs");
        translations.putIfAbsent("crash.exit.openCrashReports", "Open crash reports folder");
        translations.putIfAbsent("crash.exit.openLauncherLog", "Open launcher log");
        translations.putIfAbsent("crash.exit.noFindings", "No known cause was identified.");
        translations.putIfAbsent("crash.exit.openLogsFailed", "Failed to open game logs: %s");
        translations.putIfAbsent("crash.exit.openCrashReportsFailed",
                "Failed to open crash reports folder: %s");
        translations.putIfAbsent("crash.exit.openLauncherLogFailed",
                "Failed to open launcher log: %s");
        translations.putIfAbsent("crash.rule.outOfMemory",
                "Possible cause: the game ran out of memory.");
        translations.putIfAbsent("crash.rule.javaIncompatible",
                "Possible cause: the Java version is incompatible with this game or mod.");
        translations.putIfAbsent("crash.rule.jvmStartFailed",
                "Possible cause: the JVM failed to initialize or load the main class.");
        translations.putIfAbsent("crash.rule.modMissing",
                "Possible cause: a required mod or dependency is missing.");
        translations.putIfAbsent("crash.rule.modConflict",
                "Possible cause: duplicate or conflicting mods.");
        translations.putIfAbsent("crash.rule.loaderError",
                "Possible cause: the mod loader or Mixin initialization failed.");
        translations.putIfAbsent("crash.rule.graphics",
                "Possible cause: an OpenGL driver or graphics initialization error.");
        translations.putIfAbsent("crash.rule.nativeCrash",
                "The game process was terminated by the operating system or crashed natively.");
        translations.putIfAbsent("crash.rule.permission",
                "Possible cause: the game could not access a required file or directory.");
        translations.putIfAbsent("crash.rule.path",
                "Possible cause: an invalid or missing game path.");
        translations.putIfAbsent("crash.rule.crashReport",
                "A Minecraft crash report was written; check the crash-reports folder.");
        translations.putIfAbsent("crash.rule.unknown",
                "The available log does not identify a known cause.");
        translations.putIfAbsent("operation.openInstanceLogsFolder",
                "Open instance logs folder");
        translations.putIfAbsent("operation.openInstanceCrashReportsFolder",
                "Open crash reports folder");
        translations.putIfAbsent("operation.openLauncherLog", "Open launcher log");
        translations.putIfAbsent("launch.javaAdvice.minimum",
                "Recommended: use Java %s or newer.");
        translations.putIfAbsent("launch.javaAdvice.maximum",
                "Recommended: use Java %s or older.");
        translations.putIfAbsent("launch.javaAdvice.modded",
                "Forge/NeoForge for this game version is usually tested with Java %s.");
        translations.putIfAbsent("launch.javaAdvice.newer",
                "Java %s is the recommended version; newer versions may be unstable.");
        translations.putIfAbsent("launch.javaAdvice.launchWrapper",
                "Legacy LaunchWrapper instances are usually limited to Java 8.");
        translations.putIfAbsent("launch.javaAdvice.linuxLegacy",
                "Legacy Linux x86-64 instances are usually limited to Java 8.");
        translations.putIfAbsent("common.reset", "Reset");
        translations.putIfAbsent("common.clear", "Clear");
        translations.putIfAbsent("operation.addGameLocation", "Add game folder");
        translations.putIfAbsent("settings.game.location.add", "Add folder");
        translations.putIfAbsent("settings.game.location.addTitle", "Add game folder");
        translations.putIfAbsent("settings.game.location.addDescription",
                "Enter a display name, then choose a game folder. The new folder becomes the current location.");
        translations.putIfAbsent("settings.game.location.displayName", "Display name");
        translations.putIfAbsent("settings.game.location.displayNamePrompt",
                "Leave empty to use the folder name");
        translations.putIfAbsent("settings.game.location.folder", "Game folder");
        translations.putIfAbsent("settings.game.location.chooseFolder", "Choose folder");
        translations.putIfAbsent("settings.game.location.notSelected", "No folder selected");
        translations.putIfAbsent("settings.game.location.alreadyExists",
                "This game folder has already been added");
        translations.putIfAbsent("settings.game.location.addConfirm", "Add");
        translations.putIfAbsent("settings.game.location.addFailed",
                "Failed to add game folder: %s");
        translations.putIfAbsent("settings.game.location.defaultName", "Default folder");
        translations.putIfAbsent("settings.section.launcher", "Launcher");
        translations.putIfAbsent("settings.launcher.update.title", "Updates");
        translations.putIfAbsent("settings.launcher.updateMode.title", "Update check mode");
        translations.putIfAbsent("settings.launcher.update.check", "Check for updates");
        translations.putIfAbsent("settings.launcher.update.website", "Open website");
        translations.putIfAbsent("settings.launcher.update.checking", "Checking for updates...");
        translations.putIfAbsent("settings.launcher.update.failed", "Update check failed");
        translations.putIfAbsent("settings.launcher.update.availableTitle", "New version found");
        translations.putIfAbsent("settings.launcher.update.availableMessage", "Latest version: %s");
        translations.putIfAbsent("settings.launcher.update.updateAction", "Update");
        translations.putIfAbsent("operation.openProjectWebsite", "Open project website");
        translations.putIfAbsent("operation.checkForUpdate", "Check launcher updates");
        translations.putIfAbsent("operation.saveUpdateCheckMode", "Save update check mode");
        translations.putIfAbsent("update.error.noRelease", "No release is available");
        translations.putIfAbsent("instances.manage.setCurrent", "Set as current instance");
        translations.putIfAbsent("instances.manage.saves.title", "Manage saves");
        translations.putIfAbsent("instances.manage.saves.scanning", "Reading saves...");
        translations.putIfAbsent("instances.manage.saves.count", "%d saves");
        translations.putIfAbsent("instances.manage.saves.scanFailed", "Failed to load saves: %s");
        translations.putIfAbsent("instances.manage.openModsFolder", "Open mods folder");
        translations.putIfAbsent("instances.manage.openResourcePacksFolder",
                "Open resource packs folder");
        translations.putIfAbsent("instances.manage.openSavesFolder", "Open saves folder");
        translations.putIfAbsent("instances.manage.openContentFolder.opening",
                "Opening folder...");
        translations.putIfAbsent("instances.manage.openContentFolder.failed",
                "Failed to open folder: %s");
        translations.putIfAbsent("operation.openInstanceContentFolder",
                "Open instance content folder");
        translations.putIfAbsent("operation.saveArchiveExtractionLimits",
                "Save archive extraction limits");
        translations.putIfAbsent("download.settings.archive.title", "Archive extraction limits");
        translations.putIfAbsent("download.settings.archive.description",
                "Limits applied when extracting modpacks and worlds.");
        translations.putIfAbsent("download.settings.archive.entries", "Maximum entries");
        translations.putIfAbsent("download.settings.archive.entrySize",
                "Maximum entry size (MiB)");
        translations.putIfAbsent("download.settings.archive.totalSize",
                "Maximum total extracted size (MiB)");
        translations.putIfAbsent("download.settings.archive.saved",
                "Archive extraction limits saved.");
        translations.putIfAbsent("download.settings.archive.invalid",
                "Enter valid limits. Total size must be at least the entry limit.");
        translations.putIfAbsent("loader.libraries.downloadFailed",
                "Failed to download %s installer libraries after %s retry rounds");
        translations.putIfAbsent("loader.installer.unverified.title",
                "Installer cannot be verified");
        translations.putIfAbsent("loader.installer.unverified.message",
                "No trusted hash is available for the %s installer. Continuing will execute third-party code from %s.");
        translations.putIfAbsent("loader.installer.unverified.stop", "Stop installation");
        translations.putIfAbsent("loader.installer.unverified.continue", "Continue installation");
        translations.putIfAbsent("loader.installer.unverifiedRejected",
                "%s installation was stopped because the installer could not be verified");
        translations.putIfAbsent("loader.installer.unverified.title",
                "Installer cannot be verified");
        translations.putIfAbsent("loader.installer.unverified.message",
                "No trusted hash is available for the %s installer. Continuing will execute third-party code from %s.");
        translations.putIfAbsent("loader.installer.unverified.stop", "Stop installation");
        translations.putIfAbsent("loader.installer.unverified.continue", "Continue installation");
        translations.putIfAbsent("loader.installer.unverifiedRejected",
                "%s installation was stopped because the installer could not be verified");
        translations.putIfAbsent("tasks.title", "Tasks");
        translations.putIfAbsent("tasks.subtitle", "Downloads and installations");
        translations.putIfAbsent("tasks.empty", "No tasks yet");
        translations.putIfAbsent("tasks.back", "Back to tasks");
        translations.putIfAbsent("tasks.open", "Open task %s · %s");
        translations.putIfAbsent("tasks.status.queued", "Queued");
        translations.putIfAbsent("tasks.status.running", "Running");
        translations.putIfAbsent("tasks.status.cancelling", "Cancelling");
        translations.putIfAbsent("tasks.status.completed", "Completed");
        translations.putIfAbsent("tasks.status.failed", "Failed");
        translations.putIfAbsent("tasks.status.cancelled", "Cancelled");
        translations.putIfAbsent("crash.window.title", "CAML ran into a problem");
        translations.putIfAbsent("crash.window.intro.startup",
                "The launcher failed to start and cannot continue. "
                        + "Check the details below, or quit and try again.");
        translations.putIfAbsent("crash.window.intro.runtime",
                "The launcher hit an unhandled error. You can close this window and keep using "
                        + "it, but the related action may not have finished.");
        translations.putIfAbsent("crash.window.detailsTitle", "Error details");
        translations.putIfAbsent("crash.window.copy", "Copy details");
        translations.putIfAbsent("crash.window.quit", "Quit launcher");
        translations.putIfAbsent("crash.window.logPath", "Log file: %s");
    }

    /**
     * 生成翻译文件，返回写入路径。
     */
    public final Path generate(Path outputDirectory) throws IOException {
        TranslationTable translations = new TranslationTable();
        populate(translations);
        populateSharedDefaults(translations);
        Files.createDirectories(outputDirectory);
        Path file = outputDirectory.resolve(locale() + ".json");
        // 固定使用 LF，保证不同系统上生成的 JSON 逐字节一致。
        String json = GSON.toJson(translations) + "\n";
        Files.writeString(file, json, StandardCharsets.UTF_8);
        return file;
    }
}
