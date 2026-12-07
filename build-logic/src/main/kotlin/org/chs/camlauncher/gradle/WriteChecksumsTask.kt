package org.chs.camlauncher.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

abstract class WriteChecksumsTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val artifacts: ConfigurableFileCollection

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @TaskAction
    fun write() {
        val files = artifacts.files.filter { it.isFile }
        if (files.isEmpty()) {
            throw GradleException("没有可汇总的发布包。")
        }
        outputFile.get().asFile.writeText(
            files.joinToString("\n") { file ->
                "${PackagingSupport.digest(file, "SHA-256")}  ${file.name}"
            } + "\n"
        )
    }
}
