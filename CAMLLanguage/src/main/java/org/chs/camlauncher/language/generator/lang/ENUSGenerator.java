package org.chs.camlauncher.language.generator.lang;

import org.chs.camlauncher.language.generator.LanguageTranslationGenerator;
import org.chs.camlauncher.language.generator.TranslationTable;

/**
 * English translations.
 */
public final class ENUSGenerator extends LanguageTranslationGenerator {
    @Override
    protected String locale() {
        return "en_us";
    }

    @Override
    protected void populate(TranslationTable t) {
        // Common
        t.put("common.back", "Back");
        t.put("common.cancel", "Cancel");
        t.put("common.clear", "Clear");
        t.put("common.retry", "Retry");
        t.put("common.browse", "Browse");
        t.put("common.save", "Save");
        t.put("common.copy", "Copy commands");
        t.put("common.copied", "Copied");

        // Top navigation and footer
        t.put("nav.home", "Home");
        t.put("nav.downloads", "Downloads");
        t.put("nav.tasks", "Tasks");
        t.put("nav.instances", "Instances");
        t.put("nav.settings", "Settings");
        t.put("window.minimize", "Minimize");
        t.put("window.maximize", "Maximize");
        t.put("window.restore", "Restore");
        t.put("window.close", "Close");
        t.put("footer.status", "CAML %s · Backend %s · Data directory: %s");
        t.put("footer.backend.ready", "Ready");
        t.put("footer.backend.notReady", "Not ready");

        // Home launch form
        t.put("home.username", "Offline username");
        t.put("home.launch", "Launch game");
        t.put("home.launching", "Launching...");
        t.put("home.running", "Game running");
        t.put("home.launchFailedTitle", "Game launch failed");
        t.put("home.browseInstances", "Browse instances");
        t.put("home.manageInstances", "Manage current instance");
        t.put("home.instance.current", "Current instance: %s");
        t.put("home.instance.current.none", "Current instance: not selected");
        t.put("home.gameDirectory.none", "Game directory: not set");
        t.put("home.gameDirectory.missing", "Game directory: missing · %s");
        t.put("home.gameDirectory.value", "Game directory: %s");
        t.put("home.saveLocation.none", "Save location: not set");
        t.put("home.saveLocation.fixDirectory", "Save location: fix the game directory first");
        t.put("home.saveLocation.selectInstance", "Save location: select a game instance first");
        t.put("home.saveLocation.value", "Save location: %s");
        t.put("home.saveLocation.isolated", " (full version isolation)");
        t.put("home.error.inspectDirectory", "Failed to inspect game directory: %s");
        t.put("home.error.noGameDirectory", "Save the game directory in settings first");
        t.put("home.error.missingGameDirectory", "Game directory does not exist; save a valid directory in settings");
        t.put("home.error.noInstance", "Browse and select a game instance first");
        t.put("home.error.noUsername", "Enter an offline username");

        // Log pane
        t.put("log.title", "Run log");
        t.put("log.subtitle", "Download progress and game process output");
        t.put("log.accessible", "Run log");
        t.put("log.download.installed.vanilla", "[Download] Installed instance %s (vanilla %s)");
        t.put("log.download.installed.fabric", "[Download] Installed Fabric instance %s (Loader %s)");
        t.put("log.download.installed.loader", "[Download] Installed %s instance %s");
        t.put("log.download.progress", "[Download] %s (%d/%d)");
        t.put("log.download.progressNoTotal", "[Download] %s (%d)");
        t.put("log.gameProcess.exit", "Game process exited with code: %d");
        t.put("log.gameProcess.exitError", "Game process exited abnormally with code: %d");
        t.put("log.error.operationFailed", "[%s] failed: %s");

        // Launch status
        t.put("status.starting", "Starting %s...");
        t.put("status.started", "Launch command sent");
        t.put("status.launchFailed", "Launch failed!");
        t.put("status.launchFailedDetail", "Launch failed: %s");
        t.put("error.unknown", "An unknown error occurred. Check the logs.");
        t.put("download.error.failed", "Failed to download %s after %s attempts (last address: %s)");
        t.put("network.requestFailed", "Failed to request %s (last address: %s)");
        t.put("network.timeout", "Request timed out (%s ms): %s");
        t.put("network.httpError", "HTTP %s: %s");
        t.put("network.responseInvalid", "Failed to parse response: %s");
        t.put("network.redirectLocationMissing", "Redirect is missing Location: %s");
        t.put("network.tooManyRedirects", "Too many redirects: %s");
        t.put("network.noSource", "No download source available: %s");
        t.put("metadata.manifestEmpty", "Version manifest is empty");
        t.put("metadata.versionJsonEmpty", "Version JSON is empty");
        t.put("metadata.versionJsonHashMismatch", "Version JSON SHA-1 mismatch: %s");
        t.put("launch.permissionDenied", "Permission denied while running Java or accessing the game directory. Check file permissions.");
        t.put("launch.executableNotFound", "Java executable not found. Select a Java installation again.");
        t.put("launch.commandTooLong", "The launch command is too long. Shorten the game path or classpath.");
        t.put("launch.commandTooLongAfterFallback", "The launch command is too long even after argfile and manifest fallback. Shorten the game path or classpath.");
        t.put("launch.processStartFailed", "Failed to start the game process. Check the logs for details.");
        t.put("launch.sessionAlreadyActive", "Instance %s already has an active game session.");
        t.put("launch.manualJavaNotConfigured", "Manual Java selection is enabled, but no Java path is selected.");
        t.put("launch.manualJavaUnavailable", "The selected Java is unavailable: %s");
        t.put("launch.javaRequirementNotFound", "No Java satisfying the version requirement %s was found. Install or select Java.");
        t.put("launch.warning.xrandr.title", "xrandr is missing");
        t.put("launch.warning.xrandr.message", "This instance uses LWJGL 2, but xrandr was not found on the system. The game will still launch, but it may exit while initializing the display mode. Install xrandr and restart the game.");
        t.put("launch.warning.xrandr.commands", "Arch Linux: sudo pacman -S xorg-xrandr\nDebian/Ubuntu: sudo apt install x11-xserver-utils\nFedora/RHEL: sudo dnf install xrandr");

        // Version categories and download sources
        t.put("download.category.release", "Release");
        t.put("download.category.snapshot", "Snapshot");
        t.put("download.category.old", "Old");
        t.put("download.category.unknown", "Unknown version");
        t.put("download.source.mirror", "Mirror");
        t.put("download.source.official", "Official");
        t.put("download.source.custom", "Custom");

        // Version list
        t.put("download.versions.loading", "Loading %2$s list from %1$s...");
        t.put("download.versions.empty", "The download source returned no downloadable %s versions");
        t.put("download.versions.count", "%d %s versions, newest first by release time");
        t.put("download.versions.error", "Failed to load %s list: %s");
        t.put("download.versions.accessible", "%s, %s");

        // Download description
        t.put("download.description.optifine", "Forge %s + OptiFine %s");
        t.put("download.description.optifineStandalone", "OptiFine %s");
        t.put("download.description.forge", "Forge %s");
        t.put("download.description.fabric", "Fabric Loader %s");
        t.put("download.description.fabricWithApi", "Fabric Loader %s + Fabric API %s");
        t.put("download.description.neoforge", "NeoForge %s");
        t.put("download.description.vanilla", "Minecraft %s");

        // Download setup page
        t.put("download.setup.status.idle", "Downloads the vanilla game when no loader is selected.");
        t.put("download.setup.instanceName", "Instance name");
        t.put("download.setup.download", "Download instance");
        t.put("download.setup.option.versionInfo", "Version information");
        t.put("download.setup.option.forge", "Select Forge version");
        t.put("download.setup.option.optifine", "Select OptiFine version");
        t.put("download.setup.option.fabric", "Select Fabric version");
        t.put("download.setup.option.fabricApi", "Select Fabric API version");
        t.put("download.setup.option.neoforge", "Select NeoForge version");
        t.put("download.setup.versionInfo", "Minecraft %s · %s");
        t.put("download.setup.versionInfoWithDate", "Minecraft %s · %s · %s");
        t.put("download.setup.optifineSwitched", "Forge and OptiFine are incompatible; switched to Forge %s");
        t.put("download.setup.optifineIncompatibleForge", "The current Forge is incompatible with OptiFine");
        t.put("download.setup.noCompatibleOptiFine", "No OptiFine version is compatible with the current Forge");
        t.put("download.setup.optifineForgeConflict", "Forge %s is not compatible with OptiFine %s. Choose Forge %s or earlier.");
        t.put("download.setup.nameEmpty", "Instance name cannot be empty");
        t.put("download.setup.nameDotSegments", "Instance name cannot be . or ..");
        t.put("download.setup.nameTrailing", "Instance name cannot end with a dot or space");
        t.put("download.setup.selectionExpired", "The download source has changed; please select the loader again.");
        t.put("download.setup.nameIllegalCharacter", "Instance name contains an illegal character: %s");
        t.put("download.setup.nameExists", "Instance name already exists: %s. Choose another name.");
        t.put("download.setup.noGameDirectory", "Game directory is not set");
        t.put("download.setup.checkingName", "Checking instance name...");
        t.put("download.setup.nameSameAsLoader", "When installing a loader, the instance name cannot equal the game version");
        t.put("download.setup.nameAvailable", "Instance name is available");
        t.put("download.setup.checkNameFailed", "Failed to check instance name: %s");
        t.put("download.setup.nameNotChecked", "The instance name has not passed the check yet; try again shortly.");
        t.put("download.setup.noGameDirectoryLong", "Game directory is not set; save it in settings first.");
        t.put("download.setup.optifineRequiresForge", "OptiFine can only be installed with Forge.");
        t.put("download.setup.optifineModConflict", "A conflicting OptiFine file exists in the shared mods directory: %s. Resolve it before installing.");

        // Loader prompts
        t.put("download.prompt.loading.fabric", "Loading Fabric versions...");
        t.put("download.prompt.loading.forge", "Loading Forge versions...");
        t.put("download.prompt.loading.neoforge", "Loading NeoForge versions...");
        t.put("download.prompt.fabricFirst", "Select a Fabric version first");
        t.put("download.prompt.forgeFirst", "Select a Forge version first");
        t.put("download.prompt.fabricApiFirst", "Select a Fabric version first");
        t.put("download.prompt.select.fabric", "Select a Fabric version");
        t.put("download.prompt.select.forge", "Select a Forge version");
        t.put("download.prompt.select.neoforge", "Select a NeoForge version");
        t.put("download.prompt.select.optifine", "Select an OptiFine version");
        t.put("download.prompt.select.fabricApi", "Select a Fabric API version");
        t.put("download.prompt.empty.fabric", "No Fabric versions available");
        t.put("download.prompt.empty.fabricApi", "No Fabric API versions available");
        t.put("download.prompt.empty.forge", "No Forge versions available");
        t.put("download.prompt.empty.neoforge", "No NeoForge versions available");
        t.put("download.prompt.empty.optifine", "No OptiFine versions available");
        t.put("download.prompt.error.fabric", "Failed to load Fabric versions");
        t.put("download.prompt.error.fabricApi", "Failed to load Fabric API versions");
        t.put("download.prompt.error.forge", "Failed to load Forge versions");
        t.put("download.prompt.error.neoforge", "Failed to load NeoForge versions");
        t.put("download.prompt.error.optifine", "Failed to load OptiFine versions");

        // Download progress page
        t.put("download.progress.title", "Downloading %s");
        t.put("download.progress.subtitle", "%s · Minecraft %s");
        t.put("download.progress.back", "Back to downloads");
        t.put("download.progress.speed", "Network speed");
        t.put("download.progress.speedValue", "0 B/s");
        t.put("download.progress.progress", "Download progress");
        t.put("download.progress.preparing", "Preparing download");
        t.put("download.progress.waiting", "Waiting for download task...");
        t.put("download.progress.completed", "Download complete");
        t.put("download.progress.completedTotal", "Download complete");
        t.put("download.progress.total", "Total %s");
        t.put("download.progress.totalWithMax", "Total %s / %s");
        t.put("download.progress.failed", "Download failed: %s");
        t.put("download.progress.currentFile", "Current file: %s");
        t.put("download.progress.currentFileWithBytes", "Current file: %s · %s / %s");
        t.put("download.progress.finishedHint", "The instance is installed; you can return to the list.");
        t.put("download.progress.failedHint", "Download stopped; return to the list and try again.");
        t.put("download.progress.queuedHint", "Waiting for previous tasks to finish");
        t.put("download.progress.cancellingHint", "Stopping the download and cleaning temporary files");
        t.put("download.progress.cancelledHint", "Download cancelled");
        t.put("download.progress.bytesDetail", "%.1f%% · %s / %s · files %d / %d");
        t.put("download.progress.filesDetail", "Files %d / %d");
        t.put("download.progress.planning", "Preparing download plan...");

        // Download stages
        t.put("download.stage.preparing", "Preparing download");
        t.put("download.stage.completed", "Complete");
        t.put("download.stage.failed", "Download failed");
        t.put("download.stage.unknownError", "Unknown error");
        t.put("download.stage.version.fetch", "Fetching version metadata");
        t.put("download.stage.version.checkLocal", "Checking local version");
        t.put("download.stage.version.downloadFiles", "Downloading game files and libraries");
        t.put("download.stage.version.downloadAssets", "Downloading assets");
        t.put("download.stage.version.writeJson", "Writing version metadata");
        t.put("download.stage.loader.installer.prepare", "Preparing %s installer");
        t.put("download.stage.loader.installer.download", "Downloading %s installer");
        t.put("download.stage.loader.installer.run", "Running %s installer");
        t.put("download.stage.loader.libraries.download", "Downloading %s libraries");
        t.put("download.stage.loader.files.merge", "Merging %s files");
        t.put("download.stage.loader.verify", "Verifying %s installation");
        t.put("download.stage.fabric.config.fetch", "Fetching Fabric configuration");
        t.put("download.stage.fabric.loader.install", "Installing Fabric Loader");
        t.put("download.stage.fabric.api.download", "Downloading Fabric API");
        t.put("download.stage.fabric.verify", "Verifying Fabric installation");
        t.put("download.stage.optifine.installer.download", "Downloading OptiFine installer");
        t.put("download.stage.optifine.installer.run", "Running OptiFine installer");
        t.put("download.stage.optifine.files.merge", "Merging OptiFine files");

        // Download settings
        t.put("download.settings.source", "Download source");
        t.put("download.settings.source.description", "Choose the preferred download address for versions, libraries, and assets.");
        t.put("download.settings.source.mirror", "Prefer mirror source");
        t.put("download.settings.source.official", "Prefer official source");
        t.put("download.settings.source.custom", "Import custom API");
        t.put("download.settings.customApi.placeholder", "e.g. https://bmclapi2.bangbang93.com");
        t.put("download.settings.concurrency", "Download concurrency");
        t.put("download.settings.concurrency.description", "Number of files downloaded simultaneously, range 1–256.");
        t.put("download.settings.concurrency.label", "Download concurrency");
        t.put("download.settings.concurrency.value", "Current concurrency: %d");
        t.put("download.settings.concurrency.accessible", "Download concurrency");

        // Settings navigation
        t.put("settings.section.game", "Game settings");
        t.put("settings.section.download", "Download settings");
        t.put("settings.section.appearance", "Appearance");

        // Game directory
        t.put("settings.game.location.title", "Game directory");
        t.put("settings.game.location.description", "Set the Minecraft game data directory. Changes apply only after saving.");
        t.put("settings.game.location.browse", "Browse");
        t.put("settings.game.location.save", "Save");
        t.put("settings.game.location.chooserTitle", "Choose game directory");
        t.put("settings.game.location.notSaved", "Not saved");
        t.put("settings.game.location.empty", "Game directory cannot be empty");
        t.put("settings.game.location.invalid", "Invalid game directory format");
        t.put("settings.game.location.checking", "Checking directory...");
        t.put("settings.game.location.missing", "Directory does not exist: %s");
        t.put("settings.game.location.saved", "Game directory saved");
        t.put("settings.game.location.checkFailed", "Failed to check directory: %s");
        t.put("settings.game.location.defaultName", "Default folder");

        // Memory
        t.put("settings.game.memory.title", "Memory");
        t.put("settings.game.memory.accessible", "Maximum memory");
        t.put("settings.game.memory.description", "Adjust the memory used when launching the game.");
        t.put("settings.game.memory.label", "Memory allocation");
        t.put("settings.game.memory.hint", "Drag the handle to adjust the game allocation; the gray bar shows used + game memory, and the light gray bar on the right is unused memory.");
        t.put("settings.game.memory.summary", "Used %d MB / Game %d MB / Available %d MB / Total %d MB");

        // Version isolation
        // JVM arguments
        t.put("settings.game.jvm.title", "JVM arguments");
        t.put("settings.game.jvm.description", "Add custom JVM arguments when launching the game. Memory allocation is still controlled by the slider above; do not change these unless you know what they do.");
        t.put("settings.game.jvm.label", "Extra arguments");
        t.put("settings.game.jvm.hint", "Separate arguments with spaces; quote values that contain spaces, for example -Dfoo=\"bar baz\". Supports placeholders such as ${game_directory} and ${library_directory}.");
        t.put("settings.game.jvm.placeholder", "-XX:+UseG1GC -Dexample=value");
        t.put("settings.game.jvm.save", "Save");
        t.put("settings.game.jvm.saved", "JVM arguments saved");
        t.put("settings.game.jvm.saveFailed", "Failed to save JVM arguments: %s");

        t.put("settings.game.isolation.title", "Version isolation");
        t.put("settings.game.isolation.full", "Full version isolation");
        t.put("settings.game.isolation.none", "No version isolation");

        // Game language
        t.put("settings.game.language.title", "Game language");
        t.put("settings.game.language.description", "Automatically set the game language to the launcher language when an instance is launched for the first time.");
        t.put("settings.game.language.enabled", "Auto switch");
        t.put("settings.game.language.disabled", "Off");
        t.put("settings.game.language.hint", "Only applies when the instance has no language configured yet; an existing language in options.txt is preserved. The custom Chinese locale maps to Simplified Chinese.");

        // Java
        t.put("settings.game.java.title", "Java");
        t.put("settings.game.java.description", "Choose the Java runtime used to launch the game. Automatic mode picks a Java that meets the game version requirements.");
        t.put("settings.game.java.auto", "Automatic");
        t.put("settings.game.java.manual", "Manual");
        t.put("settings.game.java.rescan", "Rescan");
        t.put("settings.game.java.add", "Add Java");
        t.put("settings.game.java.scanning", "Scanning for Java...");
        t.put("settings.game.java.scanningAll", "Scanning the system for Java...");
        t.put("settings.game.java.scanFailedPrompt", "Failed to scan for Java");
        t.put("settings.game.java.scanFailed", "Failed to scan for Java: %s");
        t.put("settings.game.java.noneFound", "No Java found");
        t.put("settings.game.java.select", "Select a Java");
        t.put("settings.game.java.autoSelected", "Automatic");
        t.put("settings.game.java.chooserTitle", "Choose Java executable");
        t.put("settings.game.java.checking", "Checking Java...");
        t.put("settings.game.java.addFailed", "Failed to add Java: %s");
        t.put("settings.game.java.autoHint", "Automatic mode selects a Java from the scan results that meets the current game version requirements.");
        t.put("settings.game.java.selectOrAdd", "Select a Java, or click \"Add Java\".");
        t.put("settings.game.java.unavailable", "This Java is currently unavailable: %s");
        t.put("settings.game.java.detail", "Version %s · %s · %s · %d-bit%s");
        t.put("settings.game.java.jdk", " · JDK");
        t.put("settings.game.java.jre", " · JRE");

        // Appearance
        t.put("settings.appearance.title", "Appearance");
        t.put("settings.appearance.description", "Adjust the launcher's appearance.");
        t.put("settings.appearance.themeHint", "Themes come from ~/.caml/themes; changes apply immediately");
        t.put("settings.appearance.theme", "Theme");
        t.put("settings.appearance.theme.accessible", "Theme");
        t.put("settings.appearance.language.title", "Language");
        t.put("settings.appearance.language.description", "Choose how the launcher interface language is selected.");
        t.put("settings.appearance.language.auto", "Automatic");
        t.put("settings.appearance.language.manual", "Manual");
        t.put("settings.appearance.language.label", "Interface language");
        t.put("settings.appearance.language.hint", "Automatic follows the system language; manual uses the language selected below.");
        t.put("settings.appearance.language.accessible", "Interface language");
        t.put("settings.appearance.languageFallback.title", "Language fallback");
        t.put("settings.appearance.languageFallback.description", "Choose which language supplies missing translations.");
        t.put("settings.appearance.languageFallback.system", "System language");
        t.put("settings.appearance.languageFallback.default", "Default language");
        t.put("settings.appearance.languageFallback.key", "Show raw keys");
        t.put("settings.appearance.languageFallback.custom", "Custom language");
        t.put("settings.appearance.languageFallback.hint", "System language uses only the detected system language; Default always uses English; Raw keys disables fallback; Custom uses only the selected language. Except for Default, missing text is shown as raw keys.");
        t.put("settings.appearance.languageFallback.accessible", "Language fallback");

        // Instance picker
        t.put("instances.picker.scanning", "Scanning game instances...");
        t.put("instances.picker.title", "Select game instance");
        t.put("instances.picker.noGameDirectory", "Game directory is not set");
        t.put("instances.picker.gameDirectory", "Game directory: %s");
        t.put("instances.picker.noGameDirectoryHint", "Game directory is not set; save it in settings first");
        t.put("instances.picker.missing", "Game directory does not exist: %s");
        t.put("instances.picker.empty", "No installed instances in the current game directory");
        t.put("instances.picker.count", "%d game instances");
        t.put("instances.picker.scanFailed", "Failed to scan game instances: %s");
        t.put("instances.manage.title", "Manage current instance");
        t.put("instances.manage.instance", "Instance: %s");
        t.put("instances.manage.folder", "Instance folder: %s");
        t.put("instances.manage.openFolder", "Open instance folder");
        t.put("instances.manage.openFolder.opening", "Opening instance folder...");
        t.put("instances.manage.openFolder.failed", "Failed to open instance folder: %s");
        t.put("instances.manage.noGameDirectory", "No game directory configured");
        t.put("instances.manage.noInstance", "No instance selected");
        t.put("instances.manage.mods.title", "Mods");
        t.put("instances.manage.mods.scanning", "Reading mod list...");
        t.put("instances.manage.mods.count", "%d mods");
        t.put("instances.manage.mods.empty", "This instance has no mods");
        t.put("instances.manage.mods.scanFailed", "Failed to read mod list: %s");
        t.put("instances.manage.mods.toggleFailed", "Failed to toggle mod state: %s");
        t.put("instances.manage.mods.update", "Update");
        t.put("instances.manage.mods.updating", "Updating %s...");
        t.put("instances.manage.mods.updateFailed", "Failed to update mod: %s");
        t.put("instances.manage.mods.enabled", "Enabled");
        t.put("instances.manage.mods.disabled", "Disabled");
        t.put("instances.manage.mods.pageTitle", "Manage mods");
        t.put("instances.manage.scanning", "Reading instance information...");
        t.put("instances.manage.scanFailed", "Failed to read instance information: %s");
        t.put("instances.manage.summary", "%d mods, %d resource packs");
        t.put("instances.manage.manageMods", "Manage mods");
        t.put("instances.manage.manageResourcePacks", "Manage resource packs");
        t.put("instances.manage.resourcePacks.pageTitle", "Manage resource packs");
        t.put("instances.manage.resourcePacks.scanning", "Reading resource pack list...");
        t.put("instances.manage.resourcePacks.count", "%d resource packs");
        t.put("instances.manage.resourcePacks.empty", "This instance has no resource packs");
        t.put("instances.manage.resourcePacks.scanFailed", "Failed to read resource pack list: %s");
        t.put("instances.manage.resourcePacks.toggleFailed", "Failed to toggle resource pack state: %s");
        t.put("instances.manage.resourcePacks.enabled", "Enabled");
        t.put("instances.manage.resourcePacks.disabled", "Disabled");
        t.put("instances.manage.resourcePacks.version", "Version: %s");

        // Mod downloads
        t.put("downloads.section.instances", "Game instances");
        t.put("downloads.section.content", "Game content");
        t.put("maps.nav", "Maps");
        t.put("maps.search.title", "Search maps");
        t.put("maps.search.nameHint", "Enter a map name");
        t.put("maps.search.loading", "Searching maps...");
        t.put("maps.search.empty", "No matching maps found");
        t.put("maps.search.failed", "Failed to load maps: %s");
        t.put("maps.list.meta", "Version: %s · Downloads %s · Updated %s");
        t.put("maps.detail.loading", "Loading map details...");
        t.put("operation.searchMaps", "Search maps %s");
        t.put("operation.fetchMapProject", "Fetch map project %s");
        t.put("operation.downloadMap", "Download map %s");
        t.put("mod.error.worldArchiveInvalid", "Invalid map archive: %s");
        t.put("mods.nav", "Mods");
        t.put("shaders.nav", "Shaders");
        t.put("shaders.search.title", "Search shaders");
        t.put("shaders.search.nameHint", "Enter a shader pack name");
        t.put("shaders.search.loading", "Searching shaders...");
        t.put("shaders.search.empty", "No matching shader packs found");
        t.put("shaders.search.failed", "Failed to load shader packs: %s");
        t.put("shaders.list.meta", "Versions: %s · Downloads %s · Updated %s");
        t.put("shaders.detail.loading", "Loading shader pack details...");
        t.put("resourcepacks.nav", "Resource packs");
        t.put("resourcepacks.search.title", "Search resource packs");
        t.put("resourcepacks.search.nameHint", "Enter a resource pack name");
        t.put("resourcepacks.search.loading", "Searching resource packs...");
        t.put("resourcepacks.search.empty", "No matching resource packs found");
        t.put("resourcepacks.search.failed", "Failed to load resource packs: %s");
        t.put("resourcepacks.list.meta", "Versions: %s · Downloads %s · Updated %s");
        t.put("resourcepacks.detail.loading", "Loading resource pack details...");
        t.put("mods.search.title", "Search mods");
        t.put("mods.search.name", "Name");
        t.put("mods.search.nameHint", "Enter a mod name");
        t.put("mods.search.source", "Source");
        t.put("mods.search.gameVersion", "Game version");
        t.put("mods.search.versionHint", "e.g. 1.20.1; leave empty for all");
        t.put("mods.search.loader", "Loader");
        t.put("mods.search.allSources", "All sources");
        t.put("mods.search.allLoaders", "All loaders");
        t.put("mods.search.button", "Search");
        t.put("mods.search.reset", "Reset filters");
        t.put("mods.search.loading", "Searching mods...");
        t.put("mods.search.empty", "No matching mods found");
        t.put("mods.search.count", "%d results");
        t.put("mods.search.failed", "Failed to load mods: %s");
        t.put("mods.page.previous", "Previous");
        t.put("mods.page.next", "Next");
        t.put("mods.page.info", "Page %d");
        t.put("mods.source.modrinth", "Modrinth");
        t.put("mods.source.curseforge", "CurseForge");
        t.put("mods.loader.fabric", "Fabric");
        t.put("mods.loader.forge", "Forge");
        t.put("mods.loader.neoforge", "NeoForge");
        t.put("mods.loader.quilt", "Quilt");
        t.put("mods.value.unknown", "Unknown");
        t.put("mods.list.meta", "Loaders: %s · Versions: %s · Downloads %s · Updated %s");
        t.put("mods.detail.loading", "Loading mod details...");
        t.put("mods.detail.count", "%d file versions");
        t.put("mods.detail.meta", "Downloads %s · Updated %s");
        t.put("mods.detail.versionFilter", "Game version");
        t.put("mods.detail.loaderFilter", "Loader");
        t.put("mods.detail.allVersions", "All versions");
        t.put("mods.detail.allLoaders", "All loaders");
        t.put("mods.detail.empty", "No versions match the current filters");
        t.put("mods.detail.versionMeta", "Published %s · Downloads %s · File %s");
        t.put("mods.detail.download", "Download");
        t.put("mods.detail.downloading", "Downloading %s...");
        t.put("mods.detail.downloaded", "Downloaded to: %s");
        t.put("mods.detail.noGameDirectory", "Set the game directory first");
        t.put("mods.detail.noInstance", "Select a game instance first");
        t.put("mods.detail.failed", "Operation failed: %s");
        t.put("mods.detail.dependencies", "Dependencies:");
        t.put("mods.detail.noDependencies", "No dependencies");
        t.put("mods.dependency.required", "Required");
        t.put("mods.dependency.optional", "Optional");
        t.put("mods.dependency.incompatible", "Incompatible");
        t.put("mods.dependency.embedded", "Embedded");
        t.put("mods.dependency.unknown", "Unknown");
        t.put("mod.error.curseforgeKeyMissing", "CurseForge API key is not configured. Set CURSEFORGE_API_KEY or -Dcaml.curseforge.apiKey.");
        t.put("mod.error.downloadUrlMissing", "No official download URL is available for this mod version: %s");
        t.put("mod.error.projectNotFound", "Mod project not found: %s");
        t.put("mod.error.iconUrlInvalid", "Invalid mod icon URL: %s");
        t.put("mod.error.iconEmpty", "Mod icon is empty: %s");

        // Background operation names
        t.put("operation.inspectGameDirectory", "Inspect game directory");
        t.put("operation.inspectInstance", "Read instance information");
        t.put("operation.openInstanceFolder", "Open instance folder");
        t.put("operation.loadInstanceModIcon", "Load mod icon");
        t.put("operation.setModDisabled", "Toggle mod state");
        t.put("operation.setResourcePackDisabled", "Toggle resource pack state");
        t.put("operation.checkModUpdates", "Check mod updates");
        t.put("operation.updateMod", "Update mod %s");
        t.put("operation.checkInstanceName", "Check instance name");
        t.put("operation.fetchVersionList", "Fetch official %s list");
        t.put("operation.installVanilla", "Install vanilla instance %s");
        t.put("operation.fetchFabricLoader", "Fetch Fabric Loader versions");
        t.put("operation.fetchFabricApi", "Fetch Fabric API versions");
        t.put("operation.installFabric", "Install Fabric instance %s");
        t.put("operation.fetchForge", "Fetch Forge versions");
        t.put("operation.fetchNeoForge", "Fetch NeoForge versions");
        t.put("operation.fetchOptiFine", "Fetch OptiFine versions");
        t.put("operation.installLoader", "Install %s instance %s");
        t.put("operation.scanJava", "Scan Java");
        t.put("operation.addManualJava", "Add manual Java");
        t.put("operation.saveJavaSelection", "Save Java selection");
        t.put("operation.saveMaxMemory", "Save max memory setting");
        t.put("operation.saveJvmArguments", "Save JVM arguments");
        t.put("operation.saveGameDirectory", "Save game directory");
        t.put("operation.saveWindowState", "Save window state");
        t.put("operation.saveVersionIsolation", "Save version isolation setting");
        t.put("operation.saveAutoGameLanguage", "Save automatic game language setting");
        t.put("operation.saveDownloadConcurrency", "Save download concurrency");
        t.put("operation.saveDownloadSource", "Save download source setting");
        t.put("operation.saveTheme", "Save theme selection");
        t.put("operation.saveLanguage", "Save language setting");
        t.put("operation.saveLanguageFallback", "Save language fallback setting");
        t.put("operation.searchMods", "Search mods: %s");
        t.put("operation.fetchModProject", "Fetch mod project: %s");
        t.put("operation.downloadMod", "Download mod: %s");
        t.put("operation.searchShaders", "Search shaders: %s");
        t.put("operation.fetchShaderProject", "Fetch shader project: %s");
        t.put("operation.downloadShader", "Download shader pack: %s");
        t.put("operation.searchResourcePacks", "Search resource packs: %s");
        t.put("operation.fetchResourcePackProject", "Fetch resource pack project: %s");
        t.put("operation.downloadResourcePack", "Download resource pack: %s");
        t.put("operation.loadModIcon", "Load mod icon");
        t.put("operation.saveLastInstance", "Save last launched instance");
        t.put("operation.launchGame", "Launch game %s");

        // Quilt loader
        t.put("download.description.quilt", "Quilt Loader %s");
        t.put("download.description.quiltWithApi", "Quilt Loader %s + Quilted Fabric API %s");
        t.put("download.setup.option.quilt", "Select Quilt version");
        t.put("download.setup.option.quiltApi", "Select Quilted Fabric API version");
        t.put("download.prompt.loading.quilt", "Loading Quilt versions...");
        t.put("download.prompt.quiltFirst", "Select a Quilt version first");
        t.put("download.prompt.select.quilt", "Select a Quilt version");
        t.put("download.prompt.select.quiltApi", "Select a Quilted Fabric API version");
        t.put("download.prompt.empty.quilt", "No Quilt versions available");
        t.put("download.prompt.empty.quiltApi", "No Quilted Fabric API versions available");
        t.put("download.prompt.error.quilt", "Failed to load Quilt versions");
        t.put("download.prompt.error.quiltApi", "Failed to load Quilted Fabric API versions");
        t.put("download.stage.quilt.config.fetch", "Fetching Quilt configuration");
        t.put("download.stage.quilt.loader.install", "Installing Quilt Loader");
        t.put("download.stage.quilt.api.download", "Downloading Quilted Fabric API");
        t.put("download.stage.quilt.verify", "Verifying Quilt installation");
        t.put("log.download.installed.quilt", "[Download] Installed Quilt instance %s (Loader %s)");
        t.put("operation.fetchQuiltLoader", "Fetch Quilt Loader versions");
        t.put("operation.fetchQuiltApi", "Fetch Quilted Fabric API versions");
        t.put("operation.installQuilt", "Install Quilt instance %s");
    }
}
