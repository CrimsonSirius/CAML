import org.chs.camlauncher.gradle.CopyZuluNoticesTask
import org.chs.camlauncher.gradle.GenerateIcoTask
import org.chs.camlauncher.gradle.JpackageTask
import org.chs.camlauncher.gradle.MoveFileTask
import org.chs.camlauncher.gradle.PackagingSupport
import org.chs.camlauncher.gradle.WriteChecksumsTask
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Delete
import org.gradle.api.tasks.Sync
import org.gradle.api.tasks.bundling.Zip

import java.io.File

@Suppress("UNCHECKED_CAST")
private fun <T> caml(key: String): T = extra[key] as T

private val packageVersion = caml<Provider<String>>("camlPackageVersion")
private val packagingDirectory = caml<File>("camlPackagingDirectory")
private val windowsPackageDirectory = caml<File>("camlWindowsPackageDirectory")
private val windowsInputDirectory = caml<File>("camlWindowsInputDirectory")
private val windowsZuluNoticesDirectory = caml<File>("camlWindowsZuluNoticesDirectory")
private val windowsLicensesDirectory = caml<File>("camlWindowsLicensesDirectory")
private val windowsAppImageParent = caml<File>("camlWindowsAppImageParent")
private val windowsAppImage = caml<File>("camlWindowsAppImage")
private val windowsIcon = caml<File>("camlWindowsIcon")
private val windowsExeOutput = caml<File>("camlWindowsExeOutput")
private val windowsPortableOutput = caml<File>("camlWindowsPortableOutput")
private val windowsUpgradeUuid = caml<String>("camlWindowsUpgradeUuid")
private val frontInstallLibDirectory = caml<File>("camlFrontInstallLibDirectory")
private val frontMainJarName = caml<String>("camlFrontMainJarName")
private val frontMainClass = caml<String>("camlFrontMainClass")
private val packagedRuntimeModules = caml<String>("camlPackagedRuntimeModules")
private val resolvePackageJdkHome = caml<(Boolean) -> File>("camlResolvePackageJdkHome")
private val validatePackageVersion = caml<(String) -> Unit>("camlValidatePackageVersion")
private val validateWindowsVersion = caml<(String) -> Unit>("camlValidateWindowsVersion")
private val validateWindowsArchitecture = caml<() -> Unit>("camlValidateWindowsArchitecture")
private val requireWix = caml<() -> Unit>("camlRequireWix")

val licenseFile = project.rootProject.file("LICENSE")

val cleanWindowsPackages = project.tasks.register<Delete>("cleanWindowsPackages") {
    group = "caml"
    description = "删除 Windows 打包中间文件和产物。"
    delete(windowsPackageDirectory)
}

val cleanWindowsAppImage = project.tasks.register<Delete>("cleanWindowsAppImage") {
    delete(windowsAppImageParent)
}

val cleanWindowsLicenses = project.tasks.register<Delete>("cleanWindowsLicenses") {
    delete(windowsLicensesDirectory)
}

val cleanWindowsInput = project.tasks.register<Delete>("cleanWindowsInput") {
    delete(windowsInputDirectory)
}

val cleanWindowsExe = project.tasks.register<Delete>("cleanWindowsExe") {
    delete(File(windowsPackageDirectory, "CAML-${packageVersion.get()}.exe"))
}

val generateWindowsIcon = project.tasks.register<GenerateIcoTask>("generateWindowsIcon") {
    group = "caml"
    description = "由 caml-512.png 生成 Windows 安装包所需的多尺寸 caml.ico。"
    source.set(File(packagingDirectory, "icons/caml-512.png"))
    target.set(windowsIcon)
}

val stageWindowsZuluNotices = project.tasks.register<CopyZuluNoticesTask>("stageWindowsZuluNotices") {
    group = "caml"
    description = "收集 Zulu JDK 的 DISCLAIMER 和 readme.txt。"
    onlyIf("Windows host") { PackagingSupport.isWindowsHost() }
    jdkHome.set(if (PackagingSupport.isWindowsHost()) resolvePackageJdkHome(true) else File(""))
    outputDirectory.set(windowsZuluNoticesDirectory)
}

val stageWindowsLicenses = project.tasks.register<Sync>("stageWindowsLicenses") {
    group = "caml"
    description = "生成 Windows 安装包使用的许可目录，并加入 Zulu 通知。"
    dependsOn(stageWindowsZuluNotices, cleanWindowsLicenses)
    onlyIf("Windows host") { PackagingSupport.isWindowsHost() }
    into(windowsLicensesDirectory)
    from(File(packagingDirectory, "licenses"))
    from(windowsZuluNoticesDirectory) {
        into("Zulu")
    }
}

val stageWindowsInput = project.tasks.register<Sync>("stageWindowsInput") {
    group = "caml"
    description = "收集 CAMLFront 运行时 jar，作为 Windows jpackage 的输入。"
    dependsOn(":CAMLFront:installDist")
    dependsOn(cleanWindowsInput)
    onlyIf("Windows host") { PackagingSupport.isWindowsHost() }
    into(windowsInputDirectory)
    from(frontInstallLibDirectory) {
        include("*.jar")
    }
}

