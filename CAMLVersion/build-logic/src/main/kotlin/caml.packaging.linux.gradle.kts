import org.chs.camlauncher.gradle.CamlPackagingExtension
import org.chs.camlauncher.gradle.CopyZuluNoticesTask
import org.chs.camlauncher.gradle.JpackageTask
import org.chs.camlauncher.gradle.MoveFileTask
import org.chs.camlauncher.gradle.PackagingLayout
import org.chs.camlauncher.gradle.PackagingSupport
import org.chs.camlauncher.gradle.PrepareDebTask
import org.chs.camlauncher.gradle.PrepareRpmTask
import org.chs.camlauncher.gradle.WriteChecksumsTask
import org.gradle.api.GradleException
import org.gradle.api.tasks.Delete
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.Sync
import org.gradle.api.tasks.bundling.Compression
import org.gradle.api.tasks.bundling.Tar
import java.io.File

val packaging = extensions.getByType(CamlPackagingExtension::class.java)
val layout = extensions.getByType(PackagingLayout::class.java)
val linux = layout.linux

val packageVersion = packaging.version
val packageRelease = packaging.release
val mainJarName = packaging.mainJarName.get()
val mainClass = packaging.mainClass.get()
val runtimeModules = packaging.runtimeModules.get()
val iconFile = File(layout.iconsDirectory, "caml-512.png")

val cleanLinuxPackages = tasks.register<Delete>("cleanLinuxPackages") {
    group = "caml"
    description = "删除 Linux 打包中间文件和产物。"
    delete(linux.packageDirectory)
}

val cleanLinuxAppImage = tasks.register<Delete>("cleanLinuxAppImage") {
    delete(linux.appImageParent)
}

val cleanLinuxInput = tasks.register<Delete>("cleanLinuxInput") {
    delete(linux.inputDirectory)
}

val cleanLinuxRoot = tasks.register<Delete>("cleanLinuxRoot") {
    delete(linux.rootDirectory)
}

val cleanDebRoot = tasks.register<Delete>("cleanDebRoot") {
    delete(linux.debRoot)
}

val cleanDebOutput = tasks.register<Delete>("cleanDebOutput") {
    delete(linux.debOutput)
}

val stageLinuxInput = tasks.register<Sync>("stageLinuxInput") {
    group = "caml"
    description = "收集应用运行时 jar，作为 jpackage 的输入。"
    dependsOn(packaging.appTask("installDist"))
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    into(linux.inputDirectory)
    from(packaging.appInstallLibDirectory) {
        include("*.jar")
    }
}

val packageLinuxAppImage = tasks.register<JpackageTask>("packageLinuxAppImage") {
    group = "caml"
    description = "生成包含 Zulu JDK 25 和 JavaFX 的 Linux app-image。"
    // 不依赖 cleanLinuxAppImage：目标目录由任务自身清空，任务才能保持增量。
    dependsOn(stageLinuxInput)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    cleanDestination.set(true)
    jdkHome.set(packaging.jdkHomeProvider(false))
    toolName.set("jpackage")
    arguments.set(providers.provider {
        val version = packageVersion.get()
        PackagingSupport.validatePackageVersion(version)
        PackagingSupport.validateLinuxArchitecture()
        listOf(
            "--type", "app-image",
            "--name", packaging.appName.get(),
            "--app-version", version,
            "--vendor", "CAML Contributors",
            "--description", "CAML Minecraft Launcher",
            "--copyright", "Copyright (C) 2026 CAML Contributors",
            "--icon", iconFile.absolutePath,
            "--input", linux.inputDirectory.absolutePath,
            "--dest", linux.appImageParent.absolutePath,
            "--main-jar", mainJarName,
            "--main-class", mainClass,
            "--java-options", "--module-path=\$APPDIR",
            "--java-options", "--add-modules=javafx.controls,javafx.fxml",
            "--java-options", "--enable-native-access=ALL-UNNAMED,javafx.graphics",
            "--java-options", "-Djavafx.enablePreview=true",
            "--java-options", "-Djavafx.suppressPreviewWarning=true",
            "--add-modules", runtimeModules,
            "--jlink-options", "--strip-native-commands --strip-debug --no-man-pages --no-header-files",
            "--verbose"
        )
    })
    inputFiles.from(linux.inputDirectory, iconFile)
    destination.set(linux.appImageParent)
}

val stageLinuxZuluNotices = tasks.register<CopyZuluNoticesTask>("stageLinuxZuluNotices") {
    group = "caml"
    description = "收集 Zulu JDK 的 DISCLAIMER 和 readme.txt。"
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    jdkHome.set(packaging.jdkHomeProvider(false))
    outputDirectory.set(linux.zuluNoticesDirectory)
}

