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

abstract class PrepareRpmTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val root: DirectoryProperty

    @get:InputFile
    abstract val specTemplate: RegularFileProperty

    @get:Input
    abstract val version: Property<String>

    @get:Input
    abstract val release: Property<String>

    @get:OutputDirectory
    abstract val topDirectory: DirectoryProperty

    @TaskAction
    fun prepare() {
        val top = topDirectory.get().asFile
        top.deleteRecursively()
        listOf("BUILD", "BUILDROOT", "RPMS", "SOURCES", "SPECS", "SRPMS").forEach {
            File(top, it).mkdirs()
        }
        File(top, "rpmdb").mkdirs()
        PackagingSupport.copyTree(root.get().asFile, File(top, "SOURCES/root"))
        val sourceSpec = specTemplate.get().asFile.readText()
            .replace("@VERSION@", version.get())
            .replace("@RELEASE@", release.get())
        File(top, "SPECS/caml-launcher.spec").writeText(sourceSpec)
    }
}