val packageWindowsAppImage = project.tasks.register<JpackageTask>("packageWindowsAppImage") {
    group = "caml"
    description = "生成包含 Zulu JDK 25 和 JavaFX 的 Windows app-image。"
    dependsOn(stageWindowsInput, generateWindowsIcon, stageWindowsLicenses, cleanWindowsAppImage)
    onlyIf("Windows host") { PackagingSupport.isWindowsHost() }
    jdkHome.set(if (PackagingSupport.isWindowsHost()) resolvePackageJdkHome(true) else File(""))
    toolName.set("jpackage.exe")
    arguments.set(providers.provider {
        val version = packageVersion.get()
        validatePackageVersion(version)
        validateWindowsVersion(version)
        validateWindowsArchitecture()
        listOf(
            "--type", "app-image",
            "--name", "CAML",
            "--app-version", version,
            "--vendor", "CAML Contributors",
            "--description", "CAML Minecraft Launcher",
            "--copyright", "Copyright (C) 2026 CAML Contributors",
            "--icon", windowsIcon.absolutePath,
            "--input", windowsInputDirectory.absolutePath,
            "--dest", windowsAppImageParent.absolutePath,
            "--main-jar", frontMainJarName,
            "--main-class", frontMainClass,
            "--java-options", "--module-path=\$APPDIR",
            "--java-options", "--add-modules=javafx.controls,javafx.fxml",
            "--java-options", "--enable-native-access=ALL-UNNAMED,javafx.graphics",
            "--java-options", "-Djavafx.enablePreview=true",
            "--java-options", "-Djavafx.suppressPreviewWarning=true",
            "--add-modules", packagedRuntimeModules,
            "--jlink-options", "--strip-native-commands --strip-debug --no-man-pages --no-header-files",
            "--app-content", windowsLicensesDirectory.absolutePath,
            "--app-content", licenseFile.absolutePath,
            "--verbose"
        )
    })
    inputFiles.from(windowsInputDirectory, windowsIcon, windowsLicensesDirectory, licenseFile)
    destination.set(windowsAppImageParent)
}

val packageWindowsPortable = project.tasks.register<Zip>("packageWindowsPortable") {
    group = "caml"
    description = "生成 Windows 免安装便携包（zip，不需要 WiX）。"
    dependsOn(packageWindowsAppImage)
    onlyIf("Windows host") { PackagingSupport.isWindowsHost() }
    archiveFileName.set(windowsPortableOutput.name)
    destinationDirectory.set(windowsPackageDirectory)
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true

    from(windowsAppImage) {
        into("CAML")
    }
    from(licenseFile) {
        into("CAML")
        rename { "CAML-GPL-3.0-only.txt" }
    }
}

if (PackagingSupport.isWindowsHost()) {
    requireWix()
}

val packageWindowsExeJpackage = project.tasks.register<JpackageTask>("packageWindowsExeJpackage") {
    group = "caml"
    description = "调用 jpackage 生成 Windows EXE 安装包。"
    dependsOn(stageWindowsInput, generateWindowsIcon, stageWindowsLicenses, cleanWindowsExe)
    onlyIf("Windows host") { PackagingSupport.isWindowsHost() }
    jdkHome.set(if (PackagingSupport.isWindowsHost()) resolvePackageJdkHome(true) else File(""))
    toolName.set("jpackage.exe")
    arguments.set(providers.provider {
        val version = packageVersion.get()
        validatePackageVersion(version)
        validateWindowsVersion(version)
        validateWindowsArchitecture()
        listOf(
            "--type", "exe",
            "--name", "CAML",
            "--app-version", version,
            "--vendor", "CAML Contributors",
            "--description", "CAML Minecraft Launcher",
            "--copyright", "Copyright (C) 2026 CAML Contributors",
            "--icon", windowsIcon.absolutePath,
            "--input", windowsInputDirectory.absolutePath,
            "--dest", windowsPackageDirectory.absolutePath,
            "--main-jar", frontMainJarName,
            "--main-class", frontMainClass,
            "--java-options", "--module-path=\$APPDIR",
            "--java-options", "--add-modules=javafx.controls,javafx.fxml",
            "--java-options", "--enable-native-access=ALL-UNNAMED,javafx.graphics",
            "--java-options", "-Djavafx.enablePreview=true",
            "--java-options", "-Djavafx.suppressPreviewWarning=true",
            "--add-modules", packagedRuntimeModules,
            "--jlink-options", "--strip-native-commands --strip-debug --no-man-pages --no-header-files",
            "--app-content", windowsLicensesDirectory.absolutePath,
            "--app-content", licenseFile.absolutePath,
            "--license-file", licenseFile.absolutePath,
            "--win-menu",
            "--win-menu-group", "CAML",
            "--win-shortcut",
            "--win-shortcut-prompt",
            "--win-dir-chooser",
            "--win-upgrade-uuid", windowsUpgradeUuid,
            "--win-help-url", "https://github.com/CrimsonSirius/CAML",
            "--verbose"
        )
    })
    inputFiles.from(windowsInputDirectory, windowsIcon, windowsLicensesDirectory, licenseFile)
    destination.set(windowsPackageDirectory)
}

val builtExe = File(windowsPackageDirectory, "CAML-${packageVersion.get()}.exe")
val packageWindowsExe = project.tasks.register<MoveFileTask>("packageWindowsExe") {
    group = "caml"
    description = "生成 caml-launcher Windows EXE 安装包（per-machine，含桌面快捷方式选项）。"
    dependsOn(packageWindowsExeJpackage)
    onlyIf("Windows host") { PackagingSupport.isWindowsHost() }
    source.set(builtExe)
    target.set(windowsExeOutput)
}

val packageWindows = project.tasks.register<WriteChecksumsTask>("packageWindows") {
    group = "caml"
    description = "生成 Windows EXE 安装包、免安装便携包和 SHA256SUMS.txt。"
    dependsOn(packageWindowsExe, packageWindowsPortable)
    onlyIf("Windows host") { PackagingSupport.isWindowsHost() }
    artifacts.from(windowsExeOutput, windowsPortableOutput)
    outputFile.set(File(windowsPackageDirectory, "SHA256SUMS.txt"))
}