val stageLinuxRoot = tasks.register<Sync>("stageLinuxRoot") {
    group = "caml"
    description = "生成 deb 和 rpm 共用的 Linux 根文件系统。"
    // Sync 自行清理多余文件，不需要 clean 前置任务（否则任务永不 UP-TO-DATE）。
    dependsOn(packageLinuxAppImage, stageLinuxZuluNotices)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    into(linux.rootDirectory)

    from(linux.appImage) {
        into("opt/caml-launcher")
    }
    from(File(layout.packagingDirectory, "linux/caml")) {
        into("usr/bin")
        filePermissions {
            unix("0755")
        }
    }
    from(File(layout.packagingDirectory, "linux/caml.desktop")) {
        into("usr/share/applications")
    }
    from(File(layout.iconsDirectory, "caml.png")) {
        into("usr/share/icons/hicolor/256x256/apps")
    }
    from(iconFile) {
        into("usr/share/icons/hicolor/512x512/apps")
        rename { "caml.png" }
    }
    from(File(layout.packagingDirectory, "linux/copyright")) {
        into("usr/share/doc/caml-launcher")
    }
    from(layout.licenseFile) {
        into("usr/share/doc/caml-launcher/licenses")
        rename { "CAML-GPL-3.0-only.txt" }
    }
    from(layout.licensesDirectory) {
        into("usr/share/doc/caml-launcher/licenses")
    }
    from(linux.zuluNoticesDirectory) {
        into("usr/share/doc/caml-launcher/licenses/Zulu")
    }
    from(File(linux.appImage, "lib/runtime/legal")) {
        into("usr/share/doc/caml-launcher/licenses/JDK")
    }
    from(File(linux.appImage, "lib/runtime/legal")) {
        into("usr/share/licenses/caml-launcher/JDK")
    }
    from(layout.licenseFile) {
        into("usr/share/licenses/caml-launcher")
        rename { "CAML-GPL-3.0-only.txt" }
    }
    from(layout.licensesDirectory) {
        into("usr/share/licenses/caml-launcher")
    }
    from(linux.zuluNoticesDirectory) {
        into("usr/share/licenses/caml-launcher/Zulu")
    }
}

val stageDebRoot = tasks.register<Sync>("stageDebRoot") {
    group = "caml"
    description = "生成 Debian 安装根目录。"
    dependsOn(stageLinuxRoot)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    into(linux.debRoot)
    from(linux.rootDirectory)
}

val packageLinuxArchive = tasks.register<Tar>("packageLinuxArchive") {
    group = "caml"
    description = "生成 AUR/Copr 使用的 Linux app-image 压缩包。"
    dependsOn(stageLinuxRoot)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    archiveFileName.set(linux.archiveOutput.name)
    destinationDirectory.set(linux.packageDirectory)
    compression = Compression.GZIP
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    from(linux.rootDirectory) {
        into("caml-launcher-${packageVersion.get()}")
        eachFile {
            permissions {
                unix(if (file.canExecute()) "0755" else "0644")
            }
        }
    }
}

val prepareDeb = tasks.register<PrepareDebTask>("prepareDeb") {
    group = "caml"
    description = "生成 Debian control、postinst、postrm 和 md5sums。"
    dependsOn(stageDebRoot)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    root.set(linux.debRoot)
    postinst.set(File(layout.packagingDirectory, "linux/postinst"))
    postrm.set(File(layout.packagingDirectory, "linux/postrm"))
    version.set(packageVersion)
    release.set(packageRelease)
    debianDirectory.set(linux.debianDirectory)
}

val packageDeb = tasks.register<Exec>("packageDeb") {
    group = "caml"
    description = "生成 caml-launcher Debian 安装包。"
    dependsOn(stageDebRoot, prepareDeb, cleanDebOutput)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    // 缺少 dpkg-deb 时只在真正打包时报错：此前在配置阶段抛，Linux 上没有 dpkg 的机器
    // 连 ./gradlew test 都跑不起来。
    doFirst {
        if (PackagingSupport.findExecutable("dpkg-deb") == null) {
            throw GradleException("未找到 dpkg-deb。Arch 上请安装 dpkg：sudo pacman -S dpkg")
        }
    }
    executable = PackagingSupport.findExecutable("dpkg-deb")?.absolutePath ?: "dpkg-deb"
    args = listOf(
        "--build",
        "--root-owner-group",
        linux.debRoot.absolutePath,
        linux.debOutput.absolutePath
    )
    outputs.file(linux.debOutput)
}

val prepareRpm = tasks.register<PrepareRpmTask>("prepareRpm") {
    group = "caml"
    description = "生成 rpmbuild 工作目录和 spec。"
    dependsOn(stageLinuxRoot)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    root.set(linux.rootDirectory)
    specTemplate.set(File(layout.packagingDirectory, "rpm/caml-launcher.spec"))
    version.set(packageVersion)
    release.set(packageRelease)
    topDirectory.set(linux.rpmTopDirectory)
}

val packageRpm = tasks.register<Exec>("packageRpm") {
    group = "caml"
    description = "生成 caml-launcher RPM 安装包。"
    dependsOn(stageLinuxRoot, prepareRpm)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    doFirst {
        if (PackagingSupport.findExecutable("rpmbuild") == null) {
            throw GradleException("未找到 rpmbuild。Arch 上请安装 rpm-tools：sudo pacman -S rpm-tools")
        }
    }
    executable = PackagingSupport.findExecutable("rpmbuild")?.absolutePath ?: "rpmbuild"
    args = listOf(
        "-bb",
        "--define", "_topdir ${linux.rpmTopDirectory.absolutePath}",
        "--define", "_dbpath ${File(linux.rpmTopDirectory, "rpmdb").absolutePath}",
        File(linux.rpmTopDirectory, "SPECS/caml-launcher.spec").absolutePath
    )
    outputs.dir(linux.rpmTopDirectory)
}

val copyRpm = tasks.register<MoveFileTask>("copyRpm") {
    group = "caml"
    description = "把 rpmbuild 产物复制到发布目录。"
    dependsOn(packageRpm)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    source.set(linux.rpmBuiltOutput)
    target.set(linux.rpmOutput)
}

val packageLinux = tasks.register<WriteChecksumsTask>("packageLinux") {
    group = "caml"
    description = "生成 Linux deb、rpm、app-image 压缩包和 SHA256SUMS.txt。"
    dependsOn(packageDeb, copyRpm, packageLinuxArchive)
    onlyIf("Linux host") { PackagingSupport.isLinuxHost() }
    artifacts.from(linux.debOutput, linux.rpmOutput, linux.archiveOutput)
    outputFile.set(linux.checksumsFile)
}