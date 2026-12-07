import org.gradle.api.provider.Provider

import java.io.File
import java.util.jar.JarFile

@Suppress("UNCHECKED_CAST")
private fun <T> caml(key: String): T = extra[key] as T

private val packageVersion = caml<Provider<String>>("camlPackageVersion")
private val packagingDirectory = caml<File>("camlPackagingDirectory")
private val windowsAppImage = caml<File>("camlWindowsAppImage")
private val linuxAppImage = caml<File>("camlLinuxAppImage")
private val packagedRuntimeModules = caml<String>("camlPackagedRuntimeModules")
private val isWindowsHost = caml<() -> Boolean>("camlIsWindowsHost")
private val resolvePackageJdkHome = caml<(Boolean) -> File>("camlResolvePackageJdkHome")
private val runPackagingProcessCaptured =
    caml<(List<String>, File, String, MutableList<String>) -> Int>("camlRunPackagingProcessCaptured")
private val appendStepSummary = caml<(String) -> Unit>("camlAppendStepSummary")

/**
 * 发布包冒烟校验：用 app-image 自身的 `*.cfg` 启动后端。
 *
 * <p>为什么不直接用固定的 jvm 参数：安装包的启动参数由 jpackage 写进 cfg，
 * 冒烟校验必须复用同一份参数，否则改了 `--java-options` 时校验会悄悄失效。
 *
 * <p>为什么还要检查运行时：`--add-modules` 少列一个模块时后端在本机 JDK 上照常运行，
 * 只有裁剪运行时里没有该模块才会在用户机器上抛 ClassNotFoundException。
 */
val smokeTestPackagedApp = project.tasks.register("smokeTestPackagedApp") {
    group = "caml"
    description = "用 app-image 自身的启动参数启动后端，校验模块布局与裁剪运行时。"

    doLast {
        val diag = mutableListOf<String>()
        fun note(text: String) {
            logger.lifecycle(text)
            diag += text
        }

        try {
            val forWindows = isWindowsHost()
            val appImage = if (forWindows) windowsAppImage else linuxAppImage
            note("平台：${System.getProperty("os.name")}（${System.getProperty("os.arch")}）")
            note("app-image：${appImage.absolutePath}")
            if (!appImage.isDirectory) {
                throw GradleException(
                    "未找到 app-image：${appImage.absolutePath}。请先运行 " +
                        (if (forWindows) "packageWindowsAppImage" else "packageLinuxAppImage") + "。"
                )
            }

            // 按内容挑 cfg：jlink 也会在运行时目录写 jvm.cfg，靠扩展名取第一个会挑错。
            val allCfg = appImage.walkTopDown().filter { it.isFile && it.extension == "cfg" }.toList()
            note("候选 cfg：${allCfg.joinToString { it.relativeTo(appImage).invariantSeparatorsPath }}")
            val cfgFile = allCfg.firstOrNull { cfg ->
                cfg.readLines().any { it.trim().startsWith("app.classpath=") }
            } ?: throw GradleException(
                "app-image 中没有包含 app.classpath 的启动配置：${appImage.absolutePath}"
            )
            val appDirectory = cfgFile.parentFile
            note("启动配置：${cfgFile.relativeTo(appImage).invariantSeparatorsPath}")
            note("app 目录：${appDirectory.absolutePath}")

            // 版本一致性：应用自称 dev 的包不能发出去。
            val expectedVersion = packageVersion.get()
            val versionResource = "caml-version.properties"
            val appJarFiles = appDirectory.listFiles().orEmpty()
                .filter { it.isFile && it.extension == "jar" }
            val versionJar = appJarFiles.firstOrNull { jar ->
                JarFile(jar).use { it.getEntry(versionResource) != null }
            } ?: throw GradleException(
                "app-image 中没有包含 $versionResource 的 jar：${appDirectory.absolutePath}。" +
                    "这种包里的应用会自称 dev，请确认 CAMLVersion 已被 CAMLFront 传递依赖。"
            )
            val appVersion = JarFile(versionJar).use { jar ->
                jar.getInputStream(jar.getEntry(versionResource)).use { stream ->
                    java.util.Properties().apply { load(stream) }.getProperty("caml.version")
                }
            }
            note("app-image 版本：$appVersion（来自 ${versionJar.name}）")
            note("期望版本：$expectedVersion（-PcamlVersion）")
            if (appVersion != expectedVersion) {
                throw GradleException(
                    "app-image 内版本（$appVersion）与 -PcamlVersion（$expectedVersion）不一致：" +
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
            // 安装包把 app 目录同时放进 classpath 与 --module-path；冒烟必须复现这一形态。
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

            val jdkHome = runCatching { resolvePackageJdkHome(forWindows) }.getOrElse {
                note("没有找到 Zulu 25，改用当前 Gradle JVM 执行冒烟校验")
                File(System.getProperty("java.home"))
            }
            note("冒烟使用的 JDK：${jdkHome.absolutePath}")
            val javac = File(jdkHome, if (forWindows) "bin/javac.exe" else "bin/javac")
            val javaExecutable = File(jdkHome, if (forWindows) "bin/java.exe" else "bin/java")
            if (!javac.isFile || !javaExecutable.isFile) {
                throw GradleException("冒烟校验需要完整 JDK（含 javac）：${jdkHome.absolutePath}")
            }

            val smokeDirectory = project.rootProject.layout.buildDirectory.dir("smoke").get().asFile
            val classesDirectory = File(smokeDirectory, "classes")
            project.delete(classesDirectory)
            classesDirectory.mkdirs()
            val appJars = File(appDirectory, "*").absolutePath
            runPackagingProcessCaptured(
                listOf(
                    javac.absolutePath,
                    "-encoding", "UTF-8",
                    "-d", classesDirectory.absolutePath,
                    "-cp", appJars,
                    File(packagingDirectory, "smoke/BackendSmoke.java").absolutePath
                ),
                project.rootProject.projectDir,
                "编译冒烟校验程序",
                diag
            )

            val dataDirectory = File(smokeDirectory, "data")
            val gameDirectory = File(smokeDirectory, "game")
            project.delete(dataDirectory, gameDirectory)
            runPackagingProcessCaptured(
                listOf(javaExecutable.absolutePath) + javaOptions + listOf(
                    "-cp", classesDirectory.absolutePath + File.pathSeparator + appJars,
                    "BackendSmoke",
                    dataDirectory.absolutePath,
                    gameDirectory.absolutePath
                ),
                project.rootProject.projectDir,
                "启动打包后的后端",
                diag
            )

            val runtimeDirectory = appImage.walkTopDown()
                .firstOrNull { it.isDirectory && it.name == "runtime" }
                ?: throw GradleException("app-image 中缺少运行时目录：${appImage.absolutePath}")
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
            val missingModules = packagedRuntimeModules.split(',').filterNot { it in modules }
            if (missingModules.isNotEmpty()) {
                throw GradleException(
                    "裁剪运行时缺少模块：${missingModules.joinToString(", ")}。" +
                        "这种安装包只会在用户点开时抛出 ClassNotFoundException，请同步 --add-modules。"
                )
            }
            val nativeLauncher = File(runtimeDirectory, if (forWindows) "bin/java.exe" else "bin/java")
            if (nativeLauncher.isFile) {
                throw GradleException(
                    "运行时仍带有 Java 启动器（${nativeLauncher.absolutePath}），" +
                        "--strip-native-commands 没有生效。"
                )
            }
            note("冒烟校验通过")
            appendStepSummary("### 冒烟校验通过\n" + diag.joinToString("\n") { "- $it" })
        } catch (error: Exception) {
            appendStepSummary(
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
}
