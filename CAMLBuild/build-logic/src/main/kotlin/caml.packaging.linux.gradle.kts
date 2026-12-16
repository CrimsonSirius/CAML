import org.chs.camlauncher.gradle.CopyZuluNoticesTask
import org.chs.camlauncher.gradle.JpackageTask
import org.chs.camlauncher.gradle.MoveFileTask
import org.chs.camlauncher.gradle.PackagingSupport
import org.chs.camlauncher.gradle.PrepareDebTask
import org.chs.camlauncher.gradle.PrepareRpmTask
import org.chs.camlauncher.gradle.WriteChecksumsTask
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Delete
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.Sync
import org.gradle.api.tasks.bundling.Compression
import org.gradle.api.tasks.bundling.Tar

import java.io.File

@Suppress("UNCHECKED_CAST")
private fun <T> caml(key: String): T = extra[key] as T

private val packageVersion = caml<Provider<String>>("camlPackageVersion")
private val packageRelease = caml<Provider<String>>("camlPackageRelease")
private val packagingDirectory = caml<File>("camlPackagingDirectory")
private val linuxPackageDirectory = caml<File>("camlLinuxPackageDirectory")
private val linuxInputDirectory = caml<File>("camlLinuxInputDirectory")
private val linuxAppImageParent = caml<File>("camlLinuxAppImageParent")
private val linuxAppImage = caml<File>("camlLinuxAppImage")
private val linuxRoot = caml<File>("camlLinuxRoot")
private val debRoot = caml<File>("camlDebRoot")
private val linuxZuluNoticesDirectory = caml<File>("camlLinuxZuluNoticesDirectory")
private val debOutput = caml<File>("camlDebOutput")
private val rpmTopDirectory = caml<File>("camlRpmTopDirectory")
private val rpmOutput = caml<File>("camlRpmOutput")
private val linuxArchiveOutput = linuxPackageDirectory.resolve(
    "caml-launcher-${packageVersion.get()}-linux-x64.tar.gz"
)
private val frontInstallLibDirectory = caml<File>("camlFrontInstallLibDirectory")
private val frontMainJarName = caml<String>("camlFrontMainJarName")
private val frontMainClass = caml<String>("camlFrontMainClass")
private val packagedRuntimeModules = caml<String>("camlPackagedRuntimeModules")
private val resolvePackageJdkHome = caml<(Boolean) -> File>("camlResolvePackageJdkHome")
private val validatePackageVersion = caml<(String) -> Unit>("camlValidatePackageVersion")
private val validateLinuxArchitecture = caml<() -> Unit>("camlValidateLinuxArchitecture")

val cleanLinuxPackages = project.tasks.register<Delete>("cleanLinuxPackages") {
    group = "caml"
    description = "删除 Linux 打包中间文件和产物。"
    delete(linuxPackageDirectory)
}

val cleanLinuxAppImage = project.tasks.register<Delete>("cleanLinuxAppImage") {
    delete(linuxAppImageParent)
}

val cleanLinuxInput = project.tasks.register<Delete>("cleanLinuxInput") {
    delete(linuxInputDirectory)
}

val cleanLinuxRoot = project.tasks.register<Delete>("cleanLinuxRoot") {
    delete(linuxRoot)
}

val cleanDebRoot = project.tasks.register<Delete>("cleanDebRoot") {
    delete(debRoot)
}

val cleanDebOutput = project.tasks.register<Delete>("cleanDebOutput") {
    delete(debOutput)
}

val stageLinuxInput = project.tasks.register<Sync>("stageLinuxInput") {
    group = "caml"
    description = "收集 CAMLFront 运行时 jar，作为 jpackage 的输入。"
    dependsOn(":CAMLFront:installDist")
    dependsOn(cleanLinuxInput)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    into(linuxInputDirectory)
    from(frontInstallLibDirectory) {
        include("*.jar")
        exclude("CAMLLanguage-*.jar", "CAMLLanguage.jar")
    }
}

