package org.chs.camlauncher.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

abstract class CopyZuluNoticesTask : DefaultTask() {
    @get:Internal
    abstract val jdkHome: Property<File>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun copy() {
        val output = outputDirectory.get().asFile
        output.deleteRecursively()
        output.mkdirs()
        listOf("DISCLAIMER", "readme.txt").forEach { name ->
            val source = File(jdkHome.get(), name)
            if (!source.isFile) {
                throw GradleException("Zulu JDK 缺少许可证文件：${source.absolutePath}")
            }
            Files.copy(
                source.toPath(),
                File(output, name).toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }
}
