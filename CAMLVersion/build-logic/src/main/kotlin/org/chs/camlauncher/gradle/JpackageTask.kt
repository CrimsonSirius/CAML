package org.chs.camlauncher.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.File
import javax.inject.Inject

abstract class JpackageTask : DefaultTask() {
    @get:Internal
    abstract val jdkHome: Property<File>

    @get:Internal
    abstract val toolName: Property<String>

    /**
     * 执行前清空 [destination]。
     *
     * <p>app-image 的 `--dest` 就是产物目录本身，jpackage 拒绝写入已存在的目录，所以必须
     * 先清空；EXE 的 `--dest` 是与其它产物共用的父目录，绝不能整体删除。</p>
     */
    @get:Input
    abstract val cleanDestination: Property<Boolean>

    @get:Input
    abstract val arguments: ListProperty<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputFiles: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val destination: DirectoryProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun run() {
        // 在任务内清空目标，而不是依赖一个 clean 前置任务：否则任务永远不可能是 UP-TO-DATE，
        // 冒烟校验每次都会连带重建 app-image。
        if (cleanDestination.getOrElse(false)) {
            PackagingSupport.deleteReadOnly(destination.get().asFile)
        }
        execOperations.exec {
            executable = File(jdkHome.get(), "bin/${toolName.get()}").absolutePath
            args = this@JpackageTask.arguments.get()
        }
    }
}