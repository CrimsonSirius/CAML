package org.chs.camlauncher.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

abstract class PrepareDebTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val root: DirectoryProperty

    @get:InputFile
    abstract val postinst: RegularFileProperty

    @get:InputFile
    abstract val postrm: RegularFileProperty

    @get:Input
    abstract val version: Property<String>

    @get:Input
    abstract val release: Property<String>

    @get:OutputDirectory
    abstract val debianDirectory: DirectoryProperty

    @TaskAction
    fun prepare() {
        val rootDir = root.get().asFile
        val debian = debianDirectory.get().asFile
        val installedSize = PackagingSupport.installedSizeKb(rootDir, debian)
        debian.mkdirs()
        File(debian, "control").writeText(
            """
            Package: caml-launcher
            Version: ${version.get()}-${release.get()}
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
        PackagingSupport.copyExecutable(postinst.get().asFile, File(debian, "postinst"))
        PackagingSupport.copyExecutable(postrm.get().asFile, File(debian, "postrm"))
        PackagingSupport.writeMd5sums(rootDir, debian)
    }
}
