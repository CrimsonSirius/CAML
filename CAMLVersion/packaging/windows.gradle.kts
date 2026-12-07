import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Delete
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.Sync
import org.gradle.api.tasks.bundling.Zip

import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.imageio.ImageIO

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
private val isWindowsHost = caml<() -> Boolean>("camlIsWindowsHost")
private val validatePackageVersion = caml<(String) -> Unit>("camlValidatePackageVersion")
private val validateWindowsVersion = caml<(String) -> Unit>("camlValidateWindowsVersion")
private val validateWindowsArchitecture = caml<() -> Unit>("camlValidateWindowsArchitecture")
private val resolvePackageJdkHome = caml<(Boolean) -> File>("camlResolvePackageJdkHome")
private val requireWix = caml<() -> Unit>("camlRequireWix")
private val deleteReadOnly = caml<(File) -> Unit>("camlDeleteReadOnly")
private val digest = caml<(File, String) -> String>("camlDigest")
private val writeIco = caml<(File, BufferedImage, List<Int>) -> Unit>("camlWriteIco")

val cleanWindowsPackages = project.tasks.register<Delete>("cleanWindowsPackages") {
    group = "caml"
    description = "删除 Windows 打包中间文件和产物。"
    delete(windowsPackageDirectory)
}

val generateWindowsIcon = project.tasks.register("generateWindowsIcon") {
    group = "caml"
    description = "由 caml-512.png 生成 Windows 安装包所需的多尺寸 caml.ico。"
    val source = File(packagingDirectory, "icons/caml-512.png")
    inputs.file(source)
    outputs.file(windowsIcon)

    doLast {
        val image = ImageIO.read(source)
            ?: throw GradleException("无法读取图标源文件：${source.absolutePath}")
        if (image.width < 256 || image.height < 256) {
            throw GradleException("图标源文件至少需要 256x256：${source.absolutePath}")
        }
        writeIco(windowsIcon, image, listOf(16, 24, 32, 48, 64, 128, 256))
    }
}

