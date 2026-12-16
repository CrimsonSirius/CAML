package org.chs.camlauncher.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.TaskAction

abstract class PrintPackagingJdkTask : DefaultTask() {
    @get:Input
    abstract val lines: ListProperty<String>

    @TaskAction
    fun print() {
        lines.get().forEach { logger.lifecycle(it) }
    }
}