val packageLinuxAppImage = project.tasks.register<JpackageTask>("packageLinuxAppImage") {
    group = "caml"
    description = "生成包含 Zulu JDK 25 和 JavaFX 的 Linux app-image。"
    dependsOn(stageLinuxInput, cleanLinuxAppImage)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    cleanDestination.set(false)
    jdkHome.set(if (PackagingSupport.isLinuxHost()) resolvePackageJdkHome(false) else File(""))
    toolName.set("jpackage")
    arguments.set(providers.provider {
        val version = packageVersion.get()
        validatePackageVersion(version)
        validateLinuxArchitecture()
        listOf(
            "--type", "app-image",
            "--name", "CAML",
            "--app-version", version,
            "--vendor", "CAML Contributors",
            "--description", "CAML Minecraft Launcher",
            "--copyright", "Copyright (C) 2026 CAML Contributors",
            "--icon", File(packagingDirectory, "icons/caml-512.png").absolutePath,
            "--input", linuxInputDirectory.absolutePath,
            "--dest", linuxAppImageParent.absolutePath,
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
            "--verbose"
        )
    })
    inputFiles.from(linuxInputDirectory, File(packagingDirectory, "icons/caml-512.png"))
    destination.set(linuxAppImageParent)
}

val stageLinuxZuluNotices = project.tasks.register<CopyZuluNoticesTask>("stageLinuxZuluNotices") {
    group = "caml"
    description = "收集 Zulu JDK 的 DISCLAIMER 和 readme.txt。"
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    jdkHome.set(if (PackagingSupport.isLinuxHost()) resolvePackageJdkHome(false) else File(""))
    outputDirectory.set(linuxZuluNoticesDirectory)
}

val stageLinuxRoot = project.tasks.register<Sync>("stageLinuxRoot") {
    group = "caml"
    description = "生成 deb 和 rpm 共用的 Linux 根文件系统。"
    dependsOn(packageLinuxAppImage, stageLinuxZuluNotices, cleanLinuxRoot)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    into(linuxRoot)

    from(linuxAppImage) {
        into("opt/caml-launcher")
    }
    from(File(packagingDirectory, "linux/caml")) {
        into("usr/bin")
        filePermissions {
            unix("0755")
        }
    }
    from(File(packagingDirectory, "linux/caml.desktop")) {
        into("usr/share/applications")
    }
    from(File(packagingDirectory, "icons/caml.png")) {
        into("usr/share/icons/hicolor/256x256/apps")
    }
    from(File(packagingDirectory, "icons/caml-512.png")) {
        into("usr/share/icons/hicolor/512x512/apps")
        rename { "caml.png" }
    }
    from(File(packagingDirectory, "linux/copyright")) {
        into("usr/share/doc/caml-launcher")
    }
    from(project.rootProject.file("LICENSE")) {
        into("usr/share/doc/caml-launcher/licenses")
        rename { "CAML-GPL-3.0-only.txt" }
    }
    from(File(packagingDirectory, "licenses")) {
        into("usr/share/doc/caml-launcher/licenses")
    }
    from(linuxZuluNoticesDirectory) {
        into("usr/share/doc/caml-launcher/licenses/Zulu")
    }
    from(File(linuxAppImage, "lib/runtime/legal")) {
        into("usr/share/doc/caml-launcher/licenses/JDK")
    }
    from(File(linuxAppImage, "lib/runtime/legal")) {
        into("usr/share/licenses/caml-launcher/JDK")
    }
    from(project.rootProject.file("LICENSE")) {
        into("usr/share/licenses/caml-launcher")
        rename { "CAML-GPL-3.0-only.txt" }
    }
    from(File(packagingDirectory, "licenses")) {
        into("usr/share/licenses/caml-launcher")
    }
    from(linuxZuluNoticesDirectory) {
        into("usr/share/licenses/caml-launcher/Zulu")
    }
}

val stageDebRoot = project.tasks.register<Sync>("stageDebRoot") {
    group = "caml"
    description = "生成 Debian 安装根目录。"
    dependsOn(stageLinuxRoot, cleanDebRoot)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    into(debRoot)
    from(linuxRoot)
}

