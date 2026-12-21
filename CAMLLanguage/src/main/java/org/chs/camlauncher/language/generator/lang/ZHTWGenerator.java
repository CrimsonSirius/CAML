package org.chs.camlauncher.language.generator.lang;

import org.chs.camlauncher.language.generator.LanguageTranslationGenerator;
import org.chs.camlauncher.language.generator.TraditionalAccountTexts;
import org.chs.camlauncher.language.generator.TraditionalWorkspaceTexts;
import org.chs.camlauncher.language.generator.TranslationTable;

/**
 * 繁體中文翻譯。
 */
public final class ZHTWGenerator extends LanguageTranslationGenerator {
    @Override
    protected String locale() {
        return "zh_tw";
    }

    @Override
    protected void populateSharedDefaults(TranslationTable translations) {
        TraditionalAccountTexts.populate(translations);
        TraditionalWorkspaceTexts.populate(translations);
        super.populateSharedDefaults(translations);
    }

    @Override
    protected void populate(TranslationTable t) {
        // 通用
        t.put("common.back", "返回");
        t.put("common.cancel", "取消");
        t.put("common.retry", "重試");
        t.put("common.browse", "瀏覽");
        t.put("common.save", "儲存");
        t.put("common.copy", "複製命令");
        t.put("common.copied", "已複製");

        // 頂端導覽與底欄
        t.put("nav.home", "首頁");
        t.put("nav.downloads", "下載");
        t.put("nav.tasks", "任務");
        t.put("nav.instances", "實例");
        t.put("nav.settings", "設定");
        t.put("window.minimize", "最小化");
        t.put("window.maximize", "最大化");
        t.put("window.restore", "還原");
        t.put("window.close", "關閉");
        t.put("footer.status", "CAML %s · 後端%s · 資料目錄: %s");
        t.put("footer.backend.ready", "已就緒");
        t.put("footer.backend.notReady", "未就緒");

        // 任務中心
        t.put("tasks.title", "任務");
        t.put("tasks.subtitle", "下載與安裝任務");
        t.put("tasks.empty", "暫無任務");
        t.put("tasks.back", "返回任務列表");
        t.put("tasks.open", "開啟任務 %s · %s");
        t.put("tasks.status.queued", "排隊中");
        t.put("tasks.status.running", "進行中");
        t.put("tasks.status.cancelling", "正在取消");
        t.put("tasks.status.completed", "已完成");
        t.put("tasks.status.failed", "失敗");
        t.put("tasks.status.cancelled", "已取消");

        // 首頁啟動表單
        t.put("home.username", "離線使用者名稱");
        t.put("home.launch", "啟動遊戲");
        t.put("home.launching", "啟動中...");
        t.put("home.running", "遊戲執行中");
        t.put("home.launchFailedTitle", "遊戲啟動失敗");
        t.put("home.browseInstances", "瀏覽遊戲實例");
        t.put("home.manageInstances", "管理目前實例");
        t.put("home.instance.current", "目前實例：%s");
        t.put("home.instance.current.none", "目前實例：未選擇");
        t.put("home.gameDirectory.none", "遊戲位置：未設定");
        t.put("home.gameDirectory.missing", "遊戲位置：目錄不存在 · %s");
        t.put("home.gameDirectory.value", "遊戲位置：%s");
        t.put("home.saveLocation.none", "存檔位置：未設定");
        t.put("home.saveLocation.fixDirectory", "存檔位置：請先修復遊戲位置");
        t.put("home.saveLocation.selectInstance", "存檔位置：請先選擇遊戲實例");
        t.put("home.saveLocation.value", "存檔位置：%s");
        t.put("home.saveLocation.isolated", "（完全版本隔離）");
        t.put("home.error.inspectDirectory", "檢查遊戲目錄失敗：%s");
        t.put("home.error.noGameDirectory", "請先在設定中儲存遊戲位置");
        t.put("home.error.missingGameDirectory", "遊戲位置不存在，請至設定中儲存有效目錄");
        t.put("home.error.noInstance", "請先瀏覽並選擇遊戲實例");
        t.put("home.error.noUsername", "請填寫離線使用者名稱");

        // 日誌面板
        t.put("log.title", "執行日誌");
        t.put("log.subtitle", "下載進度與遊戲程序輸出");
        t.put("log.accessible", "執行日誌");
        t.put("log.download.installed.vanilla", "[下載] 已安裝實例 %s（原版 %s）");
        t.put("log.download.installed.fabric", "[下載] 已安裝 Fabric 實例 %s（Loader %s）");
        t.put("log.download.installed.loader", "[下載] 已安裝 %s 實例 %s");
        t.put("log.download.progress", "[下載] %s (%d/%d)");
        t.put("log.download.progressNoTotal", "[下載] %s (%d)");
        t.put("log.gameProcess.exit", "遊戲程序已結束，代碼: %d");
        t.put("log.gameProcess.exitError", "遊戲程序異常結束，代碼: %d");
        t.put("log.gameProcess.exit.normal", "遊戲程序已正常結束，代碼: %d");
        t.put("log.gameProcess.exit.userStopped", "遊戲已被使用者停止，代碼: %d");
        t.put("log.gameProcess.exit.jvmStartFailed", "遊戲啟動失敗：JVM 初始化失敗，代碼: %d");
        t.put("log.gameProcess.exit.crashed", "遊戲崩潰，代碼: %d");
        t.put("log.gameProcess.exit.permission", "遊戲因權限錯誤結束，代碼: %d");
        t.put("log.gameProcess.exit.unknown", "遊戲程序異常結束（原因未知），代碼: %d");
        t.put("crash.analysis.finding", "[崩潰分析] %s");
        t.put("crash.exit.title", "遊戲異常結束");
        t.put("crash.exit.instance", "實例：%s");
        t.put("crash.exit.analysisTitle", "崩潰分析");
        t.put("crash.exit.openLogs", "開啟遊戲日誌");
        t.put("crash.exit.openCrashReports", "開啟崩潰報告目錄");
        t.put("crash.exit.openLauncherLog", "開啟啟動器日誌");
        t.put("crash.exit.noFindings", "未辨識出已知原因。");
        t.put("crash.exit.openLogsFailed", "無法開啟遊戲日誌：%s");
        t.put("crash.exit.openCrashReportsFailed", "無法開啟崩潰報告目錄：%s");
        t.put("crash.exit.openLauncherLogFailed", "無法開啟啟動器日誌：%s");
        t.put("crash.rule.outOfMemory", "可能原因：遊戲記憶體不足。");
        t.put("crash.rule.javaIncompatible", "可能原因：Java 版本與遊戲或 Mod 不相容。");
        t.put("crash.rule.jvmStartFailed", "可能原因：JVM 初始化或主類別載入失敗。");
        t.put("crash.rule.modMissing", "可能原因：缺少必要的前置 Mod 或依賴。");
        t.put("crash.rule.modConflict", "可能原因：Mod 重複或衝突。");
        t.put("crash.rule.loaderError", "可能原因：Mod 載入器或 Mixin 初始化失敗。");
        t.put("crash.rule.graphics", "可能原因：OpenGL 驅動或圖形初始化錯誤。");
        t.put("crash.rule.nativeCrash", "遊戲程序被作業系統終止，或發生了原生崩潰。");
        t.put("crash.rule.permission", "可能原因：遊戲無法存取所需檔案或目錄（權限錯誤）。");
        t.put("crash.rule.path", "可能原因：遊戲路徑無效或不存在。");
        t.put("crash.rule.crashReport", "已產生 Minecraft 崩潰報告，請查看 crash-reports 目錄。");
        t.put("crash.rule.unknown", "現有日誌無法判定已知原因。");
        t.put("operation.openInstanceLogsFolder", "開啟實例日誌資料夾");
        t.put("operation.openInstanceCrashReportsFolder", "開啟崩潰報告目錄");
        t.put("operation.openLauncherLog", "開啟啟動器日誌");
        t.put("log.error.operationFailed", "[%s] 失敗: %s");
        t.put("crash.window.title", "CAML 發生問題");
        t.put("crash.window.intro.runtime",
                "啟動器發生未處理的錯誤。可以關閉此視窗繼續使用，但相關操作可能沒有完成。");
        t.put("crash.window.intro.startup",
                "啟動器啟動失敗，無法繼續執行。請查看下方的詳細資訊，或退出啟動器後重試。");
        t.put("crash.window.detailsTitle", "錯誤詳情");
        t.put("crash.window.copy", "複製詳情");
        t.put("crash.window.quit", "退出啟動器");
        t.put("crash.window.logPath", "日誌檔案：%s");

        // 啟動狀態
        t.put("status.starting", "正在啟動 %s...");
        t.put("status.started", "啟動指令已送出");
        t.put("status.launchFailed", "啟動失敗！");
        t.put("status.launchFailedDetail", "啟動失敗：%s");
        t.put("error.unknown", "發生未知錯誤，請查看日誌。");
        t.put("download.error.failed", "無法下載 %s（已嘗試 %s 次，最後位址: %s）");
        t.put("network.requestFailed", "無法請求 %s（最後位址: %s）");
        t.put("network.timeout", "請求逾時（%s ms）：%s");
        t.put("network.httpError", "HTTP %s：%s");
        t.put("network.responseInvalid", "無法解析回應：%s");
        t.put("network.redirectLocationMissing", "重新導向缺少 Location：%s");
        t.put("network.tooManyRedirects", "重新導向次數過多：%s");
        t.put("network.noSource", "沒有可用的下載來源：%s");
        t.put("metadata.manifestEmpty", "版本清單為空");
        t.put("metadata.versionJsonEmpty", "版本 JSON 為空");
        t.put("metadata.versionJsonHashMismatch", "版本 JSON SHA-1 驗證失敗：%s");
        t.put("metadata.versionJsonSha1Missing", "版本 JSON 缺少 SHA-1：%s");
        t.put("launch.permissionDenied", "沒有權限執行 Java 或存取遊戲目錄，請檢查檔案權限。");
        t.put("launch.executableNotFound", "找不到 Java 執行檔，請重新選擇 Java。");
        t.put("launch.commandTooLong", "啟動命令過長，請縮短遊戲路徑或減少類別路徑。");
        t.put("launch.commandTooLongAfterFallback", "啟動命令過長，已嘗試參數檔案與 manifest 備援，但仍無法啟動。請縮短遊戲路徑或減少類別路徑。");
        t.put("launch.placeholderUnresolved", "啟動參數包含無法替換的佔位符：${%s}");
        t.put("loader.installer.unverified.title", "安裝器無法驗證");
        t.put("loader.installer.unverified.message",
                "無法取得 %s 安裝器的可信雜湊。繼續將執行來自 %s 的第三方程式碼。");
        t.put("loader.installer.unverified.stop", "停止安裝");
        t.put("loader.installer.unverified.continue", "繼續安裝");
        t.put("loader.installer.unverifiedRejected",
                "因安裝器無法驗證，已停止 %s 安裝");
        t.put("launch.processStartFailed", "啟動遊戲程序失敗，請查看日誌了解詳情。");
        t.put("launch.manualJavaNotConfigured", "已啟用手動 Java 選擇，但沒有選擇 Java 路徑。");
        t.put("launch.manualJavaUnavailable", "手動選擇的 Java 無法使用：%s");
        t.put("launch.javaRequirementNotFound", "找不到符合版本需求的 Java %s，請安裝或選擇 Java。");
        t.put("launch.warning.xrandr.title", "缺少 xrandr");
        t.put("launch.warning.xrandr.message", "目前實例使用 LWJGL 2，但系統中找不到 xrandr。遊戲仍會繼續啟動，但可能在初始化顯示模式時結束。安裝 xrandr 後重新啟動遊戲即可。");
        t.put("launch.warning.xrandr.commands", "Arch Linux：sudo pacman -S xorg-xrandr\nDebian/Ubuntu：sudo apt install x11-xserver-utils\nFedora/RHEL：sudo dnf install xrandr");
        t.put("launch.warning.java.title", "Java 版本可能不相容");
        t.put("launch.warning.java.message", "此遊戲需要 Java %s，目前選擇的是 Java %s。強制啟動可能導致遊戲崩潰。");
        t.put("launch.warning.java.stop", "停止");
        t.put("launch.warning.java.force", "強制啟動");
        t.put("launch.warning.java.forceInstall", "強制安裝");
        t.put("launch.javaAdvice.minimum", "建議使用 Java %s 或更新版本。");
        t.put("launch.javaAdvice.maximum", "建議使用 Java %s 或更舊版本。");
        t.put("launch.javaAdvice.modded", "此版本的 Forge/NeoForge 通常建議使用 Java %s。");
        t.put("launch.javaAdvice.newer", "建議使用 Java %s；更新版本可能不穩定。");
        t.put("launch.javaAdvice.launchWrapper", "舊版 LaunchWrapper 實例通常建議使用 Java 8。");
        t.put("launch.javaAdvice.linuxLegacy", "Linux x86_64 舊版本通常建議使用 Java 8。");
        t.put("common.reset", "恢復預設");
        t.put("common.clear", "清除");
        t.put("operation.saveArchiveExtractionLimits", "儲存解壓限制");
        t.put("download.settings.archive.title", "解壓限制");
        t.put("download.settings.archive.description", "套用於整合包和地圖解壓過程。");
        t.put("download.settings.archive.entries", "壓縮包條目上限");
        t.put("download.settings.archive.entrySize", "單一條目大小限制（MiB）");
        t.put("download.settings.archive.totalSize", "單次解壓大小限制（MiB）");
        t.put("download.settings.archive.saved", "解壓限制已儲存。");
        t.put("download.settings.archive.invalid", "請輸入有效限制，單次解壓大小不能小於單一條目限制。");

        // 下載版本類別與來源
        t.put("download.category.release", "正式版");
        t.put("download.category.snapshot", "快照版");
        t.put("download.category.old", "遠古版");
        t.put("download.category.unknown", "未知版本");
        t.put("download.source.mirror", "鏡像來源");
        t.put("download.source.official", "官方來源");
        t.put("download.source.custom", "自訂來源");

        // 版本清單
        t.put("download.versions.loading", "正在從%1$s取得%2$s清單...");
        t.put("download.versions.empty", "下載來源沒有回傳可下載的%s");
        t.put("download.versions.count", "共 %d 個%s，依發布時間由新到舊排列");
        t.put("download.versions.error", "取得%s清單失敗：%s");
        t.put("download.versions.accessible", "%s，%s");

        // 下載內容描述
        t.put("download.description.optifine", "Forge %s + OptiFine %s");
        t.put("download.description.optifineStandalone", "OptiFine %s");
        t.put("download.description.forge", "Forge %s");
        t.put("download.description.fabric", "Fabric Loader %s");
        t.put("download.description.fabricWithApi", "Fabric Loader %s + Fabric API %s");
        t.put("download.description.neoforge", "NeoForge %s");
        t.put("download.description.vanilla", "Minecraft %s");

        // 下載設定頁
        t.put("download.setup.status.idle", "未選擇載入器時下載原版遊戲。");
        t.put("download.setup.instanceName", "實例名稱");
        t.put("download.setup.download", "下載實例");
        t.put("download.setup.option.versionInfo", "版本資訊");
        t.put("download.setup.option.forge", "選擇 Forge 版本");
        t.put("download.setup.option.optifine", "選擇 OptiFine 版本");
        t.put("download.setup.option.fabric", "選擇 Fabric 版本");
        t.put("download.setup.option.fabricApi", "選擇 Fabric API 版本");
        t.put("download.setup.option.neoforge", "選擇 NeoForge 版本");
        t.put("download.setup.versionInfo", "Minecraft %s · %s");
        t.put("download.setup.versionInfoWithDate", "Minecraft %s · %s · %s");
        t.put("download.setup.optifineSwitched", "Forge 與 OptiFine 不相容，已自動切換 Forge %s");
        t.put("download.setup.optifineIncompatibleForge", "目前 Forge 與 OptiFine 不相容");
        t.put("download.setup.noCompatibleOptiFine", "沒有相容於目前 Forge 的 OptiFine 版本");
        t.put("download.setup.optifineForgeConflict", "Forge %s 與 OptiFine %s 不相容，請選擇 Forge %s 或更早版本。");
        t.put("download.setup.nameEmpty", "實例名稱不能為空");
        t.put("download.setup.nameDotSegments", "實例名稱不能是 . 或 ..");
        t.put("download.setup.nameTrailing", "實例名稱不能以點或空格結尾");
        t.put("download.setup.selectionExpired", "下載來源已更新，請重新選擇載入器。");
        t.put("download.setup.nameIllegalCharacter", "實例名稱包含非法字元: %s");
        t.put("download.setup.nameExists", "實例名稱已存在：%s，請換一個名稱。");
        t.put("download.setup.noGameDirectory", "尚未設定遊戲位置");
        t.put("download.setup.checkingName", "正在檢查實例名稱...");
        t.put("download.setup.nameSameAsLoader", "安裝載入器時實例名稱不能與遊戲版本號相同");
        t.put("download.setup.nameAvailable", "實例名稱可用");
        t.put("download.setup.checkNameFailed", "檢查實例名稱失敗：%s");
        t.put("download.setup.nameNotChecked", "實例名稱尚未通過檢查，請稍後再試。");
        t.put("download.setup.noGameDirectoryLong", "尚未設定遊戲位置，請先至設定中儲存遊戲位置。");
        t.put("download.setup.optifineRequiresForge", "OptiFine 只能與 Forge 一起安裝。");
        t.put("download.setup.optifineModConflict", "共用 mods 目錄中存在衝突的 OptiFine 檔案：%s。請先處理該檔案後再安裝。");

        // 載入器下拉選單提示
        t.put("download.prompt.loading.fabric", "正在取得 Fabric 版本...");
        t.put("download.prompt.loading.forge", "正在取得 Forge 版本...");
        t.put("download.prompt.loading.neoforge", "正在取得 NeoForge 版本...");
        t.put("download.prompt.fabricFirst", "請先選擇 Fabric 版本");
        t.put("download.prompt.forgeFirst", "請先選擇 Forge 版本");
        t.put("download.prompt.fabricApiFirst", "請先選擇 Fabric 版本");
        t.put("download.prompt.select.fabric", "請選擇 Fabric 版本");
        t.put("download.prompt.select.forge", "請選擇 Forge 版本");
        t.put("download.prompt.select.neoforge", "請選擇 NeoForge 版本");
        t.put("download.prompt.select.optifine", "請選擇 OptiFine 版本");
        t.put("download.prompt.select.fabricApi", "請選擇 Fabric API 版本");
        t.put("download.prompt.empty.fabric", "沒有可用的 Fabric 版本");
        t.put("download.prompt.empty.fabricApi", "沒有可用的 Fabric API 版本");
        t.put("download.prompt.empty.forge", "沒有可用的 Forge 版本");
        t.put("download.prompt.empty.neoforge", "沒有可用的 NeoForge 版本");
        t.put("download.prompt.empty.optifine", "沒有可用的 OptiFine 版本");
        t.put("download.prompt.error.fabric", "取得 Fabric 版本失敗");
        t.put("download.prompt.error.fabricApi", "取得 Fabric API 版本失敗");
        t.put("download.prompt.error.forge", "取得 Forge 版本失敗");
        t.put("download.prompt.error.neoforge", "取得 NeoForge 版本失敗");
        t.put("download.prompt.error.optifine", "取得 OptiFine 版本失敗");

        // 下載進度頁
        t.put("download.progress.title", "正在下載 %s");
        t.put("download.progress.subtitle", "%s · Minecraft %s");
        t.put("download.progress.back", "返回下載清單");
        t.put("download.progress.speed", "網路速度");
        t.put("download.progress.speedValue", "0 B/s");
        t.put("download.progress.progress", "下載進度");
        t.put("download.progress.preparing", "準備下載");
        t.put("download.progress.waiting", "等待下載工作...");
        t.put("download.progress.completed", "下載完成");
        t.put("download.progress.completedTotal", "下載已完成");
        t.put("download.progress.total", "累計 %s");
        t.put("download.progress.totalWithMax", "累計 %s / %s");
        t.put("download.progress.failed", "下載失敗：%s");
        t.put("download.progress.currentFile", "目前檔案：%s");
        t.put("download.progress.currentFileWithBytes", "目前檔案：%s · %s / %s");
        t.put("download.progress.finishedHint", "實例已安裝完成，可以返回清單。");
        t.put("download.progress.failedHint", "下載已停止，請返回清單後重試。");
        t.put("download.progress.queuedHint", "等待前面的任務完成");
        t.put("download.progress.cancellingHint", "正在停止下載並清理暫存檔案");
        t.put("download.progress.cancelledHint", "下載已取消");
        t.put("download.progress.bytesDetail", "%.1f%% · %s / %s · 檔案 %d / %d");
        t.put("download.progress.filesDetail", "檔案 %d / %d");
        t.put("download.progress.planning", "正在準備下載計畫...");

        // 下載階段
        t.put("download.stage.preparing", "準備下載");
        t.put("download.stage.completed", "完成");
        t.put("download.stage.failed", "下載失敗");
        t.put("download.stage.unknownError", "未知錯誤");
        t.put("download.stage.version.fetch", "取得版本資訊");
        t.put("download.stage.version.checkLocal", "檢查本機版本");
        t.put("download.stage.version.downloadFiles", "下載遊戲檔案與依賴函式庫");
        t.put("download.stage.version.downloadAssets", "下載資源檔案");
        t.put("download.stage.version.writeJson", "寫入版本資訊");
        t.put("download.stage.loader.installer.prepare", "準備 %s 安裝器");
        t.put("download.stage.loader.installer.download", "下載 %s 安裝器");
        t.put("download.stage.loader.installer.run", "執行 %s 安裝器");
        t.put("download.stage.loader.libraries.download", "下載 %s 依賴函式庫");
        t.put("download.stage.loader.files.merge", "合併 %s 檔案");
        t.put("download.stage.loader.verify", "驗證 %s 安裝結果");
        t.put("download.stage.fabric.config.fetch", "取得 Fabric 設定");
        t.put("download.stage.fabric.loader.install", "安裝 Fabric Loader");
        t.put("download.stage.fabric.api.download", "下載 Fabric API");
        t.put("download.stage.fabric.verify", "驗證 Fabric 安裝結果");
        t.put("download.stage.optifine.installer.download", "下載 OptiFine 安裝器");
        t.put("download.stage.optifine.installer.run", "執行 OptiFine 安裝器");
        t.put("download.stage.optifine.files.merge", "合併 OptiFine 檔案");

        // 下載設定
        t.put("download.settings.source", "下載來源");
        t.put("download.settings.source.description", "選擇版本、函式庫與資源使用的優先下載位址。");
        t.put("download.settings.source.mirror", "盡可能使用鏡像來源");
        t.put("download.settings.source.official", "盡可能使用官方來源");
        t.put("download.settings.source.custom", "匯入自訂 API");
        t.put("download.settings.customApi.placeholder", "例如 https://bmclapi2.bangbang93.com");
        t.put("download.settings.concurrency", "設定下載並行數");
        t.put("download.settings.concurrency.description", "同時下載的檔案數量，範圍 1–256。");
        t.put("download.settings.concurrency.label", "下載並行數");
        t.put("download.settings.concurrency.value", "目前並行數：%d");
        t.put("download.settings.concurrency.accessible", "下載並行數");

        // 設定頁導覽
        t.put("settings.section.game", "遊戲設定");
        t.put("settings.section.java", "Java 管理");
        t.put("settings.section.download", "下載設定");
        t.put("settings.section.appearance", "外觀");
        t.put("settings.section.launcher", "啟動器");

        // 關於
        t.put("settings.section.about", "關於");
        t.put("settings.about.application.title", "啟動器");
        t.put("settings.about.version", "版本");
        t.put("settings.about.backend", "後端");
        t.put("settings.about.license", "授權條款");
        t.put("settings.about.system.title", "系統");
        t.put("settings.about.os", "作業系統");
        t.put("settings.about.osVersion", "系統版本");
        t.put("settings.about.kernelVersion", "核心版本");
        t.put("settings.about.architecture", "系統架構");
        t.put("settings.about.runtime.title", "啟動器執行環境");
        t.put("settings.about.javaVersion", "Java 版本");
        t.put("settings.about.javaVendor", "Java 供應商");
        t.put("settings.about.device.title", "裝置資訊");
        t.put("settings.about.cpu", "CPU");
        t.put("settings.about.gpu", "GPU");
        t.put("settings.about.npu", "NPU");
        t.put("settings.about.memory", "執行記憶體");
        t.put("settings.about.notDetected", "未偵測到");
        t.put("settings.about.directories.title", "目錄");
        t.put("settings.about.dataDirectory", "資料目錄");
        t.put("settings.about.gameDirectory", "遊戲目錄");
        t.put("settings.about.project.title", "專案");
        t.put("settings.about.projectName", "名稱");
        t.put("settings.about.copyright", "版權");
        t.put("settings.about.dependencies.title", "專案依賴");
        t.put("settings.about.dependency.author", "作者：%s");
        t.put("settings.about.dependency.license", "授權條款：%s");
        t.put("settings.about.unknown", "未知");

        // Java 管理
        t.put("settings.javaManagement.count", "共 %d 個 Java 執行環境");
        t.put("settings.javaManagement.empty", "未發現 Java 執行環境");
        t.put("settings.javaManagement.manual", "手動新增");
        t.put("settings.javaManagement.unavailable", "不可用");
        t.put("settings.javaManagement.meta", "%s · %d 位%s");
        t.put("settings.javaManagement.openFolder", "開啟所在資料夾");
        t.put("settings.javaManagement.openFolder.opening", "正在開啟資料夾...");
        t.put("settings.javaManagement.openFolder.failed", "開啟 Java 資料夾失敗：%s");
        t.put("settings.javaManagement.enabled", "已啟用");
        t.put("settings.javaManagement.disabled", "已停用");
        t.put("settings.javaManagement.toggleFailed", "更新 Java 狀態失敗：%s");
        t.put("settings.javaManagement.download", "下載 Java");
        t.put("settings.javaManagement.distribution", "發行版");
        t.put("settings.javaManagement.packageType", "套件類型");
        t.put("settings.javaManagement.version", "版本");
        t.put("settings.javaManagement.downloadAndInstall", "下載並安裝");
        t.put("settings.javaManagement.loadingVersions", "正在取得 Java 版本...");
        t.put("settings.javaManagement.emptyVersions", "沒有可下載的 Java 版本");
        t.put("settings.javaManagement.versionCount", "共 %d 個版本");
        t.put("settings.javaManagement.loadVersionsFailed", "取得 Java 版本失敗：%s");
        t.put("settings.javaManagement.downloading", "正在下載 Java...");
        t.put("settings.javaManagement.downloadingProgress", "正在下載 Java... %d%%");
        t.put("settings.javaManagement.installed", "已安裝 Java：%s");
        t.put("settings.javaManagement.installFailed", "安裝 Java 失敗：%s");
        t.put("settings.javaManagement.linuxHint",
                "Linux 上建議使用發行版套件管理員（如 apt、dnf 或 pacman）安裝 JDK 或 JRE，"
                        + "不建議使用 CAML 託管 Java。");
        t.put("operation.openJavaFolder", "開啟 Java 資料夾");
        t.put("operation.setJavaDisabled", "更新 Java 停用狀態");
        t.put("operation.fetchJavaDownloadList", "取得 Java 下載清單：%s");
        t.put("operation.downloadJava", "下載並安裝 Java %s");
        t.put("common.close", "關閉");

        // 遊戲位置
        t.put("settings.game.location.title", "遊戲位置");
        t.put("settings.game.location.description", "設定 Minecraft 遊戲資料目錄。手動輸入後必須點擊儲存才會生效。");
        t.put("settings.game.location.browse", "瀏覽");
        t.put("settings.game.location.save", "儲存");
        t.put("settings.game.location.chooserTitle", "選擇遊戲位置");
        t.put("settings.game.location.notSaved", "尚未儲存");
        t.put("settings.game.location.empty", "遊戲位置不能為空");
        t.put("settings.game.location.invalid", "遊戲位置格式無效");
        t.put("settings.game.location.checking", "正在檢查目錄...");
        t.put("settings.game.location.missing", "目錄不存在：%s");
        t.put("settings.game.location.saved", "遊戲位置已儲存");
        t.put("settings.game.location.checkFailed", "檢查目錄失敗：%s");
        t.put("settings.game.location.defaultName", "預設資料夾");
        t.put("operation.addGameLocation", "新增遊戲位置");
        t.put("settings.game.location.add", "新增資料夾");
        t.put("settings.game.location.addTitle", "新增遊戲位置");
        t.put("settings.game.location.addDescription",
                "輸入顯示名稱，然後選擇遊戲資料夾。新增後會立即切換到此位置。");
        t.put("settings.game.location.displayName", "顯示名稱");
        t.put("settings.game.location.displayNamePrompt", "留空時使用資料夾名稱");
        t.put("settings.game.location.folder", "遊戲資料夾");
        t.put("settings.game.location.chooseFolder", "選擇資料夾");
        t.put("settings.game.location.notSelected", "尚未選擇資料夾");
        t.put("settings.game.location.alreadyExists", "該遊戲位置已存在");
        t.put("settings.game.location.addConfirm", "新增");
        t.put("settings.game.location.addFailed", "新增遊戲位置失敗：%s");

        // 記憶體
        t.put("settings.game.memory.title", "記憶體");
        t.put("settings.game.memory.accessible", "最大記憶體");
        t.put("settings.game.memory.description", "調整遊戲啟動時使用的記憶體。");
        t.put("settings.game.memory.label", "記憶體分配");
        t.put("settings.game.memory.hint", "拖曳小球調整遊戲分配；灰色條為已使用 + 遊戲分配，右側淡灰為未使用記憶體。");
        t.put("settings.game.memory.summary", "已使用 %d MB / 遊戲 %d MB / 可用 %d MB / 總記憶體 %d MB");

        // 版本隔離
        // JVM 參數
        t.put("settings.game.jvm.title", "JVM 參數");
        t.put("settings.game.jvm.description", "啟動遊戲時追加自訂 JVM 參數。記憶體分配仍由上方滑桿管理；除非明確知道參數用途，否則不要修改。");
        t.put("settings.game.jvm.label", "額外參數");
        t.put("settings.game.jvm.hint", "參數以空格分隔；含空格的值請用雙引號包住，例如 -Dfoo=\"bar baz\"。支援 ${game_directory}、${library_directory} 等佔位符。");
        t.put("settings.game.jvm.placeholder", "-XX:+UseG1GC -Dexample=value");
        t.put("settings.game.jvm.save", "儲存");
        t.put("settings.game.jvm.saved", "JVM 參數已儲存");
        t.put("settings.game.jvm.saveFailed", "儲存 JVM 參數失敗：%s");

        t.put("settings.game.isolation.title", "版本隔離");
        t.put("settings.game.isolation.full", "完全版本隔離");
        t.put("settings.game.isolation.none", "不進行版本隔離");

        // 遊戲語言
        t.put("settings.game.language.title", "遊戲語言");
        t.put("settings.game.language.description", "首次啟動新實例時，自動把遊戲語言設定為啟動器目前語言。");
        t.put("settings.game.language.enabled", "自動切換");
        t.put("settings.game.language.disabled", "關閉");
        t.put("settings.game.language.hint", "僅在實例尚未設定語言時生效；已經設定過語言的 options.txt 不會被覆寫。地道中國話映射為簡體中文。");

        // Java
        t.put("settings.game.java.title", "Java");
        t.put("settings.game.java.description", "選擇遊戲啟動時使用的 Java 執行環境。自動選擇會依遊戲版本需求挑選可用的 Java。");
        t.put("settings.game.java.auto", "自動選擇");
        t.put("settings.game.java.manual", "手動選擇");
        t.put("settings.game.java.rescan", "重新掃描");
        t.put("settings.game.java.add", "新增 Java");
        t.put("settings.game.java.scanning", "正在掃描 Java...");
        t.put("settings.game.java.scanningAll", "正在掃描全系統 Java...");
        t.put("settings.game.java.scanFailedPrompt", "掃描 Java 失敗");
        t.put("settings.game.java.scanFailed", "掃描 Java 失敗：%s");
        t.put("settings.game.java.noneFound", "找不到 Java");
        t.put("settings.game.java.select", "請選擇 Java");
        t.put("settings.game.java.autoSelected", "自動選擇");
        t.put("settings.game.java.chooserTitle", "選擇 Java 執行檔");
        t.put("settings.game.java.checking", "正在檢查 Java...");
        t.put("settings.game.java.addFailed", "新增 Java 失敗：%s");
        t.put("settings.game.java.autoHint", "自動選擇會從掃描結果中挑選符合目前遊戲版本需求的 Java。");
        t.put("settings.game.java.selectOrAdd", "請選擇一個 Java，或點擊「新增 Java」。");
        t.put("settings.game.java.unavailable", "該 Java 目前無法使用：%s");
        t.put("settings.game.java.detail", "版本 %s · %s · %s · %d 位元%s");
        t.put("settings.game.java.jdk", " · JDK");
        t.put("settings.game.java.jre", " · JRE");

        // 外觀
        t.put("settings.appearance.title", "外觀");
        t.put("settings.appearance.description", "調整啟動器本身的外觀。");
        t.put("settings.appearance.themeHint", "主題來自 ~/.caml/themes，切換後立即生效");
        t.put("settings.appearance.theme", "主題");
        t.put("settings.appearance.theme.accessible", "主題");
        t.put("settings.appearance.language.title", "語言");
        t.put("settings.appearance.language.description", "選擇啟動器介面語言的顯示方式。");
        t.put("settings.appearance.language.auto", "自動");
        t.put("settings.appearance.language.manual", "手動");
        t.put("settings.appearance.language.label", "介面語言");
        t.put("settings.appearance.language.hint", "自動模式跟隨系統語言；手動模式使用下方選擇的語言。");
        t.put("settings.appearance.language.accessible", "介面語言");
        t.put("settings.appearance.languageFallback.title", "語言備援");
        t.put("settings.appearance.languageFallback.description", "設定翻譯缺少時使用哪種語言補齊。");
        t.put("settings.appearance.languageFallback.system", "系統語言");
        t.put("settings.appearance.languageFallback.default", "預設語言");
        t.put("settings.appearance.languageFallback.key", "顯示原始鍵值");
        t.put("settings.appearance.languageFallback.custom", "自訂語言");
        t.put("settings.appearance.languageFallback.hint", "系統語言備援僅使用系統偵測語言；預設語言固定使用英語；原始鍵值不備援；自訂語言僅使用下方選擇的語言。除預設語言外，缺少的內容都會顯示原始鍵值。");
        t.put("settings.appearance.languageFallback.accessible", "語言備援");

        // 啟動器
        t.put("settings.launcher.update.title", "更新");
        t.put("settings.launcher.updateMode.title", "檢查更新模式");
        t.put("settings.launcher.update.check", "檢查更新");
        t.put("settings.launcher.update.website", "跳轉到官網");
        t.put("settings.launcher.update.checking", "正在檢查...");
        t.put("settings.launcher.update.failed", "檢查更新失敗");
        t.put("settings.launcher.update.availableTitle", "檢查到新版本");
        t.put("settings.launcher.update.availableMessage", "最新版本：%s");
        t.put("settings.launcher.update.updateAction", "更新");
        t.put("operation.openProjectWebsite", "開啟專案官網");
        t.put("operation.checkForUpdate", "檢查啟動器更新");
        t.put("operation.saveUpdateCheckMode", "儲存檢查更新模式");
        t.put("update.error.noRelease", "目前沒有可用的發行版本");

        // 實例選擇
        t.put("instances.picker.scanning", "正在掃描遊戲實例...");
        t.put("instances.picker.title", "選擇遊戲實例");
        t.put("instances.picker.noGameDirectory", "尚未設定遊戲位置");
        t.put("instances.picker.gameDirectory", "遊戲位置：%s");
        t.put("instances.picker.noGameDirectoryHint", "尚未設定遊戲位置，請先至設定中儲存遊戲位置");
        t.put("instances.picker.missing", "遊戲位置不存在：%s");
        t.put("instances.picker.empty", "目前遊戲位置沒有已安裝實例");
        t.put("instances.picker.count", "共 %d 個遊戲實例");
        t.put("instances.picker.scanFailed", "掃描遊戲實例失敗：%s");
        t.put("instances.manage.title", "管理目前實例");
        t.put("instances.manage.instance", "實例：%s");
        t.put("instances.manage.folder", "實例資料夾：%s");
        t.put("instances.manage.openFolder", "開啟實例資料夾");
        t.put("instances.manage.openFolder.opening", "正在開啟實例資料夾...");
        t.put("instances.manage.openFolder.failed", "開啟實例資料夾失敗：%s");
        t.put("instances.manage.noGameDirectory", "尚未設定遊戲位置");
        t.put("instances.manage.noInstance", "尚未選擇遊戲實例");
        t.put("instances.manage.mods.title", "Mod 列表");
        t.put("instances.manage.mods.scanning", "正在讀取 Mod 列表...");
        t.put("instances.manage.mods.count", "共 %d 個 Mod");
        t.put("instances.manage.mods.empty", "此實例沒有 Mod");
        t.put("instances.manage.mods.scanFailed", "讀取 Mod 列表失敗：%s");
        t.put("instances.manage.mods.toggleFailed", "切換 Mod 狀態失敗：%s");
        t.put("instances.manage.mods.update", "更新");
        t.put("instances.manage.mods.updating", "正在更新 %s...");
        t.put("instances.manage.mods.updateFailed", "更新 Mod 失敗：%s");
        t.put("instances.manage.mods.enabled", "已啟用");
        t.put("instances.manage.mods.disabled", "已停用");
        t.put("instances.manage.mods.pageTitle", "管理 Mod");
        t.put("instances.manage.scanning", "正在讀取實例資訊...");
        t.put("instances.manage.scanFailed", "讀取實例資訊失敗：%s");
        t.put("instances.manage.summary", "共 %d 個 Mod，%d 個資源包");
        t.put("instances.manage.setCurrent", "設為目前實例");
        t.put("instances.manage.saves.title", "管理存檔");
        t.put("instances.manage.saves.scanning", "正在讀取存檔列表...");
        t.put("instances.manage.saves.count", "共 %d 個存檔");
        t.put("instances.manage.saves.scanFailed", "讀取存檔列表失敗：%s");
        t.put("instances.manage.openModsFolder", "開啟 Mod 資料夾");
        t.put("instances.manage.openResourcePacksFolder", "開啟資源包資料夾");
        t.put("instances.manage.openSavesFolder", "開啟存檔資料夾");
        t.put("instances.manage.openContentFolder.opening", "正在開啟資料夾...");
        t.put("instances.manage.openContentFolder.failed", "開啟資料夾失敗：%s");
        t.put("operation.openInstanceContentFolder", "開啟實例內容資料夾");
        t.put("instances.manage.manageMods", "管理 Mod");
        t.put("instances.manage.manageResourcePacks", "管理資源包");
        t.put("instances.manage.resourcePacks.pageTitle", "管理資源包");
        t.put("instances.manage.resourcePacks.scanning", "正在讀取資源包列表...");
        t.put("instances.manage.resourcePacks.count", "共 %d 個資源包");
        t.put("instances.manage.resourcePacks.empty", "此實例沒有資源包");
        t.put("instances.manage.resourcePacks.scanFailed", "讀取資源包列表失敗：%s");
        t.put("instances.manage.resourcePacks.toggleFailed", "切換資源包狀態失敗：%s");
        t.put("instances.manage.resourcePacks.enabled", "已啟用");
        t.put("instances.manage.resourcePacks.disabled", "已停用");
        t.put("instances.manage.resourcePacks.version", "版本：%s");

        // Mod 下載
        t.put("downloads.section.instances", "遊戲實例");
        t.put("downloads.section.content", "遊戲內容");
        t.put("maps.nav", "地圖");
        t.put("maps.search.title", "搜尋地圖");
        t.put("maps.search.nameHint", "輸入地圖名稱");
        t.put("maps.search.loading", "正在搜尋地圖...");
        t.put("maps.search.empty", "沒有找到符合的地圖");
        t.put("maps.search.failed", "載入地圖失敗：%s");
        t.put("maps.list.meta", "版本：%s · 下載 %s · 更新 %s");
        t.put("maps.detail.loading", "正在載入地圖詳情...");
        t.put("operation.searchMaps", "搜尋地圖 %s");
        t.put("operation.fetchMapProject", "取得地圖專案 %s");
        t.put("operation.downloadMap", "下載地圖 %s");
        t.put("mod.error.worldArchiveInvalid", "地圖壓縮檔無效：%s");
        t.put("mods.nav", "模組");
        t.put("modpacks.nav", "整合包");
        t.put("modpacks.search.title", "搜尋整合包");
        t.put("modpacks.search.nameHint", "輸入整合包名稱");
        t.put("modpacks.search.loading", "正在搜尋整合包...");
        t.put("modpacks.search.empty", "沒有找到符合的整合包");
        t.put("modpacks.search.failed", "載入整合包失敗：%s");
        t.put("modpacks.list.meta", "版本：%s · 下載 %s · 更新 %s");
        t.put("modpacks.detail.loading", "正在載入整合包詳情...");
        t.put("modpacks.detail.install", "安裝整合包");
        t.put("modpacks.detail.installing", "正在安裝整合包 %s...");
        t.put("modpacks.detail.installed", "整合包已安裝：%s");
        t.put("modpacks.install.instanceName", "實例名稱");
        t.put("modpacks.install.instanceNameEmpty", "實例名稱不能為空");
        t.put("operation.searchModpacks", "搜尋整合包 %s");
        t.put("operation.fetchModpackProject", "取得整合包專案 %s");
        t.put("operation.installModpack", "安裝整合包 %s");
        t.put("modpack.error.invalidArchive", "整合包封存檔無效：%s");
        t.put("modpack.error.missingMinecraft", "整合包未宣告 Minecraft 版本");
        t.put("modpack.error.missingFileUrl", "整合包檔案缺少下載網址：%s");
        t.put("modpack.error.invalidFile", "整合包檔案路徑無效：%s");
        t.put("modpack.error.unsupportedLoader", "整合包使用了不支援的載入器：%s");
        t.put("shaders.nav", "光影包");
        t.put("shaders.search.title", "搜尋光影包");
        t.put("shaders.search.nameHint", "輸入光影包名稱");
        t.put("shaders.search.loading", "正在搜尋光影包...");
        t.put("shaders.search.empty", "沒有找到符合的光影包");
        t.put("shaders.search.failed", "載入光影包失敗：%s");
        t.put("shaders.list.meta", "版本：%s · 下載 %s · 更新 %s");
        t.put("shaders.detail.loading", "正在載入光影包詳情...");
        t.put("resourcepacks.nav", "資源包");
        t.put("resourcepacks.search.title", "搜尋資源包");
        t.put("resourcepacks.search.nameHint", "輸入資源包名稱");
        t.put("resourcepacks.search.loading", "正在搜尋資源包...");
        t.put("resourcepacks.search.empty", "沒有找到符合的資源包");
        t.put("resourcepacks.search.failed", "載入資源包失敗：%s");
        t.put("resourcepacks.list.meta", "版本：%s · 下載 %s · 更新 %s");
        t.put("resourcepacks.detail.loading", "正在載入資源包詳情...");
        t.put("mods.search.title", "搜尋 Mod");
        t.put("mods.search.name", "名稱");
        t.put("mods.search.nameHint", "輸入 Mod 名稱");
        t.put("mods.search.source", "來源");
        t.put("mods.search.gameVersion", "遊戲版本");
        t.put("mods.search.versionHint", "例如 1.20.1，留空表示全部");
        t.put("mods.search.loader", "載入器");
        t.put("mods.search.allSources", "全部來源");
        t.put("mods.search.allLoaders", "全部載入器");
        t.put("mods.search.button", "搜尋");
        t.put("mods.search.reset", "重設條件");
        t.put("mods.search.loading", "正在搜尋 Mod...");
        t.put("mods.search.empty", "找不到符合的 Mod");
        t.put("mods.search.count", "共 %d 個結果");
        t.put("mods.search.failed", "載入 Mod 失敗：%s");
        t.put("mods.page.previous", "上一頁");
        t.put("mods.page.next", "下一頁");
        t.put("mods.page.info", "第 %d 頁");
        t.put("mods.source.modrinth", "Modrinth");
        t.put("mods.source.curseforge", "CurseForge");
        t.put("mods.loader.fabric", "Fabric");
        t.put("mods.loader.forge", "Forge");
        t.put("mods.loader.neoforge", "NeoForge");
        t.put("mods.loader.quilt", "Quilt");
        t.put("mods.value.unknown", "未知");
        t.put("mods.list.meta", "載入器：%s · 版本：%s · 下載 %s · 更新 %s");
        t.put("mods.detail.loading", "正在載入 Mod 詳細資料...");
        t.put("mods.detail.count", "共 %d 個檔案版本");
        t.put("mods.detail.meta", "下載 %s · 更新 %s");
        t.put("mods.detail.versionFilter", "遊戲版本");
        t.put("mods.detail.loaderFilter", "載入器");
        t.put("mods.detail.allVersions", "全部版本");
        t.put("mods.detail.allLoaders", "全部載入器");
        t.put("mods.detail.empty", "目前篩選條件下沒有可用版本");
        t.put("mods.detail.versionMeta", "發布 %s · 下載 %s · 檔案 %s");
        t.put("mods.detail.download", "下載");
        t.put("mods.detail.downloading", "正在下載 %s...");
        t.put("mods.detail.downloaded", "已下載至：%s");
        t.put("mods.detail.noGameDirectory", "請先設定遊戲目錄");
        t.put("mods.detail.noInstance", "請先選擇遊戲實例");
        t.put("mods.detail.failed", "操作失敗：%s");
        t.put("mods.detail.dependencies", "依賴：");
        t.put("mods.detail.noDependencies", "無依賴");
        t.put("mods.dependency.required", "必要");
        t.put("mods.dependency.optional", "選用");
        t.put("mods.dependency.incompatible", "不相容");
        t.put("mods.dependency.embedded", "內嵌");
        t.put("mods.dependency.unknown", "未知");
        t.put("mod.error.curseforgeKeyMissing", "未設定 CurseForge API Key，請設定 CURSEFORGE_API_KEY 或 -Dcaml.curseforge.apiKey。");
        t.put("mod.error.downloadUrlMissing", "該 Mod 版本沒有可用的官方下載位址：%s");
        t.put("mod.error.hashMissing", "下載內容缺少 SHA-1 或 MD5 校驗值：%s");
        t.put("mod.error.projectNotFound", "找不到 Mod 專案：%s");
        t.put("mod.error.iconUrlInvalid", "Mod 圖示位址無效：%s");
        t.put("mod.error.iconEmpty", "Mod 圖示檔案為空：%s");

        // 背景操作名稱
        t.put("operation.inspectGameDirectory", "檢查遊戲目錄");
        t.put("operation.inspectInstance", "讀取實例資訊");
        t.put("operation.openInstanceFolder", "開啟實例資料夾");
        t.put("operation.loadInstanceModIcon", "載入 Mod 圖示");
        t.put("operation.setModDisabled", "切換 Mod 狀態");
        t.put("operation.setResourcePackDisabled", "切換資源包狀態");
        t.put("operation.checkModUpdates", "檢查 Mod 更新");
        t.put("operation.updateMod", "更新 Mod %s");
        t.put("operation.checkInstanceName", "檢查實例名稱");
        t.put("operation.fetchVersionList", "取得官方%s清單");
        t.put("operation.installVanilla", "安裝原版實例 %s");
        t.put("operation.fetchFabricLoader", "取得 Fabric Loader 版本");
        t.put("operation.fetchFabricApi", "取得 Fabric API 版本");
        t.put("operation.installFabric", "安裝 Fabric 實例 %s");
        t.put("operation.fetchForge", "取得 Forge 版本");
        t.put("operation.fetchNeoForge", "取得 NeoForge 版本");
        t.put("operation.fetchOptiFine", "取得 OptiFine 版本");
        t.put("operation.installLoader", "安裝 %s 實例 %s");
        t.put("operation.scanJava", "掃描 Java");
        t.put("operation.addManualJava", "新增手動 Java");
        t.put("operation.saveJavaSelection", "儲存 Java 選擇");
        t.put("operation.saveMaxMemory", "儲存最大記憶體設定");
        t.put("operation.saveJvmArguments", "儲存 JVM 參數");
        t.put("operation.saveGameDirectory", "儲存遊戲位置");
        t.put("operation.saveWindowState", "儲存視窗狀態");
        t.put("operation.saveVersionIsolation", "儲存版本隔離設定");
        t.put("operation.saveAutoGameLanguage", "儲存自動遊戲語言設定");
        t.put("operation.saveDownloadConcurrency", "儲存下載並行數");
        t.put("operation.saveDownloadSource", "儲存下載來源設定");
        t.put("operation.saveTheme", "儲存主題選擇");
        t.put("operation.saveLanguage", "儲存語言設定");
        t.put("operation.saveLanguageFallback", "儲存語言備援設定");
        t.put("operation.searchMods", "搜尋 Mod：%s");
        t.put("operation.fetchModProject", "取得 Mod 專案：%s");
        t.put("operation.downloadMod", "下載 Mod：%s");
        t.put("operation.searchShaders", "搜尋光影包：%s");
        t.put("operation.fetchShaderProject", "取得光影包專案：%s");
        t.put("operation.downloadShader", "下載光影包：%s");
        t.put("operation.searchResourcePacks", "搜尋資源包：%s");
        t.put("operation.fetchResourcePackProject", "取得資源包專案：%s");
        t.put("operation.downloadResourcePack", "下載資源包：%s");
        t.put("operation.loadModIcon", "載入 Mod 圖示");
        t.put("operation.saveLastInstance", "儲存最後啟動實例");
        t.put("operation.launchGame", "啟動遊戲 %s");

        // Quilt 載入器
        t.put("download.description.quilt", "Quilt Loader %s");
        t.put("download.description.quiltWithApi", "Quilt Loader %s + Quilted Fabric API %s");
        t.put("download.setup.option.quilt", "選擇 Quilt 版本");
        t.put("download.setup.option.quiltApi", "選擇 Quilted Fabric API 版本");
        t.put("download.prompt.loading.quilt", "正在取得 Quilt 版本...");
        t.put("download.prompt.quiltFirst", "請先選擇 Quilt 版本");
        t.put("download.prompt.select.quilt", "請選擇 Quilt 版本");
        t.put("download.prompt.select.quiltApi", "請選擇 Quilted Fabric API 版本");
        t.put("download.prompt.empty.quilt", "沒有可用的 Quilt 版本");
        t.put("download.prompt.empty.quiltApi", "沒有可用的 Quilted Fabric API 版本");
        t.put("download.prompt.error.quilt", "取得 Quilt 版本失敗");
        t.put("download.prompt.error.quiltApi", "取得 Quilted Fabric API 版本失敗");
        t.put("download.stage.quilt.config.fetch", "正在取得 Quilt 設定");
        t.put("download.stage.quilt.loader.install", "正在安裝 Quilt Loader");
        t.put("download.stage.quilt.api.download", "正在下載 Quilted Fabric API");
        t.put("download.stage.quilt.verify", "正在驗證 Quilt 安裝");
        t.put("log.download.installed.quilt", "[下載] 已安裝 Quilt 實例 %s（Loader %s）");
        t.put("operation.fetchQuiltLoader", "取得 Quilt Loader 版本");
        t.put("operation.fetchQuiltApi", "取得 Quilted Fabric API 版本");
        t.put("operation.installQuilt", "安裝 Quilt 實例 %s");
    }
}
