import org.gradle.api.provider.Provider

import java.io.File

@Suppress("UNCHECKED_CAST")
private fun <T> caml(key: String): T = extra[key] as T

private val packagesDirectory = caml<File>("camlPackagesDirectory")
private val linuxPackageDirectory = caml<File>("camlLinuxPackageDirectory")
private val windowsPackageDirectory = caml<File>("camlWindowsPackageDirectory")
private val packageJdkHome = caml<Provider<String>>("camlPackageJdkHome")
private val isWindowsHost = caml<() -> Boolean>("camlIsWindowsHost")
private val implicitPackageJdkCandidates =
    caml<(Boolean) -> List<Pair<File, String>>>("camlImplicitPackageJdkCandidates")
private val isPackageJdk = caml<(File, Boolean) -> Boolean>("camlIsPackageJdk")
private val describeJdk = caml<(File) -> String>("camlDescribeJdk")
private val resolvePackageJdkHome = caml<(Boolean) -> File>("camlResolvePackageJdkHome")
private val digest = caml<(File, String) -> String>("camlDigest")

val collectPackages = project.tasks.register("collectPackages") {
    group = "caml"
    description = "生成当前平台发布包，并在 build/packages 生成统一的 SHA256SUMS.txt。"
    dependsOn("packageLinux", "packageWindowsPortable")

    doLast {
        val artifacts = buildList {
            addAll(linuxPackageDirectory.listFiles().orEmpty().filter {
                it.isFile && it.extension in setOf("deb", "rpm")
            })
            addAll(windowsPackageDirectory.listFiles().orEmpty().filter {
                it.isFile && it.extension in setOf("exe", "zip")
            })
        }.sortedBy { it.relativeTo(packagesDirectory).invariantSeparatorsPath }
        if (artifacts.isEmpty()) {
            throw GradleException(
                "没有可汇总的发布包。请先运行 packageLinux 或 packageWindowsPortable。"
            )
        }
        // 条目带上 linux/、windows/ 前缀，才能在 build/packages 下直接 sha256sum -c。
        File(packagesDirectory, "SHA256SUMS.txt").writeText(
            artifacts.joinToString("\n") {
                val relative = it.relativeTo(packagesDirectory).invariantSeparatorsPath
                "${digest(it, "SHA-256")}  $relative"
            } + "\n"
        )
        project.logger.lifecycle("汇总 ${artifacts.size} 个发布包到 ${packagesDirectory.absolutePath}")
    }
}

val printPackagingJdk = project.tasks.register("printPackagingJdk") {
    group = "caml"
    description = "打印打包会使用的 JDK 和候选清单，用于排查供应商/版本不匹配。"

    doLast {
        val forWindows = isWindowsHost()
        logger.lifecycle("平台：${System.getProperty("os.name")}（${System.getProperty("os.arch")}）")
        logger.lifecycle("显式配置 camlJdkHome：${packageJdkHome.orNull ?: "（未设置）"}")
        logger.lifecycle("候选清单：")
        implicitPackageJdkCandidates(forWindows).forEach { (home, origin) ->
            val status = if (isPackageJdk(home, forWindows)) "可用" else "跳过"
            logger.lifecycle("  [$status] $origin -> ${home.absolutePath}（${describeJdk(home)}）")
        }
        try {
            logger.lifecycle("打包将使用：${resolvePackageJdkHome(forWindows).absolutePath}")
        } catch (exception: GradleException) {
            logger.lifecycle(exception.message.orEmpty())
        }
    }
}

/** 运行外部进程并继承标准输入输出；非 0 退出码直接失败。 */
