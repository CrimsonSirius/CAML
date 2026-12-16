package org.chs.camlauncher.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import java.io.File

abstract class CollectPackagesTask : DefaultTask() {
    @get:Internal
    abstract val linuxDirectory: DirectoryProperty

    @get:Internal
    abstract val windowsDirectory: DirectoryProperty

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @TaskAction
    fun collect() {
        val output = outputFile.get().asFile
        val base = output.parentFile
        val artifacts = buildList {
            linuxDirectory.get().asFile.listFiles().orEmpty()
                .filter {
                    it.isFile && (it.extension in setOf("deb", "rpm") || it.name.endsWith(".tar.gz"))
                }
                .let(::addAll)
            windowsDirectory.get().asFile.listFiles().orEmpty()
                .filter { it.isFile && it.extension in setOf("exe", "zip") }
                .let(::addAll)
        }.sortedBy { it.relativeTo(base).invariantSeparatorsPath }
        if (artifacts.isEmpty()) {
            throw GradleException(
                "没有可汇总的发布包。请先运行 packageLinux 或 packageWindowsPortable。"
            )
        }
        output.writeText(
            artifacts.joinToString("\n") { file: File ->
                val relative = file.relativeTo(base).invariantSeparatorsPath
                "${PackagingSupport.digest(file, "SHA-256")}  $relative"
            } + "\n"
        )
        logger.lifecycle("汇总 ${artifacts.size} 个发布包到 ${base.absolutePath}")
    }
}
