import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Delete
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.Sync

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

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
private val frontInstallLibDirectory = caml<File>("camlFrontInstallLibDirectory")
private val frontMainJarName = caml<String>("camlFrontMainJarName")
private val frontMainClass = caml<String>("camlFrontMainClass")
private val packagedRuntimeModules = caml<String>("camlPackagedRuntimeModules")
private val isLinuxHost = caml<() -> Boolean>("camlIsLinuxHost")
private val validatePackageVersion = caml<(String) -> Unit>("camlValidatePackageVersion")
private val validateLinuxArchitecture = caml<() -> Unit>("camlValidateLinuxArchitecture")
private val resolvePackageJdkHome = caml<(Boolean) -> File>("camlResolvePackageJdkHome")
private val installedSizeKb = caml<(File, File?) -> Long>("camlInstalledSizeKb")
private val copyExecutable = caml<(File, File) -> Unit>("camlCopyExecutable")
private val writeMd5sums = caml<(File, File) -> Unit>("camlWriteMd5sums")
private val findExecutable = caml<(String) -> File?>("camlFindExecutable")
private val copyTree = caml<(File, File) -> Unit>("camlCopyTree")
private val digest = caml<(File, String) -> String>("camlDigest")

val cleanLinuxPackages = project.tasks.register<Delete>("cleanLinuxPackages") {
    group = "caml"
    description = "删除 Linux 打包中间文件和产物。"
    delete(linuxPackageDirectory)
}

val stageLinuxInput = project.tasks.register<Sync>("stageLinuxInput") {
    group = "caml"
    description = "收集 CAMLFront 运行时 jar，作为 jpackage 的输入。"
    dependsOn(":CAMLFront:installDist")
    onlyIf { isLinuxHost() }
    into(linuxInputDirectory)
    doFirst {
        project.delete(linuxInputDirectory)
    }
    from(frontInstallLibDirectory) {
        include("*.jar")
    }
}

