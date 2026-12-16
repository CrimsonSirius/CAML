import org.chs.camlauncher.gradle.CamlPackagingExtension
import org.chs.camlauncher.gradle.CopyZuluNoticesTask
import org.chs.camlauncher.gradle.GenerateIcoTask
import org.chs.camlauncher.gradle.JpackageTask
import org.chs.camlauncher.gradle.MoveFileTask
import org.chs.camlauncher.gradle.PackagingLayout
import org.chs.camlauncher.gradle.PackagingSupport
import org.chs.camlauncher.gradle.WriteChecksumsTask
import org.gradle.api.tasks.Delete
import org.gradle.api.tasks.Sync
import org.gradle.api.tasks.bundling.Zip
import java.io.File

val packaging = extensions.getByType(CamlPackagingExtension::class.java)
val layout = extensions.getByType(PackagingLayout::class.java)
val windows = layout.windows

val packageVersion = packaging.version
val mainJarName = packaging.mainJarName.get()
val mainClass = packaging.mainClass.get()
val runtimeModules = packaging.runtimeModules.get()
val appName = packaging.appName.get()
val upgradeUuid = packaging.windowsUpgradeUuid.get()
val sourceIcon = File(layout.iconsDirectory, "caml-512.png")

val cleanWindowsPackages = tasks.register<Delete>("cleanWindowsPackages") {
    group = "caml"
    description = "删除 Windows 打包中间文件和产物。"
    delete(windows.packageDirectory)
}

val cleanWindowsAppImage = tasks.register<Delete>("cleanWindowsAppImage") {
    delete(windows.appImageParent)
}

val cleanWindowsLicenses = tasks.register<Delete>("cleanWindowsLicenses") {
    delete(windows.licensesDirectory)
}

val cleanWindowsInput = tasks.register<Delete>("cleanWindowsInput") {
    delete(windows.inputDirectory)
}

val cleanWindowsExe = tasks.register<Delete>("cleanWindowsExe") {
    delete(windows.exeJpackageDirectory)
}

val generateWindowsIcon = tasks.register<GenerateIcoTask>("generateWindowsIcon") {
    group = "caml"
    description = "由 caml-512.png 生成 Windows 安装包所需的多尺寸 caml.ico。"
    source.set(sourceIcon)
    target.set(windows.iconFile)
}

val stageWindowsZuluNotices = tasks.register<CopyZuluNoticesTask>("stageWindowsZuluNotices") {
    group = "caml"
    description = "收集 Zulu JDK 的 DISCLAIMER 和 readme.txt。"
    onlyIf("Windows host") { PackagingSupport.isWindowsHost() }
    jdkHome.set(packaging.jdkHomeProvider(true))
    outputDirectory.set(windows.zuluNoticesDirectory)
}

val stageWindowsLicenses = tasks.register<Sync>("stageWindowsLicenses") {
    group = "caml"
    description = "生成 Windows 安装包使用的许可目录，并加入 Zulu 通知。"
    // Sync 会自行清理目标中的多余文件，不需要 clean 前置任务（否则任务永不 UP-TO-DATE）。
    dependsOn(stageWindowsZuluNotices)
    onlyIf("Windows host") { PackagingSupport.isWindowsHost() }
    into(windows.licensesDirectory)
    from(layout.licensesDirectory)
    from(windows.zuluNoticesDirectory) {
        into("Zulu")
    }
}

val stageWindowsInput = tasks.register<Sync>("stageWindowsInput") {
    group = "caml"
    description = "收集应用运行时 jar，作为 Windows jpackage 的输入。"
    dependsOn(packaging.appTask("installDist"))
    onlyIf("Windows host") { PackagingSupport.isWindowsHost() }
    into(windows.inputDirectory)
    from(packaging.appInstallLibDirectory) {
        include("*.jar")
        exclude("CAMLLanguage-*.jar", "CAMLLanguage.jar")
    }
}

val packageWindowsAppImage = tasks.register<JpackageTask>("packageWindowsAppImage") {
    group = "caml"
    description = "生成包含 Zulu JDK 25 和 JavaFX 的 Windows app-image。"
    // 不依赖 cleanWindowsAppImage：目标目录由任务自身清空，任务才能保持增量。
    dependsOn(stageWindowsInput, generateWindowsIcon, stageWindowsLicenses)
    onlyIf("Windows host") { PackagingSupport.isWindowsHost() }
    cleanDestination.set(true)
    jdkHome.set(packaging.jdkHomeProvider(true))
    toolName.set("jpackage.exe")
    arguments.set(providers.provider {
        val version = packageVersion.get()
        PackagingSupport.validatePackageVersion(version)
        PackagingSupport.validateWindowsVersion(version)
        PackagingSupport.validateWindowsArchitecture()
        listOf(
            "--type", "app-image",
            "--name", appName,
            "--app-version", version,
            "--vendor", "CAML Contributors",
            "--description", "CAML Minecraft Launcher",
            "--copyright", "Copyright (C) 2026 CAML Contributors",
            "--icon", windows.iconFile.absolutePath,
            "--input", windows.inputDirectory.absolutePath,
            "--dest", windows.appImageParent.absolutePath,
            "--main-jar", mainJarName,
            "--main-class", mainClass,
            "--java-options", "--module-path=\$APPDIR",
            "--java-options", "--add-modules=javafx.controls,javafx.fxml",
            "--java-options", "--enable-native-access=ALL-UNNAMED,javafx.graphics",
            "--java-options", "-Djavafx.enablePreview=true",
            "--java-options", "-Djavafx.suppressPreviewWarning=true",
            "--add-modules", runtimeModules,
            "--jlink-options", "--strip-native-commands --strip-debug --no-man-pages --no-header-files",
            "--app-content", windows.licensesDirectory.absolutePath,
            "--app-content", layout.licenseFile.absolutePath,
            "--verbose"
        )
    })
    inputFiles.from(
        windows.inputDirectory,
        windows.iconFile,
        windows.licensesDirectory,
        layout.licenseFile
    )
    destination.set(windows.appImageParent)
}

