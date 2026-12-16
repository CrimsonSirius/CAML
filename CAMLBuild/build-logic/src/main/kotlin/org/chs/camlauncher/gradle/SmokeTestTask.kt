package org.chs.camlauncher.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Properties
import java.util.jar.JarFile
import javax.inject.Inject

abstract class SmokeTestTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val appImage: DirectoryProperty

    @get:Input
    abstract val expectedVersion: Property<String>

    @get:Input
    abstract val runtimeModules: Property<String>

    @get:InputFile
    abstract val smokeSource: RegularFileProperty

    @get:Internal
    abstract val jdkHome: Property<File>

    @get:Internal
    abstract val workingDirectory: DirectoryProperty

    @get:Internal
    abstract val smokeDirectory: DirectoryProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun smoke() {
        val diag = mutableListOf<String>()
        fun note(text: String) {
            logger.lifecycle(text)
            diag += text
        }

        try {
            val image = appImage.get().asFile
            note("平台：${System.getProperty("os.name")}（${System.getProperty("os.arch")}）")
            note("app-image：${image.absolutePath}")
            if (!image.isDirectory) {
                throw GradleException(
                    "未找到 app-image：${image.absolutePath}。请先运行打包 app-image 任务。"
                )
            }

            val allCfg = image.walkTopDown().filter { it.isFile && it.extension == "cfg" }.toList()
            note("候选 cfg：${allCfg.joinToString { it.relativeTo(image).invariantSeparatorsPath }}")
            val cfgFile = allCfg.firstOrNull { cfg ->
                cfg.readLines().any { it.trim().startsWith("app.classpath=") }
            } ?: throw GradleException(
                "app-image 中没有包含 app.classpath 的启动配置：${image.absolutePath}"
            )
            val appDirectory = cfgFile.parentFile
            note("启动配置：${cfgFile.relativeTo(image).invariantSeparatorsPath}")
            note("app 目录：${appDirectory.absolutePath}")

            val versionResource = "caml-version.properties"
            val appJarFiles = appDirectory.listFiles().orEmpty()
                .filter { it.isFile && it.extension == "jar" }
            val forbiddenGeneratorJars = appJarFiles.filter {
                it.name == "CAMLLanguage.jar" || it.name.startsWith("CAMLLanguage-")
            }
            if (forbiddenGeneratorJars.isNotEmpty()) {
                throw GradleException(
                    "app-image 不应包含语言生成器 jar：" +
                        forbiddenGeneratorJars.joinToString { it.name }
                )
            }
            val versionJar = appJarFiles.firstOrNull { jar ->
                JarFile(jar).use { it.getEntry(versionResource) != null }
            } ?: throw GradleException(
                "app-image 中没有包含 $versionResource 的 jar：${appDirectory.absolutePath}。" +
                    "这种包里的应用会自称 dev，请确认 CAMLBackend 已生成 caml-version.properties。"
            )
            val appVersion = JarFile(versionJar).use { jar ->
                jar.getInputStream(jar.getEntry(versionResource)).use { stream ->
                    Properties().apply { load(stream) }.getProperty("caml.version")
                }
            }
            note("app-image 版本：$appVersion（来自 ${versionJar.name}）")
            note("期望版本：${expectedVersion.get()}（-PcamlVersion）")
            if (appVersion != expectedVersion.get()) {
                throw GradleException(
                    "app-image 内版本（$appVersion）与 -PcamlVersion（${expectedVersion.get()}）不一致：" +
                        versionJar.absolutePath +
                        "。打包与 smokeTestPackagedApp 必须使用同一个 -PcamlVersion。"
                )
            }

            fun expandAppDir(value: String): String =
                value.replace("\$APPDIR", appDirectory.absolutePath).replace('\\', File.separatorChar)

            val javaOptions = mutableListOf<String>()
            val classpathEntries = mutableListOf<String>()
            cfgFile.readLines().forEach { raw ->
                val line = raw.trim()
                when {
                    line.startsWith("java-options=") ->
                        javaOptions += expandAppDir(line.removePrefix("java-options="))

                    line.startsWith("app.classpath=") ->
                        classpathEntries += expandAppDir(line.removePrefix("app.classpath="))
                }
            }
            note("java-options（展开后）：")
            javaOptions.forEach { note("  $it") }
            if (classpathEntries.isEmpty()) {
                throw GradleException("启动配置中没有 app.classpath：${cfgFile.absolutePath}")
            }
            val modulePathEntries = javaOptions
                .filter { it.startsWith("--module-path=") || it.startsWith("-p=") }
                .map { it.substringAfter('=') }
            note("module-path：${modulePathEntries.joinToString(File.pathSeparator)}")
            if (modulePathEntries.isEmpty()) {
                throw GradleException(
                    "启动配置没有 --module-path，本次校验无法复现安装包的模块布局：" +
                        cfgFile.absolutePath
                )
            }

            val jdk = jdkHome.get()
            note("冒烟使用的 JDK：${jdk.absolutePath}")
            val javac = File(jdk, "bin/${if (PackagingSupport.isWindowsHost()) "javac.exe" else "javac"}")
            val javaExecutable =
                File(jdk, "bin/${if (PackagingSupport.isWindowsHost()) "java.exe" else "java"}")
            if (!javac.isFile || !javaExecutable.isFile) {
                throw GradleException("冒烟校验需要完整 JDK（含 javac）：${jdk.absolutePath}")
            }

            val smokeRoot = smokeDirectory.get().asFile
            val classesDirectory = File(smokeRoot, "classes")
            classesDirectory.deleteRecursively()
            classesDirectory.mkdirs()
            val appJars = File(appDirectory, "*").absolutePath
            runCaptured(
                listOf(
                    javac.absolutePath,
                    "-encoding", "UTF-8",
                    "-d", classesDirectory.absolutePath,
                    "-cp", appJars,
                    smokeSource.get().asFile.absolutePath
                ),
                "编译冒烟校验程序",
                diag
            )

            val dataDirectory = File(smokeRoot, "data")
            val gameDirectory = File(smokeRoot, "game")
            dataDirectory.deleteRecursively()
            gameDirectory.deleteRecursively()
            runCaptured(
                listOf(javaExecutable.absolutePath) + javaOptions + listOf(
                    "-cp", classesDirectory.absolutePath + File.pathSeparator + appJars,
                    "BackendSmoke",
                    dataDirectory.absolutePath,
                    gameDirectory.absolutePath
                ),
                "启动打包后的后端",
                diag
            )

            val runtimeDirectory = image.walkTopDown()
                .firstOrNull { it.isDirectory && it.name == "runtime" }
                ?: throw GradleException("app-image 中缺少运行时目录：${image.absolutePath}")
            val releaseFile = File(runtimeDirectory, "release")
            if (!releaseFile.isFile) {
                throw GradleException("裁剪运行时缺少 release 文件：${releaseFile.absolutePath}")
            }
            val modules = Regex("MODULES=\"([^\"]*)\"")
                .find(releaseFile.readText())
                ?.groupValues?.get(1)
                ?.split(' ')
                ?.filter { it.isNotBlank() }
                ?: throw GradleException("无法解析裁剪运行时的 MODULES：${releaseFile.absolutePath}")
            note("运行时模块数：${modules.size}，app jar 数：${classpathEntries.size}")
            val missingModules = runtimeModules.get().split(',').filterNot { it in modules }
            if (missingModules.isNotEmpty()) {
                throw GradleException(
                    "裁剪运行时缺少模块：${missingModules.joinToString(", ")}。" +
                        "这种安装包只会在用户点开时抛出 ClassNotFoundException，请同步 --add-modules。"
                )
            }
            val nativeLauncher = File(
                runtimeDirectory,
                if (PackagingSupport.isWindowsHost()) "bin/java.exe" else "bin/java"
            )
            if (nativeLauncher.isFile) {
                throw GradleException(
                    "运行时仍带有 Java 启动器（${nativeLauncher.absolutePath}），" +
                        "--strip-native-commands 没有生效。"
                )
            }
            note("冒烟校验通过")
            PackagingSupport.appendStepSummary(
                "### 冒烟校验通过\n" + diag.joinToString("\n") { "- $it" }
            )
        } catch (error: Exception) {
            PackagingSupport.appendStepSummary(
                buildString {
                    appendLine("### 冒烟校验失败")
                    appendLine("```text")
                    appendLine(error.message.orEmpty())
                    appendLine("```")
                    appendLine("<details><summary>诊断</summary>")
                    appendLine()
                    diag.forEach { appendLine(it) }
                    appendLine("</details>")
                }
            )
            throw error
        }
    }

    private fun runCaptured(command: List<String>, label: String, sink: MutableList<String>) {
        sink += "```text"
        sink += "\$ ${command.joinToString(" ")}"
        val output = ByteArrayOutputStream()
        val result = execOperations.exec {
            commandLine(command)
            workingDir = workingDirectory.get().asFile
            standardOutput = output
            errorOutput = output
        }
        val text = output.toString(StandardCharsets.UTF_8)
        text.lineSequence().forEach { line ->
            logger.lifecycle(line)
            sink += line
        }
        sink += "exit code = ${result.exitValue}"
        sink += "```"
        if (result.exitValue != 0) {
            throw GradleException("$label 失败（退出码 ${result.exitValue}）")
        }
    }
}