val packageLinuxAppImage = project.tasks.register<Exec>("packageLinuxAppImage") {
    group = "caml"
    description = "生成包含 Zulu JDK 25 和 JavaFX 的 Linux app-image。"
    dependsOn(stageLinuxInput)
    onlyIf { isLinuxHost() }

    doFirst {
        val version = packageVersion.get()
        validatePackageVersion(version)
        validateLinuxArchitecture()
        val jdkHome = resolvePackageJdkHome(false)
        project.delete(linuxAppImageParent)
        linuxAppImageParent.mkdirs()

        executable = File(jdkHome, "bin/jpackage").absolutePath
        args = listOf(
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
    }
}

val stageLinuxZuluNotices = project.tasks.register("stageLinuxZuluNotices") {
    group = "caml"
    description = "收集 Zulu JDK 的 DISCLAIMER 和 readme.txt。"
    onlyIf { isLinuxHost() }

    doLast {
        val jdkHome = resolvePackageJdkHome(false)
        linuxZuluNoticesDirectory.deleteRecursively()
        linuxZuluNoticesDirectory.mkdirs()
        listOf("DISCLAIMER", "readme.txt").forEach { name ->
            val source = File(jdkHome, name)
            if (!source.isFile) {
                throw GradleException("Zulu JDK 缺少许可证文件：${source.absolutePath}")
            }
            Files.copy(
                source.toPath(),
                File(linuxZuluNoticesDirectory, name).toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }
}

val stageLinuxRoot = project.tasks.register<Sync>("stageLinuxRoot") {
    group = "caml"
    description = "生成 deb 和 rpm 共用的 Linux 根文件系统。"
    dependsOn(packageLinuxAppImage, stageLinuxZuluNotices)
    onlyIf { isLinuxHost() }
    into(linuxRoot)
    doFirst {
        project.delete(linuxRoot)
    }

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
    dependsOn(stageLinuxRoot)
    onlyIf { isLinuxHost() }
    into(debRoot)
    doFirst {
        project.delete(debRoot)
    }
    from(linuxRoot)
}

val packageDeb = project.tasks.register<Exec>("packageDeb") {
    group = "caml"
    description = "生成 caml-launcher Debian 安装包。"
    dependsOn(stageDebRoot)
    onlyIf { isLinuxHost() }

    doFirst {
        val version = packageVersion.get()
        val release = packageRelease.get()
        validatePackageVersion(version)
        val debianDirectory = debRoot.resolve("DEBIAN")
        val installedSize = installedSizeKb(debRoot, debianDirectory)
        debianDirectory.mkdirs()

        File(debianDirectory, "control").writeText(
            """
            Package: caml-launcher
            Version: $version-$release
            Section: games
            Priority: optional
            Architecture: amd64
            Maintainer: CrimsonSirius <227993016@qq.com>
            Installed-Size: $installedSize
            Depends: libc6, libgtk-3-0, libx11-6, libxext6, libxrender1, libxtst6, libxi6, libxxf86vm1, libgl1, fontconfig, libfreetype6, libasound2
            Homepage: https://github.com/CrimsonSirius/CAML
            Description: CAML Minecraft Launcher
             CAML is a JavaFX-based Minecraft launcher.
            """.trimIndent() + "\n"
        )
        copyExecutable(File(packagingDirectory, "linux/postinst"), File(debianDirectory, "postinst"))
        copyExecutable(File(packagingDirectory, "linux/postrm"), File(debianDirectory, "postrm"))
        writeMd5sums(debRoot, debianDirectory)

        if (findExecutable("dpkg-deb") == null) {
            throw GradleException("未找到 dpkg-deb。Arch 上请安装 dpkg：sudo pacman -S dpkg")
        }
        project.delete(debOutput)
        executable = "dpkg-deb"
        args = listOf(
            "--build",
            "--root-owner-group",
            debRoot.absolutePath,
            debOutput.absolutePath
        )
    }
}

val packageRpm = project.tasks.register<Exec>("packageRpm") {
    group = "caml"
    description = "生成 caml-launcher RPM 安装包。"
    dependsOn(stageLinuxRoot)
    onlyIf { isLinuxHost() }

    doFirst {
        val version = packageVersion.get()
        val release = packageRelease.get()
        validatePackageVersion(version)
        project.delete(rpmTopDirectory)
        listOf("BUILD", "BUILDROOT", "RPMS", "SOURCES", "SPECS", "SRPMS").forEach {
            File(rpmTopDirectory, it).mkdirs()
        }
        File(rpmTopDirectory, "rpmdb").mkdirs()

        copyTree(linuxRoot, File(rpmTopDirectory, "SOURCES/root"))
        val sourceSpec = File(packagingDirectory, "rpm/caml-launcher.spec").readText()
            .replace("@VERSION@", version)
            .replace("@RELEASE@", release)
        val spec = File(rpmTopDirectory, "SPECS/caml-launcher.spec")
        spec.writeText(sourceSpec)

        if (findExecutable("rpmbuild") == null) {
            throw GradleException("未找到 rpmbuild。Arch 上请安装 rpm-tools：sudo pacman -S rpm-tools")
        }
        executable = "rpmbuild"
        args = listOf(
            "-bb",
            "--define", "_topdir ${rpmTopDirectory.absolutePath}",
            "--define", "_dbpath ${File(rpmTopDirectory, "rpmdb").absolutePath}",
            spec.absolutePath
        )
    }

    doLast {
        val version = packageVersion.get()
        val release = packageRelease.get()
        val builtRpm = File(
            rpmTopDirectory,
            "RPMS/x86_64/caml-launcher-$version-$release.x86_64.rpm"
        )
        if (!builtRpm.isFile) {
            throw GradleException("rpmbuild 未生成预期文件：${builtRpm.absolutePath}")
        }
        Files.copy(builtRpm.toPath(), rpmOutput.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

val packageLinux = project.tasks.register("packageLinux") {
    group = "caml"
    description = "生成 Linux deb、rpm 和 SHA256SUMS.txt。"
    dependsOn(packageDeb, packageRpm)
    onlyIf { isLinuxHost() }

    doLast {
        val artifacts = listOf(debOutput, rpmOutput).filter { it.isFile }
        if (artifacts.size != 2) {
            throw GradleException("Linux 打包未生成完整的 deb/rpm 产物。")
        }
        File(linuxPackageDirectory, "SHA256SUMS.txt").writeText(
            artifacts.joinToString("\n") { "${digest(it, "SHA-256")}  ${it.name}" } + "\n"
        )
    }
}