val stageWindowsZuluNotices = project.tasks.register("stageWindowsZuluNotices") {
    group = "caml"
    description = "收集 Zulu JDK 的 DISCLAIMER 和 readme.txt。"
    onlyIf { isWindowsHost() }

    doLast {
        val jdkHome = resolvePackageJdkHome(true)
        windowsZuluNoticesDirectory.deleteRecursively()
        windowsZuluNoticesDirectory.mkdirs()
        listOf("DISCLAIMER", "readme.txt").forEach { name ->
            val source = File(jdkHome, name)
            if (!source.isFile) {
                throw GradleException("Zulu JDK 缺少许可证文件：${source.absolutePath}")
            }
            Files.copy(
                source.toPath(),
                File(windowsZuluNoticesDirectory, name).toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }
}

val stageWindowsLicenses = project.tasks.register<Sync>("stageWindowsLicenses") {
    group = "caml"
    description = "生成 Windows 安装包使用的许可目录，并加入 Zulu 通知。"
    dependsOn(stageWindowsZuluNotices)
    onlyIf { isWindowsHost() }
    into(windowsLicensesDirectory)
    doFirst {
        project.delete(windowsLicensesDirectory)
    }
    from(File(packagingDirectory, "licenses"))
    from(windowsZuluNoticesDirectory) {
        into("Zulu")
    }
}

val stageWindowsInput = project.tasks.register<Sync>("stageWindowsInput") {
    group = "caml"
    description = "收集 CAMLFront 运行时 jar，作为 Windows jpackage 的输入。"
    dependsOn(":CAMLFront:installDist")
    onlyIf { isWindowsHost() }
    into(windowsInputDirectory)
    doFirst {
        project.delete(windowsInputDirectory)
    }
    from(frontInstallLibDirectory) {
        include("*.jar")
    }
}

val packageWindowsAppImage = project.tasks.register<Exec>("packageWindowsAppImage") {
    group = "caml"
    description = "生成包含 Zulu JDK 25 和 JavaFX 的 Windows app-image。"
    dependsOn(stageWindowsInput, generateWindowsIcon, stageWindowsLicenses)
    onlyIf { isWindowsHost() }

    doFirst {
        val version = packageVersion.get()
        validatePackageVersion(version)
        validateWindowsVersion(version)
        validateWindowsArchitecture()
        val jdkHome = resolvePackageJdkHome(true)
        project.delete(windowsAppImageParent)
        windowsAppImageParent.mkdirs()

        executable = File(jdkHome, "bin/jpackage.exe").absolutePath
        args = listOf(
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
            "--add-modules",
            packagedRuntimeModules,
            "--jlink-options", "--strip-native-commands --strip-debug --no-man-pages --no-header-files",
            "--app-content", windowsLicensesDirectory.absolutePath,
            "--app-content", project.rootProject.file("LICENSE").absolutePath,
            "--verbose"
        )
    }
}

/**
 * 免安装便携包：直接打包 app-image，不需要 WiX。
 *
 * <p>没有安装 WiX、或只想就地试用时用它；安装式发布仍以 EXE 为准。
 */
val packageWindowsPortable = project.tasks.register<Zip>("packageWindowsPortable") {
    group = "caml"
    description = "生成 Windows 免安装便携包（zip，不需要 WiX）。"
    dependsOn(packageWindowsAppImage)
    onlyIf { isWindowsHost() }

    archiveFileName.set(windowsPortableOutput.name)
    destinationDirectory.set(windowsPackageDirectory)
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true

    from(windowsAppImage) {
        into("CAML")
    }
    from(project.rootProject.file("LICENSE")) {
        into("CAML")
        rename { "CAML-GPL-3.0-only.txt" }
    }
}

val packageWindowsExe = project.tasks.register<Exec>("packageWindowsExe") {
    group = "caml"
    description = "生成 caml-launcher Windows EXE 安装包（per-machine，含桌面快捷方式选项）。"
    dependsOn(stageWindowsInput, generateWindowsIcon, stageWindowsLicenses)
    onlyIf { isWindowsHost() }

    doFirst {
        val version = packageVersion.get()
        validatePackageVersion(version)
        validateWindowsVersion(version)
        validateWindowsArchitecture()
        requireWix()
        val jdkHome = resolvePackageJdkHome(true)
        windowsPackageDirectory.mkdirs()
        // 旧产物带只读属性，jpackage 无法覆盖，先清掉本次要重新生成的 exe。
        deleteReadOnly(File(windowsPackageDirectory, "CAML-$version.exe"))
        deleteReadOnly(windowsExeOutput)

        executable = File(jdkHome, "bin/jpackage.exe").absolutePath
        args = listOf(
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
            "--app-content", project.rootProject.file("LICENSE").absolutePath,
            "--license-file", project.rootProject.file("LICENSE").absolutePath,
            "--win-menu",
            "--win-menu-group", "CAML",
            "--win-shortcut",
            // 安装时询问是否创建快捷方式；复选框默认勾选，用户可取消。
            "--win-shortcut-prompt",
            "--win-dir-chooser",
            "--win-upgrade-uuid", windowsUpgradeUuid,
            "--win-help-url", "https://github.com/CrimsonSirius/CAML",
            "--verbose"
        )
    }

    doLast {
        val builtExe = File(windowsPackageDirectory, "CAML-${packageVersion.get()}.exe")
        if (!builtExe.isFile) {
            throw GradleException("jpackage 未生成预期文件：${builtExe.absolutePath}")
        }
        // jpackage 产出的 exe 带只读属性，Windows 上不能直接覆盖，先删掉旧产物再移动。
        deleteReadOnly(windowsExeOutput)
        Files.move(
            builtExe.toPath(),
            windowsExeOutput.toPath(),
            StandardCopyOption.REPLACE_EXISTING
        )
    }
}

val packageWindows = project.tasks.register("packageWindows") {
    group = "caml"
    description = "生成 Windows EXE 安装包、免安装便携包和 SHA256SUMS.txt。"
    dependsOn(packageWindowsExe, packageWindowsPortable)
    onlyIf { isWindowsHost() }

    doLast {
        val artifacts = listOf(windowsExeOutput, windowsPortableOutput).filter { it.isFile }
        if (artifacts.size != 2) {
            throw GradleException("Windows 打包未生成完整的 exe/zip 产物。")
        }
        File(windowsPackageDirectory, "SHA256SUMS.txt").writeText(
            artifacts.joinToString("\n") { "${digest(it, "SHA-256")}  ${it.name}" } + "\n"
        )
    }
}