val packageWindowsPortable = tasks.register<Zip>("packageWindowsPortable") {
    group = "caml"
    description = "生成 Windows 免安装便携包（zip，不需要 WiX）。"
    dependsOn(packageWindowsAppImage)
    onlyIf("Windows host") { PackagingSupport.isWindowsHost() }
    archiveFileName.set(windows.portableOutput.name)
    destinationDirectory.set(windows.packageDirectory)
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true

    from(windows.appImage) {
        into(appName)
    }
    from(layout.licenseFile) {
        into(appName)
        rename { "CAML-GPL-3.0-only.txt" }
    }
}

// WiX 只在生成 EXE 时需要。此前在配置阶段检查，导致没有 WiX 的 Windows 机器
// 连 ./gradlew test 都无法配置；现在作为 EXE 的前置任务，在真正打包时才失败。
val verifyWix = tasks.register("verifyWix") {
    group = "caml"
    description = "生成 EXE 前确认 WiX Toolset 可用。"
    onlyIf("Windows host") { PackagingSupport.isWindowsHost() }
    doLast { PackagingSupport.requireWix() }
}

val packageWindowsExeJpackage = tasks.register<JpackageTask>("packageWindowsExeJpackage") {
    group = "caml"
    description = "调用 jpackage 生成 Windows EXE 安装包。"
    dependsOn(
        stageWindowsInput,
        generateWindowsIcon,
        stageWindowsLicenses,
        cleanWindowsExe,
        verifyWix
    )
    onlyIf("Windows host") { PackagingSupport.isWindowsHost() }
    // EXE 的 --dest 是共享父目录，不能由 JpackageTask 整体删除。
    cleanDestination.set(false)
    jdkHome.set(packaging.jdkHomeProvider(true))
    toolName.set("jpackage.exe")
    arguments.set(providers.provider {
        val version = packageVersion.get()
        PackagingSupport.validatePackageVersion(version)
        PackagingSupport.validateWindowsVersion(version)
        PackagingSupport.validateWindowsArchitecture()
        listOf(
            "--type", "exe",
            "--name", appName,
            "--app-version", version,
            "--vendor", "CAML Contributors",
            "--description", "CAML Minecraft Launcher",
            "--copyright", "Copyright (C) 2026 CAML Contributors",
            "--icon", windows.iconFile.absolutePath,
            "--input", windows.inputDirectory.absolutePath,
            "--dest", windows.exeJpackageDirectory.absolutePath,
            "--main-jar", mainJarName,
            "--main-class", mainClass,
            "--java-options", "--module-path=\$APPDIR",
            "--java-options", "--add-modules=javafx.controls,javafx.fxml",
            "--java-options", "--enable-native-access=ALL-UNNAMED,javafx.graphics",
            "--java-options", "-Djavafx.enablePreview=true",
            "--java-options", "-Djavafx.suppressPreviewWarning=true",
            "--add-modules", runtimeModules,
            "--jlink-options", "--strip-native-commands --strip-debug --no-man-pages --no-header-files",
            "--app-content", windows.licensesDirectory.absolutePath,
            "--app-content", layout.licenseFile.absolutePath,
            "--license-file", layout.licenseFile.absolutePath,
            "--win-menu",
            "--win-menu-group", "CAML",
            "--win-shortcut",
            "--win-shortcut-prompt",
            "--win-dir-chooser",
            "--win-upgrade-uuid", upgradeUuid,
            "--win-help-url", "https://github.com/CrimsonSirius/CAML",
            "--verbose"
        )
    })
    inputFiles.from(
        windows.inputDirectory,
        windows.iconFile,
        windows.licensesDirectory,
        layout.licenseFile
    )
    destination.set(windows.exeJpackageDirectory)
}

val packageWindowsExe = tasks.register<MoveFileTask>("packageWindowsExe") {
    group = "caml"
    description = "生成 caml-launcher Windows EXE 安装包（per-machine，含桌面快捷方式选项）。"
    dependsOn(packageWindowsExeJpackage)
    onlyIf("Windows host") { PackagingSupport.isWindowsHost() }
    source.set(windows.builtExe)
    target.set(windows.exeOutput)
}

val packageWindows = tasks.register<WriteChecksumsTask>("packageWindows") {
    group = "caml"
    description = "生成 Windows EXE 安装包、免安装便携包和 SHA256SUMS.txt。"
    dependsOn(packageWindowsExe, packageWindowsPortable)
    onlyIf("Windows host") { PackagingSupport.isWindowsHost() }
    artifacts.from(windows.exeOutput, windows.portableOutput)
    outputFile.set(windows.checksumsFile)
}
