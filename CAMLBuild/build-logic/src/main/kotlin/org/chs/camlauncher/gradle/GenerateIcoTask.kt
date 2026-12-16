package org.chs.camlauncher.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import javax.imageio.ImageIO

abstract class GenerateIcoTask : DefaultTask() {
    @get:InputFile
    abstract val source: RegularFileProperty

    @get:OutputFile
    abstract val target: RegularFileProperty

    @TaskAction
    fun generate() {
        val sourceFile = source.get().asFile
        val image = ImageIO.read(sourceFile)
            ?: throw GradleException("无法读取图标源文件：${sourceFile.absolutePath}")
        if (image.width < 256 || image.height < 256) {
            throw GradleException("图标源文件至少需要 256x256：${sourceFile.absolutePath}")
        }
        PackagingSupport.writeIco(
            target.get().asFile,
            image,
            listOf(16, 24, 32, 48, 64, 128, 256)
        )
    }
}