val packageLinuxArchive = project.tasks.register<Tar>("packageLinuxArchive") {
    group = "caml"
    description = "生成 AUR/Copr 使用的 Linux app-image 压缩包。"
    dependsOn(stageLinuxRoot)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    archiveFileName.set(linuxArchiveOutput.name)
    destinationDirectory.set(linuxPackageDirectory)
    compression = Compression.GZIP
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    from(linuxRoot) {
        into("caml-launcher-${packageVersion.get()}")
        eachFile {
            permissions {
                unix(if (file.canExecute()) "0755" else "0644")
            }
        }
    }
}

val prepareDeb = project.tasks.register<PrepareDebTask>("prepareDeb") {
    group = "caml"
    description = "生成 Debian control、postinst、postrm 和 md5sums。"
    dependsOn(stageDebRoot)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    root.set(debRoot)
    postinst.set(File(packagingDirectory, "linux/postinst"))
    postrm.set(File(packagingDirectory, "linux/postrm"))
    version.set(packageVersion)
    release.set(packageRelease)
    debianDirectory.set(File(debRoot, "DEBIAN"))
}

val dpkgDeb = PackagingSupport.findExecutable("dpkg-deb")
if (PackagingSupport.isLinuxHost() && dpkgDeb == null) {
    throw GradleException("未找到 dpkg-deb。Arch 上请安装 dpkg：sudo pacman -S dpkg")
}

val packageDeb = project.tasks.register<Exec>("packageDeb") {
    group = "caml"
    description = "生成 caml-launcher Debian 安装包。"
    dependsOn(stageDebRoot, prepareDeb, cleanDebOutput)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    executable = dpkgDeb?.absolutePath ?: "dpkg-deb"
    args = listOf(
        "--build",
        "--root-owner-group",
        debRoot.absolutePath,
        debOutput.absolutePath
    )
    outputs.file(debOutput)
}

val prepareRpm = project.tasks.register<PrepareRpmTask>("prepareRpm") {
    group = "caml"
    description = "生成 rpmbuild 工作目录和 spec。"
    dependsOn(stageLinuxRoot)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    root.set(linuxRoot)
    specTemplate.set(File(packagingDirectory, "rpm/caml-launcher.spec"))
    version.set(packageVersion)
    release.set(packageRelease)
    topDirectory.set(rpmTopDirectory)
}

val rpmbuild = PackagingSupport.findExecutable("rpmbuild")
if (PackagingSupport.isLinuxHost() && rpmbuild == null) {
    throw GradleException("未找到 rpmbuild。Arch 上请安装 rpm-tools：sudo pacman -S rpm-tools")
}

val packageRpm = project.tasks.register<Exec>("packageRpm") {
    group = "caml"
    description = "生成 caml-launcher RPM 安装包。"
    dependsOn(stageLinuxRoot, prepareRpm)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    executable = rpmbuild?.absolutePath ?: "rpmbuild"
    args = listOf(
        "-bb",
        "--define", "_topdir ${rpmTopDirectory.absolutePath}",
        "--define", "_dbpath ${File(rpmTopDirectory, "rpmdb").absolutePath}",
        File(rpmTopDirectory, "SPECS/caml-launcher.spec").absolutePath
    )
    outputs.dir(rpmTopDirectory)
}

val builtRpm = File(
    rpmTopDirectory,
    "RPMS/x86_64/caml-launcher-${packageVersion.get()}-${packageRelease.get()}.x86_64.rpm"
)
val copyRpm = project.tasks.register<MoveFileTask>("copyRpm") {
    group = "caml"
    description = "把 rpmbuild 产物复制到发布目录。"
    dependsOn(packageRpm)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    source.set(builtRpm)
    target.set(rpmOutput)
}

val packageLinux = project.tasks.register<WriteChecksumsTask>("packageLinux") {
    group = "caml"
    description = "生成 Linux deb、rpm、app-image 压缩包和 SHA256SUMS.txt。"
    dependsOn(packageDeb, copyRpm, packageLinuxArchive)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    artifacts.from(debOutput, rpmOutput, linuxArchiveOutput)
    outputFile.set(File(linuxPackageDirectory, "SHA256SUMS.txt"))
}
